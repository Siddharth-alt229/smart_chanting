import type { RequestHandler } from "express";
import { AppError } from "./errors.ts";

const STORAGE_KEY = "login-rate-limit-buckets-v1";

type BucketMap = Record<string, number[]>;
interface StorageTransactionLike {
  get<T = unknown>(key: string): Promise<T | undefined>;
  put<T = unknown>(key: string, value: T): Promise<void>;
}
export interface DurableRateLimitStorage {
  get<T = unknown>(key: string): Promise<T | undefined>;
  put<T = unknown>(key: string, value: T): Promise<void>;
  transaction<T>(closure: (txn: StorageTransactionLike) => Promise<T>): Promise<T>;
}

export function normalizeAccountKey(raw: string): string {
  return raw.trim().toLowerCase();
}

export function buildRateLimitKeys(
  headers: Record<string, string | string[] | undefined>,
  accountIdentifiers: Array<string | undefined | null>,
  isProduction = true,
): string[] {
  const ip = extractClientIp(headers, isProduction);
  const keys = new Set<string>([`ip:${ip}`]);
  for (const id of accountIdentifiers) {
    if (typeof id === "string" && id.trim()) keys.add(`acct:${normalizeAccountKey(id)}`);
  }
  return [...keys];
}

export class LoginRateLimiter {
  private readonly localBuckets = new Map<string, number[]>();

  constructor(
    private readonly maxFailures = 5,
    private readonly windowMs = 60_000,
    private readonly storage?: DurableRateLimitStorage,
  ) {}

  private prune(buckets: BucketMap, key: string, now: number): number[] {
    const active = (buckets[key] ?? []).filter((t) => now - t < this.windowMs);
    if (active.length) buckets[key] = active;
    else delete buckets[key];
    return active;
  }

  private async mutate<T>(fn: (buckets: BucketMap, now: number) => T): Promise<T> {
    const now = Date.now();
    if (this.storage) {
      return this.storage.transaction(async (txn) => {
        const stored = (await txn.get<BucketMap>(STORAGE_KEY)) ?? {};
        const buckets: BucketMap = { ...stored };
        // Bound storage growth even when an attacker rotates account identifiers.
        for (const key of Object.keys(buckets)) this.prune(buckets, key, now);
        const result = fn(buckets, now);
        await txn.put(STORAGE_KEY, buckets);
        return result;
      });
    }
    const buckets: BucketMap = Object.fromEntries(this.localBuckets.entries());
    for (const key of Object.keys(buckets)) this.prune(buckets, key, now);
    const result = fn(buckets, now);
    this.localBuckets.clear();
    for (const [key, timestamps] of Object.entries(buckets)) this.localBuckets.set(key, timestamps);
    return result;
  }

  /** Atomically reserve one attempt in both buckets before expensive password hashing. */
  async reserveAttempt(keys: string[]): Promise<void> {
    await this.mutate((buckets, now) => {
      for (const key of keys) {
        if (this.prune(buckets, key, now).length >= this.maxFailures) {
          throw new AppError(429, "RATE_LIMITED", "Too many failed attempts. Try again in 1 minute.", {
            retry_after_seconds: Math.ceil(this.windowMs / 1000),
          });
        }
      }
      for (const key of keys) {
        const active = this.prune(buckets, key, now);
        active.push(now);
        buckets[key] = active;
      }
    });
  }

  /** Refund only this successful attempt; earlier IP/account failures remain counted. */
  async refundSuccess(keys: string[]): Promise<void> {
    await this.mutate((buckets, now) => {
      for (const key of keys) {
        const active = this.prune(buckets, key, now);
        if (active.length) active.pop();
        if (active.length) buckets[key] = active;
        else delete buckets[key];
      }
    });
  }

}

export function extractClientIp(
  headers: Record<string, string | string[] | undefined>,
  isProduction = true,
): string {
  const cfIp = headers["cf-connecting-ip"];
  if (typeof cfIp === "string" && cfIp.trim()) return cfIp.trim();
  // Do not trust user-supplied X-Forwarded-For in production. Cloudflare sets CF-Connecting-IP.
  if (isProduction) return "unknown";
  const xff = headers["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim()) return xff.split(",")[0].trim();
  return "unknown";
}

declare global {
  namespace Express {
    interface Request { loginRateLimitKeys?: string[] }
  }
}

export function createLoginRateLimitMiddleware(
  limiter: LoginRateLimiter,
  accountExtractor: (body: Record<string, unknown>) => string[] | Promise<string[]>,
): RequestHandler {
  return (req, _res, next) => {
    void (async () => {
      const identifiers = await accountExtractor((req.body ?? {}) as Record<string, unknown>);
      const keys = buildRateLimitKeys(req.headers, identifiers);
      await limiter.reserveAttempt(keys);
      req.loginRateLimitKeys = keys;
    })().then(() => next(), next);
  };
}
