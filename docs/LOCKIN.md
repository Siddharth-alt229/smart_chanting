# Smart Chanting System: Lock-in Document

**Version:** 1.1 (locked), 2 December 2026
**Status:** Design approved. No code generated. Generation starts only on your "go".
**Author:** Agent Manager

---

## 1. Decisions

| # | Item | Decision |
|---|---|---|
| V1 | Password hashing | Hash inside a Durable Object; test on deployment first. Fallback: Workers Paid ($5/month minimum). |
| V2 | Password reset | **Dropped for now** (about 6 users). Email stays required and unique for later use. Logged-in password change is kept. A forgotten password has no self-service recovery, so keep two root_admins on the tab. |
| V3 | PC uploads | Temporary **Cloudinary** relay (upload, then download to tab), in parts; deleted once the tab verifies the file. No card needed. |
| V4 | Regular users on tab | Cannot log in; they use the companion app. |
| V5 | OAuth (Alexa / GHome) | Contract fixed now, built in step 6. |
| V6 | Language | TypeScript on the Workers runtime (Node compatibility). |
| V7 | Tab storage | 32 GB microSD holds the media library (section 8). |
| V8 | Atlas network access | Allow all IPs, long random password, least-privilege database user. |
| V9 | Media backup | No cloud backup; keep your own master copies. |
| V10 | White noise | Tab requirement (section 9). |

---

## 2. Architecture

```
 Web browser ─┐
 Phone app  ──┼── HTTPS / WSS ──> Cloudflare Worker ──> ApiObject (Durable Object)
 Alexa/GHome ─┘                    │  static React app      Express + Passport + Mongoose ──> MongoDB Atlas
                                   │
                                   ├──> DeviceHub (one Durable Object per tab) <── WSS ── Tab
                                   │      live status, command relay
                                   └ signs ──> Cloudinary (temporary upload relay) ────────> Tab downloads
```

- The tab only makes **outbound** connections. No Cloudflare tunnel is needed.
- Cloud is the source of truth for accounts, permissions and the registry. The tab is the only permanent holder of media files.
- MongoDB runs inside a Durable Object, with Mongoose 9 or later. Membership changes use Atlas transactions.
- Default URL is `*.workers.dev`. Atlas region: Mumbai.

---

## 3. Roles and permissions

`0 = regular`, `1 = admin`, `2 = root_admin`. Stored as integers, shown as strings in the API.

| Action (within one device) | regular | admin | root_admin |
|---|---|---|---|
| Playback control, volume, status, browse library | ✅ | ✅ | ✅ |
| Log in on the tab | ❌ | ✅ | ✅ |
| Add / edit / delete tracks, videos, albums (web or tab) | ❌ | ✅ | ✅ |
| Invite as regular or admin | ❌ | ✅ | ✅ |
| Invite as root_admin | ❌ | ❌ | ✅ |
| Remove a regular user | ❌ | ✅ | ✅ |
| Promote regular → admin | ❌ | ✅ | ✅ |
| Promote to root_admin | ❌ | ❌ | ✅ |
| Demote or remove an admin | ❌ | ❌ | ✅ |
| Demote or remove another root_admin | ❌ | ❌ | ❌ |
| Leave device / step down (self) | ✅ | ✅ | ✅ if another root_admin remains |
| Rename or delete device | ❌ | ❌ | ✅ |
| Create / revoke service tokens, link Alexa / GHome | ❌ | ❌ | ✅ |

**Invariants**
1. Every live device has at least one root_admin.
2. Account deletion is refused while the user is the sole root_admin of any device. The error lists those devices; promote someone or delete the device first.
3. `users.linked_devices` and `devices.users` change together in one transaction, which also increments `devices.membership_version`. This forces a conflict if two root_admins try to leave at once.
4. Losing root_admin revokes service tokens and account links that user created.
5. Losing membership cancels that user's pending invites and sessions for the device. If they are logged in on the tab, or drop to regular, the tab logs out (on reconnect if offline).

---

