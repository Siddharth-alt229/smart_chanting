import crypto from "node:crypto";
import { Router } from "express";
import mongoose, { Types } from "mongoose";
import type { AppConfig } from "../config/env.ts";
import { AppError, asyncHandler, assertObjectId } from "../middleware/errors.ts";
import {
  loadLiveDeviceAndMembership,
  requireDeviceRole,
} from "../middleware/requireRole.ts";
import { DeviceModel } from "../models/Device.ts";
import { TrackModel } from "../models/Track.ts";
import { AlbumModel } from "../models/Album.ts";
import { TransferModel } from "../models/Transfer.ts";
import { SyncOpModel } from "../models/SyncOp.ts";
import {
  createRawUploadSignature,
  verifyRawAssets,
  deleteRawAssets,
  createPrivateDownloadUrl
} from "../services/cloudinary.ts";
import { recordSyncOperation } from "../services/mediaSync.ts";

const MAX_TRACK_BYTES = 2 * 1024 ** 3;
const MAX_PART_BYTES = 9 * 1024 ** 2;
const MAX_STAGED_BYTES = 5 * 1024 ** 3;
const TRANSFER_TTL_MS = 7 * 24 * 60 * 60 * 1000;

function isUuid(value: unknown): value is string {
  return typeof value === "string" &&
    /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

function validHash(value: unknown): value is string {
  return typeof value === "string" && /^[a-f0-9]{64}$/i.test(value);
}

function validLyricsFilename(value: unknown): value is string {
  return typeof value === "string" &&
    value.length <= 120 &&
    /^[A-Za-z0-9][A-Za-z0-9 _.-]*\.(?:txt|md)$/i.test(value) &&
    !value.includes("..");
}

function validLyricsLanguage(value: unknown): value is string {
  return typeof value === "string" &&
    /^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$/.test(value);
}

function cleanTitle(value: unknown): string {
  if (typeof value !== "string") {
    throw new AppError(400, "VALIDATION_FAILED", "title must be a string");
  }
  const title = value.trim();
  if (!title || title.length > 200) {
    throw new AppError(400, "VALIDATION_FAILED", "title must contain 1–200 characters");
  }
  return title;
}

async function requireMember(deviceId: string, userId: string) {
  return loadLiveDeviceAndMembership(deviceId, userId);
}

async function requireTrack(deviceId: string, trackId: string) {
  assertObjectId(deviceId, "id");
  assertObjectId(trackId, "trackId");
  const track = await TrackModel.findOne({
    _id: trackId,
    device_id: deviceId,
    deleted_at: null,
  }).exec();
  if (!track) throw new AppError(404, "NOT_FOUND", "Track not found");
  return track;
}

async function writeWebSyncOp(
  deviceId: string,
  actorUserId: string,
  type: string,
  targetId: string,
  payload: Record<string, unknown>,
  session: mongoose.ClientSession,
  origin: "web" | "tab" = "web",
) {
  const opId = crypto.randomUUID();

  return recordSyncOperation({
    deviceId,
    actorUserId,
    origin,
    opId,
    type,
    targetId,
    payload,
  }, session);
}

export function createMediaRouter(config: AppConfig): Router {
  const router = Router();

  // GET /devices/:id/tracks
  router.get("/:id/tracks", asyncHandler(async (req, res) => {
    const deviceId = String(req.params.id);
    await requireMember(deviceId, String(req.auth!.user._id));

    const tracks = await TrackModel.find({
      device_id: deviceId,
      deleted_at: null,
    }).sort({ title: 1, _id: 1 }).lean().exec();

    res.json({
      tracks: tracks.map((track) => ({
        id: String(track._id),
        tab_local_id: track.tab_local_id,
        media_type: track.media_type,
        title: track.title,
        voice_aliases: track.voice_aliases,
        format: track.format,
        size_bytes: track.size_bytes,
        duration_ms: track.duration_ms,
        sha256: track.sha256,
        lyrics: track.lyrics.map(({ lang, filename, sha256 }) => ({
          lang,
          filename,
          sha256,
        })),
        state: track.state,
        revision: track.revision,
        created_at: track.created_at.toISOString(),
        updated_at: track.updated_at.toISOString(),
      })),
    });
  }));

  // GET /devices/:id/tracks/:trackId/lyrics/:filename/url
  router.get(
    "/:id/tracks/:trackId/lyrics/:filename/url",
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const trackId = String(req.params.trackId);
      const filename = String(req.params.filename);

      await requireMember(deviceId, String(req.auth!.user._id));

      const track = await requireTrack(deviceId, trackId);

      const lyric = track.lyrics.find(
        (entry) => entry.filename === filename,
      );

      if (!lyric || !lyric.asset_public_id) {
        throw new AppError(404, "NOT_FOUND", "Stored lyrics file not found");
      }

      res.json({
        filename: lyric.filename,
        url: createPrivateDownloadUrl(
          config,
          lyric.asset_public_id,
          "bin",
          300,
        ),
        expires_in: 300,
      });
    }),
  );

  // GET /devices/:id/albums
  router.get("/:id/albums", asyncHandler(async (req, res) => {
    const deviceId = String(req.params.id);
    await requireMember(deviceId, String(req.auth!.user._id));

    const albums = await AlbumModel.find({
      device_id: deviceId,
      deleted_at: null,
    }).sort({ name: 1, _id: 1 }).lean().exec();

    res.json({
      albums: albums.map((album) => ({
        id: String(album._id),
        name: album.name,
        description: album.description,
        media_type: album.media_type,
        track_ids: album.track_ids.map(String),
        revision: album.revision,
        created_at: album.created_at.toISOString(),
        updated_at: album.updated_at.toISOString(),
      })),
    });
  }));


  // PATCH /devices/:id/tracks/:trackId
  // Updates track metadata and/or the complete desired lyrics list.
  router.patch(
    "/:id/tracks/:trackId",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const trackId = String(req.params.trackId);
      const actorUserId = String(req.auth!.user._id);

      assertObjectId(deviceId, "id");
      assertObjectId(trackId, "trackId");

      const allowed = new Set([
        "title",
        "voice_aliases",
        "lyrics",
        "transfer_id",
      ]);

      for (const key of Object.keys(req.body ?? {})) {
        if (!allowed.has(key)) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            `Unsupported track field: ${key}`,
          );
        }
      }

      const input = req.body ?? {};
      const hasLyrics = Object.hasOwn(input, "lyrics");
      const hasTransferId = Object.hasOwn(input, "transfer_id");

      if (hasTransferId && !hasLyrics) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "transfer_id requires a lyrics update",
        );
      }

      const updates: Record<string, unknown> = {};

      if (Object.hasOwn(input, "title")) {
        updates.title = cleanTitle(input.title);
      }

      if (Object.hasOwn(input, "voice_aliases")) {
        const aliases = input.voice_aliases;

        if (
          !Array.isArray(aliases) ||
          aliases.length > 20 ||
          aliases.some((item: unknown) =>
            typeof item !== "string" ||
            !item.trim() ||
            item.length > 100
          )
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "Invalid voice_aliases",
          );
        }

        updates.voice_aliases = aliases.map(
          (item: string) => item.trim(),
        );
      }

      let requestedLyrics: Array<{
        lang: string;
        filename: string;
        sha256: string;
      }> = [];

      if (hasLyrics) {
        if (
          !Array.isArray(input.lyrics) ||
          input.lyrics.length > 3
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "lyrics must contain 0–3 entries",
          );
        }

        const languages = new Set<string>();
        const filenames = new Set<string>();

        requestedLyrics = input.lyrics.map((item: any) => {
          if (
            !item ||
            !validLyricsLanguage(item.lang) ||
            !validLyricsFilename(item.filename) ||
            !validHash(item.sha256)
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "Invalid lyrics metadata",
            );
          }

          const lang = item.lang.toLowerCase();
          const filename = item.filename;

          if (
            languages.has(lang) ||
            filenames.has(filename.toLowerCase())
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "Duplicate lyrics language or filename",
            );
          }

          languages.add(lang);
          filenames.add(filename.toLowerCase());

          return {
            lang,
            filename,
            sha256: item.sha256.toLowerCase(),
          };
        });
      }

      let transferId: string | null = null;

      if (hasTransferId) {
        if (
          typeof input.transfer_id !== "string" ||
          !Types.ObjectId.isValid(input.transfer_id)
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "Invalid transfer_id",
          );
        }

        transferId = input.transfer_id;
      }

      if (Object.keys(updates).length === 0 && !hasLyrics) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "No editable fields supplied",
        );
      }

      const session = await mongoose.startSession();
      let obsoleteAssetIds: string[] = [];
      let responseTrack: any = null;

      try {
        await session.withTransaction(async () => {
          const track = await TrackModel.findOne({
            _id: trackId,
            device_id: deviceId,
            deleted_at: null,
          }).session(session).exec();

          if (!track) {
            throw new AppError(404, "NOT_FOUND", "Track not found");
          }

          Object.assign(track, updates);

          let transfer = null;

          if (hasLyrics) {
            if (track.media_type !== "audio") {
              throw new AppError(
                400,
                "VALIDATION_FAILED",
                "Video tracks cannot contain lyrics",
              );
            }

            if (transferId) {
              transfer = await TransferModel.findOne({
                _id: transferId,
                device_id: deviceId,
                track_id: track._id,
                purpose: "lyrics_update",
                status: "ready",
                lyrics_applied_at: null,
                expires_at: { $gt: new Date() },
              }).session(session).exec();

              if (!transfer) {
                throw new AppError(
                  409,
                  "VALIDATION_FAILED",
                  "Lyrics transfer is unavailable, expired, or already consumed",
                );
              }
            }

            const uploadedFiles = new Map(
              (transfer?.files ?? []).map((file) => [
                file.name.toLowerCase(),
                file,
              ]),
            );

            const usedUploads = new Set<string>();
            const retainedAssetIds = new Set<string>();

            const nextLyrics = requestedLyrics.map((item) => {
              // Prefer an exact existing entry. Also allow a filename or
              // language rename when the underlying file content is unchanged.
            const exactExisting = track.lyrics.find(
              (entry) =>
                entry.lang.toLowerCase() === item.lang &&
                entry.filename === item.filename &&
                entry.sha256.toLowerCase() === item.sha256
            );

            if (exactExisting) {
              if (exactExisting.asset_public_id) {
                retainedAssetIds.add(exactExisting.asset_public_id);
              }

              return {
                ...item,
                asset_public_id: exactExisting.asset_public_id ?? null,
              };
            }

            const existingByHash = track.lyrics.find(
              (entry) =>
                Boolean(entry.asset_public_id) &&
                !retainedAssetIds.has(entry.asset_public_id!) &&
                entry.sha256.toLowerCase() === item.sha256
            );

            if (existingByHash?.asset_public_id) {
              retainedAssetIds.add(existingByHash.asset_public_id);

              return {
                ...item,
                asset_public_id: existingByHash.asset_public_id,
              };
            }

              const uploadKey = item.filename.toLowerCase();
              const file = uploadedFiles.get(uploadKey);

              if (
                !file ||
                file.sha256.toLowerCase() !== item.sha256 ||
                file.part_count !== 1 ||
                file.parts.length !== 1 ||
                file.parts[0].n !== 0 ||
                file.parts[0].sha256.toLowerCase() !== item.sha256 ||
                file.parts[0].size_bytes !== file.size_bytes
              ) {
                throw new AppError(
                  400,
                  "VALIDATION_FAILED",
                  "A new or changed lyrics file must be uploaded",
                  { filename: item.filename },
                );
              }

              usedUploads.add(uploadKey);

              return {
                ...item,
                asset_public_id: file.parts[0].public_id,
              };
            });

            if (usedUploads.size !== uploadedFiles.size) {
              throw new AppError(
                400,
                "VALIDATION_FAILED",
                "Lyrics transfer contains files not used by this update",
              );
            }

            const retained = new Set(
              nextLyrics
                .map((entry) => entry.asset_public_id)
                .filter((id): id is string => Boolean(id)),
            );

            obsoleteAssetIds = track.lyrics
              .map((entry) => entry.asset_public_id)
              .filter(
                (id): id is string =>
                  Boolean(id) && !retained.has(id),
              );

            track.lyrics = nextLyrics;

            if (transfer) {
              transfer.lyrics_applied_at = new Date();
              await transfer.save({ session });
            }
          }

          track.revision += 1;
          await track.save({ session });

          const syncPayload: Record<string, unknown> = {
            ...updates,
            revision: track.revision,
          };

          if (hasLyrics) {
            // Never expose Cloudinary private asset IDs through sync.
            syncPayload.lyrics = track.lyrics.map(
              ({ lang, filename, sha256 }) => ({
                lang,
                filename,
                sha256,
              }),
            );
          }

          if (transferId) {
            syncPayload.transfer_id = transferId;
          }

          await writeWebSyncOp(
            deviceId,
            actorUserId,
            "track.update",
            String(track._id),
            syncPayload,
            session,
          );

          responseTrack = track;
        });
      } finally {
        await session.endSession();
      }

      // Cleanup must not turn a committed metadata update into an apparent
      // failure. A failed cleanup leaves orphaned assets for later cleanup.
      if (obsoleteAssetIds.length > 0) {
        try {
          await deleteRawAssets(config, obsoleteAssetIds);
        } catch {
          // The track update has already committed.
        }
      }

      res.json({
        id: String(responseTrack._id),
        title: responseTrack.title,
        voice_aliases: responseTrack.voice_aliases,
        lyrics: responseTrack.lyrics.map(
          ({ lang, filename, sha256 }: any) => ({
            lang,
            filename,
            sha256,
          }),
        ),
        revision: responseTrack.revision,
        updated_at: responseTrack.updated_at.toISOString(),
      });
    }),
  );


  // DELETE /devices/:id/tracks/:trackId
  router.delete(
    "/:id/tracks/:trackId",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const trackId = String(req.params.trackId);
      const actorUserId = String(req.auth!.user._id);
      const track = await requireTrack(deviceId, trackId);
      const now = new Date();

      const session = await mongoose.startSession();
      try {
        await session.withTransaction(async () => {
          track.deleted_at = now;
          track.state = "pending_delete";
          track.revision += 1;
          await track.save({ session });

          await AlbumModel.updateMany(
            { device_id: deviceId, deleted_at: null },
            { $pull: { track_ids: track._id }, $inc: { revision: 1 } },
            { session },
          ).exec();

          await writeWebSyncOp(
            deviceId,
            actorUserId,
            "track.delete",
            trackId,
            { deleted_at: now.toISOString(), revision: track.revision },
            session,
          );
        });
      } finally {
        await session.endSession();
      }

      res.json({ id: trackId, deleted: true });
    }),
  );

  // POST /devices/:id/albums

  // POST /devices/:id/albums
  router.post(
    "/:id/albums",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const actorUserId = String(req.auth!.user._id);
      assertObjectId(deviceId, "id");

      const name = cleanTitle(req.body?.name);
      const mediaType = req.body?.media_type;
      const trackIds = req.body?.track_ids ?? [];

      if (mediaType !== "audio" && mediaType !== "video") {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "media_type must be audio or video",
        );
      }

      if (
        !Array.isArray(trackIds) ||
        trackIds.length > 1000 ||
        trackIds.some((id: unknown) =>
          typeof id !== "string" || !Types.ObjectId.isValid(id)
        )
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid track_ids");
      }

      if (
        req.body?.description !== undefined &&
        (typeof req.body.description !== "string" ||
          req.body.description.length > 1000)
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid description");
      }

      const description = (req.body?.description ?? "").trim();
      const uniqueIds = [...new Set(trackIds as string[])];

      // Optional for backward compatibility. New tablet clients must send
      // their persisted outbox operation ID here.
      const idempotencyKey = req.get("Idempotency-Key")?.trim() || null;

      if (
        idempotencyKey !== null &&
        (
          idempotencyKey.length < 8 ||
          idempotencyKey.length > 128 ||
          !/^[A-Za-z0-9._:-]+$/.test(idempotencyKey)
        )
      ) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "Invalid Idempotency-Key header",
        );
      }

      // Include the actor and normalized request fields. Track order is
      // preserved because album track ordering is meaningful.
      const requestFingerprint = crypto
        .createHash("sha256")
        .update(JSON.stringify({
          actor_user_id: actorUserId,
          name,
          description,
          media_type: mediaType,
          track_ids: uniqueIds,
        }))
        .digest("hex");

      const toResponse = (album: any) => ({
        id: String(album._id),
        name: album.name,
        description: album.description,
        media_type: album.media_type,
        track_ids: album.track_ids.map(String),
        revision: album.revision,
      });

      const assertSameRequest = (album: any) => {
        if (album.create_request_fingerprint !== requestFingerprint) {
          throw new AppError(
            409,
            "IDEMPOTENCY_KEY_REUSED",
            "This Idempotency-Key was already used with a different album request",
          );
        }
      };

      const session = await mongoose.startSession();

      let responseBody: Record<string, unknown> | null = null;
      let replayed = false;

      try {
        await session.withTransaction(async () => {
          // Check inside the transaction as well as relying on the unique
          // index. The index handles two simultaneous first-time requests.
          if (idempotencyKey) {
            const existing = await AlbumModel.findOne({
              device_id: new Types.ObjectId(deviceId),
              create_idempotency_key: idempotencyKey,
            }).session(session).exec();

            if (existing) {
              assertSameRequest(existing);

              responseBody =
                existing.create_idempotency_response ?? toResponse(existing);

              replayed = true;
              return;
            }
          }

          const tracks = uniqueIds.length
            ? await TrackModel.find({
                _id: { $in: uniqueIds },
                device_id: deviceId,
                media_type: mediaType,
                deleted_at: null,
              }).session(session).exec()
            : [];

          if (tracks.length !== uniqueIds.length) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "All album tracks must belong to this device and match its media_type",
            );
          }

          const albumFields: Record<string, unknown> = {
            device_id: new Types.ObjectId(deviceId),
            name,
            description,
            media_type: mediaType,
            track_ids: uniqueIds.map((id) => new Types.ObjectId(id)),
            revision: 1,
            created_by: new Types.ObjectId(actorUserId),
            deleted_at: null,
          };

          if (idempotencyKey) {
            albumFields.create_idempotency_key = idempotencyKey;
            albumFields.create_request_fingerprint = requestFingerprint;
          }

          const [album] = await AlbumModel.create(
            [albumFields],
            { session },
          );

          const originalResponse = toResponse(album);

          if (idempotencyKey) {
            // Persist the exact original response in the same transaction.
            album.create_idempotency_response = originalResponse;
            await album.save({ session });
          }

          await writeWebSyncOp(
            deviceId,
            actorUserId,
            "album.create",
            String(album._id),
            {
              device_id: deviceId,
              name: album.name,
              description: album.description,
              media_type: album.media_type,
              track_ids: album.track_ids.map(String),
              revision: album.revision,
            },
            session,
            req.header("X-Sync-Origin") === "tab" ? "tab" : "web",
          );

          responseBody = originalResponse;
        });
      } catch (error: any) {
        // Two requests with the same new key can both pass the initial
        // lookup. The unique index lets only one transaction commit.
        // The loser retrieves the winner's committed response here.
        if (idempotencyKey && error?.code === 11000) {
          const existing = await AlbumModel.findOne({
            device_id: new Types.ObjectId(deviceId),
            create_idempotency_key: idempotencyKey,
          }).exec();

          if (!existing) {
            throw error;
          }

          assertSameRequest(existing);

          responseBody =
            existing.create_idempotency_response ?? toResponse(existing);

          replayed = true;
        } else {
          throw error;
        }
      } finally {
        await session.endSession();
      }

      if (!responseBody) {
        throw new AppError(
          500,
          "INTERNAL_ERROR",
          "Album creation completed without a response",
        );
      }

      // Replays deliberately return the original successful status and body.
      res.status(201).json(responseBody);
    }),
  );


  // PATCH /devices/:id/albums/:albumId

  // PATCH /devices/:id/albums/:albumId
  router.patch(
    "/:id/albums/:albumId",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const albumId = String(req.params.albumId);
      const actorUserId = String(req.auth!.user._id);

      assertObjectId(deviceId, "id");
      assertObjectId(albumId, "albumId");

      const allowed = new Set(["name", "description", "track_ids"]);

      for (const key of Object.keys(req.body ?? {})) {
        if (!allowed.has(key)) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            `Unsupported album field: ${key}`,
          );
        }
      }

      const session = await mongoose.startSession();

      try {
        await session.withTransaction(async () => {
          const album = await AlbumModel.findOne({
            _id: albumId,
            device_id: deviceId,
            deleted_at: null,
          }).session(session).exec();

          if (!album) {
            throw new AppError(404, "NOT_FOUND", "Album not found");
          }

          const payload: Record<string, unknown> = {};

          if (Object.hasOwn(req.body ?? {}, "name")) {
            album.name = cleanTitle(req.body.name);
            payload.name = album.name;
          }

          if (Object.hasOwn(req.body ?? {}, "description")) {
            if (
              typeof req.body.description !== "string" ||
              req.body.description.length > 1000
            ) {
              throw new AppError(
                400,
                "VALIDATION_FAILED",
                "Invalid description",
              );
            }

            album.description = req.body.description.trim();
            payload.description = album.description;
          }

          if (Object.hasOwn(req.body ?? {}, "track_ids")) {
            const ids = req.body.track_ids;

            if (
              !Array.isArray(ids) ||
              ids.length > 1000 ||
              ids.some((id: unknown) =>
                typeof id !== "string" || !Types.ObjectId.isValid(id)
              )
            ) {
              throw new AppError(
                400,
                "VALIDATION_FAILED",
                "Invalid track_ids",
              );
            }

            const uniqueIds = [...new Set(ids as string[])];

            const count = await TrackModel.countDocuments({
              _id: { $in: uniqueIds },
              device_id: deviceId,
              media_type: album.media_type,
              deleted_at: null,
            }).session(session).exec();

            if (count !== uniqueIds.length) {
              throw new AppError(
                400,
                "VALIDATION_FAILED",
                "Album tracks must belong to this device and media_type",
              );
            }

            album.track_ids = uniqueIds.map(
              (id) => new Types.ObjectId(id),
            );

            payload.track_ids = uniqueIds;
          }

          if (Object.keys(payload).length === 0) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "No editable fields supplied",
            );
          }

          album.revision += 1;
          await album.save({ session });

          await writeWebSyncOp(
            deviceId,
            actorUserId,
            "album.update",
            albumId,
            {
              device_id: deviceId,
              ...payload,
              revision: album.revision,
            },
            session,
            req.header("X-Sync-Origin") === "tab" ? "tab" : "web",
          );
        });
      } finally {
        await session.endSession();
      }

      const updated = await AlbumModel.findOne({
        _id: albumId,
        device_id: deviceId,
      }).exec();

      if (!updated) {
        throw new AppError(404, "NOT_FOUND", "Album not found");
      }

      res.json({
        id: albumId,
        name: updated.name,
        description: updated.description,
        media_type: updated.media_type,
        track_ids: updated.track_ids.map(String),
        revision: updated.revision,
      });
    }),
  );


  // DELETE /devices/:id/albums/:albumId

  // DELETE /devices/:id/albums/:albumId
  router.delete(
    "/:id/albums/:albumId",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const albumId = String(req.params.albumId);
      const actorUserId = String(req.auth!.user._id);

      assertObjectId(deviceId, "id");
      assertObjectId(albumId, "albumId");

      const now = new Date();
      const session = await mongoose.startSession();

      try {
        await session.withTransaction(async () => {
          const album = await AlbumModel.findOne({
            _id: albumId,
            device_id: deviceId,
            deleted_at: null,
          }).session(session).exec();

          if (!album) {
            throw new AppError(404, "NOT_FOUND", "Album not found");
          }

          album.deleted_at = now;
          album.revision += 1;

          await album.save({ session });

          await writeWebSyncOp(
            deviceId,
            actorUserId,
            "album.delete",
            albumId,
            {
              device_id: deviceId,
              deleted_at: now.toISOString(),
              revision: album.revision,
            },
            session,
            req.header("X-Sync-Origin") === "tab" ? "tab" : "web",
          );
        });
      } finally {
        await session.endSession();
      }

      res.json({ id: albumId, deleted: true });
    }),
  );


  // POST /devices/:id/tracks/:trackId/lyrics-transfers
  // Creates a lyrics-only transfer for an existing audio track.
  router.post(
    "/:id/tracks/:trackId/lyrics-transfers",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const trackId = String(req.params.trackId);
      const actorUserId = String(req.auth!.user._id);
      const files = req.body?.files;

      assertObjectId(deviceId, "id");
      assertObjectId(trackId, "trackId");

      if (!Array.isArray(files) || files.length < 1 || files.length > 3) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "files must contain 1–3 entries",
        );
      }

      const track = await requireTrack(deviceId, trackId);

      if (track.media_type !== "audio") {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "Video tracks cannot contain lyrics",
        );
      }

      const languages = new Set<string>();
      const filenames = new Set<string>();

      let totalBytes = 0;

      const transferFiles = files.map((file: any) => {
        if (
          !file ||
          !validLyricsLanguage(file.lang) ||
          !validLyricsFilename(file.filename) ||
          !Number.isInteger(file.size_bytes) ||
          file.size_bytes < 1 ||
          file.size_bytes > MAX_PART_BYTES ||
          !validHash(file.sha256)
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "Invalid lyrics file descriptor",
          );
        }

        const lang = file.lang.toLowerCase();
        const filename = file.filename;
        const filenameKey = filename.toLowerCase();

        if (
          languages.has(lang) ||
          filenames.has(filenameKey)
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "Duplicate lyrics language or filename",
          );
        }

        languages.add(lang);
        filenames.add(filenameKey);
        totalBytes += file.size_bytes;

        return {
          name: filename,
          size_bytes: file.size_bytes,
          sha256: file.sha256.toLowerCase(),
          part_count: 1,
          parts: [],
        };
      });

      // Respect the shared Cloudinary staging capacity.
      const staged = await TransferModel.aggregate([
        {
          $match: {
            status: { $in: ["uploading", "ready"] },
            expires_at: { $gt: new Date() },
          },
        },
        {
          $group: {
            _id: null,
            total: { $sum: "$size_bytes" },
          },
        },
      ]).exec();

      if (
        (staged[0]?.total ?? 0) + totalBytes >
        MAX_STAGED_BYTES
      ) {
        throw new AppError(
          413,
          "INSUFFICIENT_STORAGE",
          "Cloud staging capacity is full",
        );
      }

      const expiresAt = new Date(Date.now() + TRANSFER_TTL_MS);

      const [transfer] = await TransferModel.create([{
        device_id: new Types.ObjectId(deviceId),
        track_id: track._id,
        purpose: "lyrics_update",
        files: transferFiles,
        size_bytes: totalBytes,
        status: "uploading",
        expires_at: expiresAt,
        created_by: new Types.ObjectId(actorUserId),
        acknowledged_at: null,
      }]);

      res.status(201).json({
        track_id: String(track._id),
        transfer_id: String(transfer._id),
        expires_at: expiresAt.toISOString(),
      });
    }),
  );



  // POST /devices/:id/transfers
  // Creates the cloud track registry entry and a seven-day upload transfer.
  router.post(
    "/:id/transfers",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const actorUserId = String(req.auth!.user._id);
      const input = req.body ?? {};
      const track = input.track;
      const files = input.files;

      if (!track || typeof track !== "object" || Array.isArray(track)) {
        throw new AppError(400, "VALIDATION_FAILED", "track is required");
      }
      if (!Array.isArray(files) || files.length < 1 || files.length > 4) {
        throw new AppError(400, "VALIDATION_FAILED", "files must contain 1–4 file entries");
      }
      if (
        track.media_type !== "audio" && track.media_type !== "video"
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid media_type");
      }
      if (
        (track.media_type === "audio" && !["mp3", "wav"].includes(track.format)) ||
        (track.media_type === "video" && track.format !== "mp4")
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Format does not match media_type");
      }
      if (
        !Number.isInteger(track.size_bytes) ||
        track.size_bytes < 1 ||
        track.size_bytes > MAX_TRACK_BYTES ||
        !Number.isInteger(track.duration_ms) ||
        track.duration_ms < 0 ||
        !validHash(track.sha256)
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid track size, duration or SHA-256");
      }
      if (track.tab_local_id != null && !isUuid(track.tab_local_id)) {
        throw new AppError(400, "VALIDATION_FAILED", "tab_local_id must be a UUID");
      }

      const fileTotal = files.reduce((sum: number, file: any) => {
        if (
          !file ||
          typeof file.name !== "string" ||
          !Number.isInteger(file.size_bytes) ||
          file.size_bytes < 1 ||
          !validHash(file.sha256) ||
          !Number.isInteger(file.part_count) ||
          file.part_count < 1 ||
          file.part_count > 300
        ) {
          throw new AppError(400, "VALIDATION_FAILED", "Invalid transfer file descriptor");
        }
        return sum + file.size_bytes;
      }, 0);

      if (fileTotal > MAX_STAGED_BYTES) {
        throw new AppError(413, "INSUFFICIENT_STORAGE", "Transfer exceeds the 5 GiB staging limit");
      }

      const staged = await TransferModel.aggregate([
        { $match: { status: { $in: ["uploading", "ready"] }, expires_at: { $gt: new Date() } } },
        { $group: { _id: null, total: { $sum: "$size_bytes" } } },
      ]).exec();
      if ((staged[0]?.total ?? 0) + fileTotal > MAX_STAGED_BYTES) {
        throw new AppError(413, "INSUFFICIENT_STORAGE", "Cloud staging capacity is full");
      }

      const lyrics = track.lyrics ?? [];
      if (
        !Array.isArray(lyrics) ||
        lyrics.length > 3 ||
        lyrics.some((item: any) =>
          !item ||
          typeof item.lang !== "string" ||
          !/^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$/.test(item.lang) ||
          typeof item.filename !== "string" ||
          !validHash(item.sha256)
        )
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid lyrics metadata");
      }
      
      const mainFileName =
        track.media_type === "video" ? "video.mp4" : `audio.${track.format}`;

      const expectedNames = new Set([
        mainFileName,
        ...lyrics.map((item: { filename: string }) => item.filename),
      ]);

      const suppliedNames = files.map((file: { name: string }) => file.name);

      if (
        new Set(suppliedNames).size !== suppliedNames.length ||
        suppliedNames.length !== expectedNames.size ||
        suppliedNames.some((name: string) => !expectedNames.has(name))
      ) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "Transfer files must contain the main media file and exactly the declared lyrics files",
        );
      }

      const mainFile = files.find(
        (file: { name: string }) => file.name === mainFileName,
      );

      if (
        !mainFile ||
        mainFile.size_bytes !== track.size_bytes ||
        mainFile.sha256.toLowerCase() !== track.sha256.toLowerCase()
      ) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "Main media file size or SHA-256 does not match track metadata",
        );
      }

      if (track.media_type === "video" && lyrics.length > 0) {
        throw new AppError(
          400,
          "VALIDATION_FAILED",
          "Video tracks cannot contain lyrics",
        );
      }

      for (const lyric of lyrics) {
        const lyricFile = files.find(
          (file: { name: string }) => file.name === lyric.filename,
        );

        if (
          !lyricFile ||
          lyricFile.sha256.toLowerCase() !== lyric.sha256.toLowerCase()
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "Lyrics file SHA-256 does not match track metadata",
            { file: lyric.filename },
          );
        }
      }

      const session = await mongoose.startSession();
      let trackDoc!: Awaited<ReturnType<typeof TrackModel.create>>[number];
      let transfer!: Awaited<ReturnType<typeof TransferModel.create>>[number];

      try {
        await session.withTransaction(async () => {
          const [createdTrack] = await TrackModel.create(
            [{
              device_id: new Types.ObjectId(deviceId),
              tab_local_id: track.tab_local_id ?? null,
              media_type: track.media_type,
              title: cleanTitle(track.title),
              voice_aliases: Array.isArray(track.voice_aliases)
                ? track.voice_aliases
                : [],
              format: track.format,
              size_bytes: track.size_bytes,
              duration_ms: track.duration_ms,
              sha256: track.sha256.toLowerCase(),
              lyrics,
              state: "pending_transfer",
              revision: 1,
              created_by: new Types.ObjectId(actorUserId),
              deleted_at: null,
            }],
            { session },
          );

          const [createdTransfer] = await TransferModel.create(
            [{
              device_id: new Types.ObjectId(deviceId),
              track_id: createdTrack._id,
              files: files.map((file: any) => ({
                name: file.name,
                size_bytes: file.size_bytes,
                sha256: file.sha256.toLowerCase(),
                part_count: file.part_count,
                parts: [],
              })),
              size_bytes: fileTotal,
              status: "uploading",
              expires_at: new Date(Date.now() + TRANSFER_TTL_MS),
              created_by: new Types.ObjectId(actorUserId),
              acknowledged_at: null,
            }],
            { session },
          );

          await writeWebSyncOp(
            deviceId,
            actorUserId,
            "track.create",
            String(createdTrack._id),
            {
              tab_local_id: createdTrack.tab_local_id,
              media_type: createdTrack.media_type,
              title: createdTrack.title,
              voice_aliases: createdTrack.voice_aliases,
              format: createdTrack.format,
              size_bytes: createdTrack.size_bytes,
              duration_ms: createdTrack.duration_ms,
              sha256: createdTrack.sha256,
              lyrics: lyrics.map(({ lang, filename, sha256 }) => ({
                lang,
                filename,
                sha256,
              })),
              state: createdTrack.state,
              revision: createdTrack.revision,
              transfer_id: String(createdTransfer._id),
            },
            session,
          );

          trackDoc = createdTrack;
          transfer = createdTransfer;
        });
      } finally {
        await session.endSession();
      }
      res.status(201).json({
        track_id: String(trackDoc._id),
        transfer_id: String(transfer._id),
        expires_at: transfer.expires_at.toISOString(),
      });
    }),
  );

  // POST /devices/:id/transfers/:tid/parts
  // Issues one Cloudinary upload signature per declared part.
  router.post(
    "/:id/transfers/:tid/parts",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const transferId = String(req.params.tid);
      assertObjectId(transferId, "tid");

      const transfer = await TransferModel.findOne({
        _id: transferId,
        device_id: deviceId,
        status: "uploading",
        expires_at: { $gt: new Date() },
      }).exec();
      if (!transfer) throw new AppError(404, "NOT_FOUND", "Active transfer not found");

      const parts = req.body?.parts;
      if (!Array.isArray(parts) || parts.length < 1 || parts.length > 300) {
        throw new AppError(400, "VALIDATION_FAILED", "parts must contain 1–300 entries");
      }

      const output = [];
      for (const part of parts) {
        if (
          !part ||
          typeof part.file_name !== "string" ||
          !Number.isInteger(part.n) ||
          part.n < 0 ||
          !Number.isInteger(part.size_bytes) ||
          part.size_bytes < 1 ||
          part.size_bytes > MAX_PART_BYTES ||
          !validHash(part.sha256)
        ) {
          throw new AppError(400, "VALIDATION_FAILED", "Invalid part descriptor");
        }

        const file = transfer.files.find((entry) => entry.name === part.file_name);
        if (!file || part.n >= file.part_count) {
          throw new AppError(400, "VALIDATION_FAILED", "Unknown file or part number");
        }

        if (
          transfer.purpose === "lyrics_update" &&
          (
            file.part_count !== 1 ||
            part.n !== 0 ||
            part.size_bytes !== file.size_bytes ||
            part.sha256.toLowerCase() !== file.sha256.toLowerCase()
          )
        ) {
          throw new AppError(
            400,
            "VALIDATION_FAILED",
            "Lyrics uploads must match their declared single-part file metadata",
          );
        }

        const extension = file.name
          .slice(file.name.lastIndexOf(".") + 1)
          .toLowerCase();

        const publicId = [
          "smart-chanting",
          deviceId,
          transferId,
          `${encodeURIComponent(file.name)}_${part.n}.bin.${extension}`,
        ].join("/");

        const signature = createRawUploadSignature(config, publicId);
        const existing = file.parts.find((entry) => entry.n === part.n);
        const storedPart = {
          n: part.n,
          public_id: publicId,
          size_bytes: part.size_bytes,
          sha256: part.sha256.toLowerCase(),
        };

        if (existing) {
          if (
            existing.public_id !== publicId ||
            existing.size_bytes !== storedPart.size_bytes ||
            existing.sha256 !== storedPart.sha256
          ) {
            throw new AppError(409, "VALIDATION_FAILED", "Part was already registered with different metadata");
          }
        } else {
          file.parts.push(storedPart);
        }

        output.push({
          file_name: file.name,
          n: part.n,
          ...signature,
        });
      }

      await transfer.save();

      res.json({ uploads: output });
    }),
  );

  // POST /devices/:id/transfers/:tid/complete
  router.post(
    "/:id/transfers/:tid/complete",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id);
      const transferId = String(req.params.tid);
      assertObjectId(transferId, "tid");

      const transfer = await TransferModel.findOne({
        _id: transferId,
        device_id: deviceId,
        status: "uploading",
        expires_at: { $gt: new Date() },
      }).exec();
      if (!transfer) throw new AppError(404, "NOT_FOUND", "Active transfer not found");

        const assetsToVerify: Array<{
          publicId: string;
          expectedBytes: number;
        }> = [];

        for (const file of transfer.files) {
          const ordered = [...file.parts].sort((a, b) => a.n - b.n);

          if (
            ordered.length !== file.part_count ||
            ordered.some((part, index) => part.n !== index) ||
            ordered.reduce((sum, part) => sum + part.size_bytes, 0) !== file.size_bytes
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "Transfer parts are incomplete or have an incorrect total size",
              { file: file.name },
            );
          }

          for (const part of ordered) {
            assetsToVerify.push({
              publicId: part.public_id,
              expectedBytes: part.size_bytes,
            });
          }
        }

        await verifyRawAssets(config, assetsToVerify);

      const session = await mongoose.startSession();

      try {
        await session.withTransaction(async () => {
          const current = await TransferModel.findOne({
            _id: transferId,
            device_id: deviceId,
            status: "uploading",
          }).session(session).exec();

          if (!current) {
            throw new AppError(409, "VALIDATION_FAILED", "Transfer state changed during completion");
          }

          current.status = "ready";
          await current.save({ session });

          await writeWebSyncOp(
            deviceId,
            String(req.auth!.user._id),
            "transfer.ready",
            transferId,
            {
              transfer_id: transferId,
              track_id: String(current.track_id),
              purpose: current.purpose,
            },
            session,
          );
        });
      } finally {
        await session.endSession();
      }

      res.json({
        transfer_id: transferId,
        status: "ready",
        part_count: transfer.files.reduce((sum, file) => sum + file.parts.length, 0),
      });
    }),
  );

  // DELETE /devices/:id/transfers/:tid
  router.delete(
    "/:id/transfers/:tid",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const transfer = await TransferModel.findOne({
        _id: req.params.tid,
        device_id: req.params.id,
        status: { $in: ["uploading", "ready"] },
        $or: [
          { purpose: { $ne: "lyrics_update" } },
          {
            purpose: "lyrics_update",
            lyrics_applied_at: null,
          },
        ],
        $nor: [
          {
            purpose: "lyrics_update",
            lyrics_applied_at: { $ne: null },
          },
        ],
      }).exec();
      if (!transfer) throw new AppError(404, "NOT_FOUND", "Transfer not found");

      const ids = transfer.files.flatMap((file) => file.parts.map((part) => part.public_id));
      await deleteRawAssets(config, ids);
      transfer.status = "aborted";
      await transfer.save();

      res.json({ transfer_id: String(transfer._id), status: "aborted" });
    }),
  );

  return router;
}