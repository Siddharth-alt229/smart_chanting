// apps/cloud/src/middleware/requireRole.ts
import type { RequestHandler } from "express";
import { intToRole, roleToInt, type RoleName } from "@smart-chanting/contracts/roles";
import { DeviceModel, type DeviceDoc } from "../models/Device.ts";
import { isValidObjectId } from "../utils/ids.ts";
import { AppError } from "./errors.ts";

export async function loadLiveDeviceAndMembership(
  deviceId: string,
  userId: string,
): Promise<{ device: DeviceDoc; roleCode: 0 | 1 | 2; roleName: RoleName }> {
  if (!isValidObjectId(deviceId)) {
    throw new AppError(400, "VALIDATION_FAILED", "Invalid device id");
  }
  const device = await DeviceModel.findById(deviceId).exec();
  if (!device) {
    throw new AppError(404, "NOT_FOUND", "Device not found");
  }
  if (device.deleted_at) {
    throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
  }
  const member = device.users.find((u) => String(u.user_id) === userId);
  if (!member) {
    throw new AppError(403, "FORBIDDEN", "User is not a member of this device");
  }
  return {
    device,
    roleCode: member.role,
    roleName: intToRole(member.role),
  };
}

export function requireDeviceRole(
  minRole: RoleName,
  paramName = "id",
): RequestHandler {
  const minCode = roleToInt(minRole);
  return async (req, _res, next) => {
    try {
      if (!req.auth) {
        throw new AppError(401, "UNAUTHENTICATED", "Authentication required");
      }
      const deviceId = String(req.params[paramName] ?? "");
      const { roleCode } = await loadLiveDeviceAndMembership(deviceId, String(req.auth.user._id));
      if (roleCode < minCode) {
        throw new AppError(
          403,
          "FORBIDDEN",
          `Requires at least ${minRole} role on this device`,
          { required_role: minRole },
        );
      }
      next();
    } catch (err) {
      next(err);
    }
  };
}