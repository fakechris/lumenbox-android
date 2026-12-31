# lumenbox-android

Native Android client (Kotlin / Jetpack Compose) for **LumenBox** (`fakechris/lumenbox`, `docs/106` & `docs/110`).

Supports **Personal mode** (multiple paired Macs over direct LAN/tailnet or untrusted E2EE relay using `Noise_NK` + `Noise_IK`) and **Organisation mode** (enterprise servers using DingTalk / Feishu OAuth + PKCE, rotating hardware-backed Keystore device tokens, and automatic remote wipe) in one app. Use **+ Add** to connect a Mac or sign in to an organisation, then tap the installation name to switch without unpairing or signing out.

## Modules

| Module | Responsibility |
|---|---|
| `:core` | Pure Kotlin multi-transport core: `/api/v1` contract + `openapi-generator` (`kotlinx.serialization`) config, forward-compatible `.Other(rawKind)` decoders, RFC 7748 + `ChaCha20-Poly1305` `Noise_NK` / `Noise_IK` & `65,509`-byte AEAD chunk framing, multi-installation store + `401 access-removed` remote wipe, and two-phase Wake-Only push coordinator (immediate generic notification -> authoritative pull update). |
| `:app` | Android Jetpack Compose UI shell (`MainActivity`), Custom Tabs PKCE callback entry, and `LumenBoxMessagingService` background wake handler. |

## The contract package

`contracts/lumenbox-contract/` is the server's `clients/contract/` (`docs/110 §6.1`), vendored whole and
pinned at the version its `manifest.json` names (`VendoredContract.PACKAGE_VERSION`): the OpenAPI
document, a real answer of every JSON operation, a refusal for every documented code, the live stream
events, each of those as a newer server would send it, and the crypto vectors. `:core`'s models are
generated from the document's own names (`Meta`, `Me`, `Agent`, `Work`, `Error`, …), so nothing in the
app is written from a draft of the contract.

`ContractPackageTest` holds the package to what it says about itself: every file matches the
manifest's digest, every example decodes with the generated models, and what the app sends carries
only the fields the document names. `ContractVectorsTest` replays the vectors through this app's own
Noise, framing and multiplexer code — including a whole multiplexed exchange whose 16-byte window runs
out, compared with the transcript byte for byte — and the Noise and framing vectors run on a device as
well.

Moving to a newer server is a pull request that replaces the directory:

```bash
scripts/sync-contract.sh <tag-or-commit-of-fakechris/lumenbox> [path-to-that-checkout]
```

It takes `clients/contract/` at that tag, checks it against its own manifest, and reports the version
to pin. Operations the server has promised and not built yet (INV-2264) are kept in
`conversation/PlannedOperations.kt`, apart from the package, and every call of them takes a `404`
cleanly until the package names them.

Work labels come from `Work.displayState` and activity from `Work.activity`. The conversation
uses the host's `includeCounts=true` aggregate for its agent, not the number of tasks shown.
`waitsOnMe` can overlap any activity. Older hosts and offline rows still show work without
inventing counts. Work details only offer decisions the host lists in a matching inbox item.

## The pairing link

`core/src/test/resources/pairing-offer-vectors.json` holds pairing links (`lumenbox://pair#…`) minted
by the server's own `PairingOfferManager.mintOffer` and read by its own `parsePairingOfferUri`
(`src/mobile-relay/pairing.ts`); `PairingOfferVectorTest` reads each one with this app and expects
what the server read. The link is not part of the contract package, and the hand-written links in
`PairingOfferLinkTest` only show what this app makes of each part; these show it makes the same thing
out of what the server writes. `serverCommit` in the file is the pin. To follow a newer server:

```bash
scripts/sync-pairing-vectors.sh <tag-or-commit> [path-to-lumenbox-checkout]
```

It needs Node 22.18 or later and Git: the two server files use Node's built-ins only and are exported
with `git archive`, so the server is not built. The Mac's randomness is replaced by a fixed
stream, so the same commit gives the same file; when the server changes the link, the difference in
the file is what `ParsedPairingOffer.parse` has to follow.

