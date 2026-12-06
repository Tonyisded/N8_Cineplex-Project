import {
  BadRequestException,
  ConflictException,
  ForbiddenException,
  Injectable,
  OnModuleDestroy,
  ServiceUnavailableException,
  UnauthorizedException,
} from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import { JwtService } from "@nestjs/jwt";
import { createHmac, randomBytes, randomInt, randomUUID } from "node:crypto";
import type { User } from "../generated/prisma/client.js";
import { PrismaService } from "../prisma.service.js";
import { ageInVietnam } from "./age-policy.js";
import { CccdService, type ValidatedPrecheck } from "./cccd.js";
import { EkycFaceClient, type LivenessAction } from "./ekyc-face.client.js";

export type CccdSessionPurpose = "SIGNUP" | "PROFILE_VERIFY";

type SessionRecord = {
  id: string;
  purpose: CccdSessionPurpose;
  userId?: string;
  createdAt: number;
  expiresAt: number;
  stage: "CREATED" | "PRECHECKED" | "CHIP_VERIFIED";
  chipChallenge: Buffer;
  livenessChallenges: [LivenessAction, LivenessAction];
  precheckAttempts: number;
  chipAttempts: number;
  faceAttempts: number;
  precheck?: ValidatedPrecheck;
  chipEmbedding?: number[];
  verifiedBirthDate?: string;
  verifiedCccdHash?: string;
};

type VerificationTokenClaims = {
  purpose: CccdSessionPurpose;
  userId?: string;
  birthDate: string;
  cccdHash: string;
  jti: string;
  exp: number;
};

export type ReservedCccdToken = {
  birthDate: string;
  cccdHash: string;
  commit: () => void;
  release: () => void;
};

const MAX_SESSIONS = 2000;
const SESSION_TTL_MS = 3 * 60 * 1000;
const TOKEN_TTL_SECONDS = 5 * 60;
const MAX_PRECHECK_ATTEMPTS = 2;
const MAX_CHIP_ATTEMPTS = 3;
const MAX_FACE_ATTEMPTS = 3;

const HEAD_ACTIONS: LivenessAction[] = ["TURN_LEFT", "TURN_RIGHT"];
const EXPR_ACTIONS: LivenessAction[] = ["BLINK", "SMILE"];

@Injectable()
export class CccdSessionService implements OnModuleDestroy {
  private readonly jwt = new JwtService();
  private readonly sessions = new Map<string, SessionRecord>();
  private readonly usedJtis = new Map<string, number>();
  private readonly inflightJtis = new Set<string>();
  private readonly tokenSecret: string;
  private readonly cleanupTimer: NodeJS.Timeout;

  constructor(
    private readonly db: PrismaService,
    private readonly config: ConfigService,
    private readonly cccd: CccdService,
    private readonly faceClient: EkycFaceClient,
  ) {
    this.tokenSecret = createHmac(
      "sha256",
      this.config.getOrThrow<string>("JWT_ACCESS_SECRET"),
    )
      .update("n8-cineplex:cccd-verification-token:v1")
      .digest("hex");
    this.cleanupTimer = setInterval(() => this.pruneExpired(), 30_000);
    this.cleanupTimer.unref();
  }

  onModuleDestroy(): void {
    clearInterval(this.cleanupTimer);
    for (const session of this.sessions.values()) {
      this.wipeSession(session);
    }
    this.sessions.clear();
    this.usedJtis.clear();
    this.inflightJtis.clear();
  }

  private wipeSession(session: SessionRecord): void {
    session.chipChallenge.fill(0);
    if (session.chipEmbedding) {
      session.chipEmbedding.fill(0);
      session.chipEmbedding = undefined;
    }
  }

  private deleteSession(id: string): void {
    const existing = this.sessions.get(id);
    if (existing) {
      this.wipeSession(existing);
      this.sessions.delete(id);
    }
  }

  private pruneExpired(nowMs = Date.now()): void {
    for (const [id, session] of this.sessions.entries()) {
      if (session.expiresAt <= nowMs) {
        this.wipeSession(session);
        this.sessions.delete(id);
      }
    }
    for (const [jti, expMs] of this.usedJtis.entries()) {
      if (expMs <= nowMs) {
        this.usedJtis.delete(jti);
      }
    }
  }

