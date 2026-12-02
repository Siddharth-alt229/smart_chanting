// apps/cloud/src/middleware/rateLimit.ts
import type { RequestHandler } from "express";
import { AppError } from "./errors.ts";

interface AttemptWindow {
  timestamps: number[];
}

export class LoginRateLimiter {
  private readonly buckets = new Map<string, AttemptWindow>();
  private readonly maxFailures: number;
  private readonly windowMs: number;

  constructor(maxFailures = 5, windowMs = 60_000) {
    this.maxFailures = maxFailures;
    this.windowMs = windowMs;
  }

  private prune(key: string, now: number): number[] {
    const entry = this.buckets.get(key);
    const active = entry ? entry.timestamps.filter((t) => now - t < this.windowMs) : [];
    if (active.length === 0) {
      this.buckets.delete(key);
    } else {
      this.buckets.set(key, { timestamps: active });
    }
    return active;
  }

  checkLimit(keys: string[]): void {
    const now = Date.now();
    for (const k of keys) {
      const active = this.prune(k, now);
      if (active.length >= this.maxFailures) {
        throw new AppError(
          429,
          "RATE_LIMITED",
          "Too many failed login attempts. Try again in 1 minute.",
          { retry_after_seconds: Math.ceil(this.windowMs / 1000) },
        );
      }
    }
  }

  recordFailure(keys: string[]): void {
    const now = Date.now();
    for (const k of keys) {
      const active = this.prune(k, now);
      active.push(now);
      this.buckets.set(k, { timestamps: active });
    }
  }

  clear(keys: string[]): void {
    for (const k of keys) {
      this.buckets.delete(k);
    }
  }
}

export function extractClientIp(headers: Record<string, string | string[] | undefined>): string {
  const cfIp = headers["cf-connecting-ip"];
  if (typeof cfIp === "string" && cfIp.trim()) return cfIp.trim();
  const xff = headers["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim()) return xff.split(",")[0].trim();
  return "unknown";
}

export function createLoginRateLimitMiddleware(
  limiter: LoginRateLimiter,
  accountExtractor: (body: Record<string, unknown>) => string,
): RequestHandler {
  return (req, _res, next) => {
    const ip = extractClientIp(req.headers);
    const acct = accountExtractor((req.body ?? {}) as Record<string, unknown>);
    const keys = acct ? [`ip:${ip}`, `acct:${acct}`] : [`ip:${ip}`];
    try {
      limiter.checkLimit(keys);
      next();
    } catch (err) {
      next(err);
    }
  };
}