## Organisation sign-in for Android release candidates

Standard builds use `lumenbox://oauth/callback` for DingTalk and Feishu sign-in. No public
callback domain or build flag is required. The administrator's QR code identifies the HTTPS
organisation server, not the app callback. The QR code a signed-in page shows (Settings → Mine →
Phones and devices) also carries a one-time sign-in code: after one confirmation the phone signs in
with it (`POST /api/v1/auth/pair`) and opens no browser. The server alone decides whether that code
still works.

With the administrator's QR code or a typed address, sign-in goes through the browser, which
returns a one-time code and state, not credentials.
The app checks the pending sign-in and exchanges the code with its PKCE verifier only at the
original server. Use an organisation server that supports the `lumenbox:` app redirect;
DingTalk and Feishu still return to that server over HTTPS. Other apps can register the same
scheme, so Android may show an app chooser.

Build the signed standard APK and AAB with the existing external `LUMENBOX_RELEASE_STORE_FILE`,
`LUMENBOX_RELEASE_STORE_PASSWORD`, `LUMENBOX_RELEASE_KEY_ALIAS`, and `LUMENBOX_RELEASE_KEY_PASSWORD`
signing inputs:

```bash
./gradlew :app:assembleRelease :app:bundleRelease
```

### Optional verified HTTPS App Link

To bind the callback to a domain you control, pass
`-PlumenboxOAuthAppLink=https://return.example/oauth/callback` to the standard or GMS build.
This replaces the OAuth redirect and sets the exact manifest App Link. There is no fallback
to the custom scheme. Use a lowercase DNS host, HTTPS on the default port, and a canonical,
case-sensitive path without credentials, query, or fragment.
If both packages are installed on the same phone, build them with separate callback hosts so
Android never has to choose between two apps for the same URL.

For real acceptance, the domain must serve `/.well-known/assetlinks.json` over HTTPS without a
redirect. List the `delegate_permission/common.handle_all_urls` relation for each distributed
candidate's application ID and the SHA-256 certificate fingerprint of the APK **as installed**
(the Play app-signing certificate for Play delivery, not the upload key). Register the identical
callback in the test organisation server's `AGENTBOX_APP_REDIRECTS` and restart it. On Android 12+
check `adb shell pm get-app-links <application-id>` for `verified` on the host; a user-selected
default is not sufficient. On older Android versions the system handles App Link verification and
resolution, without the app's runtime verification-state API. Complete normal DingTalk or Feishu
test-member sign-in and confirm the browser returns to Android; a forced intent or fixture
certificate alone does not verify the association.

### Signed APK workflow

