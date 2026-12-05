
import { api } from "../../lib/api";
import type {
  LyricsTransferCompletedResponse,
  LyricsTransferCreatedResponse,
  LyricsUploadSignaturesResponse,
  TrackLyricsItem,
} from "../../types/contracts";

export const MAX_LYRICS_BYTES = 9 * 1024 * 1024;

export interface LyricsFileToUpload {
  lang: string;
  filename: string;
  file: File;
  sha256: string;
}

export async function sha256File(file: File): Promise<string> {
  const bytes = await file.arrayBuffer();
  const digest = await crypto.subtle.digest("SHA-256", bytes);

  return Array.from(new Uint8Array(digest))
    .map((byte) => byte.toString(16).padStart(2, "0"))
    .join("");
}

export function normalizeLyricsFilename(filename: string): string {
  return filename.replace(/ /g, "_");
}

export function validateLyricsFile(file: File): string | null {
  if (file.size < 1) return "The file is empty.";
  if (file.size > MAX_LYRICS_BYTES) return "Each lyrics file must be at most 9 MiB.";

  const filename = normalizeLyricsFilename(file.name);

  if (filename.length > 120) return "Filename must be at most 120 characters.";
  if (!/^[A-Za-z0-9][A-Za-z0-9_.-]*\.(txt|md)$/i.test(filename)) {
    return "Use a .txt or .md filename containing only letters, numbers, spaces, dots, underscores or hyphens.";
  }
  if (filename.includes("..")) return "Filename cannot contain '..'.";

  return null;
}

export async function cancelLyricsTransfer(
  deviceId: string,
  transferId: string,
): Promise<void> {
  await api<unknown>(
    `/devices/${encodeURIComponent(deviceId)}/transfers/${encodeURIComponent(transferId)}`,
    { method: "DELETE" },
  );
}

export async function uploadLyricsFiles(
  deviceId: string,
  trackId: string,
  files: LyricsFileToUpload[],
  onProgress?: (completed: number, total: number, filename: string) => void,
): Promise<string> {
  if (files.length < 1 || files.length > 3) {
    throw new Error("A lyrics transfer must contain between one and three files.");
  }

  const device = encodeURIComponent(deviceId);
  const track = encodeURIComponent(trackId);

  const created = await api<LyricsTransferCreatedResponse>(
    `/devices/${device}/tracks/${track}/lyrics-transfers`,
    {
      method: "POST",
      body: JSON.stringify({
        files: files.map((item) => ({
          lang: item.lang,
          filename: item.filename,
          size_bytes: item.file.size,
          sha256: item.sha256,
        })),
      }),
    },
  );

  const transferId = created.transfer_id;

  try {
    const signatures = await api<LyricsUploadSignaturesResponse>(
      `/devices/${device}/transfers/${encodeURIComponent(transferId)}/parts`,
      {
        method: "POST",
        body: JSON.stringify({
          parts: files.map((item) => ({
            file_name: item.filename,
            n: 0,
            size_bytes: item.file.size,
            sha256: item.sha256,
          })),
        }),
      },
    );

    if (!Array.isArray(signatures.uploads) || signatures.uploads.length !== files.length) {
      throw new Error("The server returned an incomplete set of upload signatures.");
    }

    let completed = 0;

    for (const item of files) {
      const signature = signatures.uploads.find(
        (upload) => upload.file_name === item.filename && upload.n === 0,
      );

      if (!signature) {
        throw new Error(`No upload signature was returned for ${item.filename}.`);
      }

      const form = new FormData();
      form.append("file", item.file);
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
          body?.error?.message || `Cloudinary upload failed for ${item.filename} (${response.status}).`,
        );
      }

      completed += 1;
      onProgress?.(completed, files.length, item.filename);
    }

    await api<LyricsTransferCompletedResponse>(
      `/devices/${device}/transfers/${encodeURIComponent(transferId)}/complete`,
      { method: "POST" },
    );

    return transferId;
  } catch (error) {
    // A transfer that has not been applied to track metadata is safe to cancel.
    try {
      await cancelLyricsTransfer(deviceId, transferId);
    } catch {
      // Preserve the original failure. The transfer expires server-side if cancellation fails.
    }
    throw error;
  }
}

export function sameLyricsSet(
  left: TrackLyricsItem[],
  right: TrackLyricsItem[],
): boolean {
  if (left.length !== right.length) return false;

  const normalize = (items: TrackLyricsItem[]) =>
    [...items]
      .map((item) => ({
        lang: item.lang.toLowerCase(),
        filename: item.filename,
        sha256: item.sha256.toLowerCase(),
      }))
      .sort((a, b) => a.lang.localeCompare(b.lang));

  const a = normalize(left);
  const b = normalize(right);

  return a.every(
    (item, index) =>
      item.lang === b[index].lang &&
      item.filename === b[index].filename &&
      item.sha256 === b[index].sha256,
  );
}
