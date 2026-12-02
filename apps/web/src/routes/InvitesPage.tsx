import React, { useCallback, useEffect, useState } from "react";
import { api } from "../lib/api";
import { ErrorMessage } from "../components/ErrorMessage";
import { LoadingState } from "../components/LoadingState";
import type { IncomingInviteItem, IncomingInvitesResponse } from "../types/contracts";

export const InvitesPage: React.FC = () => {
  const [invites, setInvites] = useState<IncomingInviteItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [actionMessage, setActionMessage] = useState<string | null>(null);
  const [busyInviteId, setBusyInviteId] = useState<string | null>(null);

  const loadInvites = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const data = await api<IncomingInvitesResponse>("/me/invites");
      setInvites(Array.isArray(data.invites) ? data.invites : []);
    } catch (err) {
      setError(err);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadInvites();
  }, [loadInvites]);

  const handleDecision = async (inviteId: string, decision: "accept" | "decline") => {
    setBusyInviteId(inviteId);
    setActionError(null);
    setActionMessage(null);
    try {
      await api<unknown>(
        `/me/invites/${encodeURIComponent(inviteId)}/${decision}`,
        { method: "POST" },
      );
      setActionMessage(
        decision === "accept" ? "Invitation accepted." : "Invitation declined.",
      );
      await loadInvites();
    } catch (err) {
      setActionError(err);
      await loadInvites().catch(() => undefined);
    } finally {
      setBusyInviteId(null);
    }
  };

  if (loading) {
    return <LoadingState label="Loading invitations..." />;
  }

  return (
    <section className="sc-section">
      <div className="sc-section-header">
        <div>
          <h1>Incoming Invitations</h1>
          <p className="sc-muted">
            Respond to pending device invitations. Status reflects the server state.
          </p>
        </div>
        <button type="button" className="sc-btn sc-btn-secondary" onClick={() => void loadInvites()}>
          Refresh
        </button>
      </div>

      <ErrorMessage error={error} />
      <ErrorMessage error={actionError} />
      {actionMessage && (
        <div className="sc-alert sc-alert-success" role="status">
          {actionMessage}
        </div>
      )}

      {invites.length === 0 ? (
        <div className="sc-card sc-empty">No incoming invitations found.</div>
      ) : (
        <div className="sc-table-wrap">
          <table className="sc-table">
            <thead>
              <tr>
                <th>Invite ID</th>
                <th>Device ID</th>
                <th>Role</th>
                <th>Invited By</th>
                <th>Status</th>
                <th>Expires</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {invites.map((invite) => {
                const isPending = invite.status === "pending";
                const isBusy = busyInviteId === invite.id;
                return (
                  <tr key={invite.id}>
                    <td>
                      <code>{invite.id}</code>
                    </td>
                    <td>
                      <code>{invite.device_id}</code>
                    </td>
                    <td>{invite.role}</td>
                    <td>
                      <code>{invite.invited_by}</code>
                    </td>
                    <td>
                      <span className="sc-badge">{invite.status}</span>
                    </td>
                    <td>{new Date(invite.expires_at).toLocaleString()}</td>
                    <td className="sc-actions-cell">
                      <button
                        type="button"
                        className="sc-btn sc-btn-primary sc-btn-sm"
                        disabled={!isPending || isBusy}
                        onClick={() => void handleDecision(invite.id, "accept")}
                      >
                        Accept
                      </button>
                      <button
                        type="button"
                        className="sc-btn sc-btn-secondary sc-btn-sm"
                        disabled={!isPending || isBusy}
                        onClick={() => void handleDecision(invite.id, "decline")}
                      >
                        Decline
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
};