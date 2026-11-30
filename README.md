# lumenbox-android

Native Android client (Kotlin / Jetpack Compose) for **LumenBox** (`fakechris/lumenbox`, `docs/106` & `docs/110`).

Supports both **Personal mode** (one paired Mac over direct LAN/tailnet or untrusted E2EE relay using `Noise_NK` + `Noise_IK`) and **Organisation mode** (any number of enterprise servers using DingTalk / Feishu OAuth + PKCE, rotating hardware-backed Keystore device tokens, and automatic remote wipe) inside a single multi-installation app.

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

It needs Node 22.18 or later and nothing else: the two server files use Node's built-ins only and are
exported with `git archive`, so the server is not built. The Mac's randomness is replaced by a fixed
stream, so the same commit gives the same file; when the server changes the link, the difference in
the file is what `ParsedPairingOffer.parse` has to follow.

## Verification

```bash
./gradlew :core:test                      # JVM unit tests (OpenJDK's crypto providers)
./gradlew :app:connectedDebugAndroidTest  # instrumented tests on a running emulator or device
```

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

CI runs the same task on API 28 and API 33 emulators (`instrumented` job in
`.github/workflows/ci.yml`).

## License

Licensed under the **PolyForm Shield License 1.0.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
