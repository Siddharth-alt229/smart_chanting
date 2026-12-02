// apps/cloud/src/utils/crypto.ts
import crypto from "node:crypto";

export interface EncryptedBlob {
  iv: string;
  ciphertext: string;
  tag: string;
}

export const DEFAULT_SCRYPT_N = 16384;
export const SCRYPT_R = 8;
export const SCRYPT_P = 5;
const SCRYPT_KEYLEN = 64;

export function effectiveScryptN(configuredN?: number): number {
  const candidate = typeof configuredN === "number" && Number.isFinite(configuredN)
    ? Math.floor(configuredN)
    : DEFAULT_SCRYPT_N;
  // The locked baseline is enforced in every environment; NODE_ENV is not a security boundary.
  const n = Math.max(candidate, DEFAULT_SCRYPT_N);
  if ((n & (n - 1)) !== 0 || n > 1_048_576) {
    throw new Error("SCRYPT_N must be a power of two between 16384 and 1048576");
  }
  return n;
}

function parseStoredScryptHash(stored: string, fallbackN: number): {
  N: number;
  r: number;
  p: number;
  hex: string;
} {
  const parts = stored.split("$");
  if (parts.length === 5 && parts[0] === "scrypt") {
    const N = Number(parts[1]);
    const r = Number(parts[2]);
    const p = Number(parts[3]);
    const hex = parts[4];
    if (Number.isInteger(N) && N >= 1024 && Number.isInteger(r) && r >= 1 && Number.isInteger(p) && p >= 1 && hex) {
      return { N, r, p, hex };
    }
  }
  return { N: fallbackN, r: SCRYPT_R, p: 1, hex: stored };
}

export function hashPassword(
  password: string,
  scryptN = DEFAULT_SCRYPT_N,
): Promise<{ hash: string; salt: string }> {
  // 3.2: Never trim passwords
  const N = effectiveScryptN(scryptN);
  const salt = crypto.randomBytes(16).toString("hex");
  return new Promise((resolve, reject) => {
    crypto.scrypt(
      password,
      salt,
      SCRYPT_KEYLEN,
      { N, r: SCRYPT_R, p: SCRYPT_P, maxmem: Math.max(32 * 1024 * 1024, 128 * N * SCRYPT_R + 1024 * 1024) },
      (err, derivedKey) => {
        if (err) return reject(err);
        resolve({
          hash: `scrypt$${N}$${SCRYPT_R}$${SCRYPT_P}$${derivedKey.toString("hex")}`,
          salt,
        });
      },
    );
  });
}

export function verifyPassword(
  password: string,
  expectedStored: string,
  salt: string,
  scryptN = DEFAULT_SCRYPT_N,
): Promise<boolean> {
  // 3.2: Never trim passwords
  const parsed = parseStoredScryptHash(expectedStored, effectiveScryptN(scryptN));
  return new Promise((resolve, reject) => {
    crypto.scrypt(
      password,
      salt,
      SCRYPT_KEYLEN,
      {
        N: parsed.N,
        r: parsed.r,
        p: parsed.p,
        maxmem: Math.max(32 * 1024 * 1024, 128 * parsed.N * parsed.r + 1024 * 1024),
      },
      (err, derivedKey) => {
        if (err) return reject(err);
        const expectedBuf = Buffer.from(parsed.hex, "hex");
        if (expectedBuf.length !== derivedKey.length) return resolve(false);
        resolve(crypto.timingSafeEqual(expectedBuf, derivedKey));
      },
    );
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

/**
 * 3.3: Import base64 SPKI DER public key and verify it is an EC P-256 key.
 * Returns normalized DER buffer and raw SPKI DER bytes for fingerprinting.
 */
export function parseEcP256SpkiPublicKey(base64SpkiDer: string): {
  keyObject: crypto.KeyObject;
  derBytes: Buffer;
} {
  const trimmed = base64SpkiDer.trim();
  if (!trimmed || !/^[A-Za-z0-9+/=]+$/.test(trimmed)) {
    throw new Error("Invalid base64 SPKI DER public key");
  }
  const derBytes = Buffer.from(trimmed, "base64");
  if (derBytes.length === 0) {
    throw new Error("Empty SPKI DER public key");
  }

  const keyObject = crypto.createPublicKey({
    key: derBytes,
    format: "der",
    type: "spki",
  });

  if (keyObject.asymmetricKeyType !== "ec") {
    throw new Error("Public key must be EC");
  }
  const curve = keyObject.asymmetricKeyDetails?.namedCurve;
  if (curve !== "prime256v1" && curve !== "P-256") {
    throw new Error("EC public key must use P-256 (prime256v1)");
  }

  return { keyObject, derBytes };
}

export function fingerprintSpkiPublicKeyHex(base64SpkiDer: string): string {
  const { derBytes } = parseEcP256SpkiPublicKey(base64SpkiDer);
  return sha256Hex(derBytes);
}

/**
 * 3.3: Verify base64 DER ECDSA signature over nonce using EC P-256 SPKI DER public key.
 * Rejects hex/non-base64 or non-DER inputs.
 */
export function verifyEcdsaP256Signature(
  base64SpkiDerPublicKey: string,
  nonce: string,
  signatureBase64Der: string,
): boolean {
  try {
    const trimmedSig = signatureBase64Der.trim();
    if (!trimmedSig || !/^[A-Za-z0-9+/=]+$/.test(trimmedSig)) {
      return false;
    }
    const sigBuf = Buffer.from(trimmedSig, "base64");
    if (sigBuf.length === 0) {
      return false;
    }
    const { keyObject } = parseEcP256SpkiPublicKey(base64SpkiDerPublicKey);
    return crypto.verify("sha256", Buffer.from(nonce, "utf8"), keyObject, sigBuf);
  } catch {
    return false;
  }
}