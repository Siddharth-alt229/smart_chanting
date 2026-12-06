import type { ApiErrorPayload, ErrorCode } from "@smart-chanting/contracts/errors";

export type ErrorContext =
  | "login"
  | "register"
  | "profile"
  | "logout"
  | "tablet_volume"
  | "tablet_playback"
  | "album_playback"
  | "default";

export class ApiError extends Error {
  public readonly status: number;
  public readonly code: ErrorCode | "DUPLICATE_COMMAND_ID" | "NETWORK_ERROR" | "UNKNOWN_ERROR";
  public readonly details: Record<string, unknown>;

  constructor(
    status: number,
    code: ErrorCode | "DUPLICATE_COMMAND_ID" | "NETWORK_ERROR" | "UNKNOWN_ERROR",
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

export function toApiError(
  status: number,
  body: unknown,
  fallbackMessage = "Something went wrong. Please try again.",
): ApiError {
  if (isApiErrorPayload(body)) {
    const rawCode = body.error.code as string;
    return new ApiError(
      status,
      rawCode as ErrorCode | "DUPLICATE_COMMAND_ID" | "NETWORK_ERROR" | "UNKNOWN_ERROR",
      body.error.message || fallbackMessage,
      body.error.details && typeof body.error.details === "object" ? body.error.details : {},
    );
  }
  return new ApiError(status, "UNKNOWN_ERROR", fallbackMessage, {});
}

export function getUserFriendlyErrorMessage(
  error: unknown,
  context: ErrorContext = "default",
): string {
  if (!error) return "";

  if (error instanceof ApiError) {
    if (context === "tablet_volume") {
      const code = String(error.code);
      const reason = typeof error.details.reason === "string" ? error.details.reason : undefined;

      if (error.status === 423 || code === "DEVICE_LOCKED") {
        return "No one is logged in on the tablet";
      }
      if (error.status === 504 && code === "DEVICE_OFFLINE" && reason === "ACK_TIMEOUT") {
        return "Tablet didn't respond";
      }
      if (error.status === 409 && code === "DEVICE_OFFLINE") {
        return "Tablet is offline";
      }
      if (error.status === 422 && code === "NOT_APPLICABLE" && reason === "VOLUME_BLOCKED") {
        return "The tablet blocked that volume level";
      }
      if (error.status === 409 && code === "DUPLICATE_COMMAND_ID") {
        return "That command is already in progress";
      }
      if (
        error.status === 403 ||
        error.status === 404 ||
        error.status === 410 ||
        error.message
      ) {
        return error.message || "Unable to complete the tablet volume request.";
      }
    }

    if (error.code === "NETWORK_ERROR") {
      return "Unable to connect. Check your internet connection and try again.";
    }

    switch (error.code) {
      case "UNAUTHENTICATED":
        if (context === "login") {
          return "Invalid username or password.";
        }
        return "Your session has expired. Please sign in again.";

      case "TOKEN_EXPIRED":
        if (context === "logout") {
          return "Your session token was already expired.";
        }
        return "Your session has expired. Please sign in again.";

      case "USERNAME_TAKEN":
        return "This username is already taken. Please choose another.";

      case "EMAIL_TAKEN":
        if (context === "profile") {
          return "This email address is already associated with another account.";
        }
        return "An account with this email address already exists.";

      case "VALIDATION_FAILED": {
        const field = typeof error.details.field === "string" ? error.details.field : null;
        if (field === "email") {
          return "Please enter a valid email address.";
        }
        if (context === "register") {
          return "Please enter a valid email address and check the other fields.";
        }
        if (context === "profile") {
          return "Please enter a valid email address and check your profile details.";
        }
        return "Please check the information you entered.";
      }

      case "RATE_LIMITED":
        return "Too many attempts. Please wait before trying again.";

      case "FORBIDDEN":
        return error.message || "You do not have permission to perform this action.";

      case "NOT_FOUND":
        return error.message || "The requested resource could not be found.";

      case "SOLE_ROOT_ADMIN":
        return "Action blocked because every live device must retain at least one root_admin.";

      case "INVITE_NOT_PENDING":
        return "This invitation is no longer pending.";

      case "ALREADY_MEMBER":
        return "This user is already a member of the device.";

      case "DEVICE_DELETED":
        return error.message || "This device has been deleted.";

      case "DEVICE_OFFLINE":
        return "This device is currently offline.";

      case "DEVICE_LOCKED":
        return "This device is currently locked.";

      default:
        return error.message || "Unable to complete the request. Please try again.";
    }
  }

  if (typeof error === "string") {
    return error;
  }

  if (error instanceof Error && error.message) {
    return error.message;
  }

  return "Unable to complete the request. Please try again.";
}

export function extractFieldError(
  error: unknown,
  context: ErrorContext = "default",
): { field: string; message: string } | null {
  if (!(error instanceof ApiError)) return null;

  if (error.code === "USERNAME_TAKEN") {
    return {
      field: "username",
      message: getUserFriendlyErrorMessage(error, context),
    };
  }

  if (error.code === "EMAIL_TAKEN") {
    return {
      field: "email",
      message: getUserFriendlyErrorMessage(error, context),
    };
  }

  if (error.code === "VALIDATION_FAILED") {
    const field = typeof error.details.field === "string" ? error.details.field : null;
    if (!field) return null;

    const min = typeof error.details.min === "number" ? error.details.min : null;
    const max = typeof error.details.max === "number" ? error.details.max : null;

    if (field === "email") {
      return { field: "email", message: "Please enter a valid email address." };
    }
    if (min !== null && max !== null) {
      return {
        field,
        message: `Must be between ${min} and ${max} characters.`,
      };
    }
    if (min !== null) {
      return {
        field,
        message: `Must be at least ${min} characters.`,
      };
    }
    if (max !== null) {
      return {
        field,
        message: `Must be at most ${max} characters.`,
      };
    }
    return {
      field,
      message: "Please check this value.",
    };
  }

  return null;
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