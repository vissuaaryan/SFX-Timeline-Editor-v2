# SFX Timeline Editor v3.0 PRO — Android Source Project

Full Pro-grade, 10,000-file zero-lag Android sound-design studio for the **LogiCut → Device-Only AI Prompt → Auto-Linked Timeline → CapCut Real-Time Preview → Cinema DSP MP4/WAV Export** workflow.

## Key v3.0 PRO Highlights

- **CapCut-Style Real-Time Synced Preview:** Dual-ExoPlayer lockstep plays your source video + live DSP-mixed SFX & Music together with a moving white vertical playhead, interactive tap/drag scrubbing, instant **A/B (`SFX ON` / `ORIG`)** compare, and automatic ~150ms preview rebuilds whenever you tweak volume, timing, pitch, reverse, or EQ.
- **30-Step Undo & Redo in Every Project:** Undo/Redo any timeline, volume, timing, DSP, or asset-link change with 1 tap.
- **Strict Device-Library-Only AI Prompt (Default ON):** AI is strictly instructed to ONLY use audio files that already exist on your phone—zero external download links—plus Ultra-Compact TSV manifest mode (75% smaller for 5,000–10,000 files), Style/Language presets, Token Estimator, and Direct Android Share Sheet.
- **4-Tier Fuzzy Auto-Linker + 1-Tap Smart Fill Missing:** Automatically links device SFX via `library_asset_id`, normalized filename, search phrase, and fuzzy token matching—plus 1-tap **Smart Fill** for any remaining slots.
- **10,000-File Zero-Lag SQLite Library:** Paginated SQLite queries (`80/page`), ZIP Pack direct import, Auto-Tagging & smart categorization, Multi-Select Batch Move/Fav/Delete, Duration/Sort filters, Broken-File Cleaner, and Storage/Cache Manager.
- **Cinema DSP Audio Engine (`OfflineAudioMixer`):** Persistent PCM disk cache, Voice-Aware Auto Ducking (reads your video's speech RMS!), SFX Ducking, Pitch (`0.75x–1.50x`), Reverse Riser toggle, 3-Band EQ (Bass/Mid/Treble), 100Hz HPF, Stereo Width, Fade Curves (`Linear`/`Exp`/`S-Curve`), Solo/Mute, Global Sync Shift, `-14 LUFS` Normalization, and `-1 dBTP` Soft-Knee Limiter.
- **Crash-Free Pro Export:** 1-tap **Export MP4 to Gallery (`Movies/SFX Studio`)**, Custom Folder MP4, Separate **Master WAV** & **SFX/Music Stems**, Auto-Retry codec fallback, Instant Share, Post-Export Peak dB Report, and graceful missing-SFX skipping (never blocks or crashes!).

## Build APK via GitHub Actions

Extract this ZIP, push to your GitHub repo (`main` branch), and run **Actions → Build SFX Timeline Editor APK** to download `app-debug.apk`.
