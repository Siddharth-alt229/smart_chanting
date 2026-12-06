import mongoose, { Schema, Types, type Document } from "mongoose";

export type AlbumMediaType = "audio" | "video";

export interface AlbumDoc extends Document {
  device_id: Types.ObjectId;
  name: string;
  description: string;
  media_type: AlbumMediaType;
  track_ids: Types.ObjectId[];
  revision: number;
  created_by: Types.ObjectId;
  deleted_at: Date | null;
  create_idempotency_key?: string;
  create_request_fingerprint?: string;
  create_idempotency_response?: Record<string, unknown> | null;
  created_at: Date;
  updated_at: Date;
}

const AlbumSchema = new Schema<AlbumDoc>(
  {
    device_id: {
      type: Schema.Types.ObjectId,
      ref: "Device",
      required: true,
    },
    name: {
      type: String,
      required: true,
      trim: true,
      maxlength: 200,
    },
    description: {
      type: String,
      default: "",
      maxlength: 1000,
    },
    media_type: {
      type: String,
      enum: ["audio", "video"],
      required: true,
    },
    track_ids: {
      type: [Schema.Types.ObjectId],
      ref: "Track",
      default: [],
    },
    revision: {
      type: Number,
      required: true,
      default: 1,
      min: 1,
    },
    created_by: {
      type: Schema.Types.ObjectId,
      ref: "User",
      required: true,
    },
    deleted_at: {
      type: Date,
      default: null,
    },
    create_idempotency_key: {
      type: String,
      maxlength: 128,
      default: undefined,
    },
    create_request_fingerprint: {
      type: String,
      maxlength: 64,
      default: undefined,
    },
    create_idempotency_response: {
      type: Schema.Types.Mixed,
      default: null,
    }
  },
  {
    timestamps: {
      createdAt: "created_at",
      updatedAt: "updated_at",
    },
  },
);

AlbumSchema.index({ device_id: 1, deleted_at: 1, name: 1 });

AlbumSchema.index(
  { device_id: 1, create_idempotency_key: 1 },
  {
    unique: true,
    partialFilterExpression: {
      create_idempotency_key: { $type: "string" },
    },
  },
);

export const AlbumModel =
  mongoose.models.Album ||
  mongoose.model<AlbumDoc>("Album", AlbumSchema);
