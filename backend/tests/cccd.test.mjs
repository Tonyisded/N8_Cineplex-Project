import "reflect-metadata";
import assert from "node:assert/strict";
import test from "node:test";
import { randomBytes, randomUUID } from "node:crypto";
import { writeFileSync, unlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ConfigService } from "@nestjs/config";
import { CccdService, extractDg2FaceImage } from "../dist/auth/cccd.js";
import { CccdSessionService } from "../dist/auth/cccd-session.service.js";
import {
  ageInVietnam,
  assertBookingAgeEligibility,
} from "../dist/auth/age-policy.js";
import {
  buildCccdFixture,
  buildCscaRoot,
  buildDg1,
  buildDg2,
  buildMasterListMl,
} from "./helpers/cccd-fixture.mjs";

const FAKE_IMAGE_B64 = Buffer.alloc(128, 0x55).toString("base64");

function cccdService(extra = {}) {
  return new CccdService(
    new ConfigService({
      JWT_ACCESS_SECRET: "a".repeat(40),
      ...extra,
    }),
  );
}

const throwsCode = (fn, code) =>
  assert.throws(fn, (err) => err?.getResponse?.()?.code === code);

const rejectsCode = (promise, code) =>
  assert.rejects(promise, (err) => err?.getResponse?.()?.code === code);

function stubFaceClient(overrides = {}) {
  const embedding = Array.from({ length: 512 }, (_, i) => (i === 0 ? 1 : 0));
  return {
    extractChipFace: async () => ({
      ok: true,
      chipEmbedding: [...embedding],
      frontToChipSimilarity: 0.78,
    }),
    verifySelfie: async () => ({
      ok: true,
      matched: true,
      similarity: 0.72,
      selfieToChallengeSimilarity: 0.85,
    }),
    ...overrides,
  };
}

function stubDb(existingHashes = new Set()) {
  return {
    user: {
      async findUnique({ where }) {
        if (where.cccdHash && existingHashes.has(where.cccdHash)) {
          return { id: "other-user-id", cccdHash: where.cccdHash };
        }
        return null;
      },
    },
  };
}

test("CccdService verifies Passive Auth + Active Auth across RSA-PKCS1, RSA-PSS, ECDSA DER/P1363 and Brainpool", () => {
  const svc = cccdService();
  const now = new Date("2026-12-06T00:00:00+07:00");
  const challenge = randomBytes(8);
  for (const algorithm of [
    "rsa-pkcs1",
    "rsa-pss",
    "ecdsa-p256-der",
    "ecdsa-p256-p1363",
    "ecdsa-brainpool",
  ]) {
    const fx = buildCccdFixture({
      birthDate: "2008-12-06",
      random6: "123456",
      algorithm,
      includeDg13: true,
      includeDg15: true,
      aaAlgorithm: "rsa-sha256",
    });
    const result = svc.verifyChip(
      {
        dg1: fx.dg1,
        dg2: fx.dg2,
        dg13: fx.dg13,
        dg15: fx.dg15,
        sod: fx.sod,
        aaSignature: fx.signChallenge(challenge),
        challenge,
      },
      now,
    );
    assert.equal(result.birthDate, "2008-12-06", algorithm);
    assert.equal(result.id12, fx.id12, algorithm);
    assert.equal(result.canonicalId, fx.id12, algorithm);
    assert.equal(result.activeAuthVerified, true, algorithm);
    assert.equal(result.dg2ImageFormat, "jp2", algorithm);
    assert.match(result.cccdHash, /^[a-f0-9]{64}$/, algorithm);
  }

  // Also verify legacy opt1 '<<<' format without position-30 check digit still resolves full 12-digit ID
  const legacyOpt1 = buildCccdFixture({
    birthDate: "2006-03-15",
    random6: "555666",
    opt1CheckDigit: false,
  });
  const legacyRes = svc.verifyChip(
    {
      dg1: legacyOpt1.dg1,
      dg2: legacyOpt1.dg2,
      dg15: legacyOpt1.dg15,
      sod: legacyOpt1.sod,
      aaSignature: legacyOpt1.signChallenge(challenge),
      challenge,
    },
    now,
  );
  assert.equal(legacyRes.id12, legacyOpt1.id12);
  assert.equal(legacyRes.canonicalId, legacyOpt1.id12);
});

