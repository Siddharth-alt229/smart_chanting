import crypto from "node:crypto";
import type { AppConfig } from "../config/env.ts";
import { AppError } from "../middleware/errors.ts";

export interface CloudinaryUploadSignature {
  cloud_name: string;
  api_key: string;
  timestamp: number;
  signature: string;
  public_id: string;
  resource_type: "raw";
  type: "private";
}

function sha1(value: string): string {
  return crypto.createHash("sha1").update(value).digest("hex");
}

function signParams(
  params: Record<string, string | number>,
  secret: string,
): string {
  const serialized = Object.keys(params)
    .sort()
    .map((key) => `${key}=${params[key]}`)
    .join("&");

  return sha1(serialized + secret);
}

function cloudinaryAuth(config: AppConfig): string {
  return `Basic ${Buffer.from(
    `${config.cloudinaryApiKey}:${config.cloudinaryApiSecret}`,
  ).toString("base64")}`;
}

export function createRawUploadSignature(
  config: AppConfig,
  publicId: string,
): CloudinaryUploadSignature {
  const timestamp = Math.floor(Date.now() / 1000);
  const params = {
    public_id: publicId,
    timestamp,
    type: "private",
  };

  return {
    cloud_name: config.cloudinaryCloudName,
    api_key: config.cloudinaryApiKey,
    timestamp,
    signature: signParams(params, config.cloudinaryApiSecret),
    public_id: publicId,
    resource_type: "raw",
    type: "private",
  };
}

export async function verifyRawAssets(
  config: AppConfig,
  assets: Array<{
    publicId: string;
    expectedBytes: number;
  }>,
): Promise<void> {
  for (let i = 0; i < assets.length; i += 100) {
    const batch = assets.slice(i, i + 100);

    const url = new URL(
      `https://api.cloudinary.com/v1_1/${encodeURIComponent(
        config.cloudinaryCloudName,
      )}/resources/raw/private`,
    );

    for (const asset of batch) {
      url.searchParams.append("public_ids[]", asset.publicId);
    }

    url.searchParams.set("max_results", "100");

    const response = await fetch(url, {
      headers: { authorization: cloudinaryAuth(config) },
    });

    if (!response.ok) {
      throw new AppError(
        503,
        "RELAY_UNAVAILABLE",
        "Could not verify uploaded Cloudinary parts",
      );
    }

    const body = await response.json() as {
      resources?: Array<{
        public_id?: string;
        bytes?: number;
        type?: string;
      }>;
    };

    const found = new Map(
      (body.resources ?? []).map((asset) => [
        asset.public_id,
        asset,
      ]),
    );

    for (const expected of batch) {
      const actual = found.get(expected.publicId);

      if (
        !actual ||
        actual.type !== "private" ||
        actual.bytes !== expected.expectedBytes
      ) {
        throw new AppError(
          422,
          "VALIDATION_FAILED",
          "Cloudinary part metadata does not match the declared upload",
          {
            public_id: expected.publicId,
            found: Boolean(actual),
            expected_bytes: expected.expectedBytes,
            actual_bytes: actual?.bytes ?? null,
            expected_type: "private",
            actual_type: actual?.type ?? null,
          },
        );
      }
    }
  }
}

export function createPrivateDownloadUrl(
  config: AppConfig,
  publicId: string,
  format: string,
  lifetimeSeconds = 300,
): string {
  const timestamp = Math.floor(Date.now() / 1000);
  const expiresAt = timestamp + lifetimeSeconds;

  const params = {
    expires_at: expiresAt,
    format,
    public_id: publicId,
    timestamp,
  };

  const signature = signParams(params, config.cloudinaryApiSecret);

  const url = new URL(
    `https://api.cloudinary.com/v1_1/${encodeURIComponent(
      config.cloudinaryCloudName,
    )}/raw/download`,
  );

  url.searchParams.set("timestamp", String(timestamp));
  url.searchParams.set("public_id", publicId);
  url.searchParams.set("format", format);
  url.searchParams.set("expires_at", String(expiresAt));
  url.searchParams.set("signature", signature);
  url.searchParams.set("api_key", config.cloudinaryApiKey);

  return url.toString();
}


export async function deleteRawAssets(
  config: AppConfig,
  publicIds: string[],
): Promise<void> {
  if (publicIds.length === 0) return;

  const url =
    `https://api.cloudinary.com/v1_1/${encodeURIComponent(
      config.cloudinaryCloudName,
    )}/resources/raw/private`;

  for (let i = 0; i < publicIds.length; i += 100) {
    const batch = publicIds.slice(i, i + 100);

    const body = new URLSearchParams();

    for (const publicId of batch) {
      body.append("public_ids[]", publicId);
    }

    const response = await fetch(url, {
      method: "DELETE",
      headers: {
        authorization: cloudinaryAuth(config),
        "content-type": "application/x-www-form-urlencoded",
      },
      body: body.toString(),
    });

    if (!response.ok) {
      throw new AppError(
        503,
        "RELAY_UNAVAILABLE",
        "Cloudinary asset cleanup failed",
      );
    }
  }
}
