# Changelog

All notable changes to Market Watch are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- Setup page shows screenshots of the app.

## [1.1] - 2026-12-10

### Added
- Choose your own markets: Options › Markets lists every Exness instrument on your account, grouped into indices, commodities, forex, crypto and stocks. Pick up to 8; swipe between them on the main screen.

  <img src="screenshots/03-options-menu.png" width="180" alt="Options menu with the Markets row"> <img src="screenshots/08-picker-groups.png" width="180" alt="Market picker groups"> <img src="screenshots/09-picker-commodities.png" width="180" alt="Commodities list with Gold chosen">
- Prices show each market's own decimals (e.g. 5 for EUR/USD, 3 for gold).
- Setup page links to this repository.

### Fixed
- Charts for low-priced markets such as forex no longer squash into a thin band.

## [1.0] - 2026-12-10

First release for Rokid glasses (Android 12).

### Added
- Live NASDAQ 100 (US100) and Dow Jones 30 (US30) buy and sell prices from the Exness Trader API tick stream, updated about twice a second, with the real spread.
- Charts for 1m, 5m, 15m, 30m, 1h and 4h, with buy/sell levels, high/low, and the previous close on intraday charts.
- Touchpad controls: swipe to switch index, tap to open options, double tap to close or exit. One swipe counts once.
- Options menu: timeframe, screen height, position, and log out.
- Camera QR login: scan a code made on the [setup page](https://kriyenkp.github.io/market-watch-setup/). Keys are checked with Exness and stored encrypted on the glasses.
- Fallback login: a short link to type into a phone on the same Wi-Fi.
- Last charts are shown instantly at launch while fresh data loads.

[Unreleased]: https://github.com/KriyenKP/RokidMarketWatch/compare/v1.1...HEAD
[1.1]: https://github.com/KriyenKP/RokidMarketWatch/compare/v1.0...v1.1
[1.0]: https://github.com/KriyenKP/RokidMarketWatch/releases/tag/v1.0
