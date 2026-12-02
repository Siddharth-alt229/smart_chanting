// apps/cloud/src/models/Invite.ts
import mongoose, { Schema, Types, type Document } from "mongoose";

export type InviteStatus = "pending" | "accepted" | "declined" | "cancelled" | "expired";

export interface InviteDoc extends Document {
  device_id: Types.ObjectId;
  invitee_user_id: Types.ObjectId;
  invited_by: Types.ObjectId;
  role: 0 | 1 | 2;
  status: InviteStatus;
  expires_at: Date;
  created_at: Date;
  updated_at: Date;
}

const InviteSchema = new Schema<InviteDoc>(
  {
    device_id: { type: Schema.Types.ObjectId, ref: "Device", required: true, index: true },
    invitee_user_id: { type: Schema.Types.ObjectId, ref: "User", required: true, index: true },
    invited_by: { type: Schema.Types.ObjectId, ref: "User", required: true },
    role: { type: Number, enum: [0, 1, 2], required: true },
    status: {
      type: String,
      enum: ["pending", "accepted", "declined", "cancelled", "expired"],
      default: "pending",
    },
    expires_at: { type: Date, required: true },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
);

InviteSchema.index(
  { device_id: 1, invitee_user_id: 1 },
  { unique: true, partialFilterExpression: { status: "pending" } },
);

export const InviteModel =
  mongoose.models.Invite || mongoose.model<InviteDoc>("Invite", InviteSchema);