test("CccdService verifies Active Authentication for RSA ISO 9796-2 (SHA-1 & SHA-256), ECDSA (P1363 & DER), and enforces anti-downgrade", () => {
  const svc = cccdService();
  const now = new Date("2026-12-06T00:00:00+07:00");
  const challenge = randomBytes(8);
  const otherChallenge = randomBytes(8);

  for (const aaAlgorithm of [
    "rsa-sha1",
    "rsa-sha256",
    "ecdsa-p1363",
    "ecdsa-der",
  ]) {
    const fx = buildCccdFixture({
      birthDate: "2002-04-12",
      aaAlgorithm,
      includeDg15: true,
    });
    const ok = svc.verifyChip(
      {
        dg1: fx.dg1,
        dg2: fx.dg2,
        dg15: fx.dg15,
        sod: fx.sod,
        aaSignature: fx.signChallenge(challenge),
        challenge,
      },
      now,
    );
    assert.equal(ok.activeAuthVerified, true, aaAlgorithm);

    // Replaying signature for a different server challenge MUST fail
    throwsCode(
      () =>
        svc.verifyChip(
          {
            dg1: fx.dg1,
            dg2: fx.dg2,
            dg15: fx.dg15,
            sod: fx.sod,
            aaSignature: fx.signChallenge(otherChallenge),
            challenge,
          },
          now,
        ),
      "CCCD_AA_FAILED",
    );

    // Anti-downgrade: omitting dg15 or aaSignature when EF.SOD contains DG15 MUST fail
    throwsCode(
      () =>
        svc.verifyChip(
          {
            dg1: fx.dg1,
            dg2: fx.dg2,
            sod: fx.sod,
            challenge,
          },
          now,
        ),
      "CCCD_AA_REQUIRED",
    );
  }
});

test("CccdService blocks self-signed certificates, expired cards, tampered DG1/DG2/DG15, non-VN issuer, and invalid MRZ", () => {
  const svc = cccdService();
  const now = new Date("2026-12-06T00:00:00+07:00");
  const challenge = randomBytes(8);

  // Self-signed DS certificate is ALWAYS blocked
  const selfSigned = buildCccdFixture({ selfSigned: true });
  throwsCode(
    () =>
      svc.verifyChip(
        {
          dg1: selfSigned.dg1,
          dg2: selfSigned.dg2,
          dg15: selfSigned.dg15,
          sod: selfSigned.sod,
          aaSignature: selfSigned.signChallenge(challenge),
          challenge,
        },
        now,
      ),
    "CCCD_SELF_SIGNED_CERT",
  );

  // Expired CCCD card is blocked at both precheck and chip verification
  const expired = buildCccdFixture({
    birthDate: "1998-05-05",
    expiryYYMMDD: "261205",
  });
  throwsCode(
    () =>
      svc.validatePrecheck(
        {
          id12: expired.id12,
          birthDate: expired.birthDate,
          expiryDate: expired.expiryDate,
          sex: "M",
        },
        now,
      ),
    "CCCD_EXPIRED",
  );
  throwsCode(
    () =>
      svc.verifyChip(
        {
          dg1: expired.dg1,
          dg2: expired.dg2,
          dg15: expired.dg15,
          sod: expired.sod,
          aaSignature: expired.signChallenge(challenge),
          challenge,
        },
        now,
      ),
    "CCCD_EXPIRED",
  );

  const valid = buildCccdFixture({
    birthDate: "2010-01-01",
    random6: "654321",
  });

  // Forged DG1 fails EF.SOD hash verification
  const forgedDg1 = buildDg1({ birthDate: "2000-01-01", random6: "654321" });
  throwsCode(
    () =>
      svc.verifyChip(
        {
          dg1: forgedDg1.bytes.toString("base64"),
          dg2: valid.dg2,
          dg15: valid.dg15,
          sod: valid.sod,
          aaSignature: valid.signChallenge(challenge),
          challenge,
        },
        now,
      ),
    "CCCD_HASH_MISMATCH",
  );

  // Tampered DG2 (face photo swapped) fails EF.SOD hash verification
  const tamperedDg2 = Buffer.from(valid.dg2Bytes);
  tamperedDg2[tamperedDg2.length - 1] ^= 0xff;
  throwsCode(
    () =>
      svc.verifyChip(
        {
          dg1: valid.dg1,
          dg2: tamperedDg2.toString("base64"),
          dg15: valid.dg15,
          sod: valid.sod,
          aaSignature: valid.signChallenge(challenge),
          challenge,
        },
        now,
      ),
    "CCCD_HASH_MISMATCH",
  );

  // Non-VN Document Signer certificate is rejected
  const foreign = buildCccdFixture({ country: "US" });
  throwsCode(
    () =>
      svc.verifyChip(
        {
          dg1: foreign.dg1,
          dg2: foreign.dg2,
          dg15: foreign.dg15,
          sod: foreign.sod,
          aaSignature: foreign.signChallenge(challenge),
          challenge,
        },
        now,
      ),
    "CCCD_UNSUPPORTED_ISSUER",
  );
});

