import mongoose, { Types } from "mongoose";
import { DeviceModel } from "../models/Device.ts";
import { SyncOpModel } from "../models/SyncOp.ts";
import { AppError } from "../middleware/errors.ts";

export interface SyncWrite {
  deviceId: string;
  opId: string;
  origin: "tab" | "web";
  type: string;
  targetId: string;
  payload: Record<string, unknown>;
  actorUserId: string;
}

export async function recordSyncOperation(
  params: SyncWrite,
  session: mongoose.ClientSession,
): Promise<{ seq: number; duplicate: boolean }> {
  const deviceObjectId = new Types.ObjectId(params.deviceId);

  const existing = await SyncOpModel.findOne({
    device_id: deviceObjectId,
    op_id: params.opId,
  }).session(session).exec();

  if (existing) {
    return { seq: existing.seq, duplicate: true };
  }

  const device = await DeviceModel.findOneAndUpdate(
    { _id: deviceObjectId, deleted_at: null },
    { $inc: { library_revision: 1 } },
    { new: true, session },
  ).exec();

  if (!device) {
    throw new AppError(410, "DEVICE_DELETED", "Device is unavailable");
  }

  await SyncOpModel.create(
    [{
      device_id: deviceObjectId,
      seq: device.library_revision,
      op_id: params.opId,
      origin: params.origin,
      type: params.type,
      target_id: params.targetId,
      payload: params.payload,
      actor_user_id: new Types.ObjectId(params.actorUserId),
      applied_at: new Date(),
    }],
    { session },
  );

  return { seq: device.library_revision, duplicate: false };
}

export async function withMediaTransaction<T>(
  fn: (session: mongoose.ClientSession) => Promise<T>,
): Promise<T> {
  const session = await mongoose.startSession();
  try {
    let result!: T;
    await session.withTransaction(async () => {
      result = await fn(session);
    });
    return result;
  } finally {
    await session.endSession();
  }
}