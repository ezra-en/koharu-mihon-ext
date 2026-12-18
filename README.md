# Koharu — Mihon extension

A private [Mihon](https://mihon.app) extension that adds one source, **Koharu**. It talks to a
local **Koharu bridge** HTTP server (`koharu-bridge.ts`) which exposes a workspace of original
and translated manga pages. Mihon keeps doing what it is good at — library, covers, reader,
progress, offline downloads and the source settings gear.

This repository is also a self-hosted **Mihon extension store**: install Mihon once, add the
store URL below, and Mihon lists, installs, trusts and updates the extension for you.

| | |
|---|---|
| Store name / badge | Koharu Extensions / `KOHARU` |
| Extension | Koharu (`eu.kanade.tachiyomi.extension.en.koharu`) |
| Current version | 1.6.4 (versionCode 5), extension lib 1.6 (tachiyomix), minSdk 23, targetSdk 36 |
| Icon | Koharu's own app icon (`crates/koharu/icons/icon.png` from the Koharu fork), 48–192 px mipmaps in the APK; store icon URL `https://raw.githubusercontent.com/ezra-en/koharu-mihon-ext/repo/icon/eu.kanade.tachiyomi.extension.en.koharu-1.6.4.png` (versioned filename so Mihon's image cache refreshes each release) |
| Source | `Koharu` — language `en`, id `1484902275639232927` |
| Signing certificate SHA-256 | `1b238b4181ac1efb1cf4ecb8ee07f9dabf6f47ce5f9a314113c4a1afe3f38261` |
| Latest release | <https://github.com/ezra-en/koharu-mihon-ext/releases/latest> |

## Add the repository to Mihon

In Mihon (0.20+, tested against 0.21.3):

1. **More → Settings → Browse → Extension stores → +** (Add extension store).
2. Paste this **Store index URL** and confirm:

   ```
   https://raw.githubusercontent.com/ezra-en/koharu-mihon-ext/repo/index.json
   ```

   On a phone you can also open this link to get the same confirmation dialog:
   `mihon://extension-store?url=https%3A%2F%2Fraw.githubusercontent.com%2Fezra-en%2Fkoharu-mihon-ext%2Frepo%2Findex.json`
3. Mihon now shows a **Koharu Extensions** store. In **Browse → Extensions** the **Koharu**
   extension appears with an **Install/Update** button. Tap it; the APK is downloaded from this
   repository's GitHub Release and installed by Mihon.

Why this URL: Mihon 0.21 fetches the store index URL you enter as-is and decodes it as its
current JSON index format (the TachiyomiX `Index` schema: `name`, `badgeLabel`, `signingKey`,
`contact`, `extensionList.extensions[]`). `index.json` on the `repo` branch is exactly that
document, with an absolute `resources.apkUrl` pointing at the GitHub Release asset. The classic
`.../repo/index.min.json` URL also works — current Mihon reads `repo.json` next to it, follows
`index_v2` to `index.json`, and older clients can still read the legacy array + `apk/` copy.

## Install and trust

- **Through the store (recommended):** installing from the store is enough. The store declares
  the signing certificate (`signingKey`), so Mihon accepts the APK and treats the extension as
  trusted without a prompt. Updates show up in **Browse → Extensions** (and the update badge)
  whenever a newer release is published.
