# Kyros Browser

**100% Free & Open-Source (MIT)** — A sleek, **liquid glassmorphism Android TV browser** engineered for smooth performance on **budget 2021 Android 11 TVs (1 GB RAM / 8 GB storage)**.

No ads. No telemetry. No subscriptions. No paywalls.

## Highlights
- **Liquid Glassmorphism on Pure Black** — translucent frosted glass cards, glowing cyan/violet/coral focus rims, smooth D-pad focus scaling, and pure AMOLED black ambient background tuned for 60 fps on 1 GB RAM TVs.
- **Lively Stream Audio (`AudioBoostController.kt`)** — built-in **Cinema Lively**, **Music Bass+**, and **Clear Voice** presets using Android native `LoudnessEnhancer`, `BassBoost`, and `Equalizer` (zero cross-origin muting on YouTube, YT Music, or web streams!).
- **Instant High-Power Ad, Tracker & Cookie Shield (`ShieldEngine.kt`)**
  - **92,000+ built-in offline domains** (`shield_domains.txt` + MIT-licensed `bundled_hosts.txt`) active immediately with zero wait on first launch
  - **Auto-syncs OISD Small (~69,593 live domains)** every 24 hours over HTTPS
  - Blocks popunders, top-level ad redirects (`/afu.php`, `?zoneid=`, etc.), invisible clickjack overlays, cookie-consent banners, crypto miners, and smart TV telemetry
  - **Standard & Aggressive Shields** + **3 Cookie Blocker modes** (`Block 3rd-party`, `Block ALL`, `Allow`)
  - **Stability-first YouTube & YT Music ad skipper** (strips ad keys safely without breaking response headers, and mutes/accelerates only verified `.ad-showing` breaks so music never stops mid-song!)
- **Clean Search Engines** — **Google**, **DuckDuckGo** (default), and **Startpage**.
- **Seamless Updates** — releases are signed with a persistent signing key stored in GitHub Actions Secrets, so every v0.3.0+ update installs in-place without uninstalling!
- **Security Hardening** — HTTPS-only Network Security Config, Android Keystore AES-256-GCM encrypted WebDAV credentials, hardened WebView (file/content access off, strict TLS error handling, safe scheme allowlist), hardened LAN-only QR Bridge (128-bit constant-time token, XSS escaping, CSP headers, 5-min expiry), `allowBackup="false"`, and R8 optimization.
- **Free 500 MB / 1 GB Cloud Vault** — local offline `.mht` pages, JSON bookmark backups, and HTTPS-only WebDAV sync.

## Build, Test & Sideload
```bash
# Run unit & security tests, Android Lint, and build APKs
gradle testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon

# Sideload onto Android 11 TV over Wi-Fi ADB
adb connect <TV_IP>:5555
adb install -r kyros-browser-v0.3.0.apk
```

## License & Attribution
- Released under the [MIT License](LICENSE).
- Built-in `bundled_hosts.txt` derived from [StevenBlack/hosts](https://github.com/StevenBlack/hosts) (MIT License).
