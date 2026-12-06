
import { Router } from "express";
import { Types } from "mongoose";
import type { AppConfig } from "../config/env.ts";
import type { RequestHandler } from "express";
import { asyncHandler, AppError } from "../middleware/errors.ts";
import { createPlaybackAuth } from "../middleware/playbackAuth.ts";
import { loadLiveDeviceAndMembership } from "../middleware/requireRole.ts";
import { SessionModel } from "../models/Session.ts";
import {
  getHubStatus,
  lockHubDevice,
  sendHubCommand,
  type DeviceHubNamespace,
} from "../services/deviceHub.ts";

function isUuid(value: unknown): value is string {
  return typeof value === "string" &&
    /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

export function createPlaybackRouter(
  config: AppConfig,
  hub: DeviceHubNamespace,
  authenticate: RequestHandler,
): Router {
  const router = Router();

  router.get(
    "/:id/status",
    createPlaybackAuth(config, "status:read", authenticate),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id).toLowerCase();

      if (!req.serviceAuth) {
        await loadLiveDeviceAndMembership(
          deviceId,
          String(req.auth!.user._id),
        );
      }

      const now = new Date();
      const tabSession = await SessionModel.findOne({
        device_id: new Types.ObjectId(deviceId),
        client: "tab",
        revoked_at: null,
        expires_at: { $gt: now },
      }).exec();

      if (!tabSession) {
        await lockHubDevice(hub, deviceId);
        res.json({
          online: false,
          locked: true,
          player: "none",
          playback: null,
          volume: null,
          volumeStep: null,
          volumeSteps: null,
          reportedAt: null,
        });
        return;
      }

      const status = await getHubStatus(
        hub,
        deviceId,
        String(tabSession._id),
      );

      res.json({
        online: status.online,
        locked: false,
        player: status.player,
        playback: status.playback,
        volume: status.volume,
        volumeStep: status.volumeStep,
        volumeSteps: status.volumeSteps,
        reportedAt: status.reportedAt,
      });
    }),
  );

  router.post(
    "/:id/commands",
    createPlaybackAuth(config, "playback:control", authenticate),
    asyncHandler(async (req, res) => {
      const deviceId = String(req.params.id).toLowerCase();

      if (!req.serviceAuth) {
        await loadLiveDeviceAndMembership(
          deviceId,
          String(req.auth!.user._id),
        );
      }

      const { commandId, type, args } = req.body ?? {};

      if (!isUuid(commandId) || !args || typeof args !== "object" || Array.isArray(args)) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid command request");
      }

      const validEmptyArgs = Object.keys(args).length === 0;

      switch (type) {
        case "setVolume":
          if (
            !Number.isInteger(args.level) ||
            args.level < 0 ||
            args.level > 100
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "level must be an integer from 0 to 100",
            );
          }
          break;

        case "adjustVolume":
          if (
            !Number.isInteger(args.delta) ||
            args.delta < -100 ||
            args.delta > 100 ||
            args.delta === 0
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "delta must be a non-zero integer from -100 to 100",
            );
          }
          break;

        case "playTrack":
          if (
            typeof args.trackId !== "string" ||
            args.trackId.length < 1 ||
            args.trackId.length > 128
          ) {
            throw new AppError(400, "VALIDATION_FAILED", "Invalid trackId");
          }
          break;

        case "playAlbum":
          if (
            typeof args.albumId !== "string" ||
            args.albumId.length < 1 ||
            args.albumId.length > 128
          ) {
            throw new AppError(400, "VALIDATION_FAILED", "Invalid albumId");
          }
          break;

        case "setLoop":
        case "setAutoplay":
          if (
            typeof args.enabled !== "boolean" ||
            Object.keys(args).length !== 1
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "enabled must be a boolean",
            );
          }
          break;

        case "seekBy":
          if (
            typeof args.seconds !== "number" ||
            !Number.isFinite(args.seconds) ||
            args.seconds === 0 ||
            Math.abs(args.seconds) > 3600
          ) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "seconds must be a non-zero number between -3600 and 3600",
            );
          }
          break;

        case "play":
        case "pause":
        case "skipPrevious":
        case "skipNext":
          if (!validEmptyArgs) {
            throw new AppError(
              400,
              "VALIDATION_FAILED",
              "This command does not accept arguments",
            );
          }
          break;

        default:
          throw new AppError(
            422,
            "NOT_APPLICABLE",
            "Unsupported command type",
            { reason: "UNSUPPORTED_COMMAND" },
          );
      }

      const tabSession = await SessionModel.findOne({
        device_id: new Types.ObjectId(deviceId),
        client: "tab",
        revoked_at: null,
        expires_at: { $gt: new Date() },
      }).exec();

      if (!tabSession) {
        await lockHubDevice(hub, deviceId);
        throw new AppError(423, "DEVICE_LOCKED", "Tablet is logged out");
      }

      const result = await sendHubCommand(hub, deviceId, {
        sessionId: String(tabSession._id),
        commandId,
        type,
        args,
      });

      const payload = await result.json().catch(() => ({
        error: {
          code: "INTERNAL_ERROR",
          message: "Device hub returned an invalid response",
          details: {},
        },
      })) as Record<string, unknown>;

      res.status(result.status).json(payload);
    }),
  );

  return router;
}
