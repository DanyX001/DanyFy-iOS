# DanyFy for iOS (iPhone & iPad) — Setup & Real-Device Verification Guide

> **License:** GPL-3.0 (see `LICENSE` and `AGENTS.md`). This workspace (`/root/danyfy-ios`) is an isolated copy of DanyFy leaving the live Android repository untouched.

## What Is Included in Phase 1 (Real-Device Verification Build)

1. **Shared Kotlin Multiplatform Core (`DanyFyCore.xcframework`)**
   - `:api` and `:engine` compiled for `iosArm64` + `iosSimulatorArm64` and exported via `:host-ios`.
   - Modular `SpotifyPlaybackBackend` contract so Spotify playback stays completely decoupled from UI and future improvements drop in cleanly.
2. **Official Spotify iOS App Remote SDK (`SpotifyiOS` v5.0.1)**
   - Primary Spotify playback backend (`SpotifyAppRemoteBackend.swift`), supporting **Spotify Free and Premium accounts** within Spotify's official iOS rules (requires the official Spotify app installed on your iPhone/iPad).
   - No DRM workarounds or unsupported streaming methods.
3. **Independent `AVFoundation` Local Audio Engine + Folder-First Local Files**
   - Background audio (`UIBackgroundModes: audio`), Lock Screen / Control Center (`MPNowPlayingInfoCenter` + `MPRemoteCommandCenter`), headphone disconnect pause, and AirPlay/Bluetooth support.
   - Folder-first Local Files browser with **All songs** pinned at the top (matching Android Beta `1.0.376`), reading `Files → On My iPhone → DanyFy` plus any folder linked with the folder picker.

---

## Step 1: Verify Your Spotify Developer Dashboard Settings

Make sure your app at `https://developer.spotify.com/dashboard` has **both** of these saved under **Settings**:

- **Redirect URI:** `danyfy://spotify-login-callback`
- **Bundle ID (iOS):** `com.danyfy.ios`
- **API / SDKs enabled:** **iOS SDK**

Your Client ID is stored locally in the gitignored file `iosApp/Config/Local.xcconfig` (never committed to git).

---

## Step 2: Push to GitHub & Build Your `.ipa` Automatically

1. Create a new GitHub repository (public or private).
2. In your GitHub repo, go to **Settings → Secrets and variables → Actions → New repository secret**:
   - **Name:** `SPOTIFY_IOS_CLIENT_ID`
   - **Secret:** your Spotify Client ID
3. Push `/root/danyfy-ios` from this server:
   ```bash
   cd /root/danyfy-ios
   git remote add origin https://github.com/<your-username>/<your-repo>.git
   git push -u origin main
   ```
4. Open the **Actions** tab → **DanyFy iOS Build (.ipa)** → wait for the `macos-15` job to finish → download the **`DanyFy-iOS-ipa`** artifact (`.ipa`).

---

## Step 3: Sideload onto a Physical iPhone / iPad

> **Note:** `SPTAppRemote` requires the official Spotify iOS app installed on a **physical iPhone/iPad** (it cannot be tested in the iOS Simulator).

Install the downloaded `DanyFy-iOS-*.ipa` using your preferred sideloading tool:
- **SideStore / AltStore** (recommended for free Apple IDs — SideStore refreshes automatically on-device every 7 days)
- **Sideloadly** (Windows/macOS USB or Wi-Fi sideload)
- **TrollStore** (permanent install on supported iOS versions)
- **Xcode / Paid Apple Developer Account** (open `iosApp/DanyFy.xcodeproj` after `xcodegen generate` and select your Team)

---

## Step 4: Phase 1 Real-Device Verification Checklist

Before we begin **Phases 2–4** (full KMP `:api-spotify` + `JavaScriptCore` extensions + Rust DSP XCFramework + full Compose Multiplatform UI parity), test these on your real iPhone:

- [ ] **Spotify Free-Account Auth:** Tap **Connect Spotify** → Spotify app opens & redirects back to DanyFy (`danyfy://spotify-login-callback`) → status turns green (**Connected · Spotify iOS App Remote**).
- [ ] **Live Player State & Controls:** Start a playlist in Spotify (or paste a `spotify:playlist:...` URI in DanyFy) → confirm title, artist, album art, play/pause, shuffle, repeat, and skip behave cleanly and capability badges reflect your account's exact Spotify restrictions.
- [ ] **Local Audio & Lock Screen:** Open the **Local Files** tab → tap **Play 20 s Background & Lock Screen Test Clip** → lock your iPhone → verify audio keeps playing smoothly and Lock Screen play/pause works.
- [ ] **Local Files Folders:** Copy any `.mp3` / `.m4a` / `.flac` files into **Files → On My iPhone → DanyFy** (or tap `+` to link a folder) → verify **All songs** at the top + per-folder browsing and playback.
