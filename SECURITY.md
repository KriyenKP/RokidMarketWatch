# Security Policy

## Supported versions

Only the latest release gets security fixes.

| Version | Supported |
|---------|-----------|
| 1.1 (latest) | Yes |
| 1.0 | No |

## Reporting a vulnerability

Please report security issues **privately**: on the repo's **Security** tab, click **[Report a vulnerability](https://github.com/KriyenKP/RokidMarketWatch/security/advisories/new)**. Don't open a public issue for security problems.

Include what you found, how to reproduce it, and the impact you expect. Reports are reviewed as soon as possible. Fixes are released as a new version and noted in the [CHANGELOG](CHANGELOG.md).

**Never include real API keys, secrets or account numbers in a report.** Use made-up values.

## How credentials are handled

Market Watch uses each user's own Exness Trader API key. The design aims to keep that key on the user's own devices:

- **Use a read-only key.** The app only reads prices, so it never needs trading permission. If a key may have leaked, delete it in the Exness Personal Area and create a new one.
- **Setup page** ([source](setup-page/index.html)): runs entirely in the phone's browser. A Content-Security-Policy blocks all network requests except loading its own screenshots from the same site (no data can be sent), nothing is stored, and the key, secret and account number only leave the phone through the QR code shown on screen. The page clears them when hidden or closed.
- **On the glasses:** the credentials are encrypted with an AES key held in the Android Keystore and kept in app-private storage. Requests are signed on the glasses (Ed25519) and sent only to the official Exness API over HTTPS.
- **Wi-Fi fallback login:** the glasses serve a one-time setup page on the local network, reachable only with a random 6-digit code. It shuts down after a successful login or 20 wrong attempts. It uses plain HTTP on the local network, so prefer the QR login on networks you don't trust.
- **Release builds** contain no API keys. Debug builds can embed a developer's own key from a gitignored local file, so never share a debug APK.
- **Market picker** (Options › Markets): uses the same read-only key to fetch the list of instruments on your account. Your chosen markets are stored on the glasses only.

  <img src="screenshots/03-options-menu.png" width="180" alt="Options menu with the Markets row"> <img src="screenshots/08-picker-groups.png" width="180" alt="Market picker groups"> <img src="screenshots/09-picker-commodities.png" width="180" alt="Commodities list with Gold chosen">

## Out of scope

- The security of Exness accounts, the Exness API, or the Rokid operating system.
- Attacks that need physical access to unlocked glasses, or a compromised phone.
