"""Internal eKYC face verification sidecar for N8 Cineplex.

Runs only on the private Docker network behind X-Internal-Secret.
Zero images or biometric embeddings are ever persisted to disk or logged.
"""

from __future__ import annotations

import base64
import binascii
import hmac
import io
import logging
import os
from contextlib import asynccontextmanager
from dataclasses import dataclass
from typing import List, Optional, Protocol, Tuple

import cv2
import numpy as np
from fastapi import FastAPI, Header, HTTPException
from PIL import Image, ImageOps
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
logger = logging.getLogger("ekyc-face")

MAX_DIM = 1024
MAX_DG2_BYTES = 512 * 1024
MAX_IMAGE_BYTES = 2 * 1024 * 1024

DEFAULT_FRONT_CHIP_THRESHOLD = float(os.getenv("FRONT_CHIP_THRESHOLD", "0.35"))
DEFAULT_SELFIE_CHIP_THRESHOLD = float(os.getenv("SELFIE_CHIP_THRESHOLD", "0.40"))
SELFIE_CHALLENGE_THRESHOLD = float(os.getenv("SELFIE_CHALLENGE_THRESHOLD", "0.42"))
MIN_FACE_BLUR = float(os.getenv("EKYC_MIN_FACE_BLUR", "32.0"))
MIN_SELFIE_DIM = 320
MIN_FACE_AREA_RATIO = 0.05
MIN_FRAME_DIFF = 2.0


@dataclass(frozen=True)
class DetectedFace:
    bbox: Tuple[float, float, float, float]  # x1, y1, x2, y2
    det_score: float
    embedding: np.ndarray  # L2-normalized 512-float vector


class FaceEngine(Protocol):
    def detect(self, bgr: np.ndarray) -> List[DetectedFace]: ...


class InsightFaceEngine:
    def __init__(self, model_name: str = "buffalo_s", model_root: str = "/app/models"):
        from insightface.app import FaceAnalysis

        self._app = FaceAnalysis(
            name=model_name,
            root=model_root,
            providers=["CPUExecutionProvider"],
            allowed_modules=["detection", "recognition"],
        )
        self._app.prepare(ctx_id=-1, det_size=(640, 640), det_thresh=0.45)

    def detect(self, bgr: np.ndarray) -> List[DetectedFace]:
        raw_faces = self._app.get(bgr)
        faces: List[DetectedFace] = []
        for f in raw_faces:
            emb = getattr(f, "normed_embedding", None)
            if emb is None:
                raw_emb = getattr(f, "embedding", None)
                if raw_emb is None:
                    continue
                norm = float(np.linalg.norm(raw_emb))
                if norm <= 1e-8:
                    continue
                emb = raw_emb / norm
            arr = np.asarray(emb, dtype=np.float32)
            norm = float(np.linalg.norm(arr))
            if arr.shape != (512,) or not np.all(np.isfinite(arr)) or norm <= 1e-8:
                continue
            arr = arr / norm
            x1, y1, x2, y2 = [float(v) for v in f.bbox[:4]]
            faces.append(
                DetectedFace(
                    bbox=(x1, y1, x2, y2),
                    det_score=float(getattr(f, "det_score", 1.0)),
                    embedding=arr,
                )
            )
        return faces


_engine: Optional[FaceEngine] = None


def set_face_engine(engine: Optional[FaceEngine]) -> None:
    global _engine
    _engine = engine


def get_face_engine() -> FaceEngine:
    if _engine is None:
        raise HTTPException(
            status_code=503,
            detail={
                "code": "EKYC_ENGINE_NOT_READY",
                "message": "Dịch vụ đối khớp khuôn mặt đang khởi động, vui lòng thử lại sau giây lát.",
            },
        )
    return _engine


def _verify_internal_secret(header_secret: Optional[str]) -> None:
    expected = os.getenv("EKYC_FACE_SECRET", "").strip()
    if not expected:
        if os.getenv("EKYC_FACE_ALLOW_INSECURE_LOCAL", "false").lower() == "true":
            return
        raise HTTPException(
            status_code=503,
            detail={"code": "EKYC_MISCONFIGURED", "message": "Internal secret is not configured."},
        )
    if not header_secret or not hmac.compare_digest(header_secret, expected):
        raise HTTPException(
            status_code=401,
            detail={"code": "UNAUTHORIZED", "message": "Unauthorized internal caller."},
        )


