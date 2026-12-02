import React, { useState } from "react";
import { NavLink, Outlet, useNavigate } from "react-router-dom";
import { useAuth } from "../features/auth/AuthContext";
import { ErrorMessage } from "./ErrorMessage";

export const AppShell: React.FC = () => {
  const { user, logout } = useAuth();
  const navigate = useNavigate();
  const [loggingOut, setLoggingOut] = useState(false);
  const [logoutError, setLogoutError] = useState<string | null>(null);

  const handleLogout = async () => {
    setLoggingOut(true);
    setLogoutError(null);
    const outcome = await logout();
    setLoggingOut(false);
    navigate("/login", {
      replace: true,
      state: outcome.warning ? { logoutWarning: outcome.warning } : undefined,
    });
  };

  return (
    <div className="sc-shell">
      <header className="sc-topbar">
        <div className="sc-brand">
          <span className="sc-brand-title">Smart Chanting</span>
          <span className="sc-brand-sub">Step 1 Cloud Admin</span>
        </div>

        <nav className="sc-nav" aria-label="Primary navigation">
          <NavLink to="/devices" className={({ isActive }) => (isActive ? "sc-link active" : "sc-link")}>
            Devices
          </NavLink>
          <NavLink to="/invites" className={({ isActive }) => (isActive ? "sc-link active" : "sc-link")}>
            Invitations
          </NavLink>
          <NavLink to="/profile" className={({ isActive }) => (isActive ? "sc-link active" : "sc-link")}>
            Profile
          </NavLink>
          <NavLink to="/sessions" className={({ isActive }) => (isActive ? "sc-link active" : "sc-link")}>
            Sessions
          </NavLink>
        </nav>

        <div className="sc-user-bar">
          {user && (
            <span className="sc-user-pill">
              @{user.username}
            </span>
          )}
          <button
            type="button"
            className="sc-btn sc-btn-secondary"
            disabled={loggingOut}
            onClick={handleLogout}
          >
            {loggingOut ? "Signing out..." : "Sign out"}
          </button>
        </div>
      </header>

      <main className="sc-main">
        {logoutError && <ErrorMessage error={logoutError} />}
        <Outlet />
      </main>
    </div>
  );
};