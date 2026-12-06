import { BadRequestException, Injectable, Logger } from "@nestjs/common";
import { ConfigService } from "@nestjs/config";
import {
  X509Certificate,
  constants,
  createHash,
  createHmac,
  timingSafeEqual,
  verify as cryptoVerify,
} from "node:crypto";
import { readFileSync } from "node:fs";
import { businessDate } from "../crawler/normalize.js";
import { ageOnDate } from "./age-policy.js";

export type CccdInput = {
  dg1: string;
  sod: string;
};

export type VerifiedCccd = {
  birthDate: string; // YYYY-MM-DD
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

export function parseDg1(dg1Bytes: Buffer, now = new Date()) {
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

  const id12Match = /^(\d{12})<{0,3}$/.exec(opt1);
  const id12 =
    id12Match && id12Match[1].slice(3) === docNumber ? id12Match[1] : null;
  const todayUtc7 = businessDate(now);
  const birthDate = resolveBirthDate(dob, sex, docNumber, id12, todayUtc7);

  return {
    birthDate,
    canonicalId: id12 ?? docNumber,
  };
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

function verifySodAgainstDg1(
  dg1Bytes: Buffer,
  sodBytes: Buffer,
  cscaCerts: X509Certificate[],
): void {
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

  let expectedDg1Hash: Buffer | null = null;
  for (const dgHashSeq of readChildren(ldsChildren[2].value)) {
    const [dgNumNode, dgHashNode] = readChildren(dgHashSeq.value);
    if (
      dgNumNode?.tag === 0x02 &&
      dgHashNode?.tag === 0x04 &&
      decodeSmallInt(dgNumNode.value) === 1
    ) {
      expectedDg1Hash = dgHashNode.value;
      break;
    }
  }
  if (!expectedDg1Hash) {
    fail("CCCD_INVALID_SOD", "EF.SOD không chứa mã băm của EF.DG1.");
  }
  const actualDg1Hash = createHash(ldsHashAlg).update(dg1Bytes).digest();
  if (
    actualDg1Hash.length !== expectedDg1Hash.length ||
    !timingSafeEqual(actualDg1Hash, expectedDg1Hash)
  ) {
    fail(
      "CCCD_HASH_MISMATCH",
      "Dữ liệu ngày sinh EF.DG1 không khớp chữ ký bảo mật EF.SOD.",
    );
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
      !cscaCerts.some((csca) => {
        try {
          return matchedCert.x509.verify(csca.publicKey);
        } catch {
          return false;
        }
      })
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
}

function loadCscaCertificates(pemPath?: string): X509Certificate[] {
  if (!pemPath) return [];
  const raw = readFileSync(pemPath, "utf8");
  const blocks = raw.match(
    /-----BEGIN CERTIFICATE-----[\s\S]+?-----END CERTIFICATE-----/g,
  );
  if (!blocks?.length) {
    throw new Error("CCCD_CSCA_PEM_PATH contains no PEM certificates");
  }
  return blocks.map((block) => new X509Certificate(block));
}

@Injectable()
export class CccdService {
  private readonly logger = new Logger(CccdService.name);
  private readonly cscaCerts: X509Certificate[];
  private readonly hashSecret: string;

  constructor(private readonly config: ConfigService) {
    const pemPath = this.config.get<string>("CCCD_CSCA_PEM_PATH");
    this.cscaCerts = loadCscaCertificates(pemPath);
    this.hashSecret =
      this.config.get<string>("CCCD_HASH_SECRET") ||
      createHmac("sha256", this.config.getOrThrow<string>("JWT_ACCESS_SECRET"))
        .update("n8-cineplex:cccd-hash-key:v1")
        .digest("hex");
  }

  verify(input: CccdInput, now = new Date()): VerifiedCccd {
    if (
      !input ||
      typeof input.dg1 !== "string" ||
      typeof input.sod !== "string" ||
      !/^[A-Za-z0-9+/=]+$/.test(input.dg1.trim()) ||
      !/^[A-Za-z0-9+/=]+$/.test(input.sod.trim())
    ) {
      fail("CCCD_INVALID", "Dữ liệu chip CCCD không đúng định dạng Base64.");
    }
    const dg1Bytes = Buffer.from(input.dg1.trim(), "base64");
    const sodBytes = Buffer.from(input.sod.trim(), "base64");
    if (dg1Bytes.length < 80 || dg1Bytes.length > 256) {
      fail("CCCD_INVALID_DG1", "Kích thước EF.DG1 không hợp lệ.");
    }
    if (sodBytes.length < 256 || sodBytes.length > 16384) {
      fail("CCCD_INVALID_SOD", "Kích thước EF.SOD không hợp lệ.");
    }

    try {
      const parsed = parseDg1(dg1Bytes, now);
      verifySodAgainstDg1(dg1Bytes, sodBytes, this.cscaCerts);
      const cccdHash = createHmac("sha256", this.hashSecret)
        .update(`vnm-cccd:${parsed.canonicalId}`)
        .digest("hex");
      return {
        birthDate: parsed.birthDate,
        cccdHash,
      };
    } catch (error) {
      if (error instanceof BadRequestException) {
        const res = error.getResponse() as { code?: string };
        this.logger.warn(
          `CCCD verification rejected: ${res.code ?? "CCCD_INVALID"}`,
        );
        throw error;
      }
      this.logger.warn("CCCD verification rejected: CCCD_PARSE_ERROR");
      fail(
        "CCCD_INVALID",
        "Không thể xác thực dữ liệu chip CCCD. Vui lòng quét lại thẻ.",
      );
    }
  }
}
