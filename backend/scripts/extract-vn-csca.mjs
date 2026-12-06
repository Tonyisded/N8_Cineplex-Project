#!/usr/bin/env node
/**
 * Extract Vietnam (C=VN) CSCA certificates in PEM format from an official
 * ICAO CSCA Master List (.ml), DER certificate (.cer/.der), PEM bundle, or LDIF file.
 *
 * Usage:
 *   node scripts/extract-vn-csca.mjs <input-file> [output-pem-file]
 */
import { X509Certificate } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import process from "node:process";
import { extractCertificatesFromMasterList } from "../dist/auth/cccd.js";

const [inputPath, outputPath] = process.argv.slice(2);
if (!inputPath) {
  console.error(
    "Usage: node scripts/extract-vn-csca.mjs <master-list.ml|bundle.pem|cert.cer> [out.pem]",
  );
  process.exit(1);
}

const raw = readFileSync(inputPath);
let certs = [];

const text = raw.toString("utf8");
const pemBlocks = text.match(
  /-----BEGIN CERTIFICATE-----[\s\S]+?-----END CERTIFICATE-----/g,
);

if (pemBlocks?.length) {
  for (const block of pemBlocks) {
    try {
      const cert = new X509Certificate(block);
      if (
        /(?:^|\n)C=VN(?:\n|$)/i.test(cert.subject) ||
        /(?:^|\n)C=VN(?:\n|$)/i.test(cert.issuer)
      ) {
        certs.push(cert);
      }
    } catch {
      // ignore invalid block
    }
  }
} else {
  try {
    const single = new X509Certificate(raw);
    if (
      /(?:^|\n)C=VN(?:\n|$)/i.test(single.subject) ||
      /(?:^|\n)C=VN(?:\n|$)/i.test(single.issuer)
    ) {
      certs.push(single);
    }
  } catch {
    certs = extractCertificatesFromMasterList(raw, "VN");
  }
}

if (!certs.length) {
  console.error("No Vietnam (C=VN) CSCA certificates found in", inputPath);
  process.exit(2);
}

const uniqueByFp = new Map();
for (const cert of certs) {
  uniqueByFp.set(cert.fingerprint256, cert);
}
const deduped = [...uniqueByFp.values()];
const pemOutput = deduped.map((c) => c.toString().trim()).join("\n\n") + "\n";

for (const cert of deduped) {
  console.log(
    `[VN CSCA] subject=${cert.subject.replace(/\n/g, ", ")} valid=${cert.validFrom}..${cert.validTo} sha256=${cert.fingerprint256}`,
  );
}

if (outputPath) {
  writeFileSync(outputPath, pemOutput, "utf8");
  console.log(`Wrote ${deduped.length} Vietnam CSCA certificate(s) to ${outputPath}`);
} else {
  process.stdout.write(pemOutput);
}
