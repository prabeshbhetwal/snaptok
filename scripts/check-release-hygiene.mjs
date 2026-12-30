#!/usr/bin/env node
/**
 * Release & changelog hygiene gate for SnapTok Android.
 *
 * Fails with exit code 1 if:
 * - CHANGELOG.md is missing an entry for the current versionName in app/build.gradle.kts
 * - release notes contain placeholder text or leaked internal engineering jargon
 * - updates/preview.json diverges from app/build.gradle.kts, CHANGELOG.md, or PreviewUpdateFeed rules
 */

import fs from "node:fs";
import { createPublicKey, verify } from "node:crypto";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const ROOT = path.resolve(__dirname, "..");
export const GRADLE_FILE = path.join(ROOT, "app", "build.gradle.kts");
export const CHANGELOG_FILE = path.join(ROOT, "CHANGELOG.md");
export const PREVIEW_FEED_FILE = path.join(ROOT, "updates", "preview.json");
const FEED_KEY_FILE = path.join(ROOT, "updates", "preview-key.spki");

export function signingPayload(feed) {
  return Buffer.from([feed.versionCode, feed.versionName, feed.minSdk, feed.size, feed.sha256.toLowerCase(),
    feed.url, feed.releaseNotes].join("\n"), "utf8");
}

export function verifyFeedSignature(feed, publicKey = fs.existsSync(FEED_KEY_FILE) ? fs.readFileSync(FEED_KEY_FILE, "utf8").trim() : null) {
  if (publicKey === null && !feed.signature) return;
  if (!publicKey || !feed.signature) throw new Error("The Preview feed needs its pinned public key and signature.");
  const key = createPublicKey({ key: Buffer.from(publicKey, "base64"), type: "spki", format: "der" });
  if (key.asymmetricKeyType !== "ec" || !verify("sha256", signingPayload(feed), key, Buffer.from(feed.signature, "base64"))) {
    throw new Error("The Preview feed signature does not verify.");
  }
}

const ASSET_URL_RE =
  /^https:\/\/github\.com\/prabeshbhetwal\/snaptok\/releases\/download\/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.apk$/;
const SHA256_RE = /^[a-f0-9]{64}$/;

const PLACEHOLDER_PATTERNS = [
  /\b(tbd|todo|placeholder|coming soon)\b/i,
  /^\s*(bug fixes(?: and improvements)?|minor improvements|misc fixes)\.?\s*$/i,
];

const JARGON_PATTERNS = [
  [/\bRoom\s+v\d+\b/i, "database schema version (Room vN)"],
  [/\bAES-\d+-[A-Z]+\b/, "raw encryption cipher (AES-...)"],
  [/\bAndroid\s+Keystore\b/i, "OS keystore implementation detail"],
  [/\bWorkManager\b/, "internal scheduling framework (WorkManager)"],
  [/\bMediaStore\b/, "internal Android storage API (MediaStore)"],
  [/\bKSP\b/, "internal build tool (KSP)"],
  [/\bHTTPS\b/, "network protocol acronym (HTTPS)"],
  [/\byt-dlp\b/i, "internal extractor binary name (yt-dlp)"],
  [/\bFFmpeg\b/i, "internal media binary name (FFmpeg)"],
  [/\bAPK\b/, "Android package jargon (APK)"],
];

export function parseGradleVersions() {
  const text = fs.readFileSync(GRADLE_FILE, "utf8");
  const codeMatch = text.match(/\bversionCode\s*=\s*(\d+)/);
  const nameMatch = text.match(/\bversionName\s*=\s*"([^"]+)"/);
  const sdkMatch = text.match(/\bminSdk\s*=\s*(\d+)/);
  if (!codeMatch || !nameMatch || !sdkMatch) {
    throw new Error(`Could not parse versionCode/versionName/minSdk from ${GRADLE_FILE}`);
  }
  return {
    versionCode: Number(codeMatch[1]),
    versionName: nameMatch[1],
    minSdk: Number(sdkMatch[1]),
  };
}

export function extractChangelogSection(versionName) {
  if (!fs.existsSync(CHANGELOG_FILE)) {
    throw new Error(`Missing CHANGELOG.md at repository root.`);
  }
  const lines = fs.readFileSync(CHANGELOG_FILE, "utf8").split(/\r?\n/);
  const escaped = versionName.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const headerRe = new RegExp(`^##\\s+\\[${escaped}\\](?:\\s+-.*)?\\s*$`);
  const start = lines.findIndex((line) => headerRe.test(line.trim()));
  if (start === -1) {
    throw new Error(`CHANGELOG.md has no section for version [${versionName}].`);
  }
  const body = [];
  for (let i = start + 1; i < lines.length; i++) {
    if (lines[i].startsWith("## ")) break;
    body.push(lines[i]);
  }
  const section = body.join("\n").trim();
  if (!section) {
    throw new Error(`CHANGELOG.md section [${versionName}] is empty.`);
  }
  return section;
}