- **Manual APK install:** download `koharu-en-v<version>.apk` from the
  [latest release](https://github.com/ezra-en/koharu-mihon-ext/releases/latest) and open it on
  the phone (`adb install -r koharu-en-v1.6.4.apk` also works). Because it did not come from the
  store, Mihon marks it **untrusted**: open **Browse → Extensions**, tap **Koharu**, tap
  **Trust**. Trust is remembered per `package:versionCode:certificate`, so every new version
  code needs one more tap unless the store is added.
- **Enable the source:** **Browse → Sources → English → Koharu** (enabled by default).
- **Configure it:** open **Browse → Koharu** and tap the **gear icon** in its top bar (or
  **Browse → Extensions → Koharu → source settings**).

The bridge must be running on the PC you point the extension at, reachable from the phone
(LAN address, Cloudflare Access tunnel hostname, or Tailscale address).

## Source settings

| Setting | Default | Meaning |
|---|---|---|
| Server URL | `http://192.168.1.10:8787` | Base URL of the Koharu bridge, e.g. `http://192.168.1.23:8787` on the LAN or `https://koharu.example.com` behind Cloudflare Access. Trailing slashes are ignored. Plain `http://` works on the LAN. |
| Bearer token | empty | Sent as `Authorization: Bearer <token>` on every API, cover and page request. This is the token printed by the bridge at startup. |
| CF-Access-Client-Id | empty | Optional Cloudflare Access service token id; sent as `CF-Access-Client-Id` when not blank. |
| CF-Access-Client-Secret | empty | Optional service token secret; sent as `CF-Access-Client-Secret` when not blank. |
| Pages | Translated | `Translated` or `Original`: which variant the main chapter entries request. Chapter URLs pin their variant; refresh the chapter list after changing this so rows pick up the new URL/title. |
| List originals as separate chapters | off | When on, every chapter also gets an entry for the *other* variant: `<title> [JP]` for originals, `<title> [TL]` for translations. |
| Show untranslated chapters | on | When off, chapters with no translated pages (`translatedPages == 0`) are hidden. |

Settings are stored by Mihon in the per-source preferences file and read fresh on every request,
so changes apply without restarting Mihon.

## How it maps the bridge

- **Library:** `GET {base}/api/v1/library` → `{ "series": [ { id, title, artist?, description?,
  source?, cover, chapters: [...] } ] }`.
  **Popular** lists the library in order, **Latest** sorts series by the newest chapter
  `updatedAt`, **Search** does a case-insensitive substring match on title, artist and author
  (client-side; page 1 returns every match, `hasNextPage = false`).
  Details (`getMangaUpdate`) re-read the library, fill title/artist/author/description/cover
  (`{base}/api/v1/covers/{seriesId}`), `status = ONGOING`, `initialized = true`.
- **Chapters:** each chapter becomes a **main entry** named `<chapter title>` and pinned to its
  variant in the URL (`/chapter/<hex(chapterId)>/translated` or `/original`), chapter number
  from the bridge (or `-1`), scanlator `Koharu`,
  `date_upload` from `updatedAt`. Main entries follow the **Pages** preference when opened and
  fall back to the other variant if the preferred one has no pages. Because the URL holds no
  variant, changing **Pages** keeps main entries' URLs, read state and downloads.
  With **List originals as separate chapters** on, a chapter whose other variant has pages also
  gets an extra entry pinned to that variant: `<title> [JP]` (original pages) or `<title> [TL]`
  (translated pages). Translated entries use the bridge's `translatedTitle` when present
  (from a series' `chapter-titles.json`); original entries keep the original `title`.
  Translated entries also use the bridge's optional `label` (from `chapter-labels.json`)
  as their scanlator label under the chapter name in Mihon, e.g. `Machine-translated`.
  Untranslated chapters are hidden when **Show untranslated chapters** is off.
  Chapters are returned newest-first (descending chapter number, then unnumbered chapters in
  reverse natural title order), which is the order Mihon 0.21 expects from a source.
- **Pages:** `GET {base}/api/v1/chapters/{chapterId}/pages?as=translated|original` → page list;
  each page is a `Page` whose `url`/`imageUrl` is `{base}` + the returned `/api/v1/pages/...`
  path. A variant with zero pages is reported by the bridge as HTTP 404 `no such pages`; only
  main entries then retry the other variant.
- **Auth on everything:** API calls, reader pages, downloads and covers all carry the bearer
  token and Cloudflare Access headers when configured. Covers are fetched by Mihon through the
  source's HTTP client, which has an interceptor that injects the headers for the bridge host on
  every request; `imageRequest(page)` attaches them explicitly for reader pages. Cover URLs
  therefore contain no token. If the browser/WebView "Open in WebView" action is used, it just
  hits a bare bridge path — harmless.
- **Changelog note on timestamps:** `updatedAt` from the bridge is epoch **milliseconds**; values
  that look like epoch seconds are also accepted and scaled.

## Repository layout

| Branch / place | Contents |
|---|---|
| `main` | Extension source (this project), `tools/update-repo.mjs`, tests. |
| `repo` | What Mihon's extension store serves: `index.json` (current store index), `index.min.json` + `repo.json` (legacy index and metadata pointing at `index.json`), `apk/koharu-en-v<version>.apk` (copy used by the legacy index and as a raw fallback), `icon/eu.kanade.tachiyomi.extension.en.koharu.png` (fixed legacy path) and `icon/eu.kanade.tachiyomi.extension.en.koharu-<version>.png` (versioned icon referenced by `index.json`'s `resources.iconUrl`). |
| Releases (`v<version>`) | Signed APK attached as `koharu-en-v<version>.apk`; this is the `resources.apkUrl` that `index.json` points at. Release notes carry the APK SHA-256. |

Secrets are never committed: `keystore/`, `*.jks`, `*.keystore`, `keystore.properties`,
`local.properties`, `dist/` and build output are gitignored. The release keystore and its
passwords are kept offline by the maintainer.

## Build from source

Requirements: JDK 17+ (developed with Temurin 21), Android SDK with platform `android-36` and
build-tools `36.x` (`ANDROID_HOME`, or `local.properties` with `sdk.dir=...`). The Gradle wrapper
uses Gradle 9.8.2, AGP 9.3.1 and the built-in Kotlin 2.4.10. Dependencies (tachiyomix 1.6.0,
okhttp, injekt, kotlinx, rxjava) are `compileOnly` — they come from Mihon at runtime and are not
bundled into the APK.

```powershell
# Windows; use ./gradlew on Linux/macOS
$env:ANDROID_HOME = "C:\Users\<you>\AppData\Local\Android\Sdk"
.\gradlew.bat testDebugUnitTest     # 20 JVM tests for the bridge-contract logic
.\gradlew.bat assembleRelease       # app\build\outputs\apk\release\koharu-en-v1.6.4.apk
```

### Signing release builds

No key or password is stored in the repository. `app/build.gradle.kts` reads these values from
`keystore/keystore.properties` or `local.properties` in the project root (both gitignored), or
from environment variables:

| Property (file) | Environment variable | Value |
|---|---|---|
| `koharu.storeFile` | `KOHARU_STORE_FILE` | Keystore path relative to the project root |
| `koharu.storePassword` | `KOHARU_STORE_PASSWORD` | Keystore password |
| `koharu.keyAlias` | `KOHARU_KEY_ALIAS` | Key alias |
| `koharu.keyPassword` | `KOHARU_KEY_PASSWORD` | Key password |

Without these, `assembleRelease` still builds a valid release APK, just unsigned. **Official
releases must be signed with the existing Koharu release key** (certificate SHA-256
`1b238b4181ac1efb1cf4ecb8ee07f9dabf6f47ce5f9a314113c4a1afe3f38261`): Mihon only installs an APK
from this store when its signing certificate hashes to the store's `signingKey`, and Android only
allows updating an installed package when the new APK is signed with the same key that signed the
old one. `tools/update-repo.mjs` refuses to generate an index for an APK signed with any other
key. If the key is ever lost, users must uninstall the extension (or trust the new APK manually)
and the store needs a new `signingKey`; publishing a *different* package name with its own store
avoids touching the old listing.

## Publishing a new release

1. **Bump the version** in `app/build.gradle.kts`: increase `versionCode` by 1 and update
   `versionName` (it must start with `1.6.` for tachiyomix 1.6). Default release APK file name is
   `koharu-en-v<versionName>.apk` via `output.outputFileName` in the same file.
2. **Build and test** with signing configured (see above):

   ```powershell
   .\gradlew.bat testDebugUnitTest assembleRelease
   ```

   This produces `app\build\outputs\apk\release\koharu-en-v<version>.apk`.
3. **Regenerate the store files and release notes** (needs Node 20+; with `ANDROID_HOME` set the
   script also verifies the APK's package, versionCode, versionName and signing certificate with
   `aapt2`/`apksigner` before writing anything):

   ```powershell
   node tools/update-repo.mjs --apk app/build/outputs/apk/release/koharu-en-v<version>.apk `
     --version <version> --code <versionCode> --tag v<version> `
     --changes "one-line summary for the release notes" --out dist/repo
   ```

   `dist/repo` then holds `index.json`, `index.min.json`, `repo.json`, `apk/koharu-en-v<version>.apk`,
   `icon/eu.kanade.tachiyomi.extension.en.koharu.png` (fixed legacy path, overwritten),
   `icon/eu.kanade.tachiyomi.extension.en.koharu-<version>.png` (referenced by `index.json`'s
   `resources.iconUrl`) and `RELEASE_NOTES.md`. The icon for the store comes from
   `app/src/main/res/mipmap-xxxhdpi/ic_launcher.png` (override with `--icon`); because the
   `iconUrl` filename carries the version, Mihon fetches the new icon instead of a cached one.
4. **Update the `repo` branch** with the contents of `dist/repo` (root of the branch, except
   `RELEASE_NOTES.md`) and push. The index lists only the newest extension build; keeping older
   `apk/koharu-en-v*.apk` / `icon/*-<old>.png` files on the branch is harmless. Existing installs
   keep updating because release assets stay available.
5. **Create the GitHub Release** on the same tag used in step 3, attaching the APK with its
   exact name `koharu-en-v<version>.apk` (this is the URL `index.json` points at):

   ```powershell
   gh release create v<version> --repo ezra-en/koharu-mihon-ext --target main `
     --title "Koharu <version>" --notes-file dist/repo/RELEASE_NOTES.md `
     dist/repo/apk/koharu-en-v<version>.apk
   ```

   Create the release **before or right after** pushing `repo`; until the asset exists the
   store's install/update button would hit a 404.
6. **Verify like Mihon does:**
   - `curl -sL https://raw.githubusercontent.com/ezra-en/koharu-mihon-ext/repo/index.json` starts
     with `{` and lists the new `versionCode`, `versionName`, `resources.apkUrl`, `signingKey`;
   - the `apkUrl` downloads without auth and its SHA-256 equals the local APK and the hash in the
     release notes (`Get-FileHash -Algorithm SHA256` / `sha256sum`);
   - `apksigner verify --print-certs` reports certificate SHA-256 `1b238b41…f38261`, and
     `aapt2 dump badging` reports `eu.kanade.tachiyomi.extension.en.koharu` with the new
     versionCode/versionName;
   - the `iconUrl` returns HTTP 200 PNG of the Koharu icon and its filename changed from the
     previous release (cache busting).
   - On the phone: Mihon → **Browse → Extensions** shows the update; optionally refresh the
     store from **Settings → Browse → Extension stores**.

`tools/update-repo.mjs` also emits the legacy `index.min.json`/`repo.json` pair, so the classic
`.../repo/index.min.json` URL keeps working for older clients; current Mihon follows
`repo.json` → `index_v2` → `index.json`.

## Notes on the Mihon API

- **Chapter order is newest-first.** Mihon 0.21 assigns `sourceOrder = 0` to the first chapter a
  source returns, shows the default "source order, descending" list in ascending `sourceOrder`,
  and sorts the reader with `sortDescending = false` (reversed). Its sync code and chapter
  recognition both say sources must return chapters "from most to least recent". Returning
  oldest-first would put chapter 01 at the top and open the newest chapter first.
- `SChapter` has no `date_fetch` field in tachiyomix 1.6; Mihon computes fetch dates itself.
  `SManga.memo`/`SChapter.memo` are left at their defaults.
- The bridge's v0 chapters have no author field, so `artist` is used for author too.
- With **Pages = Translated**, **List originals** on and a chapter that is still untranslated,
  the main entry falls back to original pages and the `[JP]` entry shows the same raw pages —
  hide untranslated chapters if you do not want the duplicate. Hidden or removed chapter URLs
  are deleted from that manga's chapter list by Mihon's next sync.
- `showUntranslated = false` hides every chapter with `translatedPages == 0`, even when
  **Pages = Original**.
- Extension metadata in `AndroidManifest.xml`: `tachiyomi.extension` feature,
  `tachiyomix.name = Koharu`, `tachiyomi.extension.class = .Koharu`, `tachiyomi.extension.nsfw = 0`,
  `tachiyomix.contentWarning = 0` (SAFE), `tachiyomix.extensionLib = 1.6`; `versionName` starts
  with `1.6.` as a fallback for older loaders.
- `tools/update-repo.mjs` writes the source id as a raw 64-bit JSON integer
  (`1484902275639232927`, from `HttpSource.generateId("Koharu", "en", 1)`) so JavaScript's
  number precision cannot round it, and recomputes it from the MD5 on every run.
