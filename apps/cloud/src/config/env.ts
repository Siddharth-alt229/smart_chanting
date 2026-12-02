// apps/cloud/src/config/env.ts
export interface Env {
  API_OBJECT: DurableObjectNamespace;
  MONGODB_URI: string;
  JWT_ACCESS_SECRET: string;
  REFRESH_TOKEN_PEPPER: string;
  FINGERPRINT_AES_KEY_HEX: string; // 32 bytes (64 hex chars) -> first 16 bytes used for AES-128-GCM
  FINGERPRINT_HMAC_KEY: string;
  SERVICE_TOKEN_PEPPER: string;
  SCRYPT_N?: string;
  COOKIE_SECURE?: string;
}

export interface AppConfig {
  mongodbUri: string;
  jwtAccessSecret: string;
  refreshTokenPepper: string;
  fingerprintAes128Key: Buffer;
  fingerprintHmacKey: string;
  serviceTokenPepper: string;
  scryptN: number;
  cookieSecure: boolean;
}

export function parseEnv(env: Env): AppConfig {
  const scryptN = Number(env.SCRYPT_N ?? "8192");
  const aesBytes = Buffer.from(env.FINGERPRINT_AES_KEY_HEX, "hex");
  if (aesBytes.length < 16) {
    throw new Error("FINGERPRINT_AES_KEY_HEX must provide at least 16 bytes");
  }
  return {
    mongodbUri: env.MONGODB_URI,
    jwtAccessSecret: env.JWT_ACCESS_SECRET,
    refreshTokenPepper: env.REFRESH_TOKEN_PEPPER,
    fingerprintAes128Key: aesBytes.subarray(0, 16),
    fingerprintHmacKey: env.FINGERPRINT_HMAC_KEY,
    serviceTokenPepper: env.SERVICE_TOKEN_PEPPER,
    scryptN: Number.isFinite(scryptN) && scryptN >= 1024 ? scryptN : 8192,
    cookieSecure: (env.COOKIE_SECURE ?? "true") !== "false",
  };
}