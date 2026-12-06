import {
  constants,
  createHash,
  generateKeyPairSync,
  sign as cryptoSign,
} from "node:crypto";

function derLen(n) {
  if (n < 0x80) return Buffer.from([n]);
  const bytes = [];
  let v = n;
  while (v > 0) {
    bytes.unshift(v & 0xff);
    v >>= 8;
  }
  return Buffer.from([0x80 | bytes.length, ...bytes]);
}

export function tlv(tagBytes, value) {
  const t = Buffer.isBuffer(tagBytes) ? tagBytes : Buffer.from(tagBytes);
  const v = Buffer.isBuffer(value) ? value : Buffer.from(value);
  return Buffer.concat([t, derLen(v.length), v]);
}

function seq(...items) {
  return tlv([0x30], Buffer.concat(items));
}

function setOf(...items) {
  return tlv([0x31], Buffer.concat(items));
}

function intDer(value) {
  if (typeof value === "number") {
    if (value === 0) return tlv([0x02], Buffer.from([0]));
    const bytes = [];
    let v = value;
    while (v > 0) {
      bytes.unshift(v & 0xff);
      v >>= 8;
    }
    if (bytes[0] & 0x80) bytes.unshift(0);
    return tlv([0x02], Buffer.from(bytes));
  }
  const b = Buffer.from(value);
  return tlv([0x02], b[0] & 0x80 ? Buffer.concat([Buffer.from([0]), b]) : b);
}

function oidDer(oid) {
  const parts = oid.split(".").map(Number);
  const out = [parts[0] * 40 + parts[1]];
  for (let i = 2; i < parts.length; i++) {
    let n = parts[i];
    const enc = [n & 0x7f];
    while (n >= 128) {
      n >>= 7;
      enc.unshift((n & 0x7f) | 0x80);
    }
    out.push(...enc);
  }
  return tlv([0x06], Buffer.from(out));
}

function utf8Str(s) {
  return tlv([0x0c], Buffer.from(s, "utf8"));
}

function printStr(s) {
  return tlv([0x13], Buffer.from(s, "ascii"));
}

function utcTime(s) {
  return tlv([0x17], Buffer.from(s, "ascii"));
}

function bitStr(buf) {
  return tlv([0x03], Buffer.concat([Buffer.from([0]), buf]));
}

function octStr(buf) {
  return tlv([0x04], buf);
}

function algId(oid, params = tlv([0x05], Buffer.alloc(0))) {
  return params ? seq(oidDer(oid), params) : seq(oidDer(oid));
}

function dn(country, cn) {
  return seq(
    setOf(seq(oidDer("2.5.4.6"), printStr(country))),
    setOf(seq(oidDer("2.5.4.3"), utf8Str(cn))),
  );
}

function buildSelfOrSignedCert({
  subjectCountry = "VN",
  subjectCn = "VN Document Signer Test",
  issuerCountry = subjectCountry,
  issuerCn = subjectCn,
  serial = 1001,
  publicKey,
  signingKey,
  sigAlgOid,
  sigAlgParams,
  signFn,
}) {
  const spki = publicKey.export({ type: "spki", format: "der" });
  const sigAlg = algId(sigAlgOid, sigAlgParams);
  const tbs = seq(
    tlv([0xa0], intDer(2)), // v3
    intDer(serial),
    sigAlg,
    dn(issuerCountry, issuerCn),
    seq(utcTime("240101000000Z"), utcTime("350101000000Z")),
    dn(subjectCountry, subjectCn),
    spki,
  );
  const sig = signFn(tbs, signingKey);
  return {
    der: seq(tbs, sigAlg, bitStr(sig)),
    issuerDer: dn(issuerCountry, issuerCn),
    serial,
  };
}

function checkDigit(value) {
  const weights = [7, 3, 1];
  let sum = 0;
  for (let i = 0; i < value.length; i++) {
    const ch = value.charCodeAt(i);
    const d =
      ch >= 48 && ch <= 57 ? ch - 48 : ch >= 65 && ch <= 90 ? ch - 55 : 0;
    sum += d * weights[i % 3];
  }
  return String(sum % 10);
}

