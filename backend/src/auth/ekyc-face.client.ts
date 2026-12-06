import {
  Injectable,
  Logger,
  ServiceUnavailableException,
} from "@nestjs/common";
import { ConfigService } from "@nestjs/config";

export type ExtractChipFaceResult =
  | {
      ok: true;
      chipEmbedding: number[];
      frontToChipSimilarity: number;
    }
  | {
      ok: false;
      code: string;
      message: string;
      frontToChipSimilarity?: number;
    };

export type VerifySelfieResult =
  | {
      ok: true;
      matched: true;
      similarity: number;
      selfieToChallengeSimilarity: number;
      quality?: Record<string, unknown>;
    }
  | {
      ok: false;
      matched: false;
      code: string;
      message: string;
      similarity?: number;
      selfieToChallengeSimilarity?: number;
      quality?: Record<string, unknown>;
    };

export type LivenessAction = "TURN_LEFT" | "TURN_RIGHT" | "BLINK" | "SMILE";

@Injectable()
export class EkycFaceClient {
  private readonly logger = new Logger(EkycFaceClient.name);
  private readonly baseUrl: string;
  private readonly secret: string;
  private readonly frontChipThreshold: number;
  private readonly selfieChipThreshold: number;

  constructor(private readonly config: ConfigService) {
    this.baseUrl =
      this.config.get<string>("EKYC_FACE_URL") ?? "http://ekyc-face:8090";
    this.secret = this.config.get<string>("EKYC_FACE_SECRET") ?? "";
    this.frontChipThreshold =
      this.config.get<number>("CCCD_FRONT_CHIP_THRESHOLD") ?? 0.35;
    this.selfieChipThreshold =
      this.config.get<number>("CCCD_FACE_MATCH_THRESHOLD") ?? 0.4;
  }

  private async postJson<T>(path: string, body: unknown): Promise<T> {
    let response: Response;
    try {
      response = await fetch(`${this.baseUrl}${path}`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          ...(this.secret ? { "X-Internal-Secret": this.secret } : {}),
        },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(15000),
      });
    } catch (err) {
      this.logger.error(
        `ekyc-face request ${path} failed: ${err instanceof Error ? err.message : "network error"}`,
      );
      throw new ServiceUnavailableException({
        code: "EKYC_FACE_UNAVAILABLE",
        message:
          "Dịch vụ đối khớp khuôn mặt tạm thời không khả dụng. Vui lòng thử lại sau giây lát.",
      });
    }

    if (!response.ok) {
      this.logger.error(`ekyc-face ${path} returned HTTP ${response.status}`);
      throw new ServiceUnavailableException({
        code: "EKYC_FACE_UNAVAILABLE",
        message:
          "Dịch vụ đối khớp khuôn mặt đang bận. Vui lòng thử lại sau giây lát.",
      });
    }
    return (await response.json()) as T;
  }

  extractChipFace(
    dg2ImageBytes: Buffer,
    frontFaceCropBase64: string,
  ): Promise<ExtractChipFaceResult> {
    return this.postJson<ExtractChipFaceResult>("/extract-chip-face", {
      dg2ImageBase64: dg2ImageBytes.toString("base64"),
      frontFaceCropBase64,
      frontChipThreshold: this.frontChipThreshold,
    });
  }

  verifySelfie(params: {
    chipEmbedding: number[];
    selfieBase64: string;
    challengeFrameBase64: string;
    expectedAction: LivenessAction;
  }): Promise<VerifySelfieResult> {
    return this.postJson<VerifySelfieResult>("/verify-selfie", {
      ...params,
      selfieChipThreshold: this.selfieChipThreshold,
    });
  }
}
