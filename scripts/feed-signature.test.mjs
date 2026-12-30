import { test } from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync, sign } from "node:crypto";
import { signingPayload, verifyFeedSignature } from "./check-release-hygiene.mjs";

test("the detached signature covers the exact Android manifest fields and UTF-8 notes", () => {
  const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const key = publicKey.export({ type: "spki", format: "der" }).toString("base64");
  const feed = { versionCode: 26, versionName: "2.2.0", minSdk: 29, size: 12,
    sha256: "ABC", url: "https://example.org/app.apk", releaseNotes: "• First\n• Second" };
  const payload = signingPayload(feed);
  assert.equal(payload.toString(), "26\n2.2.0\n29\n12\nabc\nhttps://example.org/app.apk\n• First\n• Second");
  assert.throws(() => verifyFeedSignature(feed, key));
  feed.signature = sign("sha256", payload, privateKey).toString("base64");
  verifyFeedSignature(feed, key);
  assert.throws(() => verifyFeedSignature({ ...feed, size: 13 }, key));
  assert.throws(() => verifyFeedSignature(feed, null));
});
