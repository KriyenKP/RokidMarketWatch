# Market Watch for Rokid glasses

Live market prices and charts on Rokid AR glasses, using the official Exness Trader API. NASDAQ 100 (US100) and Dow Jones 30 (US30) by default; pick up to 8 markets from indices, commodities, forex, crypto and stocks.

**[Download the app](https://github.com/KriyenKP/RokidMarketWatch/releases/latest)** · **[Setup page (sign in)](https://kriyenkp.github.io/market-watch-setup/)**

<p>
  <img src="screenshots/01-nasdaq-5m.png" width="240" alt="NASDAQ 100, 5 minute chart">
  <img src="screenshots/02-gold-5m.png" width="240" alt="Gold, 5 minute chart">
  <img src="screenshots/08-picker-groups.png" width="240" alt="Market picker">
</p>

- Live BUY / SELL from the Exness tick stream (about twice a second), with the real spread.
- Charts for 1m, 5m, 15m, 30m, 1h and 4h.
- Choose your markets on the glasses: Options › Markets.
- Controls built for the temple touchpad: swipe to switch index, tap for options, double tap to close or exit.

## Download

Get the latest app from [Releases](https://github.com/KriyenKP/RokidMarketWatch/releases/latest) ([v1.1 APK](https://github.com/KriyenKP/RokidMarketWatch/releases/download/v1.1/MarketWatch-1.1.apk)) and install it with `adb install -r MarketWatch-1.1.apk`.

## Signing in

Each user needs their own **read-only** Exness Trader API key.

1. On a phone, open the setup page: https://kriyenkp.github.io/market-watch-setup/ (source in `setup-page/`). It runs entirely in the browser and sends nothing anywhere.
2. Enter the key, secret and account number, then tap **Show QR**.
3. Open Market Watch on the glasses and look at the code. The glasses check the key with Exness and store it encrypted on the device.

<p>
  <img src="screenshots/05-login.png" width="240" alt="Glasses login screen">
  <img src="screenshots/06-setup-page-qr.png" width="240" alt="Phone setup page showing a QR code (example values)">
</p>

Fallback without the QR: the login screen also shows a short link to type into a phone on the same Wi-Fi.

## Screenshots

| NASDAQ 100 · 5m | Gold · 5m | EUR/USD · 5m | Bitcoin · 4h |
|---|---|---|---|
| <img src="screenshots/01-nasdaq-5m.png" width="200" alt="NASDAQ 100, 5 minute chart"> | <img src="screenshots/02-gold-5m.png" width="200" alt="Gold, 5 minute chart"> | <img src="screenshots/07-eurusd-5m.png" width="200" alt="EUR/USD, 5 minute chart"> | <img src="screenshots/04-bitcoin-4h.png" width="200" alt="Bitcoin, 4 hour chart"> |

| Options menu | Market picker | Picking commodities |
|---|---|---|
| <img src="screenshots/03-options-menu.png" width="200" alt="Options menu"> | <img src="screenshots/08-picker-groups.png" width="200" alt="Market picker groups"> | <img src="screenshots/09-picker-commodities.png" width="200" alt="Commodities list with Gold chosen"> |

| Glasses login | Phone setup page | Setup QR (example values) |
|---|---|---|
| <img src="screenshots/05-login.png" width="200" alt="Glasses login screen"> | <img src="screenshots/06-setup-page-form.png" width="200" alt="Phone setup page form"> | <img src="screenshots/06-setup-page-qr.png" width="200" alt="Phone setup page showing a QR code"> |

## Building

JDK 17 and the Android SDK are required.

```
./gradlew :app:assembleRelease
```

Optional local files (never commit them):

- `exness.local.properties`: `EXNESS_API_KEY`, `EXNESS_API_SECRET`, `EXNESS_ACCOUNT_ID`, `EXNESS_GATEWAY_HOST`. Debug builds sign in with these automatically. Release builds never include them.
- `keystore.properties` + `release.jks`: release signing (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

Install on the glasses with `adb install app/build/outputs/apk/release/app-release.apk`.

## License

[MIT](LICENSE)
