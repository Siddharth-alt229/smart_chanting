import React from "react";

interface LoadingStateProps {
  label?: string;
}

export const LoadingState: React.FC<LoadingStateProps> = ({ label = "Loading..." }) => {
  return (
    <div role="status" aria-live="polite" className="sc-loading">
      {label}
    </div>
  );
};