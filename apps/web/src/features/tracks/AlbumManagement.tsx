import React, { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { api } from "../../lib/api";
import { ApiError } from "../../lib/apiErrors";
import { sendPlaybackCommand } from "../../lib/playbackCommands";
import { ErrorMessage } from "../../components/ErrorMessage";
import { ConfirmDialog } from "../../components/ConfirmDialog";
import type {
  AlbumMutationResponse,
  DeviceAlbum,
  DeviceAlbumsResponse,
  DeviceTrack,
} from "../../types/contracts";

type MediaType = "audio" | "video";

interface AlbumManagementProps {
  deviceId: string;
  tracks: DeviceTrack[];
  canEdit: boolean;
}

interface CreateAlbumPayload {
  name: string;
  description: string;
  media_type: MediaType;
  track_ids: string[];
}

interface PendingCreateAttempt {
  key: string;
  serializedPayload: string;
}

function createIdempotencyKey(): string {
  if (typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }

  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;

  const hex = Array.from(bytes, (value) =>
    value.toString(16).padStart(2, "0"),
  ).join("");

  return [
    hex.slice(0, 8),
    hex.slice(8, 12),
    hex.slice(12, 16),
    hex.slice(16, 20),
    hex.slice(20),
  ].join("-");
}

function isAmbiguousFailure(error: unknown): boolean {
  if (!(error instanceof ApiError)) return true;

  return (
    error.status === 0 ||
    error.status === 408 ||
    error.status === 429 ||
    error.status >= 500
  );
}

function formatUpdatedAt(value?: string): string {
  if (!value) return "—";

  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "—" : date.toLocaleString();
}

function moveItem(items: string[], index: number, offset: -1 | 1): string[] {
  const target = index + offset;
  if (target < 0 || target >= items.length) return items;

  const next = [...items];
  [next[index], next[target]] = [next[target], next[index]];
  return next;
}

export const AlbumManagement: React.FC<AlbumManagementProps> = ({
  deviceId,
  tracks,
  canEdit,
}) => {
  const [albums, setAlbums] = useState<DeviceAlbum[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [status, setStatus] = useState("");
  const [playingAlbumId, setPlayingAlbumId] = useState<string | null>(null);
  const [playbackError, setPlaybackError] = useState<unknown>(null);

  const [selectedAlbumId, setSelectedAlbumId] = useState<string | null>(null);
  const [editName, setEditName] = useState("");
  const [editDescription, setEditDescription] = useState("");
  const [orderedTrackIds, setOrderedTrackIds] = useState<string[]>([]);
  const [savingAlbum, setSavingAlbum] = useState(false);

  const [createOpen, setCreateOpen] = useState(false);
  const [createName, setCreateName] = useState("");
  const [createDescription, setCreateDescription] = useState("");
  const [createMediaType, setCreateMediaType] = useState<MediaType>("audio");
  const [createTrackIds, setCreateTrackIds] = useState<string[]>([]);
  const [creating, setCreating] = useState(false);
  const [createRetryPending, setCreateRetryPending] = useState(false);
  const [createError, setCreateError] = useState<unknown>(null);
  const createAttemptRef = useRef<PendingCreateAttempt | null>(null);

  const [deletingAlbum, setDeletingAlbum] = useState<DeviceAlbum | null>(null);
  const [deleting, setDeleting] = useState(false);

  const selectedAlbum = useMemo(
    () => albums.find((album) => album.id === selectedAlbumId) ?? null,
    [albums, selectedAlbumId],
  );

  const trackById = useMemo(
    () => new Map(tracks.map((track) => [track.id, track])),
    [tracks],
  );

  // The track IDs are cloud DeviceTrack.id values, scoped by the parent
  // to the currently selected device.
  const trackIdSignature = useMemo(
    () => tracks.map((track) => track.id).sort().join("|"),
    [tracks],
  );

  const refreshAlbums = useCallback(async (): Promise<DeviceAlbum[]> => {
    const result = await api<DeviceAlbumsResponse>(
      `/devices/${encodeURIComponent(deviceId)}/albums`,
    );

    const next = Array.isArray(result.albums) ? result.albums : [];
    setAlbums(next);
    return next;
  }, [deviceId]);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setError(null);
    setAlbums([]);
    setSelectedAlbumId(null);

    void api<DeviceAlbumsResponse>(
      `/devices/${encodeURIComponent(deviceId)}/albums`,
    )
      .then((result) => {
        if (active) {
          setAlbums(Array.isArray(result.albums) ? result.albums : []);
        }
      })
      .catch((loadError) => {
        if (active) setError(loadError);
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, [deviceId]);

  // Track deletion updates album membership on the backend. Refresh when
  // the active device's cloud track IDs change so open album details stay current.
  const previousTrackSignature = useRef(trackIdSignature);

  useEffect(() => {
    if (previousTrackSignature.current === trackIdSignature) return;
    previousTrackSignature.current = trackIdSignature;

    void refreshAlbums()
      .then((next) => {
        if (!selectedAlbumId) return;

        const fresh = next.find((album) => album.id === selectedAlbumId);
        if (fresh) {
          setEditName(fresh.name);
          setEditDescription(fresh.description ?? "");
          setOrderedTrackIds([...fresh.track_ids]);
        } else {
          setSelectedAlbumId(null);
        }
      })
      .catch(setError);
  }, [trackIdSignature, refreshAlbums, selectedAlbumId]);

  const refresh = async () => {
    setRefreshing(true);
    setError(null);

    try {
      const next = await refreshAlbums();

      if (selectedAlbumId) {
        const fresh = next.find((album) => album.id === selectedAlbumId);
        if (fresh) {
          setEditName(fresh.name);
          setEditDescription(fresh.description ?? "");
          setOrderedTrackIds(fresh.track_ids);
        } else {
          setSelectedAlbumId(null);
        }
      }
    } catch (refreshError) {
      setError(refreshError);
    } finally {
      setRefreshing(false);
    }
  };

  const openAlbum = (album: DeviceAlbum) => {
    setError(null);
    setStatus("");
    setSelectedAlbumId(album.id);
    setEditName(album.name);
    setEditDescription(album.description ?? "");
    setOrderedTrackIds([...album.track_ids]);
  };

const playAlbumOnTablet = async (album: DeviceAlbum) => {
  setPlayingAlbumId(album.id);
  setPlaybackError(null);
  setStatus("");

  try {
    await sendPlaybackCommand(deviceId, {
      type: "playAlbum",
      args: { albumId: album.id },
    });

    setStatus(`Playing "${album.name}" on tablet.`);
  } catch (error) {
    setPlaybackError(error);
  } finally {
    setPlayingAlbumId(null);
  }
};

  const closeAlbum = () => {
    setSelectedAlbumId(null);
    setError(null);
    setStatus("");
  };

  const updateCreateMediaType = (value: MediaType) => {
    setCreateMediaType(value);
    setCreateTrackIds([]);
  };

  const toggleCreateTrack = (trackId: string, checked: boolean) => {
    setCreateTrackIds((current) =>
      checked
        ? current.includes(trackId) ? current : [...current, trackId]
        : current.filter((id) => id !== trackId),
    );
  };

  const toggleAlbumTrack = (trackId: string, checked: boolean) => {
    setOrderedTrackIds((current) =>
      checked
        ? current.includes(trackId) ? current : [...current, trackId]
        : current.filter((id) => id !== trackId),
    );
  };

  const resetCreateForm = () => {
    setCreateName("");
    setCreateDescription("");
    setCreateMediaType("audio");
    setCreateTrackIds([]);
    setCreateError(null);
    setCreateRetryPending(false);
    createAttemptRef.current = null;
  };

  const submitCreateAlbum = async () => {
    const name = createName.trim();
    const description = createDescription.trim();

    if (!name || name.length > 200) {
      setCreateError("Album name must contain between 1 and 200 characters.");
      return;
    }

    if (description.length > 1000) {
      setCreateError("Description cannot exceed 1000 characters.");
      return;
    }

    const payload: CreateAlbumPayload = {
      name,
      description,
      media_type: createMediaType,
      track_ids: [...createTrackIds],
    };

    const serializedPayload = JSON.stringify(payload);
    const previousAttempt = createAttemptRef.current;

    // Reuse the same key for an ambiguous retry of the exact same request.
    const key =
      previousAttempt?.serializedPayload === serializedPayload
        ? previousAttempt.key
        : createIdempotencyKey();

    createAttemptRef.current = { key, serializedPayload };

    setCreating(true);
    setCreateError(null);

    try {
      await api<AlbumMutationResponse>(
        `/devices/${encodeURIComponent(deviceId)}/albums`,
        {
          method: "POST",
          headers: {
            "Idempotency-Key": key,
          },
          body: JSON.stringify(payload),
        },
      );

      createAttemptRef.current = null;
      setCreateRetryPending(false);
      setCreateOpen(false);
      resetCreateForm();
      setStatus("Album created.");

      try {
        await refreshAlbums();
      } catch (refreshError) {
        setError(refreshError);
      }
    } catch (createFailure) {
      if (isAmbiguousFailure(createFailure)) {
        setCreateRetryPending(true);
        setCreateError(
          "The server may have created this album, but the response was not confirmed. Retry this same request safely; it will reuse the original idempotency key.",
        );
      } else {
        createAttemptRef.current = null;
        setCreateRetryPending(false);
        setCreateError(createFailure);
      }
    } finally {
      setCreating(false);
    }
  };

  const saveAlbum = async () => {
    if (!selectedAlbum) return;

    const name = editName.trim();
    const description = editDescription.trim();

    if (!name || name.length > 200) {
      setError("Album name must contain between 1 and 200 characters.");
      return;
    }

    if (description.length > 1000) {
      setError("Description cannot exceed 1000 characters.");
      return;
    }

    setSavingAlbum(true);
    setError(null);
    setStatus("");

    const payload = {
      name,
      description,
      // PATCH receives the complete desired membership and order.
      track_ids: [...orderedTrackIds],
    };

    try {
      const saved = await api<AlbumMutationResponse>(
        `/devices/${encodeURIComponent(deviceId)}/albums/${encodeURIComponent(selectedAlbum.id)}`,
        {
          method: "PATCH",
          body: JSON.stringify(payload),
        },
      );

      setStatus("Album changes saved.");

      // Refresh the collection and then refresh the detail editor from the
      // server's canonical ordered track_ids.
      try {
        const next = await refreshAlbums();
        const fresh = next.find((album) => album.id === saved.id);

        if (fresh) {
          setEditName(fresh.name);
          setEditDescription(fresh.description ?? "");
          setOrderedTrackIds([...fresh.track_ids]);
        }
      } catch (refreshError) {
        // The PATCH succeeded; don't report it as a failed save.
        setError(refreshError);
        setAlbums((current) =>
          current.map((album) =>
            album.id === saved.id
              ? {
                  ...album,
                  ...saved,
                  updated_at: new Date().toISOString(),
                }
              : album,
          ),
        );
      }
    } catch (saveError) {
      setError(saveError);
    } finally {
      setSavingAlbum(false);
    }
  };

  const confirmDeleteAlbum = async () => {
    if (!deletingAlbum) return;

    setDeleting(true);
    setError(null);
    setStatus("");

    try {
      await api<{ id: string; deleted: boolean }>(
        `/devices/${encodeURIComponent(deviceId)}/albums/${encodeURIComponent(deletingAlbum.id)}`,
        { method: "DELETE" },
      );

      setAlbums((current) =>
        current.filter((album) => album.id !== deletingAlbum.id),
      );

      if (selectedAlbumId === deletingAlbum.id) {
        setSelectedAlbumId(null);
      }

      setDeletingAlbum(null);
      setStatus("Album deleted. Its tracks remain in the cloud library.");
      try {
        await refreshAlbums();
      } catch (refreshError) {
        setError(refreshError);
      }
    } catch (deleteError) {
      setError(deleteError);
    } finally {
      setDeleting(false);
    }
  };

  const createCandidates = tracks.filter(
    (track) => track.media_type === createMediaType,
  );

  const albumCandidates = selectedAlbum
    ? tracks.filter(
        (track) =>
          track.media_type === selectedAlbum.media_type &&
          !orderedTrackIds.includes(track.id),
      )
    : [];

  const orderedTracks = orderedTrackIds.map((id) => ({
    id,
    track: trackById.get(id) ?? null,
  }));

  if (loading) {
    return (
      <div className="sc-card">
        <p className="sc-muted">Loading albums…</p>
      </div>
    );
  }

  return (
    <>
      <div className="sc-card">
        <div className="sc-section-header">
          <div>
            <h2>Albums</h2>
            <p className="sc-muted">
              {albums.length} album{albums.length === 1 ? "" : "s"} on this device
            </p>
          </div>

          <div className="sc-actions-row">
            {canEdit && (
              <button
                type="button"
                className="sc-btn sc-btn-primary"
                onClick={() => {
                  resetCreateForm();
                  setCreateOpen(true);
                }}
              >
                Create Album
              </button>
            )}

            <button
              type="button"
              className="sc-btn sc-btn-secondary"
              disabled={refreshing}
              onClick={() => void refresh()}
            >
              {refreshing ? "Refreshing…" : "Refresh"}
            </button>
          </div>
        </div>

        <ErrorMessage error={error} />
        <ErrorMessage error={playbackError} context="album_playback" />
        {status && (
          <div className="sc-alert sc-alert-success" role="status">
            {status}
          </div>
        )}

        {selectedAlbum ? (
          <div>
            <div className="sc-section-header">
              <div>
                <button
                  type="button"
                  className="sc-link-button"
                  onClick={closeAlbum}
                >
                  ← Back to albums
                </button>
                <h3>{selectedAlbum.name}</h3>
                <p className="sc-muted">
                  {selectedAlbum.media_type.toUpperCase()} ·{" "}
                  {selectedAlbum.track_ids.length} tracks · Updated{" "}
                  {formatUpdatedAt(selectedAlbum.updated_at)}
                </p>
              </div>

              {canEdit && (
                <button
                  type="button"
                  className="sc-btn sc-btn-danger sc-btn-sm"
                  onClick={() => setDeletingAlbum(selectedAlbum)}
                >
                  Delete Album
                </button>
              )}
            </div>

            {canEdit ? (
              <>
                <div className="sc-field">
                  <label htmlFor="album-edit-name">Album name</label>
                  <input
                    id="album-edit-name"
                    maxLength={200}
                    value={editName}
                    disabled={savingAlbum}
                    onChange={(event) => setEditName(event.target.value)}
                  />
                </div>

                <div className="sc-field">
                  <label htmlFor="album-edit-description">Description</label>
                  <textarea
                    id="album-edit-description"
                    maxLength={1000}
                    rows={3}
                    value={editDescription}
                    disabled={savingAlbum}
                    onChange={(event) => setEditDescription(event.target.value)}
                  />
                </div>
              </>
            ) : (
              selectedAlbum.description && (
                <p className="sc-muted">{selectedAlbum.description}</p>
              )
            )}

            <h4>Ordered tracks</h4>

            {orderedTracks.length === 0 ? (
              <div className="sc-empty">
                This album is empty. Add tracks below.
              </div>
            ) : (
              <div className="sc-track-list">
                {orderedTracks.map(({ id, track }, index) => (
                  <article className="sc-track-item" key={id}>
                    <div className="sc-track-main">
                      <div className="sc-track-title-row">
                        <h3>
                          {index + 1}. {track?.title ?? "Unavailable track"}
                        </h3>
                        {track && (
                          <span className="sc-badge">{track.state}</span>
                        )}
                      </div>
                      <p className="sc-muted">
                        {track
                          ? `${track.media_type.toUpperCase()} · ${track.format.toUpperCase()}`
                          : `Track ID: ${id}`}
                      </p>
                    </div>

                    {canEdit && (
                      <div className="sc-actions-row">
                        <button
                          type="button"
                          className="sc-btn sc-btn-secondary sc-btn-sm"
                          aria-label={`Move ${track?.title ?? "track"} up`}
                          disabled={savingAlbum || index === 0}
                          onClick={() =>
                            setOrderedTrackIds((current) =>
                              moveItem(current, index, -1),
                            )
                          }
                        >
                          ↑
                        </button>
                        <button
                          type="button"
                          className="sc-btn sc-btn-secondary sc-btn-sm"
                          aria-label={`Move ${track?.title ?? "track"} down`}
                          disabled={
                            savingAlbum || index === orderedTrackIds.length - 1
                          }
                          onClick={() =>
                            setOrderedTrackIds((current) =>
                              moveItem(current, index, 1),
                            )
                          }
                        >
                          ↓
                        </button>
                        <button
                          type="button"
                          className="sc-btn sc-btn-danger sc-btn-sm"
                          disabled={savingAlbum}
                          onClick={() => toggleAlbumTrack(id, false)}
                        >
                          Remove
                        </button>
                      </div>
                    )}
                  </article>
                ))}
              </div>
            )}

            {canEdit && (
              <>
                <h4>Add tracks</h4>
                {albumCandidates.length === 0 ? (
                  <div className="sc-empty">
                    No additional {selectedAlbum.media_type} tracks are available
                    in this device's cloud library.
                  </div>
                ) : (
                  <div className="sc-lyrics-list">
                    {albumCandidates.map((track) => (
                      <label className="sc-lyrics-entry" key={track.id}>
                        <input
                          type="checkbox"
                          checked={false}
                          disabled={savingAlbum}
                          onChange={(event) =>
                            toggleAlbumTrack(track.id, event.target.checked)
                          }
                        />
                        <span>{track.title}</span>
                        <span className="sc-muted">
                          {track.format.toUpperCase()} · {track.state}
                        </span>
                      </label>
                    ))}
                  </div>
                )}

                <div className="sc-modal-actions">
                  <button
                    type="button"
                    className="sc-btn sc-btn-primary"
                    disabled={savingAlbum}
                    onClick={() => void saveAlbum()}
                  >
                    {savingAlbum ? "Saving…" : "Save album"}
                  </button>
                </div>
              </>
            )}
          </div>
        ) : albums.length === 0 ? (
          <div className="sc-empty">
            <p>No albums have been created for this device yet.</p>
          </div>
        ) : (
          <div className="sc-track-list">
            {albums.map((album) => (
              <article className="sc-track-item" key={album.id}>
                <div className="sc-track-main">
                  <div className="sc-track-title-row">
                    <h3>{album.name}</h3>
                    <span className="sc-badge">
                      {album.media_type.toUpperCase()}
                    </span>
                  </div>
                  {album.description && (
                    <p className="sc-muted">{album.description}</p>
                  )}
                  <p className="sc-track-detail">
                    {album.track_ids.length} track
                    {album.track_ids.length === 1 ? "" : "s"} · Updated{" "}
                    {formatUpdatedAt(album.updated_at)}
                  </p>
                </div>

                <div className="sc-actions-row">
                  <button
                    type="button"
                    className="sc-btn sc-btn-primary sc-btn-sm"
                    disabled={playingAlbumId !== null || album.track_ids.length === 0}
                    onClick={() => void playAlbumOnTablet(album)}
                  >
                    {playingAlbumId === album.id ? "Sending…" : "Play on tablet"}
                  </button>

                  <button
                    type="button"
                    className="sc-btn sc-btn-secondary sc-btn-sm"
                    onClick={() => openAlbum(album)}
                  >
                    View album
                  </button>
                </div>
              </article>
            ))}
          </div>
        )}
      </div>

      {createOpen && (
        <div
          className="sc-modal-backdrop sc-modal-scroll"
          role="dialog"
          aria-modal="true"
          aria-labelledby="create-album-title"
        >
          <div className="sc-modal sc-modal-wide">
            <h3 id="create-album-title">Create Album</h3>

            <div className="sc-field">
              <label htmlFor="create-album-name">Name</label>
              <input
                id="create-album-name"
                maxLength={200}
                value={createName}
                disabled={creating || createRetryPending}
                onChange={(event) => setCreateName(event.target.value)}
              />
            </div>

            <div className="sc-field">
              <label htmlFor="create-album-description">Description (optional)</label>
              <textarea
                id="create-album-description"
                maxLength={1000}
                rows={3}
                value={createDescription}
                disabled={creating || createRetryPending}
                onChange={(event) => setCreateDescription(event.target.value)}
              />
            </div>

            <div className="sc-field">
              <label htmlFor="create-album-media-type">Media type</label>
              <select
                id="create-album-media-type"
                value={createMediaType}
                disabled={creating || createRetryPending}
                onChange={(event) =>
                  updateCreateMediaType(event.target.value as MediaType)
                }
              >
                <option value="audio">Audio</option>
                <option value="video">Video</option>
              </select>
            </div>

            <h4>Select tracks in their initial order</h4>
            <p className="sc-muted">
              Select tracks, then use the arrows to set their order. Empty albums
              are allowed.
            </p>

            {createCandidates.length === 0 ? (
              <div className="sc-empty">
                No {createMediaType} tracks are available in this device's cloud
                library. You can still create an empty album.
              </div>
            ) : (
              <div className="sc-lyrics-list">
                {createCandidates.map((track) => (
                  <label className="sc-lyrics-entry" key={track.id}>
                    <input
                      type="checkbox"
                      checked={createTrackIds.includes(track.id)}
                      disabled={creating || createRetryPending}
                      onChange={(event) =>
                        toggleCreateTrack(track.id, event.target.checked)
                      }
                    />
                    <span>{track.title}</span>
                    <span className="sc-muted">
                      {track.format.toUpperCase()} · {track.state}
                    </span>
                  </label>
                ))}
              </div>
            )}

            {createTrackIds.length > 0 && (
              <>
                <h4>Album order</h4>
                <div className="sc-track-list">
                  {createTrackIds.map((id, index) => {
                    const track = trackById.get(id);
                    return (
                      <article className="sc-track-item" key={id}>
                        <strong>
                          {index + 1}. {track?.title ?? "Unavailable track"}
                        </strong>
                        <div className="sc-actions-row">
                          <button
                            type="button"
                            className="sc-btn sc-btn-secondary sc-btn-sm"
                            disabled={
                              creating || createRetryPending || index === 0
                            }
                            onClick={() =>
                              setCreateTrackIds((current) =>
                                moveItem(current, index, -1),
                              )
                            }
                          >
                            ↑
                          </button>
                          <button
                            type="button"
                            className="sc-btn sc-btn-secondary sc-btn-sm"
                            disabled={
                              creating ||
                              createRetryPending ||
                              index === createTrackIds.length - 1
                            }
                            onClick={() =>
                              setCreateTrackIds((current) =>
                                moveItem(current, index, 1),
                              )
                            }
                          >
                            ↓
                          </button>
                        </div>
                      </article>
                    );
                  })}
                </div>
              </>
            )}

            <ErrorMessage error={createError} />

            {createRetryPending && (
              <div className="sc-alert" role="status">
                The request is locked to its original payload and idempotency key
                until the outcome is confirmed.
              </div>
            )}

            <div className="sc-modal-actions">
              {!createRetryPending && (
                <button
                  type="button"
                  className="sc-btn sc-btn-secondary"
                  disabled={creating}
                  onClick={() => {
                    setCreateOpen(false);
                    resetCreateForm();
                  }}
                >
                  Cancel
                </button>
              )}

              <button
                type="button"
                className="sc-btn sc-btn-primary"
                disabled={creating}
                onClick={() => void submitCreateAlbum()}
              >
                {creating
                  ? "Creating…"
                  : createRetryPending
                    ? "Retry creation"
                    : "Create Album"}
              </button>
            </div>
          </div>
        </div>
      )}

      <ConfirmDialog
        open={Boolean(deletingAlbum)}
        title="Delete album"
        description={
          deletingAlbum ? (
            <p>
              Delete <strong>{deletingAlbum.name}</strong>? This only deletes the
              album. Its underlying tracks remain in this device's cloud library.
            </p>
          ) : null
        }
        confirmLabel="Delete Album"
        destructive
        busy={deleting}
        onCancel={() => setDeletingAlbum(null)}
        onConfirm={() => void confirmDeleteAlbum()}
      />
    </>
  );
};
