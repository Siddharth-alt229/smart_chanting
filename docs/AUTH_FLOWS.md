Browser (web): POST /api/v1/auth/login with { identifier, password, client: "web" } returns a 15-minute access_token in JSON and sets an HttpOnly; Secure; SameSite=Strict refresh cookie (30-day sliding). POST /api/v1/auth/refresh rotates the refresh token and revokes the entire family_id if a previously rotated token is replayed.

Mobile (mobile): POST /api/v1/auth/login with { identifier, password, client: "mobile" } returns both access_token and refresh_token (90-day sliding) for Keystore storage.

Tablet (tab):

Generate non-exportable EC P-256 keypair in Android Keystore.

Call POST /api/v1/tab/challenge with { public_key } -> receive nonce (2-minute TTL).

Sign nonce with Keystore private key and call POST /api/v1/tab/login with { username, password, public_key, nonce, signature, device_name }.

If the fingerprint is unknown, a new device is created and the caller becomes root_admin. If known, only admin or root_admin members can log in (TAB_LOGIN_FORBIDDEN for regular or non-members).

Service Tokens (sct_...): Created by root_admin via POST /api/v1/devices/:id/tokens (expires_at: null by default), hashed with HMAC-SHA256 + SERVICE_TOKEN_PEPPER before storage, and returned once in plaintext.