// apps/cloud/src/objects/DeviceHub.ts
import { DurableObject } from "cloudflare:workers";
import type { Env } from "../config/env.ts";

interface ConnectionAttachment {
  deviceId: string;
  sessionId: string;
  helloReceived: boolean;
  appVersion?: string;
}

interface TabStatusMessage {
  kind: "status";
  volume: number;
  volumeStep: number;
  volumeSteps: number;
  reportedAt: string;
}

interface StoredTabStatus extends TabStatusMessage {
  receivedAt: string;
}

interface TabAckMessage {
  kind: "ack";
  commandId: string;
  seq: number;
  ok: boolean;
  volume: number;
  reason?: string;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isIntegerInRange(
  value: unknown,
  min: number,
  max: number,
): value is number {
  return Number.isInteger(value) && (value as number) >= min && (value as number) <= max;
}

function parseStatus(value: Record<string, unknown>): TabStatusMessage | null {
  if (
    value.kind !== "status" ||
    !isIntegerInRange(value.volume, 0, 100) ||
    !isIntegerInRange(value.volumeStep, 0, 100) ||
    !isIntegerInRange(value.volumeSteps, 1, 100) ||
    typeof value.reportedAt !== "string" ||
    !Number.isFinite(Date.parse(value.reportedAt))
  ) {
    return null;
  }

  return {
    kind: "status",
    volume: value.volume,
    volumeStep: value.volumeStep,
    volumeSteps: value.volumeSteps,
    reportedAt: value.reportedAt,
  };
}

function parseAck(value: Record<string, unknown>): TabAckMessage | null {
  if (
    value.kind !== "ack" ||
    typeof value.commandId !== "string" ||
    value.commandId.length < 1 ||
    value.commandId.length > 100 ||
    !isIntegerInRange(value.seq, 1, Number.MAX_SAFE_INTEGER) ||
    typeof value.ok !== "boolean" ||
    !isIntegerInRange(value.volume, 0, 100)
  ) {
    return null;
  }

  if (
    value.ok === false &&
    (typeof value.reason !== "string" ||
      value.reason.length < 1 ||
      value.reason.length > 100)
  ) {
    return null;
  }

  return {
    kind: "ack",
    commandId: value.commandId,
    seq: value.seq,
    ok: value.ok,
    volume: value.volume,
    ...(typeof value.reason === "string" ? { reason: value.reason } : {}),
  };
}

export class DeviceHub extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);

    // The tab sends the plain-text application heartbeat "ping".
    // Cloudflare responds without waking the hibernating Durable Object.
    this.ctx.setWebSocketAutoResponse(
      new WebSocketRequestResponsePair("ping", "pong"),
    );
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    if (url.pathname !== "/connect" || request.method !== "GET") {
      return new Response("Not Found", { status: 404 });
    }

    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    // These headers are created by ApiObject after authenticating the JWT
    // and checking the live database session. They are never copied from
    // the original client request.
    const deviceId = request.headers.get("x-hub-device-id");
    const sessionId = request.headers.get("x-hub-session-id");

    if (
      !deviceId ||
      !/^[a-f\d]{24}$/i.test(deviceId) ||
      !sessionId ||
      !/^[a-f\d]{24}$/i.test(sessionId)
    ) {
      return new Response("Invalid internal connection metadata", {
        status: 400,
      });
    }

    // This Durable Object represents exactly one device. Replace any
    // previously accepted tab socket before accepting the new one.
    for (const existing of this.ctx.getWebSockets()) {
      try {
        existing.close(4409, "Replaced by newer connection");
      } catch {
        // A socket already closing does not prevent the replacement.
      }
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    this.ctx.acceptWebSocket(server);

    const attachment: ConnectionAttachment = {
      deviceId,
      sessionId,
      helloReceived: false,
    };
    server.serializeAttachment(attachment);

    await this.ctx.storage.put("connection", {
      deviceId,
      sessionId,
      connectedAt: new Date().toISOString(),
    });

    return new Response(null, {
      status: 101,
      webSocket: client,
    });
  }

  async nextSequence(): Promise<number> {
    const current =
      (await this.ctx.storage.get<number>("sequence")) ?? 0;
    const next = current + 1;

    await this.ctx.storage.put("sequence", next);
    return next;
  }

  async webSocketMessage(
    ws: WebSocket,
    message: string | ArrayBuffer,
  ): Promise<void> {
    if (message === "ping") {
      // Normally handled by the configured auto-response. Keep this guard
      // so a runtime-delivered heartbeat is not treated as a protocol error.
      return;
    }

    if (typeof message !== "string" || message.length > 16_384) {
      this.closeProtocolError(ws);
      return;
    }

    let parsed: unknown;
    try {
      parsed = JSON.parse(message);
    } catch {
      this.closeProtocolError(ws);
      return;
    }

    if (!isRecord(parsed)) {
      this.closeProtocolError(ws);
      return;
    }

    const attachment =
      ws.deserializeAttachment() as ConnectionAttachment | null;

    if (!attachment) {
      this.closeProtocolError(ws);
      return;
    }

    if (!attachment.helloReceived) {
      if (
        parsed.kind !== "hello" ||
        parsed.protocol !== 1 ||
        typeof parsed.appVersion !== "string" ||
        parsed.appVersion.trim().length === 0 ||
        parsed.appVersion.length > 80
      ) {
        this.closeProtocolError(ws);
        return;
      }

      attachment.helloReceived = true;
      attachment.appVersion = parsed.appVersion;
      ws.serializeAttachment(attachment);

      await this.ctx.storage.put("connection", {
        deviceId: attachment.deviceId,
        sessionId: attachment.sessionId,
        connectedAt: new Date().toISOString(),
        appVersion: parsed.appVersion,
        helloReceived: true,
      });
      return;
    }

    if (parsed.kind === "status") {
      const status = parseStatus(parsed);
      if (!status) {
        this.closeProtocolError(ws);
        return;
      }

      // receivedAt is the cloud's receipt time. reportedAt is retained
      // separately as the timestamp supplied by the tablet.
      const stored: StoredTabStatus = {
        ...status,
        receivedAt: new Date().toISOString(),
      };

      await this.ctx.storage.put("lastStatus", stored);
      return;
    }

    if (parsed.kind === "ack") {
      const ack = parseAck(parsed);
      if (!ack) {
        this.closeProtocolError(ws);
        return;
      }

      await this.ctx.storage.put("lastAck", {
        ...ack,
        receivedAt: new Date().toISOString(),
      });
      return;
    }

    this.closeProtocolError(ws);
  }

  async webSocketClose(
    ws: WebSocket,
    _code: number,
    _reason: string,
    _wasClean: boolean,
  ): Promise<void> {
    const attachment =
      ws.deserializeAttachment() as ConnectionAttachment | null;

    if (!attachment) return;

    const current = await this.ctx.storage.get<{
      sessionId: string;
    }>("connection");

    // An old socket closing after a replacement must not clear the new
    // connection's state.
    if (current?.sessionId === attachment.sessionId) {
      await this.ctx.storage.delete("connection");
    }
  }

  webSocketError(ws: WebSocket): void {
    try {
      ws.close(1011, "WebSocket error");
    } catch {
      // The socket may already be closed.
    }
  }

  private closeProtocolError(ws: WebSocket): void {
    try {
      ws.close(4400, "Protocol error");
    } catch {
      // Ignore an already-closed socket.
    }
  }
}