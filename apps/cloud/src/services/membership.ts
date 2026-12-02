// apps/cloud/src/services/membership.ts
import mongoose, { Types } from "mongoose";
import { intToRole, roleToInt, type RoleName } from "@smart-chanting/contracts/roles";
import { AppError } from "../middleware/errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { InviteModel } from "../models/Invite.ts";
import { SessionModel } from "../models/Session.ts";
import { UserModel } from "../models/User.ts";

export type RoleCode = 0 | 1 | 2;

export function countRootAdmins(users: Array<{ user_id: Types.ObjectId; role: number }>): number {
  return users.filter((u) => u.role === 2).length;
}

/**
 * Pure role-change policy per LOCKIN.md Section 3 & P2 (2.1, 2.3):
 * - Self: may lower own role or leave; never raise own role.
 * - Another root_admin: nobody may change them.
 * - root_admin on others: any change (including regular -> admin, admin -> root_admin, regular -> root_admin, admin -> regular).
 * - admin on others: promote regular (0) -> admin (1) only.
 */
export function canChangeRole(params: {
  actorRole: RoleCode;
  targetRole: RoleCode;
  newRole: RoleCode;
  isSelf: boolean;
  rootAdminCount: number;
}): { allowed: boolean; code?: "FORBIDDEN" | "SOLE_ROOT_ADMIN"; status?: number; reason?: string } {
  const { actorRole, targetRole, newRole, isSelf, rootAdminCount } = params;

  // A user may retain their own role or lower it, but may never promote
  // themselves. A root_admin may step down only if another root_admin remains.
  if (isSelf) {
    if (newRole > targetRole) {
      return {
        allowed: false,
        code: "FORBIDDEN",
        status: 403,
        reason: "Cannot raise your own role",
      };
    }

    if (targetRole === 2 && newRole < 2 && rootAdminCount <= 1) {
      return {
        allowed: false,
        code: "SOLE_ROOT_ADMIN",
        status: 409,
        reason: "Cannot step down as sole root_admin",
      };
    }

    return { allowed: true };
  }

  // No caller may modify another root_admin, including by submitting
  // a request that leaves that member's role unchanged.
  if (targetRole === 2) {
    return {
      allowed: false,
      code: "FORBIDDEN",
      status: 403,
      reason: "Cannot modify another root_admin",
    };
  }

  // A root_admin may change any other member's role.
  // A permitted no-op is handled separately by changeMemberRole().
  if (actorRole === 2) {
    return { allowed: true };
  }

  // An admin may only promote regular -> admin.
  if (actorRole === 1) {
    if (targetRole === 0 && newRole === 1) {
      return { allowed: true };
    }

    return {
      allowed: false,
      code: "FORBIDDEN",
      status: 403,
      reason: "Admins can only promote regular users to admin",
    };
  }

  return {
    allowed: false,
    code: "FORBIDDEN",
    status: 403,
    reason: "Insufficient permissions to change roles",
  };
}

/**
 * Pure member removal / leave policy per LOCKIN.md Section 3 & P2 (2.2, 2.3):
 * - Self: any user may leave; a root_admin only if another remains.
 * - Another root_admin: nobody may remove them.
 * - root_admin on others: may remove admin or regular.
 * - admin on others: may remove regular (0) only.
 */
export function canRemove(params: {
  actorRole: RoleCode;
  targetRole: RoleCode;
  isSelf: boolean;
  rootAdminCount: number;
}): { allowed: boolean; code?: "FORBIDDEN" | "SOLE_ROOT_ADMIN"; status?: number; reason?: string } {
  const { actorRole, targetRole, isSelf, rootAdminCount } = params;

  if (isSelf) {
    if (targetRole === 2 && rootAdminCount <= 1) {
      return {
        allowed: false,
        code: "SOLE_ROOT_ADMIN",
        status: 409,
        reason: "Cannot leave device while you are the sole root_admin",
      };
    }
    return { allowed: true };
  }

  if (targetRole === 2) {
    return {
      allowed: false,
      code: "FORBIDDEN",
      status: 403,
      reason: "Cannot remove another root_admin",
    };
  }

  if (actorRole === 2) {
    return { allowed: true };
  }

  if (actorRole === 1 && targetRole === 0) {
    return { allowed: true };
  }

  return {
    allowed: false,
    code: "FORBIDDEN",
    status: 403,
    reason: "Insufficient permissions to remove member",
  };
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
  // Step 6 hook: revoke OAuth account links created by userId on deviceId
}

async function cancelDisallowedPendingInvites(
  session: mongoose.ClientSession,
  deviceId: Types.ObjectId,
  inviterUserId: Types.ObjectId,
  remainingRole: RoleCode | null,
): Promise<void> {
  // P2 1.3 / 2.7: If removed (null) or regular (0), user can no longer grant any invite.
  // If demoted to admin (1), user can no longer grant root_admin (2) invites.
  if (remainingRole === null || remainingRole === 0) {
    await InviteModel.updateMany(
      { device_id: deviceId, invited_by: inviterUserId, status: "pending" },
      { $set: { status: "cancelled" } },
      { session },
    );
  } else if (remainingRole === 1) {
    await InviteModel.updateMany(
      { device_id: deviceId, invited_by: inviterUserId, role: 2, status: "pending" },
      { $set: { status: "cancelled" } },
      { session },
    );
  }
}

