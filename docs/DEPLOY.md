Provision MongoDB Atlas cluster in Mumbai (ap-south-1), set Network Access to allow all IPs (0.0.0.0/0 per Decision V8) with a least-privilege database user and strong password.

Configure wrangler.jsonc (nodejs_compat + ApiObject Durable Object) and set secrets (MONGODB_URI, JWT_ACCESS_SECRET, REFRESH_TOKEN_PEPPER, FINGERPRINT_AES_KEY_HEX, FINGERPRINT_HMAC_KEY, SERVICE_TOKEN_PEPPER) via wrangler secret put.

Run unit tests (node --test apps/cloud/test/*.test.ts), deploy with npx wrangler deploy inside apps/cloud, verify GET /api/v1/health, and measure scrypt execution under free-tier CPU limits before moving to Step 2.