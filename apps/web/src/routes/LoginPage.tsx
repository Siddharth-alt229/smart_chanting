import React, { useState } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { useAuth } from "../features/auth/AuthContext";
import { ErrorMessage } from "../components/ErrorMessage";

const USERNAME_REGEX = /^[a-z0-9_.]{3,30}$/;

export const LoginPage: React.FC = () => {
  const { login } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();

  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [validationError, setValidationError] = useState<string | null>(null);
  const [submitError, setSubmitError] = useState<unknown>(null);
  const [submitting, setSubmitting] = useState(false);

  const state = location.state as { from?: string; logoutWarning?: string } | null;

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    setValidationError(null);
    setSubmitError(null);

    const normalizedUsername = username.trim().toLowerCase();
    if (!normalizedUsername) {
      setValidationError("Enter your username.");
      return;
    }
    if (!USERNAME_REGEX.test(normalizedUsername)) {
      setValidationError("Invalid username or password.");
      return;
    }
    if (!password) {
      setValidationError("Enter your password.");
      return;
    }

    setSubmitting(true);
    try {
      await login(normalizedUsername, password);
      setPassword("");
      const destination =
        state?.from && state.from !== "/login" && state.from !== "/register"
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
        <p className="sc-muted">Sign in with your Smart Chanting username.</p>

        {state?.logoutWarning && (
          <div className="sc-alert sc-alert-warning" role="status">
            {state.logoutWarning}
          </div>
        )}

        {validationError && <ErrorMessage error={validationError} context="login" />}
        <ErrorMessage error={submitError} context="login" />

        <form onSubmit={handleSubmit} noValidate>
          <div className="sc-field">
            <label htmlFor="login-username">Username</label>
            <input
              id="login-username"
              type="text"
              autoComplete="username"
              placeholder="Enter your username"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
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