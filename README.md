<p align="center">
  <img src="logo/ValoStax.png" width="120" alt="ValoStax logo">
</p>

<h1 align="center">ValoStax</h1>

<p align="center">
  An unofficial Valorant companion for Android.<br>
  Your store, night market, bundles and loadout in one place, without opening the game.
</p>

<p align="center">
  <a href="https://github.com/sapph1rer/ValoStax/releases/latest"><img src="https://img.shields.io/github/v/release/sapph1rer/ValoStax?style=flat-square&color=ff5757" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-ff5757?style=flat-square" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/core-Rust-555?style=flat-square" alt="Rust core">
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-555?style=flat-square" alt="Jetpack Compose">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/sapph1rer/ValoStax?style=flat-square" alt="MIT license"></a>
</p>

---

<p align="center">
  <img src="docs/screenshots/store.jpg" width="24%" alt="Daily store">
  <img src="docs/screenshots/bundle.jpg" width="24%" alt="Bundle">
  <img src="docs/screenshots/loadout.jpg" width="24%" alt="Loadout editor">
  <img src="docs/screenshots/profile.jpg" width="24%" alt="Profile">
</p>
<p align="center">
  <img src="docs/screenshots/search.jpg" width="24%" alt="Skin search">
  <img src="docs/screenshots/calendar.jpg" width="24%" alt="Shop calendar">
</p>

## Contents

