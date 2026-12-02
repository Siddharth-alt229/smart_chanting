// apps/cloud/src/middleware/authenticate.ts
import type { Request, RequestHandler } from "express";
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

      const user = await UserModel.findById(sub).exec();
      if (!user) {
        throw new AppError(401, "UNAUTHENTICATED", "User account no longer exists");
      }

      req.auth = {
        user,
        sessionId: String(session._id),
        client,
        deviceId: typeof claims.device_id === "string" ? claims.device_id : undefined,
      };
      next();
    } catch (err) {
      next(err);
    }
  };
}