import "reflect-metadata";
import assert from "node:assert/strict";
import test from "node:test";
import { writeFileSync, unlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ConfigService } from "@nestjs/config";
import { CccdService } from "../dist/auth/cccd.js";
import {
  ageInVietnam,
  assertBookingAgeEligibility,
} from "../dist/auth/age-policy.js";
import {
  buildCccdFixture,
  buildCscaRoot,
  buildDg1,
} from "./helpers/cccd-fixture.mjs";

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

test("CccdService verifies genuine Passive Auth payloads across RSA-PKCS1, RSA-PSS, ECDSA DER/P1363 and Brainpool", () => {
  const svc = cccdService();
  const now = new Date("2026-12-06T00:00:00+07:00");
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
    });
    const result = svc.verify({ dg1: fx.dg1, sod: fx.sod }, now);
    assert.equal(result.birthDate, "2008-12-06", algorithm);
    assert.match(result.cccdHash, /^[a-f0-9]{64}$/, algorithm);
  }
});

test("CccdService resolves 19xx vs 20xx century deterministically via Vietnamese 12-digit ID", () => {
  const svc = cccdService();
  const now = new Date("2026-12-06T00:00:00+07:00");
  const born1995 = buildCccdFixture({
    birthDate: "1995-05-10",
    random6: "111222",
  });
  const born2010 = buildCccdFixture({
    birthDate: "2010-08-20",
    random6: "333444",
  });
  assert.equal(
    svc.verify({ dg1: born1995.dg1, sod: born1995.sod }, now).birthDate,
    "1995-05-10",
  );
  assert.equal(
    svc.verify({ dg1: born2010.dg1, sod: born2010.sod }, now).birthDate,
    "2010-08-20",
  );
});

test("CccdService rejects tampered DG1, tampered SOD signature, non-VN issuer, and invalid MRZ", () => {
  const svc = cccdService();
  const now = new Date("2026-12-06T00:00:00+07:00");
  const valid = buildCccdFixture({
    birthDate: "2010-01-01",
    random6: "654321",
  });
  const forgedDg1 = buildDg1({ birthDate: "2000-01-01", random6: "654321" });

  // Forged DG1 with valid MRZ check digits still fails EF.SOD hash verification
  throwsCode(
    () =>
      svc.verify(
        { dg1: forgedDg1.bytes.toString("base64"), sod: valid.sod },
        now,
      ),
    "CCCD_HASH_MISMATCH",
  );

  // Flipping a byte inside SOD signature fails signature verification
  const tamperedSod = Buffer.from(valid.sodBytes);
  tamperedSod[tamperedSod.length - 5] ^= 0xff;
  throwsCode(
    () =>
      svc.verify({ dg1: valid.dg1, sod: tamperedSod.toString("base64") }, now),
    "CCCD_INVALID_SIGNATURE",
  );

  // Non-VN Document Signer certificate is rejected
  const foreign = buildCccdFixture({
    birthDate: "2000-01-01",
    country: "US",
  });
  throwsCode(
    () => svc.verify({ dg1: foreign.dg1, sod: foreign.sod }, now),
    "CCCD_UNSUPPORTED_ISSUER",
  );

  // Invalid MRZ check digit on line 2 DOB field is rejected
  const badMrzBytes = Buffer.from(valid.dg1Bytes);
  const dobCheckOffset = badMrzBytes.length - 90 + 30 + 6;
  badMrzBytes[dobCheckOffset] = badMrzBytes[dobCheckOffset] === 48 ? 49 : 48;
  throwsCode(
    () =>
      svc.verify({ dg1: badMrzBytes.toString("base64"), sod: valid.sod }, now),
    "CCCD_INVALID_MRZ",
  );
});

test("CccdService enforces optional CSCA trust anchor when CCCD_CSCA_PEM_PATH is configured", () => {
  const csca = buildCscaRoot();
  const pemFile = join(tmpdir(), `n8-csca-test-${Date.now()}.pem`);
  writeFileSync(pemFile, csca.pem, "utf8");
  try {
    const svc = cccdService({ CCCD_CSCA_PEM_PATH: pemFile });
    const now = new Date("2026-12-06T00:00:00+07:00");
    const trusted = buildCccdFixture({
      birthDate: "2005-03-15",
      csca,
    });
    assert.equal(
      svc.verify({ dg1: trusted.dg1, sod: trusted.sod }, now).birthDate,
      "2005-03-15",
    );

    const untrusted = buildCccdFixture({ birthDate: "2005-03-15" });
    throwsCode(
      () => svc.verify({ dg1: untrusted.dg1, sod: untrusted.sod }, now),
      "CCCD_CSCA_UNTRUSTED",
    );
  } finally {
    unlinkSync(pemFile);
  }
});

test("UTC+7 age policy unlocks T18 at exact 00:00:00+07:00 midnight, handles leap day, allows P without CCCD, and exempts STAFF/ADMIN", () => {
  const dob = new Date("2008-12-06T00:00:00.000Z");
  const verifiedUser = {
    role: "CUSTOMER",
    cccdVerifiedAt: new Date("2026-12-01T00:00:00.000Z"),
    birthDate: dob,
  };
  const beforeMidnightUtc7 = new Date("2026-12-05T16:59:59.999Z"); // 23:59:59.999+07:00
  const atMidnightUtc7 = new Date("2026-12-05T17:00:00.000Z"); // 00:00:00.000+07:00

  assert.equal(ageInVietnam("2008-12-06", beforeMidnightUtc7), 17);
  assert.equal(ageInVietnam("2008-12-06", atMidnightUtc7), 18);

  // At 17: P/K/T13/T16 allowed, T18 blocked
  assertBookingAgeEligibility(verifiedUser, "P", beforeMidnightUtc7);
  assertBookingAgeEligibility(verifiedUser, "K", beforeMidnightUtc7);
  assertBookingAgeEligibility(verifiedUser, "T13", beforeMidnightUtc7);
  assertBookingAgeEligibility(verifiedUser, "T16", beforeMidnightUtc7);
  throwsCode(
    () => assertBookingAgeEligibility(verifiedUser, "T18", beforeMidnightUtc7),
    "AGE_RESTRICTED",
  );

  // At exact midnight UTC+7: turns 18 -> T18 allowed
  assertBookingAgeEligibility(verifiedUser, "T18", atMidnightUtc7);

  // Leap day birthday (2008-02-29) in non-leap year 2026
  assert.equal(
    ageInVietnam("2008-02-29", new Date("2026-02-28T16:59:59.999Z")),
    17,
  );
  assert.equal(
    ageInVietnam("2008-02-29", new Date("2026-02-28T17:00:00.000Z")),
    18,
  );

  // Unverified customer: P allowed, K/T13/T16/T18 blocked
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

  // STAFF and ADMIN are exempt from CCCD checks
  for (const role of ["STAFF", "ADMIN"]) {
    assertBookingAgeEligibility(
      { role, cccdVerifiedAt: null, birthDate: null },
      "T18",
      atMidnightUtc7,
    );
  }
});
