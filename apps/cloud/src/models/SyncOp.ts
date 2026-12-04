import mongoose, { Schema, Types, type Document } from "mongoose";

export interface SyncOpDoc extends Document {
  device_id: Types.ObjectId;
  seq: number;
  op_id: string;
  origin: "tab" | "web";
  type: string;
  target_id: string;
  payload: Record<string, unknown>;
  actor_user_id: Types.ObjectId;
  applied_at: Date;
  created_at: Date;
}

const SyncOpSchema = new Schema<SyncOpDoc>(
  {
    device_id: { type: Schema.Types.ObjectId, ref: "Device", required: true },
    seq: { type: Number, required: true, min: 1 },
    op_id: { type: String, required: true, maxlength: 80 },
    origin: { type: String, enum: ["tab", "web"], required: true },
    type: { type: String, required: true, maxlength: 60 },
    target_id: { type: String, required: true, maxlength: 80 },
    payload: { type: Schema.Types.Mixed, required: true, default: {} },
    actor_user_id: { type: Schema.Types.ObjectId, ref: "User", required: true },
    applied_at: { type: Date, required: true, default: () => new Date() },
  },
  { timestamps: { createdAt: "created_at", updatedAt: false } },
);

SyncOpSchema.index({ device_id: 1, seq: 1 }, { unique: true });
SyncOpSchema.index({ device_id: 1, op_id: 1 }, { unique: true });

export const SyncOpModel =
  mongoose.models.SyncOp || mongoose.model<SyncOpDoc>("SyncOp", SyncOpSchema);