async function cleanupLostMembershipArtifacts(
  session: mongoose.ClientSession,
  deviceId: Types.ObjectId,
  userId: Types.ObjectId,
  newRole?: RoleCode,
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
  const targetRole = roleToInt(params.requestedRole) as RoleCode;
  const deviceOid = new Types.ObjectId(params.deviceId);
  const targetOid = new Types.ObjectId(params.targetUserId);
  const actorOid = new Types.ObjectId(params.actorUserId);
  const isSelf = actorOid.equals(targetOid);

  const dbSession = await mongoose.startSession();
  try {
    let result!: { membership_version: number; user_id: string; role: RoleName };
    await dbSession.withTransaction(async () => {
      const device = await DeviceModel.findById(deviceOid).session(dbSession).exec();
      if (!device || device.deleted_at) {
        throw new AppError(
          device ? 410 : 404,
          device ? "DEVICE_DELETED" : "NOT_FOUND",
          "Device unavailable",
        );
      }

      const actorMember = device.users.find((u) => u.user_id.equals(actorOid));
      const targetMember = device.users.find((u) => u.user_id.equals(targetOid));
      if (!actorMember || !targetMember) {
        throw new AppError(404, "NOT_FOUND", "Member not found on device");
      }

      const currentRole = targetMember.role as RoleCode;
      const decision = canChangeRole({
        actorRole: actorMember.role as RoleCode,
        targetRole: currentRole,
        newRole: targetRole,
        isSelf,
        rootAdminCount: countRootAdmins(device.users),
      });

      if (!decision.allowed) {
        throw new AppError(
          decision.status ?? 403,
          decision.code ?? "FORBIDDEN",
          decision.reason ?? "Role change not permitted",
          decision.code === "SOLE_ROOT_ADMIN" ? { devices: [String(device._id)] } : undefined,
        );
      }

      if (currentRole === targetRole) {
        result = {
          membership_version: device.membership_version,
          user_id: String(targetOid),
          role: intToRole(currentRole),
        };
        return;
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
      await cancelDisallowedPendingInvites(dbSession, deviceOid, targetOid, targetRole);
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
        throw new AppError(
          device ? 410 : 404,
          device ? "DEVICE_DELETED" : "NOT_FOUND",
          "Device unavailable",
        );
      }

      const actorMember = device.users.find((u) => u.user_id.equals(actorOid));
      const targetMember = device.users.find((u) => u.user_id.equals(targetOid));
      if (!actorMember || !targetMember) {
        throw new AppError(404, "NOT_FOUND", "Member not found on device");
      }

      const decision = canRemove({
        actorRole: actorMember.role as RoleCode,
        targetRole: targetMember.role as RoleCode,
        isSelf,
        rootAdminCount: countRootAdmins(device.users),
      });

      if (!decision.allowed) {
        throw new AppError(
          decision.status ?? 403,
          decision.code ?? "FORBIDDEN",
          decision.reason ?? "Member removal not permitted",
          decision.code === "SOLE_ROOT_ADMIN" ? { devices: [String(device._id)] } : undefined,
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
      await cancelDisallowedPendingInvites(dbSession, deviceOid, targetOid, null);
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

/**
 * P1 1.2 + Invariants 2, 3, 4, 5:
 * Executes inside a single transaction, re-reading each live device and writing to it
 * so concurrent account deletions serialize via MongoDB write conflicts.
 */
export async function deleteAccountTransactional(userId: Types.ObjectId): Promise<void> {
  const dbSession = await mongoose.startSession();
  try {
    await dbSession.withTransaction(async () => {
      const user = await UserModel.findById(userId).session(dbSession).exec();
      if (!user) {
        throw new AppError(404, "NOT_FOUND", "User not found");
      }

      const liveDevices = await DeviceModel.find({
        deleted_at: null,
        "users.user_id": userId,
      })
        .session(dbSession)
        .exec();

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

      const now = new Date();
      for (const dev of liveDevices) {
        const member = dev.users.find((u) => u.user_id.equals(userId));
        const wasRoot = member?.role === 2;

        dev.users = dev.users.filter((u) => !u.user_id.equals(userId));
        dev.membership_version += 1;

        if (wasRoot && Array.isArray(dev.auth_tokens)) {
          for (const tok of dev.auth_tokens as Array<{ generated_by?: Types.ObjectId; revoked_at?: Date | null }>) {
            if (tok.generated_by && tok.generated_by.equals(userId) && !tok.revoked_at) {
              tok.revoked_at = now;
            }
          }
        }

        await dev.save({ session: dbSession });
        await cancelDisallowedPendingInvites(dbSession, dev._id, userId, null);
      }

      await InviteModel.updateMany(
        {
          status: "pending",
          $or: [{ invited_by: userId }, { invitee_user_id: userId }],
        },
        { $set: { status: "cancelled" } },
        { session: dbSession },
      );

      await SessionModel.deleteMany({ user_id: userId }, { session: dbSession });
      await UserModel.deleteOne({ _id: userId }, { session: dbSession });
    });
  } finally {
    await dbSession.endSession();
  }
}