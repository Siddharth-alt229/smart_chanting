import type { ApiErrorPayload, ErrorCode } from "@smart-chanting/contracts/errors";

export class ApiError extends Error {
  public readonly status: number;
  public readonly code: ErrorCode | "UNKNOWN_ERROR";
  public readonly details: Record<string, unknown>;

  constructor(
    status: number,
    code: ErrorCode | "UNKNOWN_ERROR",
    message: string,
    details: Record<string, unknown> = {},
  ) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

export function isApiErrorPayload(value: unknown): value is ApiErrorPayload {
  if (!value || typeof value !== "object") return false;
  const candidate = value as { error?: unknown };
  if (!candidate.error || typeof candidate.error !== "object") return false;
  const err = candidate.error as { code?: unknown; message?: unknown };
  return typeof err.code === "string" && typeof err.message === "string";
}

export function toApiError(status: number, body: unknown, fallbackMessage = "Request failed"): ApiError {
  if (isApiErrorPayload(body)) {
    return new ApiError(
      status,
      body.error.code,
      body.error.message || fallbackMessage,
      body.error.details && typeof body.error.details === "object" ? body.error.details : {},
    );
  }
  return new ApiError(status, "UNKNOWN_ERROR", fallbackMessage, {});
}

export function decodeJwtSid(token: string | null): string | null {
  if (!token) return null;
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  try {
    const base64 = parts[1].replace(/-/g, "+").replace(/_/g, "/");
    const padded = base64.padEnd(base64.length + ((4 - (base64.length % 4)) % 4), "=");
    const json = atob(padded);
    const parsed = JSON.parse(json) as { sid?: unknown };
    return typeof parsed.sid === "string" ? parsed.sid : null;
  } catch {
    return null;
  }
}

export function formatSoleRootAdminDevices(details: Record<string, unknown>): string[] {
  const rawDevices = details.devices ?? details.blocking_devices ?? details.root_admin_devices;
  if (!Array.isArray(rawDevices)) return [];
  return rawDevices
    .map((item) => {
      if (typeof item === "string") return item;
      if (item && typeof item === "object") {
        const record = item as Record<string, unknown>;
        const name = typeof record.device_name === "string" ? record.device_name : null;
        const id =
          typeof record.device_id === "string"
            ? record.device_id
            : typeof record.device_ID === "string"
              ? record.device_ID
              : typeof record.id === "string"
                ? record.id
                : null;
        if (name && id) return `${name} (${id})`;
        return name || id || null;
      }
      return null;
    })
    .filter((entry): entry is string => entry !== null);
}