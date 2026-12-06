import React, { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api } from "../lib/api";
import { useAuth } from "../features/auth/AuthContext";
import { getDevicePermissions } from "../features/members/permissions";
import { ErrorMessage } from "../components/ErrorMessage";
import { LoadingState } from "../components/LoadingState";
import { ConfirmDialog } from "../components/ConfirmDialog";
import { sendPlaybackCommand } from "../lib/playbackCommands";
import type {
  PlaybackCommand,
  PlaybackSnapshot,
  PlayerSource,
} from "../types/contracts";
import type {
  CreatedServiceTokenResponse,
  DeviceDetailResponse,
  DeviceInviteItem,
  DeviceInvitesResponse,
  DeviceMemberDTO,
  DeviceMembersResponse,
  DeviceStatusResponse,
  RoleName,
  ServiceTokenPublicDTO,
  ServiceTokensResponse,
  VolumeCommandRequest,
  VolumeCommandResponse,
} from "../types/contracts";

const ALL_SCOPES = ["status:read", "playback:control", "library:read"] as const;
type TokenScope = (typeof ALL_SCOPES)[number];

function isPlaybackSnapshot(value: unknown): value is PlaybackSnapshot {
  if (!value || typeof value !== "object") {
    return false;
  }

  const p = value as Record<string, unknown>;

  return (
    (p.state === "playing" || p.state === "paused") &&
    typeof p.trackId === "string" &&
    typeof p.trackTitle === "string" &&
    typeof p.isAlbum === "boolean" &&
    (p.albumId === null || typeof p.albumId === "string") &&
    (p.albumName === null || typeof p.albumName === "string") &&
    typeof p.loop === "boolean" &&
    typeof p.autoplay === "boolean" &&
    typeof p.positionMs === "number" &&
    Number.isFinite(p.positionMs) &&
    typeof p.durationMs === "number" &&
    Number.isFinite(p.durationMs)
  );
}

function normalizeStatusPayload(raw: unknown): DeviceStatusResponse {
  const obj = raw && typeof raw === "object"
    ? raw as Record<string, unknown>
    : {};

  const online = Boolean(obj.online);
  const locked = Boolean(obj.locked);

  const player: PlayerSource =
    obj.player === "sanctum" || obj.player === "external"
      ? obj.player
      : "none";

  const volume =
    typeof obj.volume === "number" && Number.isFinite(obj.volume)
      ? obj.volume
      : null;

  const volumeStep =
    typeof obj.volumeStep === "number" && Number.isFinite(obj.volumeStep)
      ? obj.volumeStep
      : null;

  const volumeSteps =
    typeof obj.volumeSteps === "number" && Number.isFinite(obj.volumeSteps)
      ? obj.volumeSteps
      : null;

  const reportedAt =
    typeof obj.reportedAt === "string" ? obj.reportedAt : null;

  let playback: DeviceStatusResponse["playback"] = null;

  if (player === "sanctum" && isPlaybackSnapshot(obj.playback)) {
    const p = obj.playback;

    playback = {
      state: p.state,
      trackId: p.trackId,
      trackTitle: p.trackTitle,
      isAlbum: p.isAlbum,
      albumId: p.albumId,
      albumName: p.albumName,
      loop: p.loop,
      autoplay: p.autoplay,
      positionMs: Math.max(0, p.positionMs),
      durationMs: Math.max(0, p.durationMs),
    };
  }

  return {
    online,
    locked,
    player,
    playback,
    volume,
    volumeStep,
    volumeSteps,
    reportedAt,
  };
}

function formatPlaybackTime(milliseconds: number): string {
  const totalSeconds = Math.floor(milliseconds / 1000);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;

  return hours > 0
    ? `${hours}:${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}`
    : `${minutes}:${String(seconds).padStart(2, "0")}`;
}

