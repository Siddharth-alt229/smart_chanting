import type { DeviceMemberDTO, RoleName } from "../../types/contracts";

export interface DevicePermissionEvaluation {
  canViewMembers: boolean;
  canInviteRegularOrAdmin: boolean;
  canInviteRootAdmin: boolean;
  canRenameDevice: boolean;
  canDeleteDevice: boolean;
  canManageServiceTokens: boolean;
  canChangeRoleOf: (
    target: DeviceMemberDTO,
    nextRole: RoleName,
    currentUserId?: string | null,
    allMembers?: DeviceMemberDTO[],
  ) => { allowed: boolean; isNoOp?: boolean; reason?: string };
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
  members: DeviceMemberDTO[],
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

  const canChangeRoleOf: DevicePermissionEvaluation["canChangeRoleOf"] = (
    target,
    nextRole,
    actorUserId = currentUserId,
    roster = members,
  ) => {
    if (!callerRole) {
      return { allowed: false, reason: "Caller role unknown." };
    }

    const isSameRole = target.role === nextRole;
    const isSelf = Boolean(actorUserId && target.user_id === actorUserId);

    // Enforce actor permissions first regardless of whether nextRole equals target.role.
    if (target.role === "root_admin") {
      if (!isRootAdmin) {
        return {
          allowed: false,
          reason: "Only a root_admin can manage a root_admin member.",
        };
      }
      if (!isSelf) {
        return {
          allowed: false,
          reason: "Cannot demote or modify another root_admin per device permissions.",
        };
      }
      if (nextRole === "admin" || nextRole === "regular") {
        const otherRootAdmins = roster.filter(
          (m) => m.role === "root_admin" && m.user_id !== target.user_id,
        ).length;
        if (otherRootAdmins < 1) {
          return {
            allowed: false,
            reason: "Sole root_admin cannot step down while no other root_admin remains.",
          };
        }
        return { allowed: true, isNoOp: false };
      }
      if (nextRole === "root_admin") {
        return { allowed: true, isNoOp: isSameRole };
      }
      return { allowed: false, reason: "Role transition not permitted." };
    }

    if (isRegular) {
      if (isSelf && nextRole === "regular") {
        return { allowed: true, isNoOp: true };
      }
      return {
        allowed: false,
        reason: "Regular members cannot change roles.",
      };
    }

    if (isAdmin) {
      if (isSelf) {
        if (nextRole === "admin" || nextRole === "regular") {
          return { allowed: true, isNoOp: isSameRole };
        }
        return {
          allowed: false,
          reason: "Admins cannot promote themselves to root_admin.",
        };
      }
      if (target.role === "regular" && (nextRole === "admin" || nextRole === "regular")) {
        return { allowed: true, isNoOp: isSameRole };
      }
      return {
        allowed: false,
        reason: "Admins can only promote regular members to admin or step themselves down to regular.",
      };
    }

    if (isRootAdmin) {
      if (
        (target.role === "regular" || target.role === "admin") &&
        (nextRole === "regular" || nextRole === "admin" || nextRole === "root_admin")
      ) {
        return { allowed: true, isNoOp: isSameRole };
      }
      return {
        allowed: false,
        reason: "Role transition not permitted.",
      };
    }

    return { allowed: false, reason: "Role transition not permitted." };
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