  private requireSession(
    sessionId: string,
    user: User | undefined,
    nowMs = Date.now(),
  ): SessionRecord {
    const session = this.sessions.get(sessionId);
    if (!session) {
      throw new BadRequestException({
        code: "CCCD_SESSION_NOT_FOUND",
        message:
          "Phiên xác thực CCCD không tồn tại hoặc đã hết hạn. Vui lòng bắt đầu lại.",
      });
    }
    if (session.expiresAt <= nowMs) {
      this.deleteSession(sessionId);
      throw new BadRequestException({
        code: "CCCD_SESSION_EXPIRED",
        message:
          "Phiên xác thực CCCD đã hết hạn (quá 3 phút). Vui lòng thực hiện lại.",
      });
    }
    if (session.purpose === "PROFILE_VERIFY") {
      if (!user) {
        throw new UnauthorizedException({
          code: "AUTH_REQUIRED",
          message: "Vui lòng đăng nhập.",
        });
      }
      if (user.id !== session.userId) {
        throw new ForbiddenException({
          code: "CCCD_SESSION_FORBIDDEN",
          message: "Phiên xác thực không thuộc về tài khoản hiện tại.",
        });
      }
    }
    return session;
  }

  createSession(purpose: CccdSessionPurpose, user?: User, now = new Date()) {
    if (purpose === "PROFILE_VERIFY") {
      if (!user) {
        throw new UnauthorizedException({
          code: "AUTH_REQUIRED",
          message: "Vui lòng đăng nhập để xác thực CCCD cho tài khoản.",
        });
      }
      if (user.role !== "CUSTOMER") {
        throw new ForbiddenException({
          code: "ROLE_FORBIDDEN",
          message: "Tài khoản nhân viên/quản trị không cần xác thực CCCD.",
        });
      }
      if (!user.emailVerifiedAt) {
        throw new ForbiddenException({
          code: "EMAIL_NOT_VERIFIED",
          message: "Hãy xác minh email trước khi xác thực CCCD.",
        });
      }
      if (user.cccdVerifiedAt && user.birthDate) {
        throw new ConflictException({
          code: "CCCD_ALREADY_VERIFIED",
          message:
            "Tài khoản này đã xác thực độ tuổi bằng CCCD và không thể thay đổi.",
        });
      }
    }

    const nowMs = now.getTime();
    this.pruneExpired(nowMs);
    if (this.sessions.size >= MAX_SESSIONS) {
      throw new ServiceUnavailableException({
        code: "EKYC_BUSY",
        message: "Hệ thống xác thực đang bận. Vui lòng thử lại sau giây lát.",
      });
    }

    const id = randomUUID();
    const chipChallenge = randomBytes(8);
    const livenessChallenges: [LivenessAction, LivenessAction] = [
      HEAD_ACTIONS[randomInt(HEAD_ACTIONS.length)],
      EXPR_ACTIONS[randomInt(EXPR_ACTIONS.length)],
    ];

    this.sessions.set(id, {
      id,
      purpose,
      userId: purpose === "PROFILE_VERIFY" ? user!.id : undefined,
      createdAt: nowMs,
      expiresAt: nowMs + SESSION_TTL_MS,
      stage: "CREATED",
      chipChallenge,
      livenessChallenges,
      precheckAttempts: 0,
      chipAttempts: 0,
      faceAttempts: 0,
    });

    return {
      sessionId: id,
      purpose,
      expiresInSeconds: Math.floor(SESSION_TTL_MS / 1000),
      chipChallenge: chipChallenge.toString("base64"),
      livenessChallenges,
    };
  }

  async precheck(
    sessionId: string,
    input: {
      id12: string;
      birthDate: string;
      expiryDate: string;
      sex: "M" | "F";
    },
    user?: User,
    now = new Date(),
  ) {
    const session = this.requireSession(sessionId, user, now.getTime());
    session.precheckAttempts += 1;
    if (session.precheckAttempts > MAX_PRECHECK_ATTEMPTS) {
      this.deleteSession(sessionId);
      throw new BadRequestException({
        code: "CCCD_MAX_ATTEMPTS",
        message:
          "Bạn đã thử kiểm tra thẻ quá số lần cho phép. Vui lòng bắt đầu lại.",
      });
    }

    const validated = this.cccd.validatePrecheck(input, now);

    const existing = await this.db.user.findUnique({
      where: { cccdHash: validated.cccdHash },
    });
    if (existing && existing.id !== session.userId) {
      throw new ConflictException({
        code: "CCCD_ALREADY_USED",
        message: "Thẻ CCCD này đã được sử dụng cho một tài khoản khác.",
      });
    }

    session.precheck = validated;
    session.stage = "PRECHECKED";

    return {
      ok: true,
      sessionId: session.id,
      chipChallenge: session.chipChallenge.toString("base64"),
      livenessChallenges: session.livenessChallenges,
    };
  }

