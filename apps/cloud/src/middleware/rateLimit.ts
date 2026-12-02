// apps/cloud/src/middleware/rateLimit.ts
import type { RequestHandler } from "express";
import { AppError } from "./errors.ts";

interface AttemptWindow {
  timestamps: number[];
}

export function normalizeAccountKey(raw: string): string {
  return raw.trim().toLowerCase();
}

export function buildRateLimitKeys(
  headers: Record<string, string | string[] | undefined>,
  accountIdentifiers: Array<string | undefined | null>,
  isProduction = process.env.NODE_ENV === "production",
): string[] {
  const ip = extractClientIp(headers, isProduction);
  const keys = new Set<string>([`ip:${ip}`]);
  for (const id of accountIdentifiers) {
    if (typeof id === "string" && id.trim()) {
      keys.add(`acct:${normalizeAccountKey(id)}`);
    }
  }
  return Array.from(keys);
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

  /**
   * 1.7: Reserve an attempt synchronously BEFORE expensive work (like scrypt/password check).
   * Throws 429 RATE_LIMITED if any key already reached maxFailures within windowMs.
   */
  reserveAttempt(keys: string[]): void {
    const now = Date.now();
    for (const k of keys) {
      const active = this.prune(k, now);
      if (active.length >= this.maxFailures) {
        throw new AppError(
          429,
          "RATE_LIMITED",
          "Too many failed attempts. Try again in 1 minute.",
          { retry_after_seconds: Math.ceil(this.windowMs / 1000) },
        );
      }
    }
    for (const k of keys) {
      const active = this.prune(k, now);
      active.push(now);
      this.buckets.set(k, { timestamps: active });
    }
  }

  /**
   * 1.7: Refund a reserved attempt on success, WITHOUT clearing the IP bucket.
   */
  refundSuccess(keys: string[]): void {
    const now = Date.now();
    for (const k of keys) {
      if (k.startsWith("ip:")) {
        continue; // Never clear the IP bucket on a single account's success
      }
      const active = this.prune(k, now);
      if (active.length > 0) {
        active.pop();
        if (active.length === 0) {
          this.buckets.delete(k);
        } else {
          this.buckets.set(k, { timestamps: active });
        }
      }
    }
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

export function extractClientIp(
  headers: Record<string, string | string[] | undefined>,
  isProduction = process.env.NODE_ENV === "production",
): string {
  const cfIp = headers["cf-connecting-ip"];
  if (typeof cfIp === "string" && cfIp.trim()) return cfIp.trim();
  if (isProduction) return "unknown";

  const xff = headers["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim()) return xff.split(",")[0].trim();
  return "unknown";
}

export function createLoginRateLimitMiddleware(
  limiter: LoginRateLimiter,
  accountExtractor: (body: Record<string, unknown>) => string[],
): RequestHandler {
  return (req, _res, next) => {
    const keys = buildRateLimitKeys(
      req.headers,
      accountExtractor((req.body ?? {}) as Record<string, unknown>),
    );
    try {
      limiter.reserveAttempt(keys);
      next();
    } catch (err) {
      next(err);
    }
  };
}