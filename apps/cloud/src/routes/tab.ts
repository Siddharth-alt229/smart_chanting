// apps/cloud/src/routes/tab.ts
import { Router, type RequestHandler } from "express";
import mongoose from "mongoose";
import { Types } from "mongoose";
import { intToRole } from "@smart-chanting/contracts/roles";
import type { AppConfig } from "../config/env.ts";
import { asyncHandler, AppError } from "../middleware/errors.ts";
import {
  createLoginRateLimitMiddleware,
  type LoginRateLimiter,
} from "../middleware/rateLimit.ts";
import { requireNonEmptyString, requirePasswordString } from "../middleware/validate.ts";
import { DeviceModel } from "../models/Device.ts";
import { SessionModel, type SessionDoc } from "../models/Session.ts";
import { UserModel } from "../models/User.ts";
import {
  createTabChallenge,
  findOrCreateDeviceForTabLogin,
  rekeyDevice,
  verifyAndConsumeChallenge,
} from "../services/device.ts";
import {
  hmacSha256Hex,
  randomTokenHex,
  signJwtHs256,
  verifyPassword,
} from "../utils/crypto.ts";

import type { DeviceHubNamespace } from "../services/deviceHub.ts";
import {
  deleteHubDevice,
  revokeHubSession,
} from "../services/deviceHub.ts";

const NINETY_DAYS_MS = 90 * 24 * 60 * 60 * 1000;

