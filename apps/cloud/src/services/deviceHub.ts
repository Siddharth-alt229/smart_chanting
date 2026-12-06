// apps/cloud/src/services/deviceHub.ts

async function notifyHub(
  namespace: DeviceHubNamespace,
  deviceId: string,
  body: Record<string, unknown>,
): Promise<void> {
  try {
    const response = await getStub(namespace, deviceId).fetch(
      "https://device-hub.internal/revoke",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(body),
      },
    );

    if (!response.ok) {
      console.error(
        `[DeviceHub] Notification failed: ${response.status}`,
        { deviceId },
      );
    }
  } catch (error) {
    console.error("[DeviceHub] Notification request failed", {
      deviceId,
      error: error instanceof Error ? error.message : "Unknown error",
    });
  }
}

export type DeviceHubNamespace = DurableObjectNamespace;

function getStub(namespace: DeviceHubNamespace, deviceId: string) {
  return namespace.get(namespace.idFromName(deviceId));
}

export interface HubPlaybackStatus {
  state: "playing" | "paused";
  trackId: string;
  trackTitle: string;
  isAlbum: boolean;
  albumId: string | null;
  albumName: string | null;
  loop: boolean;
  autoplay: boolean;
  positionMs: number;
  durationMs: number;
}

export interface HubStatus {
  online: boolean;
  player: "none" | "external" | "sanctum";
  playback: HubPlaybackStatus | null;
  volume: number | null;
  volumeStep: number | null;
  volumeSteps: number | null;
  reportedAt: string | null;
}

export async function getHubStatus(
  namespace: DeviceHubNamespace,
  deviceId: string,
  sessionId: string,
): Promise<HubStatus> {
  const url = new URL("https://device-hub.internal/status");
  url.searchParams.set("sessionId", sessionId);

  const response = await getStub(namespace, deviceId).fetch(
    new Request(url),
  );

  if (!response.ok) {
    throw new Error(`DeviceHub status request failed: ${response.status}`);
  }

  return response.json() as Promise<HubStatus>;
}

export async function sendHubCommand(
  namespace: DeviceHubNamespace,
  deviceId: string,
  body: {
    sessionId: string;
    commandId: string;
    type:
      | "setVolume"
      | "adjustVolume"
      | "playTrack"
      | "playAlbum"
      | "setLoop"
      | "setAutoplay"
      | "play"
      | "pause"
      | "seekBy"
      | "skipPrevious"
      | "skipNext";
    args: Record<string, unknown>;
  },
): Promise<Response> {
  return getStub(namespace, deviceId).fetch(
    new Request("https://device-hub.internal/command", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(body),
    }),
  );
}

export async function revokeHubSession(
  namespace: DeviceHubNamespace,
  deviceId: string,
  sessionId: string,
): Promise<void> {
  await notifyHub(namespace, deviceId, { sessionId });
}

export async function lockHubDevice(
  namespace: DeviceHubNamespace,
  deviceId: string,
): Promise<void> {
  await notifyHub(namespace, deviceId, { noLiveSession: true });
}

export async function deleteHubDevice(
  namespace: DeviceHubNamespace,
  deviceId: string,
): Promise<void> {
  await notifyHub(namespace, deviceId, { deviceDeleted: true });
}