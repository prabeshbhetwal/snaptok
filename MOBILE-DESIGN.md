# SnapTok Android — Mobile Design System (`MOBILE-DESIGN.md`)

**Visual Identity:** **Titanium Monochrome** (Apple Pro · Bugatti · Raycast · Leica restraint)
**Motion System:** **Apple + ColorOS 17 Living Flow** (`SnapTokMotion.kt`)
**Platforms:** Android 10–15+ (`minSdk 29`, `targetSdk 35`), phones, foldables, and tablets (`NavigationBar` ↔ `NavigationRail`).

---

## 1. 3-Colour + Opacity System (60-30-10 Balance)

Saved videos, photo carousels, and thumbnails provide 100% of the visual colour. App chrome stays whisper-quiet, high-contrast, and architectural across **Dark (Default)**, **AMOLED**, **Light**, and opt-in **Material You Dynamic Colour** (Android 12+).

| Role | Dark Signature | AMOLED True Black | Light Alabaster |
| :--- | :--- | :--- | :--- |
| **Canvas (60%)** | `#060608` | `#000000` | `#F8F8FA` |
| **Surface Ladder (`L1 → L2 → L3`)** | `#111115` → `#1A1A20` → `#23232B` | `#0C0C0F` → `#16161B` → `#202027` | `#F3F3F7` → `#FFFFFF` → `#EFEFF3` → `#E5E5EB` |
| **Ink Primary / Secondary (30%)** | `#F5F5F7` / `#A4A6B0` | `#F5F5F7` / `#A4A6B0` | `#0B0B0D` / `#53555F` |
| **Primary CTA Pill** | `#FFFFFF` fill / `#060608` text | `#FFFFFF` fill / `#000000` text | `#0B0B0D` fill / `#FFFFFF` text |
| **Titanium Chrome & Outlines (10%)** | `#D6D8E0` / `#676978` | `#E2E4EC` / `#676978` | `#3C3E46` / `#70727E` |
| **Semantic Status Only** | Success `#34D399` · Warning `#F59E0B` · Error `#F87171` | Same | Success `#065F46` · Warning `#92400E` · Error `#B91C1C` |

- Every foreground/background pair is verified at `≥ 4.5:1` WCAG AA contrast in `SnapTokContrastTest`.
- Zero legacy muted green surfaces, zero boxed card walls in Settings, zero purple-to-blue gradients.

---

## 2. Typography & Geometry (Tim Gabe Senior Scorecard)

- **Single sans family, strictly 4 size steps & 2 weights:**
  - `26sp SemiBold` (tight `1.15×` line-height, `-0.025em` tracking) — Screen titles
  - `16sp SemiBold` (`1.3×` line-height, `-0.01em` tracking) — Card titles, primary actions
  - `14sp Regular` (`1.45×` line-height) — Body copy, list labels
  - `12sp Regular / SemiBold` (`1.35×` line-height) — Metadata, departure-board telemetry
- **Mandatory `tnum` (`tabular-nums`)** on all progress percentages, speeds, durations, sizes, and counts.
- **8dp / 4dp Spacing Grid** with `1×` (`8–12dp`) intra-group spacing vs `2×` (`20–24dp`) inter-group spacing.
- **Concentric Corner Radii:** `outerRadius = innerRadius + padding` (`24dp` hero, `20dp` tile, `14dp` inner thumbnail, `18dp` pill CTA, borderless `0.75dp` hairline dividers in Settings).
- **Ergonomics:** `≥ 48×48 dp` touch targets, `≥ 56 dp` clearance above gesture navigation, full `200%` font scale support.

---

## 3. Motion & Interaction Laws (`SnapTokMotion.kt`)

1. **`0 ms` Touch-Down Squash + Touch-Up Commit:** Immediate `0.955×` scale on buttons (`0.90×` on Floating Save shutter) at `stiffness = 800f`; actions commit strictly on clean release so dragging off cancels safely.
2. **Fluid Time Scale:** `120 ms` micro-interactions, `320 ms` enter transitions, `240 ms` exits (`20%` faster), `50 ms` overlap so screens never flash blank, `30 ms` list/grid stagger.
3. **Calibrated Springs:** Heavily/critically damped (`dampingRatio = 0.85f`) for everyday UI; underdamped ($\zeta \approx 0.72$) strictly for velocity-inherited Floating Shutter edge-docking and the single `1.045×` Peak-End save pulse.
4. **Asymptotic Rubber-Banding:** `64 * over / (over + 150)` past safe drag bounds.
5. **Acquisition-Expanding Pill Sliders:** Track expands vertically under thumb acquisition (`14dp → 22dp`) with crisp `CLOCK_TICK` wall-impact haptics at `0%` and `100%`.
6. **Blur-Crossfade Icon Swaps:** Outgoing icons scale + blur (`4dp` on Android 12+) during status transitions (`Download → Check`).
7. **Accessibility & Performance:** Honours SnapTok's `Reduce motion` setting and system animator scale; degrades translucency cleanly on Android 10–11 and low-RAM devices; verified via `dumpsys gfxinfo`.
