// apps/cloud/src/routes/tab.ts
import { Router, type RequestHandler } from "express";
import { Types } from "mongoose";
import { intToRole } from "@smart-chanting/contracts/roles";
import type { AppConfig } from "../config/env.ts";
import { asyncHandler, AppError } from "../middleware/errors.ts";
import {
  createLoginRateLimitMiddleware,
  extractClientIp,
  type LoginRateLimiter,
} from "../middleware/rateLimit.ts";
import { requireNonEmptyString } from "../middleware/validate.ts";
import { DeviceModel } from "../models/Device.ts";
import { SessionModel } from "../models/Session.ts";
import { UserModel } from "../models/User.ts";
import {
  createTabChallenge,
  rekeyDevice,
  verifyAndConsumeChallenge,
} from "../services/device.ts";
import {
  encryptAes128Gcm,
  hmacSha256Hex,
  randomTokenHex,
  sha256Hex,
  signJwtHs256,
  verifyPassword,
} from "../utils/crypto.ts";

const NINETY_DAYS_MS = 90 * 24 * 60 * 60 * 1000;

export function createTabRouter(
  config: AppConfig,
  limiter: LoginRateLimiter,
  authenticateMiddleware: RequestHandler,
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
    createLoginRateLimitMiddleware(limiter, (b) =>
      typeof b.username === "string" ? b.username.trim().toLowerCase() : "",
    ),
    asyncHandler(async (req, res) => {
      const ip = extractClientIp(req.headers);
      const username = requireNonEmptyString(req.body?.username, "username", 3, 30).toLowerCase();
      const password = requireNonEmptyString(req.body?.password, "password", 1, 200);
      const publicKey = requireNonEmptyString(req.body?.public_key, "public_key", 16, 4096);
      const nonce = requireNonEmptyString(req.body?.nonce, "nonce", 4, 256);
      const signature = requireNonEmptyString(req.body?.signature, "signature", 16, 2048);
      const deviceName =
        typeof req.body?.device_name === "string" && req.body.device_name.trim()
          ? req.body.device_name.trim().slice(0, 80)
          : "Samsung Tab SM-T580";

      const keys = [`ip:${ip}`, `acct:${username}`];

      const user = await UserModel.findOne({ username }).exec();
      if (
        !user ||
        !(await verifyPassword(password, user.password_hash, user.password_salt, config.scryptN))
      ) {
        limiter.recordFailure(keys);
        throw new AppError(401, "UNAUTHENTICATED", "Invalid username or password");
      }

      const fingerprintHash = await verifyAndConsumeChallenge({
        publicKey,
        nonce,
        signature,
        hmacKey: config.fingerprintHmacKey,
      });

      limiter.clear(keys);

      let device = await DeviceModel.findOne({
        fingerprint_hash: fingerprintHash,
        deleted_at: null,
      }).exec();

      if (!device) {
        const rawFingerprint = sha256Hex(publicKey.trim());
        device = await DeviceModel.create({
          fingerprint_enc: encryptAes128Gcm(rawFingerprint, config.fingerprintAes128Key),
          fingerprint_hash: fingerprintHash,
          public_key: publicKey.trim(),
          device_name: deviceName,
          users: [
            {
              user_id: user._id,
              role: 2,
              added_by: user._id,
              added_at: new Date(),
            },
          ],
          auth_tokens: [],
          membership_version: 1,
          library_revision: 0,
          deleted_at: null,
        });

        await UserModel.updateOne(
          { _id: user._id },
          {
            $addToSet: {
              linked_devices: {
                device_ID: device._id,
                role: 2,
              },
            },
          },
        );
      } else {
        const member = device.users.find((m) => m.user_id.equals(user._id));
        if (!member || member.role < 1) {
          throw new AppError(
            403,
            "TAB_LOGIN_FORBIDDEN",
            "Only admin or root_admin members may log in on the tablet",
          );
        }
      }

      await SessionModel.updateMany(
        { device_id: device._id, client: "tab", revoked_at: null },
        { $set: { revoked_at: new Date() } },
      );

      const rawRefresh = randomTokenHex(32);
      const refreshHash = hmacSha256Hex(config.refreshTokenPepper, rawRefresh);
      const tabSession = await SessionModel.create({
        user_id: user._id,
        client: "tab",
        device_id: device._id,
        refresh_token_hash: refreshHash,
        family_id: randomTokenHex(16),
        expires_at: new Date(Date.now() + NINETY_DAYS_MS),
        revoked_at: null,
        user_agent: String(req.header("user-agent") ?? "android-tab"),
        last_used_at: new Date(),
      });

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

      const memberEntry = device.users.find((m) => m.user_id.equals(user._id))!;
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

      await SessionModel.updateOne(sessionQuery, { $set: { revoked_at: new Date() } }).exec();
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
      const password = requireNonEmptyString(req.body?.password, "password", 1, 200);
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

      const updated = await rekeyDevice({
        deviceId,
        actorUserId: String(req.auth.user._id),
        password,
        newPublicKey,
        newFingerprintHash,
        config,
      });

      res.status(200).json({
        id: String(updated._id),
        device_name: updated.device_name,
        rekeyed: true,
      });
    }),
  );

  return router;
}