import { Router } from "express";
import crypto from "node:crypto";
import mongoose, { Types } from "mongoose";
import type { RequestHandler } from "express";
import type { AppConfig } from "../config/env.ts";
import { AppError, asyncHandler } from "../middleware/errors.ts";
import { DeviceModel } from "../models/Device.ts";
import { TrackModel } from "../models/Track.ts";
import { AlbumModel } from "../models/Album.ts";
import { SyncOpModel } from "../models/SyncOp.ts";
import { TransferModel } from "../models/Transfer.ts";
import {
  createPrivateDownloadUrl,
  deleteRawAssets,
} from "../services/cloudinary.ts";
import { recordSyncOperation } from "../services/mediaSync.ts";

function isUuid(value: unknown): value is string {
  return typeof value === "string" &&
    /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

function cleanTitle(value: unknown): string {
  if (typeof value !== "string" || !value.trim() || value.trim().length > 200) {
    throw new AppError(400, "VALIDATION_FAILED", "Invalid track title");
  }
  return value.trim();
}

async function tabIdentity(req: Express.Request) {
  if (
    !req.auth ||
    req.auth.client !== "tab" ||
    !req.auth.deviceId ||
    !Types.ObjectId.isValid(req.auth.deviceId)
  ) {
    throw new AppError(403, "FORBIDDEN", "Authenticated tablet session required");
  }

  const device = await DeviceModel.findById(req.auth.deviceId).exec();
  if (!device || device.deleted_at) {
    throw new AppError(410, "DEVICE_DELETED", "Device has been deleted");
  }

  const member = device.users.find((entry) =>
    entry.user_id.equals(req.auth!.user._id)
  );
  if (!member || member.role < 1) {
    throw new AppError(403, "FORBIDDEN", "Tablet user is no longer an admin");
  }

  return {
    deviceId: String(device._id),
    actorUserId: String(req.auth.user._id),
  };
}

async function writeTabOperation(
  params: {
    deviceId: string;
    actorUserId: string;
    opId: string;
    type: string;
    targetId: string;
    payload: Record<string, unknown>;
  },
  session: mongoose.ClientSession,
) {
  const existing = await SyncOpModel.findOne({
    device_id: params.deviceId,
    op_id: params.opId,
  }).session(session).exec();

  if (existing) {
    const same =
      existing.origin === "tab" &&
      existing.type === params.type &&
      existing.target_id === params.targetId &&
      JSON.stringify(existing.payload) === JSON.stringify(params.payload);

    if (!same) {
      throw new AppError(
        409,
        "VALIDATION_FAILED",
        "op_id was already used for a different operation",
      );
    }
    return { seq: existing.seq, duplicate: true };
  }

  return recordSyncOperation({
    deviceId: params.deviceId,
    actorUserId: params.actorUserId,
    opId: params.opId,
    origin: "tab",
    type: params.type,
    targetId: params.targetId,
    payload: params.payload,
  }, session);
}

export function createTabSyncRouter(
  config: AppConfig,
  authenticate: RequestHandler,
): Router {
  const router = Router();
  router.use(authenticate);

  // GET /tab/sync?since=<sequence>
  router.get("/sync", asyncHandler(async (req, res) => {
    const { deviceId } = await tabIdentity(req);
    const since = Number(req.query.since ?? 0);

    if (!Number.isSafeInteger(since) || since < 0) {
      throw new AppError(400, "VALIDATION_FAILED", "since must be a non-negative integer");
    }

    const operations = await SyncOpModel.find({
      device_id: deviceId,
      seq: { $gt: since },
    })
      .sort({ seq: 1 })
      .limit(500)
      .lean()
      .exec();

    const device = await DeviceModel.findById(deviceId).select("library_revision").lean().exec();

    const hasMore =
      operations.length === 500 &&
      Boolean(
        await SyncOpModel.exists({
          device_id: deviceId,
          seq: { $gt: operations[operations.length - 1].seq },
        }),
      );

    res.json({
      operations: operations.map((op) => ({
        seq: op.seq,
        op_id: op.op_id,
        origin: op.origin,
        type: op.type,
        target_id: op.target_id,
        payload: op.payload,
        applied_at: op.applied_at.toISOString(),
      })),
      current_revision: device?.library_revision ?? 0,
      has_more: hasMore,
    });
  }));

  // POST /tab/sync
  // Accepts tablet-originated metadata changes in their original queue order.
  router.post("/sync", asyncHandler(async (req, res) => {
    const { deviceId, actorUserId } = await tabIdentity(req);
    const operations = req.body?.operations;

    if (
      !Array.isArray(operations) ||
      operations.length < 1 ||
      operations.length > 100
    ) {
      throw new AppError(400, "VALIDATION_FAILED", "operations must contain 1–100 entries");
    }

    const results = [];

    for (const operation of operations) {
      if (
        !operation ||
        !isUuid(operation.op_id) ||
        typeof operation.type !== "string" ||
        !operation.payload ||
        typeof operation.payload !== "object" ||
        Array.isArray(operation.payload)
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid sync operation");
      }

      const payload = operation.payload as Record<string, unknown>;
      const session = await mongoose.startSession();

      try {
        let result: Record<string, unknown> = {};

        await session.withTransaction(async () => {
          const existing = await SyncOpModel.findOne({
            device_id: deviceId,
            op_id: operation.op_id,
          }).session(session).exec();

          if (existing) {
            const same =
              existing.origin === "tab" &&
              existing.type === operation.type &&
              JSON.stringify(existing.payload) === JSON.stringify(payload);

            if (!same) {
              throw new AppError(409, "VALIDATION_FAILED", "op_id was already used for a different operation");
            }

            result = { op_id: operation.op_id, seq: existing.seq, duplicate: true };
            return;
          }

          if (operation.type === "track.register") {
            if (!isUuid(payload.tab_local_id)) {
              throw new AppError(400, "VALIDATION_FAILED", "tab_local_id must be a UUID");
            }

            const alreadyRegistered = await TrackModel.findOne({
              device_id: deviceId,
              tab_local_id: payload.tab_local_id,
            }).session(session).exec();

            if (alreadyRegistered) {
              const logged = await writeTabOperation({
                deviceId,
                actorUserId,
                opId: operation.op_id,
                type: "track.register",
                targetId: String(alreadyRegistered._id),
                payload,
              }, session);

              result = {
                op_id: operation.op_id,
                seq: logged.seq,
                track_id: String(alreadyRegistered._id),
                tab_local_id: payload.tab_local_id,
                duplicate: true,
              };
              return;
            }

            if (
              payload.media_type !== "audio" && payload.media_type !== "video"
            ) {
              throw new AppError(400, "VALIDATION_FAILED", "Invalid media_type");
            }

            const lyrics = payload.lyrics ?? [];

            if (
              !Array.isArray(lyrics) ||
              lyrics.length > 3 ||
              lyrics.some((item: any) =>
                !item ||
                typeof item.lang !== "string" ||
                !/^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$/.test(item.lang) ||
                typeof item.filename !== "string" ||
                typeof item.sha256 !== "string" ||
                !/^[a-f0-9]{64}$/i.test(item.sha256)
              )
            ) {
              throw new AppError(400, "VALIDATION_FAILED", "Invalid lyrics metadata");
            }

            if (payload.media_type === "video" && lyrics.length > 0) {
              throw new AppError(
                400,
                "VALIDATION_FAILED",
                "Video tracks cannot contain lyrics",
              );
            }

            const formatOk =
              (payload.media_type === "audio" && ["mp3", "wav"].includes(String(payload.format))) ||
              (payload.media_type === "video" && payload.format === "mp4");

            if (
              !formatOk ||
              !Number.isInteger(payload.size_bytes) ||
              Number(payload.size_bytes) < 1 ||
              Number(payload.size_bytes) > 2 * 1024 ** 3 ||
              !Number.isInteger(payload.duration_ms) ||
              Number(payload.duration_ms) < 0 ||
              typeof payload.sha256 !== "string" ||
              !/^[a-f0-9]{64}$/i.test(payload.sha256)
            ) {
              throw new AppError(400, "VALIDATION_FAILED", "Invalid track registration metadata");
            }

            const [track] = await TrackModel.create([{
              device_id: new Types.ObjectId(deviceId),
              tab_local_id: payload.tab_local_id,
              media_type: payload.media_type,
              title: cleanTitle(payload.title),
              voice_aliases: Array.isArray(payload.voice_aliases) ? payload.voice_aliases : [],
              format: payload.format,
              size_bytes: payload.size_bytes,
              duration_ms: payload.duration_ms,
              sha256: String(payload.sha256).toLowerCase(),
              lyrics: lyrics.map((item: any) => ({
                lang: item.lang,
                filename: item.filename,
                sha256: item.sha256.toLowerCase(),
              })),
              state: "available",
              revision: 1,
              created_by: new Types.ObjectId(actorUserId),
              deleted_at: null,
            }], { session });

            const logged = await writeTabOperation({
              deviceId,
              actorUserId,
              opId: operation.op_id,
              type: "track.register",
              targetId: String(track._id),
              payload,
            }, session);

            result = {
              op_id: operation.op_id,
              seq: logged.seq,
              track_id: String(track._id),
              tab_local_id: track.tab_local_id,
              duplicate: false,
            };
          } else if (operation.type === "track.rename") {
            const localId = payload.tab_local_id;
            const cloudId = payload.track_id;
            if (
              (typeof localId !== "string" || !isUuid(localId)) &&
              (typeof cloudId !== "string" || !Types.ObjectId.isValid(cloudId))
            ) {
              throw new AppError(400, "VALIDATION_FAILED", "track_id or tab_local_id is required");
            }

            const query = typeof cloudId === "string"
              ? { _id: cloudId, device_id: deviceId }
              : { tab_local_id: localId, device_id: deviceId };

            const track = await TrackModel.findOne(query).session(session).exec();
            if (!track) throw new AppError(404, "NOT_FOUND", "Track not found");

            // Delete beats edit: accept and record the operation, but do not restore or rename.
            if (track.deleted_at) {
              const logged = await writeTabOperation({
                deviceId,
                actorUserId,
                opId: operation.op_id,
                type: "track.rename",
                targetId: String(track._id),
                payload,
              }, session);
              result = {
                op_id: operation.op_id,
                seq: logged.seq,
                ignored: "deleted",
              };
            } else {
              track.title = cleanTitle(payload.title);
              track.revision += 1;
              await track.save({ session });

              const logged = await writeTabOperation({
                deviceId,
                actorUserId,
                opId: operation.op_id,
                type: "track.rename",
                targetId: String(track._id),
                payload,
              }, session);

              result = {
                op_id: operation.op_id,
                seq: logged.seq,
                track_id: String(track._id),
                title: track.title,
                revision: track.revision,
              };
            }
          } else if (operation.type === "track.delete") {
            const localId = payload.tab_local_id;
            const cloudId = payload.track_id;
            const query = typeof cloudId === "string" && Types.ObjectId.isValid(cloudId)
              ? { _id: cloudId, device_id: deviceId }
              : { tab_local_id: localId, device_id: deviceId };

            const track = await TrackModel.findOne(query).session(session).exec();
            if (!track) {
              result = { op_id: operation.op_id, ignored: "not_found" };
              return;
            }

            if (!track.deleted_at) {
              track.deleted_at = new Date();
              track.state = "pending_delete";
              track.revision += 1;
              await track.save({ session });
              await AlbumModel.updateMany(
                { device_id: deviceId, deleted_at: null },
                { $pull: { track_ids: track._id }, $inc: { revision: 1 } },
                { session },
              ).exec();
            }

            const logged = await writeTabOperation({
              deviceId,
              actorUserId,
              opId: operation.op_id,
              type: "track.delete",
              targetId: String(track._id),
              payload,
            }, session);

            result = { op_id: operation.op_id, seq: logged.seq, deleted: true };
          } else {
            throw new AppError(400, "VALIDATION_FAILED", `Unsupported tablet operation: ${operation.type}`);
          }
        });

        results.push(result);
      } finally {
        await session.endSession();
      }
    }

    res.json({ results });
  }));

  // POST /tab/manifest
  // card_present=false means do not mark anything missing.
  router.post("/manifest", asyncHandler(async (req, res) => {
    const { deviceId } = await tabIdentity(req);
    const cardPresent = req.body?.card_present === true;
    const items = req.body?.items;

    if (!cardPresent) {
      res.json({ skipped: true, reason: "STORAGE_UNAVAILABLE" });
      return;
    }
    if (
      !Array.isArray(items) ||
      items.some((item: any) =>
        !item ||
        typeof item.track_id !== "string" ||
        !Types.ObjectId.isValid(item.track_id) ||
        typeof item.sha256 !== "string" ||
        !/^[a-f0-9]{64}$/i.test(item.sha256)
      )
    ) {
      throw new AppError(400, "VALIDATION_FAILED", "Invalid manifest");
    }

    const map = new Map<string, string>(
      items.map((item: any) => [item.track_id, item.sha256.toLowerCase()]),
    );

    const tracks = await TrackModel.find({
      device_id: deviceId,
      deleted_at: null,
    }).exec();

    const missing: string[] = [];
    const restored: string[] = [];

    for (const track of tracks) {
      const localHash = map.get(String(track._id));
      if (!localHash || localHash !== track.sha256) {
        if (track.state !== "missing") {
          track.state = "missing";
          track.revision += 1;
          await track.save();
        }
        missing.push(String(track._id));
      } else if (track.state === "missing") {
        track.state = "available";
        track.revision += 1;
        await track.save();
        restored.push(String(track._id));
      }
    }

    res.json({ skipped: false, missing, restored });
  }));

  // GET /tab/transfers/:tid/urls?cursor=<offset>
  router.get("/transfers/:tid/urls", asyncHandler(async (req, res) => {
    const { deviceId } = await tabIdentity(req);
    const transferId = String(req.params.tid);
    const cursor = Number(req.query.cursor ?? 0);

    if (!Types.ObjectId.isValid(transferId) || !Number.isSafeInteger(cursor) || cursor < 0) {
      throw new AppError(400, "VALIDATION_FAILED", "Invalid transfer ID or cursor");
    }

    const transfer = await TransferModel.findOne({
      _id: transferId,
      device_id: deviceId,
      status: "ready",
      expires_at: { $gt: new Date() },
    }).exec();

    if (!transfer) throw new AppError(404, "NOT_FOUND", "Ready transfer not found");

    const allParts = transfer.files.flatMap((file) =>
      [...file.parts]
        .sort((a, b) => a.n - b.n)
        .map((part) => ({ file_name: file.name, ...part })),
    );

    const page = allParts.slice(cursor, cursor + 20);
    res.json({
      transfer_id: transferId,
      urls: page.map((part) => ({
        file_name: part.file_name,
        n: part.n,
        size_bytes: part.size_bytes,
        sha256: part.sha256,
        url: createPrivateDownloadUrl(
          config,
          part.public_id,
          "bin",
          300,
        ),
        expires_in: 300,
      })),
      next_cursor: cursor + page.length < allParts.length
        ? cursor + page.length
        : null,
    });
  }));

  // POST /tab/transfers/:tid/ack
  router.post("/transfers/:tid/ack", asyncHandler(async (req, res) => {
    const { deviceId } = await tabIdentity(req);
    const transferId = String(req.params.tid);
    const files = req.body?.files;

    if (!Types.ObjectId.isValid(transferId) || !Array.isArray(files)) {
      throw new AppError(400, "VALIDATION_FAILED", "Invalid transfer acknowledgement");
    }

    const transfer = await TransferModel.findOne({
      _id: transferId,
      device_id: deviceId,
      status: { $in: ["ready", "delivered"] },
    }).exec();
    if (!transfer) throw new AppError(404, "NOT_FOUND", "Transfer not found");

    if (
      files.length !== transfer.files.length ||
      new Set(files.map((entry: any) => entry?.name)).size !== files.length
    ) {
      throw new AppError(
        422,
        "VALIDATION_FAILED",
        "Acknowledgement must contain exactly one entry per transfer file",
      );
    }

    for (const expected of transfer.files) {
      const actual = files.find((entry: any) => entry?.name === expected.name);
      if (
        !actual ||
        typeof actual.sha256 !== "string" ||
        actual.sha256.toLowerCase() !== expected.sha256
      ) {
        throw new AppError(422, "VALIDATION_FAILED", "Tablet file checksum does not match", {
          file: expected.name,
        });
      }
    }

    const track = await TrackModel.findOne({
      _id: transfer.track_id,
      device_id: deviceId,
    }).exec();
    if (!track) throw new AppError(404, "NOT_FOUND", "Track no longer exists");

    const mainFileName =
      track.media_type === "video" ? "video.mp4" : `audio.${track.format}`;

    const mainFileAck = files.find(
      (entry: any) => entry?.name === mainFileName,
    );

    if (
      !mainFileAck ||
      typeof mainFileAck.sha256 !== "string" ||
      track.sha256 !== mainFileAck.sha256.toLowerCase()
    ) {
      throw new AppError(
        422,
        "VALIDATION_FAILED",
        "Main media checksum does not match",
      );
    }

    const session = await mongoose.startSession();

    try {
      await session.withTransaction(async () => {
      const currentTransfer = await TransferModel.findOne({
        _id: transferId,
        device_id: deviceId,
        status: { $in: ["ready", "delivered"] },
      }).session(session).exec();

        const currentTrack = await TrackModel.findOne({
          _id: transfer.track_id,
          device_id: deviceId,
        }).session(session).exec();

        if (!currentTransfer || !currentTrack) {
          throw new AppError(404, "NOT_FOUND", "Transfer or track no longer exists");
        }

        if (currentTransfer.status !== "delivered") {
          currentTransfer.status = "delivered";
          currentTransfer.acknowledged_at = new Date();

          currentTrack.state = "available";
          currentTrack.revision += 1;

          await currentTransfer.save({ session });
          await currentTrack.save({ session });

          await writeTabOperation({
            deviceId,
            actorUserId: String(req.auth!.user._id),
            opId: crypto.randomUUID(),
            type: "transfer.delivered",
            targetId: transferId,
            payload: {
              transfer_id: transferId,
              track_id: String(currentTrack._id),
              revision: currentTrack.revision,
            },
          }, session);
        }
      });
    } finally {
      await session.endSession();
    }

    const publicIds = transfer.files.flatMap((file) =>
      file.parts.map((part) => part.public_id),
    );
    await deleteRawAssets(config, publicIds);

    res.json({
      transfer_id: transferId,
      status: "delivered",
      track_id: String(track._id),
    });
  }));

  return router;
}