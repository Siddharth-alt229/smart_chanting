// apps/cloud/src/services/token.ts
import { Types } from "mongoose";
import type { ServiceTokenScope } from "@smart-chanting/contracts/types";
import { AppError } from "../middleware/errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { hmacSha256Hex, randomTokenHex } from "../utils/crypto.ts";

const ALLOWED_SCOPES: ReadonlySet<string> = new Set([
  "status:read",
  "playback:control",
  "library:read",
]);

export async function createServiceToken(params: {
  deviceId: string;
  actorUserId: string;
  serviceName: string;
  scopes: string[];
  expiresAt?: string | null;
  pepper: string;
}): Promise<{
  token_id: string;
  token: string;
  service_name: string;
  scopes: ServiceTokenScope[];
  expires_at: string | null;
}> {
  const device = await DeviceModel.findById(params.deviceId).exec();
  if (!device || device.deleted_at) {
    throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
  }

  const activeTokens = device.auth_tokens.filter((t) => t.revoked_at === null);
  if (activeTokens.length >= 20) {
    throw new AppError(400, "VALIDATION_FAILED", "Maximum 20 live service tokens per device reached");
  }

  if (!Array.isArray(params.scopes) || params.scopes.length === 0) {
    throw new AppError(400, "VALIDATION_FAILED", "At least one scope is required");
  }
  for (const s of params.scopes) {
    if (!ALLOWED_SCOPES.has(s)) {
      throw new AppError(400, "VALIDATION_FAILED", `Invalid scope: ${s}`);
    }
  }

  let parsedExpiry: Date | null = null;
  if (params.expiresAt !== undefined && params.expiresAt !== null) {
    const dt = new Date(params.expiresAt);
    if (Number.isNaN(dt.getTime()) || dt.getTime() <= Date.now()) {
      throw new AppError(400, "VALIDATION_FAILED", "expires_at must be a valid future ISO timestamp");
    }
    parsedExpiry = dt;
  }

  const rawSecret = `sct_live_${randomTokenHex(24)}`;
  const tokenHash = hmacSha256Hex(params.pepper, rawSecret);
  const tokenId = new Types.ObjectId();
  const validScopes = params.scopes as ServiceTokenScope[];

  device.auth_tokens.push({
    token_id: tokenId,
    service_name: params.serviceName,
    token_hash: tokenHash,
    scopes: validScopes,
    kind: "api",
    generated_by: new Types.ObjectId(params.actorUserId),
    expires_at: parsedExpiry,
    revoked_at: null,
    last_used_at: null,
  });
  await device.save();

  return {
    token_id: String(tokenId),
    token: rawSecret,
    service_name: params.serviceName,
    scopes: validScopes,
    expires_at: parsedExpiry ? parsedExpiry.toISOString() : null,
  };
}

export async function revokeServiceToken(params: {
  deviceId: string;
  tokenId: string;
}): Promise<{ token_id: string; revoked_at: string }> {
  const device = await DeviceModel.findById(params.deviceId).exec();
  if (!device || device.deleted_at) {
    throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
  }

  const entry = device.auth_tokens.find((t) => String(t.token_id) === params.tokenId);
  if (!entry) {
    throw new AppError(404, "NOT_FOUND", "Service token not found");
  }
  if (!entry.revoked_at) {
    entry.revoked_at = new Date();
    await device.save();
  }
  return {
    token_id: String(entry.token_id),
    revoked_at: entry.revoked_at.toISOString(),
  };
}