export const DevicePage: React.FC = () => {
  const { id: rawDeviceId } = useParams<{ id: string }>();
  const deviceId = rawDeviceId ?? "";
  const { user } = useAuth();
  const navigate = useNavigate();

  const [device, setDevice] = useState<DeviceDetailResponse | null>(null);
  const [members, setMembers] = useState<DeviceMemberDTO[]>([]);
  const [invites, setInvites] = useState<DeviceInviteItem[]>([]);
  const [tokens, setTokens] = useState<ServiceTokenPublicDTO[]>([]);

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);

  // Feedback banner
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [mutationError, setMutationError] = useState<unknown>(null);

  // Tablet volume card state
  const [tabletStatus, setTabletStatus] = useState<DeviceStatusResponse | null>(null);
  const [lastKnownVolume, setLastKnownVolume] = useState<number | null>(null);
  const [sliderValue, setSliderValue] = useState<number>(0);
  const [isDraggingSlider, setIsDraggingSlider] = useState<boolean>(false);
  const [sendingVolumeCmd, setSendingVolumeCmd] = useState<boolean>(false);
  const [volumeError, setVolumeError] = useState<unknown>(null);
  const [volumeFeedback, setVolumeFeedback] = useState<string | null>(null);
  const [sendingPlaybackCommand, setSendingPlaybackCommand] = useState(false);
  const [playbackError, setPlaybackError] = useState<unknown>(null);
  const [playbackFeedback, setPlaybackFeedback] = useState<string | null>(null);

  const isDraggingRef = useRef<boolean>(false);
  const pollInFlightRef = useRef<boolean>(false);
  const latestCommandAppliedAtRef = useRef<number>(0);
  const latestCommandSeqRef = useRef<number>(0);

  // Rename state
  const [renameValue, setRenameValue] = useState("");
  const [renaming, setRenaming] = useState(false);

  // Delete device state
  const [deletePassword, setDeletePassword] = useState("");
  const [deleteDialogOpen, setDeleteDialogOpen] = useState(false);
  const [deletingDevice, setDeletingDevice] = useState(false);

  // Member role & removal/leave state
  const [roleDrafts, setRoleDrafts] = useState<Record<string, RoleName>>({});
  const [updatingRoleUserId, setUpdatingRoleUserId] = useState<string | null>(null);
  const [memberToRemove, setMemberToRemove] = useState<DeviceMemberDTO | null>(null);
  const [removingMember, setRemovingMember] = useState(false);

  // Invite creation & cancellation state
  const [inviteIdentifier, setInviteIdentifier] = useState("");
  const [inviteRole, setInviteRole] = useState<RoleName>("regular");
  const [creatingInvite, setCreatingInvite] = useState(false);
  const [cancellingInviteId, setCancellingInviteId] = useState<string | null>(null);

  // Service token creation, one-time reveal & revocation state
  const [serviceName, setServiceName] = useState("");
  const [selectedScopes, setSelectedScopes] = useState<TokenScope[]>(["status:read"]);
  const [expiresAtInput, setExpiresAtInput] = useState("");
  const [creatingToken, setCreatingToken] = useState(false);
  const [revealedToken, setRevealedToken] = useState<CreatedServiceTokenResponse | null>(null);
  const [tokenAcknowledged, setTokenAcknowledged] = useState(false);
  const [copiedToken, setCopiedToken] = useState(false);
  const [tokenToRevoke, setTokenToRevoke] = useState<ServiceTokenPublicDTO | null>(null);
  const [revokingToken, setRevokingToken] = useState(false);

  const applyStatusSnapshot = useCallback((normalized: DeviceStatusResponse) => {
    if (typeof normalized.volume === "number" && Number.isFinite(normalized.volume)) {
      setLastKnownVolume(normalized.volume);
    }

    const reportedMs = normalized.reportedAt ? Date.parse(normalized.reportedAt) : Number.NaN;
    const isStalePoll =
      !Number.isNaN(reportedMs) &&
      latestCommandAppliedAtRef.current > 0 &&
      reportedMs < latestCommandAppliedAtRef.current;

      if (isStalePoll) {
        setTabletStatus((prev) =>
          prev
            ? {
                ...prev,
                online: normalized.online,
                locked: normalized.locked,
                reportedAt: normalized.reportedAt,
              }
            : normalized,
        );
        return;
      }

    setTabletStatus(normalized);
    if (
      !isDraggingRef.current &&
      typeof normalized.volume === "number" &&
      Number.isFinite(normalized.volume)
    ) {
      setSliderValue(normalized.volume);
    }
  }, []);

  const fetchTabletStatus = useCallback(
    async (options?: { ignoreStaleGuard?: boolean }): Promise<DeviceStatusResponse | null> => {
      if (!deviceId) return null;
      if (pollInFlightRef.current) return null;
      pollInFlightRef.current = true;
      try {
        const raw = await api<unknown>(`/devices/${encodeURIComponent(deviceId)}/status`, {
          skipRetry: true,
        });
        const normalized = normalizeStatusPayload(raw);
        if (options?.ignoreStaleGuard) {
          latestCommandAppliedAtRef.current = 0;
        }
        applyStatusSnapshot(normalized);
        return normalized;
      } catch {
        return null;
      } finally {
        pollInFlightRef.current = false;
      }
    },
    [deviceId, applyStatusSnapshot],
  );

  // Poll GET /devices/{id}/status every 3s while page is visible; stop when hidden or unmounted; never overlap.
  useEffect(() => {
    if (!deviceId) return;

    let cancelled = false;
    let timerId: number | null = null;

    const clearScheduled = () => {
      if (timerId !== null) {
        window.clearTimeout(timerId);
        timerId = null;
      }
    };

    const tick = async () => {
      if (cancelled || document.visibilityState !== "visible") {
        clearScheduled();
        return;
      }
      await fetchTabletStatus();
      if (!cancelled && document.visibilityState === "visible") {
        timerId = window.setTimeout(() => {
          void tick();
        }, 3000);
      }
    };

    const handleVisibilityChange = () => {
      clearScheduled();
      if (!cancelled && document.visibilityState === "visible") {
        void tick();
      }
    };

    document.addEventListener("visibilitychange", handleVisibilityChange);
    if (document.visibilityState === "visible") {
      void tick();
    }

    return () => {
      cancelled = true;
      clearScheduled();
      document.removeEventListener("visibilitychange", handleVisibilityChange);
    };
  }, [deviceId, fetchTabletStatus]);

  const sendVolumeCommand = useCallback(
    async (payload: VolumeCommandRequest) => {
      if (!deviceId) return;
      setSendingVolumeCmd(true);
      setVolumeError(null);
      setVolumeFeedback(null);

      try {
        const res = await api<VolumeCommandResponse>(
          `/devices/${encodeURIComponent(deviceId)}/commands`,
          {
            method: "POST",
            skipRetry: true,
            body: JSON.stringify(payload),
          },
        );

        const appliedAtMs = Date.now();
        latestCommandAppliedAtRef.current = appliedAtMs;
        if (typeof res.seq === "number" && res.seq > latestCommandSeqRef.current) {
          latestCommandSeqRef.current = res.seq;
        }

        if (typeof res.volume === "number" && Number.isFinite(res.volume)) {
          setLastKnownVolume(res.volume);
          if (!isDraggingRef.current) {
            setSliderValue(res.volume);
          }
          setTabletStatus((prev) =>
            prev
              ? {
                  ...prev,
                  volume: res.volume,
                }
              : prev,
          );
          setVolumeFeedback(`Volume set to ${res.volume}`);
        } else if (res.ok) {
          setVolumeFeedback("Volume command applied.");
        }
      } catch (err) {
        setVolumeError(err);
        await fetchTabletStatus({ ignoreStaleGuard: true });
      } finally {
        setSendingVolumeCmd(false);
      }
    },
    [deviceId, fetchTabletStatus],
  );

  const sendPlayerCommand = useCallback(
  async (command: PlaybackCommand) => {
    if (!deviceId) return;

    setSendingPlaybackCommand(true);
    setPlaybackError(null);
    setPlaybackFeedback(null);

    try {
      const result = await sendPlaybackCommand(deviceId, command);

      if (typeof result.seq === "number" &&
          result.seq > latestCommandSeqRef.current) {
        latestCommandSeqRef.current = result.seq;
      }

      latestCommandAppliedAtRef.current = Date.now();

      setPlaybackFeedback("Command applied.");

      await fetchTabletStatus({ ignoreStaleGuard: true });
    } catch (err) {
      setPlaybackError(err);
      await fetchTabletStatus({ ignoreStaleGuard: true });
    } finally {
      setSendingPlaybackCommand(false);
    }
  },
  [deviceId, fetchTabletStatus],
);

  const commitSliderVolume = useCallback(
    (levelToSend: number) => {
      const clamped = Math.max(0, Math.min(100, Math.round(levelToSend)));
      void sendVolumeCommand({
        commandId: crypto.randomUUID(),
        type: "setVolume",
        args: { level: clamped },
      });
    },
    [sendVolumeCommand],
  );

  const handleAdjustVolume = useCallback(
    (delta: -10 | 10) => {
      void sendVolumeCommand({
        commandId: crypto.randomUUID(),
        type: "adjustVolume",
        args: { delta },
      });
    },
    [sendVolumeCommand],
  );

  const loadDeviceAndMembers = useCallback(async () => {
    if (!deviceId) return;
    const encodedId = encodeURIComponent(deviceId);
    const [detailData, membersData] = await Promise.all([
      api<DeviceDetailResponse>(`/devices/${encodedId}`),
      api<DeviceMembersResponse>(`/devices/${encodedId}/members`),
    ]);

    setDevice(detailData);
    setRenameValue(detailData.device_name);

    const memberList = Array.isArray(membersData.members) ? membersData.members : [];
    setMembers(memberList);
    const nextDrafts: Record<string, RoleName> = {};
    for (const m of memberList) {
      nextDrafts[m.user_id] = m.role;
    }
    setRoleDrafts(nextDrafts);

    if (detailData.role === "admin" || detailData.role === "root_admin") {
      try {
        const inviteData = await api<DeviceInvitesResponse>(`/devices/${encodedId}/invites`);
        setInvites(Array.isArray(inviteData.invites) ? inviteData.invites : []);
      } catch {
        setInvites([]);
      }
    } else {
      setInvites([]);
    }

    if (detailData.role === "root_admin") {
      try {
        const tokenData = await api<ServiceTokensResponse>(`/devices/${encodedId}/tokens`);
        setTokens(Array.isArray(tokenData.tokens) ? tokenData.tokens : []);
      } catch {
        setTokens([]);
      }
    } else {
      setTokens([]);
    }
  }, [deviceId]);

  const initialLoad = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      await loadDeviceAndMembers();
    } catch (err) {
      setError(err);
    } finally {
      setLoading(false);
    }
  }, [loadDeviceAndMembers]);

  useEffect(() => {
    void initialLoad();
  }, [initialLoad]);

  const permissions = useMemo(
    () => getDevicePermissions(device?.role, user?.id ?? null, members),
    [device?.role, user?.id, members],
  );

  const handleRenameDevice = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!deviceId) return;
    setMutationError(null);
    setStatusMessage(null);
    const trimmed = renameValue.trim();
    if (trimmed.length < 1 || trimmed.length > 80) {
      setMutationError("Device name must be between 1 and 80 characters.");
      return;
    }
    setRenaming(true);
    try {
      await api<unknown>(`/devices/${encodeURIComponent(deviceId)}`, {
        method: "PATCH",
        body: JSON.stringify({ device_name: trimmed }),
      });
      setStatusMessage("Device renamed.");
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
    } finally {
      setRenaming(false);
    }
  };

  const handleDeleteDevice = async () => {
    if (!deviceId) return;
    setDeletingDevice(true);
    setMutationError(null);
    try {
      await api<unknown>(`/devices/${encodeURIComponent(deviceId)}`, {
        method: "DELETE",
        body: JSON.stringify({ password: deletePassword }),
      });
      setDeletePassword("");
      setDeleteDialogOpen(false);
      navigate("/devices", { replace: true });
    } catch (err) {
      setMutationError(err);
      setDeleteDialogOpen(false);
    } finally {
      setDeletingDevice(false);
    }
  };

  const handleRoleChange = async (member: DeviceMemberDTO) => {
    if (!deviceId) return;
    const nextRole = roleDrafts[member.user_id] ?? member.role;
    const evalResult = permissions.canChangeRoleOf(member, nextRole, user?.id ?? null, members);
    if (!evalResult.allowed) {
      setMutationError(evalResult.reason ?? "Role change is not permitted.");
      return;
    }
    if (evalResult.isNoOp) {
      setStatusMessage(`${member.username || member.user_id} already has role ${nextRole}.`);
      return;
    }

    setUpdatingRoleUserId(member.user_id);
    setMutationError(null);
    setStatusMessage(null);
    try {
      await api<unknown>(
        `/devices/${encodeURIComponent(deviceId)}/members/${encodeURIComponent(member.user_id)}`,
        {
          method: "PATCH",
          body: JSON.stringify({ role: nextRole }),
        },
      );
      setStatusMessage(`Updated role for ${member.username || member.user_id} to ${nextRole}.`);
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
      await loadDeviceAndMembers().catch(() => undefined);
    } finally {
      setUpdatingRoleUserId(null);
    }
  };

  const handleRemoveOrLeave = async () => {
    if (!deviceId || !memberToRemove) return;
    const isSelf = Boolean(user?.id && memberToRemove.user_id === user.id);
    setRemovingMember(true);
    setMutationError(null);
    setStatusMessage(null);
    try {
      await api<unknown>(
        `/devices/${encodeURIComponent(deviceId)}/members/${encodeURIComponent(memberToRemove.user_id)}`,
        {
          method: "DELETE",
        },
      );
      setMemberToRemove(null);
      if (isSelf) {
        navigate("/devices", { replace: true });
        return;
      }
      setStatusMessage("Member removed.");
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
      setMemberToRemove(null);
      await loadDeviceAndMembers().catch(() => undefined);
    } finally {
      setRemovingMember(false);
    }
  };

  const handleCreateInvite = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!deviceId) return;
    setMutationError(null);
    setStatusMessage(null);
    if (!inviteIdentifier.trim()) {
      setMutationError("Enter an existing user's username or email.");
      return;
    }
    setCreatingInvite(true);
    try {
      await api<unknown>(`/devices/${encodeURIComponent(deviceId)}/invites`, {
        method: "POST",
        body: JSON.stringify({
          identifier: inviteIdentifier.trim(),
          role: inviteRole,
        }),
      });
      setInviteIdentifier("");
      setStatusMessage("Invitation sent.");
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
    } finally {
      setCreatingInvite(false);
    }
  };

  const handleCancelInvite = async (inviteId: string) => {
    if (!deviceId) return;
    setCancellingInviteId(inviteId);
    setMutationError(null);
    setStatusMessage(null);
    try {
      await api<unknown>(
        `/devices/${encodeURIComponent(deviceId)}/invites/${encodeURIComponent(inviteId)}`,
        {
          method: "DELETE",
        },
      );
      setStatusMessage("Invitation cancelled.");
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
    } finally {
      setCancellingInviteId(null);
    }
  };

  const toggleScope = (scope: TokenScope) => {
    setSelectedScopes((prev) =>
      prev.includes(scope) ? prev.filter((s) => s !== scope) : [...prev, scope],
    );
  };

  const handleCreateToken = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!deviceId) return;
    setMutationError(null);
    setStatusMessage(null);

    if (!serviceName.trim()) {
      setMutationError("Service name is required.");
      return;
    }
    if (selectedScopes.length === 0) {
      setMutationError("Select at least one token scope.");
      return;
    }

    let parsedExpiresAt: string | null = null;
    if (expiresAtInput.trim()) {
      const dateVal = new Date(expiresAtInput.trim());
      if (Number.isNaN(dateVal.getTime())) {
        setMutationError("Expiration must be a valid date/time or left blank.");
        return;
      }
      parsedExpiresAt = dateVal.toISOString();
    }

    setCreatingToken(true);
    try {
      const created = await api<CreatedServiceTokenResponse>(
        `/devices/${encodeURIComponent(deviceId)}/tokens`,
        {
          method: "POST",
          body: JSON.stringify({
            service_name: serviceName.trim(),
            scopes: selectedScopes,
            expires_at: parsedExpiresAt,
          }),
        },
      );
      setServiceName("");
      setExpiresAtInput("");
      setTokenAcknowledged(false);
      setCopiedToken(false);
      setRevealedToken(created);
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
    } finally {
      setCreatingToken(false);
    }
  };

  const handleCopySecret = async () => {
    if (!revealedToken?.token) return;
    try {
      await navigator.clipboard.writeText(revealedToken.token);
      setCopiedToken(true);
    } catch {
      setCopiedToken(false);
    }
  };

  const handleCloseRevealDialog = () => {
    if (!tokenAcknowledged) return;
    setRevealedToken(null);
    setTokenAcknowledged(false);
    setCopiedToken(false);
  };

  const handleRevokeToken = async () => {
    if (!deviceId || !tokenToRevoke) return;
    setRevokingToken(true);
    setMutationError(null);
    setStatusMessage(null);
    try {
      await api<unknown>(
        `/devices/${encodeURIComponent(deviceId)}/tokens/${encodeURIComponent(tokenToRevoke.token_id)}`,
        {
          method: "DELETE",
        },
      );
      setTokenToRevoke(null);
      setStatusMessage("Service token revoked.");
      await loadDeviceAndMembers();
    } catch (err) {
      setMutationError(err);
      setTokenToRevoke(null);
    } finally {
      setRevokingToken(false);
    }
  };

  if (loading) {
    return <LoadingState label="Loading device details..." />;
  }

  if (error || !device) {
    return (
      <section className="sc-section">
        <Link to="/devices" className="sc-link">
          Back to devices
        </Link>
        <h1>Device</h1>
        <ErrorMessage error={error ?? "Device not found."} />
        <button type="button" className="sc-btn sc-btn-secondary" onClick={() => void initialLoad()}>
          Retry
        </button>
      </section>
    );
  }

  const selfMember = members.find((m) => m.user_id === user?.id) ?? null;
  const selfLeaveCheck = selfMember
    ? permissions.canSelfLeave(user?.id ?? null, members)
    : { allowed: false, reason: "Membership not found." };

  const isTabletOnline = Boolean(tabletStatus?.online);
  const isTabletLocked = Boolean(tabletStatus?.locked);
  const statusStateLabel = tabletStatus
    ? isTabletLocked
      ? "Locked"
      : isTabletOnline
        ? "Online"
        : "Offline"
    : "Unknown";

  const displayedVolume =
    typeof tabletStatus?.volume === "number" ? tabletStatus.volume : lastKnownVolume;
  const volumeControlsDisabled = !isTabletOnline || sendingVolumeCmd;
  const currentPlayback = tabletStatus?.playback ?? null;
