
import type { RequestHandler } from "express";
import { AppError } from "./errors.ts";

const STORAGE_KEY = "login-rate-limit-buckets-v1";

interface AttemptReservation {
  id?: string;
  timestamp: number;
}

type BucketMap = Record<string, AttemptReservation[]>;
type StoredBucketMap = Record<string, AttemptReservation[] | number[]>;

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
    if (typeof id === "string" && id.trim()) {
      keys.add(`acct:${normalizeAccountKey(id)}`);
    }
  }

  return [...keys];
}

export class LoginRateLimiter {
  private readonly localBuckets = new Map<string, AttemptReservation[]>();

  constructor(
    private readonly maxFailures = 5,
    private readonly windowMs = 60_000,
    private readonly storage?: DurableRateLimitStorage,
  ) {}

  /**
   * Read both the current reservation format and the previous timestamp-only
   * format. Legacy entries deliberately have no ID and cannot be refunded
   * by a new request.
   */
  private normalizeAttempts(value: unknown): AttemptReservation[] {
    if (!Array.isArray(value)) return [];

    return value.flatMap((entry): AttemptReservation[] => {
      if (typeof entry === "number" && Number.isFinite(entry)) {
        return [{ timestamp: entry }];
      }

      if (
        entry &&
        typeof entry === "object" &&
        "timestamp" in entry &&
        typeof entry.timestamp === "number" &&
        Number.isFinite(entry.timestamp)
      ) {
        const id =
          "id" in entry && typeof entry.id === "string"
            ? entry.id
            : undefined;

        return [{ id, timestamp: entry.timestamp }];
      }

      return [];
    });
  }

  private prune(buckets: BucketMap, key: string, now: number): AttemptReservation[] {
    const active = (buckets[key] ?? []).filter(
      (attempt) => now - attempt.timestamp < this.windowMs,
    );

    if (active.length) buckets[key] = active;
    else delete buckets[key];

    return active;
  }

  private async mutate<T>(
    fn: (buckets: BucketMap, now: number) => T,
  ): Promise<T> {
    const now = Date.now();

    if (this.storage) {
      return this.storage.transaction(async (txn) => {
        const stored =
          (await txn.get<StoredBucketMap>(STORAGE_KEY)) ?? {};

        const buckets: BucketMap = {};

        // Normalize legacy timestamp-only entries while loading storage.
        for (const [key, value] of Object.entries(stored)) {
          buckets[key] = this.normalizeAttempts(value);
        }

        // Bound storage growth even when an attacker rotates account identifiers.
        for (const key of Object.keys(buckets)) {
          this.prune(buckets, key, now);
        }

        const result = fn(buckets, now);
        await txn.put(STORAGE_KEY, buckets);
        return result;
      });
    }

    const buckets: BucketMap = Object.fromEntries(
      [...this.localBuckets.entries()].map(([key, value]) => [
        key,
        this.normalizeAttempts(value),
      ]),
    );

    for (const key of Object.keys(buckets)) {
      this.prune(buckets, key, now);
    }

    const result = fn(buckets, now);

    this.localBuckets.clear();
    for (const [key, attempts] of Object.entries(buckets)) {
      this.localBuckets.set(key, attempts);
    }

    return result;
  }

  /**
   * Atomically reserve one attempt in every applicable bucket before
   * expensive password hashing. The returned ID identifies this request's
   * reservation across all those buckets.
   */
  async reserveAttempt(keys: string[]): Promise<string> {
    const reservationId = crypto.randomUUID();

    await this.mutate((buckets, now) => {
      for (const key of keys) {
        if (this.prune(buckets, key, now).length >= this.maxFailures) {
          throw new AppError(
            429,
            "RATE_LIMITED",
            "Too many failed attempts. Try again in 1 minute.",
            {
              retry_after_seconds: Math.ceil(this.windowMs / 1000),
            },
          );
        }
      }

      for (const key of keys) {
        const active = this.prune(buckets, key, now);
        active.push({ id: reservationId, timestamp: now });
        buckets[key] = active;
      }
    });

    return reservationId;
  }

  /**
   * Refund only the exact reservation created for this successful request.
   * Never remove another request's reservation.
   */
  async refundSuccess(
    keys: string[],
    reservationId: string,
  ): Promise<void> {
    await this.mutate((buckets, now) => {
      for (const key of keys) {
        const active = this.prune(buckets, key, now);
        const reservationIndex = active.findIndex(
          (attempt) => attempt.id === reservationId,
        );

        if (reservationIndex !== -1) {
          active.splice(reservationIndex, 1);
        }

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

  // Do not trust user-supplied X-Forwarded-For in production.
  // Cloudflare sets CF-Connecting-IP.
  if (isProduction) return "unknown";

  const xff = headers["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim()) {
    return xff.split(",")[0].trim();
  }

  return "unknown";
}

declare global {
  namespace Express {
    interface Request {
      loginRateLimitKeys?: string[];
      loginRateLimitReservationId?: string;
    }
  }
}

export function createLoginRateLimitMiddleware(
  limiter: LoginRateLimiter,
  accountExtractor: (
    body: Record<string, unknown>,
  ) => string[] | Promise<string[]>,
): RequestHandler {
  return (req, _res, next) => {
    void (async () => {
      const identifiers = await accountExtractor(
        (req.body ?? {}) as Record<string, unknown>,
      );

      const keys = buildRateLimitKeys(req.headers, identifiers);
      const reservationId = await limiter.reserveAttempt(keys);

      req.loginRateLimitKeys = keys;
      req.loginRateLimitReservationId = reservationId;
    })().then(
      () => next(),
      next,
    );
  };
}