export function buildDg1({
  birthDate = "2008-12-06",
  province = "079",
  sex = "M",
  random6 = "012345",
  expiryYYMMDD = "331206",
  issuer = "VNM",
  nationality = "VNM",
  docCode = "ID",
} = {}) {
  const year = Number(birthDate.slice(0, 4));
  const yy = birthDate.slice(2, 4);
  const mm = birthDate.slice(5, 7);
  const dd = birthDate.slice(8, 10);
  const centuryBase = Math.floor((year - 1900) / 100) * 2;
  const g = String(centuryBase + (sex === "F" ? 1 : 0));
  const id12 = `${province}${g}${yy}${random6}`;
  const doc9 = id12.slice(3);
  const dob6 = `${yy}${mm}${dd}`;
  const line1 = `${docCode}${issuer}${doc9}${checkDigit(doc9)}${id12}<<<`;
  const opt2 = "<<<<<<<<<<<";
  const line2Prefix = `${dob6}${checkDigit(dob6)}${sex}${expiryYYMMDD}${checkDigit(expiryYYMMDD)}${nationality}${opt2}`;
  const composite = checkDigit(
    line1.slice(5, 30) +
      line2Prefix.slice(0, 7) +
      line2Prefix.slice(8, 15) +
      opt2,
  );
  const line2 = `${line2Prefix}${composite}`;
  const line3 = "NGUYEN<<VAN<AN<<<<<<<<<<<<<<<<";
  const mrz = `${line1}${line2}${line3}`;
  return {
    id12,
    mrz,
    bytes: tlv([0x61], tlv([0x5f, 0x1f], Buffer.from(mrz, "ascii"))),
  };
}

