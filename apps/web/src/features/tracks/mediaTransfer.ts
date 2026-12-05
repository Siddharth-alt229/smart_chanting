import { api } from "../../lib/api";
import { sha256File } from "./lyricsTransfer";
import { ApiError } from "../../lib/apiErrors";

const MAX_TRACK_BYTES = 2 * 1024 ** 3;
const MAX_PART_BYTES = 9 * 1024 ** 2;
const MAX_TOTAL_PARTS = 300;
const MAX_LYRICS_BYTES = 9 * 1024 ** 2;

export interface NewTrackLyricsFile {
  lang: string;
  file: File;
}

export interface NewTrackMetadata {
  title: string;
  voice_aliases: string[];
  media_type: "audio" | "video";
  format: "mp3" | "wav" | "mp4";
  duration_ms: number;
}

interface UploadSignature {
  file_name: string;
  n: number;
  cloud_name: string;
  api_key: string;
  timestamp: number;
  signature: string;
  public_id: string;
  type: string;
}

interface CreatedTransfer {
  track_id: string;
  transfer_id: string;
  expires_at: string;
}

interface PreparedFile {
  name: string;
  file: File;
  sha256: string;
  part_count: number;
  parts: Array<{
    file_name: string;
    n: number;
    size_bytes: number;
    sha256: string;
    blob: Blob;
  }>;
}

export interface NewTrackUploadResult {
  track_id: string;
  transfer_id: string;
  status: "ready";
}

export class NewTrackUploadError extends Error {
  constructor(
    message: string,
    public readonly trackId: string,
    public readonly transferId: string,
    public readonly completionAttempted: boolean,
  ) {
    super(message);
    this.name = "NewTrackUploadError";
  }
}

function validateLyricsFilename(filename: string): boolean {
  return (
    filename.length <= 120 &&
    /^[A-Za-z0-9][A-Za-z0-9 _.-]*\.(txt|md)$/i.test(filename) &&
    !filename.includes("..")
  );
}

function validateLanguage(lang: string): boolean {
  return /^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$/.test(lang);
}

async function sha256Blob(blob: Blob): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", await blob.arrayBuffer());

  return Array.from(new Uint8Array(digest))
    .map((byte) => byte.toString(16).padStart(2, "0"))
    .join("");
}

async function prepareFile(name: string, file: File): Promise<PreparedFile> {
  const sha256 = await sha256File(file);
  const parts: PreparedFile["parts"] = [];

  for (let offset = 0, n = 0; offset < file.size; offset += MAX_PART_BYTES, n += 1) {
    const blob = file.slice(offset, Math.min(offset + MAX_PART_BYTES, file.size));

    parts.push({
      file_name: name,
      n,
      size_bytes: blob.size,
      sha256: await sha256Blob(blob),
      blob,
    });
  }

  return {
    name,
    file,
    sha256,
    part_count: parts.length,
    parts,
  };
}

async function cancelTransfer(deviceId: string, transferId: string) {
  await api<unknown>(
    `/devices/${encodeURIComponent(deviceId)}/transfers/${encodeURIComponent(transferId)}`,
    { method: "DELETE" },
  );
}

async function removeTrack(deviceId: string, trackId: string) {
  await api<unknown>(
    `/devices/${encodeURIComponent(deviceId)}/tracks/${encodeURIComponent(trackId)}`,
    { method: "DELETE" },
  );
}

