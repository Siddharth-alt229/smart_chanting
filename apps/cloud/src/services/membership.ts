// apps/cloud/src/services/membership.ts
import mongoose, { Types } from "mongoose";
import { intToRole, roleToInt, type RoleName } from "@smart-chanting/contracts/roles";
import { AppError } from "../middleware/errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { InviteModel } from "../models/Invite.ts";
import { SessionModel } from "../models/Session.ts";
import { UserModel } from "../models/User.ts";

function countRootAdmins(users: Array<{ user_id: Types.ObjectId; role: number }>): number {
  return users.filter((u) => u.role === 2).length;
}

async function cleanupRevokedRootAdminArtifacts(
  session: mongoose.ClientSession,
  deviceId: Types.ObjectId,
  userId: Types.ObjectId,
): Promise<void> {
  // Invariant 4: Losing root_admin revokes service tokens and account links that user created
  await DeviceModel.updateOne(
    { _id: deviceId },
    {
      $set: {
        "auth_tokens.$[t].revoked_at": new Date(),
      },
    },
    {
      session,
      arrayFilters: [{ "t.generated_by": userId, "t.revoked_at": null }],
    },
  );
  // Placeholder hook for Step 6 OAuth account links created by userId on deviceId
}

async function cleanupLostMembershipArtifacts(
  session: mongoose.ClientSession,
  deviceId: Types.ObjectId,
  userId: Types.ObjectId,
  newRole?: 0 | 1 | 2,
): Promise<void> {
  // Invariant 5: Losing membership cancels pending invites & sessions for device;
  // dropping to regular also revokes tab sessions for this device.
  if (newRole === undefined) {
    await InviteModel.updateMany(
      { device_id: deviceId, invitee_user_id: userId, status: "pending" },
      { $set: { status: "cancelled" } },
      { session },
    );
    await SessionModel.updateMany(
      { user_id: userId, device_id: deviceId, revoked_at: null },
      { $set: { revoked_at: new Date() } },
      { session },
    );
  } else if (newRole === 0) {
    await SessionModel.updateMany(
      { user_id: userId, device_id: deviceId, client: "tab", revoked_at: null },
      { $set: { revoked_at: new Date() } },
      { session },
    );
  }
}

export async function changeMemberRole(params: {
  deviceId: string;
  targetUserId: string;
  actorUserId: string;
  requestedRole: RoleName | 0 | 1 | 2;
}): Promise<{ membership_version: number; user_id: string; role: RoleName }> {
  const targetRole = roleToInt(params.requestedRole);
  const deviceOid = new Types.ObjectId(params.deviceId);
  const targetOid = new Types.ObjectId(params.targetUserId);
  const actorOid = new Types.ObjectId(params.actorUserId);

  const dbSession = await mongoose.startSession();
  try {
    let result!: { membership_version: number; user_id: string; role: RoleName };
    await dbSession.withTransaction(async () => {
      const device = await DeviceModel.findById(deviceOid).session(dbSession).exec();
      if (!device || device.deleted_at) {
        throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
      }

      const actorMember = device.users.find((u) => u.user_id.equals(actorOid));
      const targetMember = device.users.find((u) => u.user_id.equals(targetOid));
      if (!actorMember || !targetMember) {
        throw new AppError(404, "NOT_FOUND", "Member not found on device");
      }

      const currentRole = targetMember.role;

      // Root admins cannot demote each other
      if (currentRole === 2 && !actorOid.equals(targetOid)) {
        throw new AppError(403, "FORBIDDEN", "Root admins cannot modify another root_admin");
      }

      // Self step-down: allowed if another root_admin remains
      if (actorOid.equals(targetOid) && currentRole === 2 && targetRole < 2) {
        if (countRootAdmins(device.users) <= 1) {
          throw new AppError(409, "SOLE_ROOT_ADMIN", "Cannot step down as sole root_admin", {
            devices: [String(device._id)],
          });
        }
      } else if (actorMember.role === 2) {
        // root_admin can promote regular -> admin/root_admin or demote admin -> regular
        if (currentRole === 1 && targetRole === 2) {
          throw new AppError(400, "VALIDATION_FAILED", "Promote regular directly to root_admin");
        }
      } else if (actorMember.role === 1) {
        // admin can only promote regular -> admin
        if (!(currentRole === 0 && targetRole === 1)) {
          throw new AppError(403, "FORBIDDEN", "Admins can only promote regular users to admin");
        }
      } else {
        throw new AppError(403, "FORBIDDEN", "Insufficient permissions to change roles");
      }

      targetMember.role = targetRole;
      device.membership_version += 1;
      await device.save({ session: dbSession });

      await UserModel.updateOne(
        { _id: targetOid, "linked_devices.device_ID": deviceOid },
        { $set: { "linked_devices.$.role": targetRole } },
        { session: dbSession },
      );

      if (currentRole === 2 && targetRole < 2) {
        await cleanupRevokedRootAdminArtifacts(dbSession, deviceOid, targetOid);
      }
      await cleanupLostMembershipArtifacts(dbSession, deviceOid, targetOid, targetRole);

      result = {
        membership_version: device.membership_version,
        user_id: String(targetOid),
        role: intToRole(targetRole),
      };
    });
    return result;
  } finally {
    await dbSession.endSession();
  }
}

