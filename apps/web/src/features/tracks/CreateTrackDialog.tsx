import React, { useState } from "react";
import { ErrorMessage } from "../../components/ErrorMessage";
import { NewTrackUploadError, uploadNewTrack } from "./mediaTransfer";
import type { NewTrackLyricsFile, NewTrackMetadata } from "./mediaTransfer";
import { ApiError } from "../../lib/apiErrors";

interface CreateTrackDialogProps {
  deviceId: string;
  onClose: () => void;
  onCreated: (message: string) => Promise<void>;
}

const MAX_LYRICS_FILES = 3;

function readDuration(file: File): Promise<number> {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const media = document.createElement(
      file.name.toLowerCase().endsWith(".mp4") ? "video" : "audio",
    );

    const cleanup = () => {
      URL.revokeObjectURL(url);
      media.removeAttribute("src");
      media.load();
    };

    media.preload = "metadata";

    media.onloadedmetadata = () => {
      const duration = media.duration;
      cleanup();

      if (!Number.isFinite(duration) || duration < 0) {
        reject(new Error("Could not read the media duration."));
        return;
      }

      resolve(Math.round(duration * 1000));
    };

    media.onerror = () => {
      cleanup();
      reject(new Error("The browser could not read this media file's duration."));
    };

    media.src = url;
  });
}

