
// apps/cloud/src/objects/DeviceHub.ts
import { DurableObject } from "cloudflare:workers";
import type { Env } from "../config/env.ts";

interface ConnectionAttachment {
  deviceId: string;
  sessionId: string;
  connectionId: string;
  helloReceived: boolean;
  appVersion?: string;
  lastMessageAt: number;
}

interface ConnectionRecord {
  deviceId: string;
  sessionId: string;
  connectionId: string;
  connectedAt: string;
  helloReceived: boolean;
}

interface SanctumPlaybackStatus {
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

interface TabStatusMessage {
  kind: "status";
  player: "none" | "external" | "sanctum";
  playback: SanctumPlaybackStatus | null;
  volume: number;
  volumeStep: number;
  volumeSteps: number;
  reportedAt: string;
}

interface StoredTabStatus extends TabStatusMessage {
  receivedAt: string;
}

interface TabStatusMessage {
  kind: "status";
  player: "none" | "external" | "sanctum";
  playback: SanctumPlaybackStatus | null;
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

interface PendingCommand {
  seq: number;
  sessionId: string;
  resolve: (response: Response) => void;
}

function json(
  status: number,
  body: Record<string, unknown>,
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isIntegerInRange(
  value: unknown,
  min: number,
  max: number,
): value is number {
  return Number.isInteger(value) &&
    (value as number) >= min &&
    (value as number) <= max;
}

function parseStatus(
  value: Record<string, unknown>,
): TabStatusMessage | null {
  if (
    value.kind !== "status" ||
    !["none", "external", "sanctum"].includes(String(value.player)) ||
    !isIntegerInRange(value.volume, 0, 100) ||
    !isIntegerInRange(value.volumeStep, 0, 100) ||
    !isIntegerInRange(value.volumeSteps, 1, 100) ||
    typeof value.reportedAt !== "string" ||
    !Number.isFinite(Date.parse(value.reportedAt))
  ) {
    return null;
  }

  let playback: SanctumPlaybackStatus | null = null;

  if (value.player === "sanctum") {
    if (!isRecord(value.playback)) return null;

    const p = value.playback;

    if (
      (p.state !== "playing" && p.state !== "paused") ||
      typeof p.trackId !== "string" ||
      p.trackId.length < 1 ||
      p.trackId.length > 128 ||
      typeof p.trackTitle !== "string" ||
      p.trackTitle.length > 200 ||
      typeof p.isAlbum !== "boolean" ||
      typeof p.loop !== "boolean" ||
      typeof p.autoplay !== "boolean" ||
      !isIntegerInRange(p.positionMs, 0, Number.MAX_SAFE_INTEGER) ||
      !isIntegerInRange(p.durationMs, 0, Number.MAX_SAFE_INTEGER)
    ) {
      return null;
    }

    if (p.isAlbum) {
      if (
        typeof p.albumId !== "string" ||
        p.albumId.length < 1 ||
        p.albumId.length > 128 ||
        typeof p.albumName !== "string" ||
        p.albumName.length > 200
      ) {
        return null;
      }
    } else if (
      p.albumId !== null ||
      p.albumName !== null ||
      p.autoplay !== false
    ) {
      return null;
    }

    playback = {
      state: p.state,
      trackId: p.trackId,
      trackTitle: p.trackTitle,
      isAlbum: p.isAlbum,
      albumId: p.isAlbum ? p.albumId as string : null,
      albumName: p.isAlbum ? p.albumName as string : null,
      loop: p.loop,
      autoplay: p.autoplay,
      positionMs: p.positionMs as number,
      durationMs: p.durationMs as number,
    };
  } else if (value.playback !== null) {
    return null;
  }

  return {
    kind: "status",
    player: value.player as TabStatusMessage["player"],
    playback,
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
  private readonly pending = new Map<string, PendingCommand>();
  private readonly reservingCommandIds = new Set<string>();

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);

    // The tab sends plain-text "ping"; Cloudflare answers without waking
    // this Durable Object.
    this.ctx.setWebSocketAutoResponse(
      new WebSocketRequestResponsePair("ping", "pong"),
    );
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    if (url.pathname === "/connect" && request.method === "GET") {
      return this.connect(request);
    }

    if (url.pathname === "/status" && request.method === "GET") {
      const sessionId = url.searchParams.get("sessionId") ?? "";
      if (!/^[a-f\d]{24}$/i.test(sessionId)) {
        return json(400, { error: "INVALID_SESSION_ID" });
      }
      return this.readStatus(sessionId);
    }

    if (url.pathname === "/command" && request.method === "POST") {
      return this.executeCommand(request);
    }

    if (url.pathname === "/revoke" && request.method === "POST") {
      return this.revoke(request);
    }

    return new Response("Not Found", { status: 404 });
  }

  private async connect(request: Request): Promise<Response> {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    const deviceId = request.headers.get("x-hub-device-id") ?? "";
    const sessionId = request.headers.get("x-hub-session-id") ?? "";

    if (
      !/^[a-f\d]{24}$/i.test(deviceId) ||
      !/^[a-f\d]{24}$/i.test(sessionId)
    ) {
      return new Response("Invalid internal connection metadata", {
        status: 400,
      });
    }

    // A new authenticated tab connection supersedes every old socket.
    for (const existing of this.ctx.getWebSockets()) {
      try {
        existing.close(4409, "Replaced by newer connection");
      } catch {
        // Ignore sockets already closing.
      }
    }

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    const connectionId = crypto.randomUUID();

    const attachment: ConnectionAttachment = {
      deviceId,
      sessionId,
      connectionId,
      helloReceived: false,
      lastMessageAt: Date.now(),
    };

    server.serializeAttachment(attachment);
    this.ctx.acceptWebSocket(server);

    const record: ConnectionRecord = {
      deviceId,
      sessionId,
      connectionId,
      connectedAt: new Date().toISOString(),
      helloReceived: false,
    };

    await this.ctx.storage.put("connection", record);

    return new Response(null, {
      status: 101,
      webSocket: client,
    });
  }

  private async readStatus(sessionId: string): Promise<Response> {
    const connection = await this.ctx.storage.get<ConnectionRecord>("connection");

    if (connection && connection.sessionId !== sessionId) {
      this.closeConnection(connection.connectionId, 4401, "Session is no longer current");
    }

    const lastStatus =
      await this.ctx.storage.get<StoredTabStatus>("lastStatus");

    const socket = connection?.sessionId === sessionId
      ? this.findSocket(connection.connectionId)
      : null;

    const online = Boolean(
      socket &&
      connection?.helloReceived &&
      this.isHealthy(socket),
    );

    return json(200, {
      online,
      player: online ? lastStatus?.player ?? "none" : "none",
      playback: online ? lastStatus?.playback ?? null : null,
      volume: online ? lastStatus?.volume ?? null : null,
      volumeStep: online ? lastStatus?.volumeStep ?? null : null,
      volumeSteps: online ? lastStatus?.volumeSteps ?? null : null,
      reportedAt: online ? lastStatus?.receivedAt ?? null : null,
    });
  }

  private async executeCommand(request: Request): Promise<Response> {
    let body: unknown;
    try {
      body = await request.json();
    } catch {
      return json(400, { error: "VALIDATION_FAILED" });
    }

    if (!isRecord(body)) {
      return json(400, { error: "VALIDATION_FAILED" });
    }

    const sessionId = typeof body.sessionId === "string" ? body.sessionId : "";
    const commandId = typeof body.commandId === "string" ? body.commandId : "";
    const type = body.type;
    const args = body.args;

    if (
      !/^[a-f\d]{24}$/i.test(sessionId) ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(commandId) ||
      !isRecord(args)
    ) {
      return json(400, { error: "VALIDATION_FAILED" });
    }

    const validEmptyArgs = Object.keys(args).length === 0;

    switch (type) {
      case "setVolume":
        if (!isIntegerInRange(args.level, 0, 100)) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      case "adjustVolume":
        if (
          !isIntegerInRange(args.delta, -100, 100) ||
          args.delta === 0
        ) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      case "playTrack":
        if (
          typeof args.trackId !== "string" ||
          args.trackId.length < 1 ||
          args.trackId.length > 128
        ) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      case "playAlbum":
        if (
          typeof args.albumId !== "string" ||
          args.albumId.length < 1 ||
          args.albumId.length > 128
        ) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      case "setLoop":
      case "setAutoplay":
        if (
          typeof args.enabled !== "boolean" ||
          Object.keys(args).length !== 1
        ) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      case "seekBy":
        if (
          typeof args.seconds !== "number" ||
          !Number.isFinite(args.seconds) ||
          args.seconds === 0 ||
          Math.abs(args.seconds) > 3600
        ) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      case "play":
      case "pause":
      case "skipPrevious":
      case "skipNext":
        if (!validEmptyArgs) {
          return json(400, { error: "VALIDATION_FAILED" });
        }
        break;

      default:
        return json(422, {
          error: {
            code: "NOT_APPLICABLE",
            message: "Unsupported command type",
            details: { reason: "UNSUPPORTED_COMMAND" },
          },
        });
    }

    if (
      this.pending.has(commandId) ||
      this.reservingCommandIds.has(commandId)
    ) {
      return json(409, {
        error: {
          code: "DUPLICATE_COMMAND_ID",
          message: "A command with this ID is already pending",
          details: {},
        },
      });
    }

    this.reservingCommandIds.add(commandId);

    let connection: ConnectionRecord | undefined;

    try {
      connection =
        await this.ctx.storage.get<ConnectionRecord>("connection");
    } catch (error) {
      this.reservingCommandIds.delete(commandId);
      throw error;
    }

    if (connection && connection.sessionId !== sessionId) {
      this.closeConnection(connection.connectionId, 4401, "Session is no longer current");
      this.reservingCommandIds.delete(commandId);
      return json(409, {
        error: {
          code: "DEVICE_OFFLINE",
          message: "Tablet is offline",
          details: {},
        },
      });
    }

    const socket = connection?.sessionId === sessionId
      ? this.findSocket(connection.connectionId)
      : null;

    if (!socket || !connection?.helloReceived || !this.isHealthy(socket)) {
      this.reservingCommandIds.delete(commandId);
      return json(409, {
        error: {
          code: "DEVICE_OFFLINE",
          message: "Tablet is offline",
          details: {},
        },
      });
    }

    let seq: number;

    try {
      seq = await this.nextSequence();
    } catch (error) {
      this.reservingCommandIds.delete(commandId);
      throw error;
    }

    let latestConnection: ConnectionRecord | undefined;

    try {
      latestConnection =
        await this.ctx.storage.get<ConnectionRecord>("connection");
    } catch (error) {
      this.reservingCommandIds.delete(commandId);
      throw error;
    }

    const latestSocket =
      latestConnection?.connectionId === connection.connectionId &&
      latestConnection.sessionId === sessionId
        ? this.findSocket(latestConnection.connectionId)
        : null;

    if (
      !latestSocket ||
      !latestConnection?.helloReceived ||
      !this.isHealthy(latestSocket)
    ) {
      this.reservingCommandIds.delete(commandId);
      return json(409, {
        error: {
          code: "DEVICE_OFFLINE",
          message: "Tablet is offline",
          details: {},
        },
      });
    }

    const command = {
      kind: "command",
      seq,
      commandId,
      type,
      args,
    };

    return new Promise<Response>((resolve) => {
      const timeout = setTimeout(() => {
        this.pending.delete(commandId);
        resolve(json(504, {
          error: {
            code: "DEVICE_OFFLINE",
            message: "Tablet did not acknowledge the command in time",
            details: { reason: "ACK_TIMEOUT" },
          },
        }));
      }, 5_000);

    this.pending.set(commandId, {
      seq,
      sessionId,
      resolve: (response) => {
        clearTimeout(timeout);
        resolve(response);
      },
    });

      this.reservingCommandIds.delete(commandId);

      try {
        latestSocket.send(JSON.stringify(command));
      } catch {
        clearTimeout(timeout);
        this.pending.delete(commandId);
        resolve(json(409, {
            error: {
            code: "DEVICE_OFFLINE",
            message: "Tablet is offline",
            details: {},
          },
        }));
      }
    });
  }

  private async revoke(request: Request): Promise<Response> {
    let body: unknown;

    try {
      body = await request.json();
    } catch {
      return json(400, {
        error: {
          code: "VALIDATION_FAILED",
          message: "Invalid JSON body",
          details: {},
        },
      });
    }

    if (!isRecord(body)) {
      return json(400, {
        error: {
          code: "VALIDATION_FAILED",
          message: "Invalid request body",
          details: {},
        },
      });
    }

    const sessionId =
      typeof body.sessionId === "string" ? body.sessionId : null;
    const deviceDeleted = body.deviceDeleted === true;
    const noLiveSession = body.noLiveSession === true;

    if (sessionId !== null && !/^[a-f\d]{24}$/i.test(sessionId)) {
      return json(400, {
        error: {
          code: "VALIDATION_FAILED",
          message: "Invalid session ID",
          details: {},
        },
      });
    }

    const operationCount =
      Number(sessionId !== null) +
      Number(deviceDeleted) +
      Number(noLiveSession);

    if (operationCount !== 1) {
      return json(400, {
        error: {
          code: "VALIDATION_FAILED",
          message: "Specify exactly one revocation operation",
          details: {},
        },
      });
    }

    await this.ctx.storage.transaction(async (txn) => {
      const currentConnection =
        await txn.get<ConnectionRecord>("connection");

      if (
        currentConnection &&
        (
          deviceDeleted ||
          noLiveSession ||
          currentConnection.sessionId === sessionId
        )
      ) {
        await txn.delete("connection");
      }
    });

    for (const ws of this.ctx.getWebSockets()) {
      const attachment =
        ws.deserializeAttachment() as ConnectionAttachment | null;

      if (!attachment) continue;

      if (
        !deviceDeleted &&
        !noLiveSession &&
        attachment.sessionId !== sessionId
      ) {
        continue;
      }

      try {
        ws.close(
          deviceDeleted ? 4410 : 4401,
          deviceDeleted
            ? "Device deleted"
            : noLiveSession
              ? "No live tab session"
              : "Session revoked",
        );
      } catch {
        // Ignore sockets already closing.
      }
    }

    for (const [commandId, pending] of this.pending) {
      if (
        deviceDeleted ||
        noLiveSession ||
        pending.sessionId === sessionId
      ) {
        this.pending.delete(commandId);

        pending.resolve(
          deviceDeleted
            ? json(410, {
                error: {
                  code: "DEVICE_DELETED",
                  message: "Device has been deleted",
                  details: {},
                },
              })
            : json(423, {
                error: {
                  code: "DEVICE_LOCKED",
                  message: "Tablet session is no longer active",
                  details: {},
                },
              }),
        );
      }
    }

    return json(200, {
      revoked: true,
      details: {},
    });
  }

  private async nextSequence(): Promise<number> {
    return this.ctx.storage.transaction(async (txn) => {
      const current = (await txn.get<number>("sequence")) ?? 0;
      const next = current + 1;
      await txn.put("sequence", next);
      return next;
    });
  }
  async webSocketMessage(
    ws: WebSocket,
    message: string | ArrayBuffer,
  ): Promise<void> {
    if (message === "ping") return;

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

    // Reject messages from sockets that have been superseded.
    const currentConnection =
      await this.ctx.storage.get<ConnectionRecord>("connection");

    if (currentConnection?.connectionId !== attachment.connectionId) {
      try {
        ws.close(4409, "Connection has been replaced");
      } catch {
        // Ignore sockets already closing.
      }
      return;
    }

    attachment.lastMessageAt = Date.now();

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

      await this.updateConnectionHello(attachment);
      return;
    }

    if (parsed.kind === "status") {
      const status = parseStatus(parsed);
      if (!status) {
        this.closeProtocolError(ws);
        return;
      }

      ws.serializeAttachment(attachment);

      const accepted = await this.ctx.storage.transaction(async (txn) => {
        const latestConnection =
          await txn.get<ConnectionRecord>("connection");

        if (latestConnection?.connectionId !== attachment.connectionId) {
          return false;
        }

        await txn.put("lastStatus", {
          ...status,
          receivedAt: new Date().toISOString(),
        } satisfies StoredTabStatus);

        return true;
      });

      if (!accepted) return;
      return;
    }

    if (parsed.kind === "ack") {
      const ack = parseAck(parsed);
      if (!ack) {
        this.closeProtocolError(ws);
        return;
      }

      ws.serializeAttachment(attachment);

      const pending = this.pending.get(ack.commandId);
      if (
        !pending ||
        pending.seq !== ack.seq ||
        pending.sessionId !== attachment.sessionId
      ) {
        // A late acknowledgement for a timed-out command is harmless.
        return;
      }

      const accepted = await this.ctx.storage.transaction(async (txn) => {
        const latestConnection =
          await txn.get<ConnectionRecord>("connection");

        if (latestConnection?.connectionId !== attachment.connectionId) {
          return false;
        }

        const lastStatus =
          await txn.get<StoredTabStatus>("lastStatus");

        if (lastStatus) {
          await txn.put("lastStatus", {
            ...lastStatus,
            volume: ack.volume,
            receivedAt: new Date().toISOString(),
          });
        }

        return true;
      });

      if (!accepted) return;
      if (ack.ok) {
        pending.resolve(json(200, {
          commandId: ack.commandId,
          seq: ack.seq,
          ok: true,
          volume: ack.volume,
        }));
      } else {
        pending.resolve(json(422, {
          error: {
            code: "NOT_APPLICABLE",
            message: "Tablet rejected the command",
            details: { reason: ack.reason ?? "COMMAND_REJECTED" },
          },
        }));
      }

      this.pending.delete(ack.commandId);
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

    await this.ctx.storage.transaction(async (txn) => {
      const current =
        await txn.get<ConnectionRecord>("connection");

      if (current?.connectionId === attachment.connectionId) {
        await txn.delete("connection");
      }
    });
  }

  webSocketError(ws: WebSocket): void {
    try {
      ws.close(1011, "WebSocket error");
    } catch {
      // Ignore an already-closed socket.
    }
  }

  private async updateConnectionHello(
    attachment: ConnectionAttachment,
  ): Promise<void> {
    await this.ctx.storage.transaction(async (txn) => {
      const current =
        await txn.get<ConnectionRecord>("connection");

      if (current?.connectionId !== attachment.connectionId) return;

      await txn.put("connection", {
        ...current,
        helloReceived: true,
      });
    });
  }

  private findSocket(connectionId: string): WebSocket | null {
    for (const ws of this.ctx.getWebSockets()) {
      const attachment =
        ws.deserializeAttachment() as ConnectionAttachment | null;
      if (attachment?.connectionId === connectionId) return ws;
    }
    return null;
  }

  private isHealthy(ws: WebSocket): boolean {
    const attachment =
      ws.deserializeAttachment() as ConnectionAttachment | null;

    if (!attachment?.helloReceived) return false;

    const autoResponseAt =
      this.ctx.getWebSocketAutoResponseTimestamp(ws) ?? 0;
    const lastSeen = Math.max(attachment.lastMessageAt, autoResponseAt);

    return Date.now() - lastSeen <= 75_000;
  }

  private closeConnection(
    connectionId: string,
    code: number,
    reason: string,
  ): void {
    const ws = this.findSocket(connectionId);
    if (!ws) return;

    try {
      ws.close(code, reason);
    } catch {
      // Ignore an already-closed socket.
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