  async verifyChip(
    sessionId: string,
    input: {
      dg1: string;
      dg2: string;
      sod: string;
      dg13?: string;
      dg15?: string;
      aaSignature?: string;
      frontFaceCrop: string;
    },
    user?: User,
    now = new Date(),
  ) {
    const session = this.requireSession(sessionId, user, now.getTime());
    if (session.stage === "CREATED" || !session.precheck) {
      throw new BadRequestException({
        code: "CCCD_STEP_ORDER",
        message:
          "Vui lòng chụp và kiểm tra hợp lệ mặt trước và mặt sau thẻ CCCD trước khi quét chip NFC.",
      });
    }

    session.chipAttempts += 1;
    if (session.chipAttempts > MAX_CHIP_ATTEMPTS) {
      this.deleteSession(sessionId);
      throw new BadRequestException({
        code: "CCCD_MAX_ATTEMPTS",
        message:
          "Quét chip NFC vượt quá số lần thử cho phép. Vui lòng bắt đầu lại.",
      });
    }

    const chip = this.cccd.verifyChip(
      {
        dg1: input.dg1,
        dg2: input.dg2,
        sod: input.sod,
        dg13: input.dg13,
        dg15: input.dg15,
        aaSignature: input.aaSignature,
        challenge: session.chipChallenge,
      },
      now,
    );

    try {
      const idMatches = chip.id12
        ? chip.id12 === session.precheck.id12
        : session.precheck.id12.endsWith(chip.docNumber);
      if (
        !idMatches ||
        chip.birthDate !== session.precheck.birthDate ||
        chip.expiryDate !== session.precheck.expiryDate
      ) {
        throw new BadRequestException({
          code: "CCCD_CARD_MISMATCH",
          message:
            "Thẻ CCCD vừa áp NFC không khớp với ảnh mặt trước và mặt sau đã chụp. Hãy áp đúng thẻ bạn vừa chụp.",
        });
      }

      const existing = await this.db.user.findUnique({
        where: { cccdHash: chip.cccdHash },
      });
      if (existing && existing.id !== session.userId) {
        throw new ConflictException({
          code: "CCCD_ALREADY_USED",
          message: "Thẻ CCCD này đã được sử dụng cho một tài khoản khác.",
        });
      }

      const faceExtraction = await this.faceClient.extractChipFace(
        chip.dg2ImageBytes,
        input.frontFaceCrop,
      );
      if (!faceExtraction.ok) {
        throw new BadRequestException({
          code: faceExtraction.code,
          message: faceExtraction.message,
        });
      }

      session.chipEmbedding = faceExtraction.chipEmbedding;
      session.verifiedBirthDate = chip.birthDate;
      session.verifiedCccdHash = chip.cccdHash;
      session.stage = "CHIP_VERIFIED";

      return {
        ok: true,
        sessionId: session.id,
        livenessChallenges: session.livenessChallenges,
        activeAuthVerified: chip.activeAuthVerified,
      };
    } finally {
      chip.dg2ImageBytes.fill(0);
    }
  }