export async function uploadNewTrack(
  deviceId: string,
  metadata: NewTrackMetadata,
  mediaFile: File,
  lyrics: NewTrackLyricsFile[],
  onProgress?: (completed: number, total: number, label: string) => void,
): Promise<NewTrackUploadResult> {
  if (mediaFile.size < 1 || mediaFile.size > MAX_TRACK_BYTES) {
    throw new Error("The media file must be between 1 byte and 2 GiB.");
  }

  if (lyrics.length > 3) {
    throw new Error("A track can have at most three lyrics files.");
  }

  if (metadata.media_type === "video" && lyrics.length > 0) {
    throw new Error("Video tracks cannot contain lyrics.");
  }

  const seenLanguages = new Set<string>();
  const seenFilenames = new Set<string>();

  for (const item of lyrics) {
    const filename = item.file.name.replace(/ /g, "_");
    const language = item.lang.trim().toLowerCase();

    if (!validateLanguage(item.lang.trim())) {
      throw new Error(`Invalid lyrics language tag: ${item.lang}`);
    }
    if (!validateLyricsFilename(filename)) {
      throw new Error(`Invalid lyrics filename: ${item.file.name}`);
    }
    if (item.file.size < 1 || item.file.size > MAX_LYRICS_BYTES) {
      throw new Error(`${filename} must be between 1 byte and 9 MiB.`);
    }
    if (seenLanguages.has(language)) {
      throw new Error("Each lyrics file must use a unique language.");
    }
    if (seenFilenames.has(filename.toLowerCase())) {
      throw new Error("Lyrics filenames must be unique.");
    }

    seenLanguages.add(language);
    seenFilenames.add(filename.toLowerCase());
  }

  const mediaName =
    metadata.media_type === "video" ? "video.mp4" : `audio.${metadata.format}`;

  const allFiles = [
    { name: mediaName, file: mediaFile },
    ...lyrics.map((item) => ({
      name: item.file.name.replace(/ /g, "_"),
      file: item.file,
    })),
  ];

  const preparedFiles: PreparedFile[] = [];
  for (const item of allFiles) {
    preparedFiles.push(await prepareFile(item.name, item.file));
  }

  const totalParts = preparedFiles.reduce(
    (sum, item) => sum + item.part_count,
    0,
  );

  if (totalParts > MAX_TOTAL_PARTS) {
    throw new Error(
      `This upload requires ${totalParts} parts. The server allows at most ${MAX_TOTAL_PARTS} parts per transfer.`,
    );
  }

  const media = preparedFiles[0];
  const lyricsMetadata = preparedFiles.slice(1).map((item, index) => ({
    lang: lyrics[index].lang.trim(),
    filename: item.name,
    sha256: item.sha256,
  }));

  const device = encodeURIComponent(deviceId);

  const created = await api<CreatedTransfer>(`/devices/${device}/transfers`, {
    method: "POST",
    body: JSON.stringify({
      track: {
        ...metadata,
        size_bytes: mediaFile.size,
        sha256: media.sha256,
        lyrics: lyricsMetadata,
      },
      files: preparedFiles.map((item) => ({
        name: item.name,
        size_bytes: item.file.size,
        sha256: item.sha256,
        part_count: item.part_count,
      })),
    }),
  });

  let completionAttempted = false;

  try {
    const partDescriptors = preparedFiles.flatMap((item) =>
      item.parts.map(({ file_name, n, size_bytes, sha256 }) => ({
        file_name,
        n,
        size_bytes,
        sha256,
      })),
    );

    const signatures = await api<{ uploads: UploadSignature[] }>(
      `/devices/${device}/transfers/${encodeURIComponent(created.transfer_id)}/parts`,
      {
        method: "POST",
        body: JSON.stringify({ parts: partDescriptors }),
      },
    );

    if (
      !Array.isArray(signatures.uploads) ||
      signatures.uploads.length !== totalParts
    ) {
      throw new Error("The server returned an incomplete set of upload signatures.");
    }

    let completed = 0;

    for (const item of preparedFiles) {
      for (const part of item.parts) {
        const signature = signatures.uploads.find(
          (upload) =>
            upload.file_name === part.file_name && upload.n === part.n,
        );

        if (!signature) {
          throw new Error(
            `Missing upload signature for ${part.file_name}, part ${part.n}.`,
          );
        }

        const form = new FormData();
        form.append("file", part.blob, `${part.file_name}.part-${part.n}`);
        form.append("api_key", String(signature.api_key));
        form.append("timestamp", String(signature.timestamp));
        form.append("signature", signature.signature);
        form.append("public_id", signature.public_id);
        form.append("type", signature.type);

        const response = await fetch(
          `https://api.cloudinary.com/v1_1/${encodeURIComponent(signature.cloud_name)}/raw/upload`,
          {
            method: "POST",
            body: form,
            credentials: "omit",
          },
        );

        if (!response.ok) {
          const body = await response.json().catch(() => null) as
            | { error?: { message?: string } }
            | null;

          throw new Error(
            body?.error?.message ??
              `Cloudinary upload failed for ${part.file_name}, part ${part.n} (${response.status}).`,
          );
        }

        completed += 1;
        onProgress?.(completed, totalParts, part.file_name);
      }
    }

    // From this point onward, a network failure can mean the server
    // completed the transfer but the response did not reach the browser.
    completionAttempted = true;

    let result: { transfer_id: string; status: "ready" };

    try {
      result = await api<{ transfer_id: string; status: "ready" }>(
        `/devices/${device}/transfers/${encodeURIComponent(created.transfer_id)}/complete`,
        { method: "POST" },
      );
    } catch (error) {
      // A definite client-side rejection means completion did not succeed.
      // Network failures, server failures and potentially concurrent state
      // changes must be preserved for later reconciliation.
      const ambiguous =
        !(error instanceof ApiError) ||
        error.status === 0 ||
        error.status === 408 ||
        error.status === 409 ||
        error.status === 429 ||
        error.status >= 500;

      if (!ambiguous) {
        completionAttempted = false;
      }

      throw error;
    }

    return {
      track_id: created.track_id,
      transfer_id: result.transfer_id,
      status: result.status,
    };
  } catch (error) {
    if (!completionAttempted) {
      try {
        await cancelTransfer(deviceId, created.transfer_id);
      } catch {
        // The transfer expires server-side if cancellation cannot be confirmed.
      }

      try {
        await removeTrack(deviceId, created.track_id);
      } catch {
        // Keep the original upload error. The library can be refreshed later.
      }
    }

    throw new NewTrackUploadError(
      error instanceof Error ? error.message : "The upload failed.",
      created.track_id,
      created.transfer_id,
      completionAttempted,
    );
  }
}