export const CreateTrackDialog: React.FC<CreateTrackDialogProps> = ({
  deviceId,
  onClose,
  onCreated,
}) => {
  const [title, setTitle] = useState("");
  const [aliasesText, setAliasesText] = useState("");
  const [mediaFile, setMediaFile] = useState<File | null>(null);
  const [mediaType, setMediaType] = useState<"audio" | "video">("audio");
  const [format, setFormat] = useState<"mp3" | "wav" | "mp4">("mp3");
  const [durationMs, setDurationMs] = useState<number | null>(null);

  const [lyrics, setLyrics] = useState<NewTrackLyricsFile[]>([]);
  const [newLanguage, setNewLanguage] = useState("en");
  const [newLyricsFile, setNewLyricsFile] = useState<File | null>(null);

  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState("");
  const [error, setError] = useState<unknown>(null);

  const chooseMedia = async (file: File | null) => {
    setMediaFile(null);
    setDurationMs(null);
    setError(null);

    if (!file) return;

    const extension = file.name.split(".").pop()?.toLowerCase();

    if (!["mp3", "wav", "mp4"].includes(extension ?? "")) {
      setError("Choose an MP3, WAV or MP4 file.");
      return;
    }

    if (file.size < 1 || file.size > 2 * 1024 ** 3) {
      setError("The media file must be between 1 byte and 2 GiB.");
      return;
    }

    const nextType = extension === "mp4" ? "video" : "audio";

    try {
      const duration = await readDuration(file);

      setMediaFile(file);
      setMediaType(nextType);
      setFormat(extension as "mp3" | "wav" | "mp4");
      setDurationMs(duration);

      if (nextType === "video") {
        setLyrics([]);
        setNewLyricsFile(null);
      }
    } catch (readError) {
      setError(readError);
    }
  };

  const addLyrics = () => {
    if (!newLyricsFile) {
      setError("Choose a lyrics file first.");
      return;
    }

    if (lyrics.length >= MAX_LYRICS_FILES) {
      setError("A track can have at most three lyrics files.");
      return;
    }

    if (newLyricsFile.size < 1 || newLyricsFile.size > 9 * 1024 ** 2) {
      setError("Each lyrics file must be between 1 byte and 9 MiB.");
      return;
    }

    const filename = newLyricsFile.name.replace(/ /g, "_");

    if (
      filename.length > 120 ||
      !/^[A-Za-z0-9][A-Za-z0-9 _.-]*\.(txt|md)$/i.test(filename) ||
      filename.includes("..")
    ) {
      setError("Use a valid .txt or .md lyrics filename.");
      return;
    }

    const language = newLanguage.trim();

    if (!/^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$/.test(language)) {
      setError("Enter a valid language tag, such as en, hi, ta or en-US.");
      return;
    }

    if (lyrics.some((item) => item.lang.toLowerCase() === language.toLowerCase())) {
      setError("Each lyrics file must use a unique language.");
      return;
    }

    if (lyrics.some((item) => item.file.name.replace(/ /g, "_").toLowerCase() === filename.toLowerCase())) {
      setError("Each lyrics file must have a unique filename.");
      return;
    }

    setLyrics((current) => [...current, { lang: language, file: newLyricsFile }]);
    setNewLyricsFile(null);
    setError(null);
  };

  const removeLyrics = (index: number) => {
    setLyrics((current) => current.filter((_, itemIndex) => itemIndex !== index));
  };

  const createTrack = async () => {
    setError(null);

    const cleanTitle = title.trim();
    const aliases = aliasesText
      .split(/\r?\n/)
      .map((item) => item.trim())
      .filter(Boolean);

    if (!cleanTitle || cleanTitle.length > 200) {
      setError("Title must contain between 1 and 200 characters.");
      return;
    }

    if (aliases.length > 20 || aliases.some((item) => item.length > 100)) {
      setError("Use at most 20 voice aliases, each no longer than 100 characters.");
      return;
    }

    if (!mediaFile || durationMs === null) {
      setError("Choose a valid media file first.");
      return;
    }

    const metadata: NewTrackMetadata = {
      title: cleanTitle,
      voice_aliases: aliases,
      media_type: mediaType,
      format,
      duration_ms: durationMs,
    };

    setBusy(true);
    setProgress("Preparing files and calculating SHA-256 hashes…");

    try {
      const result = await uploadNewTrack(
        deviceId,
        metadata,
        mediaFile,
        lyrics,
        (completed, total, filename) => {
          setProgress(`Uploaded ${completed}/${total} parts · ${filename}`);
        },
      );

      if (result.status === "ready") {
        await onCreated(
          "Upload verified. Cloud status: pending_transfer. The tablet will install this track when it next syncs.",
        );
      }
    } catch (uploadError) {
      if (
        uploadError instanceof NewTrackUploadError &&
        uploadError.completionAttempted
      ) {
        // Do not cancel or delete: completion may have succeeded server-side.
        await onCreated(
          "The completion response was not received. The track has been retained; refresh the library to see its server-reported status.",
        );
      } else {
          setError(
            uploadError instanceof ApiError
              ? uploadError.message
              : uploadError,
          );
        }
    } finally {
      setBusy(false);
      setProgress("");
    }
  };

  return (
    <div
      className="sc-modal-backdrop sc-modal-scroll"
      role="dialog"
      aria-modal="true"
      aria-labelledby="create-track-title"
    >
      <div className="sc-modal sc-modal-wide">
        <h3 id="create-track-title">Create new track</h3>

        <p className="sc-muted">
          Upload a new audio or video track to this device's cloud library.
          The tablet downloads it during its next sync.
        </p>

        <div className="sc-field">
          <label htmlFor="new-track-title">Track title</label>
          <input
            id="new-track-title"
            maxLength={200}
            value={title}
            onChange={(event) => setTitle(event.target.value)}
            disabled={busy}
          />
        </div>

        <div className="sc-field">
          <label htmlFor="new-track-aliases">
            Voice aliases (one per line, maximum 20)
          </label>
          <textarea
            id="new-track-aliases"
            rows={3}
            value={aliasesText}
            onChange={(event) => setAliasesText(event.target.value)}
            disabled={busy}
          />
        </div>

        <div className="sc-field">
          <label htmlFor="new-track-media">
            Media file (MP3, WAV or MP4; maximum 2 GiB)
          </label>
          <input
            id="new-track-media"
            type="file"
            accept=".mp3,.wav,.mp4,audio/mpeg,audio/wav,video/mp4"
            disabled={busy}
            onChange={(event) => {
              void chooseMedia(event.target.files?.[0] ?? null);
              event.currentTarget.value = "";
            }}
          />
        </div>

        {mediaFile && (
          <div className="sc-track-detail">
            <strong>{mediaFile.name}</strong>
            <p className="sc-muted">
              {mediaType.toUpperCase()} · {format.toUpperCase()} ·{" "}
              {(mediaFile.size / 1024 ** 2).toFixed(2)} MiB ·{" "}
              {(durationMs! / 1000).toFixed(1)} seconds
            </p>
          </div>
        )}

        {mediaType === "audio" && (
          <div className="sc-lyrics-add">
            <h4>Lyrics files (optional, maximum 3)</h4>

            {lyrics.length > 0 && (
              <div className="sc-lyrics-list">
                {lyrics.map((item, index) => (
                  <div className="sc-lyrics-entry" key={`${item.lang}-${index}`}>
                    <div>
                      <strong>{item.lang}</strong>
                      <p className="sc-muted">{item.file.name}</p>
                    </div>
                    <button
                      type="button"
                      className="sc-btn sc-btn-danger sc-btn-sm"
                      disabled={busy}
                      onClick={() => removeLyrics(index)}
                    >
                      Remove
                    </button>
                  </div>
                ))}
              </div>
            )}

            {lyrics.length < MAX_LYRICS_FILES && (
              <>
                <div className="sc-form-grid-2">
                  <div className="sc-field">
                    <label htmlFor="new-track-lyrics-language">Language tag</label>
                    <input
                      id="new-track-lyrics-language"
                      placeholder="en, hi, ta, en-US…"
                      value={newLanguage}
                      onChange={(event) => setNewLanguage(event.target.value)}
                      disabled={busy}
                    />
                  </div>

                  <div className="sc-field">
                    <label htmlFor="new-track-lyrics-file">
                      Lyrics file (.txt or .md, max 9 MiB)
                    </label>
                    <input
                      id="new-track-lyrics-file"
                      type="file"
                      accept=".txt,.md,text/plain,text/markdown"
                      disabled={busy}
                      onChange={(event) => setNewLyricsFile(event.target.files?.[0] ?? null)}
                    />
                  </div>
                </div>

                <button
                  type="button"
                  className="sc-btn sc-btn-secondary"
                  disabled={busy || !newLyricsFile}
                  onClick={addLyrics}
                >
                  Add lyrics
                </button>
              </>
            )}
          </div>
        )}

        {progress && <p className="sc-muted" role="status">{progress}</p>}
        <ErrorMessage error={error} />

        <div className="sc-modal-actions">
          <button
            type="button"
            className="sc-btn sc-btn-secondary"
            disabled={busy}
            onClick={onClose}
          >
            Cancel
          </button>
          <button
            type="button"
            className="sc-btn sc-btn-primary"
            disabled={busy || !mediaFile || !title.trim()}
            onClick={() => void createTrack()}
          >
            {busy ? "Uploading…" : "Create and upload"}
          </button>
        </div>
      </div>
    </div>
  );
};
