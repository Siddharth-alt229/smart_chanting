import { Types } from "mongoose";
import { DeviceModel } from "../../models/Device.ts";
import { SessionModel } from "../../models/Session.ts";
import {
  sendHubCommand,
  type DeviceHubNamespace,
} from "../deviceHub.ts";
import { TrackModel } from "../../models/Track.ts";
import { AlbumModel } from "../../models/Album.ts";

type PlaybackCommand =
  | "playTrack"
  | "playAlbum"
  | "setLoop"
  | "setAutoplay"
  | "pause"
  | "play"
  | "skipNext"
  | "skipPrevious"
  | "seekBy"
  | "adjustVolume";

export interface FulfillmentResult {
  ok: boolean;
  reason?: string;
  message: string;
}

async function execute(
  hub: DeviceHubNamespace,
  deviceId: string,
  sessionId: string,
  type: PlaybackCommand,
  args: Record<string, unknown> = {},
): Promise<FulfillmentResult> {
  const response = await sendHubCommand(hub, deviceId, {
    sessionId,
    commandId: crypto.randomUUID(),
    type,
    args,
  });

  const body = await response.json().catch(() => null) as
    | { error?: { code?: string; message?: string } }
    | null;

  if (!response.ok) {
    const reason = body?.error?.code ?? "COMMAND_FAILED";

    return {
      ok: false,
      reason,
      message: body?.error?.message ?? "The tablet could not complete that command.",
    };
  }

  return { ok: true, message: "Command completed." };
}

async function authorizeDevice(
  deviceId: string,
  userId: string,
): Promise<{ sessionId: string } | FulfillmentResult> {
  if (!Types.ObjectId.isValid(deviceId)) {
    return {
      ok: false,
      reason: "INVALID_DEVICE",
      message: "That SmartChant device is invalid.",
    };
  }

  const device = await DeviceModel.findOne({
    _id: new Types.ObjectId(deviceId),
    deleted_at: null,
  }).exec();

  if (!device) {
    return {
      ok: false,
      reason: "DEVICE_NOT_FOUND",
      message: "That SmartChant device could not be found.",
    };
  }

  const member = device.users.find(
    entry => String(entry.user_id) === userId,
  );

  if (!member) {
    return {
      ok: false,
      reason: "NOT_A_MEMBER",
      message: "You do not have access to that SmartChant device.",
    };
  }

  const session = await SessionModel.findOne({
    device_id: device._id,
    client: "tab",
    revoked_at: null,
    expires_at: { $gt: new Date() },
  }).exec();

  if (!session) {
    return {
      ok: false,
      reason: "DEVICE_OFFLINE",
      message: "That SmartChant tablet is offline or logged out.",
    };
  }

  return { sessionId: String(session._id) };
}

export async function startTrack(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
  trackId: string,
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  const track = await TrackModel.findOne({
    _id: trackId,
    device_id: new Types.ObjectId(deviceId),
    deleted_at: null,
    state: "available",
    media_type: "audio",
  }).select("_id").lean().exec();

  if (!track) {
    return {
      ok: false,
      reason: "TRACK_UNAVAILABLE",
      message: "That track is not available on this device.",
    };
  }

  const played = await execute(
    hub, deviceId, auth.sessionId, "playTrack", { trackId },
  );

  if (!played.ok) return played;

  const looped = await execute(
    hub, deviceId, auth.sessionId, "setLoop", { enabled: true },
  );

  if (!looped.ok) {
    return {
      ...looped,
      message: "The track started, but repeat mode could not be enabled.",
    };
  }

  return {
    ok: true,
    message: "The track is playing on repeat.",
  };
}

export async function startAlbum(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
  albumId: string,
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  const album = await AlbumModel.findOne({
    _id: albumId,
    device_id: new Types.ObjectId(deviceId),
    deleted_at: null,
    media_type: "audio",
  }).select("_id").lean().exec();

  if (!album) {
    return {
      ok: false,
      reason: "ALBUM_UNAVAILABLE",
      message: "That album is not available on this device.",
    };
  }

  const played = await execute(
    hub, deviceId, auth.sessionId, "playAlbum", { albumId },
  );

  if (!played.ok) return played;

  const looped = await execute(
    hub, deviceId, auth.sessionId, "setLoop", { enabled: true },
  );

  if (!looped.ok) {
    return {
      ...looped,
      message: "The album started, but repeat mode could not be enabled.",
    };
  }

  const autoplay = await execute(
    hub, deviceId, auth.sessionId, "setAutoplay", { enabled: true },
  );

  if (!autoplay.ok) {
    return {
      ...autoplay,
      message: "The album started, but autoplay could not be enabled.",
    };
  }

  return {
    ok: true,
    message: "The album is playing on repeat with autoplay enabled.",
  };
}

export async function pausePlayback(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  return execute(hub, deviceId, auth.sessionId, "pause");
}

export async function resumePlayback(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  return execute(hub, deviceId, auth.sessionId, "play");
}

export async function skipAlbumTrack(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
  direction: "next" | "previous",
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  return execute(
    hub,
    deviceId,
    auth.sessionId,
    direction === "next" ? "skipNext" : "skipPrevious",
  );
}

export async function seekPlayback(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
  direction: "forward" | "backward",
  seconds = 10,
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  const amount = Math.max(1, Math.min(3600, Math.floor(seconds)));

  return execute(
    hub,
    deviceId,
    auth.sessionId,
    "seekBy",
    { seconds: direction === "forward" ? amount : -amount },
  );
}

export async function adjustPlaybackVolume(
  hub: DeviceHubNamespace,
  userId: string,
  deviceId: string,
  direction: "increase" | "decrease",
  amount = 5,
): Promise<FulfillmentResult> {
  const auth = await authorizeDevice(deviceId, userId);
  if ("ok" in auth) return auth;

  const boundedAmount = Math.max(1, Math.min(100, Math.floor(amount)));

  return execute(
    hub,
    deviceId,
    auth.sessionId,
    "adjustVolume",
    { delta: direction === "increase" ? boundedAmount : -boundedAmount },
  );
}
