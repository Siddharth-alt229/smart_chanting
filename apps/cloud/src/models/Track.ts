import mongoose, { Schema, Types, type Document } from "mongoose";

export type MediaType = "audio" | "video";
export type TrackState =
  | "pending_transfer"
  | "available"
  | "missing"
  | "pending_delete"
  | "failed";

export interface TrackDoc extends Document {
  device_id: Types.ObjectId;
  tab_local_id: string | null;
  media_type: MediaType;
  title: string;
  voice_aliases: string[];
  format: "mp3" | "wav" | "mp4";
  size_bytes: number;
  duration_ms: number;
  sha256: string;
  lyrics: Array<{
    lang: string;
    filename: string;
    sha256: string;
    asset_public_id?: string | null;
  }>;
  state: TrackState;
  revision: number;
  created_by: Types.ObjectId;
  deleted_at: Date | null;
  created_at: Date;
  updated_at: Date;
}

const LyricsSchema = new Schema(
  {
    lang: { type: String, required: true, trim: true },
    filename: { type: String, required: true, trim: true },
    sha256: { type: String, required: true, lowercase: true },
    asset_public_id: { type: String, default: null }
  },
  { _id: false },
);

const TrackSchema = new Schema<TrackDoc>(
  {
    device_id: { type: Schema.Types.ObjectId, ref: "Device", required: true },
    // Tablet UUID. Null for tracks first created by the web frontend.
    tab_local_id: { type: String, default: null },
    media_type: { type: String, enum: ["audio", "video"], required: true },
    title: { type: String, required: true, trim: true, maxlength: 200 },
    voice_aliases: { type: [String], default: [] },
    format: { type: String, enum: ["mp3", "wav", "mp4"], required: true },
    size_bytes: { type: Number, required: true, min: 1, max: 2 * 1024 ** 3 },
    duration_ms: { type: Number, required: true, min: 0 },
    sha256: {
      type: String,
      required: true,
      lowercase: true,
      match: /^[a-f0-9]{64}$/,
    },
    lyrics: { type: [LyricsSchema], default: [] },
    state: {
      type: String,
      enum: ["pending_transfer", "available", "missing", "pending_delete", "failed"],
      default: "pending_transfer",
    },
    revision: { type: Number, required: true, default: 1, min: 1 },
    created_by: { type: Schema.Types.ObjectId, ref: "User", required: true },
    deleted_at: { type: Date, default: null },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
);

TrackSchema.index({ device_id: 1, deleted_at: 1, title: 1 });
TrackSchema.index(
  { device_id: 1, tab_local_id: 1 },
  {
    unique: true,
    partialFilterExpression: { tab_local_id: { $type: "string" } },
  },
);

export const TrackModel =
  mongoose.models.Track || mongoose.model<TrackDoc>("Track", TrackSchema);