export function createTabRouter(
  config: AppConfig,
  limiter: LoginRateLimiter,
  authenticateMiddleware: RequestHandler,
  hub: DeviceHubNamespace,
): Router {
  const router = Router();

  router.post(
    "/challenge",
    asyncHandler(async (req, res) => {
      const publicKey = requireNonEmptyString(req.body?.public_key, "public_key", 16, 4096);
      const challenge = await createTabChallenge(publicKey, config.fingerprintHmacKey);
      res.status(200).json(challenge);
    }),
  );

  router.post(
    "/login",
    createLoginRateLimitMiddleware(limiter, async (b) => {
      const username = typeof b.username === "string" ? b.username.trim().toLowerCase() : "";
      if (!username) return [];
      const user = await UserModel.findOne({ username }).select("_id").exec();
      return user ? [String(user._id)] : [username];
    }),
    asyncHandler(async (req, res) => {
      const username = requireNonEmptyString(req.body?.username, "username", 3, 30).toLowerCase();
      const password = requirePasswordString(req.body?.password, "password", 1, 200);
      const publicKey = requireNonEmptyString(req.body?.public_key, "public_key", 16, 4096);
      const nonce = requireNonEmptyString(req.body?.nonce, "nonce", 4, 256);
      const signature = requireNonEmptyString(req.body?.signature, "signature", 16, 2048);
      const deviceName =
        typeof req.body?.device_name === "string" && req.body.device_name.trim()
          ? req.body.device_name.trim().slice(0, 80)
          : "Samsung Tab SM-T580";

      const user = await UserModel.findOne({ username }).exec();
      if (
        !user ||
        !(await verifyPassword(password, user.password_hash, user.password_salt, config.scryptN))
      ) {
        // The reserved attempt remains counted on invalid credentials.
        throw new AppError(401, "UNAUTHENTICATED", "Invalid username or password");
      }

      const fingerprintHash = await verifyAndConsumeChallenge({
        publicKey,
        nonce,
        signature,
        hmacKey: config.fingerprintHmacKey,
      });

      const { device } = await findOrCreateDeviceForTabLogin({
        userId: user._id,
        publicKey,
        fingerprintHash,
        deviceName,
        config,
      });

      const member = device.users.find((m) => m.user_id.equals(user._id));
      if (!member || member.role < 1) {
        throw new AppError(
          403,
          "TAB_LOGIN_FORBIDDEN",
          "Only admin or root_admin members may log in on the tablet",
        );
      }

      // Password, challenge signature, device identity, and membership
      // authorization have all succeeded. Only now refund the reserved attempt.
      if (req.loginRateLimitReservationId) {
        await limiter.refundSuccess(
          req.loginRateLimitKeys ?? [],
          req.loginRateLimitReservationId,
        );
      }

      // Replace the one live tab session transactionally. The partial unique index
      // on (device_id, client) is the final guard against concurrent logins.

      const previousTabSession = await SessionModel.findOne({
        device_id: device._id,
        client: "tab",
        revoked_at: null,
      }).exec();

      const rawRefresh = randomTokenHex(32);
      const refreshHash = hmacSha256Hex(config.refreshTokenPepper, rawRefresh);
      const dbSession = await mongoose.startSession();
      let tabSession: SessionDoc | undefined;
      try {
        await dbSession.withTransaction(async () => {
          const now = new Date();
          await SessionModel.updateMany(
            { device_id: device._id, client: "tab", revoked_at: null },
            { $set: { revoked_at: now } },
            { session: dbSession },
          );
          const [created] = await SessionModel.create(
            [{
              user_id: user._id,
              client: "tab",
              device_id: device._id,
              refresh_token_hash: refreshHash,
              previous_refresh_token_hashes: [],
              family_id: randomTokenHex(16),
              expires_at: new Date(now.getTime() + NINETY_DAYS_MS),
              revoked_at: null,
              user_agent: String(req.header("user-agent") ?? "android-tab"),
              last_used_at: now,
            }],
            { session: dbSession },
          );
          tabSession = created;
        });
      } catch (err: unknown) {
        const code = err && typeof err === "object" && "code" in err ? err.code : undefined;
        if (code === 11000) {
          throw new AppError(409, "VALIDATION_FAILED", "A tablet login is already being established; retry");
        }
        throw err;
      } finally {
        await dbSession.endSession();
      }
      if (previousTabSession) {
        await revokeHubSession(
          hub,
          String(device._id),
          String(previousTabSession._id),
        );
      }
      if (!tabSession) throw new AppError(500, "VALIDATION_FAILED", "Could not create tablet session");

      const accessToken = signJwtHs256(
        {
          sub: String(user._id),
          sid: String(tabSession._id),
          client: "tab",
          device_id: String(device._id),
        },
        config.jwtAccessSecret,
        900,
      );

      const memberEntry = member;
      res.status(200).json({
        access_token: accessToken,
        refresh_token: rawRefresh,
        expires_in: 900,
        device: {
          id: String(device._id),
          device_name: device.device_name,
          role: intToRole(memberEntry.role),
          membership_version: device.membership_version,
        },
      });
    }),
  );

  // P1 1.4: Logout requires authentication, client: "tab", and revokes that session only.
  router.post(
    "/logout",
    authenticateMiddleware,
    asyncHandler(async (req, res) => {
      if (!req.auth || req.auth.client !== "tab") {
        throw new AppError(403, "FORBIDDEN", "Tab session token required");
      }

      const sessionQuery: Record<string, unknown> = {
        user_id: req.auth.user._id,
        client: "tab",
        revoked_at: null,
      };
      if (req.auth.sessionId && Types.ObjectId.isValid(req.auth.sessionId)) {
        sessionQuery._id = new Types.ObjectId(req.auth.sessionId);
      } else if (req.auth.deviceId && Types.ObjectId.isValid(req.auth.deviceId)) {
        sessionQuery.device_id = new Types.ObjectId(req.auth.deviceId);
      }

      const sessionToRevoke = await SessionModel.findOne(sessionQuery).exec();

      await SessionModel.updateOne(
        sessionQuery,
        { $set: { revoked_at: new Date() } },
      ).exec();

      if (sessionToRevoke?.device_id) {
        await revokeHubSession(
          hub,
          String(sessionToRevoke.device_id),
          String(sessionToRevoke._id),
        );
      }

      res.status(200).json({ logged_out: true });
    }),
  );

  // P1 1.4: Re-key requires authenticated root_admin, password, and challenge signed by new key.
  router.post(
    "/rekey",
    authenticateMiddleware,
    asyncHandler(async (req, res) => {
      if (!req.auth) {
        throw new AppError(401, "UNAUTHENTICATED", "Authentication required");
      }

      const deviceId = requireNonEmptyString(req.body?.device_id, "device_id", 1, 64);
      const password = requirePasswordString(req.body?.password, "password", 1, 200);
      const newPublicKey = requireNonEmptyString(
        req.body?.new_public_key,
        "new_public_key",
        16,
        4096,
      );
      const nonce = requireNonEmptyString(req.body?.nonce, "nonce", 4, 256);
      const signature = requireNonEmptyString(req.body?.signature, "signature", 16, 2048);

      if (!Types.ObjectId.isValid(deviceId)) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid device_id");
      }

      const device = await DeviceModel.findById(new Types.ObjectId(deviceId)).exec();
      if (!device || device.deleted_at) {
        throw new AppError(
          device ? 410 : 404,
          device ? "DEVICE_DELETED" : "NOT_FOUND",
          "Device unavailable",
        );
      }

      const actorMember = device.users.find((m) => m.user_id.equals(req.auth!.user._id));
      if (!actorMember || actorMember.role !== 2) {
        throw new AppError(403, "FORBIDDEN", "Only a root_admin can re-key this device");
      }

      const passwordOk = await verifyPassword(
        password,
        req.auth.user.password_hash,
        req.auth.user.password_salt,
        config.scryptN,
      );
      if (!passwordOk) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid password");
      }

      const newFingerprintHash = await verifyAndConsumeChallenge({
        publicKey: newPublicKey,
        nonce,
        signature,
        hmacKey: config.fingerprintHmacKey,
      });

      const tabSessionToRevoke = await SessionModel.findOne({
        device_id: new Types.ObjectId(deviceId),
        client: "tab",
        revoked_at: null,
      }).exec();

      const updated = await rekeyDevice({
        deviceId,
        actorUserId: String(req.auth.user._id),
        password,
        newPublicKey,
        newFingerprintHash,
        config,
      });

      for (const deletedDeviceId of updated.deletedDeviceIds) {
        await deleteHubDevice(hub, deletedDeviceId);
      }

      if (tabSessionToRevoke) {
        await revokeHubSession(
          hub,
          deviceId,
          String(tabSessionToRevoke._id),
        );
      }

      res.status(200).json({
        id: String(updated.device._id),
        device_name: updated.device.device_name,
        rekeyed: true,
      });
    }),
  );

  return router;
}