Run **Signed APK** from GitHub Actions. Configure the repository Actions secrets
`LUMENBOX_RELEASE_KEYSTORE_BASE64`, `LUMENBOX_RELEASE_STORE_PASSWORD`, `LUMENBOX_RELEASE_KEY_ALIAS`
(the release key's alias is `lumenbox`), and `LUMENBOX_RELEASE_KEY_PASSWORD` first. The workflow
checks the APK against the release certificate in [the App Links template](release/assetlinks.json).

Leave `version_name` blank to use the app's Gradle version and `oauth_app_link` blank for
`lumenbox://oauth/callback`. If supplied, `oauth_app_link` must
satisfy the same rules as a local release build. For `gms`, also configure the Actions secret
`LUMENBOX_GMS_CONFIG_JSON` with the approved Firebase Android client config JSON and the Actions
variable `LUMENBOX_GMS_GATEWAY` with the approved HTTPS gateway origin. The GMS artifact contains
the GMS APK and an App Links file for its package. Only for HTTPS, serve `assetlinks.json` on the
callback host as described above.

The verified APK, `SHA256SUMS`, and `assetlinks.json` are always uploaded as a workflow artifact.
The default also creates a GitHub Release **draft** tagged `lumenbox-apk-v<version>` (or
`lumenbox-gms-apk-v<version>`); turn off `create_draft_release` for artifact-only runs.

## Verification

```bash
./gradlew :core:test                      # JVM unit tests (OpenJDK's crypto providers)
./gradlew :app:testDebugUnitTest          # the gates over the string resources (see below)
./gradlew :app:lintDebug                  # Android lint; a translation missing or extra fails
./gradlew :app:connectedDebugAndroidTest  # instrumented tests on a running emulator or device
```

To replay just the shared iOS/Android event sequences, run
`./gradlew :app:testDebugUnitTest --tests '*MobileReplayTest'` with the Android SDK configured.
The JVM test uses the same `app/src/test/resources/mobile-replay.json` data as iOS, without a
device, account or model. It holds transport responses until the fixture releases them and checks
each step against the cached conversation, inbox, approval notices or composer state key.
For a mismatch, look for the sample, one-based step, field and expected/actual values in
`app/build/reports/tests/testDebugUnitTest/index.html`.

`:core` runs on the JVM in unit tests but on Android's providers (Conscrypt) and Android's
`java.*` in the app, and the two differ: OpenJDK's `ChaCha20-Poly1305` name is unknown on API 28,
and JDK APIs such as `BigInteger.TWO` are absent below API 33. The instrumented tests in
`app/src/androidTest` (the crypto is in `:core`, a plain JVM module without an Android test source
set) run the shared AEAD against RFC 8439, the Noise NK / IK handshakes against the server's vectors
(`core/src/test/resources/relay-test-vectors.json`), and the offline cache through close and reopen.

To run them locally on a headless emulator (an AVD of your own; API 28 is `minSdk`):

```bash
sdkmanager "system-images;android-28;default;arm64-v8a"   # x86_64 on an Intel host
avdmanager create avd -n lbx-test-28 -k "system-images;android-28;default;arm64-v8a"
emulator -avd lbx-test-28 -no-window -no-audio -no-boot-anim -no-snapshot &
adb wait-for-device
./gradlew :app:connectedDebugAndroidTest
adb emu kill && avdmanager delete avd -n lbx-test-28
```

`./gradlew :core:test` first runs `:core:animalsnifferMain`, which checks `:core`'s bytecode
against the Android API 28 surface (the Gummy Bears signature, `com.toasttab.android:gummy-bears-api-28`)
and fails the build on any JDK call that `minSdk` does not have, such as `BigInteger.TWO` or
`URLDecoder.decode(String, Charset)`. If it fires, use the older overload; do not raise the check.

CI runs the same task on API 28 and API 33 emulators, in English and in Chinese (`instrumented` job
in `.github/workflows/ci.yml`: the emulator's system language is set before the tests, and the
language is passed to the run too — `LanguageOnDeviceTest` fails if the app did not show the
language the run asked for). CI runs `scripts/device-tests.sh <system locale> <language>`, which
does the same on a running emulator of your own, where `adb root` works (an AOSP image):

```bash
scripts/device-tests.sh zh-CN zh      # the system language is set first, then the tests
scripts/device-tests.sh en-US en      # the emulator as it booted
```

On Android 13 and later the app's language can be set on its own, with no root, once it is
installed: `adb shell cmd locale set-app-locales com.lumenopen.lumenbox --locales zh-CN`, and taken
away again with `--locales ""`. It comes before the system's language, so `scripts/device-tests.sh`
takes it away first: a run asks for the system's language.

### GMS release build and isolated FCM acceptance (INV-2897, INV-2905)

Standard debug and release builds do not include Firebase. The opt-in `gmsRelease`
APK/AAB uses package `com.lumenopen.lumenbox.gms`, release minification and resource
shrinking, and the same external `LUMENBOX_RELEASE_*` signing inputs as the standard
release. For acceptance, use a disposable signing key and the Android client config
from an **existing approved nonproduction** Firebase project for that package.
Keep the config and signing key outside the repo. Configure each isolated host to use
the supplied HTTPS push gateway; it must use that Firebase project and allow this
package if its app allowlist is enabled.

```bash
./gradlew -PlumenboxGms=true \
  -PlumenboxGmsConfig=/path/outside/repo/google-services.json \
  -PlumenboxGmsGateway=https://your-isolated-gateway.example \
  :app:assembleGmsRelease :app:bundleGmsRelease :app:testGmsReleaseUnitTest :app:lintGmsRelease
```

On a device with Google Play Services, pair with the isolated personal host
through its encrypted relay, or sign in to the isolated organisation as a regular
test member. Personal push uses the current pairing's device credential; it
does not use a legacy pairing without credentials. Enable Android notifications
and the **Needs you and tasks** channel, then confirm the installation received
this device's push settings in **Me**. Press Home (do not force-stop the app),
create one identifiable harmless approval, and tap the system notification.
Verify the matching approval, not just the list or badge. Capture provider
delivery and opening without exposing device tokens or credentials. A synthetic
wake or a host-to-loopback gateway POST cannot prove provider delivery.

## Strings and languages

The app speaks English and Simplified Chinese. A sentence a person reads comes from the resources,
in both languages, and never from the code:

- `app/src/main/res/values/` is the default language, English; `values-zh/` is Chinese. A key is
  lower snake case and names the sentence, not the screen (`conversation_back_to_list`).
- Every translatable string is in both. A format argument keeps its position and its type in every
  language: `%1$s` there is `%1$s` here. Write arguments positionally (`%1$s`, `%2$d`) so a language
  can change their order.
- Counts are `<plurals>`, with an `other` item in every language and a `one` item in English.
- Read them with `stringResource(R.string.…)` and `pluralStringResource(…)` in Compose, with
  `getString(…)` — and `resources.getQuantityString(R.plurals.…, count, …)` for a plural — everywhere
  else. A brand name is a `translatable="false"` string.
- `res/xml/locales_config.xml` declares both languages, so from Android 13 on a person can choose
  this app's language in the system settings apart from the phone's.
- One concept, one word, in both languages, as `docs/glossary.md` in the server's repository keeps
  it.

`./gradlew :app:testDebugUnitTest` is the gate over this (`app/src/test/kotlin/com/lumenopen/lumenbox/app/i18n/`).
It reads files and needs no device:

- `StringResourceCatalogTest`: every translatable string in every language and none extra, format
  arguments the same in every form of a string and in every language, plurals complete, names, and
  the declared locales against the `values` directories.
- `HardcodedStringTest`: no Chinese in a string literal in `app/src/main` or `core/src/main`, and no
  literal handed as it is to `Text(…)`, a `contentDescription`, a notification builder, a dialog
  button or a toast. What is still written into the code is listed in
  `app/src/test/resources/i18n/hardcoded-strings.tsv`, and the list can only get shorter: a sentence
  not listed fails, and so does a line the code no longer says. The tests cannot tell a row added
  together with a new sentence from one that was there, so CI also compares the list with the base
  branch's (`scripts/baseline-only-shrinks.sh`): a row the base does not have fails the build. An
  English word put on the screen some other way — a name chosen in a `when`, a value read from a
  field — is not caught here; read the code.
- `ChineseWordingTest`: the Chinese names each thing by its one word; no retired synonym — in the
  catalog and in any configuration that overrides it, such as night mode.

Android lint (`app/lint.xml`) fails the build on a translation that is missing or extra and on a
format string whose arguments do not agree.

## License

Licensed under the **PolyForm Shield License 1.0.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

### Release diagnostics

**Trace sends with my hosts** is a separate opt-in (off by default) under diagnostics.
Only an authenticated conversation opening with text or a follow-up carries
`X-LumenBox-Send-Trace: v1:<android|android-gms>:<32 lowercase UUIDv4 hex digits>:<Unix ms>`.
The encrypted outbox preserves the original submission across retries and process restarts.
After 15 minutes or disabling tracing or diagnostics, the header is omitted even if tracing
is enabled again. No backfill, report upload or change to request bodies or idempotency keys.


Each process creates a random v4 UUID. On the next start the app retains the last outcome locally.
The first rendered foreground activity marks startup ready. Two unfinished foreground launches
open a minimal retry screen before sessions or shared content are opened. Retry runs the normal
lock and login flow; only a successful render clears the counter. A background worker alone
does not increment it. This guard cannot bypass a failure in Android or an initialization provider.

Before pairing, open **Launch and activity diagnostics** on the connection screen. After pairing,
use Me → Troubleshooting. Turning diagnostics off clears local reports and queued uploads,
not previously sent reports. Turning it back on starts local-only collection on next launch.
Managed configurations can force
it off with `release_health_enabled=false`. To offer **opt-in** reporting, provide both
`release_health_origin` (HTTPS origin only) and `release_health_write_token` (dedicated,
revocable, ingestion-only Bearer credential, never a login token) via Android Enterprise.
Only launches begun with consent for that origin qualify. WorkManager sends at most 16 queued
terminal records when connected to POST /v1/release-health, rechecking policy and using the
current token; no redirects, at most three attempts for IO errors, 429 and 5xx.
Turning off sharing discards the queue. No intent, device identity, content, screenshot, trace,
file name, or exception message enters the report. Only app class/method sequences are hashed.

The same settings cover POST /v1/journeys (release builds only). Each attempt sends a
random UUIDv4 at start and again at success, failure or interruption. Only the release
dimensions, event, outcome, duration bucket and fixed code go on the wire. On-device
diagnostics retain the last outcome; only launches authorized for the same origin can
queue or replay reports. Up to 64 rows wait for connectivity. IO failures, 429 and 5xx
retry with the original ID. A new user attempt gets a fresh ID.

- Login: scanning/pasting or organization discovery through authenticated pairing or OAuth.
- First reply: an opening prompt or first question in an empty conversation through the
  first visible answer following its receipt. Leaving before a reply interrupts observation.
- Notification: a valid GMS wake through enrichment, not a tap. Standard builds never emit it.
- Share: unlocked import through the host receipt, not outbox insertion. For a new
  conversation with files, the attachment message must also be accepted.

Receipt matching is process-local. A process restart closes outstanding observations as
abandoned; this never cancels, restarts or changes delivery of the underlying work.

Group by version, build, API level and channel (standard, gms, dev). Count failed / known
startups, clean / known sessions and ANR / known ANR outcomes. Missing evidence is unknown,
not zero. Android 11+ exit reasons must match the process UUID. ANR means a confirmed ANR
exit, not a slow frame; recovered hangs are not measured. Older devices can confirm an
uncaught JVM crash but not ANR. Sessions without a subsequent launch cannot be reported.

For distributions pass a unique `-PlumenboxBuild=123` and numeric dotted
`-PlumenboxVersionName=0.5.11` to both APK and bundle builds. Set `LUMENBOX_SYMBOLS_DIR` to
private persistent storage outside the checkout. The verification script rebuilds both artifacts,
so pass the same properties: `bash scripts/verify-release-build.sh -PlumenboxVersionName=0.5.11 -PlumenboxBuild=123`.
For the GMS build also run `python3 scripts/archive-release-symbols.py gmsRelease` after assembling
and bundling. Keep this directory restricted: the script verifies the bundle mapping and saves
it and any available native debug symbols under channel/version-build/bundle SHA-256.
Already stripped third-party libraries may not supply symbols. Do not publish these archives.

Signed APK runs use the workflow run number for the build. Configure the Actions variable
`LUMENBOX_SYMBOLS_PUBLIC_KEY` with a single ASCII-armored OpenPGP **public** encryption key.
Keep the private key offline. The workflow uploads a separate encrypted artifact (never a
draft release asset); download it to private storage before Actions retention expires.
Without the variable the workflow warns and skips symbol retention rather than exposing mappings.