## 4. Data schemas

All documents have `_id`, `created_at`, `updated_at`.

### users
| Field | Type | Notes |
|---|---|---|
| first_name, last_name | String | 1-50 chars |
| username | String | unique, immutable, lowercase, `^[a-z0-9_.]{3,30}$` |
| email | String | required, unique, lowercase |
| email_verified | Boolean | false; reserved, not enforced |
| password_hash, password_salt | String | scrypt; used by passport-local |
| linked_devices | [{ device_ID: ObjectId, role: 0\|1\|2 }] | |

### devices
| Field | Type | Notes |
|---|---|---|
| fingerprint_enc | { iv, ciphertext, tag } | AES-128-GCM |
| fingerprint_hash | String | HMAC-SHA256, unique among live devices |
| public_key | String | EC P-256 from Android Keystore |
| device_name | String | |
| users | [{ user_id, role, added_by, added_at }] | |
| auth_tokens | [{ token_id, service_name, token_hash, scopes[], kind: "api"\|"oauth", generated_by, expires_at, revoked_at, last_used_at }] | max 20 live |
| membership_version, library_revision | Number | |
| deleted_at | Date \| null | tombstone, so an offline tab learns it was deleted |

The fingerprint is the SHA-256 of the Keystore public key.

### invites (the user-linked invites database)
`device_id, invitee_user_id, invited_by, role, status (pending|accepted|declined|cancelled|expired), expires_at (+7 days)`. One pending invite per user per device.

### sessions
`user_id, client (web|tab|mobile), device_id (tab only), refresh_token_hash, family_id, expires_at, revoked_at, user_agent, last_used_at`. One live tab session per device.

### challenges
`nonce_hash, fingerprint_hash, expires_at (+2 min), used_at`

### tracks (audio and video)
| Field | Type | Notes |
|---|---|---|
| device_id | ObjectId | library is per device |
| media_type | "audio" \| "video" | |
| title | String | |
| voice_aliases | [String] | helps voice matching |
| format | "mp3" \| "wav" \| "mp4" | |
| size_bytes | Number | max 2 GiB |
| duration_ms | Number | set by tab |
| sha256 | String | |
| lyrics | [{ lang, filename, sha256 }] | audio only, 0-3, any BCP-47 language |
| state | pending_transfer \| available \| missing \| pending_delete \| failed | |
| revision, created_by, deleted_at | | |

### albums
`device_id, name, description, media_type (audio|video), track_ids [ordered], revision, created_by, deleted_at`. A track may be in several albums. Audio and video are never mixed.

### sync_ops
`device_id, seq, op_id (unique), origin (tab|web), type, target_id, payload, actor_user_id, applied_at`

### transfers
`device_id, track_id, files[{ name, size_bytes, sha256, parts[{ n, public_id, size_bytes, sha256 }] }], size_bytes, status (uploading|ready|delivered|expired|aborted), expires_at (+7 days)`

### oauth_clients, oauth_codes (step 6)
`client_id, client_secret_hash, redirect_uris[], name` and `code_hash, client_id, user_id, device_id, scopes[], expires_at`

---

## 5. Authentication

| Credential | Used by | Lifetime | Storage |
|---|---|---|---|
| Access JWT (`sub, sid, client, device_id?`) | all signed-in clients | 15 min | memory |
| Refresh token (random, rotating) | web | 30 days sliding | HttpOnly, Secure, SameSite=Strict cookie |
| Refresh token | tab, mobile | 90 days sliding | Keystore-protected storage |
| Service token `sct_…` | external services | optional expiry | shown once; hash stored |
| OAuth 2.0 authorization code | Alexa, GHome | access 1 h + refresh | step 6 |

- Reusing an old refresh token revokes the whole session family.
- Roles are read from the database on every request, never trusted from the token.
- Login limit: 5 failures per minute per IP and per account.
- Password: minimum 10 characters. Delete account and delete device require the password again.
- Service token scopes: `status:read`, `playback:control`, `library:read`.

