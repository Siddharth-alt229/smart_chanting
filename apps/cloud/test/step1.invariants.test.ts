// apps/cloud/test/step1.invariants.test.ts
import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { intToRole, roleToInt } from "@smart-chanting/contracts/roles";
import { LoginRateLimiter } from "../src/middleware/rateLimit.ts";
import {
  hashPassword,
  verifyPassword,
  encryptAes128Gcm,
  decryptAes128Gcm,
  signJwtHs256,
  verifyJwtHs256,
} from "../src/utils/crypto.ts";

describe("Step 1 Core Invariants & Crypto Primitives", () => {
  it("maps roles 0/1/2 bidirectionally with regular/admin/root_admin", () => {
    assert.equal(roleToInt("regular"), 0);
    assert.equal(roleToInt("admin"), 1);
    assert.equal(roleToInt("root_admin"), 2);
    assert.equal(intToRole(0), "regular");
    assert.equal(intToRole(1), "admin");
    assert.equal(intToRole(2), "root_admin");
  });

  it("hashes and verifies passwords with scrypt", async () => {
    const { hash, salt } = await hashPassword("secret-passphrase-123", 1024);
    assert.equal(await verifyPassword("secret-passphrase-123", hash, salt, 1024), true);
    assert.equal(await verifyPassword("wrong-passphrase-123", hash, salt, 1024), false);
  });

  it("encrypts and decrypts device fingerprint with AES-128-GCM", () => {
    const key16 = Buffer.from("00112233445566778899aabbccddeeff", "hex");
    const fp = "a".repeat(64);
    const enc = encryptAes128Gcm(fp, key16);
    assert.equal(decryptAes128Gcm(enc, key16), fp);
  });

  it("signs and verifies short-lived HS256 JWT access tokens", () => {
    const token = signJwtHs256({ sub: "u1", sid: "s1", client: "web" }, "test-secret", 900);
    const decoded = verifyJwtHs256(token, "test-secret");
    assert.equal(decoded?.sub, "u1");
    assert.equal(verifyJwtHs256(token, "bad-secret"), null);
  });

  it("enforces 5-failures-per-minute rate limit", () => {
    const limiter = new LoginRateLimiter(5, 60_000);
    for (let i = 0; i < 5; i++) {
      limiter.checkLimit(["ip:1.2.3.4", "acct:alice"]);
      limiter.recordFailure(["ip:1.2.3.4", "acct:alice"]);
    }
    assert.throws(() => limiter.checkLimit(["ip:1.2.3.4", "acct:alice"]));
    limiter.clear(["ip:1.2.3.4", "acct:alice"]);
    assert.doesNotThrow(() => limiter.checkLimit(["ip:1.2.3.4", "acct:alice"]));
  });
});