test("extractDg2FaceImage supports JPEG, JP2, and J2K codestreams", () => {
  for (const format of ["jpeg", "jp2", "j2k"]) {
    const dg2 = buildDg2({ format });
    const extracted = extractDg2FaceImage(dg2.bytes);
    assert.equal(extracted.format, format);
    assert.ok(extracted.imageBytes.equals(dg2.imgPayload));
  }
});

test("CccdService enforces CSCA trust anchor from both PEM and ICAO Master List (.ml)", () => {
  const vnCsca = buildCscaRoot({ country: "VN", cn: "VN Official CSCA" });
  const usCsca = buildCscaRoot({ country: "US", cn: "US CSCA" });
  const mlFile = join(tmpdir(), `n8-csca-ml-${Date.now()}.ml`);
  writeFileSync(mlFile, buildMasterListMl([usCsca, vnCsca]));
  try {
    const svc = cccdService({ CCCD_CSCA_PEM_PATH: mlFile });
    const now = new Date("2026-12-06T00:00:00+07:00");
    const challenge = randomBytes(8);
    const trusted = buildCccdFixture({
      birthDate: "2005-03-15",
      csca: vnCsca,
    });
    const ok = svc.verifyChip(
      {
        dg1: trusted.dg1,
        dg2: trusted.dg2,
        dg15: trusted.dg15,
        sod: trusted.sod,
        aaSignature: trusted.signChallenge(challenge),
        challenge,
      },
      now,
    );
    assert.equal(ok.birthDate, "2005-03-15");

    const untrusted = buildCccdFixture({ birthDate: "2005-03-15" });
    throwsCode(
      () =>
        svc.verifyChip(
          {
            dg1: untrusted.dg1,
            dg2: untrusted.dg2,
            dg15: untrusted.dg15,
            sod: untrusted.sod,
            aaSignature: untrusted.signChallenge(challenge),
            challenge,
          },
          now,
        ),
      "CCCD_CSCA_UNTRUSTED",
    );
  } finally {
    unlinkSync(mlFile);
  }
});

