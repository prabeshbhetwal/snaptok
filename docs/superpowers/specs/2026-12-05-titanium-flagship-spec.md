# SnapTok Android — Flagship Unified Downloader Specification (Titanium Edition)

- **Status:** Approved by owner (`2026-12-05`)
- **Branch:** `feat/titanium-flagship-unified`
- **Visual System:** [MOBILE-DESIGN.md](../../../MOBILE-DESIGN.md) (Titanium Monochrome + Apple/ColorOS 17 Living Flow Motion)

## Summary of Scope
1. **Unified Android Downloader:** Remove `PUBLIC_PREVIEW`, `PublicPreviewPolicy`, `PublicImportScreen`, `LocalMediaImporter`, and `personalPreview` build split. Support all Android 10–15+ devices (`arm64-v8a`, `armeabi-v7a`, `x86_64`, universal APK) across phones, foldables, and tablets.
2. **Broad Public HTTPS Platform Support:** Preserve dedicated canonicalisers and photo-carousel pipelines for TikTok, X, Instagram, YouTube (plus `/playlist?list=...`), Facebook, Reddit, and Twitch, and enable **Any public HTTPS site** (`1,000+` `yt-dlp` sites) guarded by strict SSRF/localhost/private-IP/credential/traversal checks.
3. **Multi-Platform 1-Tap Floating Capture:** Expand on-tap Accessibility capture to browsers (zero-popup URL-bar extraction across Chrome, Samsung Internet, Firefox, Brave, Edge, Opera, Vivaldi, DuckDuckGo) and major native social apps (TikTok, YouTube/ReVanced, Instagram, X/Twitter, Reddit, Facebook/Lite, Twitch, Pinterest, Threads, Bluesky) + safe clipboard fallback.
4. **Room `v4 → v5`, Storage, Formats, Playlists & Parallel Execution:**
   - Migrate Room cleanly (`4 → 5`, `schemas/5.json`) adding container (`mp4`/`mkv`), audio format (`m4a`/`original`), subfolder mode (`none`/`platform`/`creator`), filename template, metadata/subtitles flags, cookies flag, and custom flags.
   - Honour bundled LGPL-2.1 FFmpeg 7.1.5 capabilities (`--disable-encoders --enable-encoder=aac`, full LGPL muxers).
   - Configurable parallel workers (`Semaphore(1..3)`, auto-clamped to `1` on low-RAM devices) + Playlist inspection & bulk queueing (`Single`, `Ask & pick`, `Whole playlist` capped `25/50/100`).
5. **Security & Privacy Hardening:**
   - **Android Keystore AES-256-GCM `CookieVault`** for optional restricted-post cookies (import `cookies.txt` or optional WebView capture, `0600` ephemeral temp file wiped immediately in `finally`).
   - **Guarded `CustomArgsPolicy`** blocking shell execution (`--exec*`), config overrides, output/path escapes, and cookie/netrc redirection.
6. **Titanium Monochrome UI, 3-Step Onboarding & 2-Tier Settings:**
   - 3-step skippable Onboarding with Endowed Progress and pre-selected smart defaults.
   - Fluid Capsule live 3-stage progress + Peak-End completion card on Save, Share Sheet Instant vs Quick Options modes, humanized Library vault with shared-style detail sheet & active-tab scroll-to-top.
   - 100% build-18 Settings parity split cleanly into **Everyday Settings** (borderless hairline rows, acquisition-expanding Floating Button Size & Visibility sliders, Notifications, Engine & App Updates, Storage) and a dedicated **Advanced Settings** sub-screen.
7. **Commercial Readiness Hook:** Internal `Entitlements` boundary defaulting to full access (zero active paywall UI today) ready for future 14-day free trial + Monthly/Yearly plans.
