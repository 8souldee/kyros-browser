# Kyros Browser

**100% Free & Open-Source (MIT)** — A calm, flagship **Android TV browser** designed in an **Obsidian & Ice** aesthetic for smooth performance on **budget 2021 Android 11 TVs (1 GB RAM / 8 GB storage)**.

No ads. No telemetry. No subscriptions. No paywalls.

## What's New in v1.0.0
- **Obsidian & Ice Visual Identity** — refined matte obsidian (`#09090B`) palette with a single electric cobalt accent (`#5B9BFF`), custom brushed-platinum geometric **K** launcher icon & TV banner, bundled **Plus Jakarta Sans** typography, and 39 crisp monochrome vector icons.
- **Calm, Spacious Home Canvas** — minimal top toolbar, ambient clock header, centered Hero Search capsule with integrated Phone QR action, balanced 4×2 Quick Launch grid, and a quiet Recent strip.
- **Unified Two-Pane TV Settings Hub (`SettingsActivity`)** — dedicated left navigation rail and spacious right detail pane organized into 8 clear categories:
  1. **General** — Search engine (`Google`, `DuckDuckGo`, `Startpage`), desktop site mode, startup restore
  2. **Privacy & Shields** — all 10 Shields controls (badge count, blocking level, block scripts, fingerprinting protection, cookie mode, forget site on close, broken-site contact preference, element blocking in private tabs, Content Filtering sub-page, Adblock-Only mode)
  3. **Appearance** — TV reading scale (`80%–150%`) and Night Tint eye-care dimmer
  4. **Video & Audio** — Smooth Video (Force H.264 HW decode), YouTube & YT Music ad skipper, lively audio presets (`Cinema`, `Music+`, `Voice`, `Off`), live TV volume control, and honest DSP status
  5. **Remote & Cursor** — VSync delta-time physics virtual cursor with configurable glide speed (`Slow` / `Normal` / `Fast`) and shortcut legend
  6. **History & Data** — live RAM meter with Boost RAM action, history cleanup, and clear-on-exit
  7. **Cloud Vault** — 500 MB / 1 GB offline `.mht` snapshot vault, bookmark backups, and encrypted HTTPS-only WebDAV sync
  8. **About Kyros** — version, active filter count, security hardening overview, and MIT license
- **Dedicated Card Overlays** — crisp Quick Shields popover, 3-column Quick Tools drawer, and card-based Tab switcher (strictly 1 live `WebView` in RAM for low-memory TVs).

## Core Engine & Security
- **92,000+ Built-in Offline Rules + 24h OISD Small Auto-Sync** (`ShieldEngine.kt`) blocking ads, trackers, popunders, ad redirects, cookie banners, social widgets, and smart TV telemetry.
- **Stability-First Video & Music Playback** — steers streams toward hardware-decoded H.264 and strips ad payloads safely without breaking HTTP response headers or interrupting playback.
- **Permanent In-Place Updates** — signed with a persistent keystore in GitHub Actions Secrets so every `v0.3.0+` release installs smoothly over previous versions without uninstalling.
- **Security Hardening** — HTTPS-only Network Security Config, Android Keystore AES-256-GCM encrypted WebDAV credentials, hardened WebView sandboxing (`allowFileAccess=false`, `allowContentAccess=false`, strict TLS error cancel, safe scheme allowlist), hardened LAN-only QR Bridge (128-bit constant-time token, XSS escaping, CSP headers, 5-min expiry), `allowBackup="false"`, and R8 shrinking.

## Build, Test & Sideload
```bash
# Run unit & security tests, Android Lint, and build APKs
gradle testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon

# Sideload onto Android 11 TV over Wi-Fi ADB
adb connect <TV_IP>:5555
adb install -r kyros-browser-v1.0.0.apk
```

## License & Attribution
- Released under the [MIT License](LICENSE).
- Built-in `bundled_hosts.txt` derived from [StevenBlack/hosts](https://github.com/StevenBlack/hosts) (MIT License).
- Bundled UI font: [Plus Jakarta Sans](https://github.com/tokotype/PlusJakartaSans) (SIL Open Font License).