export function formatReleaseNotes(section) {
  const formatted = [];
  for (const raw of section.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line) continue;
    if (line.startsWith("### ")) {
      formatted.push(`${line.slice(4).trim().replace(/:$/, "")}:`);
    } else if (line.startsWith("- ") || line.startsWith("* ")) {
      formatted.push(`\u2022 ${line.slice(2).trim()}`);
    } else {
      formatted.push(line);
    }
  }
  return formatted.join("\n");
}

function checkNotesQuality(label, notes, errors) {
  const nonEmpty = notes
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean);
  const bullets = nonEmpty.filter((l) => l.startsWith("\u2022 ") || l.startsWith("- ") || l.startsWith("* "));
  if (bullets.length === 0) {
    errors.push(`${label}: expected at least one bullet item.`);
  }
  for (const line of nonEmpty) {
    for (const pattern of PLACEHOLDER_PATTERNS) {
      if (pattern.test(line)) {
        errors.push(`${label}: placeholder text found -> ${JSON.stringify(line)}`);
      }
    }
  }
  for (const [pattern, desc] of JARGON_PATTERNS) {
    if (pattern.test(notes)) {
      errors.push(`${label}: contains internal engineering jargon (${desc}).`);
    }
  }
  if (notes.length > 8_000) {
    errors.push(`${label}: exceeds PreviewUpdateFeed's 8,000-character limit (${notes.length} chars).`);
  }
}

function main() {
  const args = process.argv.slice(2);
  if (args.length > 1 || (args.length && args[0] !== "--pending-release")) {
    throw new Error("Usage: check-release-hygiene.sh [--pending-release]");
  }
  const errors = [];
  const { versionCode, versionName, minSdk } = parseGradleVersions();
  const section = extractChangelogSection(versionName);
  const expectedNotes = formatReleaseNotes(section);
  checkNotesQuality(`CHANGELOG.md [${versionName}]`, expectedNotes, errors);

  if (!fs.existsSync(PREVIEW_FEED_FILE)) {
    errors.push(`Missing ${PREVIEW_FEED_FILE}.`);
  } else {
    let feed = null;
    try {
      feed = JSON.parse(fs.readFileSync(PREVIEW_FEED_FILE, "utf8"));
    } catch (err) {
      errors.push(`updates/preview.json is not valid JSON: ${err.message}`);
    }

    if (!feed || typeof feed !== "object" || Array.isArray(feed)) {
      errors.push("updates/preview.json must be an object.");
    } else {
      // A binary release must become public before its URL can replace the working feed.
      const pending = args[0] === "--pending-release" && feed.versionCode === versionCode - 1 &&
        feed.versionName !== versionName && /^\d+\.\d+\.\d+$/.test(feed.versionName) &&
        feed.url?.endsWith?.(`/v${feed.versionName}-preview/SnapTok-${feed.versionName}-build${feed.versionCode}-universal-preview.apk`);
      if (!pending || feed.signature) {
        try { verifyFeedSignature(feed); } catch (error) { errors.push(error.message); }
      }
      if (!pending && feed.versionCode !== versionCode) {
        errors.push(`updates/preview.json versionCode (${feed.versionCode}) != Gradle versionCode (${versionCode}).`);
      }
      if (!pending && feed.versionName !== versionName) {
        errors.push(`updates/preview.json versionName (${feed.versionName}) != Gradle versionName (${versionName}).`);
      }
      if (feed.minSdk !== minSdk) {
        errors.push(`updates/preview.json minSdk (${feed.minSdk}) != Gradle minSdk (${minSdk}).`);
      }
      if (!Number.isInteger(feed.size) || feed.size < 1 || feed.size > 256 * 1024 * 1024) {
        errors.push(`updates/preview.json size is invalid: ${JSON.stringify(feed.size)}`);
      }
      if (typeof feed.sha256 !== "string" || !SHA256_RE.test(feed.sha256)) {
        errors.push("updates/preview.json sha256 must be 64 lowercase hex characters.");
      }
      if (typeof feed.url !== "string" || !ASSET_URL_RE.test(feed.url)) {
        errors.push(`updates/preview.json url does not match PreviewUpdateFeed rules: ${JSON.stringify(feed.url)}`);
      }
      if (typeof feed.releaseNotes !== "string" || !feed.releaseNotes.trim()) {
        errors.push("updates/preview.json releaseNotes is empty.");
      } else {
        checkNotesQuality("updates/preview.json releaseNotes", feed.releaseNotes, errors);
        const publishedNotes = pending ? formatReleaseNotes(extractChangelogSection(feed.versionName)) : expectedNotes;
        if (feed.releaseNotes.trim() !== publishedNotes.trim()) {
          errors.push(
            "updates/preview.json releaseNotes is out of sync with CHANGELOG.md. " +
              "Run `node scripts/sync-preview-feed.mjs --notes-only` (or with --apk and --tag) to sync."
          );
        }
      }
    }
  }

  if (errors.length > 0) {
    console.error("Release hygiene check FAILED:");
    for (const err of errors) {
      console.error(`  - ${err}`);
    }
    process.exit(1);
  }

  console.log(`Release hygiene check PASSED for SnapTok ${versionName} (build ${versionCode}).`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main();
}
