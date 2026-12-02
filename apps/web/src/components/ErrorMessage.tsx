import React from "react";
import { ApiError, formatSoleRootAdminDevices } from "../lib/apiErrors";

interface ErrorMessageProps {
  error: unknown;
  fallback?: string;
}

export const ErrorMessage: React.FC<ErrorMessageProps> = ({
  error,
  fallback = "An unexpected error occurred.",
}) => {
  if (!error) return null;

  if (error instanceof ApiError) {
    const blockingDevices =
      error.code === "SOLE_ROOT_ADMIN" ? formatSoleRootAdminDevices(error.details) : [];

    return (
      <div role="alert" className="sc-alert sc-alert-error">
        <div className="sc-alert-header">
          <strong>{error.message || fallback}</strong>
          <span className="sc-code-badge">{error.code}</span>
        </div>
        {error.code === "SOLE_ROOT_ADMIN" && (
          <div className="sc-alert-body">
            <p>
              This action is blocked because every live device requires at least one{" "}
              <code>root_admin</code>. Promote another member to <code>root_admin</code> or delete
              the affected device first.
            </p>
            {blockingDevices.length > 0 && (
              <ul>
                {blockingDevices.map((item) => (
                  <li key={item}>{item}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        {error.code === "RATE_LIMITED" && (
          <p className="sc-alert-body">Too many attempts. Wait briefly before retrying.</p>
        )}
      </div>
    );
  }

  const message = error instanceof Error ? error.message : fallback;
  return (
    <div role="alert" className="sc-alert sc-alert-error">
      <strong>{message || fallback}</strong>
    </div>
  );
};