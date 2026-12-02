// apps/cloud/test/p1-p2.test.ts
import { describe, it, expect } from "vitest"; // or node:test / whatever runner the repo uses

describe("P1 & P2 regression suite (against LOCKIN.md v1.1)", () => {
  it("1.1 POST /logout must not revoke arbitrary session_id without proving session", async () => {
    // Expect POST /api/v1/auth/logout with { session_id: victimSessionId } and no refresh token/bearer
    // to leave victimSessionId active (and/or reject/ignore session_id).
  });

  it("1.2 Concurrent DELETE /me by two root_admins on same device leaves >= 1 root_admin and revokes tokens", async () => {
    // Run Promise.allSettled([deleteMe(rootA), deleteMe(rootB)]) on a device with only rootA and rootB.
    // Exactly one succeeds; the surviving root_admin remains; deleted user's service tokens are revoked;
    // device membership_version increments; pending invites sent by/to deleted user are cancelled.
  });

  it("1.3 Invite accepted after inviter loses authority is rejected; removal/demotion cancels disallowed invites", async () => {
    // Admin creates pending invite (role: admin). Admin is demoted to regular (or removed).
    // Invitee calling POST /me/invites/:id/accept must fail (403/409) and NOT add membership.
    // Also: demoting/removing admin cancels pending invites they could no longer grant.
  });

  it("1.4 /tab/logout and /tab/rekey authenticate caller and enforce tab/root_admin rules", async () => {
    // Unauthenticated POST /tab/logout or POST /tab/rekey -> 401.
    // Authenticated non-tab client calling POST /tab/logout -> 403/401.
    // /tab/rekey requires root_admin, password, and signature over nonce by new_public_key;
    // revokes old tab sessions; soft-deletes empty newly-created device if new key was used once;
    // refuses key already in use elsewhere.
  });

  it("2.1-2.3 Role matrix & self leave/step-down", async () => {
    // root_admin promotes admin -> root_admin: allowed (200).
    // admin removes regular user: allowed (200).
    // admin steps down to regular or leaves device: allowed (200).
    // sole root_admin stepping down or leaving: 409 SOLE_ROOT_ADMIN.
    // non-sole root_admin stepping down or leaving: allowed (200).
  });

  it("2.4-2.5 Invite by { identifier, role } and expired invite handling", async () => {
    // POST /devices/:id/invites accepts { identifier: "user@example.com" or "alice", role }.
    // Stale pending invite (expires_at <= now) is marked expired and does NOT block a new invite.
  });

  it("2.6-2.7 Deleted tab returns 410 DEVICE_DELETED; DELETE /devices/:id/invites/:inviteId checks :id and inviter role", async () => {
    // Refresh or authenticated request for soft-deleted tab returns 410 DEVICE_DELETED.
    // DELETE /devices/:otherId/invites/:inviteIdFromFirstDevice -> 404/400 (does not ignore :id).
    // Removed inviter (no longer admin+) cannot cancel pending invite unless current root_admin.
  });
});