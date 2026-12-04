// apps/cloud/src/config/env.ts
export interface Env {
  API_OBJECT: DurableObjectNamespace;
  DEVICE_HUB: DurableObjectNamespace;
  MONGODB_URI: string;
  JWT_ACCESS_SECRET: string;
  REFRESH_TOKEN_PEPPER: string;
  FINGERPRINT_AES_KEY_HEX: string;
  FINGERPRINT_HMAC_KEY: string;
  SERVICE_TOKEN_PEPPER: string;
  SCRYPT_N?: string;
  COOKIE_SECURE?: string;
  CLOUDINARY_CLOUD_NAME: string;
  CLOUDINARY_API_KEY: string;
  CLOUDINARY_API_SECRET: string;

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
  cloudinaryCloudName: string;
  cloudinaryApiKey: string;
  cloudinaryApiSecret: string;
}

function requireSecret(name: string, val: unknown, minLen = 16): string {
  if (typeof val !== "string" || val.trim().length < minLen) {
    throw new Error(`Missing or too short required secret: ${name} (min ${minLen} chars)`);
  }
  return val;
}

export function parseEnv(env: Env): AppConfig {
  if (typeof env.MONGODB_URI !== "string" || env.MONGODB_URI.trim().length === 0) {
    throw new Error("Missing required configuration: MONGODB_URI");
  }

  const jwtAccessSecret = requireSecret("JWT_ACCESS_SECRET", env.JWT_ACCESS_SECRET, 32);
  const refreshTokenPepper = requireSecret("REFRESH_TOKEN_PEPPER", env.REFRESH_TOKEN_PEPPER, 16);
  const fingerprintHmacKey = requireSecret("FINGERPRINT_HMAC_KEY", env.FINGERPRINT_HMAC_KEY, 16);
  const serviceTokenPepper = requireSecret("SERVICE_TOKEN_PEPPER", env.SERVICE_TOKEN_PEPPER, 16);

  if (
    typeof env.FINGERPRINT_AES_KEY_HEX !== "string" ||
    !/^[0-9a-fA-F]{32,}$/.test(env.FINGERPRINT_AES_KEY_HEX.trim())
  ) {
    throw new Error("FINGERPRINT_AES_KEY_HEX must be a valid hex string of at least 16 bytes");
  }

  const aesBytes = Buffer.from(env.FINGERPRINT_AES_KEY_HEX.trim(), "hex");
  if (aesBytes.length < 16) {
    throw new Error("FINGERPRINT_AES_KEY_HEX must provide at least 16 bytes");
  }

  const configuredScryptN = Number(env.SCRYPT_N ?? "16384");
  const scryptN =
    Number.isInteger(configuredScryptN) && configuredScryptN >= 16384
      ? configuredScryptN
      : 16384;

  if ((scryptN & (scryptN - 1)) !== 0 || scryptN > 1_048_576) {
    throw new Error("SCRYPT_N must be a power of two between 16384 and 1048576");
  }

  const cloudinaryCloudName = requireSecret(
    "CLOUDINARY_CLOUD_NAME",
    env.CLOUDINARY_CLOUD_NAME,
    1,
  );
  const cloudinaryApiKey = requireSecret(
    "CLOUDINARY_API_KEY",
    env.CLOUDINARY_API_KEY,
    1,
  );
  const cloudinaryApiSecret = requireSecret(
    "CLOUDINARY_API_SECRET",
    env.CLOUDINARY_API_SECRET,
    1,
  );

  return {
    mongodbUri: env.MONGODB_URI.trim(),
    jwtAccessSecret,
    refreshTokenPepper,
    fingerprintAes128Key: aesBytes.subarray(0, 16),
    fingerprintHmacKey,
    serviceTokenPepper,
    scryptN,
    cloudinaryCloudName,
    cloudinaryApiKey,
    cloudinaryApiSecret,
    cookieSecure: (env.COOKIE_SECURE ?? "true") !== "false",
  };
}