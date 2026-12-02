// apps/cloud/src/models/Challenge.ts
import mongoose, { Schema, type Document } from "mongoose";

export interface ChallengeDoc extends Document {
  nonce_hash: string;
  fingerprint_hash: string;
  expires_at: Date;
  used_at: Date | null;
  created_at: Date;
  updated_at: Date;
}

const ChallengeSchema = new Schema<ChallengeDoc>(
  {
    nonce_hash: { type: String, required: true, unique: true },
    fingerprint_hash: { type: String, required: true, index: true },
    expires_at: { type: Date, required: true },
    used_at: { type: Date, default: null },
  },
  { timestamps: { createdAt: "created_at", updatedAt: "updated_at" } },
);

// 1.5: TTL index so expired challenges are automatically removed by MongoDB
ChallengeSchema.index({ expires_at: 1 }, { expireAfterSeconds: 0 });

export const ChallengeModel =
  mongoose.models.Challenge || mongoose.model<ChallengeDoc>("Challenge", ChallengeSchema);