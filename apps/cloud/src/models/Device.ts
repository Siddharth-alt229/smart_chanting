// apps/cloud/src/models/Device.ts
import mongoose, { Schema, Types, type Document } from "mongoose";

export interface DeviceMemberEntry {
  user_id: Types.ObjectId;
  role: 0 | 1 | 2;
  added_by: Types.ObjectId;
  added_at: Date;
}

export interface AuthTokenEntry {
  token_id: Types.ObjectId;
  service_name: string;
  token_hash: string;
  scopes: ("status:read" | "playback:control" | "library:read")[];
  kind: "api" | "oauth";
  generated_by: Types.ObjectId;
  expires_at: Date | null;
  revoked_at: Date | null;
  last_used_at: Date | null;
}

export interface DeviceDoc extends Document {
  fingerprint_enc: { iv: string; ciphertext: string; tag: string };
  fingerprint_hash: string;
  public_key: string;
  device_name: string;
  users: DeviceMemberEntry[];
  auth_tokens: AuthTokenEntry[];
  membership_version: number;
  library_revision: number;
  deleted_at: Date | null;
  created_at: Date;
  updated_at: Date;
}

const DeviceMemberSchema = new Schema<DeviceMemberEntry>(
  {
    user_id: { type: Schema.Types.ObjectId, ref: "User", required: true },
    role: { type: Number, enum: [0, 1, 2], required: true },
    added_by: { type: Schema.Types.ObjectId, ref: "User", required: true },
    added_at: { type: Date, required: true, default: () => new Date() },
  },
  { _id: false },
);

const AuthTokenSchema = new Schema<AuthTokenEntry>(
  {
    token_id: { type: Schema.Types.ObjectId, required: true, default: () => new Types.ObjectId() },
    service_name: { type: String, required: true, trim: true },
    token_hash: { type: String, required: true },
    scopes: {
      type: [String],
      enum: ["status:read", "playback:control", "library:read"],
      required: true,
    },
    kind: { type: String, enum: ["api", "oauth"], default: "api" },
    generated_by: { type: Schema.Types.ObjectId, ref: "User", required: true },
    expires_at: { type: Date, default: null },
    revoked_at: { type: Date, default: null },
    last_used_at: { type: Date, default: null },
  },
  { _id: false },
);

const DeviceSchema = new Schema<DeviceDoc>(
  {
    fingerprint_enc: {
      iv: { type: String, required: true },
      ciphertext: { type: String, required: true },
      tag: { type: String, required: true },
    },
    fingerprint_hash: { type: String, required: true },
    public_key: { type: String, required: true },
    device_name: { type: String, required: true, trim: true },
    users: { type: [DeviceMemberSchema], default: [] },
    auth_tokens: { type: [AuthTokenSchema], default: [] },
    membership_version: { type: Number, default: 1 },
    library_revision: { type: Number, default: 0 },
    deleted_at: { type: Date, default: null, index: true },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
);

DeviceSchema.index(
  { fingerprint_hash: 1 },
  { unique: true, partialFilterExpression: { deleted_at: null } },
);

export const DeviceModel =
  mongoose.models.Device || mongoose.model<DeviceDoc>("Device", DeviceSchema);