def _decode_base64_bytes(b64: str, max_bytes: int, field_name: str) -> bytes:
    cleaned = b64.strip()
    if not cleaned:
        raise ValueError(f"EMPTY_{field_name}")
    # Quick upper bound before decoding
    if len(cleaned) > int(max_bytes * 1.4) + 16:
        raise ValueError(f"OVERSIZED_{field_name}")
    try:
        raw = base64.b64decode(cleaned, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise ValueError(f"INVALID_BASE64_{field_name}") from exc
    if len(raw) == 0 or len(raw) > max_bytes:
        raise ValueError(f"INVALID_SIZE_{field_name}")
    return raw


def decode_image_bgr(raw: bytes) -> np.ndarray:
    """Decode JPEG, JPEG 2000 (JP2/J2K), PNG, or WebP into a bounded BGR ndarray."""
    img: Optional[np.ndarray] = None
    try:
        with Image.open(io.BytesIO(raw)) as pil_img:
            pil_img = ImageOps.exif_transpose(pil_img)
            rgb = pil_img.convert("RGB")
            arr = np.asarray(rgb, dtype=np.uint8)
            img = cv2.cvtColor(arr, cv2.COLOR_RGB2BGR)
    except Exception:
        buf = np.frombuffer(raw, dtype=np.uint8)
        decoded = cv2.imdecode(buf, cv2.IMREAD_COLOR)
        if decoded is not None:
            img = decoded

    if img is None or img.size == 0 or img.ndim != 3 or img.shape[2] != 3:
        raise ValueError("IMAGE_DECODE_FAILED")

    h, w = img.shape[:2]
    max_side = max(h, w)
    if max_side > MAX_DIM:
        scale = MAX_DIM / float(max_side)
        img = cv2.resize(img, (max(1, int(w * scale)), max(1, int(h * scale))), interpolation=cv2.INTER_AREA)
    return img


def _face_area(face: DetectedFace, img_shape: Tuple[int, ...]) -> float:
    h, w = img_shape[:2]
    x1 = max(0.0, min(float(w), face.bbox[0]))
    y1 = max(0.0, min(float(h), face.bbox[1]))
    x2 = max(0.0, min(float(w), face.bbox[2]))
    y2 = max(0.0, min(float(h), face.bbox[3]))
    return max(0.0, x2 - x1) * max(0.0, y2 - y1)


def _select_primary_face(faces: List[DetectedFace], img_shape: Tuple[int, ...]) -> Tuple[Optional[DetectedFace], bool]:
    """Return (primary_face, has_multiple_significant_faces)."""
    if not faces:
        return None, False
    ranked = sorted(faces, key=lambda f: _face_area(f, img_shape), reverse=True)
    primary = ranked[0]
    primary_area = _face_area(primary, img_shape)
    if len(ranked) > 1 and primary_area > 0:
        second_area = _face_area(ranked[1], img_shape)
        if second_area >= primary_area * 0.25:
            return primary, True
    return primary, False


def _measure_face_quality(bgr: np.ndarray, face: DetectedFace) -> dict:
    h, w = bgr.shape[:2]
    x1 = max(0, min(w - 1, int(round(face.bbox[0]))))
    y1 = max(0, min(h - 1, int(round(face.bbox[1]))))
    x2 = max(x1 + 1, min(w, int(round(face.bbox[2]))))
    y2 = max(y1 + 1, min(h, int(round(face.bbox[3]))))

    roi = bgr[y1:y2, x1:x2]
    gray = cv2.cvtColor(roi, cv2.COLOR_BGR2GRAY)
    rh, rw = gray.shape[:2]
    if rw > 0 and rh > 0:
        scale = 200.0 / float(max(rw, rh))
        norm_gray = cv2.resize(
            gray,
            (max(16, int(rw * scale)), max(16, int(rh * scale))),
            interpolation=cv2.INTER_AREA if scale < 1.0 else cv2.INTER_LINEAR,
        )
    else:
        norm_gray = gray

    blur = float(cv2.Laplacian(norm_gray, cv2.CV_64F).var())
    mean_luma = float(np.mean(gray))
    overexposed = float(np.mean(gray > 248))
    face_area_ratio = float((x2 - x1) * (y2 - y1)) / float(max(1, w * h))

    # Check whether the face bounding box is severely cut off at frame borders
    box_w = max(1.0, face.bbox[2] - face.bbox[0])
    box_h = max(1.0, face.bbox[3] - face.bbox[1])
    clipped = (
        face.bbox[0] < -0.15 * box_w
        or face.bbox[1] < -0.15 * box_h
        or face.bbox[2] > w + 0.15 * box_w
        or face.bbox[3] > h + 0.15 * box_h
    )
    return {
        "blur": round(blur, 2),
        "meanLuma": round(mean_luma, 2),
        "overexposedRatio": round(overexposed, 4),
        "faceAreaRatio": round(face_area_ratio, 4),
        "clipped": clipped,
    }


def _frame_mean_abs_diff(bgr_a: np.ndarray, bgr_b: np.ndarray) -> float:
    ga = cv2.cvtColor(cv2.resize(bgr_a, (128, 128), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)
    gb = cv2.cvtColor(cv2.resize(bgr_b, (128, 128), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)
    return float(np.mean(np.abs(ga.astype(np.float32) - gb.astype(np.float32))))


def _cosine_similarity(vec_a: np.ndarray, vec_b: np.ndarray) -> float:
    return float(np.clip(np.dot(vec_a, vec_b), -1.0, 1.0))


class ExtractChipFaceRequest(BaseModel):
    dg2ImageBase64: str = Field(..., min_length=32)
    frontFaceCropBase64: str = Field(..., min_length=32)
    frontChipThreshold: Optional[float] = Field(default=None, ge=0.1, le=0.95)


class VerifySelfieRequest(BaseModel):
    chipEmbedding: List[float] = Field(..., min_length=512, max_length=512)
    selfieBase64: str = Field(..., min_length=32)
    challengeFrameBase64: str = Field(..., min_length=32)
    expectedAction: str = Field(..., pattern="^(TURN_LEFT|TURN_RIGHT|BLINK|SMILE)$")
    selfieChipThreshold: Optional[float] = Field(default=None, ge=0.1, le=0.95)


@asynccontextmanager
async def lifespan(_app: FastAPI):
    if _engine is None and os.getenv("EKYC_SKIP_MODEL_INIT", "false").lower() != "true":
        model_root = os.getenv("EKYC_MODEL_ROOT", "/app/models")
        logger.info("Loading InsightFace buffalo_s from %s ...", model_root)
        set_face_engine(InsightFaceEngine(model_name="buffalo_s", model_root=model_root))
        logger.info("InsightFace buffalo_s loaded successfully.")
    yield


app = FastAPI(title="N8 Cineplex eKYC Face Sidecar", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)


@app.get("/health")
def health():
    if _engine is None:
        raise HTTPException(status_code=503, detail={"status": "starting", "ready": False})
    return {"status": "ok", "model": "buffalo_s", "ready": True}


@app.post("/extract-chip-face")
def extract_chip_face(
    req: ExtractChipFaceRequest,
    x_internal_secret: Optional[str] = Header(default=None, alias="X-Internal-Secret"),
):
    _verify_internal_secret(x_internal_secret)
    engine = get_face_engine()
    threshold = req.frontChipThreshold if req.frontChipThreshold is not None else DEFAULT_FRONT_CHIP_THRESHOLD

    dg2_raw = front_raw = dg2_bgr = front_bgr = None
    try:
        try:
            dg2_raw = _decode_base64_bytes(req.dg2ImageBase64, MAX_DG2_BYTES, "DG2_IMAGE")
            dg2_bgr = decode_image_bgr(dg2_raw)
        except ValueError:
            return {
                "ok": False,
                "code": "CHIP_IMAGE_DECODE_FAILED",
                "message": "Không giải mã được ảnh chân dung trong chip CCCD (EF.DG2).",
            }

        try:
            front_raw = _decode_base64_bytes(req.frontFaceCropBase64, MAX_IMAGE_BYTES, "FRONT_FACE")
            front_bgr = decode_image_bgr(front_raw)
        except ValueError:
            return {
                "ok": False,
                "code": "FRONT_FACE_DECODE_FAILED",
                "message": "Không đọc được ảnh chân dung cắt từ mặt trước CCCD.",
            }

        chip_faces = engine.detect(dg2_bgr)
        chip_face, chip_multi = _select_primary_face(chip_faces, dg2_bgr.shape)
        if chip_face is None:
            return {
                "ok": False,
                "code": "CHIP_FACE_NOT_FOUND",
                "message": "Không tìm thấy khuôn mặt hợp lệ trong ảnh chip CCCD (EF.DG2).",
            }
        if chip_multi:
            return {
                "ok": False,
                "code": "CHIP_MULTIPLE_FACES",
                "message": "Ảnh trong chip CCCD không hợp lệ (nhiều hơn một khuôn mặt).",
            }

        front_faces = engine.detect(front_bgr)
        front_face, front_multi = _select_primary_face(front_faces, front_bgr.shape)
        if front_face is None:
            return {
                "ok": False,
                "code": "FRONT_FACE_NOT_FOUND",
                "message": "Không thấy rõ khuôn mặt chân dung trên ảnh mặt trước CCCD. Hãy chụp lại mặt trước rõ nét hơn.",
            }
        if front_multi:
            return {
                "ok": False,
                "code": "FRONT_MULTIPLE_FACES",
                "message": "Ảnh mặt trước CCCD có nhiều hơn một khuôn mặt. Hãy chụp gọn chỉ mình thẻ CCCD.",
            }

        similarity = _cosine_similarity(chip_face.embedding, front_face.embedding)
        if similarity < threshold:
            logger.info("Front-to-chip face mismatch: sim=%.4f threshold=%.2f", similarity, threshold)
            return {
                "ok": False,
                "code": "FRONT_CHIP_FACE_MISMATCH",
                "frontToChipSimilarity": round(similarity, 4),
                "message": "Ảnh chân dung trên mặt trước CCCD không khớp với ảnh lưu trong chip NFC. Vui lòng chụp và quét cùng một thẻ.",
            }

        return {
            "ok": True,
            "chipEmbedding": [round(float(v), 6) for v in chip_face.embedding.tolist()],
            "frontToChipSimilarity": round(similarity, 4),
        }
    finally:
        del dg2_raw, front_raw, dg2_bgr, front_bgr


@app.post("/verify-selfie")
def verify_selfie(
    req: VerifySelfieRequest,
    x_internal_secret: Optional[str] = Header(default=None, alias="X-Internal-Secret"),
):
    _verify_internal_secret(x_internal_secret)
    engine = get_face_engine()
    threshold = req.selfieChipThreshold if req.selfieChipThreshold is not None else DEFAULT_SELFIE_CHIP_THRESHOLD

    chip_emb = np.asarray(req.chipEmbedding, dtype=np.float32)
    chip_norm = float(np.linalg.norm(chip_emb))
    if chip_emb.shape != (512,) or not np.all(np.isfinite(chip_emb)) or chip_norm <= 1e-8:
        raise HTTPException(status_code=400, detail={"code": "INVALID_EMBEDDING", "message": "Invalid chip embedding."})
    chip_emb = chip_emb / chip_norm

    selfie_raw = challenge_raw = selfie_bgr = challenge_bgr = None
    try:
        try:
            selfie_raw = _decode_base64_bytes(req.selfieBase64, MAX_IMAGE_BYTES, "SELFIE")
            challenge_raw = _decode_base64_bytes(req.challengeFrameBase64, MAX_IMAGE_BYTES, "CHALLENGE_FRAME")
        except ValueError:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_INVALID_IMAGE",
                "message": "Ảnh khuôn mặt gửi lên không hợp lệ. Vui lòng thử chụp lại.",
            }

        if selfie_raw == challenge_raw:
            return {
                "ok": False,
                "matched": False,
                "code": "LIVENESS_DUPLICATE_FRAME",
                "message": "Khung hình kiểm tra cử động bị trùng lặp. Vui lòng thực hiện trực tiếp trước camera.",
            }

        try:
            selfie_bgr = decode_image_bgr(selfie_raw)
            challenge_bgr = decode_image_bgr(challenge_raw)
        except ValueError:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_INVALID_IMAGE",
                "message": "Không giải mã được ảnh khuôn mặt. Vui lòng thử lại.",
            }

        sh, sw = selfie_bgr.shape[:2]
        if min(sh, sw) < MIN_SELFIE_DIM:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_LOW_RESOLUTION",
                "message": "Ảnh khuôn mặt độ phân giải quá thấp. Vui lòng giữ camera ổn định và thử lại.",
            }

        frame_diff = _frame_mean_abs_diff(selfie_bgr, challenge_bgr)
        if frame_diff < MIN_FRAME_DIFF:
            return {
                "ok": False,
                "matched": False,
                "code": "LIVENESS_STATIC_IMAGE",
                "message": "Không phát hiện chuyển động khuôn mặt thật. Vui lòng thực hiện đúng cử động trước camera.",
            }

        selfie_faces = engine.detect(selfie_bgr)
        selfie_face, selfie_multi = _select_primary_face(selfie_faces, selfie_bgr.shape)
        if selfie_face is None:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_NO_FACE",
                "message": "Không tìm thấy khuôn mặt trong ảnh. Hãy đưa mặt vào giữa khung bầu dục.",
            }
        if selfie_multi:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_MULTIPLE_FACES",
                "message": "Phát hiện nhiều hơn một khuôn mặt trong khung hình. Vui lòng đứng một mình trước camera.",
            }

        quality = _measure_face_quality(selfie_bgr, selfie_face)
        if quality["faceAreaRatio"] < MIN_FACE_AREA_RATIO:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_FACE_TOO_SMALL",
                "quality": quality,
                "message": "Khuôn mặt ở quá xa camera. Hãy đưa điện thoại lại gần hơn.",
            }
        if quality["clipped"]:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_FACE_CROPPED",
                "quality": quality,
                "message": "Khuôn mặt bị cắt sát mép. Hãy đặt trọn khuôn mặt vào giữa khung bầu dục.",
            }
        if quality["blur"] < MIN_FACE_BLUR:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_BLURRY",
                "quality": quality,
                "message": "Ảnh khuôn mặt bị nhòe. Hãy giữ yên điện thoại trong giây lát rồi thử lại.",
            }
        if quality["meanLuma"] < 40.0:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_TOO_DARK",
                "quality": quality,
                "message": "Ánh sáng quá tối, không nhìn rõ khuôn mặt. Hãy di chuyển tới nơi đủ sáng.",
            }
        if quality["meanLuma"] > 235.0 or quality["overexposedRatio"] > 0.25:
            return {
                "ok": False,
                "matched": False,
                "code": "SELFIE_TOO_BRIGHT",
                "quality": quality,
                "message": "Khuôn mặt bị lóa sáng mạnh. Hãy tránh đèn chiếu thẳng rồi thử lại.",
            }

        challenge_faces = engine.detect(challenge_bgr)
        challenge_face, challenge_multi = _select_primary_face(challenge_faces, challenge_bgr.shape)
        if challenge_face is None:
            return {
                "ok": False,
                "matched": False,
                "code": "LIVENESS_NO_FACE",
                "message": "Không nhận diện được khuôn mặt lúc thực hiện cử động. Vui lòng thử lại.",
            }
        if challenge_multi:
            return {
                "ok": False,
                "matched": False,
                "code": "LIVENESS_MULTIPLE_FACES",
                "message": "Có nhiều hơn một khuôn mặt trong khung hình kiểm tra cử động. Vui lòng thực hiện một mình.",
            }

        selfie_to_challenge = _cosine_similarity(selfie_face.embedding, challenge_face.embedding)
        if selfie_to_challenge < SELFIE_CHALLENGE_THRESHOLD:
            return {
                "ok": False,
                "matched": False,
                "code": "LIVENESS_PERSON_CHANGED",
                "selfieToChallengeSimilarity": round(selfie_to_challenge, 4),
                "message": "Khuôn mặt lúc thực hiện cử động không khớp với ảnh chính diện. Vui lòng không đổi người khi xác thực.",
            }

        similarity = _cosine_similarity(selfie_face.embedding, chip_emb)
        if similarity < threshold:
            logger.info("Selfie-to-chip face mismatch: sim=%.4f threshold=%.2f", similarity, threshold)
            return {
                "ok": False,
                "matched": False,
                "code": "CCCD_FACE_MISMATCH",
                "similarity": round(similarity, 4),
                "selfieToChallengeSimilarity": round(selfie_to_challenge, 4),
                "quality": quality,
                "message": "Khuôn mặt không khớp với ảnh trên thẻ CCCD. Vui lòng dùng đúng thẻ CCCD của chính bạn.",
            }

        return {
            "ok": True,
            "matched": True,
            "similarity": round(similarity, 4),
            "selfieToChallengeSimilarity": round(selfie_to_challenge, 4),
            "quality": quality,
        }
    finally:
        del selfie_raw, challenge_raw, selfie_bgr, challenge_bgr
