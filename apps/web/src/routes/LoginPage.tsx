import React, { useState } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { useAuth } from "../features/auth/AuthContext";
import { ErrorMessage } from "../components/ErrorMessage";

export const LoginPage: React.FC = () => {
  const { login } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();

  const [identifier, setIdentifier] = useState("");
  const [password, setPassword] = useState("");
  const [validationError, setValidationError] = useState<string | null>(null);
  const [submitError, setSubmitError] = useState<unknown>(null);
  const [submitting, setSubmitting] = useState(false);

  const state = location.state as { from?: string; logoutWarning?: string } | null;

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    setValidationError(null);
    setSubmitError(null);

    if (!identifier.trim()) {
      setValidationError("Enter your username or email address.");
      return;
    }
    if (!password) {
      setValidationError("Enter your password.");
      return;
    }

    setSubmitting(true);
    try {
      await login(identifier, password);
      setPassword("");
      const destination = state?.from && state.from !== "/login" && state.from !== "/register"
        ? state.from
        : "/devices";
      navigate(destination, { replace: true });
    } catch (err) {
      setSubmitError(err);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="sc-auth-layout">
      <div className="sc-card sc-auth-card">
        <h1>Sign In</h1>
        <p className="sc-muted">Sign in to manage your Smart Chanting account and devices.</p>

        {state?.logoutWarning && (
          <div className="sc-alert sc-alert-warning" role="status">
            {state.logoutWarning}
          </div>
        )}

        {validationError && <ErrorMessage error={validationError} />}
        <ErrorMessage error={submitError} />

        <form onSubmit={handleSubmit} noValidate>
          <div className="sc-field">
            <label htmlFor="login-identifier">Username or email</label>
            <input
              id="login-identifier"
              type="text"
              autoComplete="username"
              value={identifier}
              onChange={(e) => setIdentifier(e.target.value)}
              required
            />
          </div>

          <div className="sc-field">
            <label htmlFor="login-password">Password</label>
            <input
              id="login-password"
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              required
            />
          </div>

          <button type="submit" className="sc-btn sc-btn-primary sc-btn-full" disabled={submitting}>
            {submitting ? "Signing in..." : "Sign in"}
          </button>
        </form>

        <p className="sc-auth-footer">
          Need an account? <Link to="/register">Register</Link>
        </p>
      </div>
    </div>
  );
};