import React, { useCallback, useEffect, useMemo, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { api } from "../../lib/api";
import { ApiError } from "../../lib/apiErrors";
import { ErrorMessage } from "../../components/ErrorMessage";
import { LoadingState } from "../../components/LoadingState";
import { ConfirmDialog } from "../../components/ConfirmDialog";
import { CreateTrackDialog } from "./CreateTrackDialog";
import { AlbumManagement } from "./AlbumManagement";
import { sendPlaybackCommand } from "../../lib/playbackCommands";
import type {
  DeviceDetailResponse,
  DeviceTrack,
  DeviceTracksResponse,
  TrackLyricsDownloadResponse,
  TrackLyricsItem,
  TrackUpdateResponse,
} from "../../types/contracts";
import {
  cancelLyricsTransfer,
  normalizeLyricsFilename,
  sameLyricsSet,
  sha256File,
  uploadLyricsFiles,
  validateLyricsFile,
  type LyricsFileToUpload,
} from "./lyricsTransfer";

type MediaFilter = "all" | "audio" | "video";

interface LyricsDraft {
  lang: string;
  filename: string;
  sha256: string;
  originalSha256: string;
  file: File | null;
}

const LANGUAGE_OPTIONS = [
  { value: "hi", label: "Hindi" },
  { value: "en", label: "English" },
  { value: "ta", label: "Tamil" },
  { value: "custom", label: "Custom…" },
];

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return "—";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 ** 2) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(2)} MB`;
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`;
}

function formatDuration(durationMs: number | null): string {
  if (durationMs === null || !Number.isFinite(durationMs) || durationMs < 0) return "—";
  const totalSeconds = Math.floor(durationMs / 1000);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  return hours > 0
    ? `${hours}:${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}`
    : `${minutes}:${String(seconds).padStart(2, "0")}`;
}

function validLanguage(value: string): boolean {
  return /^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$/.test(value);
}

function validFilename(value: string): boolean {
  return (
    value.length <= 120 &&
    /^[A-Za-z0-9][A-Za-z0-9 _.-]*\.(txt|md)$/i.test(value) &&
    !value.includes("..")
  );
}

function isAdminRole(role: string | undefined): boolean {
  return role === "admin" || role === "root_admin";
}

function languageLabel(lang: string): string {
  const known = LANGUAGE_OPTIONS.find((item) => item.value === lang.toLowerCase());
  return known && known.value !== "custom" ? known.label : lang;
}

