// apps/cloud/src/objects/ApiObject.ts
import { DurableObject } from "cloudflare:workers";
import { httpServerHandler } from "cloudflare:node";
import http from "node:http";
import { Types } from "mongoose";
import { createApp } from "../app.ts";
import { connectMongo } from "../config/db.ts";
import { parseEnv, type Env } from "../config/env.ts";
import { DeviceModel } from "../models/Device.ts";
import { SessionModel } from "../models/Session.ts";
import { verifyJwtHs256 } from "../utils/crypto.ts";
import type { DurableRateLimitStorage } from "../middleware/rateLimit.ts";
import { UserModel } from "../models/User.ts";

function jsonError(
  status: number,
  code: string,
  message: string,
): Response {
  return new Response(
    JSON.stringify({
      error: {
        code,
        message,
        details: {},
      },
    }),
    {
      status,
      headers: { "content-type": "application/json" },
    },
  );
}

export class ApiObject extends DurableObject<Env> {
  private readonly config;
  private readonly env: Env;
  private readonly handler: {
    fetch: (req: Request) => Promise<Response>;
  };

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);

    this.env = env;
    this.config = parseEnv(env);

    const app = createApp(
      this.config,
      ctx.storage as unknown as DurableRateLimitStorage,
      this.env.DEVICE_HUB,
    );

    const server = http.createServer(app);

    // Let Cloudflare manage the server's listener and port.
    this.handler = httpServerHandler(server) as unknown as {
      fetch: (req: Request) => Promise<Response>;
    };
  }

  async fetch(request: Request): Promise<Response> {
    try {
      await connectMongo(this.config.mongodbUri);
    } catch (err) {
      console.error("MongoDB connection failed:", err);

      return jsonError(
        500,
        "INTERNAL_ERROR",
        "Database connection failed",
      );
    }

    const url = new URL(request.url);

    // WebSocket upgrades must be handled before Express. Express's Node
    // adapter does not own the Worker WebSocket upgrade lifecycle.
    if (url.pathname === "/api/v1/ws/tab") {
      return this.handleTabWebSocket(request);
    }

    return this.handler.fetch(request);
  }

  private async handleTabWebSocket(request: Request): Promise<Response> {
    if (request.method !== "GET") {
      return jsonError(405, "VALIDATION_FAILED", "GET required");
    }

    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return jsonError(426, "VALIDATION_FAILED", "WebSocket upgrade required");
    }

    const authorization = request.headers.get("authorization") ?? "";
    const match = /^Bearer ([^\s]+)$/i.exec(authorization);

    if (!match) {
      return jsonError(
        401,
        "UNAUTHENTICATED",
        "A tab access token is required",
      );
    }

    const claims = verifyJwtHs256(match[1], this.config.jwtAccessSecret);

    if (!claims) {
      return jsonError(
        401,
        "TOKEN_EXPIRED",
        "Access token is invalid or expired",
      );
    }

    const userId = typeof claims.sub === "string" ? claims.sub : "";
    const sessionId = typeof claims.sid === "string" ? claims.sid : "";
    const deviceId =
      typeof claims.device_id === "string" ? claims.device_id : "";

    if (
      claims.client !== "tab" ||
      !Types.ObjectId.isValid(userId) ||
      !Types.ObjectId.isValid(sessionId) ||
      !Types.ObjectId.isValid(deviceId)
    ) {
      return jsonError(
        401,
        "UNAUTHENTICATED",
        "A valid tab access token is required",
      );
    }

    const session = await SessionModel.findOne({
      _id: new Types.ObjectId(sessionId),
      user_id: new Types.ObjectId(userId),
      device_id: new Types.ObjectId(deviceId),
      client: "tab",
      revoked_at: null,
      expires_at: { $gt: new Date() },
    }).exec();

    if (!session) {
      return jsonError(
        401,
        "UNAUTHENTICATED",
        "Tab session has been revoked or expired",
      );
    }

    const userExists = await UserModel.exists({
      _id: new Types.ObjectId(userId),
    });

    if (!userExists) {
      return jsonError(
        401,
        "UNAUTHENTICATED",
        "User account no longer exists",
      );
    }

    const device = await DeviceModel.findById(deviceId).exec();

    if (!device || device.deleted_at) {
      return jsonError(
        410,
        "DEVICE_DELETED",
        "Device has been deleted",
      );
    }

    const member = device.users.find(
      (entry) => entry.user_id.equals(new Types.ObjectId(userId)),
    );

    if (!member || (member.role !== 1 && member.role !== 2)) {
      return jsonError(
        403,
        "FORBIDDEN",
        "Only admin or root_admin members may connect the tablet",
      );
    }

    // Do not forward the original request headers. In particular, never
    // forward client-supplied identity headers to the Durable Object.
    const internalHeaders = new Headers();
    internalHeaders.set("Upgrade", "websocket");
    internalHeaders.set("x-hub-device-id", deviceId);
    internalHeaders.set("x-hub-session-id", sessionId);

    const hubRequest = new Request(
      "https://device-hub.internal/connect",
      {
        method: "GET",
        headers: internalHeaders,
      },
    );

    const hubId = this.env.DEVICE_HUB.idFromName(deviceId);
    const hub = this.env.DEVICE_HUB.get(hubId);

    return hub.fetch(hubRequest);
  }
}