import { BadRequestException, Injectable, Logger } from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import {
  X509Certificate,
  constants,
  createHash,
  createHmac,
  createPublicKey,
  publicDecrypt,
  timingSafeEqual,
  verify as cryptoVerify,
  type KeyObject,
} from "node:crypto";
import { readFileSync } from "node:fs";
import { businessDate } from "../crawler/normalize.js";
import { ageOnDate } from "./age-policy.js";

export type CccdChipInput = {
  dg1: string;
  dg2: string;
  sod: string;
  dg13?: string;
  dg15?: string;
  aaSignature?: string;
  challenge: Buffer;
};

export type VerifiedChipResult = {
  birthDate: string; // YYYY-MM-DD
  expiryDate: string; // YYYY-MM-DD
  canonicalId: string; // 12-digit CCCD (or 9-digit fallback)
  id12: string | null;
  docNumber: string;
  sex: string;
  mrzName: string;
  cccdHash: string;
  dg2ImageBytes: Buffer;
  dg2ImageFormat: "jpeg" | "jp2" | "j2k";
  activeAuthVerified: boolean;
  hasDg15InSod: boolean;
};

export type PrecheckInput = {
  id12: string;
  birthDate: string; // YYYY-MM-DD
  expiryDate: string; // YYYY-MM-DD
  sex: "M" | "F";
};

export type ValidatedPrecheck = {
  id12: string;
  birthDate: string;
  expiryDate: string;
  sex: "M" | "F";
  cccdHash: string;
};

type TlvNode = {
  tag: number;
  constructed: boolean;
  rawStart: number;
  valueStart: number;
  end: number;
  value: Buffer;
};

const OID_SIGNED_DATA = "1.2.840.113549.1.7.2";
const OID_LDS_SECURITY_OBJECT = "2.23.136.1.1.1";
const OID_CSCA_MASTER_LIST = "2.23.136.1.1.2";
const OID_CONTENT_TYPE = "1.2.840.113549.1.9.3";
const OID_MESSAGE_DIGEST = "1.2.840.113549.1.9.4";
const OID_RSA_ENCRYPTION = "1.2.840.113549.1.1.1";
const OID_RSASSA_PSS = "1.2.840.113549.1.1.10";
const OID_EC_PUBLIC_KEY = "1.2.840.10045.2.1";

const DIGEST_OIDS: Record<string, string> = {
  "1.3.14.3.2.26": "sha1",
  "2.16.840.1.101.3.4.2.1": "sha256",
  "2.16.840.1.101.3.4.2.2": "sha384",
  "2.16.840.1.101.3.4.2.3": "sha512",
  "2.16.840.1.101.3.4.2.4": "sha224",
};

const RSA_SIG_OIDS: Record<string, string | null> = {
  [OID_RSA_ENCRYPTION]: null,
  "1.2.840.113549.1.1.5": "sha1",
  "1.2.840.113549.1.1.11": "sha256",
  "1.2.840.113549.1.1.12": "sha384",
  "1.2.840.113549.1.1.13": "sha512",
  "1.2.840.113549.1.1.14": "sha224",
};

const ECDSA_SIG_OIDS: Record<string, string | null> = {
  [OID_EC_PUBLIC_KEY]: null,
  "1.2.840.10045.4.1": "sha1",
  "1.2.840.10045.4.3.1": "sha224",
  "1.2.840.10045.4.3.2": "sha256",
  "1.2.840.10045.4.3.3": "sha384",
  "1.2.840.10045.4.3.4": "sha512",
};

const ISO9796_2_TRAILERS: Record<number, { alg: string; len: number }> = {
  0x33: { alg: "sha1", len: 20 },
  0x34: { alg: "sha256", len: 32 },
  0x35: { alg: "sha512", len: 64 },
  0x36: { alg: "sha384", len: 48 },
  0x38: { alg: "sha224", len: 28 },
};

const JP2_MAGIC = Buffer.from([
  0x00, 0x00, 0x00, 0x0c, 0x6a, 0x50, 0x20, 0x20, 0x0d, 0x0a, 0x87, 0x0a,
]);
const J2K_MAGIC = Buffer.from([0xff, 0x4f, 0xff, 0x51]);

function fail(code: string, message: string): never {
  throw new BadRequestException({ code, message });
}

function derLength(length: number): Buffer {
  if (length < 0x80) return Buffer.from([length]);
  const bytes: number[] = [];
  let n = length;
  while (n > 0) {
    bytes.unshift(n & 0xff);
    n >>= 8;
  }
  return Buffer.from([0x80 | bytes.length, ...bytes]);
}

function readTlv(buf: Buffer, offset = 0, limit = buf.length): TlvNode {
  if (offset >= limit) fail("CCCD_INVALID", "Dữ liệu chip CCCD không hợp lệ.");
  const rawStart = offset;
  const first = buf[offset++];
  const constructed = (first & 0x20) !== 0;
  let tag = first;
  if ((first & 0x1f) === 0x1f) {
    let count = 0;
    do {
      if (offset >= limit || count >= 3)
        fail("CCCD_INVALID", "Cấu trúc TLV của CCCD không hợp lệ.");
      const next = buf[offset++];
      tag = (tag << 8) | next;
      count++;
      if ((next & 0x80) === 0) break;
    } while (true);
  }
  if (offset >= limit) fail("CCCD_INVALID", "Thiếu độ dài TLV trong CCCD.");
  const lenByte = buf[offset++];
  if (lenByte === 0x80) {
    if (!constructed)
      fail("CCCD_INVALID", "Độ dài không xác định chỉ dùng cho thẻ cấu trúc.");
    const valueStart = offset;
    let cursor = offset;
    while (cursor + 1 < limit) {
      if (buf[cursor] === 0x00 && buf[cursor + 1] === 0x00) {
        return {
          tag,
          constructed,
          rawStart,
          valueStart,
          end: cursor + 2,
          value: buf.subarray(valueStart, cursor),
        };
      }
      const child = readTlv(buf, cursor, limit);
      cursor = child.end;
    }
    fail("CCCD_INVALID", "Thiếu byte kết thúc trong dữ liệu BER của CCCD.");
  }
  let length = lenByte;
  if ((lenByte & 0x80) !== 0) {
    const octets = lenByte & 0x7f;
    if (octets === 0 || octets > 4 || offset + octets > limit)
      fail("CCCD_INVALID", "Độ dài TLV trong CCCD không hợp lệ.");
    length = 0;
    for (let i = 0; i < octets; i++) length = (length << 8) | buf[offset++];
  }
  const valueStart = offset;
  const end = valueStart + length;
  if (end > limit) fail("CCCD_INVALID", "Dữ liệu chip CCCD bị cắt cụt.");
  return {
    tag,
    constructed,
    rawStart,
    valueStart,
    end,
    value: buf.subarray(valueStart, end),
  };
}

