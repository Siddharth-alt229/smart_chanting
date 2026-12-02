// apps/cloud/src/services/invite.ts
import mongoose, { Types } from "mongoose";
import { intToRole, roleToInt, type RoleName } from "@smart-chanting/contracts/roles";
import { AppError } from "../middleware/errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { InviteModel, type InviteDoc } from "../models/Invite.ts";
import { UserModel } from "../models/User.ts";

const SEVEN_DAYS_MS = 7 * 24 * 60 * 60 * 1000;

function canGrantRole(inviterRole: number, requestedRole: number): boolean {
  if (requestedRole === 2) return inviterRole === 2;
  if (requestedRole === 0 || requestedRole === 1) return inviterRole >= 1;
  return false;
}

export async function createDeviceInvite(params: {
  deviceId: string;
  actorUserId: string;
  identifier: string;
  requestedRole: RoleName | 0 | 1 | 2;
}): Promise<InviteDoc> {
  const roleCode = roleToInt(params.requestedRole);
  const deviceOid = new Types.ObjectId(params.deviceId);
  const actorOid = new Types.ObjectId(params.actorUserId);
  const normalizedId = params.identifier.trim().toLowerCase();

  const device = await DeviceModel.findById(deviceOid).exec();
  if (!device || device.deleted_at) {
    throw new AppError(
      device ? 410 : 404,
      device ? "DEVICE_DELETED" : "NOT_FOUND",
      "Device unavailable",
    );
  }

  const actor = device.users.find((u) => u.user_id.equals(actorOid));
  if (!actor || actor.role < 1) {
    throw new AppError(403, "FORBIDDEN", "Only admins or root_admins can invite users");
  }
  if (!canGrantRole(actor.role, roleCode)) {
    throw new AppError(403, "FORBIDDEN", "Insufficient role to grant requested invite role");
  }

  // P2 2.4: identifier can be username or email
  const invitee = await UserModel.findOne({
    $or: [{ username: normalizedId }, { email: normalizedId }],
  }).exec();
  if (!invitee) {
    throw new AppError(404, "NOT_FOUND", "Invitee user not found");
  }

  if (device.users.some((u) => u.user_id.equals(invitee._id))) {
    throw new AppError(409, "ALREADY_MEMBER", "User is already a member of this device");
  }

  // P2 2.5: expire any stale pending invites before checking / creating
  const now = new Date();
  await InviteModel.updateMany(
    {
      device_id: deviceOid,
      invitee_user_id: invitee._id,
      status: "pending",
      expires_at: { $lte: now },
    },
    { $set: { status: "expired" } },
  );

  const existingPending = await InviteModel.findOne({
    device_id: deviceOid,
    invitee_user_id: invitee._id,
    status: "pending",
    expires_at: { $gt: now },
  }).exec();
  if (existingPending) {
    throw new AppError(409, "VALIDATION_FAILED", "Pending invite already exists for this user");
  }

  return InviteModel.create({
    device_id: deviceOid,
    invitee_user_id: invitee._id,
    invited_by: actorOid,
    role: roleCode,
    status: "pending",
    expires_at: new Date(Date.now() + SEVEN_DAYS_MS),
  });
}

