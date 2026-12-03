// apps/cloud/src/services/device.ts
import crypto from "node:crypto";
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
  // 1.5: Cryptographically random 32-byte nonce
  const nonce = crypto.randomBytes(32).toString("hex");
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

  const validSig = verifyEcdsaP256Signature(params.publicKey, params.nonce, params.signature);
  if (!validSig) {
    throw new AppError(401, "BAD_SIGNATURE", "ECDSA signature verification failed");
  }

  // 1.5: Atomic one-time consumption after signature verification
  const now = new Date();
  const consumed = await ChallengeModel.findOneAndUpdate(
    {
      nonce_hash: nonceHash,
      fingerprint_hash: fingerprintHash,
      used_at: null,
      expires_at: { $gt: now },
    },
    { $set: { used_at: now } },
    { new: true },
  ).exec();

  if (!consumed) {
    throw new AppError(401, "BAD_SIGNATURE", "Invalid, used, or expired challenge nonce");
  }

  return fingerprintHash;
}

/**
 * 1.8: Atomically find or create a live device for fingerprintHash inside a transaction,
 * handling E11000 duplicate-key races by re-reading and applying normal membership rules.
 */
export async function findOrCreateDeviceForTabLogin(params: {
  userId: Types.ObjectId;
  publicKey: string;
  fingerprintHash: string;
  deviceName: string;
  config: AppConfig;
}): Promise<{ device: DeviceDoc; created: boolean }> {
  const { userId, publicKey, fingerprintHash, deviceName, config } = params;
  const trimmedKey = publicKey.trim();
  const rawFingerprint = sha256Hex(trimmedKey);

  const existing = await DeviceModel.findOne({
    fingerprint_hash: fingerprintHash,
    deleted_at: null,
  }).exec();
  if (existing) {
    return { device: existing, created: false };
  }

  const dbSession = await mongoose.startSession();
  try {
    let createdDoc!: DeviceDoc;
    await dbSession.withTransaction(async () => {
      const inside = await DeviceModel.findOne({
        fingerprint_hash: fingerprintHash,
        deleted_at: null,
      })
        .session(dbSession)
        .exec();

      if (inside) {
        createdDoc = inside;
        return;
      }

      const [doc] = await DeviceModel.create(
        [
          {
            fingerprint_enc: encryptAes128Gcm(rawFingerprint, config.fingerprintAes128Key),
            fingerprint_hash: fingerprintHash,
            public_key: trimmedKey,
            device_name: deviceName,
            users: [
              {
                user_id: userId,
                role: 2,
                added_by: userId,
                added_at: new Date(),
              },
            ],
            auth_tokens: [],
            membership_version: 1,
            library_revision: 0,
            deleted_at: null,
          },
        ],
        { session: dbSession },
      );

      await UserModel.updateOne(
        { _id: userId },
        {
          $addToSet: {
            linked_devices: {
              device_ID: doc._id,
              role: 2,
            },
          },
        },
        { session: dbSession },
      );

      createdDoc = doc;
    });

    return { device: createdDoc, created: true };
  } catch (err: unknown) {
    const code = err && typeof err === "object" && "code" in err ? err.code : undefined;
    if (code === 11000) {
      const winner = await DeviceModel.findOne({
        fingerprint_hash: fingerprintHash,
        deleted_at: null,
      }).exec();
      if (winner) {
        return { device: winner, created: false };
      }
    }
    throw err;
  } finally {
    await dbSession.endSession();
  }
}

export async function rekeyDevice(params: {
  deviceId: string;
  actorUserId: string;
  password: string;
  newPublicKey: string;
  newFingerprintHash?: string;
  config: AppConfig;
}): Promise<{
  device: DeviceDoc;
  deletedDeviceIds: string[];
}> {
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

  const trimmedNewKey = params.newPublicKey.trim();
  const rawNewFingerprint = sha256Hex(trimmedNewKey);
  const nextFingerprintHash =
    params.newFingerprintHash ?? computeFingerprintHash(trimmedNewKey, params.config.fingerprintHmacKey);

  const deviceOid = new Types.ObjectId(params.deviceId);
  const dbSession = await mongoose.startSession();
  try {
    let updatedDevice!: DeviceDoc;
    let deletedDeviceIds: string[] = [];    await dbSession.withTransaction(async () => {
      deletedDeviceIds = [];
      const device = await DeviceModel.findById(deviceOid).session(dbSession).exec();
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

      const now = new Date();

      // 1.4: If new key already created a live device, allow only if it is an empty first-login device
      // (no other members, library_revision === 0), in which case soft-delete it; otherwise refuse.
      const conflicting = await DeviceModel.findOne({
        _id: { $ne: device._id },
        fingerprint_hash: nextFingerprintHash,
        deleted_at: null,
      })
        .session(dbSession)
        .exec();

      if (conflicting) {
        const hasOtherMembers = conflicting.users.some((u) => !u.user_id.equals(actor._id));
        if (hasOtherMembers || conflicting.library_revision !== 0) {
          throw new AppError(
            409,
            "VALIDATION_FAILED",
            "New public key is already in use by another device",
          );
        }
        conflicting.deleted_at = now;
        await conflicting.save({ session: dbSession });
        deletedDeviceIds.push(String(conflicting._id));
        await UserModel.updateMany(
          { "linked_devices.device_ID": conflicting._id },
          { $pull: { linked_devices: { device_ID: conflicting._id } } },
          { session: dbSession },
        );
        await SessionModel.updateMany(
          { device_id: conflicting._id, revoked_at: null },
          { $set: { revoked_at: now } },
          { session: dbSession },
        );
      }

      device.public_key = trimmedNewKey;
      device.fingerprint_hash = nextFingerprintHash;
      device.fingerprint_enc = encryptAes128Gcm(rawNewFingerprint, params.config.fingerprintAes128Key);
      await device.save({ session: dbSession });

      await SessionModel.updateMany(
        { device_id: device._id, client: "tab", revoked_at: null },
        { $set: { revoked_at: now } },
        { session: dbSession },
      );

      updatedDevice = device;
    });

    return {
      device: updatedDevice,
      deletedDeviceIds,
    };
  } finally {
    await dbSession.endSession();
  }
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