const isSanctumActive = tabletStatus?.player === "sanctum";

const playbackControlsDisabled =
  !isTabletOnline ||
  !isSanctumActive ||
  !currentPlayback ||
  sendingPlaybackCommand;

const albumControlsDisabled =
  playbackControlsDisabled || !currentPlayback?.isAlbum;

  return (
    <section className="sc-section">
      <div className="sc-section-header">
        <div>
          <Link to="/devices" className="sc-breadcrumb-link">
            All devices
          </Link>
          <h1>{device.device_name}</h1>
        </div>
        <div className="sc-actions-row">
          <Link
            to={`/devices/${encodeURIComponent(device.id)}/tracks`}
            className="sc-btn sc-btn-secondary"
          >
            Track Library
          </Link>
          <span className="sc-badge">Your role: {device.role}</span>
        </div>
      </div>

      <ErrorMessage error={mutationError} />
      {statusMessage && (
        <div className="sc-alert sc-alert-success" role="status">
          {statusMessage}
        </div>
      )}

      {/* Tablet Volume Card (shown for every role) */}
      <div className="sc-card" aria-label="Tablet">
        <div className="sc-section-header">
          <h2>Tablet</h2>
          <span className="sc-badge">{statusStateLabel}</span>
        </div>

        <dl className="sc-meta-grid">
          <div>
            <dt>Volume</dt>
            <dd>
              {displayedVolume !== null ? (
                <>
                  <strong>{displayedVolume}</strong>
                  {!isTabletOnline && <span className="sc-muted"> (last known)</span>}
                </>
              ) : (
                <span className="sc-muted">Unavailable</span>
              )}
            </dd>
          </div>
          <div>
            <dt>Volume steps</dt>
            <dd>
              {typeof tabletStatus?.volumeSteps === "number"
                ? tabletStatus.volumeSteps
                : <span className="sc-muted">—</span>}
            </dd>
          </div>
          <div>
            <dt>Reported at</dt>
            <dd>
              {tabletStatus?.reportedAt ? (
                new Date(tabletStatus.reportedAt).toLocaleString()
              ) : (
                <span className="sc-muted">—</span>
              )}
            </dd>
          </div>
        </dl>

        <ErrorMessage error={volumeError} context="tablet_volume" />
        {volumeFeedback && (
          <div className="sc-alert sc-alert-success" role="status">
            {volumeFeedback}
          </div>
        )}

        <div className="sc-volume-controls">
          <button
            type="button"
            className="sc-btn sc-btn-secondary"
            aria-label="Decrease volume by 10"
            disabled={volumeControlsDisabled}
            onClick={() => handleAdjustVolume(-10)}
          >
            −
          </button>

          <div className="sc-slider-wrap">
            <label htmlFor="tablet-volume-slider">
              Volume level: <strong>{sliderValue}</strong>
              {isDraggingSlider && <span className="sc-muted"> (adjusting)</span>}
            </label>
            <input
              id="tablet-volume-slider"
              type="range"
              min={0}
              max={100}
              step={1}
              value={sliderValue}
              disabled={volumeControlsDisabled}
              onPointerDown={() => {
                isDraggingRef.current = true;
                setIsDraggingSlider(true);
              }}
              onPointerUp={(e) => {
                const releasedValue = Number((e.currentTarget as HTMLInputElement).value);
                isDraggingRef.current = false;
                setIsDraggingSlider(false);
                commitSliderVolume(releasedValue);
              }}
              onPointerCancel={() => {
                isDraggingRef.current = false;
                setIsDraggingSlider(false);
              }}
              onMouseDown={() => {
                isDraggingRef.current = true;
                setIsDraggingSlider(true);
              }}
              onMouseUp={(e) => {
                const releasedValue = Number((e.currentTarget as HTMLInputElement).value);
                isDraggingRef.current = false;
                setIsDraggingSlider(false);
                commitSliderVolume(releasedValue);
              }}
              onTouchStart={() => {
                isDraggingRef.current = true;
                setIsDraggingSlider(true);
              }}
              onTouchEnd={(e) => {
                const releasedValue = Number((e.currentTarget as HTMLInputElement).value);
                isDraggingRef.current = false;
                setIsDraggingSlider(false);
                commitSliderVolume(releasedValue);
              }}
              onChange={(e) => {
                const nextVal = Number(e.target.value);
                setSliderValue(nextVal);
                if (!isDraggingRef.current) {
                  commitSliderVolume(nextVal);
                }
              }}
            />
          </div>

          <button
            type="button"
            className="sc-btn sc-btn-secondary"
            aria-label="Increase volume by 10"
            disabled={volumeControlsDisabled}
            onClick={() => handleAdjustVolume(10)}
          >
            +
          </button>
        </div>

        <div className="sc-divider" />

        <h3>Media Player</h3>

        <dl className="sc-meta-grid">
          <div>
            <dt>Player</dt>
            <dd>
              {tabletStatus?.player === "sanctum"
                ? "Sanctum"
                : tabletStatus?.player === "external"
                  ? "External application"
                  : "None"}
            </dd>
          </div>

          <div>
            <dt>Playback</dt>
            <dd>
              {currentPlayback
                ? currentPlayback.state === "playing" ? "Playing" : "Paused"
                : "Not playing"}
            </dd>
          </div>

          <div>
            <dt>Current media</dt>
            <dd>{currentPlayback?.trackTitle ?? "—"}</dd>
          </div>

          <div>
            <dt>Album</dt>
            <dd>
              {currentPlayback?.isAlbum
                ? currentPlayback.albumName ?? "Unknown album"
                : "No album"}
            </dd>
          </div>

          <div>
            <dt>Loop</dt>
            <dd>
              {currentPlayback ? (currentPlayback.loop ? "On" : "Off") : "—"}
            </dd>
          </div>

          <div>
            <dt>Autoplay</dt>
            <dd>
              {currentPlayback?.isAlbum
                ? currentPlayback.autoplay ? "On" : "Off"
                : "—"}
            </dd>
          </div>
        </dl>

        {currentPlayback && (
          <div className="sc-field">
            <label>
              Position: {formatPlaybackTime(currentPlayback.positionMs)}
              {" / "}
              {formatPlaybackTime(currentPlayback.durationMs)}
            </label>

            <progress
              value={
                currentPlayback.durationMs > 0
                  ? Math.min(currentPlayback.positionMs, currentPlayback.durationMs)
                  : 0
              }
              max={Math.max(currentPlayback.durationMs, 1)}
              style={{ width: "100%" }}
            />
          </div>
        )}

        <ErrorMessage error={playbackError} context="tablet_playback" />

        {playbackFeedback && (
          <div className="sc-alert sc-alert-success" role="status">
            {playbackFeedback}
          </div>
        )}


<div className="sc-player-controls">
  <div className="sc-player-transport">
    <button
      type="button"
      className="sc-btn sc-btn-secondary sc-icon-btn"
      aria-label="Rewind 10 seconds"
      title="Rewind 10 seconds"
      disabled={playbackControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({ type: "seekBy", args: { seconds: -10 } })
      }
    >
      ↶10
    </button>

    <button
      type="button"
      className="sc-btn sc-btn-secondary sc-icon-btn"
      aria-label="Previous track"
      title="Previous track"
      disabled={albumControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({ type: "skipPrevious", args: {} })
      }
    >
      |◀
    </button>

    <button
      type="button"
      className="sc-btn sc-btn-primary sc-icon-btn sc-play-btn"
      aria-label={currentPlayback?.state === "playing" ? "Pause" : "Play"}
      title={currentPlayback?.state === "playing" ? "Pause" : "Play"}
      disabled={playbackControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({
          type: currentPlayback?.state === "playing" ? "pause" : "play",
          args: {},
        })
      }
    >
      {currentPlayback?.state === "playing" ? "Ⅱ" : "▶"}
    </button>

    <button
      type="button"
      className="sc-btn sc-btn-secondary sc-icon-btn"
      aria-label="Next track"
      title="Next track"
      disabled={albumControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({ type: "skipNext", args: {} })
      }
    >
      ▶|
    </button>

    <button
      type="button"
      className="sc-btn sc-btn-secondary sc-icon-btn"
      aria-label="Forward 10 seconds"
      title="Forward 10 seconds"
      disabled={playbackControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({ type: "seekBy", args: { seconds: 10 } })
      }
    >
      10↷
    </button>
  </div>

  <div className="sc-player-options">
    <button
      type="button"
      className={`sc-btn sc-btn-secondary sc-icon-btn ${
        currentPlayback?.loop ? "sc-control-active" : ""
      }`}
      aria-label={currentPlayback?.loop ? "Disable loop" : "Enable loop"}
      aria-pressed={Boolean(currentPlayback?.loop)}
      title={currentPlayback?.isAlbum ? "Loop album" : "Loop track"}
      disabled={playbackControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({
          type: "setLoop",
          args: { enabled: !currentPlayback?.loop },
        })
      }
    >
      ↻
    </button>

    <button
      type="button"
      className={`sc-btn sc-btn-secondary sc-icon-btn ${
        currentPlayback?.autoplay ? "sc-control-active" : ""
      }`}
      aria-label={currentPlayback?.autoplay ? "Disable autoplay" : "Enable autoplay"}
      aria-pressed={Boolean(currentPlayback?.autoplay)}
      title="Album autoplay"
      disabled={albumControlsDisabled}
      onClick={() =>
        void sendPlayerCommand({
          type: "setAutoplay",
          args: { enabled: !currentPlayback?.autoplay },
        })
      }
    >
      ⤳
    </button>
  </div>
</div>


      </div>

      {/* Device Details */}
      <div className="sc-card">
        <h2>Device Metadata</h2>
        <dl className="sc-meta-grid">
          <div>
            <dt>Device ID</dt>
            <dd>
              <code>{device.id}</code>
            </dd>
          </div>
          <div>
            <dt>Caller role</dt>
            <dd>{device.role}</dd>
          </div>
          <div>
            <dt>Membership version</dt>
            <dd>{device.membership_version}</dd>
          </div>
          <div>
            <dt>Library revision</dt>
            <dd>{device.library_revision}</dd>
          </div>
          <div>
            <dt>Created</dt>
            <dd>{new Date(device.created_at).toLocaleString()}</dd>
          </div>
          <div>
            <dt>Updated</dt>
            <dd>{new Date(device.updated_at).toLocaleString()}</dd>
          </div>
        </dl>

        {permissions.canRenameDevice && (
          <form onSubmit={handleRenameDevice} className="sc-inline-form">
            <div className="sc-field">
              <label htmlFor="device-rename-input">Rename device</label>
              <input
                id="device-rename-input"
                type="text"
                maxLength={80}
                value={renameValue}
                onChange={(e) => setRenameValue(e.target.value)}
                required
              />
            </div>
            <button type="submit" className="sc-btn sc-btn-primary" disabled={renaming}>
              {renaming ? "Saving..." : "Rename"}
            </button>
          </form>
        )}

        {selfMember && (
          <div className="sc-actions-row">
            <button
              type="button"
              className="sc-btn sc-btn-secondary"
              disabled={!selfLeaveCheck.allowed || removingMember}
              title={selfLeaveCheck.reason}
              onClick={() => setMemberToRemove(selfMember)}
            >
              Leave device
            </button>
            {!selfLeaveCheck.allowed && selfLeaveCheck.reason && (
              <span className="sc-muted">{selfLeaveCheck.reason}</span>
            )}
          </div>
        )}
      </div>

      {/* Members and Roles */}
      <div className="sc-card">
        <h2>Members ({members.length})</h2>
        {members.length === 0 ? (
          <p className="sc-muted">No members listed.</p>
        ) : (
          <div className="sc-table-wrap">
            <table className="sc-table">
              <thead>
                <tr>
                  <th>Member</th>
                  <th>User ID</th>
                  <th>Role</th>
                  <th>Added</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                {members.map((member) => {
                  const isSelf = Boolean(user?.id && member.user_id === user.id);
                  const displayName =
                    member.first_name || member.last_name
                      ? `${member.first_name ?? ""} ${member.last_name ?? ""}`.trim()
                      : member.username || member.user_id;

                  const candidateRoles: RoleName[] = (["regular", "admin", "root_admin"] as RoleName[]).filter(
                    (candidate) =>
                      permissions.canChangeRoleOf(member, candidate, user?.id ?? null, members).allowed,
                  );

                  const draftRole = roleDrafts[member.user_id] ?? member.role;
                  const roleEval = permissions.canChangeRoleOf(
                    member,
                    draftRole,
                    user?.id ?? null,
                    members,
                  );
                  const canSaveRole = roleEval.allowed && !roleEval.isNoOp;
                  const removeCheck = permissions.canRemoveMember(member, user?.id ?? null, members);

                  return (
                    <tr key={member.user_id}>
                      <td>
                        <strong>{displayName}</strong>
                        {member.username && <div className="sc-muted">@{member.username}</div>}
                        {isSelf && <span className="sc-badge sc-badge-accent">You</span>}
                      </td>
                      <td>
                        <code>{member.user_id}</code>
                      </td>
                      <td>
                        {candidateRoles.length > 1 ? (
                          <select
                            aria-label={`Role for ${displayName}`}
                            value={draftRole}
                            disabled={updatingRoleUserId === member.user_id}
                            onChange={(e) =>
                              setRoleDrafts((prev) => ({
                                ...prev,
                                [member.user_id]: e.target.value as RoleName,
                              }))
                            }
                          >
                            {candidateRoles.map((r) => (
                              <option key={r} value={r}>
                                {r}
                              </option>
                            ))}
                          </select>
                        ) : (
                          <span>{member.role}</span>
                        )}
                      </td>
                      <td>{new Date(member.added_at).toLocaleDateString()}</td>
                      <td className="sc-actions-cell">
                        {candidateRoles.length > 1 && (
                          <button
                            type="button"
                            className="sc-btn sc-btn-secondary sc-btn-sm"
                            disabled={!canSaveRole || updatingRoleUserId === member.user_id}
                            onClick={() => void handleRoleChange(member)}
                          >
                            {updatingRoleUserId === member.user_id ? "Saving..." : "Save role"}
                          </button>
                        )}
                        <button
                          type="button"
                          className="sc-btn sc-btn-danger sc-btn-sm"
                          disabled={!removeCheck.allowed || removingMember}
                          title={removeCheck.reason}
                          onClick={() => setMemberToRemove(member)}
                        >
                          {isSelf ? "Leave" : "Remove"}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {/* Device Invitations (admin and root_admin) */}
      {(device.role === "admin" || device.role === "root_admin") && (
        <div className="sc-card">
          <h2>Device Invitations</h2>
          <p className="sc-muted">
            Invitations expire after 7 days. One pending invite is allowed per user per device.
          </p>

          <form onSubmit={handleCreateInvite} className="sc-inline-form">
            <div className="sc-field">
              <label htmlFor="invite-identifier">Username or email</label>
              <input
                id="invite-identifier"
                type="text"
                placeholder="member@example.com"
                value={inviteIdentifier}
                onChange={(e) => setInviteIdentifier(e.target.value)}
                required
              />
            </div>

            <div className="sc-field">
              <label htmlFor="invite-role">Role</label>
              <select
                id="invite-role"
                value={inviteRole}
                onChange={(e) => setInviteRole(e.target.value as RoleName)}
              >
                <option value="regular">regular</option>
                <option value="admin">admin</option>
                {permissions.canInviteRootAdmin && <option value="root_admin">root_admin</option>}
              </select>
            </div>

            <button type="submit" className="sc-btn sc-btn-primary" disabled={creatingInvite}>
              {creatingInvite ? "Sending..." : "Send invite"}
            </button>
          </form>

          {invites.length === 0 ? (
            <p className="sc-muted">No invitations recorded for this device.</p>
          ) : (
            <div className="sc-table-wrap">
              <table className="sc-table">
                <thead>
                  <tr>
                    <th>Invite ID</th>
                    <th>Invitee User ID</th>
                    <th>Role</th>
                    <th>Status</th>
                    <th>Expires</th>
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {invites.map((inv) => {
                    const isPending = inv.status === "pending";
                    const canCancel =
                      isPending &&
                      (device.role === "root_admin" ||
                        (user?.id && inv.invited_by === user.id && device.role === "admin"));
                    return (
                      <tr key={inv.id}>
                        <td>
                          <code>{inv.id}</code>
                        </td>
                        <td>
                          <code>{inv.invitee_user_id}</code>
                        </td>
                        <td>{inv.role}</td>
                        <td>
                          <span className="sc-badge">{inv.status}</span>
                        </td>
                        <td>{new Date(inv.expires_at).toLocaleString()}</td>
                        <td>
                          <button
                            type="button"
                            className="sc-btn sc-btn-danger sc-btn-sm"
                            disabled={!canCancel || cancellingInviteId === inv.id}
                            onClick={() => void handleCancelInvite(inv.id)}
                          >
                            {cancellingInviteId === inv.id ? "Cancelling..." : "Cancel"}
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {/* Service Tokens (root_admin only) */}
      {permissions.canManageServiceTokens && (
        <div className="sc-card">
          <h2>Service Tokens</h2>
          <p className="sc-muted">
            Up to 20 active tokens per device. Plaintext secrets (<code>sct_...</code>) are
            displayed once upon creation and never retrievable afterward.
          </p>

          <form onSubmit={handleCreateToken} className="sc-token-form">
            <div className="sc-field">
              <label htmlFor="token-service-name">Service name</label>
              <input
                id="token-service-name"
                type="text"
                placeholder="Alexa"
                value={serviceName}
                onChange={(e) => setServiceName(e.target.value)}
                required
              />
            </div>

            <fieldset className="sc-field">
              <legend>Scopes</legend>
              <div className="sc-checkbox-row">
                {ALL_SCOPES.map((scope) => (
                  <label key={scope} className="sc-checkbox-label">
                    <input
                      type="checkbox"
                      checked={selectedScopes.includes(scope)}
                      onChange={() => toggleScope(scope)}
                    />
                    <code>{scope}</code>
                  </label>
                ))}
              </div>
            </fieldset>

            <div className="sc-field">
              <label htmlFor="token-expires-at">Expiration (optional ISO date/time)</label>
              <input
                id="token-expires-at"
                type="datetime-local"
                value={expiresAtInput}
                onChange={(e) => setExpiresAtInput(e.target.value)}
              />
            </div>

            <button type="submit" className="sc-btn sc-btn-primary" disabled={creatingToken}>
              {creatingToken ? "Creating..." : "Create token"}
            </button>
          </form>

          {tokens.length === 0 ? (
            <p className="sc-muted">No service tokens configured for this device.</p>
          ) : (
            <div className="sc-table-wrap">
              <table className="sc-table">
                <thead>
                  <tr>
                    <th>Token ID</th>
                    <th>Service</th>
                    <th>Kind</th>
                    <th>Scopes</th>
                    <th>Status</th>
                    <th>Expires</th>
                    <th>Last Used</th>
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {tokens.map((tok) => {
                    const isExpired =
                      tok.expires_at !== null && new Date(tok.expires_at).getTime() <= Date.now();
                    const isRevoked = tok.revoked_at !== null;
                    const stateLabel = isRevoked
                      ? "Revoked"
                      : isExpired
                        ? "Expired"
                        : "Active";

                    return (
                      <tr key={tok.token_id}>
                        <td>
                          <code>{tok.token_id}</code>
                        </td>
                        <td>{tok.service_name}</td>
                        <td>{tok.kind}</td>
                        <td>{tok.scopes.join(", ")}</td>
                        <td>
                          <span className="sc-badge">{stateLabel}</span>
                        </td>
                        <td>
                          {tok.expires_at ? new Date(tok.expires_at).toLocaleString() : "Never"}
                        </td>
                        <td>
                          {tok.last_used_at
                            ? new Date(tok.last_used_at).toLocaleString()
                            : "Never"}
                        </td>
                        <td>
                          <button
                            type="button"
                            className="sc-btn sc-btn-danger sc-btn-sm"
                            disabled={isRevoked || revokingToken}
                            onClick={() => setTokenToRevoke(tok)}
                          >
                            Revoke
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {/* Destructive Device Deletion (root_admin only) */}
      {permissions.canDeleteDevice && (
        <div className="sc-card sc-card-danger">
          <h2>Delete Device</h2>
          <p className="sc-muted">
            Soft-deletes this device and revokes its service tokens, sessions, and invitations.
            Password re-entry is required.
          </p>

          <form
            onSubmit={(e) => {
              e.preventDefault();
              setMutationError(null);
              if (!deletePassword) {
                setMutationError("Enter your password to delete this device.");
                return;
              }
              setDeleteDialogOpen(true);
            }}
            className="sc-inline-form"
          >
            <div className="sc-field">
              <label htmlFor="delete-device-password">Current password</label>
              <input
                id="delete-device-password"
                type="password"
                autoComplete="current-password"
                value={deletePassword}
                onChange={(e) => setDeletePassword(e.target.value)}
                required
              />
            </div>

            <button type="submit" className="sc-btn sc-btn-danger" disabled={deletingDevice}>
              Delete device
            </button>
          </form>
        </div>
      )}

      {/* One-time Token Reveal Dialog */}
      {revealedToken && (
        <div
          className="sc-modal-backdrop"
          role="dialog"
          aria-modal="true"
          aria-labelledby="sc-token-reveal-title"
        >
          <div className="sc-modal">
            <h3 id="sc-token-reveal-title">Service Token Created — Copy Now</h3>
            <p className="sc-alert sc-alert-warning">
              This secret is shown once and cannot be retrieved again after closing this dialog.
            </p>
            <div className="sc-field">
              <label htmlFor="revealed-secret-value">Token secret</label>
              <input
                id="revealed-secret-value"
                type="text"
                readOnly
                value={revealedToken.token}
              />
            </div>
            <p className="sc-muted">
              Service: <strong>{revealedToken.service_name}</strong> | Scopes:{" "}
              {revealedToken.scopes.join(", ")}
            </p>
            <div className="sc-actions-row">
              <button
                type="button"
                className="sc-btn sc-btn-secondary"
                onClick={() => void handleCopySecret()}
              >
                {copiedToken ? "Copied" : "Copy token"}
              </button>
            </div>
            <label className="sc-checkbox-label sc-token-ack">
              <input
                type="checkbox"
                checked={tokenAcknowledged}
                onChange={(e) => setTokenAcknowledged(e.target.checked)}
              />
              <span>I have copied this token and understand it cannot be shown again.</span>
            </label>
            <div className="sc-modal-actions">
              <button
                type="button"
                className="sc-btn sc-btn-primary"
                disabled={!tokenAcknowledged}
                onClick={handleCloseRevealDialog}
              >
                Close and discard secret
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Remove / Leave Member Confirm */}
      <ConfirmDialog
        open={Boolean(memberToRemove)}
        title={
          memberToRemove && user?.id && memberToRemove.user_id === user.id
            ? "Leave Device"
            : "Remove Device Member"
        }
        destructive
        busy={removingMember}
        confirmLabel={
          memberToRemove && user?.id && memberToRemove.user_id === user.id
            ? "Leave Device"
            : "Remove Member"
        }
        description={
          memberToRemove ? (
            <p>
              {user?.id && memberToRemove.user_id === user.id
                ? `Leave device "${device.device_name}"? Your device session and pending invites for this device will be revoked.`
                : `Remove ${memberToRemove.username || memberToRemove.user_id} (${memberToRemove.role}) from "${device.device_name}"?`}
            </p>
          ) : null
        }
        onCancel={() => setMemberToRemove(null)}
        onConfirm={() => void handleRemoveOrLeave()}
      />

      {/* Revoke Service Token Confirm */}
      <ConfirmDialog
        open={Boolean(tokenToRevoke)}
        title="Revoke Service Token"
        destructive
        busy={revokingToken}
        confirmLabel="Revoke Token"
        description={
          tokenToRevoke ? (
            <p>
              Revoke token <code>{tokenToRevoke.token_id}</code> for{" "}
              <strong>{tokenToRevoke.service_name}</strong>? External integrations using this token
              will immediately lose access.
            </p>
          ) : null
        }
        onCancel={() => setTokenToRevoke(null)}
        onConfirm={() => void handleRevokeToken()}
      />

      {/* Delete Device Confirm */}
      <ConfirmDialog
        open={deleteDialogOpen}
        title="Confirm Device Deletion"
        destructive
        busy={deletingDevice}
        confirmLabel="Delete Device"
        description={
          <p>
            Delete <strong>{device.device_name}</strong> (<code>{device.id}</code>)? This revokes
            all service tokens, sessions, and invites for the device.
          </p>
        }
        onCancel={() => setDeleteDialogOpen(false)}
        onConfirm={() => void handleDeleteDevice()}
      />
    </section>
  );
};