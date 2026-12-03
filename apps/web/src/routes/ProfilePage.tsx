import React, { useCallback, useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { api } from "../lib/api";
import { extractFieldError } from "../lib/apiErrors";
import { useAuth } from "../features/auth/AuthContext";
import { ErrorMessage } from "../components/ErrorMessage";
import { LoadingState } from "../components/LoadingState";
import { ConfirmDialog } from "../components/ConfirmDialog";
import type { ChangePasswordResponse, UserPublicDTO } from "../types/contracts";

const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export const ProfilePage: React.FC = () => {
  const { refreshProfileSummary, forceLoggedOut } = useAuth();
  const navigate = useNavigate();

  const [profile, setProfile] = useState<UserPublicDTO | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<unknown>(null);

  // Profile edit state
  const [firstName, setFirstName] = useState("");
  const [lastName, setLastName] = useState("");
  const [email, setEmail] = useState("");
  const [profileFieldErrors, setProfileFieldErrors] = useState<Record<string, string>>({});
  const [profileSaving, setProfileSaving] = useState(false);
  const [profileError, setProfileError] = useState<unknown>(null);
  const [profileSuccess, setProfileSuccess] = useState<string | null>(null);

  // Password change state
  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [confirmNewPassword, setConfirmNewPassword] = useState("");
  const [passwordSaving, setPasswordSaving] = useState(false);
  const [passwordError, setPasswordError] = useState<unknown>(null);
  const [passwordSuccess, setPasswordSuccess] = useState<string | null>(null);

  // Delete account state
  const [deletePassword, setDeletePassword] = useState("");
  const [deleteConfirmOpen, setDeleteConfirmOpen] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState<unknown>(null);

  const loadProfile = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const data = await api<UserPublicDTO>("/me");
      setProfile(data);
      setFirstName(data.first_name);
      setLastName(data.last_name);
      setEmail(data.email);
      refreshProfileSummary(data);
    } catch (err) {
      setLoadError(err);
    } finally {
      setLoading(false);
    }
  }, [refreshProfileSummary]);

  useEffect(() => {
    void loadProfile();
  }, [loadProfile]);

  const handleProfileSave = async (event: React.FormEvent) => {
    event.preventDefault();
    setProfileError(null);
    setProfileSuccess(null);

    const nextFieldErrors: Record<string, string> = {};
    const trimmedFirst = firstName.trim();
    const trimmedLast = lastName.trim();
    const normalizedEmail = email.trim().toLowerCase();

    if (trimmedFirst.length < 1 || trimmedFirst.length > 50) {
      nextFieldErrors.first_name = "First name must be 1 to 50 characters.";
    }
    if (trimmedLast.length < 1 || trimmedLast.length > 50) {
      nextFieldErrors.last_name = "Last name must be 1 to 50 characters.";
    }
    if (!EMAIL_REGEX.test(normalizedEmail)) {
      nextFieldErrors.email = "Please enter a valid email address.";
    }

    setProfileFieldErrors(nextFieldErrors);
    if (Object.keys(nextFieldErrors).length > 0) {
      return;
    }

    setEmail(normalizedEmail);
    setProfileSaving(true);
    try {
      await api<UserPublicDTO>("/me", {
        method: "PATCH",
        body: JSON.stringify({
          first_name: trimmedFirst,
          last_name: trimmedLast,
          email: normalizedEmail,
        }),
      });
      const freshProfile = await api<UserPublicDTO>("/me");
      setProfile(freshProfile);
      setFirstName(freshProfile.first_name);
      setLastName(freshProfile.last_name);
      setEmail(freshProfile.email);
      refreshProfileSummary(freshProfile);
      setProfileSuccess("Profile updated.");
    } catch (err) {
      const mappedField = extractFieldError(err, "profile");
      if (mappedField) {
        setProfileFieldErrors((prev) => ({
          ...prev,
          [mappedField.field]: mappedField.message,
        }));
      }
      setProfileError(err);
    } finally {
      setProfileSaving(false);
    }
  };

  const handlePasswordChange = async (event: React.FormEvent) => {
    event.preventDefault();
    setPasswordError(null);
    setPasswordSuccess(null);

    if (!currentPassword) {
      setPasswordError("Current password is required.");
      return;
    }
    if (newPassword.length < 10 || newPassword.length > 200) {
      setPasswordError("New password must be 10 to 200 characters.");
      return;
    }
    if (newPassword !== confirmNewPassword) {
      setPasswordError("New password and confirmation do not match.");
      return;
    }

    setPasswordSaving(true);
    try {
      await api<ChangePasswordResponse>("/me/password", {
        method: "PUT",
        body: JSON.stringify({
          current_password: currentPassword,
          new_password: newPassword,
        }),
      });
      setCurrentPassword("");
      setNewPassword("");
      setConfirmNewPassword("");
      setPasswordSuccess("Password changed. All other active sessions have been revoked.");
    } catch (err) {
      setPasswordError(err);
    } finally {
      setPasswordSaving(false);
    }
  };

  const openDeleteConfirm = (event: React.FormEvent) => {
    event.preventDefault();
    setDeleteError(null);
    if (!deletePassword) {
      setDeleteError("Enter your current password to confirm account deletion.");
      return;
    }
    setDeleteConfirmOpen(true);
  };

  const executeAccountDeletion = async () => {
    setDeleting(true);
    setDeleteError(null);
    try {
      await api<unknown>("/me", {
        method: "DELETE",
        skipRetry: true,
        body: JSON.stringify({ password: deletePassword }),
      });
      setDeletePassword("");
      setDeleteConfirmOpen(false);
      forceLoggedOut();
      navigate("/login", { replace: true });
    } catch (err) {
      setDeleteError(err);
      setDeleteConfirmOpen(false);
    } finally {
      setDeleting(false);
    }
  };

  if (loading) {
    return <LoadingState label="Loading profile..." />;
  }

  if (loadError || !profile) {
    return (
      <section className="sc-section">
        <h1>Account Profile</h1>
        <ErrorMessage error={loadError ?? "Unable to load profile."} context="profile" />
        <button type="button" className="sc-btn sc-btn-secondary" onClick={() => void loadProfile()}>
          Retry
        </button>
      </section>
    );
  }

  return (
    <section className="sc-section">
      <h1>Account Profile</h1>

      <div className="sc-card">
        <h2>Profile Details</h2>
        <dl className="sc-meta-grid">
          <div>
            <dt>Username (immutable sign-in ID)</dt>
            <dd>@{profile.username}</dd>
          </div>
          <div>
            <dt>Email verified</dt>
            <dd>{profile.email_verified ? "Verified" : "Unverified"}</dd>
          </div>
          <div>
            <dt>Created</dt>
            <dd>{new Date(profile.created_at).toLocaleString()}</dd>
          </div>
          <div>
            <dt>Last updated</dt>
            <dd>{new Date(profile.updated_at).toLocaleString()}</dd>
          </div>
        </dl>

        <form onSubmit={handleProfileSave} noValidate>
          <ErrorMessage error={profileError} context="profile" />
          {profileSuccess && (
            <div className="sc-alert sc-alert-success" role="status">
              {profileSuccess}
            </div>
          )}

          <div className="sc-form-grid-2">
            <div className="sc-field">
              <label htmlFor="profile-first-name">First name</label>
              <input
                id="profile-first-name"
                type="text"
                value={firstName}
                onChange={(e) => {
                  setFirstName(e.target.value);
                  setProfileFieldErrors((prev) => ({ ...prev, first_name: "" }));
                }}
                required
              />
              {profileFieldErrors.first_name && (
                <span className="sc-field-error">{profileFieldErrors.first_name}</span>
              )}
            </div>

            <div className="sc-field">
              <label htmlFor="profile-last-name">Last name</label>
              <input
                id="profile-last-name"
                type="text"
                value={lastName}
                onChange={(e) => {
                  setLastName(e.target.value);
                  setProfileFieldErrors((prev) => ({ ...prev, last_name: "" }));
                }}
                required
              />
              {profileFieldErrors.last_name && (
                <span className="sc-field-error">{profileFieldErrors.last_name}</span>
              )}
            </div>
          </div>

          <div className="sc-field">
            <label htmlFor="profile-email">Email</label>
            <input
              id="profile-email"
              type="email"
              value={email}
              onChange={(e) => {
                setEmail(e.target.value);
                setProfileFieldErrors((prev) => ({ ...prev, email: "" }));
              }}
              required
            />
            <span className="sc-muted">
              Updating your email changes your contact address only. Your login username remains{" "}
              <strong>@{profile.username}</strong>.
            </span>
            {profileFieldErrors.email && (
              <span className="sc-field-error">{profileFieldErrors.email}</span>
            )}
          </div>

          <button type="submit" className="sc-btn sc-btn-primary" disabled={profileSaving}>
            {profileSaving ? "Saving..." : "Save profile"}
          </button>
        </form>
      </div>

      <div className="sc-card">
        <h2>Change Password</h2>
        <p className="sc-muted">
          Changing your password revokes other active sessions. Your current session remains active
          unless re-authentication is required.
        </p>

        <form onSubmit={handlePasswordChange} noValidate>
          <ErrorMessage error={passwordError} context="profile" />
          {passwordSuccess && (
            <div className="sc-alert sc-alert-success" role="status">
              {passwordSuccess}
            </div>
          )}

          <div className="sc-field">
            <label htmlFor="current-password">Current password</label>
            <input
              id="current-password"
              type="password"
              autoComplete="current-password"
              value={currentPassword}
              onChange={(e) => setCurrentPassword(e.target.value)}
              required
            />
          </div>

          <div className="sc-form-grid-2">
            <div className="sc-field">
              <label htmlFor="new-password">New password (10 to 200 characters)</label>
              <input
                id="new-password"
                type="password"
                autoComplete="new-password"
                value={newPassword}
                onChange={(e) => setNewPassword(e.target.value)}
                required
              />
            </div>

            <div className="sc-field">
              <label htmlFor="confirm-new-password">Confirm new password</label>
              <input
                id="confirm-new-password"
                type="password"
                autoComplete="new-password"
                value={confirmNewPassword}
                onChange={(e) => setConfirmNewPassword(e.target.value)}
                required
              />
            </div>
          </div>

          <button type="submit" className="sc-btn sc-btn-primary" disabled={passwordSaving}>
            {passwordSaving ? "Updating password..." : "Update password"}
          </button>
        </form>
      </div>

      <div className="sc-card sc-card-danger">
        <h2>Delete Account</h2>
        <p className="sc-muted">
          Permanently deletes account <strong>@{profile.username}</strong> ({profile.email}). This
          cannot be undone. If you are the sole <code>root_admin</code> of any live device, the
          server will reject deletion.
        </p>

        <form onSubmit={openDeleteConfirm} noValidate>
          <ErrorMessage error={deleteError} context="profile" />

          <div className="sc-field">
            <label htmlFor="delete-account-password">Confirm current password</label>
            <input
              id="delete-account-password"
              type="password"
              autoComplete="current-password"
              value={deletePassword}
              onChange={(e) => setDeletePassword(e.target.value)}
              required
            />
          </div>

          <button type="submit" className="sc-btn sc-btn-danger" disabled={deleting}>
            Delete account
          </button>
        </form>
      </div>

      <ConfirmDialog
        open={deleteConfirmOpen}
        title="Confirm Account Deletion"
        destructive
        busy={deleting}
        confirmLabel="Permanently Delete Account"
        description={
          <p>
            You are about to permanently delete <strong>@{profile.username}</strong> ({profile.email}
            ). This action is irreversible.
          </p>
        }
        onCancel={() => setDeleteConfirmOpen(false)}
        onConfirm={() => void executeAccountDeletion()}
      />
    </section>
  );
};