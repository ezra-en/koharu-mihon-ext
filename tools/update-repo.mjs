#!/usr/bin/env node
// Regenerates the files served from the `repo` branch of ezra-en/koharu-mihon-ext — the Mihon
// "extension store" index plus the legacy index/APK/icon copies — and the GitHub Release notes.
//
// Usage:
//   node tools/update-repo.mjs --apk <path> --version 1.6.1 --code 2 --tag v1.6.1
//       [--changes "one-line summary"] [--out dist/repo] [--icon <png>]
//
// Output (default dist/repo; publish by copying its contents to the root of the `repo` branch):
//   index.json        modern Mihon 0.20+/0.21+ store index (the URL users paste into Mihon)
//   index.min.json    legacy array index for older clients; also the entry point of the legacy
//                     repo.json -> index_v2 chain
//   repo.json         legacy repo metadata (index_v2 pointer + signing-key fingerprint)
//   apk/<name>.apk    copy of the APK at the URL the legacy index refers to
//   icon/<pkg>.png    extension icon at the fixed legacy URL (<base>/icon/<pkg>.png)
//   icon/<pkg>-<version>.png  versioned copy used as the store iconUrl, so Mihon's image cache
//                     is busted whenever the icon (or anything else) changes with a new version
//   RELEASE_NOTES.md  notes for `gh release create --notes-file`
//
// When ANDROID_HOME (or ANDROID_SDK_ROOT) is set, the APK is checked with apksigner/aapt2 before
// anything is written: it must be signed with the Koharu release key and carry exactly the
// package, versionName and versionCode passed on the command line. Pass --skip-apk-checks to
// disable that (not recommended).

import { execFileSync, spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");

// --- repository identity (keep in sync with the published repo) --------------------------------
const OWNER = "ezra-en";
const REPO = "koharu-mihon-ext";
const REPO_BRANCH = "repo";
const WEBSITE = `https://github.com/${OWNER}/${REPO}`;
const RAW_BASE = `https://raw.githubusercontent.com/${OWNER}/${REPO}/${REPO_BRANCH}`;

const PKG = "eu.kanade.tachiyomi.extension.en.koharu";
const STORE_NAME = "Koharu Extensions";
const STORE_BADGE = "KOHARU";
const EXTENSION_NAME = "Koharu";
const EXTENSION_LIB = "1.6"; // tachiyomix major.minor; versionName must start with "1.6."
const MIN_SDK = 23;
const TARGET_SDK = 36;

const SOURCE_NAME = "Koharu";
const SOURCE_LANG = "en";
const SOURCE_VERSION_ID = 1;
// HttpSource.generateId("Koharu", "en", 1): first 8 bytes of MD5("koharu/en/1"), big-endian,
// sign bit cleared. Kept as a string so JavaScript's 53-bit numbers cannot round it; it is
// written into the JSON as a raw (unquoted) integer and checked against the MD5 in main().
const SOURCE_ID = "1484902275639232927";

// SHA-256 of the DER-encoded signing certificate of the Koharu release key. Mihon only installs
// an APK (and trusts it without prompting) when its certificate hashes to the store's signingKey.
const SIGNING_KEY = "1b238b4181ac1efb1cf4ecb8ee07f9dabf6f47ce5f9a314113c4a1afe3f38261";

function parseArgs(argv) {
  const args = { out: join(ROOT, "dist", "repo"), icon: join(ROOT, "app", "src", "main", "res", "mipmap-xxxhdpi", "ic_launcher.png"), checks: true };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => {
      if (i + 1 >= argv.length) fail(`missing value for ${a}`);
      return argv[++i];
    };
    if (a === "--apk") args.apk = next();
    else if (a === "--version") args.version = next();
    else if (a === "--code") args.code = Number(next());
    else if (a === "--tag") args.tag = next();
    else if (a === "--out") args.out = resolve(next());
    else if (a === "--icon") args.icon = resolve(next());
    else if (a === "--changes") args.changes = next();
    else if (a === "--skip-apk-checks") args.checks = false;
    else if (a === "-h" || a === "--help") usage(0);
    else fail(`unknown argument: ${a}`);
  }
  if (!args.apk || !args.version || !Number.isInteger(args.code) || args.code < 1 || !args.tag) usage(1);
  args.apk = resolve(args.apk);
  return args;
}

