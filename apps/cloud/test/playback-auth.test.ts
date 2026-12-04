
import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  isValidServiceTokenFormat,
  serviceTokenBelongsToDevice,
  isServiceTokenActive,
  serviceTokenHasScope,
} from "../src/middleware/playbackAuth.ts";

const activeStatusToken = {
  kind: "api",
  revoked_at: null,
  expires_at: null,
  scopes: ["status:read"],
};

describe("Playback service-token validation", () => {
  it("accepts the generated service-token format and rejects malformed tokens", () => {
    assert.equal(
      isValidServiceTokenFormat(`sct_live_${"a".repeat(48)}`),
      true,
    );

    assert.equal(isValidServiceTokenFormat("sct_live_short"), false);
    assert.equal(isValidServiceTokenFormat("not-a-service-token"), false);
  });

  it("rejects a token presented against a different device ID", () => {
    assert.equal(
      serviceTokenBelongsToDevice(
        "aaaaaaaaaaaaaaaaaaaaaaaa",
        "bbbbbbbbbbbbbbbbbbbbbbbb",
      ),
      false,
    );

    assert.equal(
      serviceTokenBelongsToDevice(
        "aaaaaaaaaaaaaaaaaaaaaaaa",
        "AAAAAAAAAAAAAAAAAAAAAAAA",
      ),
      true,
    );
  });

  it("rejects a token without the required scope", () => {
    assert.equal(
      serviceTokenHasScope(
        activeStatusToken.scopes,
        "playback:control",
      ),
      false,
    );

    assert.equal(
      serviceTokenHasScope(
        activeStatusToken.scopes,
        "status:read",
      ),
      true,
    );
  });

  it("rejects expired tokens", () => {
    assert.equal(
      isServiceTokenActive(
        {
          ...activeStatusToken,
          expires_at: new Date("2020-01-01T00:00:00.000Z"),
        },
        new Date("2026-12-04T00:00:00.000Z"),
      ),
      false,
    );
  });

  it("rejects revoked tokens", () => {
    assert.equal(
      isServiceTokenActive({
        ...activeStatusToken,
        revoked_at: new Date(),
      }),
      false,
    );
  });

  it("rejects OAuth tokens for API playback authentication", () => {
    assert.equal(
      isServiceTokenActive({
        ...activeStatusToken,
        kind: "oauth",
      }),
      false,
    );
  });

  it("accepts an active API token", () => {
    assert.equal(
      isServiceTokenActive(
        activeStatusToken,
        new Date("2026-12-04T00:00:00.000Z"),
      ),
      true,
    );
  });
});
