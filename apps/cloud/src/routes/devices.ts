// apps/cloud/src/routes/devices.ts
import { Router } from "express";
import { Types } from "mongoose";
import { intToRole } from "@smart-chanting/contracts/roles";
import type { AppConfig } from "../config/env.ts";
import { asyncHandler, AppError, assertObjectId } from "../middleware/errors.ts";
import {
  loadLiveDeviceAndMembership,
  requireDeviceRole,
} from "../middleware/requireRole.ts";
import { requireNonEmptyString, requirePasswordString } from "../middleware/validate.ts";
import { UserModel } from "../models/User.ts";
import { InviteModel } from "../models/Invite.ts";
import { softDeleteDevice } from "../services/device.ts";
import {
  cancelInvite,
  createDeviceInvite,
} from "../services/invite.ts";
import {
  changeMemberRole,
  removeOrLeaveMember,
} from "../services/membership.ts";
import {
  createServiceToken,
  revokeServiceToken,
} from "../services/token.ts";
import { SessionModel } from "../models/Session.ts";
import type { DeviceHubNamespace } from "../services/deviceHub.ts";
import {
  deleteHubDevice,
  revokeHubSession,
} from "../services/deviceHub.ts";

export function createDevicesRouter(
  config: AppConfig,
  hub: DeviceHubNamespace,
): Router {  const router = Router();

  router.get(
    "/:id",
    asyncHandler(async (req, res) => {
      const { device, roleName } = await loadLiveDeviceAndMembership(
        String(req.params.id),
        String(req.auth!.user._id),
      );
      res.json({
        id: String(device._id),
        device_name: device.device_name,
        role: roleName,
        membership_version: device.membership_version,
        library_revision: device.library_revision,
        created_at: device.created_at.toISOString(),
        updated_at: device.updated_at.toISOString(),
      });
    }),
  );

  router.patch(
    "/:id",
    requireDeviceRole("root_admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceName = requireNonEmptyString(req.body?.device_name, "device_name", 1, 80);
      const { device } = await loadLiveDeviceAndMembership(
        String(req.params.id),
        String(req.auth!.user._id),
      );
      device.device_name = deviceName;
      await device.save();
      res.json({
        id: String(device._id),
        device_name: device.device_name,
        updated_at: device.updated_at.toISOString(),
      });
    }),
  );

  router.delete(
    "/:id",
    requireDeviceRole("root_admin", "id"),
    asyncHandler(async (req, res) => {
      const password = requirePasswordString(req.body?.password, "password", 1, 200);
      const result = await softDeleteDevice({
        deviceId: String(req.params.id),
        actorUserId: String(req.auth!.user._id),
        password,
        config,
      });

      await deleteHubDevice(hub, String(req.params.id));

      res.json({ id: String(req.params.id), ...result });
    }),
  );

  router.get(
    "/:id/members",
    asyncHandler(async (req, res) => {
      const { device } = await loadLiveDeviceAndMembership(
        String(req.params.id),
        String(req.auth!.user._id),
      );
      const userIds = device.users.map((m) => m.user_id);
      const users = await UserModel.find({ _id: { $in: userIds } }).exec();
      const userMap = new Map(users.map((u) => [String(u._id), u]));

      res.json({
        membership_version: device.membership_version,
        members: device.users.map((m) => {
          const u = userMap.get(String(m.user_id));
          return {
            user_id: String(m.user_id),
            username: u?.username,
            first_name: u?.first_name,
            last_name: u?.last_name,
            role: intToRole(m.role),
            added_by: String(m.added_by),
            added_at: m.added_at.toISOString(),
          };
        }),
      });
    }),
  );

  router.patch(
    "/:id/members/:userId",
    asyncHandler(async (req, res) => {
      assertObjectId(String(req.params.id), "id");
      assertObjectId(String(req.params.userId), "userId");

      const requestedRole = req.body?.role;
      if (
        requestedRole !== "regular" &&
        requestedRole !== "admin" &&
        requestedRole !== "root_admin" &&
        requestedRole !== 0 &&
        requestedRole !== 1 &&
        requestedRole !== 2
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid role value");
      }

      const { device } = await loadLiveDeviceAndMembership(
        String(req.params.id),
        String(req.auth!.user._id),
      );

      const targetMember = device.users.find(
        (member) => String(member.user_id) === String(req.params.userId),
      );

      const tabSessionToRevoke =
        requestedRole === "regular" || requestedRole === 0
          ? await SessionModel.findOne({
              user_id: req.params.userId,
              device_id: device._id,
              client: "tab",
              revoked_at: null,
            }).exec()
          : null;

      const result = await changeMemberRole({
        deviceId: String(req.params.id),
        targetUserId: String(req.params.userId),
        actorUserId: String(req.auth!.user._id),
        requestedRole,
      });

      if (targetMember && targetMember.role !== 0 && tabSessionToRevoke) {
        await revokeHubSession(
          hub,
          String(device._id),
          String(tabSessionToRevoke._id),
        );
      }

      res.json(result);
    }),
  );

  router.delete(
    "/:id/members/:userId",
    asyncHandler(async (req, res) => {
      assertObjectId(String(req.params.id), "id");
      assertObjectId(String(req.params.userId), "userId");

      const tabSessionToRevoke = await SessionModel.findOne({
        user_id: req.params.userId,
        device_id: new Types.ObjectId(String(req.params.id)),
        client: "tab",
        revoked_at: null,
      }).exec();

      const result = await removeOrLeaveMember({
        deviceId: String(req.params.id),
        targetUserId: String(req.params.userId),
        actorUserId: String(req.auth!.user._id),
      });

      if (tabSessionToRevoke) {
        await revokeHubSession(
          hub,
          String(req.params.id),
          String(tabSessionToRevoke._id),
        );
      }
      
      res.json(result);
    }),
  );

  router.get(
    "/:id/invites",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const { device } = await loadLiveDeviceAndMembership(
        String(req.params.id),
        String(req.auth!.user._id),
      );
      const invites = await InviteModel.find({ device_id: device._id })
        .sort({ created_at: -1 })
        .exec();
      res.json({
        invites: invites.map((inv) => ({
          id: String(inv._id),
          device_id: String(inv.device_id),
          invitee_user_id: String(inv.invitee_user_id),
          invited_by: String(inv.invited_by),
          role: intToRole(inv.role),
          status: inv.status,
          expires_at: inv.expires_at.toISOString(),
        })),
      });
    }),
  );

  router.post(
    "/:id/invites",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      assertObjectId(String(req.params.id), "id");
      const identifier = requireNonEmptyString(req.body?.identifier, "identifier", 1, 120);
      const role = req.body?.role;
      if (
        role !== "regular" &&
        role !== "admin" &&
        role !== "root_admin" &&
        role !== 0 &&
        role !== 1 &&
        role !== 2
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid role");
      }
      const created = await createDeviceInvite({
        deviceId: String(req.params.id),
        actorUserId: String(req.auth!.user._id),
        identifier,
        requestedRole: role,
      });
      res.status(201).json({
        id: String(created._id),
        device_id: String(created.device_id),
        invitee_user_id: String(created.invitee_user_id),
        invited_by: String(created.invited_by),
        role: intToRole(created.role),
        status: created.status,
        expires_at: created.expires_at.toISOString(),
      });
    }),
  );

  router.delete(
    "/:id/invites/:inviteId",
    asyncHandler(async (req, res) => {
      assertObjectId(String(req.params.id), "id");
      assertObjectId(String(req.params.inviteId), "inviteId");

      const cancelled = await cancelInvite({
        inviteId: String(req.params.inviteId),
        deviceId: String(req.params.id),
        actorUserId: String(req.auth!.user._id),
      });
      res.json({ id: String(cancelled._id), status: cancelled.status });
    }),
  );

  router.get(
    "/:id/tokens",
    requireDeviceRole("root_admin", "id"),
    asyncHandler(async (req, res) => {
      const { device } = await loadLiveDeviceAndMembership(
        String(req.params.id),
        String(req.auth!.user._id),
      );
      res.json({
        tokens: device.auth_tokens.map((t) => ({
          token_id: String(t.token_id),
          service_name: t.service_name,
          scopes: t.scopes,
          kind: t.kind,
          generated_by: String(t.generated_by),
          expires_at: t.expires_at ? t.expires_at.toISOString() : null,
          revoked_at: t.revoked_at ? t.revoked_at.toISOString() : null,
          last_used_at: t.last_used_at ? t.last_used_at.toISOString() : null,
        })),
      });
    }),
  );

  router.post(
    "/:id/tokens",
    requireDeviceRole("root_admin", "id"),
    asyncHandler(async (req, res) => {
      assertObjectId(String(req.params.id), "id");
      const serviceName = requireNonEmptyString(req.body?.service_name, "service_name", 1, 80);
      const scopes = Array.isArray(req.body?.scopes) ? req.body.scopes : [];
      const created = await createServiceToken({
        deviceId: String(req.params.id),
        actorUserId: String(req.auth!.user._id),
        serviceName,
        scopes,
        expiresAt: req.body?.expires_at,
        pepper: config.serviceTokenPepper,
      });
      res.status(201).json(created);
    }),
  );

  router.delete(
    "/:id/tokens/:tokenId",
    requireDeviceRole("root_admin", "id"),
    asyncHandler(async (req, res) => {
      assertObjectId(String(req.params.id), "id");
      assertObjectId(String(req.params.tokenId), "tokenId");

      const revoked = await revokeServiceToken({
        deviceId: String(req.params.id),
        tokenId: String(req.params.tokenId),
      });
      res.json(revoked);
    }),
  );

  return router;
}