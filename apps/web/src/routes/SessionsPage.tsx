import React, { useCallback, useEffect, useState } from "react";
import { api } from "../lib/api";
import { decodeJwtSid } from "../lib/apiErrors";
import { useAuth } from "../features/auth/AuthContext";
import { ErrorMessage } from "../components/ErrorMessage";
import { LoadingState } from "../components/LoadingState";
import { ConfirmDialog } from "../components/ConfirmDialog";
import type { SessionItem, SessionsResponse } from "../types/contracts";

export const SessionsPage: React.FC = () => {
  const { accessToken } = useAuth();
  const currentSid = decodeJwtSid(accessToken);

  const [sessions, setSessions] = useState<SessionItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [actionSuccess, setActionSuccess] = useState<string | null>(null);
  const [targetSession, setTargetSession] = useState<SessionItem | null>(null);
  const [revokingId, setRevokingId] = useState<string | null>(null);

  const loadSessions = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const data = await api<SessionsResponse>("/me/sessions");
      setSessions(Array.isArray(data.sessions) ? data.sessions : []);
    } catch (err) {
      setError(err);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadSessions();
  }, [loadSessions]);

  const handleRevokeSession = async () => {
    if (!targetSession) return;
    const id = targetSession.id;
    setRevokingId(id);
    setActionError(null);
    setActionSuccess(null);
    try {
      await api<unknown>(`/me/sessions/${encodeURIComponent(id)}`, {
        method: "DELETE",
      });
      setTargetSession(null);
      setActionSuccess("Session revoked.");
      await loadSessions();
    } catch (err) {
      setActionError(err);
      setTargetSession(null);
    } finally {
      setRevokingId(null);
    }
  };

  if (loading) {
    return <LoadingState label="Loading sessions..." />;
  }

  return (
    <section className="sc-section">
      <div className="sc-section-header">
        <div>
          <h1>Active Sessions</h1>
          <p className="sc-muted">Review and revoke active sessions across clients.</p>
        </div>
        <button type="button" className="sc-btn sc-btn-secondary" onClick={() => void loadSessions()}>
          Refresh
        </button>
      </div>

      <ErrorMessage error={error} />
      <ErrorMessage error={actionError} />
      {actionSuccess && (
        <div className="sc-alert sc-alert-success" role="status">
          {actionSuccess}
        </div>
      )}

      {sessions.length === 0 ? (
        <div className="sc-card sc-empty">No active sessions found.</div>
      ) : (
        <div className="sc-table-wrap">
          <table className="sc-table">
            <thead>
              <tr>
                <th>Session</th>
                <th>Client</th>
                <th>Device ID</th>
                <th>User Agent</th>
                <th>Last Used</th>
                <th>Expires</th>
                <th>Action</th>
              </tr>
            </thead>
            <tbody>
              {sessions.map((session) => {
                const isCurrent = Boolean(currentSid && session.id === currentSid);
                return (
                  <tr key={session.id}>
                    <td>
                      <code>{session.id}</code>
                      {isCurrent && <span className="sc-badge sc-badge-accent">Current token sid</span>}
                    </td>
                    <td>{session.client || "unknown"}</td>
                    <td>{session.device_id ?? "â€”"}</td>
                    <td className="sc-cell-wrap">{session.user_agent || "Not reported"}</td>
                    <td>{new Date(session.last_used_at).toLocaleString()}</td>
                    <td>{new Date(session.expires_at).toLocaleString()}</td>
                    <td>
                      <button
                        type="button"
                        className="sc-btn sc-btn-danger sc-btn-sm"
                        disabled={revokingId === session.id}
                        onClick={() => setTargetSession(session)}
                      >
                        {revokingId === session.id ? "Revoking..." : "Revoke"}
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}

      <ConfirmDialog
        open={Boolean(targetSession)}
        title="Revoke Session"
        destructive
        busy={Boolean(revokingId)}
        confirmLabel="Revoke Session"
        description={
          targetSession ? (
            <p>
              Revoke session <code>{targetSession.id}</code> ({targetSession.client})?
            </p>
          ) : null
        }
        onCancel={() => setTargetSession(null)}
        onConfirm={() => void handleRevokeSession()}
      />
    </section>
  );
};