### Tab login
1. Tab creates a non-exportable Keystore key pair on first launch.
2. `POST /tab/challenge` returns a nonce.
3. Tab sends `POST /tab/login` with username, password, public key and signature over the nonce.
4. Server verifies the signature and password, then looks up the fingerprint:
   - **Unknown:** creates the device; this user becomes root_admin (device name supplied by the tab).
   - **Known, user is admin or root_admin:** opens a tab session.
   - **Known, user is regular or not a member:** refused (`TAB_LOGIN_FORBIDDEN`).
5. Logout ends the session only; the device record and library remain.

**Offline:** a logged-in tab keeps working. Since login needs the network, logout is blocked while offline.
**Logged out:** launcher is locked and remote commands return `DEVICE_LOCKED`.
**Reset or reinstall:** the Keystore key is lost, so the tab appears new. A root_admin can re-key the old record (`POST /tab/rekey`, password required); its files show as `missing`.

---

## 6. API

Base `/api/v1`. JSON. `Authorization: Bearer <token>`.
Errors: `{ "error": { "code": "SOLE_ROOT_ADMIN", "message": "...", "details": {} } }`

### Step 1 (to be built first)
| Method and path | Who | Purpose |
|---|---|---|
| GET /health | public | liveness |
| POST /auth/register | public | create account |
| POST /auth/login | public | web / mobile login (username or email) |
| POST /auth/refresh | refresh token | rotate |
| POST /auth/logout | user | end session |
| GET, PATCH /me | user | profile (username rejected) |
| PUT /me/password | user | change password, revoke other sessions |
| DELETE /me | user | delete account (invariant 2) |
| GET /me/sessions, DELETE /me/sessions/:id | user | manage sessions |
| GET /me/devices | user | devices and roles |
| GET /me/invites | user | incoming invites |
| POST /me/invites/:id/accept, /decline | invitee | respond |
| POST /tab/challenge, /tab/login, /tab/logout, /tab/rekey | tab | section 5 |
| GET /devices/:id | member | details |
| PATCH, DELETE /devices/:id | root_admin | rename, delete |
| GET /devices/:id/members | member | list |
| PATCH /devices/:id/members/:userId | per matrix | `{ role }` |
| DELETE /devices/:id/members/:userId | per matrix or self | remove / leave |
| POST, GET /devices/:id/invites | admin+ | `{ identifier, role }` |
| DELETE /devices/:id/invites/:inviteId | inviter or root_admin | cancel |
| GET, POST /devices/:id/tokens | root_admin | list, create |
| DELETE /devices/:id/tokens/:tokenId | root_admin | revoke |

### Later steps (contract fixed now)
| Method and path | Who |
|---|---|
| GET /devices/:id/tracks, /albums | member |
| PATCH, DELETE /devices/:id/tracks/:trackId | admin+ |
| POST /devices/:id/albums; PATCH, DELETE …/:albumId | admin+ |
| POST /devices/:id/transfers; POST …/:tid/parts (upload signatures), /complete; DELETE …/:tid | admin+ |
| GET /tab/sync?since=seq; POST /tab/sync; POST /tab/manifest | tab |
| GET /tab/transfers/:tid/urls?cursor= ; POST /tab/transfers/:tid/ack | tab |
| GET /devices/:id/status | member or `status:read` |
| POST /devices/:id/commands | member or `playback:control` |
| GET /ws/tab, /ws/client?device=:id | tab / member |
| GET, POST /oauth/authorize; POST /oauth/token, /oauth/revoke | step 6 |
| POST /fulfillment/alexa, /fulfillment/google | step 6 |

