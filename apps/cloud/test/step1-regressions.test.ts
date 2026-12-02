// apps/cloud/test/step1-regressions.test.ts
import { describe, it } from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import {
  hashPassword,
  verifyPassword,
  fingerprintSpkiPublicKeyHex,
  verifyEcdsaP256Signature,
} from "../src/utils/crypto.ts";
import {
  canChangeRole,
  canRemove,
  countRootAdmins,
} from "../src/services/membership.ts";
import { parseEnv } from "../src/config/env.ts";
import { LoginRateLimiter, extractClientIp } from "../src/middleware/rateLimit.ts";
import { ERROR_CODES } from "@smart-chanting/contracts/errors";
import { Types } from "mongoose";

describe("Step 1 P1-P3 contract & unit checks", () => {
  it("3.1 scrypt embeds OWASP params (16384/8/5) and clamps N >= 16384 in production", async () => {
    const { hash, salt } = await hashPassword("correct-horse-battery-staple", 4096);
    assert.match(hash, /^scrypt\$16384\$8\$5\$[0-9a-f]+$/);
    assert.equal(await verifyPassword("correct-horse-battery-staple", hash, salt, 16384), true);
    assert.equal(await verifyPassword("wrong-password", hash, salt, 16384), false);
  });

  it("3.2 password hashing and verification preserve leading/trailing whitespace", async () => {
    const pw = "  leading-and-trailing  ";
    const { hash, salt } = await hashPassword(pw, 16384);
    assert.equal(await verifyPassword(pw, hash, salt, 16384), true);
    assert.equal(await verifyPassword(pw.trim(), hash, salt, 16384), false);
  });

  it("3.3 EC P-256 SPKI DER key fingerprinting and base64 DER ECDSA signature verification", () => {
    const { publicKey, privateKey } = crypto.generateKeyPairSync("ec", {
      namedCurve: "prime256v1",
    });
    const spkiDerBase64 = publicKey.export({ format: "der", type: "spki" }).toString("base64");
    const nonce = crypto.randomBytes(32).toString("hex");
    const sigBase64 = crypto.sign("sha256", Buffer.from(nonce, "utf8"), privateKey).toString("base64");

    const fp = fingerprintSpkiPublicKeyHex(spkiDerBase64);
    assert.equal(fp.length, 64);
    assert.equal(verifyEcdsaP256Signature(spkiDerBase64, nonce, sigBase64), true);
    assert.equal(verifyEcdsaP256Signature(spkiDerBase64, nonce, Buffer.from(sigBase64, "base64").toString("hex")), false);

    const rsa = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
    const rsaSpkiBase64 = rsa.publicKey.export({ format: "der", type: "spki" }).toString("base64");
    assert.throws(() => fingerprintSpkiPublicKeyHex(rsaSpkiBase64));
  });

  it("2.1-2.3 role matrix and sole root_admin checks", () => {
    assert.equal(
      canChangeRole({ actorRole: 2, targetRole: 1, newRole: 2, isSelf: false, rootAdminCount: 1 }).allowed,
      true,
    );
    assert.equal(
      canRemove({ actorRole: 1, targetRole: 0, isSelf: false, rootAdminCount: 1 }).allowed,
      true,
    );
    assert.equal(
      canChangeRole({ actorRole: 2, targetRole: 2, newRole: 1, isSelf: true, rootAdminCount: 1 }).code,
      "SOLE_ROOT_ADMIN",
    );
    assert.equal(
      canChangeRole({ actorRole: 2, targetRole: 2, newRole: 1, isSelf: true, rootAdminCount: 2 }).allowed,
      true,
    );
    const id1 = new Types.ObjectId();
    const id2 = new Types.ObjectId();
    assert.equal(
      countRootAdmins([
        { user_id: id1, role: 2 },
        { user_id: id2, role: 1 },
      ]),
      1,
    );
  });

  it("1.7 rate limiter reserves before hashing, keeps IP bucket on refund, and ignores xff in production", () => {
    const limiter = new LoginRateLimiter(2, 60_000);
    limiter.reserveAttempt(["ip:1.2.3.4", "acct:alice"]);
    limiter.reserveAttempt(["ip:1.2.3.4", "acct:alice"]);
    assert.throws(() => limiter.reserveAttempt(["ip:1.2.3.4", "acct:alice"]));

    limiter.refundSuccess(["ip:1.2.3.4", "acct:alice"]);
    // IP bucket still has 2 attempts recorded, so another account from same IP is blocked
    assert.throws(() => limiter.reserveAttempt(["ip:1.2.3.4", "acct:bob"]));

    assert.equal(
      extractClientIp({ "cf-connecting-ip": "9.9.9.9", "x-forwarded-for": "1.1.1.1" }, true),
      "9.9.9.9",
    );
    assert.equal(extractClientIp({ "x-forwarded-for": "1.1.1.1" }, true), "unknown");
  });

  it("3.4-3.5 INTERNAL_ERROR contract code and startup secret validation", () => {
    assert.ok(ERROR_CODES.includes("INTERNAL_ERROR"));
    assert.throws(() =>
      parseEnv({
        API_OBJECT: {} as DurableObjectNamespace,
        MONGODB_URI: "mongodb://localhost:27017/test",
        JWT_ACCESS_SECRET: "short",
        REFRESH_TOKEN_PEPPER: "0123456789abcdef",
        FINGERPRINT_AES_KEY_HEX: "00112233445566778899aabbccddeeff",
        FINGERPRINT_HMAC_KEY: "0123456789abcdef",
        SERVICE_TOKEN_PEPPER: "0123456789abcdef",
      }),
    );
  });
});