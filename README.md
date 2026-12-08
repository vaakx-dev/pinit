# Pinit

Self-hosted pin library with a fast web app, account-free browsing, and a lightweight native Android client.

## Features

- **Local library**: Organize saved pins and uploaded images into folders, backed by SQLite in `data/`.
- **Account-free feeds**: Browse Explore and library-based Ideas feeds, search pins, and import Pinterest pins, public boards, or direct image URLs without logging in.
- **Optional Pinterest sync**: Reads your local Firefox Pinterest session when available to sync boards and sections.
- **Low-data API**: ETag/304 responses, Brotli/gzip compression, and cached WebP thumbnails for local uploads.
- **Android app**: Native Kotlin client with offline image caching, pinch-to-zoom viewer, monochrome UI, and Android Share sheet support.

## Quick start

Requires [Bun](https://bun.sh/).

```bash
bun install
bun run start
```

The server builds the web app automatically and listens on port `4321`:

- Local: `http://localhost:4321`
- LAN / Tailscale: printed on startup (for example `http://100.x.y.z:4321`)

On Windows, you can also run `Start pinit.bat` to install dependencies if needed, start the server, and open the browser.

Access is restricted to localhost, private LAN subnets, and Tailscale addresses.

## Android app

The native Android client lives in `android/` (min SDK 24, target SDK 35, JDK 17).

```bash
cd android
./gradlew assembleDebug
```

On Windows, use `.\gradlew.bat assembleDebug`. Install the resulting APK from `android/app/build/outputs/apk/debug/`.

To build a signed release APK, set `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`, then run `./gradlew assembleRelease`.

Once installed:

1. Open **Settings** and enter your Pinit server URL over LAN or Tailscale (for example `http://100.x.y.z:4321`).
2. Share any link or image from another app to **Pinit** using the Android Share sheet to save it directly into a folder.

## Development

```bash
bun run check   # Type-check with tsrs
bun test        # Run server and Pinterest client test suite
bun run start   # Build web bundle and start the server
```