**Error codes:** `VALIDATION_FAILED`, `UNAUTHENTICATED`, `TOKEN_EXPIRED`, `FORBIDDEN`, `NOT_FOUND`, `USERNAME_TAKEN`, `EMAIL_TAKEN`, `RATE_LIMITED`, `SOLE_ROOT_ADMIN`, `INVITE_NOT_PENDING`, `ALREADY_MEMBER`, `TAB_LOGIN_FORBIDDEN`, `BAD_SIGNATURE`, `DEVICE_DELETED`, `DEVICE_OFFLINE`, `DEVICE_LOCKED`, `EXTERNAL_APP_PLAYING`, `NOT_APPLICABLE`, `INSUFFICIENT_STORAGE`, `STORAGE_UNAVAILABLE`, `RELAY_UNAVAILABLE`

---

## 7. Playback contract

### Status
```json
{
  "online": true,
  "locked": false,
  "source": "local",
  "state": "playing",
  "media": { "id": "…", "title": "…", "type": "audio" },
  "albumId": null,
  "positionMs": 42000,
  "durationMs": 300000,
  "reportedAt": "2026-12-02T06:19:00Z",
  "loop": "off",
  "autoplay": true,
  "volume": 60
}
```
`source`: `local | external | none`. When `external`, no app name or metadata is sent; `media`, `albumId`, position and duration are null.

### Commands
`{ "commandId": "uuid", "type": "...", "args": {} }`

| Type | Args | Notes |
|---|---|---|
| play | trackId, albumId? | |
| pause, resume, stop | | |
| seek | positionMs | |
| seekRelative | deltaMs | default ±10000 |
| next, previous | | album only; always wraps |
| setLoop | off \| track \| album | video: rejected |
| setAutoplay | boolean | |
| setVolume, adjustVolume | level 0-100, delta | tab media volume |

- DeviceHub numbers commands in arrival order. **Last command wins.**
- Commands are never queued for later. Offline tab: `DEVICE_OFFLINE`. No acknowledgement in 5 s: reported as failed.
- While `external` is playing, only volume commands pass. Others return `EXTERNAL_APP_PLAYING`; Alexa and GHome answer "I can't do that right now."
- Loop `track` repeats the track. Loop `album` wraps the album. Loop off with autoplay on advances and stops at album end. Autoplay off stops after the current track.

---

## 8. Media and synchronisation

### Storage (32 GB microSD)
- The library lives in the app's own directory on the card (portable storage); the tab's local database stays in internal storage.
- Imports and downloads are refused unless free space exceeds the file size plus a 1 GB reserve (`INSUFFICIENT_STORAGE`).
- If the card is absent, imports and playback return `STORAGE_UNAVAILABLE`. The manifest check is skipped, so tracks are not wrongly marked `missing`.
- The custom file manager hides the library, but nothing is encrypted: another app with storage permission, or a card reader, could read it. Uninstalling the app deletes it.

### Track folder on tab (app-managed, hidden from the file manager)
```
library/<trackId>/
  audio.mp3 | audio.wav | video.mp4
  lyrics.en.txt
  lyrics.hi.txt
  lyrics.ta.txt
  meta.json
```

### Lyrics format
UTF-8, `.txt` or `.md`, named `lyrics.<language>.<ext>`. One timed line each; lines without a timestamp are ignored.
```
# Sample
[00:00.00] First line
[00:07.50] Second line
[00:15.20] Third line
```
Noto fonts will be bundled for Devanagari and Tamil. Other scripts depend on fonts available to the app. No lyrics: the lyrics panel is hidden.

### Sync rules
1. **Tab changes** (import, delete), including offline ones, are queued with a unique `op_id` and pushed on reconnect. Replays are ignored.
2. **Web changes** get a sequence number. The tab pulls, applies and acknowledges; until then the web shows "pending on tablet".
3. **Web upload (relay):**
   - The browser splits each file into parts of at most 9 MB and uploads them directly to Cloudinary as private `raw` assets, using signatures from the Worker. The API secret never leaves the server. The free plan caps raw files at 10 MB.
   - The tab downloads the parts through short-lived signed URLs, joins them, verifies SHA-256 and acknowledges. The cloud then bulk-deletes the parts.
   - Interrupted transfers resume from the last good part. Unclaimed transfers are deleted by a scheduled cleanup after 7 days.
   - At most 5 GB may be staged at once. The free plan's 25 monthly credits are shared across storage, bandwidth and transformations (1 credit = 1 GB of storage or image bandwidth), including any other use of your account. If Cloudinary refuses an upload: `RELAY_UNAVAILABLE`. Direct import on the tab always works.
