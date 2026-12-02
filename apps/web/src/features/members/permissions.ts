import type { DeviceMemberDTO, RoleName } from "../../types/contracts";

export interface DevicePermissionEvaluation {
  canViewMembers: boolean;
  canInviteRegularOrAdmin: boolean;
  canInviteRootAdmin: boolean;
  canRenameDevice: boolean;
  canDeleteDevice: boolean;
  canManageServiceTokens: boolean;
  canChangeRoleOf: (target: DeviceMemberDTO, nextRole: RoleName) => { allowed: boolean; reason?: string };
  canRemoveMember: (
    target: DeviceMemberDTO,
    currentUserId: string | null,
    allMembers: DeviceMemberDTO[],
  ) => { allowed: boolean; reason?: string };
  canSelfLeave: (
    currentUserId: string | null,
    allMembers: DeviceMemberDTO[],
  ) => { allowed: boolean; reason?: string };
}

export function countRootAdmins(members: DeviceMemberDTO[]): number {
  return members.filter((m) => m.role === "root_admin").length;
}

export function getDevicePermissions(
  callerRole: RoleName | null | undefined,
  currentUserId: string | null,
  _members: DeviceMemberDTO[],
): DevicePermissionEvaluation {
  const isRegular = callerRole === "regular";
  const isAdmin = callerRole === "admin";
  const isRootAdmin = callerRole === "root_admin";
  const isAdminOrAbove = isAdmin || isRootAdmin;

  const canSelfLeave: DevicePermissionEvaluation["canSelfLeave"] = (userId, allMembers) => {
    if (!callerRole || !userId) {
      return { allowed: false, reason: "Authentication or membership role unavailable." };
    }
    if (isRootAdmin) {
      const otherRootAdmins = allMembers.filter(
        (m) => m.role === "root_admin" && m.user_id !== userId,
      ).length;
      if (otherRootAdmins < 1) {
        return {
          allowed: false,
          reason: "Sole root_admin cannot leave while no other root_admin remains.",
        };
      }
    }
    return { allowed: true };
  };

  const canChangeRoleOf: DevicePermissionEvaluation["canChangeRoleOf"] = (target, nextRole) => {
    if (!callerRole) {
      return { allowed: false, reason: "Caller role unknown." };
    }
    if (target.role === nextRole) {
      return { allowed: false, reason: "Member already holds this role." };
    }
    // Matrix: Demote/remove another root_admin is prohibited
    if (target.role === "root_admin") {
      return {
        allowed: false,
        reason: "Cannot demote or modify a root_admin per device permissions.",
      };
    }
    if (isRegular) {
      return { allowed: false, reason: "Regular members cannot change roles." };
    }
    if (isAdmin) {
      // Admin can promote regular -> admin only
      if (target.role === "regular" && nextRole === "admin") {
        return { allowed: true };
      }
      return {
        allowed: false,
        reason: "Admins can only promote regular members to admin.",
      };
    }
    if (isRootAdmin) {
      // root_admin can promote regular -> admin, promote regular/admin -> root_admin, demote admin -> regular
      if (target.role === "regular" && (nextRole === "admin" || nextRole === "root_admin")) {
        return { allowed: true };
      }
      if (target.role === "admin" && nextRole === "regular") {
        return { allowed: true };
      }
      return {
        allowed: false,
        reason: "Role transition not permitted.",
      };
    }
    return { allowed: false };
  };

  const canRemoveMember: DevicePermissionEvaluation["canRemoveMember"] = (
    target,
    userId,
    allMembers,
  ) => {
    if (!callerRole) {
      return { allowed: false, reason: "Caller role unknown." };
    }
    if (userId && target.user_id === userId) {
      return canSelfLeave(userId, allMembers);
    }
    if (target.role === "root_admin") {
      return {
        allowed: false,
        reason: "Cannot remove another root_admin per device permissions.",
      };
    }
    if (isRegular) {
      return { allowed: false, reason: "Regular members cannot remove other members." };
    }
    if (isAdmin) {
      if (target.role === "regular") {
        return { allowed: true };
      }
      return { allowed: false, reason: "Admins can only remove regular members." };
    }
    if (isRootAdmin) {
      if (target.role === "regular" || target.role === "admin") {
        return { allowed: true };
      }
      return { allowed: false };
    }
    return { allowed: false };
  };

  return {
    canViewMembers: Boolean(callerRole),
    canInviteRegularOrAdmin: isAdminOrAbove,
    canInviteRootAdmin: isRootAdmin,
    canRenameDevice: isRootAdmin,
    canDeleteDevice: isRootAdmin,
    canManageServiceTokens: isRootAdmin,
    canChangeRoleOf,
    canRemoveMember,
    canSelfLeave: (userId, allMembers) => canSelfLeave(userId ?? currentUserId, allMembers),
  };
}