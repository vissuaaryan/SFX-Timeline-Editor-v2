# SFX Timeline Editor v2.0 — Android Source Project

Studio-grade, crash-free, lag-free Android app for the **LogiCut → AI Sound Design JSON → Offline SFX Library → Final MP4** workflow.

## What's New in v2.0.0

- **Crash-Free 2-Track Export Engine (`OfflineAudioMixer` + `TimelineExporter`):**
  - Pre-mixes all linked SFX & Music cues offline on a background thread using streaming 1-second float chunks (~384 KB constant RAM) into ONE 48 kHz Stereo WAV master track, then renders Video + 1 Audio track via Media3 Transformer.
  - Eliminates OOM crashes, "auto-back" force-closes, MediaCodec limit errors, and Main-Thread UI freezes.
  - **Missing SFX Never Block Export:** If 1, 2, or more SFX are missing, they are gracefully skipped while all linked cues render cleanly.
  - **All JSON Mix Features Now Active:** Real Smart Music Ducking (`music_ducking` / `ducking_enabled`), per-event Volume, smooth Fade In / Fade Out, Constant-Power Stereo Pan, `master_volume`, `master_fade_out_ms`, automatic Music looping, and transparent Soft-Knee Anti-Clip Limiter.
  - Live progress polling (`0–50%` audio mix, `50–98%` MP4 render, `98–100%` save), Cancel support, and automatic temp cache cleanup.
- **100% Lag-Free Audio Library:**
  - Parallel 3-worker IO batch import with 20-item chunked Room DB inserts and throttled progress updates.
  - Fully memoized filtering, category map lookups, and debounced search.
  - Fixed `AudioPreviewController` replay bug + visible top progress bar + proper Scaffold padding.
- **Smart Library Auto-Matching (`AutoAssetResolver`):**
  - Matches `library_asset_id` directly first, then normalized filename across types, then `search_phrase`.
- **Complete Studio UI Overhaul:**
  - Sleek Obsidian + Neon Pink + Electric Cyan dark studio theme across all tabs.
  - **1-Screen "I Have Code":** Fixed-height scrollable JSON box + 1-tap Paste Clipboard + Validate button always visible without scrolling.
  - **Unified Timeline SFX Cards:** No separate giant Assets list above the timeline—each card shows the SFX name, status pill, quick audition/jump/link actions, and its **Volume slider directly underneath**, plus an expandable Fine-Tune panel (`-100ms/-25ms/+25ms/+100ms` nudge, Fade In/Out, Pan, Mute, Remove) and an interactive Visual Mini-Timeline Strip.

## Build APK via GitHub Actions

Push these files to your GitHub repo (`main` branch) and run **Actions → Build SFX Timeline Editor APK** to download `app-debug.apk`.
