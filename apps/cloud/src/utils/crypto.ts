// apps/cloud/src/utils/crypto.ts
import crypto from "node:crypto";

export interface EncryptedBlob {
  iv: string;
  ciphertext: string;
  tag: string;
}

export function hashPassword(
  password: string,
  scryptN = 8192,
): Promise<{ hash: string; salt: string }> {
  const salt = crypto.randomBytes(16).toString("hex");
  return new Promise((resolve, reject) => {
    crypto.scrypt(password, salt, 64, { N: scryptN, r: 8, p: 1 }, (err, derivedKey) => {
      if (err) return reject(err);
      resolve({ hash: derivedKey.toString("hex"), salt });
    });
  });
}

export function verifyPassword(
  password: string,
  expectedHex: string,
  salt: string,
  scryptN = 8192,
): Promise<boolean> {
  return new Promise((resolve, reject) => {
    crypto.scrypt(password, salt, 64, { N: scryptN, r: 8, p: 1 }, (err, derivedKey) => {
      if (err) return reject(err);
      const a = Buffer.from(expectedHex, "hex");
      const b = derivedKey;
      if (a.length !== b.length) return resolve(false);
      resolve(crypto.timingSafeEqual(a, b));
    });
  });
}

export function sha256Hex(input: string | Buffer): string {
  return crypto.createHash("sha256").update(input).digest("hex");
}

export function hmacSha256Hex(key: string, input: string): string {
  return crypto.createHmac("sha256", key).update(input).digest("hex");
}

export function encryptAes128Gcm(plaintext: string, key16: Buffer): EncryptedBlob {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv("aes-128-gcm", key16, iv);
  const enc = Buffer.concat([cipher.update(plaintext, "utf8"), cipher.final()]);
  const tag = cipher.getAuthTag();
  return {
    iv: iv.toString("base64"),
    ciphertext: enc.toString("base64"),
    tag: tag.toString("base64"),
  };
}

export function decryptAes128Gcm(blob: EncryptedBlob, key16: Buffer): string {
  const decipher = crypto.createDecipheriv(
    "aes-128-gcm",
    key16,
    Buffer.from(blob.iv, "base64"),
  );
  decipher.setAuthTag(Buffer.from(blob.tag, "base64"));
  return Buffer.concat([
    decipher.update(Buffer.from(blob.ciphertext, "base64")),
    decipher.final(),
  ]).toString("utf8");
}

export function randomTokenHex(bytes = 32): string {
  return crypto.randomBytes(bytes).toString("hex");
}

export function signJwtHs256(
  payload: Record<string, unknown>,
  secret: string,
  expiresInSec = 900,
): string {
  const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
  const now = Math.floor(Date.now() / 1000);
  const body = Buffer.from(
    JSON.stringify({ ...payload, iat: now, exp: now + expiresInSec }),
  ).toString("base64url");
  const sig = crypto
    .createHmac("sha256", secret)
    .update(`${header}.${body}`)
    .digest("base64url");
  return `${header}.${body}.${sig}`;
}

export function verifyJwtHs256(
  token: string,
  secret: string,
): Record<string, unknown> | null {
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  const [header, body, sig] = parts;
  const expected = crypto
    .createHmac("sha256", secret)
    .update(`${header}.${body}`)
    .digest("base64url");
  const a = Buffer.from(sig);
  const b = Buffer.from(expected);
  if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) return null;
  try {
    const parsed = JSON.parse(Buffer.from(body, "base64url").toString("utf8")) as Record<
      string,
      unknown
    >;
    const exp = Number(parsed.exp);
    if (!Number.isFinite(exp) || Math.floor(Date.now() / 1000) >= exp) {
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

export function verifyEcdsaP256Signature(
  pemOrDerPublicKey: string,
  nonce: string,
  signatureBase64OrHex: string,
): boolean {
  try {
    const sigBuf = /^[0-9a-fA-F]+$/.test(signatureBase64OrHex)
      ? Buffer.from(signatureBase64OrHex, "hex")
      : Buffer.from(signatureBase64OrHex, "base64");
    return crypto.verify("sha256", Buffer.from(nonce, "utf8"), pemOrDerPublicKey, sigBuf);
  } catch {
    return false;
  }
}