import React, { useState } from "react";
import { Link } from "react-router-dom";
import { api } from "../lib/api";
import { ErrorMessage } from "../components/ErrorMessage";
import type { RegisterResponse, UserPublicDTO } from "../types/contracts";

const USERNAME_REGEX = /^[a-z0-9_.]{3,30}$/;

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
    const trimmedUser = username.trim();
    const trimmedEmail = email.trim();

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
    if (!trimmedEmail || !trimmedEmail.includes("@")) {
      nextErrors.email = "A valid email address is required.";
    }
    // Password is checked for length only and sent untouched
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

    setSubmitting(true);
    try {
      const res = await api<RegisterResponse>("/auth/register", {
        method: "POST",
        skipAuth: true,
        body: JSON.stringify({
          first_name: firstName.trim(),
          last_name: lastName.trim(),
          username: username.trim(),
          email: email.trim().toLowerCase(),
          password,
        }),
      });
      setCreatedUser(res.user);
      setPassword("");
    } catch (err) {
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
          Register a Smart Chanting cloud account. Username is permanent once created.
        </p>

        {createdUser ? (
          <div className="sc-alert sc-alert-success">
            <h2>Account created</h2>
            <p>
              Account <strong>@{createdUser.username}</strong> ({createdUser.email}) has been
              registered. Sign in with your credentials to start a session.
            </p>
            <div className="sc-actions-row">
              <Link to="/login" className="sc-btn sc-btn-primary">
                Proceed to Sign In
              </Link>
            </div>
          </div>
        ) : (
          <form onSubmit={handleSubmit} noValidate>
            <ErrorMessage error={submitError} />

            <div className="sc-form-grid-2">
              <div className="sc-field">
                <label htmlFor="reg-first-name">First name</label>
                <input
                  id="reg-first-name"
                  type="text"
                  autoComplete="given-name"
                  value={firstName}
                  onChange={(e) => setFirstName(e.target.value)}
                  required
                />
                {fieldErrors.first_name && <span className="sc-field-error">{fieldErrors.first_name}</span>}
              </div>

              <div className="sc-field">
                <label htmlFor="reg-last-name">Last name</label>
                <input
                  id="reg-last-name"
                  type="text"
                  autoComplete="family-name"
                  value={lastName}
                  onChange={(e) => setLastName(e.target.value)}
                  required
                />
                {fieldErrors.last_name && <span className="sc-field-error">{fieldErrors.last_name}</span>}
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
                onChange={(e) => setUsername(e.target.value)}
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
                onChange={(e) => setEmail(e.target.value)}
                required
              />
              {fieldErrors.email && <span className="sc-field-error">{fieldErrors.email}</span>}
            </div>

            <div className="sc-field">
              <label htmlFor="reg-password">Password (10 to 200 characters)</label>
              <input
                id="reg-password"
                type="password"
                autoComplete="new-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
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