function readChildren(buf: Buffer): TlvNode[] {
  const items: TlvNode[] = [];
  let offset = 0;
  while (offset < buf.length) {
    const node = readTlv(buf, offset, buf.length);
    items.push(node);
    offset = node.end;
  }
  return items;
}

function readOctetBytes(node: TlvNode): Buffer {
  if (node.tag === 0x04 && !node.constructed) return node.value;
  if (node.tag === 0x24 && node.constructed) {
    return Buffer.concat(readChildren(node.value).map(readOctetBytes));
  }
  fail("CCCD_INVALID", "Không đọc được OCTET STRING trong dữ liệu CCCD.");
}

function decodeOid(buf: Buffer): string {
  if (buf.length === 0)
    fail("CCCD_INVALID", "OID trống trong chứng thư/SOD CCCD.");
  const first = buf[0];
  const parts = [Math.floor(first / 40), first % 40];
  let value = 0;
  for (let i = 1; i < buf.length; i++) {
    const byte = buf[i];
    value = value * 128 + (byte & 0x7f);
    if ((byte & 0x80) === 0) {
      parts.push(value);
      value = 0;
    }
  }
  return parts.join(".");
}

function decodeSmallInt(buf: Buffer): number {
  if (buf.length === 0 || buf.length > 4)
    fail("CCCD_INVALID", "Giá trị số nguyên ASN.1 không hợp lệ.");
  let value = 0;
  for (const byte of buf) value = (value << 8) | byte;
  return value;
}

function decodeUnsignedBigIntHex(buf: Buffer): string {
  let start = 0;
  while (start < buf.length - 1 && buf[start] === 0) start++;
  return buf.subarray(start).toString("hex").toLowerCase();
}

function safeCertVerify(cert: X509Certificate, key: KeyObject): boolean {
  try {
    return cert.verify(key);
  } catch {
    return false;
  }
}

function icaoCheckDigit(value: string): number {
  const weights = [7, 3, 1];
  let sum = 0;
  for (let i = 0; i < value.length; i++) {
    const ch = value.charCodeAt(i);
    let digit: number;
    if (ch >= 48 && ch <= 57) digit = ch - 48;
    else if (ch >= 65 && ch <= 90) digit = ch - 55;
    else if (ch === 60) digit = 0;
    else fail("CCCD_INVALID_MRZ", "Ký tự MRZ trong chip CCCD không hợp lệ.");
    sum += digit * weights[i % 3];
  }
  return sum % 10;
}

