// apps/cloud/src/worker.ts
import type { Env } from "./config/env.ts";

export { ApiObject } from "./objects/ApiObject.ts";
export { DeviceHub } from "./objects/DeviceHub.ts";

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
};