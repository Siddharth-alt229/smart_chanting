// apps/cloud/src/middleware/authenticate.ts
import type { Request, RequestHandler } from "express";
import { DeviceModel } from "../models/Device.ts";
import { UserModel, type UserDoc } from "../models/User.ts";
import { SessionModel } from "../models/Session.ts";
import { verifyJwtHs256 } from "../utils/crypto.ts";
import { AppError } from "./errors.ts";

export interface AuthContext {
  user: UserDoc;
  sessionId: string;
  client: "web" | "tab" | "mobile";
  deviceId?: string;
}

declare global {
  namespace Express {
    interface Request {
      auth?: AuthContext;
    }
  }
}

export function createAuthenticateMiddleware(jwtAccessSecret: string): RequestHandler {
  return async (req: Request, _res, next) => {
    try {
      const authHeader = req.header("authorization") ?? "";
      const [scheme, token] = authHeader.split(" ");
      if (scheme !== "Bearer" || !token) {
        throw new AppError(401, "UNAUTHENTICATED", "Missing or malformed Bearer token");
      }

      const claims = verifyJwtHs256(token, jwtAccessSecret);
      if (!claims) {
        throw new AppError(401, "TOKEN_EXPIRED", "Access token is invalid or expired");
      }

      const sub = typeof claims.sub === "string" ? claims.sub : "";
      const sid = typeof claims.sid === "string" ? claims.sid : "";
      const client = claims.client;
      if (
        !sub ||
        !sid ||
        (client !== "web" && client !== "tab" && client !== "mobile")
      ) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid token claims");
      }

      const session = await SessionModel.findOne({
        _id: sid,
        user_id: sub,
        revoked_at: null,
        expires_at: { $gt: new Date() },
      }).exec();
      if (!session) {
        throw new AppError(401, "UNAUTHENTICATED", "Session has been revoked or expired");
      }

      // 2.6: If tab session's device was deleted, return 410 DEVICE_DELETED
      const claimDeviceId =
        typeof claims.device_id === "string"
          ? claims.device_id
          : session.device_id
            ? String(session.device_id)
            : undefined;
      if (client === "tab" && claimDeviceId) {
        const dev = await DeviceModel.findById(claimDeviceId).exec();
        if (!dev || dev.deleted_at) {
          throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
        }
      }

      const user = await UserModel.findById(sub).exec();
      if (!user) {
        throw new AppError(401, "UNAUTHENTICATED", "User account no longer exists");
      }

      req.auth = {
        user,
        sessionId: String(session._id),
        client,
        deviceId: claimDeviceId,
      };
      next();
    } catch (err) {
      next(err);
    }
  };
}