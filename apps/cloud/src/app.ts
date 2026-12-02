// apps/cloud/src/app.ts
import express from "express";
import type { AppConfig } from "./config/env.ts";
import { configurePassport } from "./config/passport.ts";
import { createAuthenticateMiddleware } from "./middleware/authenticate.ts";
import { errorMiddleware } from "./middleware/errors.ts";
import { LoginRateLimiter, type DurableRateLimitStorage } from "./middleware/rateLimit.ts";
import { createAuthRouter } from "./routes/auth.ts";
import { createDevicesRouter } from "./routes/devices.ts";
import { createMeRouter } from "./routes/me.ts";
import { createTabRouter } from "./routes/tab.ts";

export function createApp(config: AppConfig, rateLimitStorage?: DurableRateLimitStorage) {
  const app = express();
  app.use(express.json({ limit: "1mb" }));

  const passportInstance = configurePassport(config.scryptN);
  app.use(passportInstance.initialize());

  const loginLimiter = new LoginRateLimiter(5, 60_000, rateLimitStorage);
  const authenticate = createAuthenticateMiddleware(config.jwtAccessSecret);

  app.get("/api/v1/health", (_req, res) => {
    res.status(200).json({ ok: true, service: "smart-chanting-step1" });
  });

  app.use("/api/v1/auth", createAuthRouter(config, loginLimiter, authenticate));
  app.use("/api/v1/me", authenticate, createMeRouter(config));
  app.use("/api/v1/tab", createTabRouter(config, loginLimiter, authenticate));
  app.use("/api/v1/devices", authenticate, createDevicesRouter(config));

  app.use(errorMiddleware);
  return app;
}