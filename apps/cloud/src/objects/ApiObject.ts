// apps/cloud/src/objects/ApiObject.ts
import { DurableObject } from "cloudflare:workers";
import { httpServerHandler } from "cloudflare:node";
import http from "node:http";
import { createApp } from "../app.ts";
import type { DurableRateLimitStorage } from "../middleware/rateLimit.ts";

// apps/cloud/src/objects/ApiObject.ts
import { DurableObject } from "cloudflare:workers";
import { httpServerHandler } from "cloudflare:node";
import http from "node:http";
import { createApp } from "../app.ts";
import type { DurableRateLimitStorage } from "../middleware/rateLimit.ts";
import { connectMongo } from "../config/db.ts";
import { parseEnv, type Env } from "../config/env.ts";

export class ApiObject extends DurableObject<Env> {
  private readonly config;
  private readonly handler: { fetch: (req: Request) => Promise<Response> };

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);

    this.config = parseEnv(env);

    const app = createApp(
      this.config,
      ctx.storage as unknown as DurableRateLimitStorage,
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

      return new Response(
        JSON.stringify({
          error: {
            code: "VALIDATION_FAILED",
            message:
              err instanceof Error
                ? err.message
                : "Database connection failed",
            details: {},
          },
        }),
        {
          status: 500,
          headers: { "content-type": "application/json" },
        },
      );
    }

    return this.handler.fetch(request);
  }
}
