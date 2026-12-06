import type { RoleName } from "@smart-chanting/contracts/roles";
import type {
  ClientType,
  DeviceMemberDTO,
  InviteStatus,
  LinkedDeviceDTO,
  ServiceTokenKind,
  ServiceTokenPublicDTO,
  UserPublicDTO,
} from "@smart-chanting/contracts/types";
import type { ErrorCode } from "@smart-chanting/contracts/errors";

export type {
  ClientType,
  DeviceMemberDTO,
  ErrorCode,
  InviteStatus,
  LinkedDeviceDTO,
  RoleName,
  ServiceTokenKind,
  ServiceTokenPublicDTO,
  UserPublicDTO,
};

export interface HealthResponse {
  ok: boolean;
  service: string;
}

export interface RegisterRequest {
  first_name: string;
  last_name: string;
  username: string;
  email: string;
  password: string;
}

export interface RegisterResponse {
  user: UserPublicDTO;
}

export interface LoginRequest {
  identifier: string;
  password: string;
  client: "web" | "mobile";
}

export interface LoginUserSummary {
  id: string;
  first_name: string;
  last_name: string;
  username: string;
  email: string;
}

export interface WebLoginResponse {
  access_token: string;
  expires_in: number;
  user: LoginUserSummary;
}

export interface MobileLoginResponse extends WebLoginResponse {
  refresh_token: string;
}

export type LoginResponse = WebLoginResponse | MobileLoginResponse;

export interface WebRefreshResponse {
  access_token: string;
  expires_in: number;
}

export interface MobileRefreshResponse extends WebRefreshResponse {
  refresh_token: string;
}

export type RefreshResponse = WebRefreshResponse | MobileRefreshResponse;

export interface UpdateProfileRequest {
  first_name?: string;
  last_name?: string;
  email?: string;
}

export interface ChangePasswordRequest {
  current_password: string;
  new_password: string;
}

export interface ChangePasswordResponse {
  updated: boolean;
}

export interface DeleteAccountRequest {
  password: string;
}

export interface SessionItem {
  id: string;
  client: ClientType | string;
  device_id: string | null;
  user_agent: string;
  last_used_at: string;
  expires_at: string;
}

export interface SessionsResponse {
  sessions: SessionItem[];
}

export interface LinkedDevicesResponse {
  devices: LinkedDeviceDTO[];
}

export interface DeviceDetailResponse {
  id: string;
  device_name: string;
  role: RoleName;
  membership_version: number;
  library_revision: number;
  created_at: string;
  updated_at: string;
}

export interface RenameDeviceRequest {
  device_name: string;
}

export interface DeleteDeviceRequest {
  password: string;
}

export interface DeviceMembersResponse {
  membership_version: number;
  members: DeviceMemberDTO[];
}

export interface UpdateMemberRoleRequest {
  role: RoleName;
}

export interface IncomingInviteItem {
  id: string;
  device_id: string;
  invited_by: string;
  role: RoleName;
  status: InviteStatus;
  expires_at: string;
  created_at: string;
}

export interface IncomingInvitesResponse {
  invites: IncomingInviteItem[];
}

export interface DeviceInviteItem {
  id: string;
  device_id: string;
  invitee_user_id: string;
  invited_by: string;
  role: RoleName;
  status: InviteStatus;
  expires_at: string;
}

export interface DeviceInvitesResponse {
  invites: DeviceInviteItem[];
}

export interface CreateInviteRequest {
  identifier: string;
  role: RoleName;
}

export interface ServiceTokensResponse {
  tokens: ServiceTokenPublicDTO[];
}

export interface CreateServiceTokenRequest {
  service_name: string;
  scopes: ("status:read" | "playback:control" | "library:read")[];
  expires_at: string | null;
}

export interface CreatedServiceTokenResponse {
  token_id: string;
  token: string;
  service_name: string;
  scopes: ("status:read" | "playback:control" | "library:read")[];
  expires_at: string | null;
}

export type PlayerSource = "none" | "external" | "sanctum";

export interface PlaybackSnapshot {
  state: "playing" | "paused";
  trackId: string;
  trackTitle: string;
  isAlbum: boolean;
  albumId: string | null;
  albumName: string | null;
  loop: boolean;
  autoplay: boolean;
  positionMs: number;
  durationMs: number;
}

export interface DeviceStatusResponse {
  online: boolean;
  locked: boolean;
  player: PlayerSource;
  playback: PlaybackSnapshot | null;
  volume: number | null;
  volumeStep: number | null;
  volumeSteps: number | null;
  reportedAt: string | null;
}

export type SetVolumeCommandRequest = {
  commandId: string;
  type: "setVolume";
  args: { level: number };
};

export type AdjustVolumeCommandRequest = {
  commandId: string;
  type: "adjustVolume";
  args: { delta: -10 | 10 };
};

export type VolumeCommandRequest = SetVolumeCommandRequest | AdjustVolumeCommandRequest;

export interface VolumeCommandResponse {
  commandId: string;
  seq: number;
  ok: boolean;
  volume: number | null;
}

export type PlaybackCommand =
  | { type: "playTrack"; args: { trackId: string } }
  | { type: "playAlbum"; args: { albumId: string } }
  | { type: "setLoop"; args: { enabled: boolean } }
  | { type: "setAutoplay"; args: { enabled: boolean } }
  | { type: "play"; args: Record<string, never> }
  | { type: "pause"; args: Record<string, never> }
  | { type: "seekBy"; args: { seconds: number } }
  | { type: "skipPrevious"; args: Record<string, never> }
  | { type: "skipNext"; args: Record<string, never> };

export interface PlaybackCommandResponse {
  commandId: string;
  seq: number;
  ok: boolean;
  reason?: string;
  volume?: number | null;
  volumeStep?: number | null;
}

export interface TrackLyricsItem {
  lang: string;
  filename: string;
  sha256: string;
}

export interface DeviceTrack {
  id: string;
  tab_local_id: string;
  media_type: "audio" | "video";
  title: string;
  voice_aliases: string[];
  format: string;
  size_bytes: number;
  duration_ms: number | null;
  sha256: string;
  lyrics: TrackLyricsItem[];
  state: string;
  revision: number;
  created_at: string;
  updated_at: string;
}

export interface DeviceTracksResponse {
  tracks: DeviceTrack[];
}

export interface DeviceAlbum {
  id: string;
  name: string;
  description: string;
  media_type: "audio" | "video";
  track_ids: string[];
  revision: number;
  created_at?: string;
  updated_at?: string;
}

export interface DeviceAlbumsResponse {
  albums: DeviceAlbum[];
}

export interface AlbumMutationResponse {
  id: string;
  name: string;
  description: string;
  media_type: "audio" | "video";
  track_ids: string[];
  revision: number;
}

export interface TrackLyricsDownloadResponse {
  filename: string;
  url: string;
  expires_in: number;
}

export interface LyricsTransferCreatedResponse {
  track_id: string;
  transfer_id: string;
  expires_at: string;
}

export interface LyricsUploadSignature {
  file_name: string;
  n: number;
  cloud_name: string;
  api_key: string;
  timestamp: number;
  signature: string;
  public_id: string;
  resource_type: "raw";
  type: "private";
}

export interface LyricsUploadSignaturesResponse {
  uploads: LyricsUploadSignature[];
}

export interface LyricsTransferCompletedResponse {
  transfer_id: string;
  status: "ready";
  part_count: number;
}

export interface TrackUpdateResponse {
  id: string;
  title: string;
  voice_aliases: string[];
  lyrics: TrackLyricsItem[];
  revision: number;
  updated_at: string;
}