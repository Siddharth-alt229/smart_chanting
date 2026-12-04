import mongoose, { Schema, Types, type Document } from "mongoose";

export type TransferStatus =
  | "uploading"
  | "ready"
  | "delivered"
  | "expired"
  | "aborted";

export interface TransferPart {
  n: number;
  public_id: string;
  size_bytes: number;
  sha256: string;
}

export interface TransferFile {
  name: string;
  size_bytes: number;
  sha256: string;
  parts: TransferPart[];
  part_count: number;
}

export interface TransferDoc extends Document {
  device_id: Types.ObjectId;
  track_id: Types.ObjectId;
  files: TransferFile[];
  size_bytes: number;
  status: TransferStatus;
  expires_at: Date;
  created_by: Types.ObjectId;
  acknowledged_at: Date | null;
  created_at: Date;
  updated_at: Date;
  lyrics_applied_at: Date | null;
  purpose: "media" | "lyrics_update";
}

const PartSchema = new Schema<TransferPart>(
  {
    n: { type: Number, required: true, min: 0 },
    public_id: { type: String, required: true },
    size_bytes: { type: Number, required: true, min: 1 },
    sha256: { type: String, required: true, lowercase: true },
  },
  { _id: false },
);

const FileSchema = new Schema<TransferFile>(
  {
    name: { type: String, required: true, maxlength: 120 },
    size_bytes: { type: Number, required: true, min: 1 },
    sha256: {
      type: String,
      required: true,
      lowercase: true,
      match: /^[a-f0-9]{64}$/,
    },
    part_count: {
      type: Number,
      required: true,
      min: 1,
      max: 300,
    },
    parts: { type: [PartSchema], default: [] },
  },
  { _id: false },
);

const TransferSchema = new Schema<TransferDoc>(
  {
    device_id: { type: Schema.Types.ObjectId, ref: "Device", required: true },
    track_id: { type: Schema.Types.ObjectId, ref: "Track", required: true },
    purpose: {
      type: String,
      enum: ["media", "lyrics_update"],
      default: "media",
    },
    files: { type: [FileSchema], required: true },
    size_bytes: { type: Number, required: true, min: 1 },
    status: {
      type: String,
      enum: ["uploading", "ready", "delivered", "expired", "aborted"],
      default: "uploading",
    },
    expires_at: { type: Date, required: true },
    created_by: { type: Schema.Types.ObjectId, ref: "User", required: true },
    acknowledged_at: { type: Date, default: null },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
  lyrics_applied_at: {
    type: Date,
    default: null,
  },
);

TransferSchema.index({ device_id: 1, status: 1, expires_at: 1 });
TransferSchema.index({ track_id: 1, status: 1 });

export const TransferModel =
  mongoose.models.Transfer ||
  mongoose.model<TransferDoc>("Transfer", TransferSchema);