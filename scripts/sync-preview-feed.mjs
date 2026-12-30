#!/usr/bin/env node
/**
 * Synchronises updates/preview.json from CHANGELOG.md, app/build.gradle.kts, and an optional APK.
 */

import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import {
  PREVIEW_FEED_FILE,
  extractChangelogSection,
  formatReleaseNotes,
  parseGradleVersions,
  signingPayload,
  verifyFeedSignature,
} from "./check-release-hygiene.mjs";

function parseArgs(argv) {
  const result = { apk: null, tag: null, notesOnly: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--notes-only") {
      result.notesOnly = true;
    } else if (arg === "--signing-payload") {
      result.payloadOnly = true;
    } else if (arg === "--signature-file" && argv[i + 1]) {
      result.signatureFile = argv[++i];
    } else if (arg === "--apk" && argv[i + 1]) {
      result.apk = argv[++i];
    } else if (arg === "--tag" && argv[i + 1]) {
      result.tag = argv[++i];
    } else {
      throw new Error(`Unknown or incomplete argument: ${arg}`);
    }
  }
  return result;
}

function sha256File(filePath) {
  const hash = crypto.createHash("sha256");
  hash.update(fs.readFileSync(filePath));
  return hash.digest("hex");
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  const { versionCode, versionName, minSdk } = parseGradleVersions();
  const section = extractChangelogSection(versionName);
  const notes = formatReleaseNotes(section);

  const existing = fs.existsSync(PREVIEW_FEED_FILE)
    ? JSON.parse(fs.readFileSync(PREVIEW_FEED_FILE, "utf8"))
    : {};

  let payload;
  if (args.notesOnly) {
    if (existing.versionCode !== versionCode || existing.versionName !== versionName) {
      throw new Error("Publish the versioned APK before changing the feed to a new version.");
    }
    payload = { ...existing, releaseNotes: notes };
  } else {
    if (!args.apk || !fs.existsSync(args.apk)) {
      throw new Error("Pass --apk <path-to-universal-preview.apk> or use --notes-only.");
    }
    const stat = fs.statSync(args.apk);
    if (path.basename(args.apk) !== `SnapTok-${versionName}-build${versionCode}-universal-preview.apk` ||
        !stat.isFile() || stat.size < 1 || stat.size > 256 * 1024 * 1024) {
      throw new Error("Expected the versioned universal Preview APK.");
    }
    const tag = args.tag || `v${versionName}-preview`;
    payload = {
      versionCode,
      versionName,
      minSdk,
      size: stat.size,
      sha256: sha256File(args.apk),
      url: `https://github.com/prabeshbhetwal/snaptok/releases/download/${tag}/${path.basename(args.apk)}`,
      releaseNotes: notes,
    };
  }

  if (args.payloadOnly) {
    process.stdout.write(signingPayload(payload));
    return;
  }
  if (args.signatureFile) payload.signature = fs.readFileSync(args.signatureFile).toString("base64");
  if (existing.signature && !payload.signature) throw new Error("Cannot replace a signed feed with an unsigned one.");
  verifyFeedSignature(payload);
  fs.writeFileSync(PREVIEW_FEED_FILE, `${JSON.stringify(payload, null, 2)}\n`, "utf8");
  console.log(`Updated ${PREVIEW_FEED_FILE} for SnapTok ${versionName} (build ${versionCode}).`);
}

main();
