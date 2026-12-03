
// apps/cloud/src/models/User.ts
import mongoose, { Schema, Types, type Document } from "mongoose";

export interface LinkedDeviceEntry {
  device_ID: Types.ObjectId;
  role: 0 | 1 | 2;
}

export interface UserDoc extends Document {
  first_name: string;
  last_name: string;
  username: string;
  email: string;
  email_verified: boolean;
  password_hash: string;
  password_salt: string;
  linked_devices: LinkedDeviceEntry[];
  created_at: Date;
  updated_at: Date;
}

const LinkedDeviceSchema = new Schema<LinkedDeviceEntry>(
  {
    device_ID: { type: Schema.Types.ObjectId, ref: "Device", required: true },
    role: { type: Number, enum: [0, 1, 2], required: true },
  },
  { _id: false },
);

const UserSchema = new Schema<UserDoc>(
  {
    first_name: {
      type: String,
      required: true,
      minlength: 1,
      maxlength: 50,
      trim: true,
    },
    last_name: {
      type: String,
      required: true,
      minlength: 1,
      maxlength: 50,
      trim: true,
    },
    username: {
      type: String,
      required: true,
      unique: true,
      immutable: true,
      lowercase: true,
      match: /^[a-z0-9_.]{3,30}$/,
    },
    email: {
      type: String,
      required: true,
      unique: true,
      lowercase: true,
      trim: true,
      match: /^[^\s@]+@[^\s@]+\.[^\s@]+$/,
      minlength: 5,
      maxlength: 120,
    },
    email_verified: { type: Boolean, default: false },
    password_hash: { type: String, required: true },
    password_salt: { type: String, required: true },
    linked_devices: { type: [LinkedDeviceSchema], default: [] },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
);

export const UserModel =
  mongoose.models.User || mongoose.model<UserDoc>("User", UserSchema);