export function buildCccdFixture({
  birthDate = "2008-12-06",
  random6 = "012345",
  algorithm = "rsa-pkcs1", // rsa-pkcs1 | rsa-pss | ecdsa-p256-der | ecdsa-p256-p1363 | ecdsa-brainpool
  country = "VN",
  csca = null,
  dg1Override = null,
} = {}) {
  const dg1 = buildDg1({ birthDate, random6 });
  const dg1Bytes = dg1Override ?? dg1.bytes;

  let keyPair;
  let sigAlgOid;
  let sigAlgParams;
  let certSigAlgOid;
  let certSigAlgParams;
  let signFn;

  if (algorithm === "rsa-pkcs1") {
    keyPair = generateKeyPairSync("rsa", { modulusLength: 2048 });
    sigAlgOid = "1.2.840.113549.1.1.11";
    sigAlgParams = tlv([0x05], Buffer.alloc(0));
    certSigAlgOid = sigAlgOid;
    certSigAlgParams = sigAlgParams;
    signFn = (data, key) =>
      cryptoSign("sha256", data, { key, padding: constants.RSA_PKCS1_PADDING });
  } else if (algorithm === "rsa-pss") {
    keyPair = generateKeyPairSync("rsa", { modulusLength: 2048 });
    sigAlgOid = "1.2.840.113549.1.1.10";
    sigAlgParams = seq(
      tlv([0xa0], algId("2.16.840.1.101.3.4.2.1")),
      tlv([0xa2], intDer(32)),
    );
    certSigAlgOid = "1.2.840.113549.1.1.11";
    certSigAlgParams = tlv([0x05], Buffer.alloc(0));
    signFn = (data, key) =>
      cryptoSign("sha256", data, {
        key,
        padding: constants.RSA_PKCS1_PSS_PADDING,
        saltLength: 32,
      });
  } else if (
    algorithm === "ecdsa-p256-der" ||
    algorithm === "ecdsa-p256-p1363" ||
    algorithm === "ecdsa-brainpool"
  ) {
    const namedCurve =
      algorithm === "ecdsa-brainpool" ? "brainpoolP256r1" : "prime256v1";
    keyPair = generateKeyPairSync("ec", { namedCurve });
    sigAlgOid = "1.2.840.10045.4.3.2";
    sigAlgParams = null;
    certSigAlgOid = sigAlgOid;
    certSigAlgParams = null;
    const dsaEncoding = algorithm === "ecdsa-p256-p1363" ? "ieee-p1363" : "der";
    signFn = (data, key) => cryptoSign("sha256", data, { key, dsaEncoding });
  } else {
    throw new Error(`Unsupported algorithm: ${algorithm}`);
  }

  const certSignFn =
    algorithm === "rsa-pss"
      ? (data, key) =>
          cryptoSign("sha256", data, {
            key,
            padding: constants.RSA_PKCS1_PADDING,
          })
      : (data, key) =>
          algorithm.startsWith("ecdsa")
            ? cryptoSign("sha256", data, { key, dsaEncoding: "der" })
            : signFn(data, key);

  const dsCert = buildSelfOrSignedCert({
    subjectCountry: country,
    subjectCn: "VN Document Signer",
    issuerCountry: csca ? csca.country : country,
    issuerCn: csca ? csca.cn : "VN Document Signer",
    serial: 20261206,
    publicKey: keyPair.publicKey,
    signingKey: csca ? csca.privateKey : keyPair.privateKey,
    sigAlgOid: csca ? csca.certSigAlgOid : certSigAlgOid,
    sigAlgParams: csca ? csca.certSigAlgParams : certSigAlgParams,
    signFn: csca ? csca.certSignFn : certSignFn,
  });

  const sha256Oid = "2.16.840.1.101.3.4.2.1";
  const ldsBytes = seq(
    intDer(0),
    algId(sha256Oid),
    seq(seq(intDer(1), octStr(createHash("sha256").update(dg1Bytes).digest()))),
  );
  const ldsDigest = createHash("sha256").update(ldsBytes).digest();

  const signedAttrList = Buffer.concat([
    seq(oidDer("1.2.840.113549.1.9.3"), setOf(oidDer("2.23.136.1.1.1"))),
    seq(oidDer("1.2.840.113549.1.9.4"), setOf(octStr(ldsDigest))),
  ]);
  const signedAttrsForSigning = tlv([0x31], signedAttrList);
  const cmsSignature = signFn(signedAttrsForSigning, keyPair.privateKey);

  const signerInfo = seq(
    intDer(1),
    seq(dsCert.issuerDer, intDer(dsCert.serial)),
    algId(sha256Oid),
    tlv([0xa0], signedAttrList),
    algId(sigAlgOid, sigAlgParams),
    octStr(cmsSignature),
  );

  const signedData = seq(
    intDer(3),
    setOf(algId(sha256Oid)),
    seq(oidDer("2.23.136.1.1.1"), tlv([0xa0], octStr(ldsBytes))),
    tlv([0xa0], dsCert.der),
    setOf(signerInfo),
  );

  const sodBytes = tlv(
    [0x77],
    seq(oidDer("1.2.840.113549.1.7.2"), tlv([0xa0], signedData)),
  );

  return {
    id12: dg1.id12,
    dg1Bytes,
    sodBytes,
    dg1: dg1Bytes.toString("base64"),
    sod: sodBytes.toString("base64"),
  };
}

export function buildCscaRoot({
  country = "VN",
  cn = "VN CSCA Root Test",
} = {}) {
  const keyPair = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const certSigAlgOid = "1.2.840.113549.1.1.11";
  const certSigAlgParams = tlv([0x05], Buffer.alloc(0));
  const certSignFn = (data, key) =>
    cryptoSign("sha256", data, { key, padding: constants.RSA_PKCS1_PADDING });
  const cert = buildSelfOrSignedCert({
    subjectCountry: country,
    subjectCn: cn,
    serial: 1,
    publicKey: keyPair.publicKey,
    signingKey: keyPair.privateKey,
    sigAlgOid: certSigAlgOid,
    sigAlgParams: certSigAlgParams,
    signFn: certSignFn,
  });
  const b64 = cert.der
    .toString("base64")
    .match(/.{1,64}/g)
    .join("\n");
  return {
    country,
    cn,
    privateKey: keyPair.privateKey,
    certSigAlgOid,
    certSigAlgParams,
    certSignFn,
    pem: `-----BEGIN CERTIFICATE-----\n${b64}\n-----END CERTIFICATE-----\n`,
  };
}
