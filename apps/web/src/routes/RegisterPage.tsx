import React, { useState } from "react";
import { Link } from "react-router-dom";
import { api } from "../lib/api";
import { extractFieldError } from "../lib/apiErrors";
import { ErrorMessage } from "../components/ErrorMessage";
import type { RegisterResponse, UserPublicDTO } from "../types/contracts";

const USERNAME_REGEX = /^[a-z0-9_.]{3,30}$/;
const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export const RegisterPage: React.FC = () => {
  const [firstName, setFirstName] = useState("");
  const [lastName, setLastName] = useState("");
  const [username, setUsername] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");

  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [submitError, setSubmitError] = useState<unknown>(null);
  const [createdUser, setCreatedUser] = useState<UserPublicDTO | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const validate = (): boolean => {
    const nextErrors: Record<string, string> = {};
    const trimmedFirst = firstName.trim();
    const trimmedLast = lastName.trim();
    const trimmedUser = username.trim().toLowerCase();
    const normalizedEmail = email.trim().toLowerCase();

    if (trimmedFirst.length < 1 || trimmedFirst.length > 50) {
      nextErrors.first_name = "First name must be between 1 and 50 characters.";
    }
    if (trimmedLast.length < 1 || trimmedLast.length > 50) {
      nextErrors.last_name = "Last name must be between 1 and 50 characters.";
    }
    if (!USERNAME_REGEX.test(trimmedUser)) {
      nextErrors.username =
        "Username must be 3 to 30 lowercase characters using letters, numbers, underscores, or dots.";
    }
    if (!EMAIL_REGEX.test(normalizedEmail)) {
      nextErrors.email = "Please enter a valid email address.";
    }
    if (password.length < 10 || password.length > 200) {
      nextErrors.password = "Password must be between 10 and 200 characters.";
    }

    setFieldErrors(nextErrors);
    return Object.keys(nextErrors).length === 0;
  };

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    setSubmitError(null);
    if (!validate()) return;

    const normalizedUsername = username.trim().toLowerCase();
    const normalizedEmail = email.trim().toLowerCase();
    setUsername(normalizedUsername);
    setEmail(normalizedEmail);

    setSubmitting(true);
    try {
      const res = await api<RegisterResponse>("/auth/register", {
        method: "POST",
        skipAuth: true,
        body: JSON.stringify({
          first_name: firstName.trim(),
          last_name: lastName.trim(),
          username: normalizedUsername,
          email: normalizedEmail,
          password,
        }),
      });
      setCreatedUser(res.user);
      setPassword("");
    } catch (err) {
      const mappedField = extractFieldError(err, "register");
      if (mappedField) {
        setFieldErrors((prev) => ({
          ...prev,
          [mappedField.field]: mappedField.message,
        }));
      }
      setSubmitError(err);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="sc-auth-layout">
      <div className="sc-card sc-auth-card">
        <h1>Create Account</h1>
        <p className="sc-muted">
          Register a Smart Chanting cloud account. Your username is permanent and is the only
          identifier used to sign in.
        </p>

        {createdUser ? (
          <div className="sc-alert sc-alert-success">
            <h2>Account created</h2>
            <p>
              Account <strong>@{createdUser.username}</strong> ({createdUser.email}) has been
              registered. Sign in with your username and password to continue.
            </p>
            <div className="sc-actions-row">
              <Link to="/login" className="sc-btn sc-btn-primary">
                Proceed to Sign In
              </Link>
            </div>
          </div>
        ) : (
          <form onSubmit={handleSubmit} noValidate>
            <ErrorMessage error={submitError} context="register" />

            <div className="sc-form-grid-2">
              <div className="sc-field">
                <label htmlFor="reg-first-name">First name</label>
                <input
                  id="reg-first-name"
                  type="text"
                  autoComplete="given-name"
                  value={firstName}
                  onChange={(e) => {
                    setFirstName(e.target.value);
                    setFieldErrors((prev) => ({ ...prev, first_name: "" }));
                  }}
                  required
                />
                {fieldErrors.first_name && (
                  <span className="sc-field-error">{fieldErrors.first_name}</span>
                )}
              </div>

              <div className="sc-field">
                <label htmlFor="reg-last-name">Last name</label>
                <input
                  id="reg-last-name"
                  type="text"
                  autoComplete="family-name"
                  value={lastName}
                  onChange={(e) => {
                    setLastName(e.target.value);
                    setFieldErrors((prev) => ({ ...prev, last_name: "" }));
                  }}
                  required
                />
                {fieldErrors.last_name && (
                  <span className="sc-field-error">{fieldErrors.last_name}</span>
                )}
              </div>
            </div>

            <div className="sc-field">
              <label htmlFor="reg-username">Username</label>
              <input
                id="reg-username"
                type="text"
                autoComplete="username"
                placeholder="asha.rao"
                value={username}
                onChange={(e) => {
                  setUsername(e.target.value);
                  setFieldErrors((prev) => ({ ...prev, username: "" }));
                }}
                required
              />
              {fieldErrors.username && <span className="sc-field-error">{fieldErrors.username}</span>}
            </div>

            <div className="sc-field">
              <label htmlFor="reg-email">Email</label>
              <input
                id="reg-email"
                type="email"
                autoComplete="email"
                placeholder="asha@example.com"
                value={email}
                onChange={(e) => {
                  setEmail(e.target.value);
                  setFieldErrors((prev) => ({ ...prev, email: "" }));
                }}
                required
              />
              <span className="sc-muted">
                Must be unique. Used as account contact information only—email addresses cannot be
                used to sign in.
              </span>
              {fieldErrors.email && <span className="sc-field-error">{fieldErrors.email}</span>}
            </div>

            <div className="sc-field">
              <label htmlFor="reg-password">Password (10 to 200 characters)</label>
              <input
                id="reg-password"
                type="password"
                autoComplete="new-password"
                value={password}
                onChange={(e) => {
                  setPassword(e.target.value);
                  setFieldErrors((prev) => ({ ...prev, password: "" }));
                }}
                required
              />
              {fieldErrors.password && <span className="sc-field-error">{fieldErrors.password}</span>}
            </div>

            <button type="submit" className="sc-btn sc-btn-primary sc-btn-full" disabled={submitting}>
              {submitting ? "Registering..." : "Register"}
            </button>
          </form>
        )}

        <p className="sc-auth-footer">
          Already have an account? <Link to="/login">Sign in</Link>
        </p>
      </div>
    </div>
  );
};