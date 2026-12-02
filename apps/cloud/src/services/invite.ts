// apps/cloud/src/services/invite.ts
import mongoose, { Types } from "mongoose";
import { intToRole, roleToInt, type RoleName } from "@smart-chanting/contracts/roles";
import { AppError } from "../middleware/errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { InviteModel, type InviteDoc } from "../models/Invite.ts";
import { UserModel } from "../models/User.ts";

const SEVEN_DAYS_MS = 7 * 24 * 60 * 60 * 1000;

export async function createDeviceInvite(params: {
  deviceId: string;
  actorUserId: string;
  inviteeUserId: string;
  requestedRole: RoleName | 0 | 1 | 2;
}): Promise<InviteDoc> {
  const roleCode = roleToInt(params.requestedRole);
  const deviceOid = new Types.ObjectId(params.deviceId);
  const actorOid = new Types.ObjectId(params.actorUserId);
  const inviteeOid = new Types.ObjectId(params.inviteeUserId);

  const device = await DeviceModel.findById(deviceOid).exec();
  if (!device || device.deleted_at) {
    throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
  }

  const actor = device.users.find((u) => u.user_id.equals(actorOid));
  if (!actor || actor.role < 1) {
    throw new AppError(403, "FORBIDDEN", "Only admins or root_admins can invite users");
  }
  if (roleCode === 2 && actor.role !== 2) {
    throw new AppError(403, "FORBIDDEN", "Only root_admin can invite as root_admin");
  }

  const invitee = await UserModel.findById(inviteeOid).exec();
  if (!invitee) {
    throw new AppError(404, "NOT_FOUND", "Invitee user not found");
  }

  if (device.users.some((u) => u.user_id.equals(inviteeOid))) {
    throw new AppError(409, "ALREADY_MEMBER", "User is already a member of this device");
  }

  const existingPending = await InviteModel.findOne({
    device_id: deviceOid,
    invitee_user_id: inviteeOid,
    status: "pending",
  }).exec();
  if (existingPending) {
    throw new AppError(409, "VALIDATION_FAILED", "Pending invite already exists for this user");
  }

  return InviteModel.create({
    device_id: deviceOid,
    invitee_user_id: inviteeOid,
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
        throw new AppError(409, "INVITE_NOT_PENDING", "Invite has expired");
      }

      const device = await DeviceModel.findById(invite.device_id).session(dbSession).exec();
      if (!device || device.deleted_at) {
        throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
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
  invite.status = "declined";
  return invite.save();
}

export async function cancelInvite(inviteId: string, actorUserId: string): Promise<InviteDoc> {
  const invite = await InviteModel.findById(inviteId).exec();
  if (!invite) {
    throw new AppError(404, "NOT_FOUND", "Invite not found");
  }
  const device = await DeviceModel.findById(invite.device_id).exec();
  if (!device || device.deleted_at) {
    throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
  }

  const actorOid = new Types.ObjectId(actorUserId);
  const actorMember = device.users.find((u) => u.user_id.equals(actorOid));
  const isInviter = invite.invited_by.equals(actorOid);
  const isRootAdmin = actorMember?.role === 2;

  if (!isInviter && !isRootAdmin) {
    throw new AppError(403, "FORBIDDEN", "Only the inviter or a root_admin can cancel this invite");
  }
  if (invite.status !== "pending") {
    throw new AppError(409, "INVITE_NOT_PENDING", `Invite is already ${invite.status}`);
  }

  invite.status = "cancelled";
  return invite.save();
}