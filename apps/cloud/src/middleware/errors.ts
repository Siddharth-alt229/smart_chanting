// apps/cloud/src/middleware/errors.ts
import { Types } from "mongoose";
import type { ErrorRequestHandler, RequestHandler } from "express";
import type { ErrorCode } from "@smart-chanting/contracts/errors";

export class AppError extends Error {
  public readonly status: number;
  public readonly code: ErrorCode;
  public readonly details: Record<string, unknown>;

  constructor(
    status: number,
    code: ErrorCode,
    message: string,
    details: Record<string, unknown> = {},
  ) {
    super(message);
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

export function assertObjectId(value: string, fieldName: string): Types.ObjectId {
  if (!Types.ObjectId.isValid(value)) {
    throw new AppError(400, "VALIDATION_FAILED", `Invalid ${fieldName}`, { field: fieldName });
  }
  return new Types.ObjectId(value);
}

export const asyncHandler =
  (fn: RequestHandler): RequestHandler =>
  (req, res, next) => {
    Promise.resolve(fn(req, res, next)).catch(next);
  };

export const errorMiddleware: ErrorRequestHandler = (err, _req, res, _next) => {
  if (err instanceof AppError) {
    res.status(err.status).json({
      error: {
        code: err.code,
        message: err.message,
        details: err.details,
      },
    });
    return;
  }

  // 3.4: Malformed JSON / body-parser errors -> 400 VALIDATION_FAILED
  if (
    err instanceof SyntaxError &&
    "status" in err &&
    (err as { status?: unknown }).status === 400
  ) {
    res.status(400).json({
      error: {
        code: "VALIDATION_FAILED",
        message: "Malformed JSON request body",
        details: {},
      },
    });
    return;
  }

  // Mongoose CastError (invalid ObjectId or type cast) -> 400 VALIDATION_FAILED
  if (err && typeof err === "object" && (err as { name?: string }).name === "CastError") {
    res.status(400).json({
      error: {
        code: "VALIDATION_FAILED",
        message: "Invalid identifier or field value",
        details: {},
      },
    });
    return;
  }

  if (err && typeof err === "object" && "code" in err && err.code === 11000) {
    const keyPattern = (err as { keyPattern?: Record<string, unknown> }).keyPattern ?? {};
    if ("username" in keyPattern) {
      res.status(409).json({
        error: {
          code: "USERNAME_TAKEN",
          message: "Username is already in use",
          details: {},
        },
      });
      return;
    }
    if ("email" in keyPattern) {
      res.status(409).json({
        error: {
          code: "EMAIL_TAKEN",
          message: "Email is already in use",
          details: {},
        },
      });
      return;
    }
    res.status(409).json({
      error: {
        code: "VALIDATION_FAILED",
        message: "Duplicate record conflict",
        details: {},
      },
    });
    return;
  }

  // 3.4: Never expose raw DB/internal error text; return INTERNAL_ERROR on 500
  console.error("Unhandled error:", err);
  res.status(500).json({
    error: {
      code: "INTERNAL_ERROR",
      message: "Internal server error",
      details: {},
    },
  });
};