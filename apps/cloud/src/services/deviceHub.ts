
// apps/cloud/src/services/deviceHub.ts

async function notifyHub(
  namespace: DeviceHubNamespace,
  deviceId: string,
  path: string,
): Promise<void> {
  try {
    const response = await getStub(namespace, deviceId).fetch(
      `https://device-hub.internal${path}`,
      { method: "POST" },
    );

    if (!response.ok) {
      console.error(
        `[DeviceHub] Notification failed: ${response.status}`,
        { deviceId, path },
      );
    }
  } catch (error) {
    console.error(
      "[DeviceHub] Notification request failed",
      {
        deviceId,
        path,
        error: error instanceof Error ? error.message : "Unknown error",
      },
    );
  }
}

export type DeviceHubNamespace = DurableObjectNamespace;

function getStub(namespace: DeviceHubNamespace, deviceId: string) {
  return namespace.get(namespace.idFromName(deviceId));
}

export async function getHubStatus(
  namespace: DeviceHubNamespace,
  deviceId: string,
  sessionId: string,
): Promise<{
  online: boolean;
  volume: number | null;
  volumeSteps: number | null;
  reportedAt: string | null;
}> {
  const url = new URL("https://device-hub.internal/status");
  url.searchParams.set("sessionId", sessionId);

  const response = await getStub(namespace, deviceId).fetch(
    new Request(url),
  );

  if (!response.ok) {
    throw new Error(`DeviceHub status request failed: ${response.status}`);
  }

  return response.json();
}

export async function sendHubCommand(
  namespace: DeviceHubNamespace,
  deviceId: string,
  body: {
    sessionId: string;
    commandId: string;
    type: "setVolume" | "adjustVolume";
    args: { level: number } | { delta: number };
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
  await notifyHub(
    namespace,
    deviceId,
    `/revoke?sessionId=${encodeURIComponent(sessionId)}`,
  );
}

export async function deleteHubDevice(
  namespace: DeviceHubNamespace,
  deviceId: string,
): Promise<void> {
  await notifyHub(
    namespace,
    deviceId,
    "/revoke?deviceDeleted=true",
  );
}