export async function acceptInvite(inviteId: string, userId: string): Promise<{
  invite_id: string;
  device_id: string;
  role: RoleName;
  membership_version: number;
}> {
  const inviteOid = new Types.ObjectId(inviteId);
  const userOid = new Types.ObjectId(userId);

  let expiredError: AppError | null = null;
  let inviterAuthorityError: AppError | null = null;

  const dbSession = await mongoose.startSession();
  try {
    let result!: {
      invite_id: string;
      device_id: string;
      role: RoleName;
      membership_version: number;
    };

    await dbSession.withTransaction(async () => {
      const invite = await InviteModel.findById(inviteOid).session(dbSession).exec();
      if (!invite) {
        throw new AppError(404, "NOT_FOUND", "Invite not found");
      }

      if (!invite.invitee_user_id.equals(userOid)) {
        throw new AppError(403, "FORBIDDEN", "Invite does not belong to current user");
      }

      if (invite.status !== "pending") {
        throw new AppError(409, "INVITE_NOT_PENDING", `Invite is already ${invite.status}`);
      }

      if (invite.expires_at.getTime() <= Date.now()) {
        invite.status = "expired";
        await invite.save({ session: dbSession });

        // Return normally so the status change commits.
        expiredError = new AppError(409, "INVITE_NOT_PENDING", "Invite has expired");
        return;
      }

      const device = await DeviceModel.findById(invite.device_id).session(dbSession).exec();
      if (!device || device.deleted_at) {
        throw new AppError(
          device ? 410 : 404,
          device ? "DEVICE_DELETED" : "NOT_FOUND",
          "Device unavailable",
        );
      }

      // Re-check the inviter's current authority inside the transaction.
      const inviterMember = device.users.find((u) => u.user_id.equals(invite.invited_by));

      if (!inviterMember || !canGrantRole(inviterMember.role, invite.role)) {
        invite.status = "cancelled";
        await invite.save({ session: dbSession });

        // Do not throw inside the transaction: that would roll back
        // the cancellation we just saved.
        inviterAuthorityError = new AppError(
          403,
          "FORBIDDEN",
          "Inviter no longer has authority to grant this role",
        );
        return;
      }

      if (device.users.some((u) => u.user_id.equals(userOid))) {
        throw new AppError(409, "ALREADY_MEMBER", "User is already a member of this device");
      }

      device.users.push({
        user_id: userOid,
        role: invite.role,
        added_by: invite.invited_by,
        added_at: new Date(),
      });

      device.membership_version += 1;
      await device.save({ session: dbSession });

      await UserModel.updateOne(
        { _id: userOid },
        {
          $addToSet: {
            linked_devices: {
              device_ID: device._id,
              role: invite.role,
            },
          },
        },
        { session: dbSession },
      );

      invite.status = "accepted";
      await invite.save({ session: dbSession });

      result = {
        invite_id: String(invite._id),
        device_id: String(device._id),
        role: intToRole(invite.role),
        membership_version: device.membership_version,
      };
    });

    // Throw only after the transaction has committed.
    if (expiredError) {
      throw expiredError;
    }

    if (inviterAuthorityError) {
      throw inviterAuthorityError;
    }

    return result;
  } finally {
    await dbSession.endSession();
  }
}

export async function declineInvite(inviteId: string, userId: string): Promise<InviteDoc> {
  const invite = await InviteModel.findById(inviteId).exec();
  if (!invite) {
    throw new AppError(404, "NOT_FOUND", "Invite not found");
  }
  if (!invite.invitee_user_id.equals(new Types.ObjectId(userId))) {
    throw new AppError(403, "FORBIDDEN", "Invite does not belong to current user");
  }
  if (invite.status !== "pending") {
    throw new AppError(409, "INVITE_NOT_PENDING", `Invite is already ${invite.status}`);
  }
  if (invite.expires_at.getTime() <= Date.now()) {
    invite.status = "expired";
    await invite.save();
    throw new AppError(409, "INVITE_NOT_PENDING", "Invite has expired");
  }
  invite.status = "declined";
  return invite.save();
}

export async function cancelInvite(params: {
  inviteId: string;
  deviceId: string;
  actorUserId: string;
}): Promise<InviteDoc> {
  const inviteOid = new Types.ObjectId(params.inviteId);
  const deviceOid = new Types.ObjectId(params.deviceId);
  const actorOid = new Types.ObjectId(params.actorUserId);

  const invite = await InviteModel.findById(inviteOid).exec();
  if (!invite || !invite.device_id.equals(deviceOid)) {
    throw new AppError(404, "NOT_FOUND", "Invite not found on this device");
  }

  const device = await DeviceModel.findById(deviceOid).exec();
  if (!device || device.deleted_at) {
    throw new AppError(
      device ? 410 : 404,
      device ? "DEVICE_DELETED" : "NOT_FOUND",
      "Device unavailable",
    );
  }

  const actorMember = device.users.find((u) => u.user_id.equals(actorOid));
  const isRootAdmin = actorMember?.role === 2;
  const isCurrentAdminPlusInviter = invite.invited_by.equals(actorOid) && (actorMember?.role ?? 0) >= 1;

  // P2 2.7: Must be current root_admin, or the inviter and still admin+
  if (!isRootAdmin && !isCurrentAdminPlusInviter) {
    throw new AppError(
      403,
      "FORBIDDEN",
      "Only a current root_admin or an active admin+ inviter can cancel this invite",
    );
  }
  if (invite.status !== "pending") {
    throw new AppError(409, "INVITE_NOT_PENDING", `Invite is already ${invite.status}`);
  }

  invite.status = "cancelled";
  return invite.save();
}