- [Features](#features)
- [Download](#download)
- [How it works](#how-it-works)
- [Security and privacy](#security-and-privacy)
- [Permissions](#permissions)
- [Building from source](#building-from-source)
- [Project layout](#project-layout)
- [Known limitations](#known-limitations)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [License](#license)
- [Legal](#legal)

## Features

### Store

- **Daily store** with a live countdown to the next reset. Each item is shown on a card in its rarity colour (Select, Deluxe, Premium, Exclusive, Ultra).
- **Bundles** with the bundle price, the full price of the items and the time left. You can open every item inside a bundle, including knives, buddies, sprays and cards.
- **Night market** cards start face down in their rarity colour. Tap a card to reveal it. The reveal scales with rarity: a charge-up shake, a flash, light rays, a shockwave and sparks. Exclusive and Ultra cards keep a glowing rim afterwards. "Reveal all" opens the rest.

### Skin details

- Preview video for every level and chroma that has one.
- Every upgrade level and what it unlocks (VFX, animation, finisher, sound).
- Chroma swatches and renders.
- The Radianite Points needed to max a skin, compared with your current RP balance.
- A badge on skins you already own.

### Loadout editor

The editor reads and writes your real in-game loadout:

- Player card and title, with search.
- Gun and knife skins, levels and chromas, limited to what you own.
- Gun buddies. If you pick a buddy that is already on another gun, it moves for you. An expanded view shows every buddy you own in a grid, with search.
- All four spray and flex slots.
- An in-game preview banner with your card, title and the agent you played in your last match.

### Collection

- **Search** across every skin in the game (about 1,400), filtered by owned, not owned, in shop rotation and not in rotation.
- **Favourites**: heart any skin to add it to your wishlist.
- **Calendar**: the app records your daily store each day you open it, so you can look back at what was in your shop on any past day.

### Notifications

Each type has its own Android notification channel, so you can set its sound and priority separately.

| Alert | What it tells you |
|---|---|
| Daily store | The highlight of the day (rarest, then most expensive), every item with its price and tier, and the total. Wishlist items are marked. |
| Wishlist | A skin you hearted is in your daily store or night market, with its price or discount and a large preview image. |
| Night market | The night market is open. With "Highlight Premium and up" on, it names the best items and their discounts. With it off, the cards stay a surprise. |

Tapping an alert opens the matching store page. Checks run in the background about every three hours through JobScheduler, and continue after a reboot.

### Profile and settings

- Riot ID, region, account level, competitive rank and RR.
- VP, Radianite and Kingdom Credits balances.
- **Recent matches**: the last 10 games with map, agent, score, K/D/A and RR change, plus a chart of RR over the last 20 ranked games. Tap a match for the full scoreboard: both teams with names, ranks, ACS, K/D/A, ADR and headshot %, and who won each round.
- **Collection**: skins owned out of every skin in the game, an estimated VP value at standard tier prices, and a breakdown by tier.
- **Language**: system default, English, Español, Русский, ไทย.
- **Mobile data**: an option to block video previews on mobile data. Cached videos still play.
- **Updates**: on every launch the app checks GitHub Releases. When a newer version is out, it shows the release notes and a download link. The link must point to this repository.
- **Storage**: image and video cache sizes, each with a clear button. The video cache is capped at 150 MB.

## Download

Get the APK from the [latest release](https://github.com/sapph1rer/ValoStax/releases/latest) and install it. Android may ask you to allow installs from your browser or file manager first.

- Android 8.0 (API 26) or newer
- 64-bit ARM (almost every phone) or x86_64 (emulators and some Chromebooks)

Each release is signed with the same ValoStax key, so updates install over the previous version and keep your data.

## How it works

```
+----------------------------- Android app (Kotlin) -----------------------------+
|                                                                                 |
|  Login (WebView)  ->  Jetpack Compose UI  ->  AppState / Remote<T> (coroutines) |
|        |                                            |                           |
|        | access + id token                          | JNI, JSON strings         |
|        v                                            v                           |
|  +--------------------------- libvalostax.so (Rust) ------------------------+   |
|  |  session  ->  entitlements, PAS, shard   ->  store / loadout / inventory |   |
|  |  catalog (valorant-api.com, cached once per run)   reqwest + rustls      |   |
|  +--------------------------------------------------------------------------+   |
+---------------------------------------------------------------------------------+
           |                                              |
           v                                              v
   auth.riotgames.com,                              valorant-api.com
   pd.<shard>.a.pvp.net                             (names, images, videos)
```

**Sign-in.** ValoStax shows Riot's own login page in a WebView. You type your password into Riot's page, never into the app. When Riot redirects back to `playvalorant.com`, the app reads the access token and ID token from the URL fragment and hands them to the core. The app never sees or stores your password.

**The core.** All networking and data shaping happens in a Rust library (`core/`) built for Android with the NDK. It:

- exchanges the tokens for an entitlements token;
- reads your shard and region;
- calls Riot's player-data endpoints: storefront, wallet, entitlements, player loadout, MMR and match history;
- joins the results with the public catalog from valorant-api.com, so the UI gets names, prices, images and videos in one JSON response.

Every call returns either data or `{"error": ...}`. Expired sessions are flagged. The app then renews the session from the saved Riot cookie and retries once, so you only see the login page when that cookie is gone too. It does the same at startup, without loading the Riot page.

**Loadout writes.** To change a loadout, the core reads the current one, applies one change, and writes it back with a PUT to `personalization/v{2,3}/players/{puuid}/playerloadout`. It uses whichever version your account answers. It never builds a loadout from scratch, so anything the app does not understand is passed back untouched.

**Background checks.** For notifications, the job signs in again with the Riot session cookie kept by the WebView ("Stay signed in"). It reads the store and posts only what changed since the last alert.

**Caching.** Images are cached on disk and decoded at screen size, at most 720 px on the long side. An in-memory LRU is sized by bytes. Videos stream through ExoPlayer and start after about half a second of footage, while a `SimpleCache` keeps up to 150 MB on disk and drops the least recently watched first.

## Security and privacy

ValoStax talks only to Riot and valorant-api.com. It has no server of its own, no analytics, no ads and no tracking.

| Area | What the app does |
|---|---|
| Password | Typed into Riot's own login page. The app never reads it. |
| Tokens | Held in memory inside the Rust core only, never written to disk. Cleared on logout. |
| Login screen | Screenshots, screen recording and the recents thumbnail are blocked while it is open. Taps through another app's overlay are ignored, which stops tapjacking. |
| WebView | https only. No file or content access, no mixed content, Safe Browsing on. `intent://`, `file:` and other schemes are refused. |
| Token capture | Tokens are accepted only from an https redirect to exactly `playvalorant.com`. |
| Network | Cleartext traffic is disabled. Only the system's certificate authorities are trusted, so a user-installed certificate cannot intercept Riot traffic. The Rust HTTP clients are https-only as well. |
| Media downloads | https only, from an allowlist (`valorant-api.com`, `riotcdn.net`, `riotgames.com`), with timeouts and an 80 MB limit per file. |
| Backups | Android cloud backup and device transfer are off. The WebView keeps a Riot session cookie that can sign in again, so it must never leave the phone. |
| Logout | Clears the in-memory session, cookies, web storage and the WebView cache. It also stops background checks and removes posted alerts. |
| Deep links | Notification extras are validated before use. |
| Release build | R8 minified and obfuscated, not debuggable, and signed with a dedicated release key. |

Found a security problem? Please open a private [security advisory](https://github.com/sapph1rer/ValoStax/security/advisories/new) instead of a public issue.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET` | Talk to Riot and valorant-api.com, and check GitHub for a newer release. |
| `ACCESS_NETWORK_STATE` | Tell Wi-Fi from mobile data (for the video setting) and schedule background checks for when a network is available. |
| `POST_NOTIFICATIONS` | Shop alerts. Asked for only when you turn an alert on. |
| `RECEIVE_BOOT_COMPLETED` | Keep the background check scheduled after a reboot. |

## Building from source

### Requirements

| Tool | Version |
|---|---|
| JDK | 17 or newer (the JBR bundled with Android Studio works) |
| Android SDK | Platform 37 |
| Android NDK | 27.3.13750724 |
| Rust | stable, edition 2024, with the Android targets below |

```sh
rustup target add aarch64-linux-android x86_64-linux-android
```

The NDK can be installed from Android Studio (SDK Manager, SDK Tools, NDK Side by side), or from the command line:

```sh
sdkmanager "ndk;27.3.13750724"
```

### Build

```sh
git clone https://github.com/sapph1rer/ValoStax.git
cd ValoStax
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

Gradle builds the Rust core first. The `buildRust` task runs `cargo build --release` for each ABI with the NDK's clang as the linker, then copies `libvalostax.so` into `app/src/main/jniLibs/`. You don't need to run cargo yourself. The libraries are linked with 16 KB page alignment, as Android 15+ devices require.

If the build fails with `cargo build failed for aarch64-linux-android`, run `cargo check` inside `core/` to see the real compiler error.

### Tests

```sh
cd core
cargo test
```

The core tests run without the network and cover the pure functions:

- shaping the daily store, night market and bundles;
- the standard RP estimate;
- tolerating unknown items;
- listing the inventory;
- loadout edits, including moving a buddy between guns.

### Release builds

Release builds are minified with R8. To sign with your own key, create `keystore/keystore.properties`:

```properties
storeFile=../keystore/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `./gradlew assembleRelease`. Without this file, release builds fall back to the debug key. The `keystore/` folder is git-ignored. Keep a backup of it: without the same key you cannot ship an update over an installed copy.

## Project layout

```
ValoStax/
|-- core/                      Rust library, everything that talks to Riot
|   |-- Cargo.toml
|   `-- src/lib.rs             session, store, loadout, inventory, JNI exports, tests
|-- app/
|   |-- build.gradle.kts       Android build + the buildRust task
|   |-- proguard-rules.pro     keeps the JNI entry points
|   `-- src/main/
|       |-- java/app/valostax/
|       |   |-- MainActivity.kt    app entry, login / loading / home switch
|       |   |-- Login.kt           Riot login WebView, logout
|       |   |-- Core.kt            JNI bindings, models, JSON parsing, app state
|       |   |-- Home.kt            tab scaffold, shared UI pieces
|       |   |-- Store.kt           daily store, bundles, night market and its effects
|       |   |-- Detail.kt          skin detail page and video player
|       |   |-- Collection.kt      favourites, search, calendar
|       |   |-- Loadout.kt         loadout editor
|       |   |-- Settings.kt        profile tab and app settings
|       |   |-- Stats.kt           recent matches, RR chart, scoreboard, collection overview
|       |   |-- System.kt          language, session renewal, update check, caches, notifications, background job
|       |   `-- NetImage.kt        cached, downsampled image loading
|       `-- res/                   strings (en, th, es, ru), icons, security configs
|-- docs/screenshots/
`-- logo/
```

## Known limitations

- **Mouse and crosshair** pages show "Coming soon". Riot's player-preferences service rejects the token that web login provides (HTTP 403), so the app cannot read those settings yet.
- **Item names** come from valorant-api.com in English, whatever language the app uses. The app's own interface is translated.
- **Loadout changes** take effect right away on your account. Other players may only see them from your next match.
- **Background alerts** need "Stay signed in" ticked at login. When Riot ends that session, alerts stop until you log in again.
- **Calendar** history only covers days when the app was opened or a background check ran.

## Roadmap

- Mouse sensitivity and crosshair profiles, once a working way to read them is found
- Store history across multiple accounts
- Home screen widget for the daily store

## Contributing

Issues and pull requests are welcome.

- Run `cargo test` in `core/` before sending changes to the Rust side.
- Keep network and parsing logic in the core. The Kotlin side only displays what the core returns.
- New UI text goes into `res/values*/strings.xml` in all four languages. If you can't translate a string, add it in English and say so in the PR.

## License

ValoStax is open source under the [MIT License](LICENSE).

## Legal

ValoStax isn't endorsed by Riot Games and doesn't reflect the views or opinions of Riot Games or anyone officially involved in producing or managing Riot Games properties. Riot Games and all associated properties are trademarks or registered trademarks of Riot Games, Inc.

Item names, images and videos belong to Riot Games and are loaded at runtime from valorant-api.com and Riot's CDN. None of them are bundled with this app.
