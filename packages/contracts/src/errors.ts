// packages/contracts/src/errors.ts
export const ERROR_CODES = [
  "VALIDATION_FAILED",
  "DUPLICATE_COMMAND_ID",
  "UNAUTHENTICATED",
  "TOKEN_EXPIRED",
  "FORBIDDEN",
  "NOT_FOUND",
  "USERNAME_TAKEN",
  "EMAIL_TAKEN",
  "RATE_LIMITED",
  "SOLE_ROOT_ADMIN",
  "INVITE_NOT_PENDING",
  "ALREADY_MEMBER",
  "TAB_LOGIN_FORBIDDEN",
  "BAD_SIGNATURE",
  "DEVICE_DELETED",
  "DEVICE_OFFLINE",
  "DEVICE_LOCKED",
  "EXTERNAL_APP_PLAYING",
  "NOT_APPLICABLE",
  "INSUFFICIENT_STORAGE",
  "STORAGE_UNAVAILABLE",
  "RELAY_UNAVAILABLE",
  "INTERNAL_ERROR",
] as const;

export type ErrorCode = (typeof ERROR_CODES)[number];

export interface ApiErrorPayload {
  error: {
    code: ErrorCode;
    message: string;
    details: Record<string, unknown>;
  };
}