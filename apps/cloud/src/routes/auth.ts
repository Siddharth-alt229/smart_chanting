// apps/cloud/src/routes/auth.ts
import { Router } from "express";
import passport from "passport";
import { Types } from "mongoose";
import type { AppConfig } from "../config/env.ts";
import { asyncHandler, AppError } from "../middleware/errors.ts";
import {
  createLoginRateLimitMiddleware,
  extractClientIp,
  type LoginRateLimiter,
} from "../middleware/rateLimit.ts";
import { requireNonEmptyString } from "../middleware/validate.ts";
import { DeviceModel } from "../models/Device.ts";
import { UserModel, type UserDoc } from "../models/User.ts";
import { SessionModel } from "../models/Session.ts";
import {
  hashPassword,
  hmacSha256Hex,
  randomTokenHex,
  signJwtHs256,
} from "../utils/crypto.ts";

const WEB_REFRESH_COOKIE = "sc_refresh_token";
const THIRTY_DAYS_MS = 30 * 24 * 60 * 60 * 1000;
const NINETY_DAYS_MS = 90 * 24 * 60 * 60 * 1000;

function extractRefreshToken(req: { header: (name: string) => string | undefined; body?: Record<string, unknown> }): string {
  const cookieHeader = String(req.header("cookie") ?? "");
  const cookieMatch = cookieHeader.match(
    new RegExp(`(?:^|;\\s*)${WEB_REFRESH_COOKIE}=([^;]+)`),
  );
  const bodyRefresh = typeof req.body?.refresh_token === "string" ? req.body.refresh_token : "";
  return bodyRefresh || (cookieMatch ? decodeURIComponent(cookieMatch[1]) : "");
}

