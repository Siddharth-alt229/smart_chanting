// apps/cloud/src/worker.ts
import type { Env } from "./config/env.ts";

export { ApiObject } from "./objects/ApiObject.ts";
export { DeviceHub } from "./objects/DeviceHub.ts";

import { parseEnv, type Env } from "./config/env.ts";
import { connectMongo } from "./config/db.ts";
import { cleanupExpiredMediaTransfers } from "./services/mediaCleanup.ts";

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    if (url.pathname.startsWith("/api/v1/")) {
      const id = env.API_OBJECT.idFromName("global-api-singleton");
      const stub = env.API_OBJECT.get(id);
      return stub.fetch(request);
    }

    return new Response("Not Found", { status: 404 });
  },
  async scheduled(
    _controller: ScheduledController,
    env: Env,
    ctx: ExecutionContext,
  ): Promise<void> {
    const config = parseEnv(env);

    ctx.waitUntil(
      connectMongo(config.mongodbUri)
        .then(() => cleanupExpiredMediaTransfers(config))
        .then((result) => {
          console.log("Media transfer cleanup:", result);
        })
        .catch((error) => {
          console.error("Media transfer cleanup failed:", error);
          throw error;
        }),
    );
  },
};