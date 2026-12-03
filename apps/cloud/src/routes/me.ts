
// apps/cloud/src/routes/me.ts
import { Router } from "express";
import { Types } from "mongoose";
import { intToRole } from "@smart-chanting/contracts/roles";
import type { AppConfig } from "../config/env.ts";
import { asyncHandler, AppError } from "../middleware/errors.ts";
import {
  rejectImmutableUsername,
  requireEmailString,
  requireNonEmptyString,
  requirePasswordString,
} from "../middleware/validate.ts";
import { DeviceModel } from "../models/Device.ts";
import { InviteModel } from "../models/Invite.ts";
import { SessionModel } from "../models/Session.ts";
import { UserModel } from "../models/User.ts";
import { acceptInvite, declineInvite } from "../services/invite.ts";
import { deleteAccountTransactional } from "../services/membership.ts";
import { hashPassword, verifyPassword } from "../utils/crypto.ts";
import type { DeviceHubNamespace } from "../services/deviceHub.ts";
import { revokeHubSession } from "../services/deviceHub.ts";

export function createMeRouter(
  config: AppConfig,
  hub: DeviceHubNamespace,
): Router {
  const router = Router();

  router.get(
    "/",
    asyncHandler(async (req, res) => {
      const u = req.auth!.user;

      res.json({
        id: String(u._id),
        first_name: u.first_name,
        last_name: u.last_name,
        username: u.username,
        email: u.email,
        email_verified: u.email_verified,
        created_at: u.created_at.toISOString(),
        updated_at: u.updated_at.toISOString(),
      });
    }),
  );

  router.patch(
    "/",
    rejectImmutableUsername,
    asyncHandler(async (req, res) => {
      const u = req.auth!.user;

      if (req.body?.first_name !== undefined) {
        u.first_name = requireNonEmptyString(req.body.first_name, "first_name", 1, 50);
      }

      if (req.body?.last_name !== undefined) {
        u.last_name = requireNonEmptyString(req.body.last_name, "last_name", 1, 50);
      }

      if (req.body?.email !== undefined) {
        const nextEmail = requireEmailString(req.body.email);

        if (nextEmail !== u.email) {
          const taken = await UserModel.exists({
            email: nextEmail,
            _id: { $ne: u._id },
          });

          if (taken) {
            throw new AppError(409, "EMAIL_TAKEN", "Email is already in use");
          }

          u.email = nextEmail;
        }
      }

      await u.save();

      res.json({
        id: String(u._id),
        first_name: u.first_name,
        last_name: u.last_name,
        username: u.username,
        email: u.email,
        email_verified: u.email_verified,
        updated_at: u.updated_at.toISOString(),
      });
    }),
  );

  router.put(
    "/password",
    asyncHandler(async (req, res) => {
      const currentPassword = requirePasswordString(
        req.body?.current_password,
        "current_password",
        1,
        200,
      );

      const newPassword = requirePasswordString(
        req.body?.new_password,
        "new_password",
        10,
        200,
      );

      const u = req.auth!.user;

      const valid = await verifyPassword(
        currentPassword,
        u.password_hash,
        u.password_salt,
        config.scryptN,
      );

      if (!valid) {
        throw new AppError(401, "UNAUTHENTICATED", "Current password is incorrect");
      }

      const { hash, salt } = await hashPassword(newPassword, config.scryptN);

      u.password_hash = hash;
      u.password_salt = salt;
      await u.save();

      const sessionsBeingRevoked = await SessionModel.find({
        user_id: u._id,
        _id: { $ne: new Types.ObjectId(req.auth!.sessionId) },
        revoked_at: null,
      }).exec();

      await SessionModel.updateMany(
        {
          user_id: u._id,
          _id: { $ne: new Types.ObjectId(req.auth!.sessionId) },
          revoked_at: null,
        },
        { $set: { revoked_at: new Date() } },
      );

      for (const session of sessionsBeingRevoked) {
        if (session.client === "tab" && session.device_id) {
          await revokeHubSession(
            hub,
            String(session.device_id),
            String(session._id),
          );
        }
      }

      res.json({ updated: true });
    }),
  );

  router.delete(
    "/",
    asyncHandler(async (req, res) => {
      const password = requirePasswordString(req.body?.password, "password", 1, 200);
      const u = req.auth!.user;

      const valid = await verifyPassword(
        password,
        u.password_hash,
        u.password_salt,
        config.scryptN,
      );

      if (!valid) {
        throw new AppError(401, "UNAUTHENTICATED", "Invalid password");
      }

      const tabSessions = await SessionModel.find({
        user_id: u._id,
        client: "tab",
        revoked_at: null,
      }).exec();

      await deleteAccountTransactional(u._id);

      for (const session of tabSessions) {
        if (session.device_id) {
          await revokeHubSession(
            hub,
            String(session.device_id),
            String(session._id),
          );
        }
      }

      res.json({ deleted: true });
    }),
  );

  router.get(
    "/sessions",
    asyncHandler(async (req, res) => {
      const sessions = await SessionModel.find({
        user_id: req.auth!.user._id,
        revoked_at: null,
        expires_at: { $gt: new Date() },
      }).exec();

      res.json({
        sessions: sessions.map((s) => ({
          id: String(s._id),
          client: s.client,
          device_id: s.device_id ? String(s.device_id) : null,
          user_agent: s.user_agent,
          last_used_at: s.last_used_at.toISOString(),
          expires_at: s.expires_at.toISOString(),
        })),
      });
    }),
  );

  router.delete(
    "/sessions/:id",
    asyncHandler(async (req, res) => {
      const sid = String(req.params.id);

      if (!Types.ObjectId.isValid(sid)) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid session id");
      }

      const sessionToRevoke = await SessionModel.findOne({
        _id: new Types.ObjectId(sid),
        user_id: req.auth!.user._id,
        revoked_at: null,
      }).exec();

      const updated = await SessionModel.findOneAndUpdate(
        {
          _id: new Types.ObjectId(sid),
          user_id: req.auth!.user._id,
          revoked_at: null,
        },
        { $set: { revoked_at: new Date() } },
        { new: true },
      ).exec();

      if (!updated) {
        throw new AppError(404, "NOT_FOUND", "Session not found");
      }

      if (sessionToRevoke?.client === "tab" && sessionToRevoke.device_id) {
        await revokeHubSession(
          hub,
          String(sessionToRevoke.device_id),
          String(sessionToRevoke._id),
        );
      }

      res.json({ revoked: true, id: String(updated._id) });
    }),
  );

  router.get(
    "/devices",
    asyncHandler(async (req, res) => {
      const u = req.auth!.user;
      const deviceIds = u.linked_devices.map((ld) => ld.device_ID);

      const devices = await DeviceModel.find({
        _id: { $in: deviceIds },
        deleted_at: null,
      }).exec();

      const byId = new Map(devices.map((d) => [String(d._id), d]));

      const items = u.linked_devices
        .map((ld) => {
          const dev = byId.get(String(ld.device_ID));

          if (!dev) return null;

          return {
            device_ID: String(ld.device_ID),
            role: intToRole(ld.role),
            device_name: dev.device_name,
            membership_version: dev.membership_version,
          };
        })
        .filter(Boolean);

      res.json({ devices: items });
    }),
  );

  router.get(
    "/invites",
    asyncHandler(async (req, res) => {
      const invites = await InviteModel.find({
        invitee_user_id: req.auth!.user._id,
      })
        .sort({ created_at: -1 })
        .exec();

      res.json({
        invites: invites.map((inv) => ({
          id: String(inv._id),
          device_id: String(inv.device_id),
          invited_by: String(inv.invited_by),
          role: intToRole(inv.role),
          status: inv.status,
          expires_at: inv.expires_at.toISOString(),
          created_at: inv.created_at.toISOString(),
        })),
      });
    }),
  );

  router.post(
    "/invites/:id/accept",
    asyncHandler(async (req, res) => {
      const result = await acceptInvite(
        String(req.params.id),
        String(req.auth!.user._id),
      );

      res.json(result);
    }),
  );

  router.post(
    "/invites/:id/decline",
    asyncHandler(async (req, res) => {
      const inv = await declineInvite(
        String(req.params.id),
        String(req.auth!.user._id),
      );

      res.json({ id: String(inv._id), status: inv.status });
    }),
  );

  return router;
}
