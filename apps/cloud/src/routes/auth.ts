// apps/cloud/src/routes/auth.ts
import { Router, type RequestHandler } from "express";
import passport from "passport";
import { Types } from "mongoose";
import type { AppConfig } from "../config/env.ts";
import { asyncHandler, AppError } from "../middleware/errors.ts";
import {
  createLoginRateLimitMiddleware,
  type LoginRateLimiter,
} from "../middleware/rateLimit.ts";
import { requireNonEmptyString, requirePasswordString } from "../middleware/validate.ts";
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

export function createAuthRouter(
  config: AppConfig,
  limiter: LoginRateLimiter,
  authenticateMiddleware: RequestHandler,
): Router {
  const router = Router();

  router.post(
    "/register",
    asyncHandler(async (req, res) => {
      const firstName = requireNonEmptyString(req.body?.first_name, "first_name", 1, 50);
      const lastName = requireNonEmptyString(req.body?.last_name, "last_name", 1, 50);
      const username = requireNonEmptyString(req.body?.username, "username", 3, 30).toLowerCase();
      const email = requireNonEmptyString(req.body?.email, "email", 5, 120).toLowerCase();
      const password = requirePasswordString(req.body?.password, "password", 10, 200);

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
    createLoginRateLimitMiddleware(limiter, async (b) => {
      const identifier = typeof b.identifier === "string" ? b.identifier.trim().toLowerCase() : "";
      if (!identifier) return [];
      // Username and email aliases resolve to the same canonical account bucket.
      const user = await UserModel.findOne({ $or: [{ username: identifier }, { email: identifier }] })
        .select("username email")
        .exec();
      return user ? [String(user._id)] : [identifier];
    }),
    (req, res, next) => {
      passport.authenticate(
        "local",
        { session: false },
        async (err: unknown, user: UserDoc | false | null) => {
          try {
            if (err) return next(err);
            if (!user) {
              // The reserved attempt remains in the buckets on authentication failure.
              return next(new AppError(401, "UNAUTHENTICATED", "Invalid credentials"));
            }

            if (req.loginRateLimitReservationId) {
              await limiter.refundSuccess(
                req.loginRateLimitKeys ?? [],
                req.loginRateLimitReservationId,
              );
            }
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
      const existing = await SessionModel.findOne({
        $or: [
          { refresh_token_hash: tokenHash },
          { previous_refresh_token_hashes: tokenHash },
        ],
      }).exec();
      if (!existing) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid refresh token");
      }

      // A deleted tab must learn that the device is gone before token-reuse handling.
      if (existing.device_id) {
        const device = await DeviceModel.findById(existing.device_id).exec();
        if (!device || device.deleted_at) {
          throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
        }
      }

      const now = new Date();
      const isCurrentToken = existing.refresh_token_hash === tokenHash;
      if (!isCurrentToken || existing.revoked_at || existing.expires_at.getTime() <= now.getTime()) {
        await SessionModel.updateMany(
          { family_id: existing.family_id, revoked_at: null },
          { $set: { revoked_at: now } },
        );
        throw new AppError(
          401,
          "TOKEN_EXPIRED",
          "Refresh token reuse or expiry detected; session family revoked",
        );
      }

      const nextRawRefresh = randomTokenHex(32);
      const nextHash = hmacSha256Hex(config.refreshTokenPepper, nextRawRefresh);
      const ttlMs = existing.client === "web" ? THIRTY_DAYS_MS : NINETY_DAYS_MS;
      const rotated = await SessionModel.findOneAndUpdate(
        {
          _id: existing._id,
          refresh_token_hash: tokenHash,
          revoked_at: null,
          expires_at: { $gt: now },
        },
        {
          $set: {
            refresh_token_hash: nextHash,
            expires_at: new Date(now.getTime() + ttlMs),
            last_used_at: now,
          },
          $addToSet: { previous_refresh_token_hashes: tokenHash },
        },
        { new: true, runValidators: true },
      ).exec();

      if (!rotated) {
        // Another request won the compare-and-swap. The old token is now replayed;
        // revoke the family rather than allowing two refresh branches.
        await SessionModel.updateMany(
          { family_id: existing.family_id, revoked_at: null },
          { $set: { revoked_at: new Date() } },
        );
        throw new AppError(401, "TOKEN_EXPIRED", "Refresh token reuse detected; session family revoked");
      }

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
  const optionalAuthenticate: RequestHandler = (req, res, next) => {
    if (!req.header("authorization")) return next();
    return authenticateMiddleware(req, res, next);
  };

  router.post(
    "/logout",
    optionalAuthenticate,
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