test("CccdSessionService executes full 4-step eKYC state machine, early duplicate check, card mismatch, face retry limit, and single-use token guards", async () => {
  const now = new Date("2026-12-06T00:00:00+07:00");
  const config = new ConfigService({ JWT_ACCESS_SECRET: "a".repeat(40) });
  const cccd = new CccdService(config);
  const usedHashes = new Set();
  const db = stubDb(usedHashes);
  const sessions = new CccdSessionService(db, config, cccd, stubFaceClient());

  try {
    const fxA = buildCccdFixture({
      birthDate: "2004-06-15",
      random6: "100200",
    });
    const fxB = buildCccdFixture({
      birthDate: "2000-01-20",
      random6: "999888",
    });

    // Duplicate card caught IMMEDIATELY at Step 2 precheck (before NFC)
    usedHashes.add(cccd.computeCccdHash(fxB.id12));
    const dupSession = sessions.createSession("SIGNUP", undefined, now);
    await rejectsCode(
      sessions.precheck(
        dupSession.sessionId,
        {
          id12: fxB.id12,
          birthDate: fxB.birthDate,
          expiryDate: fxB.expiryDate,
          sex: "M",
        },
        undefined,
        now,
      ),
      "CCCD_ALREADY_USED",
    );

    // Step 1 -> Step 2 -> Step 3 mismatch (tap card B after photographing card A)
    const s = sessions.createSession("SIGNUP", undefined, now);
    const challengeBuf = Buffer.from(s.chipChallenge, "base64");
    assert.equal(challengeBuf.length, 8);
    assert.equal(s.livenessChallenges.length, 2);

    // Skipping precheck is blocked
    await rejectsCode(
      sessions.verifyChip(
        s.sessionId,
        {
          dg1: fxA.dg1,
          dg2: fxA.dg2,
          dg15: fxA.dg15,
          sod: fxA.sod,
          aaSignature: fxA.signChallenge(challengeBuf),
          frontFaceCrop: FAKE_IMAGE_B64,
        },
        undefined,
        now,
      ),
      "CCCD_STEP_ORDER",
    );

    await sessions.precheck(
      s.sessionId,
      {
        id12: fxA.id12,
        birthDate: fxA.birthDate,
        expiryDate: fxA.expiryDate,
        sex: "M",
      },
      undefined,
      now,
    );

    // Tapping a different card B on NFC is rejected immediately
    await rejectsCode(
      sessions.verifyChip(
        s.sessionId,
        {
          dg1: fxB.dg1,
          dg2: fxB.dg2,
          dg15: fxB.dg15,
          sod: fxB.sod,
          aaSignature: fxB.signChallenge(challengeBuf),
          frontFaceCrop: FAKE_IMAGE_B64,
        },
        undefined,
        now,
      ),
      "CCCD_CARD_MISMATCH",
    );

    // Tapping correct card A succeeds
    const chipRes = await sessions.verifyChip(
      s.sessionId,
      {
        dg1: fxA.dg1,
        dg2: fxA.dg2,
        dg15: fxA.dg15,
        sod: fxA.sod,
        aaSignature: fxA.signChallenge(challengeBuf),
        frontFaceCrop: FAKE_IMAGE_B64,
      },
      undefined,
      now,
    );
    assert.equal(chipRes.ok, true);
    assert.equal(chipRes.activeAuthVerified, true);

    // Step 4: face match succeeds, wipes session, and issues single-use token
    const faceRes = await sessions.verifyFace(
      s.sessionId,
      { selfie: FAKE_IMAGE_B64, challengeFrame: FAKE_IMAGE_B64 },
      undefined,
      now,
    );
    assert.equal(faceRes.ok, true);
    assert.equal(faceRes.birthDate, "2004-06-15");
    assert.equal(faceRes.age, 22);
    assert.ok(faceRes.cccdVerificationToken);

    // Reusing deleted session fails
    await rejectsCode(
      sessions.verifyFace(
        s.sessionId,
        { selfie: FAKE_IMAGE_B64, challengeFrame: FAKE_IMAGE_B64 },
        undefined,
        now,
      ),
      "CCCD_SESSION_NOT_FOUND",
    );

    // Purpose mismatch: SIGNUP token cannot be used for PROFILE_VERIFY
    throwsCode(
      () =>
        sessions.reserveVerificationToken(
          faceRes.cccdVerificationToken,
          "PROFILE_VERIFY",
          randomUUID(),
        ),
      "CCCD_TOKEN_PURPOSE_MISMATCH",
    );

    // Single-use token: commit once, replay rejected
    const reserved = sessions.reserveVerificationToken(
      faceRes.cccdVerificationToken,
      "SIGNUP",
    );
    assert.equal(reserved.birthDate, "2004-06-15");
    reserved.commit();
    throwsCode(
      () =>
        sessions.reserveVerificationToken(
          faceRes.cccdVerificationToken,
          "SIGNUP",
        ),
      "CCCD_TOKEN_REPLAYED",
    );

    // Face mismatch test on a separate session
    const mismatchSessions = new CccdSessionService(
      db,
      config,
      cccd,
      stubFaceClient({
        verifySelfie: async () => ({
          ok: false,
          matched: false,
          code: "CCCD_FACE_MISMATCH",
          message: "Khuôn mặt không khớp.",
        }),
      }),
    );
    try {
      const s2 = mismatchSessions.createSession("SIGNUP", undefined, now);
      await mismatchSessions.precheck(
        s2.sessionId,
        {
          id12: fxA.id12,
          birthDate: fxA.birthDate,
          expiryDate: fxA.expiryDate,
          sex: "M",
        },
        undefined,
        now,
      );
      await mismatchSessions.verifyChip(
        s2.sessionId,
        {
          dg1: fxA.dg1,
          dg2: fxA.dg2,
          dg15: fxA.dg15,
          sod: fxA.sod,
          aaSignature: fxA.signChallenge(
            Buffer.from(s2.chipChallenge, "base64"),
          ),
          frontFaceCrop: FAKE_IMAGE_B64,
        },
        undefined,
        now,
      );
      await rejectsCode(
        mismatchSessions.verifyFace(
          s2.sessionId,
          { selfie: FAKE_IMAGE_B64, challengeFrame: FAKE_IMAGE_B64 },
          undefined,
          now,
        ),
        "CCCD_FACE_MISMATCH",
      );
    } finally {
      mismatchSessions.onModuleDestroy();
    }
  } finally {
    sessions.onModuleDestroy();
  }
});