function usage(code) {
  console.log("usage: node tools/update-repo.mjs --apk <apk> --version <x.y.z> --code <versionCode> --tag <release tag> [--changes <text>] [--out <dir>] [--icon <png>] [--skip-apk-checks]");
  process.exit(code);
}

function fail(message) {
  console.error(`update-repo: ${message}`);
  process.exit(1);
}

function sha256File(file) {
  return createHash("sha256").update(readFileSync(file)).digest("hex");
}

// --- optional apksigner/aapt2 checks ------------------------------------------------------------

function findBuildTool(name) {
  const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
  if (!sdk) return null;
  const base = join(sdk, "build-tools");
  if (!existsSync(base)) return null;
  const dirs = readdirSync(base).filter((d) => !/-(rc|alpha|beta|preview)/i.test(d)).sort().reverse();
  for (const dir of dirs) {
    for (const candidate of [name, `${name}.exe`, `${name}.bat`]) {
      const full = join(base, dir, candidate);
      if (existsSync(full)) return full;
    }
  }
  return null;
}

function runTool(tool, args) {
  try {
    // On Windows the SDK ships apksigner as a .bat wrapper, which Node cannot spawn directly.
    if (process.platform === "win32" && /\.(bat|cmd)$/i.test(tool)) {
      const quote = (s) => (/[\s"&|<>^()]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s);
      const res = spawnSync([tool, ...args].map(quote).join(" "), {
        shell: true,
        encoding: "utf8",
        stdio: ["ignore", "pipe", "pipe"],
      });
      return `${res.stdout ?? ""}${res.stderr ?? ""}`;
    }
    return execFileSync(tool, args, { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
  } catch (e) {
    return `${e.stdout ?? ""}${e.stderr ?? ""}`;
  }
}

function checkApk(args, apkSha256) {
  if (!args.checks) {
    console.warn("update-repo: WARNING: APK checks skipped (--skip-apk-checks)");
    return;
  }
  const apksigner = findBuildTool("apksigner");
  const aapt2 = findBuildTool("aapt2");
  if (!apksigner || !aapt2) {
    console.warn("update-repo: WARNING: apksigner/aapt2 not found (set ANDROID_HOME); APK metadata and signer NOT verified");
    return;
  }

  const certs = runTool(apksigner, ["verify", "--print-certs", args.apk]);
  const certMatch = /certificate SHA-256 digest:\s*([0-9a-f]{64})/i.exec(certs);
  if (!certMatch) fail(`apksigner could not read a signing certificate from ${args.apk}:\n${certs.trim()}`);
  if (certMatch[1].toLowerCase() !== SIGNING_KEY) {
    fail(
      `APK is signed with certificate ${certMatch[1].toLowerCase()}, but this store's signingKey is ${SIGNING_KEY}.\n` +
        "Mihon would refuse to install it (\"Extension isn't signed with the key of ...\"). " +
        "Rebuild with the Koharu release keystore (see README) or, for a new key, update SIGNING_KEY and publish a new store.",
    );
  }

  const badging = runTool(aapt2, ["dump", "badging", args.apk]);
  const pkg = /package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'/.exec(badging);
  if (!pkg) fail(`aapt2 could not read the package line from ${args.apk}:\n${badging.trim()}`);
  if (pkg[1] !== PKG) fail(`APK package is ${pkg[1]}, expected ${PKG}`);
  if (Number(pkg[2]) !== args.code) fail(`APK versionCode is ${pkg[2]}, but --code is ${args.code}`);
  if (pkg[3] !== args.version) fail(`APK versionName is ${pkg[3]}, but --version is ${args.version}`);
  if (!pkg[3].startsWith(`${EXTENSION_LIB}.`)) {
    fail(`versionName ${pkg[3]} must start with "${EXTENSION_LIB}." (the extensionLib major.minor)`);
  }
  if (!badging.includes("name='tachiyomi.extension'")) fail("APK does not declare the tachiyomi.extension feature");
  console.log(`update-repo: APK checks passed (package ${pkg[1]}, versionCode ${pkg[2]}, versionName ${pkg[3]}, signer ${certMatch[1].toLowerCase().slice(0, 16)}..., ${apkSha256.slice(0, 16)}...)`);
}

// --- main --------------------------------------------------------------------------------------

// 64-bit ids do not survive a trip through a JS Number (1484902275639232927 -> ...233000), so
// they are written as a unique placeholder and swapped for the raw JSON integer afterwards.
const SOURCE_ID_TOKEN = "@@SOURCE_ID@@";

function stringifyWithSourceId(value, space) {
  const text = JSON.stringify(value, null, space);
  const quotedToken = JSON.stringify(SOURCE_ID_TOKEN);
  if (!text.includes(quotedToken)) fail("internal error: SOURCE_ID placeholder missing");
  return text.replaceAll(quotedToken, SOURCE_ID);
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (!existsSync(args.apk)) fail(`APK not found: ${args.apk}`);

  // Recompute HttpSource.generateId(name, lang, versionId) and make sure SOURCE_ID is right.
  const md5 = createHash("md5").update(`${SOURCE_NAME.toLowerCase()}/${SOURCE_LANG}/${SOURCE_VERSION_ID}`).digest("hex");
  const expectedId = (BigInt(`0x${md5.slice(0, 16)}`) & 0x7fffffffffffffffn).toString();
  if (expectedId !== SOURCE_ID) fail(`SOURCE_ID ${SOURCE_ID} does not match generateId() = ${expectedId}`);
  if (!existsSync(args.icon)) fail(`icon not found: ${args.icon}`);
  if (!args.version.startsWith(`${EXTENSION_LIB}.`)) {
    fail(`--version ${args.version} must start with "${EXTENSION_LIB}." (extensionLib ${EXTENSION_LIB})`);
  }

  const apkName = `koharu-en-v${args.version}.apk`;
  const apkSha256 = sha256File(args.apk);
  checkApk(args, apkSha256);

  const out = args.out;
  mkdirSync(join(out, "apk"), { recursive: true });
  mkdirSync(join(out, "icon"), { recursive: true });
  copyFileSync(args.apk, join(out, "apk", apkName));
  // Fixed filename for the legacy icon convention (<base>/icon/<pkg>.png, which has no field in
  // the legacy index) ...
  copyFileSync(args.icon, join(out, "icon", `${PKG}.png`));
  // ... and a versioned filename for the modern store index, so Mihon's image cache is busted
  // on every release instead of keeping a previously cached icon.
  const versionedIconName = `${PKG}-${args.version}.png`;
  copyFileSync(args.icon, join(out, "icon", versionedIconName));

  const apkUrl = `https://github.com/${OWNER}/${REPO}/releases/download/${args.tag}/${apkName}`;
  const iconUrl = `${RAW_BASE}/icon/${versionedIconName}`;

  // 1) Current Mihon (0.20+, tachiyomix) store index: NetworkExtensionStore in Mihon's
  //    ExtensionStoreService — {"name","badgeLabel","signingKey","contact","extensionList"}.
  //    Field names and enum spelling follow the TachiyomiX index schema (index.proto); numbers
  //    are plain JSON numbers and nulls are explicit, so any JSON decoder (including Mihon's
  //    kotlinx-serialization with ignoreUnknownKeys + explicitNulls=false) reads it.
  const index = {
    name: STORE_NAME,
    badgeLabel: STORE_BADGE,
    signingKey: SIGNING_KEY,
    contact: {
      website: WEBSITE,
      discord: null,
    },
    extensionList: {
      extensions: [
        {
          name: EXTENSION_NAME,
          packageName: PKG,
          resources: {
            apkUrl,
            iconUrl,
          },
          extensionLib: EXTENSION_LIB,
          versionCode: args.code,
          versionName: args.version,
          contentWarning: "CONTENT_WARNING_SAFE",
          sources: [
            {
              id: SOURCE_ID_TOKEN,
              name: SOURCE_NAME,
              language: SOURCE_LANG,
              homeUrl: WEBSITE,
            },
          ],
        },
      ],
    },
    extensionListUrl: null,
  };
  writeFileSync(join(out, "index.json"), `${stringifyWithSourceId(index, 2)}\n`);

  // 2) Legacy index (pre-0.20 Mihon / classic Tachiyomi repos). The APK is referenced by bare
  //    file name and resolved by the client as <repo base>/apk/<apk>.
  const legacyIndex = [
    {
      name: EXTENSION_NAME,
      pkg: PKG,
      apk: apkName,
      lang: SOURCE_LANG,
      code: args.code,
      version: args.version,
      nsfw: 0,
      sources: [
        {
          id: SOURCE_ID_TOKEN,
          lang: SOURCE_LANG,
          name: SOURCE_NAME,
          baseUrl: WEBSITE,
        },
      ],
    },
  ];
  writeFileSync(join(out, "index.min.json"), `${stringifyWithSourceId(legacyIndex)}\n`);

  // 3) Legacy repo metadata. Current Mihon reads this when a user pastes .../index.min.json:
  //    it sees index_v2 and follows it to index.json above. Older clients use meta directly.
  const legacyRepo = {
    index_v2: `${RAW_BASE}/index.json`,
    meta: {
      name: STORE_NAME,
      shortName: STORE_BADGE,
      website: WEBSITE,
      signingKeyFingerprint: SIGNING_KEY,
    },
  };
  writeFileSync(join(out, "repo.json"), `${JSON.stringify(legacyRepo, null, 2)}\n`);

  // 4) Release notes for `gh release create`.
  const storeUrl = `${RAW_BASE}/index.json`;
  const deeplink = `mihon://extension-store?url=${encodeURIComponent(storeUrl)}`;
  const changesSection = args.changes
    ? `## Changes

${args.changes}

`
    : "";
  const notes = `Koharu ${args.version} — Mihon extension for the local Koharu bridge

- APK: \`${apkName}\`
- Package: \`${PKG}\`
- Version: ${args.version} (versionCode ${args.code}), extension lib (tachiyomix) ${EXTENSION_LIB}, minSdk ${MIN_SDK}, targetSdk ${TARGET_SDK}
- APK SHA-256: \`${apkSha256}\`
- Signing certificate SHA-256: \`${SIGNING_KEY}\`
- Source: ${SOURCE_NAME} (${SOURCE_LANG}, id ${SOURCE_ID})
- Store icon: ${iconUrl}

${changesSection}## Updating through Mihon

Already have the **Koharu Extensions** store added? Nothing to re-add: open **Browse → Extensions**
(refresh it, or Settings → Browse → Extension stores → ↻, or restart Mihon if the old icon is
still cached) and tap **Update** next to **Koharu**.

## First install

Add the store in Mihon — **More → Settings → Browse → Extension stores → +** → paste:

\`\`\`
${storeUrl}
\`\`\`

(or open \`${deeplink}\` on the phone), then tap **Install** in **Browse → Extensions**. Mihon
trusts this APK automatically because it is signed with the store's key. Finally set the bridge
URL and token in Browse → Koharu → gear icon.

## Manual install

Download \`${apkName}\` from this release, open it on the phone, then in Mihon go to
Browse → Extensions → Koharu → **Trust**.
`;
  writeFileSync(join(out, "RELEASE_NOTES.md"), notes);

  console.log(
    [
      `update-repo: wrote ${out}`,
      `  index.json       store URL: ${storeUrl}`,
      `  index.min.json   legacy entry (Mihon follows repo.json -> index.json)`,
      `  repo.json        legacy metadata`,
      `  apk/${apkName}   ${apkSha256}`,
      `  index apkUrl     ${apkUrl}`,
      `  index iconUrl    ${iconUrl}`,
      `  icon/${versionedIconName} + icon/${PKG}.png (legacy fixed path)`,
      `  RELEASE_NOTES.md`,
    ].join("\n"),
  );
}

main();