4. **On every reconnect** the tab compares a manifest of IDs and hashes; absent files become `missing`.
5. **Conflicts:** delete beats edit; between edits, the last one received by the server wins.
6. **Device deletion:** sessions, tokens, invites and relay files are revoked or removed; the tab wipes its library, on reconnect if offline.

---

## 9. Tab requirements (step 3)

- Launcher: Spotify, ChatGPT, YouTube, Google, Chrome, Drive, **Sanctum**, File Manager.
- Kiosk through Device Owner mode (usually needs a factory reset), with a root_admin exit.
- File manager shows Downloads, with "Import as track / video". Admins can delete library items through the clean interface.
- External playback detection needs the notification access permission.
- Quiet white noise keeps the Bose awake over aux when nothing else plays. It does not take audio focus and is never reported as playback.
- App compatibility check on the actual tab: Chrome stops at version 138 on Android 8; newer YouTube builds need Android 10.

---

## 10. File tree (monorepo)

```
smart-chanting/
├── README.md
├── docs/
│   ├── LOCKIN.md
│   ├── openapi.yaml
│   ├── AUTH_FLOWS.md
│   ├── DEPLOY.md
│   └── handoff/SMILEY.md
├── packages/contracts/src/          roles, error codes, shared types
├── apps/
│   ├── cloud/
│   │   ├── wrangler.jsonc
│   │   ├── package.json
│   │   ├── .dev.vars.example
│   │   ├── src/
│   │   │   ├── worker.ts
│   │   │   ├── app.ts
│   │   │   ├── objects/             ApiObject.ts  (DeviceHub.ts later)
│   │   │   ├── config/              env.ts, db.ts, passport.ts
│   │   │   ├── models/              User, Device, Invite, Session, Challenge
│   │   │   ├── routes/              auth, me, tab, devices, members, invites, tokens
│   │   │   ├── services/            auth, membership, invite, device, token
│   │   │   ├── middleware/          authenticate, requireRole, validate, rateLimit, errors
│   │   │   └── utils/               crypto.ts, ids.ts
│   │   └── test/
│   └── web/                         Smiley (React + Vite)
├── apps/tab-android/                step 3 (Kotlin)
├── apps/companion-android/          step 4 (Kotlin)
└── integrations/                    step 6: alexa/, google-home/
```

---

## 11. Step 1 scope and handoff

**Deliverables:** the free-plan hashing test (V1); accounts, sessions, tab login, devices, members, invites and service tokens; permission and invariant tests; OpenAPI spec; auth-flow guide; deployment guide; Smiley handoff with example requests.

**Smiley builds (cloud front end only, React):** register, login, profile, password change, account deletion, sessions, device list, members and roles, invites, service tokens. Library uploads and playback screens are briefed later.

**Done when:** tests pass locally, the permission matrix is covered, and you have deployed with your own Cloudflare and Atlas credentials (never paste secrets into chat).

---

## References
- [Workers limits](https://developers.cloudflare.com/workers/platform/limits/)
- [Durable Objects limits](https://developers.cloudflare.com/durable-objects/platform/limits/)
- [Open question on free-plan Durable Object CPU](https://github.com/cloudflare/cloudflare-docs/issues/35901)
- [MongoDB from Workers](https://developers.cloudflare.com/workers/databases/third-party-integrations/mongodb/)
- [Cloudinary plan limits](https://cloudinary.com/pricing/compare-plans)
- [Cloudinary pricing](https://cloudinary.com/pricing)
- [Chrome on Android 8](https://groups.google.com/a/chromium.org/g/chromium-dev/c/vEZz0721rUY)
- [YouTube minimum Android version](https://tech-ish.com/2026/07/24/youtube-gmail-google-app-old-android-versions/)