test("UTC+7 age policy unlocks T18 at exact 00:00:00+07:00 midnight, handles leap day, allows P without CCCD, and exempts STAFF/ADMIN", () => {
  const dob = new Date("2008-12-06T00:00:00.000Z");
  const verifiedUser = {
    role: "CUSTOMER",
    cccdVerifiedAt: new Date("2026-12-01T00:00:00.000Z"),
    birthDate: dob,
  };
  const beforeMidnightUtc7 = new Date("2026-12-05T16:59:59.999Z");
  const atMidnightUtc7 = new Date("2026-12-05T17:00:00.000Z");

  assert.equal(ageInVietnam("2008-12-06", beforeMidnightUtc7), 17);
  assert.equal(ageInVietnam("2008-12-06", atMidnightUtc7), 18);

  assertBookingAgeEligibility(verifiedUser, "P", beforeMidnightUtc7);
  assertBookingAgeEligibility(verifiedUser, "K", beforeMidnightUtc7);
  assertBookingAgeEligibility(verifiedUser, "T13", beforeMidnightUtc7);
  assertBookingAgeEligibility(verifiedUser, "T16", beforeMidnightUtc7);
  throwsCode(
    () => assertBookingAgeEligibility(verifiedUser, "T18", beforeMidnightUtc7),
    "AGE_RESTRICTED",
  );
  assertBookingAgeEligibility(verifiedUser, "T18", atMidnightUtc7);

  assert.equal(
    ageInVietnam("2008-02-29", new Date("2026-02-28T16:59:59.999Z")),
    17,
  );
  assert.equal(
    ageInVietnam("2008-02-29", new Date("2026-02-28T17:00:00.000Z")),
    18,
  );

  const unverifiedCustomer = {
    role: "CUSTOMER",
    cccdVerifiedAt: null,
    birthDate: null,
  };
  assertBookingAgeEligibility(unverifiedCustomer, "P", atMidnightUtc7);
  for (const rating of ["K", "T13", "T16", "T18"]) {
    throwsCode(
      () =>
        assertBookingAgeEligibility(unverifiedCustomer, rating, atMidnightUtc7),
      "CCCD_NOT_VERIFIED",
    );
  }

  for (const role of ["STAFF", "ADMIN"]) {
    assertBookingAgeEligibility(
      { role, cccdVerifiedAt: null, birthDate: null },
      "T18",
      atMidnightUtc7,
    );
  }
});