export function createAuthRouter(config: AppConfig, limiter: LoginRateLimiter): Router {
  const router = Router();

  router.post(
    "/register",
    asyncHandler(async (req, res) => {
      const firstName = requireNonEmptyString(req.body?.first_name, "first_name", 1, 50);
      const lastName = requireNonEmptyString(req.body?.last_name, "last_name", 1, 50);
      const username = requireNonEmptyString(req.body?.username, "username", 3, 30).toLowerCase();
      const email = requireNonEmptyString(req.body?.email, "email", 5, 120).toLowerCase();
      const password = requireNonEmptyString(req.body?.password, "password", 10, 200);

      if (!/^[a-z0-9_.]{3,30}$/.test(username)) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "username must match ^[a-z0-9_.]{3,30}$",
          { field: "username" },
        );
      }
      if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid email format", { field: "email" });
      }

      if (await UserModel.exists({ username })) {
        throw new AppError(409, "USERNAME_TAKEN", "Username is already taken");
      }
      if (await UserModel.exists({ email })) {
        throw new AppError(409, "EMAIL_TAKEN", "Email is already registered");
      }

      const { hash, salt } = await hashPassword(password, config.scryptN);
      const user = await UserModel.create({
        first_name: firstName,
        last_name: lastName,
        username,
        email,
        email_verified: false,
        password_hash: hash,
        password_salt: salt,
        linked_devices: [],
      });

      res.status(201).json({
        user: {
          id: String(user._id),
          first_name: user.first_name,
          last_name: user.last_name,
          username: user.username,
          email: user.email,
          email_verified: user.email_verified,
          created_at: user.created_at.toISOString(),
          updated_at: user.updated_at.toISOString(),
        },
      });
    }),
  );

  router.post(
    "/login",
    createLoginRateLimitMiddleware(limiter, (b) =>
      typeof b.identifier === "string" ? b.identifier.trim().toLowerCase() : "",
    ),
    (req, res, next) => {
      const ip = extractClientIp(req.headers);
      const acct =
        typeof req.body?.identifier === "string"
          ? req.body.identifier.trim().toLowerCase()
          : "";
      const keys = acct ? [`ip:${ip}`, `acct:${acct}`] : [`ip:${ip}`];

      passport.authenticate(
        "local",
        { session: false },
        async (err: unknown, user: UserDoc | false | null) => {
          try {
            if (err) return next(err);
            if (!user) {
              limiter.recordFailure(keys);
              return next(new AppError(401, "UNAUTHENTICATED", "Invalid credentials"));
            }

            limiter.clear(keys);
            const client = req.body?.client === "mobile" ? "mobile" : "web";
            const rawRefresh = randomTokenHex(32);
            const refreshHash = hmacSha256Hex(config.refreshTokenPepper, rawRefresh);
            const familyId = randomTokenHex(16);
            const ttlMs = client === "web" ? THIRTY_DAYS_MS : NINETY_DAYS_MS;

            const sessionDoc = await SessionModel.create({
              user_id: user._id,
              client,
              refresh_token_hash: refreshHash,
              family_id: familyId,
              expires_at: new Date(Date.now() + ttlMs),
              revoked_at: null,
              user_agent: String(req.header("user-agent") ?? ""),
              last_used_at: new Date(),
            });

            const accessToken = signJwtHs256(
              {
                sub: String(user._id),
                sid: String(sessionDoc._id),
                client,
              },
              config.jwtAccessSecret,
              900,
            );

            if (client === "web") {
              res.cookie(WEB_REFRESH_COOKIE, rawRefresh, {
                httpOnly: true,
                secure: config.cookieSecure,
                sameSite: "strict",
                path: "/api/v1/auth",
                maxAge: THIRTY_DAYS_MS,
              });
              res.status(200).json({
                access_token: accessToken,
                expires_in: 900,
                user: {
                  id: String(user._id),
                  first_name: user.first_name,
                  last_name: user.last_name,
                  username: user.username,
                  email: user.email,
                },
              });
              return;
            }

            res.status(200).json({
              access_token: accessToken,
              refresh_token: rawRefresh,
              expires_in: 900,
              user: {
                id: String(user._id),
                first_name: user.first_name,
                last_name: user.last_name,
                username: user.username,
                email: user.email,
              },
            });
          } catch (e) {
            next(e);
          }
        },
      )(req, res, next);
    },
  );

  router.post(
    "/refresh",
    asyncHandler(async (req, res) => {
      const rawRefresh = extractRefreshToken(req);
      if (!rawRefresh) {
        throw new AppError(401, "UNAUTHENTICATED", "Refresh token missing");
      }

      const tokenHash = hmacSha256Hex(config.refreshTokenPepper, rawRefresh);
      const existing = await SessionModel.findOne({ refresh_token_hash: tokenHash }).exec();
      if (!existing) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid refresh token");
      }

      // P2 2.6: If session belongs to a soft-deleted device, return 410 DEVICE_DELETED
      // before reuse detection so the tab knows to wipe.
      if (existing.device_id) {
        const device = await DeviceModel.findById(existing.device_id).exec();
        if (!device || device.deleted_at) {
          throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
        }
      }

      // Reuse detection: if already revoked or expired, revoke entire session family
      if (existing.revoked_at || existing.expires_at.getTime() <= Date.now()) {
        await SessionModel.updateMany(
          { family_id: existing.family_id, revoked_at: null },
          { $set: { revoked_at: new Date() } },
        );
        throw new AppError(
          401,
          "TOKEN_EXPIRED",
          "Refresh token reuse or expiry detected; session family revoked",
        );
      }

      existing.revoked_at = new Date();
      await existing.save();

      const nextRawRefresh = randomTokenHex(32);
      const nextHash = hmacSha256Hex(config.refreshTokenPepper, nextRawRefresh);
      const ttlMs = existing.client === "web" ? THIRTY_DAYS_MS : NINETY_DAYS_MS;

      const rotated = await SessionModel.create({
        user_id: existing.user_id,
        client: existing.client,
        device_id: existing.device_id,
        refresh_token_hash: nextHash,
        family_id: existing.family_id,
        expires_at: new Date(Date.now() + ttlMs),
        revoked_at: null,
        user_agent: existing.user_agent,
        last_used_at: new Date(),
      });

      const accessPayload: Record<string, unknown> = {
        sub: String(existing.user_id),
        sid: String(rotated._id),
        client: existing.client,
      };
      if (existing.device_id) {
        accessPayload.device_id = String(existing.device_id);
      }
      const accessToken = signJwtHs256(accessPayload, config.jwtAccessSecret, 900);

      if (existing.client === "web") {
        res.cookie(WEB_REFRESH_COOKIE, nextRawRefresh, {
          httpOnly: true,
          secure: config.cookieSecure,
          sameSite: "strict",
          path: "/api/v1/auth",
          maxAge: THIRTY_DAYS_MS,
        });
        res.status(200).json({ access_token: accessToken, expires_in: 900 });
        return;
      }

      res.status(200).json({
        access_token: accessToken,
        refresh_token: nextRawRefresh,
        expires_in: 900,
      });
    }),
  );

  // P1 1.1: Remove session_id from body; revoke only the session proven by
  // refresh token (cookie or body) or caller's authenticated sessionId.
  router.post(
    "/logout",
    asyncHandler(async (req, res) => {
      const rawRefresh = extractRefreshToken(req);
      let revoked = false;

      if (rawRefresh) {
        const tokenHash = hmacSha256Hex(config.refreshTokenPepper, rawRefresh);
        const updated = await SessionModel.findOneAndUpdate(
          { refresh_token_hash: tokenHash, revoked_at: null },
          { $set: { revoked_at: new Date() } },
        ).exec();
        if (updated) revoked = true;
      }

      if (!revoked && req.auth?.sessionId && Types.ObjectId.isValid(req.auth.sessionId)) {
        await SessionModel.updateOne(
          {
            _id: new Types.ObjectId(req.auth.sessionId),
            user_id: req.auth.user._id,
            revoked_at: null,
          },
          { $set: { revoked_at: new Date() } },
        );
      }

      res.clearCookie(WEB_REFRESH_COOKIE, { path: "/api/v1/auth" });
      res.status(200).json({ logged_out: true });
    }),
  );

  return router;
}