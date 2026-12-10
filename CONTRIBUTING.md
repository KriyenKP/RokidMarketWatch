# Contributing

Thanks for helping improve Market Watch. Bug reports, ideas and pull requests are welcome.

## Reporting a bug or idea

Open an [issue](https://github.com/KriyenKP/RokidMarketWatch/issues). For bugs, include:

- The glasses model and app version.
- What you did, what you expected, and what happened.
- Relevant logs if you can get them: `adb logcat -s MarketWatch TickStream QrScanner SetupServer`.

**Never post your Exness API key, secret or account number**, in issues, logs, screenshots or pull requests. If one leaks, delete it in the Exness Personal Area and create a new one.

## Development setup

1. Install JDK 17 and the Android SDK.
2. Optional: create `exness.local.properties` in the project root with your own **read-only** demo key, so debug builds sign in automatically:
   ```
   EXNESS_API_KEY=...
   EXNESS_API_SECRET=...
   EXNESS_ACCOUNT_ID=...
   EXNESS_GATEWAY_HOST=api.exness.com
   ```
   This file is gitignored. Release builds never include it.
3. Build and install on the glasses:
   ```
   ./gradlew :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## Guidelines

- Keep it simple and dependency-light. The app uses plain Android views and Kotlin; please discuss before adding a library.
- Test on real glasses when you change input handling. The temple touchpad sends a burst of keys per gesture (see the notes in `MainActivity.dispatchKeyEvent`), and long press is reserved for the system voice assistant.
- The display is small and see-through: black is transparent, so favour bright text on black and keep the chart the priority. New screens should follow the market picker's style: one highlighted row, a position counter, and a one-line gesture hint at the bottom.

  <img src="screenshots/03-options-menu.png" width="180" alt="Options menu with the Markets row"> <img src="screenshots/08-picker-groups.png" width="180" alt="Market picker groups"> <img src="screenshots/09-picker-commodities.png" width="180" alt="Commodities list with Gold chosen">
- Respect the Exness API limits (2 candle requests per second, 15 requests per second overall).
- Changes to `setup-page/index.html` must keep it self-contained: no external scripts, and no network requests other than its own images from the same site. Credentials must only ever leave the phone through the QR code.
- Add a line under **Unreleased** in [CHANGELOG.md](CHANGELOG.md) for user-visible changes.

## Pull requests

1. Fork the repo and create a branch from `main`.
2. Make your change with a clear commit message.
3. Check that `./gradlew :app:assembleDebug` builds and the app works on the glasses.
4. Open a pull request describing what changed and how you tested it.

By contributing, you agree that your contributions are licensed under the [MIT License](LICENSE).
