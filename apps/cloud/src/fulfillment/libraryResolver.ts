
import { TrackModel } from "../../models/Track.ts";
import { AlbumModel } from "../../models/Album.ts";

export type LibraryMatch =
  | {
      kind: "track";
      id: string;
      title: string;
    }
  | {
      kind: "album";
      id: string;
      title: string;
    };

export interface LibraryResolution {
  query: string;
  matches: LibraryMatch[];
  result: "none" | "unique" | "ambiguous";
}

function normalizeName(value: string): string {
  return value
    .normalize("NFKD")
    .replace(/\p{Diacritic}/gu, "")
    .toLocaleLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim()
    .replace(/\s+/g, " ");
}

export async function resolveLibraryName(
  deviceId: string,
  spokenName: string,
): Promise<LibraryResolution> {
  const query = spokenName.trim();

  if (!query || query.length > 200) {
    return { query, matches: [], result: "none" };
  }

  const normalizedQuery = normalizeName(query);

  const [tracks, albums] = await Promise.all([
    TrackModel.find({
      device_id: deviceId,
      deleted_at: null,
      state: "available",
      media_type: "audio",
    }).select("_id title voice_aliases").lean().exec(),

    AlbumModel.find({
      device_id: deviceId,
      deleted_at: null,
      media_type: "audio",
    }).select("_id name").lean().exec(),
  ]);

  const matches: LibraryMatch[] = [];

  for (const track of tracks) {
    const names = [track.title, ...(track.voice_aliases ?? [])];

    if (names.some(name => normalizeName(name) === normalizedQuery)) {
      matches.push({
        kind: "track",
        id: String(track._id),
        title: track.title,
      });
    }
  }

  for (const album of albums) {
    if (normalizeName(album.name) === normalizedQuery) {
      matches.push({
        kind: "album",
        id: String(album._id),
        title: album.name,
      });
    }
  }

  // Multiple aliases pointing to the same track must not create
  // duplicate matches.
  const unique = [
    ...new Map(
      matches.map(match => [`${match.kind}:${match.id}`, match]),
    ).values(),
  ];

  return {
    query,
    matches: unique,
    result:
      unique.length === 0
        ? "none"
        : unique.length === 1
          ? "unique"
          : "ambiguous",
  };
}