  async verifyFace(
    sessionId: string,
    input: {
      selfie: string;
      challengeFrame: string;
    },
    user?: User,
    now = new Date(),
  ) {
    const session = this.requireSession(sessionId, user, now.getTime());
    if (
      session.stage !== "CHIP_VERIFIED" ||
      !session.chipEmbedding ||
      !session.verifiedBirthDate ||
      !session.verifiedCccdHash
    ) {
      throw new BadRequestException({
        code: "CCCD_STEP_ORDER",
        message:
          "Vui lòng hoàn tất quét chip NFC CCCD trước khi xác thực khuôn mặt.",
      });
    }

    session.faceAttempts += 1;
    if (session.faceAttempts > MAX_FACE_ATTEMPTS) {
      this.deleteSession(sessionId);
      throw new BadRequestException({
        code: "CCCD_MAX_ATTEMPTS",
        message:
          "Bạn đã thử xác thực khuôn mặt quá 3 lần. Vui lòng bắt đầu lại phiên mới.",
      });
    }

    const result = await this.faceClient.verifySelfie({
      chipEmbedding: session.chipEmbedding,
      selfieBase64: input.selfie,
      challengeFrameBase64: input.challengeFrame,
      expectedAction: session.livenessChallenges[0],
    });

    if (!result.ok || !result.matched) {
      const remaining = Math.max(0, MAX_FACE_ATTEMPTS - session.faceAttempts);
      if (remaining === 0) {
        this.deleteSession(sessionId);
      }
      throw new BadRequestException({
        code: result.code,
        message: result.message,
        remainingAttempts: remaining,
      });
    }

    const birthDate = session.verifiedBirthDate;
    const cccdHash = session.verifiedCccdHash;
    const purpose = session.purpose;
    const userId = session.userId;

    // Immediately erase all biometric data and close the session.
    this.deleteSession(sessionId);

    const token = this.jwt.sign(
      {
        purpose,
        ...(userId ? { userId } : {}),
        birthDate,
        cccdHash,
      },
      {
        secret: this.tokenSecret,
        algorithm: "HS256",
        issuer: "n8-cineplex",
        audience: "cccd-verified",
        expiresIn: TOKEN_TTL_SECONDS,
        jwtid: randomUUID(),
      },
    );

    return {
      ok: true,
      cccdVerificationToken: token,
      birthDate,
      age: ageInVietnam(birthDate, now),
      expiresInSeconds: TOKEN_TTL_SECONDS,
    };
  }

  reserveVerificationToken(
    token: string,
    expectedPurpose: CccdSessionPurpose,
    expectedUserId?: string,
  ): ReservedCccdToken {
    let claims: VerificationTokenClaims;
    try {
      claims = this.jwt.verify<VerificationTokenClaims>(token, {
        secret: this.tokenSecret,
        algorithms: ["HS256"],
        issuer: "n8-cineplex",
        audience: "cccd-verified",
      });
    } catch {
      throw new UnauthorizedException({
        code: "CCCD_TOKEN_INVALID",
        message:
          "Phiên xác thực CCCD không hợp lệ hoặc đã hết hạn. Vui lòng quét lại CCCD và khuôn mặt.",
      });
    }

    if (claims.purpose !== expectedPurpose) {
      throw new ForbiddenException({
        code: "CCCD_TOKEN_PURPOSE_MISMATCH",
        message: "Mã xác thực CCCD không dùng được cho thao tác này.",
      });
    }
    if (
      expectedPurpose === "PROFILE_VERIFY" &&
      (!expectedUserId || claims.userId !== expectedUserId)
    ) {
      throw new ForbiddenException({
        code: "CCCD_TOKEN_USER_MISMATCH",
        message: "Mã xác thực CCCD không thuộc về tài khoản này.",
      });
    }
    if (
      typeof claims.jti !== "string" ||
      !claims.jti ||
      !/^\d{4}-\d{2}-\d{2}$/.test(claims.birthDate ?? "") ||
      !/^[a-f0-9]{64}$/.test(claims.cccdHash ?? "")
    ) {
      throw new UnauthorizedException({
        code: "CCCD_TOKEN_INVALID",
        message: "Dữ liệu mã xác thực CCCD không hợp lệ.",
      });
    }

    const nowMs = Date.now();
    this.pruneExpired(nowMs);
    if (this.usedJtis.has(claims.jti) || this.inflightJtis.has(claims.jti)) {
      throw new UnauthorizedException({
        code: "CCCD_TOKEN_REPLAYED",
        message:
          "Mã xác thực CCCD này đã được sử dụng. Vui lòng thực hiện xác thực lại.",
      });
    }

    this.inflightJtis.add(claims.jti);
    const expMs = Math.max(nowMs + 60_000, (claims.exp ?? 0) * 1000);
    let finalized = false;

    return {
      birthDate: claims.birthDate,
      cccdHash: claims.cccdHash,
      commit: () => {
        if (finalized) return;
        finalized = true;
        this.inflightJtis.delete(claims.jti);
        this.usedJtis.set(claims.jti, expMs);
      },
      release: () => {
        if (finalized) return;
        finalized = true;
        this.inflightJtis.delete(claims.jti);
      },
    };
  }
}