function validCalendarDate(
  year: number,
  month: number,
  day: number,
): string | null {
  if (month < 1 || month > 12 || day < 1 || day > 31) return null;
  const iso = `${String(year).padStart(4, "0")}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
  const dt = new Date(`${iso}T00:00:00.000Z`);
  return Number.isFinite(dt.getTime()) && dt.toISOString().slice(0, 10) === iso
    ? iso
    : null;
}

function resolveBirthDate(
  dobYYMMDD: string,
  sex: string,
  docNumber: string,
  id12: string | null,
  todayUtc7: string,
): string {
  const yy = Number(dobYYMMDD.slice(0, 2));
  const month = Number(dobYYMMDD.slice(2, 4));
  const day = Number(dobYYMMDD.slice(4, 6));

  const tryCenturyDigit = (
    gChar: string,
    expectedYy: string,
  ): string | null => {
    if (!/^\d$/.test(gChar) || expectedYy !== dobYYMMDD.slice(0, 2))
      return null;
    const g = Number(gChar);
    if (sex === "M" && g % 2 !== 0) return null;
    if (sex === "F" && g % 2 !== 1) return null;
    const year = 1900 + Math.floor(g / 2) * 100 + yy;
    return validCalendarDate(year, month, day);
  };

  let resolved: string | null = null;
  if (id12) {
    resolved = tryCenturyDigit(id12[3], id12.slice(4, 6));
  }
  if (!resolved && /^\d{9}$/.test(docNumber)) {
    resolved = tryCenturyDigit(docNumber[0], docNumber.slice(1, 3));
  }
  if (!resolved) {
    const currentCentury = Math.floor(Number(todayUtc7.slice(0, 4)) / 100);
    const candidates: string[] = [];
    for (let c = currentCentury - 2; c <= currentCentury; c++) {
      const iso = validCalendarDate(c * 100 + yy, month, day);
      if (iso && iso <= todayUtc7) candidates.push(iso);
    }
    candidates.sort();
    resolved = candidates.at(-1) ?? null;
  }

  if (!resolved || resolved > todayUtc7) {
    fail("CCCD_INVALID_DOB", "Ngày sinh trên chip CCCD không hợp lệ.");
  }
  const age = ageOnDate(resolved, todayUtc7);
  if (age < 0 || age > 120) {
    fail(
      "CCCD_INVALID_DOB",
      "Độ tuổi trên chip CCCD nằm ngoài phạm vi hợp lệ.",
    );
  }
  return resolved;
}

function resolveExpiryDate(expiryYYMMDD: string): string {
  const yy = Number(expiryYYMMDD.slice(0, 2));
  const month = Number(expiryYYMMDD.slice(2, 4));
  const day = Number(expiryYYMMDD.slice(4, 6));
  const iso = validCalendarDate(2000 + yy, month, day);
  if (!iso) {
    fail("CCCD_INVALID_MRZ", "Ngày hết hạn trên MRZ không hợp lệ.");
  }
  return iso;
}

export function parseDg1(
  dg1Bytes: Buffer,
  now = new Date(),
  checkExpiry = true,
) {
  const outer = readTlv(dg1Bytes, 0, dg1Bytes.length);
  if (outer.tag !== 0x61 || outer.end !== dg1Bytes.length) {
    fail("CCCD_INVALID_DG1", "Dữ liệu EF.DG1 của CCCD không đúng định dạng.");
  }
  const inner = readTlv(outer.value, 0, outer.value.length);
  if (inner.tag !== 0x5f1f || inner.end !== outer.value.length) {
    fail("CCCD_INVALID_DG1", "Thiếu thẻ MRZ (5F1F) trong EF.DG1.");
  }
  const mrz = inner.value.toString("ascii");
  if (mrz.length !== 90) {
    fail("CCCD_INVALID_MRZ", "Độ dài MRZ của CCCD không đúng chuẩn TD1.");
  }
  const line1 = mrz.slice(0, 30);
  const line2 = mrz.slice(30, 60);
  const line3 = mrz.slice(60, 90);
  const docCode = line1.slice(0, 2);
  const issuer = line1.slice(2, 5);
  const docNumber = line1.slice(5, 14);
  const docCheck = line1[14];
  const opt1 = line1.slice(15, 30);
  const dob = line2.slice(0, 6);
  const dobCheck = line2[6];
  const sex = line2[7];
  const expiry = line2.slice(8, 14);
  const expiryCheck = line2[14];
  const nationality = line2.slice(15, 18);
  const opt2 = line2.slice(18, 29);
  const compositeCheck = line2[29];

  if (
    (docCode !== "ID" && docCode !== "I<") ||
    issuer !== "VNM" ||
    nationality !== "VNM"
  ) {
    fail(
      "CCCD_UNSUPPORTED_DOCUMENT",
      "Chỉ hỗ trợ thẻ Căn cước / CCCD gắn chip của Việt Nam.",
    );
  }
  if (
    !/^\d{9}$/.test(docNumber) ||
    !/^\d{6}$/.test(dob) ||
    !/^\d{6}$/.test(expiry)
  ) {
    fail(
      "CCCD_INVALID_MRZ",
      "Thông tin số thẻ hoặc ngày tháng trên MRZ không hợp lệ.",
    );
  }
  if (
    String(icaoCheckDigit(docNumber)) !== docCheck ||
    String(icaoCheckDigit(dob)) !== dobCheck ||
    String(icaoCheckDigit(expiry)) !== expiryCheck
  ) {
    fail("CCCD_INVALID_MRZ", "Mã kiểm tra MRZ trên chip CCCD không khớp.");
  }
  const compositeInput =
    line1.slice(5, 30) + line2.slice(0, 7) + line2.slice(8, 15) + opt2;
  if (String(icaoCheckDigit(compositeInput)) !== compositeCheck) {
    fail("CCCD_INVALID_MRZ", "Mã kiểm tra tổng hợp MRZ của CCCD không khớp.");
  }

  const id12Match = /^(\d{12})(?:<<(\d)|<{0,3})$/.exec(opt1);
  if (id12Match?.[2] && String(icaoCheckDigit(id12Match[1])) !== id12Match[2]) {
    fail(
      "CCCD_INVALID_MRZ",
      "Mã kiểm tra số định danh 12 chữ số trên MRZ của CCCD không khớp.",
    );
  }
  const id12 =
    id12Match && id12Match[1].slice(3) === docNumber ? id12Match[1] : null;
  const todayUtc7 = businessDate(now);
  const birthDate = resolveBirthDate(dob, sex, docNumber, id12, todayUtc7);
  const expiryDate = resolveExpiryDate(expiry);
  if (checkExpiry && expiryDate < todayUtc7) {
    fail(
      "CCCD_EXPIRED",
      "Thẻ CCCD đã hết hạn sử dụng. Vui lòng sử dụng thẻ còn hạn.",
    );
  }
  const mrzName = line3.replace(/<+/g, " ").trim().replace(/\s+/g, " ");

  return {
    birthDate,
    expiryDate,
    docNumber,
    id12,
    sex,
    mrzName,
    canonicalId: id12 ?? docNumber,
  };
}

function findBioDataBlock(node: TlvNode): Buffer | null {
  if (node.tag === 0x5f2e || node.tag === 0x7f2e) {
    return node.value;
  }
  if (!node.constructed) return null;
  for (const child of readChildren(node.value)) {
    const found = findBioDataBlock(child);
    if (found) return found;
  }
  return null;
}

export function extractDg2FaceImage(dg2Bytes: Buffer): {
  imageBytes: Buffer;
  format: "jpeg" | "jp2" | "j2k";
} {
  if (dg2Bytes.length < 64 || dg2Bytes.length > 512 * 1024) {
    fail("CCCD_INVALID_DG2", "Kích thước EF.DG2 của CCCD không hợp lệ.");
  }
  const outer = readTlv(dg2Bytes, 0, dg2Bytes.length);
  if (outer.tag !== 0x75 || outer.end !== dg2Bytes.length) {
    fail("CCCD_INVALID_DG2", "Dữ liệu ảnh EF.DG2 không đúng chuẩn ICAO 9303.");
  }
  const bdb = findBioDataBlock(outer);
  if (!bdb || bdb.length < 32) {
    fail("CCCD_INVALID_DG2", "Không tìm thấy khối ảnh sinh trắc trong EF.DG2.");
  }

  let bestOffset = -1;
  let bestFormat: "jpeg" | "jp2" | "j2k" | null = null;

  const jp2Idx = bdb.indexOf(JP2_MAGIC);
  if (jp2Idx >= 0) {
    bestOffset = jp2Idx;
    bestFormat = "jp2";
  }

  const j2kIdx = bdb.indexOf(J2K_MAGIC);
  if (j2kIdx >= 0 && (bestOffset < 0 || j2kIdx < bestOffset)) {
    bestOffset = j2kIdx;
    bestFormat = "j2k";
  }

  for (let i = 0; i <= bdb.length - 4; i++) {
    if (
      bdb[i] === 0xff &&
      bdb[i + 1] === 0xd8 &&
      bdb[i + 2] === 0xff &&
      bdb[i + 3] >= 0xc0 &&
      bdb[i + 3] <= 0xfe
    ) {
      if (bestOffset < 0 || i < bestOffset) {
        bestOffset = i;
        bestFormat = "jpeg";
      }
      break;
    }
  }

  if (bestOffset < 0 || !bestFormat) {
    fail(
      "CCCD_INVALID_DG2",
      "Không tìm thấy dữ liệu ảnh JPEG hoặc JPEG 2000 hợp lệ trong EF.DG2.",
    );
  }

  const imageBytes = bdb.subarray(bestOffset);
  if (imageBytes.length < 64) {
    fail("CCCD_INVALID_DG2", "Ảnh chân dung trích từ EF.DG2 quá nhỏ.");
  }
  return { imageBytes, format: bestFormat };
}

export function verifyActiveAuthentication(
  dg15Bytes: Buffer,
  challengeBytes: Buffer,
  aaSignatureBytes: Buffer,
): void {
  if (challengeBytes.length !== 8) {
    fail("CCCD_AA_FAILED", "Challenge xác thực chip không hợp lệ.");
  }
  if (dg15Bytes.length < 32 || dg15Bytes.length > 4096) {
    fail(
      "CCCD_INVALID_DG15",
      "Kích thước khóa công khai EF.DG15 không hợp lệ.",
    );
  }
  if (aaSignatureBytes.length < 32 || aaSignatureBytes.length > 1024) {
    fail(
      "CCCD_AA_FAILED",
      "Chữ ký Active Authentication của chip không đúng kích thước.",
    );
  }
  const outer = readTlv(dg15Bytes, 0, dg15Bytes.length);
  if (outer.tag !== 0x6f || outer.end !== dg15Bytes.length) {
    fail("CCCD_INVALID_DG15", "Cấu trúc EF.DG15 không đúng chuẩn ICAO 9303.");
  }
  let pubKey: KeyObject;
  try {
    pubKey = createPublicKey({
      key: outer.value,
      format: "der",
      type: "spki",
    });
  } catch {
    fail(
      "CCCD_INVALID_DG15",
      "Không đọc được khóa công khai Active Authentication trong EF.DG15.",
    );
  }

  if (pubKey.asymmetricKeyType === "rsa") {
    let recovered: Buffer;
    try {
      recovered = publicDecrypt(
        { key: pubKey, padding: constants.RSA_NO_PADDING },
        aaSignatureBytes,
      );
    } catch {
      fail(
        "CCCD_AA_FAILED",
        "Xác thực chip thật (Active Authentication RSA) thất bại.",
      );
    }
    // ISO/IEC 9796-2 Scheme 1: some RSA chips emit complement representative (n - F)
    if (recovered.length >= 32 && recovered[0] !== 0x6a) {
      try {
        const jwk = pubKey.export({ format: "jwk" }) as { n?: string };
        if (jwk.n) {
          const modBuf = Buffer.from(jwk.n, "base64url");
          const nBig = BigInt(`0x${modBuf.toString("hex")}`);
          const rBig = BigInt(`0x${recovered.toString("hex")}`);
          if (rBig > 0n && rBig < nBig) {
            const altHex = (nBig - rBig)
              .toString(16)
              .padStart(recovered.length * 2, "0");
            const altBuf = Buffer.from(altHex, "hex");
            if (altBuf[0] === 0x6a) {
              recovered = altBuf;
            }
          }
        }
      } catch {
        // Fall through to validation check below
      }
    }
    const k = recovered.length;
    if (k < 32 || recovered[0] !== 0x6a) {
      fail(
        "CCCD_AA_FAILED",
        "Chữ ký Active Authentication không khớp cấu trúc ISO/IEC 9796-2.",
      );
    }
    let trailerLen = 0;
    let hashAlg = "";
    let hashLen = 0;
    if (recovered[k - 1] === 0xbc) {
      trailerLen = 1;
      hashAlg = "sha1";
      hashLen = 20;
    } else if (recovered[k - 1] === 0xcc) {
      const spec = ISO9796_2_TRAILERS[recovered[k - 2]];
      if (!spec) {
        fail(
          "CCCD_AA_FAILED",
          "Thuật toán băm Active Authentication không được hỗ trợ.",
        );
      }
      trailerLen = 2;
      hashAlg = spec.alg;
      hashLen = spec.len;
    } else {
      fail(
        "CCCD_AA_FAILED",
        "Trailer chữ ký Active Authentication không hợp lệ.",
      );
    }

    const msgEnd = k - hashLen - trailerLen;
    if (msgEnd <= 1) {
      fail("CCCD_AA_FAILED", "Khối dữ liệu Active Authentication bị lỗi.");
    }
    const m1 = recovered.subarray(1, msgEnd);
    const digestInSig = recovered.subarray(msgEnd, k - trailerLen);
    const expectedDigest = createHash(hashAlg)
      .update(m1)
      .update(challengeBytes)
      .digest();
    if (
      expectedDigest.length !== digestInSig.length ||
      !timingSafeEqual(expectedDigest, digestInSig)
    ) {
      fail(
        "CCCD_AA_FAILED",
        "Xác thực chip thật (Active Authentication) thất bại. Thẻ có dấu hiệu bị sao chép hoặc phiên đã hết hạn.",
      );
    }
    return;
  }

  if (pubKey.asymmetricKeyType === "ec") {
    const algs = ["sha256", "sha384", "sha512", "sha1", "sha224"];
    const encodings: Array<"ieee-p1363" | "der"> = ["ieee-p1363", "der"];
    for (const alg of algs) {
      for (const dsaEncoding of encodings) {
        try {
          if (
            cryptoVerify(
              alg,
              challengeBytes,
              { key: pubKey, dsaEncoding },
              aaSignatureBytes,
            )
          ) {
            return;
          }
        } catch {
          // Try next algorithm/encoding pair
        }
      }
    }
    fail(
      "CCCD_AA_FAILED",
      "Xác thực chip thật (Active Authentication ECDSA) thất bại.",
    );
  }

  fail(
    "CCCD_AA_FAILED",
    "Loại khóa công khai trong EF.DG15 không được hỗ trợ.",
  );
}

function verifyDg13CrossCheck(dg13Bytes: Buffer, id12: string | null): void {
  if (dg13Bytes.length < 16 || dg13Bytes.length > 16384) {
    fail("CCCD_INVALID_DG13", "Kích thước EF.DG13 không hợp lệ.");
  }
  const outer = readTlv(dg13Bytes, 0, dg13Bytes.length);
  if (outer.tag !== 0x6d || outer.end !== dg13Bytes.length) {
    fail("CCCD_INVALID_DG13", "Cấu trúc EF.DG13 không đúng chuẩn.");
  }
  if (id12) {
    const text = outer.value.toString("utf8");
    const ids = text.match(/\b0\d{11}\b/g);
    if (ids && ids.length > 0 && !ids.includes(id12)) {
      fail(
        "CCCD_DATA_MISMATCH",
        "Số CCCD trong EF.DG13 không khớp với EF.DG1.",
      );
    }
  }
}

function parseCertificateIdentity(certDer: Buffer) {
  const certNode = readTlv(certDer, 0, certDer.length);
  const [tbs] = readChildren(certNode.value);
  const tbsChildren = readChildren(tbs.value);
  let idx = 0;
  if (tbsChildren[0]?.tag === 0xa0) idx = 1; // optional version
  const serialNode = tbsChildren[idx];
  const issuerNode = tbsChildren[idx + 2];
  if (!serialNode || !issuerNode) {
    fail("CCCD_INVALID_SOD", "Chứng thư Document Signer không hợp lệ.");
  }
  return {
    serialHex: decodeUnsignedBigIntHex(serialNode.value),
    issuerDer: tbs.value.subarray(issuerNode.rawStart, issuerNode.end),
  };
}

function parsePssHashAlgorithm(
  sigAlgChildren: TlvNode[],
  fallbackAlg: string,
): { hashAlg: string; saltLength: number } {
  let hashAlg = fallbackAlg;
  let saltLength = constants.RSA_PSS_SALTLEN_AUTO;
  const params = sigAlgChildren[1];
  if (params && params.tag === 0x30) {
    for (const field of readChildren(params.value)) {
      if (field.tag === 0xa0) {
        const algSeq = readTlv(field.value);
        const oidNode = readChildren(algSeq.value)[0];
        if (oidNode?.tag === 0x06) {
          const mapped = DIGEST_OIDS[decodeOid(oidNode.value)];
          if (mapped) hashAlg = mapped;
        }
      } else if (field.tag === 0xa2) {
        const saltNode = readTlv(field.value);
        if (saltNode.tag === 0x02) saltLength = decodeSmallInt(saltNode.value);
      }
    }
  }
  return { hashAlg, saltLength };
}

export function verifySodAgainstDataGroups(
  dataGroups: Map<number, Buffer>,
  sodBytes: Buffer,
  cscaCerts: X509Certificate[],
): { hasDg15InSod: boolean; hasDg13InSod: boolean } {
  const outer = readTlv(sodBytes, 0, sodBytes.length);
  const contentInfo =
    outer.tag === 0x77
      ? readTlv(outer.value, 0, outer.value.length)
      : outer.tag === 0x30
        ? outer
        : fail(
            "CCCD_INVALID_SOD",
            "Dữ liệu EF.SOD của CCCD không đúng định dạng.",
          );

  const ciChildren = readChildren(contentInfo.value);
  if (
    ciChildren.length < 2 ||
    ciChildren[0].tag !== 0x06 ||
    decodeOid(ciChildren[0].value) !== OID_SIGNED_DATA ||
    ciChildren[1].tag !== 0xa0
  ) {
    fail("CCCD_INVALID_SOD", "EF.SOD không chứa CMS SignedData hợp lệ.");
  }

  const signedData = readTlv(
    ciChildren[1].value,
    0,
    ciChildren[1].value.length,
  );
  const sdChildren = readChildren(signedData.value);
  if (sdChildren.length < 4) {
    fail("CCCD_INVALID_SOD", "Cấu trúc CMS SignedData trong EF.SOD bị thiếu.");
  }

  const encapContentInfo = sdChildren[2];
  const eciChildren = readChildren(encapContentInfo.value);
  if (
    eciChildren.length < 2 ||
    eciChildren[0].tag !== 0x06 ||
    decodeOid(eciChildren[0].value) !== OID_LDS_SECURITY_OBJECT ||
    eciChildren[1].tag !== 0xa0
  ) {
    fail("CCCD_INVALID_SOD", "EF.SOD không chứa LDSSecurityObject.");
  }

  const eContentNode = readTlv(
    eciChildren[1].value,
    0,
    eciChildren[1].value.length,
  );
  const ldsBytes = readOctetBytes(eContentNode);
  const ldsSeq = readTlv(ldsBytes, 0, ldsBytes.length);
  const ldsChildren = readChildren(ldsSeq.value);
  if (ldsChildren.length < 3) {
    fail("CCCD_INVALID_SOD", "LDSSecurityObject trong EF.SOD không hợp lệ.");
  }

  const ldsHashAlgOid = decodeOid(readChildren(ldsChildren[1].value)[0].value);
  const ldsHashAlg = DIGEST_OIDS[ldsHashAlgOid];
  if (!ldsHashAlg) {
    fail("CCCD_INVALID_SOD", "Thuật toán băm trong EF.SOD không được hỗ trợ.");
  }

  const expectedHashes = new Map<number, Buffer>();
  for (const dgHashSeq of readChildren(ldsChildren[2].value)) {
    const [dgNumNode, dgHashNode] = readChildren(dgHashSeq.value);
    if (dgNumNode?.tag === 0x02 && dgHashNode?.tag === 0x04) {
      expectedHashes.set(decodeSmallInt(dgNumNode.value), dgHashNode.value);
    }
  }

  if (!expectedHashes.has(1)) {
    fail("CCCD_INVALID_SOD", "EF.SOD không chứa mã băm của EF.DG1.");
  }

  for (const [dgNum, dgBytes] of dataGroups.entries()) {
    const expected = expectedHashes.get(dgNum);
    if (!expected) {
      fail("CCCD_INVALID_SOD", `EF.SOD không chứa mã băm của EF.DG${dgNum}.`);
    }
    const actual = createHash(ldsHashAlg).update(dgBytes).digest();
    if (
      actual.length !== expected.length ||
      !timingSafeEqual(actual, expected)
    ) {
      fail(
        "CCCD_HASH_MISMATCH",
        `Dữ liệu chip EF.DG${dgNum} không khớp chữ ký bảo mật EF.SOD.`,
      );
    }
  }

  const certsNode = sdChildren.find((node) => node.tag === 0xa0);
  const signerInfosNode = sdChildren.at(-1);
  if (!certsNode || !signerInfosNode || signerInfosNode.tag !== 0x31) {
    fail("CCCD_INVALID_SOD", "Thiếu chứng thư hoặc chữ ký trong EF.SOD.");
  }

  const certs = readChildren(certsNode.value).map((node) => {
    const der = certsNode.value.subarray(node.rawStart, node.end);
    return {
      der,
      x509: new X509Certificate(der),
      identity: parseCertificateIdentity(der),
    };
  });
  if (!certs.length) {
    fail("CCCD_INVALID_SOD", "EF.SOD không chứa chứng thư Document Signer.");
  }

  const signerInfos = readChildren(signerInfosNode.value);
  if (!signerInfos.length) {
    fail("CCCD_INVALID_SOD", "EF.SOD không chứa SignerInfo.");
  }

  let verifiedAny = false;
  for (const signerInfo of signerInfos) {
    const fields = readChildren(signerInfo.value);
    if (fields.length < 5) continue;
    const sid = fields[1];
    const digestAlgNode = fields[2];
    let idx = 3;
    let signedAttrs: TlvNode | null = null;
    if (fields[idx]?.tag === 0xa0) {
      signedAttrs = fields[idx++];
    }
    const sigAlgNode = fields[idx++];
    const signatureNode = fields[idx++];
    if (
      !signedAttrs ||
      !sigAlgNode ||
      !signatureNode ||
      signatureNode.tag !== 0x04
    ) {
      continue;
    }

    const digestAlg =
      DIGEST_OIDS[decodeOid(readChildren(digestAlgNode.value)[0].value)];
    if (!digestAlg) continue;

    let hasContentType = false;
    let hasValidMessageDigest = false;
    const expectedLdsDigest = createHash(digestAlg).update(ldsBytes).digest();

    for (const attr of readChildren(signedAttrs.value)) {
      const [attrOidNode, attrValuesNode] = readChildren(attr.value);
      if (!attrOidNode || !attrValuesNode || attrOidNode.tag !== 0x06) continue;
      const oid = decodeOid(attrOidNode.value);
      const firstVal = readChildren(attrValuesNode.value)[0];
      if (!firstVal) continue;
      if (oid === OID_CONTENT_TYPE && firstVal.tag === 0x06) {
        hasContentType = decodeOid(firstVal.value) === OID_LDS_SECURITY_OBJECT;
      } else if (oid === OID_MESSAGE_DIGEST && firstVal.tag === 0x04) {
        hasValidMessageDigest =
          firstVal.value.length === expectedLdsDigest.length &&
          timingSafeEqual(firstVal.value, expectedLdsDigest);
      }
    }
    if (!hasContentType || !hasValidMessageDigest) continue;

    let matchedCert = certs[0];
    if (sid.tag === 0x30) {
      const [issuerNode, serialNode] = readChildren(sid.value);
      if (issuerNode && serialNode) {
        const issuerDer = sid.value.subarray(
          issuerNode.rawStart,
          issuerNode.end,
        );
        const serialHex = decodeUnsignedBigIntHex(serialNode.value);
        const exact = certs.find(
          (c) =>
            c.identity.serialHex === serialHex &&
            c.identity.issuerDer.equals(issuerDer),
        );
        if (!exact) continue;
        matchedCert = exact;
      }
    }

    // Security hardening: Document Signer cert must NOT be a CA or self-signed cert.
    if (matchedCert.x509.ca) {
      fail(
        "CCCD_INVALID_CERT",
        "Chứng thư ký chip CCCD không phải chứng thư Document Signer hợp lệ.",
      );
    }
    if (
      matchedCert.x509.subject === matchedCert.x509.issuer ||
      safeCertVerify(matchedCert.x509, matchedCert.x509.publicKey)
    ) {
      fail(
        "CCCD_SELF_SIGNED_CERT",
        "Chứng thư chip CCCD là chứng thư tự ký không hợp lệ.",
      );
    }

    const isVietnamCert =
      /(?:^|\n)C=VN(?:\n|$)/i.test(matchedCert.x509.subject) ||
      /(?:^|\n)C=VN(?:\n|$)/i.test(matchedCert.x509.issuer);
    if (!isVietnamCert) {
      fail(
        "CCCD_UNSUPPORTED_ISSUER",
        "Chứng thư chip CCCD không thuộc cơ quan phát hành Việt Nam.",
      );
    }

    if (
      cscaCerts.length > 0 &&
      !cscaCerts.some((csca) =>
        safeCertVerify(matchedCert.x509, csca.publicKey),
      )
    ) {
      fail(
        "CCCD_CSCA_UNTRUSTED",
        "Chứng thư chip CCCD không thuộc chuỗi tin cậy CSCA Việt Nam.",
      );
    }

    const signedAttrsDer = Buffer.concat([
      Buffer.from([0x31]),
      derLength(signedAttrs.value.length),
      signedAttrs.value,
    ]);
    const sigAlgChildren = readChildren(sigAlgNode.value);
    const sigAlgOid = decodeOid(sigAlgChildren[0].value);
    const signature = signatureNode.value;

    const safeVerify = (
      alg: string,
      keyObj: Parameters<typeof cryptoVerify>[2],
    ) => {
      try {
        return cryptoVerify(alg, signedAttrsDer, keyObj, signature);
      } catch {
        return false;
      }
    };

    let signatureValid = false;
    if (sigAlgOid in RSA_SIG_OIDS) {
      const hashAlg = RSA_SIG_OIDS[sigAlgOid] ?? digestAlg;
      signatureValid = safeVerify(hashAlg, {
        key: matchedCert.x509.publicKey,
        padding: constants.RSA_PKCS1_PADDING,
      });
    } else if (sigAlgOid === OID_RSASSA_PSS) {
      const pss = parsePssHashAlgorithm(sigAlgChildren, digestAlg);
      signatureValid = safeVerify(pss.hashAlg, {
        key: matchedCert.x509.publicKey,
        padding: constants.RSA_PKCS1_PSS_PADDING,
        saltLength: pss.saltLength,
      });
    } else if (sigAlgOid in ECDSA_SIG_OIDS) {
      const hashAlg = ECDSA_SIG_OIDS[sigAlgOid] ?? digestAlg;
      signatureValid =
        safeVerify(hashAlg, {
          key: matchedCert.x509.publicKey,
          dsaEncoding: "der",
        }) ||
        safeVerify(hashAlg, {
          key: matchedCert.x509.publicKey,
          dsaEncoding: "ieee-p1363",
        });
    }

    if (signatureValid) {
      verifiedAny = true;
      break;
    }
  }

  if (!verifiedAny) {
    fail(
      "CCCD_INVALID_SIGNATURE",
      "Chữ ký số trên chip CCCD không hợp lệ hoặc đã bị thay đổi.",
    );
  }

  return {
    hasDg15InSod: expectedHashes.has(15),
    hasDg13InSod: expectedHashes.has(13),
  };
}

export function extractCertificatesFromMasterList(
  mlBytes: Buffer,
  countryFilter?: string,
): X509Certificate[] {
  const contentInfo = readTlv(mlBytes, 0, mlBytes.length);
  const ciChildren = readChildren(contentInfo.value);
  if (
    ciChildren.length < 2 ||
    ciChildren[0].tag !== 0x06 ||
    decodeOid(ciChildren[0].value) !== OID_SIGNED_DATA ||
    ciChildren[1].tag !== 0xa0
  ) {
    throw new Error("Master List is not a valid CMS SignedData file");
  }
  const signedData = readTlv(ciChildren[1].value);
  const sdChildren = readChildren(signedData.value);
  const encap = sdChildren[2];
  if (!encap) throw new Error("Master List missing encapContentInfo");
  const eciChildren = readChildren(encap.value);
  if (
    eciChildren.length < 2 ||
    eciChildren[0].tag !== 0x06 ||
    decodeOid(eciChildren[0].value) !== OID_CSCA_MASTER_LIST ||
    eciChildren[1].tag !== 0xa0
  ) {
    throw new Error("Master List missing CscaMasterList OID 2.23.136.1.1.2");
  }
  const eContent = readOctetBytes(readTlv(eciChildren[1].value));
  const mlSeq = readTlv(eContent);
  const mlChildren = readChildren(mlSeq.value);
  const certSet = mlChildren.find((n) => n.tag === 0x31);
  if (!certSet) throw new Error("Master List contains no certList SET");

  const certs: X509Certificate[] = [];
  const countryRegex = countryFilter
    ? new RegExp(`(?:^|\\n)C=${countryFilter}(?:\\n|$)`, "i")
    : null;
  for (const certNode of readChildren(certSet.value)) {
    const der = certSet.value.subarray(certNode.rawStart, certNode.end);
    try {
      const cert = new X509Certificate(der);
      if (
        !countryRegex ||
        countryRegex.test(cert.subject) ||
        countryRegex.test(cert.issuer)
      ) {
        certs.push(cert);
      }
    } catch {
      // Skip malformed entries inside external Master Lists
    }
  }
  return certs;
}

export function loadCscaCertificates(certPath?: string): X509Certificate[] {
  if (!certPath) return [];
  const rawBuf = readFileSync(certPath);
  const asUtf8 = rawBuf.toString("utf8");
  const blocks = asUtf8.match(
    /-----BEGIN CERTIFICATE-----[\s\S]+?-----END CERTIFICATE-----/g,
  );
  if (blocks?.length) {
    return blocks.map((block) => new X509Certificate(block));
  }
  try {
    return [new X509Certificate(rawBuf)];
  } catch {
    // Not a single DER certificate; try ICAO CSCA Master List (.ml)
  }
  const mlCerts = extractCertificatesFromMasterList(rawBuf, "VN");
  if (!mlCerts.length) {
    throw new Error(
      "CCCD_CSCA_PEM_PATH contains no PEM/DER or Vietnam CSCA Master List certificates",
    );
  }
  return mlCerts;
}

function decodeBase64Field(
  raw: string,
  minBytes: number,
  maxBytes: number,
  code: string,
  label: string,
): Buffer {
  const trimmed = typeof raw === "string" ? raw.trim() : "";
  if (!trimmed || !/^[A-Za-z0-9+/=]+$/.test(trimmed)) {
    fail("CCCD_INVALID", `Dữ liệu ${label} không đúng định dạng Base64.`);
  }
  const buf = Buffer.from(trimmed, "base64");
  if (buf.length < minBytes || buf.length > maxBytes) {
    fail(code, `Kích thước ${label} không hợp lệ.`);
  }
  return buf;
}

@Injectable()
export class CccdService {
  private readonly logger = new Logger(CccdService.name);
  private readonly cscaCerts: X509Certificate[];
  private readonly hashSecret: string;
  private readonly checkExpiry: boolean;

  constructor(private readonly config: ConfigService) {
    const pemPath = this.config.get<string>("CCCD_CSCA_PEM_PATH");
    this.cscaCerts = loadCscaCertificates(pemPath);
    if (this.cscaCerts.length > 0) {
      this.logger.log(
        `Loaded ${this.cscaCerts.length} CSCA certificate(s) for CCCD verification.`,
      );
    }
    this.hashSecret =
      this.config.get<string>("CCCD_HASH_SECRET") ||
      createHmac("sha256", this.config.getOrThrow<string>("JWT_ACCESS_SECRET"))
        .update("n8-cineplex:cccd-hash-key:v1")
        .digest("hex");
    this.checkExpiry = this.config.get<boolean>("CCCD_CHECK_EXPIRY") ?? true;
  }

  computeCccdHash(canonicalId: string): string {
    return createHmac("sha256", this.hashSecret)
      .update(`vnm-cccd:${canonicalId}`)
      .digest("hex");
  }

  validatePrecheck(input: PrecheckInput, now = new Date()): ValidatedPrecheck {
    const id12 = input.id12.trim();
    if (!/^\d{12}$/.test(id12)) {
      fail("CCCD_INVALID_ID", "Số định danh CCCD phải gồm đúng 12 chữ số.");
    }
    const province = Number(id12.slice(0, 3));
    if (province < 1 || province > 96) {
      fail("CCCD_INVALID_ID", "Mã tỉnh/thành trên số CCCD không hợp lệ.");
    }
    const dobMatch = /^(\d{4})-(\d{2})-(\d{2})$/.exec(input.birthDate.trim());
    if (!dobMatch) {
      fail("CCCD_INVALID_DOB", "Ngày sinh CCCD không đúng định dạng.");
    }
    const dobYear = Number(dobMatch[1]);
    const birthDate = validCalendarDate(
      dobYear,
      Number(dobMatch[2]),
      Number(dobMatch[3]),
    );
    const todayUtc7 = businessDate(now);
    if (!birthDate || birthDate > todayUtc7) {
      fail("CCCD_INVALID_DOB", "Ngày sinh trên thẻ CCCD không hợp lệ.");
    }
    const age = ageOnDate(birthDate, todayUtc7);
    if (age < 0 || age > 120) {
      fail(
        "CCCD_INVALID_DOB",
        "Độ tuổi trên thẻ CCCD nằm ngoài phạm vi hợp lệ.",
      );
    }

    const g = Number(id12[3]);
    const expectedYear =
      1900 + Math.floor(g / 2) * 100 + Number(id12.slice(4, 6));
    const expectedSex = g % 2 === 0 ? "M" : "F";
    if (expectedYear !== dobYear || expectedSex !== input.sex) {
      fail(
        "CCCD_CARD_MISMATCH",
        "Số CCCD 12 chữ số không khớp với năm sinh hoặc giới tính trên thẻ.",
      );
    }

    const expMatch = /^(\d{4})-(\d{2})-(\d{2})$/.exec(input.expiryDate.trim());
    if (!expMatch) {
      fail("CCCD_INVALID_MRZ", "Ngày hết hạn thẻ CCCD không đúng định dạng.");
    }
    const expiryDate = validCalendarDate(
      Number(expMatch[1]),
      Number(expMatch[2]),
      Number(expMatch[3]),
    );
    if (!expiryDate) {
      fail("CCCD_INVALID_MRZ", "Ngày hết hạn thẻ CCCD không hợp lệ.");
    }
    if (this.checkExpiry && expiryDate < todayUtc7) {
      fail(
        "CCCD_EXPIRED",
        "Thẻ CCCD đã hết hạn sử dụng. Vui lòng sử dụng thẻ còn hạn.",
      );
    }

    return {
      id12,
      birthDate,
      expiryDate,
      sex: input.sex,
      cccdHash: this.computeCccdHash(id12),
    };
  }

  verifyChip(input: CccdChipInput, now = new Date()): VerifiedChipResult {
    const dg1Bytes = decodeBase64Field(
      input.dg1,
      80,
      256,
      "CCCD_INVALID_DG1",
      "EF.DG1",
    );
    const dg2Bytes = decodeBase64Field(
      input.dg2,
      64,
      512 * 1024,
      "CCCD_INVALID_DG2",
      "EF.DG2",
    );
    const sodBytes = decodeBase64Field(
      input.sod,
      256,
      16384,
      "CCCD_INVALID_SOD",
      "EF.SOD",
    );
    const dg13Bytes = input.dg13
      ? decodeBase64Field(input.dg13, 16, 16384, "CCCD_INVALID_DG13", "EF.DG13")
      : undefined;
    const dg15Bytes = input.dg15
      ? decodeBase64Field(input.dg15, 32, 4096, "CCCD_INVALID_DG15", "EF.DG15")
      : undefined;
    const aaSigBytes = input.aaSignature
      ? decodeBase64Field(
          input.aaSignature,
          32,
          1024,
          "CCCD_AA_FAILED",
          "Active Authentication signature",
        )
      : undefined;

    try {
      const parsed = parseDg1(dg1Bytes, now, this.checkExpiry);
      const dgMap = new Map<number, Buffer>([
        [1, dg1Bytes],
        [2, dg2Bytes],
      ]);
      if (dg13Bytes) dgMap.set(13, dg13Bytes);
      if (dg15Bytes) dgMap.set(15, dg15Bytes);

      const sodInfo = verifySodAgainstDataGroups(
        dgMap,
        sodBytes,
        this.cscaCerts,
      );

      let activeAuthVerified = false;
      if (sodInfo.hasDg15InSod) {
        if (!dg15Bytes || !aaSigBytes) {
          fail(
            "CCCD_AA_REQUIRED",
            "Thẻ CCCD hỗ trợ xác thực chống sao chép chip (Active Authentication). Vui lòng giữ thẻ sát điện thoại để quét lại đầy đủ.",
          );
        }
        verifyActiveAuthentication(dg15Bytes, input.challenge, aaSigBytes);
        activeAuthVerified = true;
      } else if (dg15Bytes && aaSigBytes) {
        verifyActiveAuthentication(dg15Bytes, input.challenge, aaSigBytes);
        activeAuthVerified = true;
      }

      if (dg13Bytes) {
        verifyDg13CrossCheck(dg13Bytes, parsed.id12);
      }

      const { imageBytes, format } = extractDg2FaceImage(dg2Bytes);

      return {
        birthDate: parsed.birthDate,
        expiryDate: parsed.expiryDate,
        canonicalId: parsed.canonicalId,
        id12: parsed.id12,
        docNumber: parsed.docNumber,
        sex: parsed.sex,
        mrzName: parsed.mrzName,
        cccdHash: this.computeCccdHash(parsed.canonicalId),
        dg2ImageBytes: imageBytes,
        dg2ImageFormat: format,
        activeAuthVerified,
        hasDg15InSod: sodInfo.hasDg15InSod,
      };
    } catch (error) {
      if (error instanceof BadRequestException) {
        const res = error.getResponse() as { code?: string };
        this.logger.warn(
          `CCCD chip verification rejected: ${res.code ?? "CCCD_INVALID"}`,
        );
        throw error;
      }
      this.logger.warn("CCCD chip verification rejected: CCCD_PARSE_ERROR");
      fail(
        "CCCD_INVALID",
        "Không thể xác thực dữ liệu chip CCCD. Vui lòng quét lại thẻ.",
      );
    }
  }
}