export async function removeOrLeaveMember(params: {
  deviceId: string;
  targetUserId: string;
  actorUserId: string;
}): Promise<{ removed_user_id: string; membership_version: number }> {
  const deviceOid = new Types.ObjectId(params.deviceId);
  const targetOid = new Types.ObjectId(params.targetUserId);
  const actorOid = new Types.ObjectId(params.actorUserId);
  const isSelf = actorOid.equals(targetOid);

  const dbSession = await mongoose.startSession();
  try {
    let result!: { removed_user_id: string; membership_version: number };
    await dbSession.withTransaction(async () => {
      const device = await DeviceModel.findById(deviceOid).session(dbSession).exec();
      if (!device || device.deleted_at) {
        throw new AppError(device ? 410 : 404, device ? "DEVICE_DELETED" : "NOT_FOUND", "Device unavailable");
      }

      const actorMember = device.users.find((u) => u.user_id.equals(actorOid));
      const targetMember = device.users.find((u) => u.user_id.equals(targetOid));
      if (!actorMember || !targetMember) {
        throw new AppError(404, "NOT_FOUND", "Member not found on device");
      }

      if (!isSelf) {
        if (actorMember.role !== 2) {
          throw new AppError(403, "FORBIDDEN", "Only root_admin can remove other members");
        }
        if (targetMember.role === 2) {
          throw new AppError(403, "FORBIDDEN", "Root admins cannot remove another root_admin");
        }
      } else if (targetMember.role === 2 && countRootAdmins(device.users) <= 1) {
        throw new AppError(
          409,
          "SOLE_ROOT_ADMIN",
          "Cannot leave device while you are the sole root_admin",
          { devices: [String(device._id)] },
        );
      }

      device.users = device.users.filter((u) => !u.user_id.equals(targetOid));
      device.membership_version += 1;
      await device.save({ session: dbSession });

      await UserModel.updateOne(
        { _id: targetOid },
        { $pull: { linked_devices: { device_ID: deviceOid } } },
        { session: dbSession },
      );

      if (targetMember.role === 2) {
        await cleanupRevokedRootAdminArtifacts(dbSession, deviceOid, targetOid);
      }
      await cleanupLostMembershipArtifacts(dbSession, deviceOid, targetOid, undefined);

      result = {
        removed_user_id: String(targetOid),
        membership_version: device.membership_version,
      };
    });
    return result;
  } finally {
    await dbSession.endSession();
  }
}

export async function assertUserCanDeleteAccount(userId: Types.ObjectId): Promise<void> {
  // Invariant 2: Account deletion refused while user is sole root_admin of any live device
  const liveDevices = await DeviceModel.find({
    deleted_at: null,
    "users.user_id": userId,
  }).exec();

  const blockingDeviceIds: string[] = [];
  for (const dev of liveDevices) {
    const member = dev.users.find((u) => u.user_id.equals(userId));
    if (member && member.role === 2 && countRootAdmins(dev.users) <= 1) {
      blockingDeviceIds.push(String(dev._id));
    }
  }

  if (blockingDeviceIds.length > 0) {
    throw new AppError(
      409,
      "SOLE_ROOT_ADMIN",
      "Account cannot be deleted while you are the sole root_admin of a device",
      { devices: blockingDeviceIds },
    );
  }
}