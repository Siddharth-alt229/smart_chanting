// packages/contracts/src/types.ts
import type { RoleName } from "./roles.js";

export type ClientType = "web" | "tab" | "mobile";
export type InviteStatus = "pending" | "accepted" | "declined" | "cancelled" | "expired";
export type ServiceTokenScope = "status:read" | "playback:control" | "library:read";
export type ServiceTokenKind = "api" | "oauth";

export interface UserPublicDTO {
  id: string;
  first_name: string;
  last_name: string;
  username: string;
  email: string;
  email_verified: boolean;
  created_at: string;
  updated_at: string;
}

export interface LinkedDeviceDTO {
  device_ID: string;
  role: RoleName;
  device_name?: string;
  deleted_at?: string | null;
}

export interface DeviceMemberDTO {
  user_id: string;
  username?: string;
  first_name?: string;
  last_name?: string;
  role: RoleName;
  added_by: string;
  added_at: string;
}

export interface ServiceTokenPublicDTO {
  token_id: string;
  service_name: string;
  scopes: ServiceTokenScope[];
  kind: ServiceTokenKind;
  generated_by: string;
  expires_at: string | null;
  revoked_at: string | null;
  last_used_at: string | null;
}