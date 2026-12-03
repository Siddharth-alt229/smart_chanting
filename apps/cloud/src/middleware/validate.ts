// apps/cloud/src/middleware/validate.ts
import type { RequestHandler } from "express";
import { AppError } from "./errors.ts";

export function requireNonEmptyString(val: unknown, field: string, min = 1, max = 200): string {
  if (typeof val !== "string") {
    throw new AppError(400, "VALIDATION_FAILED", `${field} must be a string`, { field });
  }
  const trimmed = val.trim();
  if (trimmed.length < min || trimmed.length > max) {
    throw new AppError(
      400,
      "VALIDATION_FAILED",
      `${field} must be between ${min} and ${max} characters`,
      { field, min, max },
    );
  }
  return trimmed;
}

export function requireEmailString(val: unknown, field = "email"): string {
  const email = requireNonEmptyString(val, field, 5, 120).toLowerCase();

  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    throw new AppError(
      400,
      "VALIDATION_FAILED",
      "Invalid email format",
      { field },
    );
  }

  return email;
}

/** Validate a password without trimming or otherwise normalizing it. */
export function requirePasswordString(val: unknown, field: string, min = 1, max = 200): string {
  if (typeof val !== "string") {
    throw new AppError(400, "VALIDATION_FAILED", `${field} must be a string`, { field });
  }
  if (val.length < min || val.length > max) {
    throw new AppError(
      400,
      "VALIDATION_FAILED",
      `${field} must be between ${min} and ${max} characters`,
      { field, min, max },
    );
  }
  return val;
}

export const rejectImmutableUsername: RequestHandler = (req, _res, next) => {
  if (req.body && Object.prototype.hasOwnProperty.call(req.body, "username")) {
    next(
      new AppError(400, "VALIDATION_FAILED", "username is immutable and cannot be updated", {
        field: "username",
      }),
    );
    return;
  }
  next();
};