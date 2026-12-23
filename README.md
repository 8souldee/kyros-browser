# Kyros Browser

**100% Free & Open-Source (MIT)** — A hardened, **Brave-inspired Android TV browser** built specifically for **budget 2021 Android 11 TVs (1 GB RAM / 8 GB storage)**.

No ads. No telemetry. No subscriptions. No paywalls.

## Powerful Ad, Tracker & Cookie Blocking (`ShieldEngine.kt`)
- **400+ curated high-impact built-in domains** (`app/src/main/assets/shield_domains.txt`) covering:
  - Ad exchanges, SSPs, DSPs, popunders, push-spam, and redirect traps
  - Analytics, session replay, cross-site tracking pixels, and identity graphs
  - **Cookie-consent banners & CMP scripts** (OneTrust, Cookiebot, Quantcast, Didomi, Sourcepoint, CookieYes, TrustArc, Usercentrics, and more)
  - Fingerprinting & device profiling services
  - Crypto miners, OTT/video ad servers, and Smart TV ACR telemetry
- **Aggressive Shields Mode** (toggle in Shields menu): blocks third-party tracking scripts and unknown third-party iframes while keeping major CDNs working
- **Cookie Blocker Modes**: `Block 3rd-party cookies` (default), `Block ALL cookies`, or `Allow cookies`
- **Anti-Fingerprinting JS Shim**: sets `globalPrivacyControl` & `doNotTrack`, disables `sendBeacon` & popup `window.open()`, clamps `deviceMemory` / `hardwareConcurrency`, blocks `getBattery()`, and adds subtle canvas readback noise
- **Cosmetic CSS Hiding**: collapses empty ad boxes and cookie-consent overlays and restores page scrolling
- **URL Tracking Stripper**: removes `utm_*`, `fbclid`, `gclid`, `ttclid`, `mc_eid`, `si`, and more
- **Remote Blocklist Updater**: safely pulls up to 60,000 validated domains over **HTTPS only** (default: OISD Small)

## Security Hardening
No software can ever be guaranteed 100% unhackable, so **Kyros Browser** applies strong real-world defense-in-depth:
- **HTTPS-Only Network Policy** (`res/xml/network_security_config.xml`) — blocks cleartext HTTP globally (loopback allowed only for local tests) and trusts only system CAs
- **Hardened WebView**: `allowFileAccess = false`, `allowContentAccess = false`, `allowFileAccessFromFileURLs = false`, `allowUniversalAccessFromFileURLs = false`, `MIXED_CONTENT_NEVER_ALLOW`, `safeBrowsingEnabled = true`, strict TLS (`onReceivedSslError` cancels by default instead of ignoring errors), blocks `javascript:`, `file:`, `content:`, `intent:`, and `data:` navigations
- **Encrypted Credentials** (`SecureVaultStore.kt`) — encrypts WebDAV username/password with **Android Keystore AES-256-GCM** instead of plaintext `SharedPreferences`
- **Hardened Phone-to-TV QR Bridge** (`PhoneBridgeServer.kt`) — 128-bit `SecureRandom` token with constant-time comparison, private LAN IPv4 check only, auto-expires in 5 minutes, rate limit (20 requests/session), 4 KB body cap, HTML escaping, and strict CSP/`X-Frame-Options: DENY`/`nosniff`/`no-store` headers
- **Release Hardening**: `allowBackup="false"`, `fullBackupContent="false"`, `debuggable="false"`, and R8/ProGuard code shrinking & obfuscation enabled

## Built for 1 GB RAM / 8 GB Storage Android 11 TVs
- **Strictly 1 live WebView** in memory at a time; inactive tabs are saved as tiny JSON snapshots (`TabManager.kt`)
- Graceful `onRenderProcessGone()` OOM recovery & `onTrimMemory()` cache trimming
- Tiny APK footprint (~3.4 MB debug, even smaller release!)
- Smooth D-pad virtual mouse cursor with edge auto-scroll (`CursorOverlayView.kt`) — toggle via `MENU` key or by clicking `✛ On` in the top bar
- Fullscreen HTML5 video support

## Free 500 MB / 1 GB Cloud Vault (`CloudVaultManager.kt`)
- Works offline out of the box (saves `.mht` offline pages + JSON bookmark backups)
- Toggleable **500 MB / 1 GB** quota meter
- HTTPS-only **WebDAV sync** (Nextcloud, Koofr, OwnCloud, pCloud WebDAV, or your own Cloudflare R2 / Backblaze B2 bridge)

## Build, Test & Sideload
```bash
# Run unit & security tests, Android Lint, and build APKs
gradle testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon

# Sideload onto your Android 11 TV over Wi-Fi ADB
adb connect <TV_IP>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## License
Released under the [MIT License](LICENSE) — free forever.
