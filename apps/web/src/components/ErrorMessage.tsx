import React from "react";
import {
  ApiError,
  type ErrorContext,
  formatSoleRootAdminDevices,
  getUserFriendlyErrorMessage,
} from "../lib/apiErrors";

interface ErrorMessageProps {
  error: unknown;
  context?: ErrorContext;
  fallback?: string;
}

export const ErrorMessage: React.FC<ErrorMessageProps> = ({
  error,
  context = "default",
  fallback = "Unable to complete the request. Please try again.",
}) => {
  if (!error) return null;

  const friendlyMessage = getUserFriendlyErrorMessage(error, context) || fallback;

  if (error instanceof ApiError) {
    const blockingDevices =
      error.code === "SOLE_ROOT_ADMIN" ? formatSoleRootAdminDevices(error.details) : [];

    return (
      <div role="alert" className="sc-alert sc-alert-error">
        <div className="sc-alert-header">
          <strong>{friendlyMessage}</strong>
          {error.code !== "NETWORK_ERROR" && error.code !== "UNKNOWN_ERROR" && (
            <span className="sc-code-badge">{error.code}</span>
          )}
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
      </div>
    );
  }

  return (
    <div role="alert" className="sc-alert sc-alert-error">
      <strong>{friendlyMessage}</strong>
    </div>
  );
};