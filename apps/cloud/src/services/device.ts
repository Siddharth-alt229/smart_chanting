// apps/cloud/src/services/device.ts
import mongoose, { Types } from "mongoose";
import type { AppConfig } from "../config/env.ts";
import { AppError } from "../middleware/errors.ts";
import { DeviceModel, type DeviceDoc } from "../models/Device.ts";
import { InviteModel } from "../models/Invite.ts";
import { SessionModel } from "../models/Session.ts";
import { UserModel } from "../models/User.ts";
import {
  decryptAes128Gcm,
  encryptAes128Gcm,
  hmacSha256Hex,
  sha256Hex,
  verifyEcdsaP256Signature,
  verifyPassword,
} from "../utils/crypto.ts";
import { ChallengeModel } from "../models/Challenge.ts";

const CHALLENGE_TTL_MS = 2 * 60 * 1000;

export function computeFingerprintHash(publicKey: string, hmacKey: string): string {
  const rawFingerprint = sha256Hex(publicKey.trim());
  return hmacSha256Hex(hmacKey, rawFingerprint);
}

export async function createTabChallenge(publicKey: string, hmacKey: string): Promise<{
  nonce: string;
  expires_at: string;
}> {
  const nonce = `${Date.now()}-${Math.random().toString(36).slice(2, 12)}`;
  const fingerprintHash = computeFingerprintHash(publicKey, hmacKey);
  const expiresAt = new Date(Date.now() + CHALLENGE_TTL_MS);

  await ChallengeModel.create({
    nonce_hash: sha256Hex(nonce),
    fingerprint_hash: fingerprintHash,
    expires_at: expiresAt,
    used_at: null,
  });

  return { nonce, expires_at: expiresAt.toISOString() };
}

export async function verifyAndConsumeChallenge(params: {
  publicKey: string;
  nonce: string;
  signature: string;
  hmacKey: string;
}): Promise<string> {
  const fingerprintHash = computeFingerprintHash(params.publicKey, params.hmacKey);
  const nonceHash = sha256Hex(params.nonce);

  const challenge = await ChallengeModel.findOne({
    nonce_hash: nonceHash,
    fingerprint_hash: fingerprintHash,
  }).exec();

  if (
    !challenge ||
    challenge.used_at !== null ||
    challenge.expires_at.getTime() <= Date.now()
  ) {
    throw new AppError(401, "BAD_SIGNATURE", "Invalid, used, or expired challenge nonce");
  }

  const validSig = verifyEcdsaP256Signature(params.publicKey, params.nonce, params.signature);
  if (!validSig) {
    throw new AppError(401, "BAD_SIGNATURE", "ECDSA signature verification failed");
  }

  challenge.used_at = new Date();
  await challenge.save();
  return fingerprintHash;
}

export async function rekeyDevice(params: {
  deviceId: string;
  actorUserId: string;
  password: string;
  newPublicKey: string;
  config: AppConfig;
}): Promise<DeviceDoc> {
  const actor = await UserModel.findById(params.actorUserId).exec();
  if (!actor) {
    throw new AppError(401, "UNAUTHENTICATED", "User not found");
  }

  const pwOk = await verifyPassword(
    params.password,
    actor.password_hash,
    actor.password_salt,
    params.config.scryptN,
  );
  if (!pwOk) {
    throw new AppError(401, "UNAUTHENTICATED", "Invalid password");
  }

  const device = await DeviceModel.findById(params.deviceId).exec();
  if (!device) {
    throw new AppError(404, "NOT_FOUND", "Device not found");
  }
  if (device.deleted_at) {
    throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
  }

  const member = device.users.find((u) => u.user_id.equals(actor._id));
  if (!member || member.role !== 2) {
    throw new AppError(403, "FORBIDDEN", "Only root_admin can re-key a device");
  }

  const rawFingerprint = sha256Hex(params.newPublicKey.trim());
  device.public_key = params.newPublicKey.trim();
  device.fingerprint_hash = hmacSha256Hex(params.config.fingerprintHmacKey, rawFingerprint);
  device.fingerprint_enc = encryptAes128Gcm(rawFingerprint, params.config.fingerprintAes128Key);
  await device.save();
  return device;
}

export async function softDeleteDevice(params: {
  deviceId: string;
  actorUserId: string;
  password: string;
  config: AppConfig;
}): Promise<{ deleted_at: string }> {
  const actor = await UserModel.findById(params.actorUserId).exec();
  if (!actor) {
    throw new AppError(401, "UNAUTHENTICATED", "User not found");
  }

  const pwOk = await verifyPassword(
    params.password,
    actor.password_hash,
    actor.password_salt,
    params.config.scryptN,
  );
  if (!pwOk) {
    throw new AppError(401, "UNAUTHENTICATED", "Invalid password");
  }

  const deviceOid = new Types.ObjectId(params.deviceId);
  const dbSession = await mongoose.startSession();
  try {
    let deletedAtIso = "";
    await dbSession.withTransaction(async () => {
      const device = await DeviceModel.findById(deviceOid).session(dbSession).exec();
      if (!device) {
        throw new AppError(404, "NOT_FOUND", "Device not found");
      }
      if (device.deleted_at) {
        throw new AppError(410, "DEVICE_DELETED", "Device already deleted");
      }

      const member = device.users.find((u) => u.user_id.equals(actor._id));
      if (!member || member.role !== 2) {
        throw new AppError(403, "FORBIDDEN", "Only root_admin can delete a device");
      }

      const now = new Date();
      device.deleted_at = now;
      device.auth_tokens = device.auth_tokens.map((t) => ({
        ...t,
        revoked_at: t.revoked_at ?? now,
      }));
      await device.save({ session: dbSession });

      await UserModel.updateMany(
        { "linked_devices.device_ID": deviceOid },
        { $pull: { linked_devices: { device_ID: deviceOid } } },
        { session: dbSession },
      );

      await InviteModel.updateMany(
        { device_id: deviceOid, status: "pending" },
        { $set: { status: "cancelled" } },
        { session: dbSession },
      );

      await SessionModel.updateMany(
        { device_id: deviceOid, revoked_at: null },
        { $set: { revoked_at: now } },
        { session: dbSession },
      );

      deletedAtIso = now.toISOString();
    });
    return { deleted_at: deletedAtIso };
  } finally {
    await dbSession.endSession();
  }
}

export function getDecryptedFingerprint(device: DeviceDoc, key16: Buffer): string {
  return decryptAes128Gcm(device.fingerprint_enc, key16);
}