export const TrackLibraryPage: React.FC = () => {
  const { id: deviceId } = useParams<{ id: string }>();

  const [device, setDevice] = useState<DeviceDetailResponse | null>(null);
  const [tracks, setTracks] = useState<DeviceTrack[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [pageError, setPageError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [statusMessage, setStatusMessage] = useState("");

  const [search, setSearch] = useState("");
  const [mediaFilter, setMediaFilter] = useState<MediaFilter>("all");

  const [editingTrack, setEditingTrack] = useState<DeviceTrack | null>(null);
  const [editTitle, setEditTitle] = useState("");
  const [editAliases, setEditAliases] = useState("");
  const [savingMetadata, setSavingMetadata] = useState(false);

  const [deletingTrack, setDeletingTrack] = useState<DeviceTrack | null>(null);
  const [deleting, setDeleting] = useState(false);

  const [lyricsTrack, setLyricsTrack] = useState<DeviceTrack | null>(null);
  const [lyricsDraft, setLyricsDraft] = useState<LyricsDraft[]>([]);
  const [newLanguage, setNewLanguage] = useState("en");
  const [customLanguage, setCustomLanguage] = useState("");
  const [newFile, setNewFile] = useState<File | null>(null);
  const [savingLyrics, setSavingLyrics] = useState(false);
  const [uploadProgress, setUploadProgress] = useState("");
  const [lyricsError, setLyricsError] = useState<unknown>(null);
  const [creatingTrack, setCreatingTrack] = useState(false);
  const [playingTrackId, setPlayingTrackId] = useState<string | null>(null);

  const [libraryTab, setLibraryTab] = useState<"tracks" | "albums">("tracks");

  const canEdit = isAdminRole(device?.role);

  const loadPage = useCallback(async (quiet = false) => {
    if (!deviceId) return;

    if (quiet) setRefreshing(true);
    else setLoading(true);

    setPageError(null);

    try {
      const encodedId = encodeURIComponent(deviceId);
      const [deviceData, trackData] = await Promise.all([
        api<DeviceDetailResponse>(`/devices/${encodedId}`),
        api<DeviceTracksResponse>(`/devices/${encodedId}/tracks`),
      ]);

      setDevice(deviceData);
      setTracks(Array.isArray(trackData.tracks) ? trackData.tracks : []);
    } catch (error) {
      setPageError(error);
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  }, [deviceId]);

  useEffect(() => {
    void loadPage();
  }, [loadPage]);

  const visibleTracks = useMemo(() => {
    const query = search.trim().toLowerCase();

    return tracks.filter((track) => {
      if (mediaFilter !== "all" && track.media_type !== mediaFilter) return false;
      if (!query) return true;

      return [
        track.title,
        track.format,
        track.media_type,
        track.state,
        ...track.voice_aliases,
        ...track.lyrics.map((item) => item.lang),
        ...track.lyrics.map((item) => item.filename),
      ].some((value) => value.toLowerCase().includes(query));
    });
  }, [tracks, search, mediaFilter]);

  const refreshTracks = useCallback(async (): Promise<DeviceTrack[]> => {
    if (!deviceId) throw new Error("Device ID is missing.");
    const result = await api<DeviceTracksResponse>(
      `/devices/${encodeURIComponent(deviceId)}/tracks`,
    );
    const next = Array.isArray(result.tracks) ? result.tracks : [];
    setTracks(next);
    return next;
  }, [deviceId]);

  const openMetadataEditor = (track: DeviceTrack) => {
    setActionError(null);
    setStatusMessage("");
    setEditingTrack(track);
    setEditTitle(track.title);
    setEditAliases(track.voice_aliases.join("\n"));
  };

  const saveMetadata = async () => {
    if (!deviceId || !editingTrack) return;

    const title = editTitle.trim();
    const aliases = editAliases
      .split(/\r?\n/)
      .map((item) => item.trim())
      .filter(Boolean);

    if (!title || title.length > 200) {
      setActionError("Title must contain between 1 and 200 characters.");
      return;
    }
    if (aliases.length > 20 || aliases.some((item) => item.length > 100)) {
      setActionError("Use at most 20 aliases, each no longer than 100 characters.");
      return;
    }

    const payload: { title?: string; voice_aliases?: string[] } = {};
    if (title !== editingTrack.title) payload.title = title;
    if (JSON.stringify(aliases) !== JSON.stringify(editingTrack.voice_aliases)) {
      payload.voice_aliases = aliases;
    }

    if (Object.keys(payload).length === 0) {
      setEditingTrack(null);
      return;
    }

    setSavingMetadata(true);
    setActionError(null);

    try {
      await api<TrackUpdateResponse>(
        `/devices/${encodeURIComponent(deviceId)}/tracks/${encodeURIComponent(editingTrack.id)}`,
        {
          method: "PATCH",
          body: JSON.stringify(payload),
        },
      );

      setEditingTrack(null);
      setStatusMessage("Track details saved.");
      await refreshTracks();
    } catch (error) {
      setActionError(error);
    } finally {
      setSavingMetadata(false);
    }
  };

  const confirmDeleteTrack = async () => {
    if (!deviceId || !deletingTrack) return;

    setDeleting(true);
    setActionError(null);

    try {
      await api<unknown>(
        `/devices/${encodeURIComponent(deviceId)}/tracks/${encodeURIComponent(deletingTrack.id)}`,
        { method: "DELETE" },
      );

      setTracks((current) => current.filter((item) => item.id !== deletingTrack.id));
      setDeletingTrack(null);
      setStatusMessage("Track removed from the cloud library. The tablet's SD-card copy is not deleted.");
    } catch (error) {
      setActionError(error);
    } finally {
      setDeleting(false);
    }
  };

  const playTrackOnTablet = async (track: DeviceTrack) => {
    if (!deviceId) return;

    setPlayingTrackId(track.id);
    setActionError(null);
    setStatusMessage("");

    try {
      await sendPlaybackCommand(deviceId, {
        type: "playTrack",
        args: { trackId: track.id },
      });

      setStatusMessage(`Playing "${track.title}" on tablet.`);
    } catch (error) {
      setActionError(error);
    } finally {
      setPlayingTrackId(null);
    }
  };

  const openLyricsManager = async (track: DeviceTrack) => {
    if (!deviceId) return;

    setLyricsError(null);
    setUploadProgress("");
    setStatusMessage("");

    // Always refresh before editing so the draft starts from the latest cloud state.
    try {
      const latest = await refreshTracks();
      const freshTrack = latest.find((item) => item.id === track.id);

      if (!freshTrack) {
        setLyricsError("This track is no longer in the cloud library.");
        return;
      }

      setLyricsTrack(freshTrack);
      setLyricsDraft(
        freshTrack.lyrics.map((item) => ({
          lang: item.lang,
          filename: item.filename,
          sha256: item.sha256,
          originalSha256: item.sha256,
          file: null,
        })),
      );
    } catch (error) {
      setLyricsError(error);
    }
  };

  const closeLyricsManager = () => {
    setLyricsTrack(null);
    setLyricsDraft([]);
    setNewFile(null);
    setCustomLanguage("");
    setLyricsError(null);
    setUploadProgress("");
  };

  const updateLyricsDraft = (index: number, patch: Partial<LyricsDraft>) => {
    setLyricsDraft((current) =>
      current.map((item, itemIndex) =>
        itemIndex === index ? { ...item, ...patch } : item,
      ),
    );
  };

  const chooseReplacementFile = (index: number, file: File | null) => {
    if (!file) return;
    const validation = validateLyricsFile(file);
    if (validation) {
      setLyricsError(validation);
      return;
    }

    updateLyricsDraft(index, {
      file,
      filename: normalizeLyricsFilename(file.name),
      sha256: "",
    });
    setLyricsError(null);
  };

  const addLyricsFile = () => {
    if (!newFile) {
      setLyricsError("Choose a lyrics file first.");
      return;
    }
    if (lyricsDraft.length >= 3) {
      setLyricsError("A track can have at most three lyrics files.");
      return;
    }

    const validation = validateLyricsFile(newFile);
    if (validation) {
      setLyricsError(validation);
      return;
    }

    const lang = newLanguage === "custom" ? customLanguage.trim() : newLanguage;
    if (!validLanguage(lang)) {
      setLyricsError("Enter a valid BCP-47 language tag, such as en, hi, ta or en-US.");
      return;
    }

    setLyricsDraft((current) => [
      ...current,
      {
        lang,
        filename: normalizeLyricsFilename(newFile.name),
        sha256: "",
        originalSha256: "",
        file: newFile,
      },
    ]);
    setNewFile(null);
    setCustomLanguage("");
    setLyricsError(null);
  };

  const removeLyricsDraft = (index: number) => {
    setLyricsDraft((current) => current.filter((_, itemIndex) => itemIndex !== index));
  };

  const downloadLyrics = async (track: DeviceTrack, filename: string) => {
    if (!deviceId) return;

    setActionError(null);

    // Open synchronously during the click, before awaiting the API.
    const downloadWindow = window.open("about:blank", "_blank");

    if (!downloadWindow) {
      setActionError("Your browser blocked the download tab. Allow popups and try again.");
      return;
    }

    downloadWindow.opener = null;

    try {
      const result = await api<TrackLyricsDownloadResponse>(
        `/devices/${encodeURIComponent(deviceId)}/tracks/${encodeURIComponent(track.id)}/lyrics/${encodeURIComponent(filename)}/url`,
      );

      downloadWindow.location.href = result.url;
    } catch (error) {
      downloadWindow.close();

      if (error instanceof ApiError && error.status === 404) {
        setActionError("This lyrics file has no stored cloud asset. Refresh the track list and try again.");
      } else {
        setActionError(error);
      }
    }
  };


  const saveLyrics = async () => {
    if (!deviceId || !lyricsTrack) return;

    setLyricsError(null);
    setUploadProgress("");

    if (lyricsDraft.length > 3) {
      setLyricsError("A track can have at most three lyrics files.");
      return;
    }

    // Build and validate the complete desired lyrics list first.
    const prepared: LyricsDraft[] = lyricsDraft.map((item) => ({
      ...item,
      lang: item.lang.trim(),
      filename: item.file
        ? normalizeLyricsFilename(item.filename)
        : item.filename,
    }));

    for (const item of prepared) {
      if (!validLanguage(item.lang)) {
        setLyricsError(`Invalid language tag: ${item.lang}`);
        return;
      }

      if (!validFilename(item.filename)) {
        setLyricsError(`Invalid filename: ${item.filename}`);
        return;
      }

      if (item.file) {
        const validation = validateLyricsFile(item.file);
        if (validation) {
          setLyricsError(`${item.filename}: ${validation}`);
          return;
        }
      }
    }

    const languages = prepared.map((item) => item.lang.toLowerCase());
    const filenames = prepared.map((item) => item.filename.toLowerCase());

    if (new Set(languages).size !== languages.length) {
      setLyricsError("Each lyrics entry must have a unique language (ignoring case).");
      return;
    }

    if (new Set(filenames).size !== filenames.length) {
      setLyricsError("Each lyrics entry must have a unique filename (ignoring case).");
      return;
    }

    setSavingLyrics(true);

    let transferId: string | null = null;
    let patchStarted = false;
    let metadataCommitted = false;

    try {
      const uploadFiles: LyricsFileToUpload[] = [];

      // Hash selected files. If the bytes match the original asset,
      // retain the existing asset instead of uploading it again.
      for (const item of prepared) {
        if (!item.file) continue;

        const hash = await sha256File(item.file);
        item.sha256 = hash;

        if (
          item.originalSha256 &&
          hash === item.originalSha256.toLowerCase()
        ) {
          item.file = null;
          continue;
        }

        uploadFiles.push({
          lang: item.lang,
          filename: item.filename,
          file: item.file,
          sha256: hash,
        });
      }

      // This is the complete desired list, not merely the changed entries.
      const desiredLyrics: TrackLyricsItem[] = prepared.map((item) => ({
        lang: item.lang,
        filename: item.filename,
        sha256: item.sha256,
      }));

      // Upload only genuinely new or changed files.
      if (uploadFiles.length > 0) {
        transferId = await uploadLyricsFiles(
          deviceId,
          lyricsTrack.id,
          uploadFiles,
          (completed, total, filename) => {
            setUploadProgress(`Uploaded ${completed}/${total}: ${filename}`);
          },
        );

        setUploadProgress("Uploads verified. Saving lyrics metadata…");
      }

      const payload: {
        lyrics: TrackLyricsItem[];
        transfer_id?: string;
      } = {
        lyrics: desiredLyrics,
      };

      if (transferId) {
        payload.transfer_id = transferId;
      }

      patchStarted = true;

      try {
        await api<TrackUpdateResponse>(
          `/devices/${encodeURIComponent(deviceId)}/tracks/${encodeURIComponent(lyricsTrack.id)}`,
          {
            method: "PATCH",
            body: JSON.stringify(payload),
          },
        );

        metadataCommitted = true;
      } catch (patchError) {
        // A network failure or server error may mean the PATCH committed
        // but its response never reached the browser.
        const ambiguous =
          !(patchError instanceof ApiError) ||
          patchError.status === 0 ||
          patchError.status >= 500;

        if (!ambiguous) {
          throw patchError;
        }

        // Refetch before deciding whether the transfer can be cancelled.
        const latestTracks = await refreshTracks();
        const latestTrack = latestTracks.find(
          (item) => item.id === lyricsTrack.id,
        );

        if (
          latestTrack &&
          sameLyricsSet(latestTrack.lyrics, desiredLyrics)
        ) {
          metadataCommitted = true;
          setStatusMessage(
            "Saved. The tablet applies this when it next syncs.",
          );
          closeLyricsManager();
          return;
        }

        throw patchError;
      }

      setStatusMessage(
        "Saved. The tablet applies this when it next syncs.",
      );
      closeLyricsManager();

      // A refresh failure must not turn a successful save into a failed save.
      try {
        await refreshTracks();
      } catch (refreshError) {
        setActionError(refreshError);
      }
    } catch (error) {
      if (metadataCommitted) {
        setStatusMessage(
          "Saved. The tablet applies this when it next syncs.",
        );
        closeLyricsManager();
        return;
      }

      // If PATCH was attempted, its outcome may be uncertain.
      // Refetch before cancelling the transfer.
      if (transferId && patchStarted) {
        try {
          const latestTracks = await refreshTracks();
          const latestTrack = latestTracks.find(
            (item) => item.id === lyricsTrack.id,
          );

          const desired = prepared.map((item) => ({
            lang: item.lang,
            filename: item.filename,
            sha256: item.sha256,
          }));

          if (
            latestTrack &&
            sameLyricsSet(latestTrack.lyrics, desired)
          ) {
            setStatusMessage(
              "Saved. The tablet applies this when it next syncs.",
            );
            closeLyricsManager();
            return;
          }

          await cancelLyricsTransfer(deviceId, transferId);
        } catch {
          // Do not cancel if the refetch itself failed.
          // The transfer will expire server-side if it remains unused.
        }
      }

      if (error instanceof ApiError && error.status === 409) {
        setLyricsError(
          "The lyrics transfer expired or was already used. Refresh and start a new save.",
        );
      } else if (
        error instanceof ApiError &&
        error.status === 413 &&
        error.code === "INSUFFICIENT_STORAGE"
      ) {
        setLyricsError("Cloud staging is full. Try again later.");
      } else if (
        error instanceof ApiError &&
        error.status === 503 &&
        error.code === "RELAY_UNAVAILABLE"
      ) {
        setLyricsError(
          "The upload service is temporarily unavailable. You can retry.",
        );
      } else {
        setLyricsError(error);
      }
    } finally {
      setSavingLyrics(false);
      setUploadProgress("");
    }
  };


  if (loading) return <LoadingState label="Loading track library…" />;

  if (pageError || !device) {
    return (
      <section className="sc-section">
        <Link to={`/devices/${encodeURIComponent(deviceId ?? "")}`} className="sc-breadcrumb-link">
          Back to device
        </Link>
        <h1>Track Library</h1>
        <ErrorMessage error={pageError ?? "Device not found."} />
        <button
          type="button"
          className="sc-btn sc-btn-secondary"
          onClick={() => void loadPage()}
        >
          Retry
        </button>
      </section>
    );
  }

  return (
    <section className="sc-section">
      <div className="sc-section-header">
        <div>
          <Link
            to={`/devices/${encodeURIComponent(device.id)}`}
            className="sc-breadcrumb-link"
          >
            ← {device.device_name}
          </Link>
          <h1>Track Library</h1>
          <p className="sc-muted">
            {tracks.length} track{tracks.length === 1 ? "" : "s"} · Your role: {device.role}
          </p>
        </div>
        <div className="sc-actions-row">
          {libraryTab === "tracks" && canEdit && (
            <button
              type="button"
              className="sc-btn sc-btn-primary"
              onClick={() => {
                setActionError(null);
                setStatusMessage("");
                setCreatingTrack(true);
              }}
            >
              Create Track
            </button>
          )}

          <button
            type="button"
            className="sc-btn sc-btn-secondary"
            disabled={refreshing}
            onClick={() => void loadPage(true)}
          >
            {refreshing ? "Refreshing…" : "Refresh"}
          </button>
        </div>
      </div>

      <ErrorMessage error={actionError} />
      {statusMessage && (
        <div className="sc-alert sc-alert-success" role="status">
          {statusMessage}
        </div>
      )}

      <div className="sc-actions-row" role="tablist" aria-label="Library sections">
        <button
          type="button"
          role="tab"
          aria-selected={libraryTab === "tracks"}
          className={`sc-btn ${libraryTab === "tracks" ? "sc-btn-primary" : "sc-btn-secondary"}`}
          onClick={() => setLibraryTab("tracks")}
        >
          Tracks
        </button>

        <button
          type="button"
          role="tab"
          aria-selected={libraryTab === "albums"}
          className={`sc-btn ${libraryTab === "albums" ? "sc-btn-primary" : "sc-btn-secondary"}`}
          onClick={() => setLibraryTab("albums")}
        >
          Albums
        </button>
      </div>

      <div hidden={libraryTab !== "tracks"}>
        <div className="sc-card">
          <div className="sc-track-toolbar">
          <div className="sc-field sc-track-search">
            <label htmlFor="track-search">Search tracks</label>
            <input
              id="track-search"
              type="search"
              placeholder="Title, alias, language, filename…"
              value={search}
              onChange={(event) => setSearch(event.target.value)}
            />
          </div>
          <div className="sc-field sc-track-filter">
            <label htmlFor="track-filter">Media type</label>
            <select
              id="track-filter"
              value={mediaFilter}
              onChange={(event) => setMediaFilter(event.target.value as MediaFilter)}
            >
              <option value="all">All</option>
              <option value="audio">Audio</option>
              <option value="video">Video</option>
            </select>
          </div>
        </div>

        {tracks.length === 0 ? (
          <div className="sc-empty">
            <p>No tracks in this device's cloud library yet.</p>
          </div>
        ) : visibleTracks.length === 0 ? (
          <div className="sc-empty">
            <p>No tracks match your search.</p>
          </div>
        ) : (
          <div className="sc-track-list">
            {visibleTracks.map((track) => (
              <article className="sc-track-item" key={track.id}>
                <div className="sc-track-main">
                  <div className="sc-track-title-row">
                    <h2>{track.title}</h2>
                    <span className="sc-badge">{track.state}</span>
                  </div>
                  <p className="sc-muted">
                    {track.media_type.toUpperCase()} · {track.format.toUpperCase()} ·{" "}
                    {formatDuration(track.duration_ms)} · {formatBytes(track.size_bytes)}
                  </p>
                  {track.voice_aliases.length > 0 && (
                    <p className="sc-track-detail">
                      <strong>Aliases:</strong> {track.voice_aliases.join(", ")}
                    </p>
                  )}
                  <p className="sc-track-detail">
                    <strong>Lyrics:</strong>{" "}
                    {track.lyrics.length > 0
                      ? track.lyrics.map((item) => languageLabel(item.lang)).join(", ")
                      : "None"}
                  </p>
                </div>

                <div className="sc-actions-row sc-track-actions">
                  <button
                    type="button"
                    className="sc-btn sc-btn-primary sc-btn-sm"
                    disabled={playingTrackId !== null}
                    onClick={() => void playTrackOnTablet(track)}
                  >
                    {playingTrackId === track.id ? "Sending…" : "Play on tablet"}
                  </button>
                  {track.media_type === "audio" && track.lyrics.length > 0 && (
                    <button
                      type="button"
                      className="sc-btn sc-btn-secondary sc-btn-sm"
                      onClick={() => void downloadLyrics(track, track.lyrics[0].filename)}
                    >
                      Download lyrics
                    </button>
                  )}
                  {canEdit && (
                    <>
                      <button
                        type="button"
                        className="sc-btn sc-btn-secondary sc-btn-sm"
                        onClick={() => openMetadataEditor(track)}
                      >
                        Edit details
                      </button>
                      {track.media_type === "audio" && (
                        <button
                          type="button"
                          className="sc-btn sc-btn-secondary sc-btn-sm"
                          onClick={() => void openLyricsManager(track)}
                        >
                          Manage lyrics
                        </button>
                      )}
                      <button
                        type="button"
                        className="sc-btn sc-btn-danger sc-btn-sm"
                        onClick={() => setDeletingTrack(track)}
                      >
                        Remove
                      </button>
                    </>
                  )}
                </div>

                {track.media_type === "audio" && track.lyrics.length > 0 && (
                  <div className="sc-track-lyrics-links">
                    {track.lyrics.map((item) => (
                      <button
                        type="button"
                        className="sc-link-button"
                        key={`${item.lang}:${item.filename}`}
                        onClick={() => void downloadLyrics(track, item.filename)}
                      >
                        {languageLabel(item.lang)} · {item.filename}
                      </button>
                    ))}
                  </div>
                )}
              </article>
            ))}
          </div>
        )}
      </div>
      </div>

      <div hidden={libraryTab !== "albums"}>
        <AlbumManagement
          deviceId={device.id}
          tracks={tracks}
          canEdit={canEdit}
        />
      </div>

      {editingTrack && (
        <div className="sc-modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="track-edit-title">
          <div className="sc-modal sc-modal-wide">
            <h3 id="track-edit-title">Edit track details</h3>
            <div className="sc-field">
              <label htmlFor="track-edit-title-input">Title</label>
              <input
                id="track-edit-title-input"
                maxLength={200}
                value={editTitle}
                onChange={(event) => setEditTitle(event.target.value)}
              />
            </div>
            <div className="sc-field">
              <label htmlFor="track-edit-aliases">Voice aliases (one per line, maximum 20)</label>
              <textarea
                id="track-edit-aliases"
                rows={5}
                value={editAliases}
                onChange={(event) => setEditAliases(event.target.value)}
              />
            </div>
            <ErrorMessage error={actionError} />
            <div className="sc-modal-actions">
              <button
                type="button"
                className="sc-btn sc-btn-secondary"
                disabled={savingMetadata}
                onClick={() => setEditingTrack(null)}
              >
                Cancel
              </button>
              <button
                type="button"
                className="sc-btn sc-btn-primary"
                disabled={savingMetadata}
                onClick={() => void saveMetadata()}
              >
                {savingMetadata ? "Saving…" : "Save details"}
              </button>
            </div>
          </div>
        </div>
      )}

      {lyricsTrack && (
        <div className="sc-modal-backdrop sc-modal-scroll" role="dialog" aria-modal="true" aria-labelledby="lyrics-manager-title">
          <div className="sc-modal sc-modal-wide">
            <div className="sc-section-header">
              <div>
                <h3 id="lyrics-manager-title">Manage lyrics</h3>
                <p className="sc-muted">{lyricsTrack.title}</p>
              </div>
              <span className="sc-badge">{lyricsDraft.length}/3 files</span>
            </div>

            <p className="sc-muted">
              Changes are saved to the cloud. The tablet applies them when it next syncs.
            </p>

            {lyricsDraft.length === 0 ? (
              <div className="sc-empty">No lyrics files configured.</div>
            ) : (
              <div className="sc-lyrics-list">
                {lyricsDraft.map((item, index) => (
                  <div className="sc-lyrics-entry" key={`${lyricsTrack.id}-${index}`}>
                    <div className="sc-form-grid-2">
                      <div className="sc-field">
                        <label htmlFor={`lyrics-lang-${index}`}>Language tag</label>
                        <input
                          id={`lyrics-lang-${index}`}
                          value={item.lang}
                          onChange={(event) => updateLyricsDraft(index, { lang: event.target.value })}
                          disabled={savingLyrics}
                        />
                      </div>
                      <div className="sc-field">
                        <label htmlFor={`lyrics-name-${index}`}>Filename</label>
                        <input
                          id={`lyrics-name-${index}`}
                          value={item.filename}
                          onChange={(event) => updateLyricsDraft(index, { filename: event.target.value })}
                          disabled={savingLyrics}
                        />
                      </div>
                    </div>

                    <p className="sc-muted sc-lyrics-hash">
                      {item.file ? `New file selected: ${item.file.name}` : `SHA-256: ${item.sha256}`}
                    </p>

                    <div className="sc-actions-row">
                      <button
                        type="button"
                        className="sc-btn sc-btn-secondary sc-btn-sm"
                        onClick={() => void downloadLyrics(lyricsTrack, item.filename)}
                        disabled={savingLyrics || Boolean(item.file)}
                      >
                        Download stored file
                      </button>
                      <label className="sc-btn sc-btn-secondary sc-btn-sm sc-file-label">
                        Replace file
                        <input
                          type="file"
                          accept=".txt,.md,text/plain,text/markdown"
                          disabled={savingLyrics}
                          onChange={(event) => {
                            chooseReplacementFile(index, event.target.files?.[0] ?? null);
                            event.currentTarget.value = "";
                          }}
                        />
                      </label>
                      <button
                        type="button"
                        className="sc-btn sc-btn-danger sc-btn-sm"
                        disabled={savingLyrics}
                        onClick={() => removeLyricsDraft(index)}
                      >
                        Remove
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            )}

            {lyricsDraft.length < 3 && (
              <div className="sc-lyrics-add">
                <h4>Add lyrics file</h4>
                <div className="sc-form-grid-2">
                  <div className="sc-field">
                    <label htmlFor="new-lyrics-language">Language</label>
                    <select
                      id="new-lyrics-language"
                      value={newLanguage}
                      onChange={(event) => setNewLanguage(event.target.value)}
                      disabled={savingLyrics}
                    >
                      {LANGUAGE_OPTIONS.map((option) => (
                        <option key={option.value} value={option.value}>{option.label}</option>
                      ))}
                    </select>
                  </div>
                  {newLanguage === "custom" && (
                    <div className="sc-field">
                      <label htmlFor="new-lyrics-custom-language">BCP-47 language tag</label>
                      <input
                        id="new-lyrics-custom-language"
                        placeholder="e.g. en-US"
                        value={customLanguage}
                        onChange={(event) => setCustomLanguage(event.target.value)}
                        disabled={savingLyrics}
                      />
                    </div>
                  )}
                </div>
                <div className="sc-field">
                  <label htmlFor="new-lyrics-file">Lyrics file (.txt or .md, max 9 MiB)</label>
                  <input
                    id="new-lyrics-file"
                    type="file"
                    accept=".txt,.md,text/plain,text/markdown"
                    disabled={savingLyrics}
                    onChange={(event) => setNewFile(event.target.files?.[0] ?? null)}
                  />
                </div>
                <button
                  type="button"
                  className="sc-btn sc-btn-secondary"
                  disabled={savingLyrics || !newFile}
                  onClick={addLyricsFile}
                >
                  Add to list
                </button>
              </div>
            )}

            {uploadProgress && <p className="sc-muted" role="status">{uploadProgress}</p>}
            <ErrorMessage error={lyricsError} />

            <div className="sc-modal-actions">
              <button
                type="button"
                className="sc-btn sc-btn-secondary"
                disabled={savingLyrics}
                onClick={closeLyricsManager}
              >
                Cancel
              </button>
              <button
                type="button"
                className="sc-btn sc-btn-primary"
                disabled={savingLyrics}
                onClick={() => void saveLyrics()}
              >
                {savingLyrics ? "Saving…" : "Save lyrics"}
              </button>
            </div>
          </div>
        </div>
      )}

      {creatingTrack && (
        <CreateTrackDialog
          deviceId={device.id}
          onClose={() => setCreatingTrack(false)}
          onCreated={async (message) => {
            setCreatingTrack(false);
            setStatusMessage(message);

            try {
              await refreshTracks();
            } catch (refreshError) {
              setActionError(refreshError);
            }
          }}
        />
      )}

      <ConfirmDialog
        open={Boolean(deletingTrack)}
        title="Remove"
        description={
          deletingTrack ? (
            <p>
              Remove <strong>{deletingTrack.title}</strong> from this device's cloud library?
              The tablet currently keeps its local file on the SD card.
            </p>
          ) : null
        }
        confirmLabel="Remove"
        destructive
        busy={deleting}
        onCancel={() => setDeletingTrack(null)}
        onConfirm={() => void confirmDeleteTrack()}
      />
    </section>
  );
};
