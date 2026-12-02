// apps/cloud/src/models/Session.ts
import mongoose, { Schema, Types, type Document } from "mongoose";

export interface SessionDoc extends Document {
  user_id: Types.ObjectId;
  client: "web" | "tab" | "mobile";
  device_id?: Types.ObjectId;
  refresh_token_hash: string;
  previous_refresh_token_hashes: string[];
  family_id: string;
  expires_at: Date;
  revoked_at: Date | null;
  user_agent: string;
  last_used_at: Date;
  created_at: Date;
  updated_at: Date;
}

const SessionSchema = new Schema<SessionDoc>(
  {
    user_id: { type: Schema.Types.ObjectId, ref: "User", required: true, index: true },
    client: { type: String, enum: ["web", "tab", "mobile"], required: true },
    device_id: { type: Schema.Types.ObjectId, ref: "Device" },
    refresh_token_hash: { type: String, required: true, index: true },
    previous_refresh_token_hashes: { type: [String], default: [] },
    family_id: { type: String, required: true, index: true },
    expires_at: { type: Date, required: true },
    revoked_at: { type: Date, default: null },
    user_agent: { type: String, default: "" },
    last_used_at: { type: Date, default: () => new Date() },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
);

SessionSchema.index(
  { device_id: 1, client: 1 },
  {
    unique: true,
    partialFilterExpression: { client: "tab", revoked_at: null, device_id: { $exists: true } },
  },
);

export const SessionModel =
  mongoose.models.Session || mongoose.model<SessionDoc>("Session", SessionSchema);