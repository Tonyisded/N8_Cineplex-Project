import base64
import io
import os
import unittest

import numpy as np
from fastapi.testclient import TestClient
from PIL import Image, ImageDraw

os.environ["EKYC_SKIP_MODEL_INIT"] = "true"
os.environ["EKYC_FACE_SECRET"] = "test-secret-0123456789abcdef"

import app as ekyc_app  # noqa: E402


def _make_textured_image(
    width: int = 480,
    height: int = 480,
    bg: int = 128,
    shift: int = 0,
    blur_flat: bool = False,
    fmt: str = "JPEG",
) -> str:
    img = Image.new("RGB", (width, height), (bg, bg, bg))
    if not blur_flat:
        draw = ImageDraw.Draw(img)
        for i in range(0, width, 16):
            color = max(0, min(255, bg + (40 if ((i + shift) // 16) % 2 == 0 else -40)))
            draw.line([(i, 0), (i, height)], fill=(color, color, color), width=3)
            draw.line([(0, i), (width, i)], fill=(color, color, color), width=3)
        draw.rectangle(
            [width // 4 + shift, height // 4, 3 * width // 4 + shift, 3 * height // 4],
            outline=(220, 220, 220),
            width=4,
        )
    buf = io.BytesIO()
    img.save(buf, format=fmt)
    return base64.b64encode(buf.getvalue()).decode("ascii")


def _unit_vec(seed: int) -> np.ndarray:
    rng = np.random.default_rng(seed)
    v = rng.standard_normal(512).astype(np.float32)
    return v / np.linalg.norm(v)


class StubFaceEngine:
    def __init__(self, mode: str = "match"):
        self.mode = mode
        self.calls = 0
        self.vec_a = _unit_vec(1)
        self.vec_b = _unit_vec(2)
        self.vec_a_near = (0.95 * self.vec_a + 0.31 * self.vec_b).astype(np.float32)
        self.vec_a_near /= np.linalg.norm(self.vec_a_near)

    def detect(self, bgr: np.ndarray):
        self.calls += 1
        h, w = bgr.shape[:2]
        box = (w * 0.2, h * 0.2, w * 0.8, h * 0.8)
        if self.mode == "no_face":
            return []
        if self.mode == "multi_face":
            return [
                ekyc_app.DetectedFace(bbox=(w * 0.1, h * 0.2, w * 0.45, h * 0.7), det_score=0.99, embedding=self.vec_a),
                ekyc_app.DetectedFace(bbox=(w * 0.55, h * 0.2, w * 0.9, h * 0.7), det_score=0.98, embedding=self.vec_b),
            ]
        if self.mode == "front_mismatch":
            emb = self.vec_a if self.calls == 1 else self.vec_b
            return [ekyc_app.DetectedFace(bbox=box, det_score=0.99, embedding=emb)]
        if self.mode == "selfie_mismatch":
            return [ekyc_app.DetectedFace(bbox=box, det_score=0.99, embedding=self.vec_b)]
        if self.mode == "person_changed":
            emb = self.vec_a if self.calls == 1 else self.vec_b
            return [ekyc_app.DetectedFace(bbox=box, det_score=0.99, embedding=emb)]
        emb = self.vec_a if self.calls % 2 == 1 else self.vec_a_near
        return [ekyc_app.DetectedFace(bbox=box, det_score=0.99, embedding=emb)]


class EkycFaceAppTests(unittest.TestCase):
    HEADERS = {"X-Internal-Secret": "test-secret-0123456789abcdef"}

    def setUp(self):
        self.engine = StubFaceEngine("match")
        ekyc_app.set_face_engine(self.engine)
        self.client = TestClient(ekyc_app.app)

    def test_health_and_secret_guard(self):
        r = self.client.get("/health")
        self.assertEqual(r.status_code, 200)
        self.assertTrue(r.json()["ready"])

        unauth = self.client.post(
            "/extract-chip-face",
            json={"dg2ImageBase64": _make_textured_image(), "frontFaceCropBase64": _make_textured_image()},
        )
        self.assertEqual(unauth.status_code, 401)

    def test_extract_chip_face_supports_jpeg2000_and_matches(self):
        jp2_b64 = _make_textured_image(240, 320, fmt="JPEG2000")
        front_b64 = _make_textured_image(300, 360, fmt="JPEG")
        r = self.client.post(
            "/extract-chip-face",
            headers=self.HEADERS,
            json={"dg2ImageBase64": jp2_b64, "frontFaceCropBase64": front_b64},
        )
        self.assertEqual(r.status_code, 200)
        body = r.json()
        self.assertTrue(body["ok"])
        self.assertEqual(len(body["chipEmbedding"]), 512)
        self.assertGreater(body["frontToChipSimilarity"], 0.8)

    def test_extract_chip_face_rejects_mismatch(self):
        ekyc_app.set_face_engine(StubFaceEngine("front_mismatch"))
        r = self.client.post(
            "/extract-chip-face",
            headers=self.HEADERS,
            json={"dg2ImageBase64": _make_textured_image(), "frontFaceCropBase64": _make_textured_image()},
        )
        self.assertEqual(r.status_code, 200)
        self.assertFalse(r.json()["ok"])
        self.assertEqual(r.json()["code"], "FRONT_CHIP_FACE_MISMATCH")

    def test_verify_selfie_passes_valid_pair(self):
        r = self.client.post(
            "/verify-selfie",
            headers=self.HEADERS,
            json={
                "chipEmbedding": self.engine.vec_a.tolist(),
                "selfieBase64": _make_textured_image(480, 480, bg=130, shift=0),
                "challengeFrameBase64": _make_textured_image(480, 480, bg=130, shift=24),
                "expectedAction": "TURN_LEFT",
            },
        )
        self.assertEqual(r.status_code, 200)
        body = r.json()
        self.assertTrue(body["ok"])
        self.assertTrue(body["matched"])
        self.assertGreater(body["similarity"], 0.9)

    def test_verify_selfie_rejects_duplicate_and_blur_and_dark_and_multi_and_mismatch(self):
        same = _make_textured_image(480, 480, bg=130)
        dup = self.client.post(
            "/verify-selfie",
            headers=self.HEADERS,
            json={
                "chipEmbedding": self.engine.vec_a.tolist(),
                "selfieBase64": same,
                "challengeFrameBase64": same,
                "expectedAction": "BLINK",
            },
        )
        self.assertEqual(dup.json()["code"], "LIVENESS_DUPLICATE_FRAME")

        blur = self.client.post(
            "/verify-selfie",
            headers=self.HEADERS,
            json={
                "chipEmbedding": self.engine.vec_a.tolist(),
                "selfieBase64": _make_textured_image(480, 480, bg=130, blur_flat=True),
                "challengeFrameBase64": _make_textured_image(480, 480, bg=130, shift=16),
                "expectedAction": "SMILE",
            },
        )
        self.assertEqual(blur.json()["code"], "SELFIE_BLURRY")

        dark = self.client.post(
            "/verify-selfie",
            headers=self.HEADERS,
            json={
                "chipEmbedding": self.engine.vec_a.tolist(),
                "selfieBase64": _make_textured_image(480, 480, bg=18, shift=0),
                "challengeFrameBase64": _make_textured_image(480, 480, bg=120, shift=20),
                "expectedAction": "TURN_RIGHT",
            },
        )
        self.assertEqual(dark.json()["code"], "SELFIE_TOO_DARK")

        ekyc_app.set_face_engine(StubFaceEngine("multi_face"))
        multi = self.client.post(
            "/verify-selfie",
            headers=self.HEADERS,
            json={
                "chipEmbedding": self.engine.vec_a.tolist(),
                "selfieBase64": _make_textured_image(480, 480, bg=130, shift=0),
                "challengeFrameBase64": _make_textured_image(480, 480, bg=130, shift=24),
                "expectedAction": "TURN_LEFT",
            },
        )
        self.assertEqual(multi.json()["code"], "SELFIE_MULTIPLE_FACES")

        ekyc_app.set_face_engine(StubFaceEngine("selfie_mismatch"))
        mismatch = self.client.post(
            "/verify-selfie",
            headers=self.HEADERS,
            json={
                "chipEmbedding": self.engine.vec_a.tolist(),
                "selfieBase64": _make_textured_image(480, 480, bg=130, shift=0),
                "challengeFrameBase64": _make_textured_image(480, 480, bg=130, shift=24),
                "expectedAction": "TURN_LEFT",
            },
        )
        self.assertEqual(mismatch.json()["code"], "CCCD_FACE_MISMATCH")


if __name__ == "__main__":
    unittest.main()
