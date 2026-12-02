// apps/cloud/src/middleware/errors.ts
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
  }

  console.error("Unhandled error:", err);
  res.status(500).json({
    error: {
      code: "VALIDATION_FAILED",
      message: "Internal server error",
      details: {},
    },
  });
};