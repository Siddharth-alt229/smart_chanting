
import type { Request, RequestHandler } from "express";
import type { AppConfig } from "../config/env.ts";
import { AppError } from "./errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { hmacSha256Hex } from "../utils/crypto.ts";

export type PlaybackScope = "status:read" | "playback:control";

export function isValidServiceTokenFormat(token: string): boolean {
  return /^sct_live_[a-f0-9]{48}$/i.test(token);
}

export function serviceTokenBelongsToDevice(
  tokenDeviceId: string,
  requestedDeviceId: string,
): boolean {
  return tokenDeviceId.toLowerCase() === requestedDeviceId.toLowerCase();
}

export function isServiceTokenActive(
  entry: {
    kind: string;
    revoked_at: Date | null;
    expires_at: Date | null;
  },
  now = new Date(),
): boolean {
  return (
    entry.kind === "api" &&
    entry.revoked_at === null &&
    (entry.expires_at === null || entry.expires_at.getTime() > now.getTime())
  );
}

export function serviceTokenHasScope(
  scopes: string[],
  requiredScope: PlaybackScope,
): boolean {
  return scopes.includes(requiredScope);
}

declare global {
  namespace Express {
    interface Request {
      serviceAuth?: {
        deviceId: string;
        tokenId: string;
      };
    }
  }
}

function readBearerToken(req: Request): string | null {
  const header = req.header("authorization") ?? "";
  const match = /^Bearer ([^\s]+)$/i.exec(header);
  return match?.[1] ?? null;
}

export function createPlaybackAuth(
  config: AppConfig,
  requiredScope: PlaybackScope,
  userAuthenticate: RequestHandler,
): RequestHandler {
  return (req, res, next) => {
    const token = readBearerToken(req);

    // A service token must never fall through to JWT authentication.
    if (!token?.startsWith("sct_")) {
      return userAuthenticate(req, res, next);
    }

    void (async () => {
      if (!isValidServiceTokenFormat(token)) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid service token");
      }

      const deviceId = String(req.params.id ?? "");
      if (!/^[a-f\d]{24}$/i.test(deviceId)) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid device id");
      }

      const tokenHash = hmacSha256Hex(config.serviceTokenPepper, token);
      const device = await DeviceModel.findOne({
        "auth_tokens.token_hash": tokenHash,
      }).exec();

      if (!device) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid service token");
      }

      if (device.deleted_at) {
        throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
      }

      if (!serviceTokenBelongsToDevice(String(device._id), deviceId)) {
        throw new AppError(403, "FORBIDDEN", "Service token belongs to another device");
      }

      const entry = device.auth_tokens.find(
        (candidate) => candidate.token_hash === tokenHash,
      );

      if (!entry || !isServiceTokenActive(entry)) {
        throw new AppError(401, "UNAUTHENTICATED", "Service token is revoked or expired");
      }

      if (!serviceTokenHasScope(entry.scopes, requiredScope)) {
        throw new AppError(403, "FORBIDDEN", "Service token lacks the required scope", {
          required_scope: requiredScope,
        });
      }

      // Recheck active state atomically while updating last_used_at. This prevents
      // a token revoked between the read above and this write from being accepted.
      const updated = await DeviceModel.updateOne(
        {
          _id: device._id,
          deleted_at: null,
          auth_tokens: {
            $elemMatch: {
              token_hash: tokenHash,
              kind: "api",
              revoked_at: null,
              scopes: requiredScope,
              $or: [
                { expires_at: null },
                { expires_at: { $gt: new Date() } },
              ],
            },
          },
        },
        {
          $set: { "auth_tokens.$.last_used_at": new Date() },
        },
      ).exec();

      if (updated.matchedCount !== 1) {
        throw new AppError(401, "UNAUTHENTICATED", "Service token is no longer active");
      }

      req.serviceAuth = {
        deviceId,
        tokenId: String(entry.token_id),
      };
      next();
    })().catch(next);
  };
}
