# How the apps share code

Status: accepted for now. Written 2026-12-29. Look at it again when a device that is not Android is chosen.

**Decision: keep the shared source folder. Do not move to Kotlin Multiplatform now.** Two Android apps gain nothing from it that they do not have already. When outside users ask for an Apple or desktop app, start with the small step at the end of this page.

## Where the code is today

The phone app (`android/`) and the TV app (`tv/`) are two separate Gradle builds. Both compile `shared/src/main/kotlin` and `shared/src/test/kotlin` as if it were their own source. There is no shared module and no published library.

Measured on `main` at 377cc7a, compared with 11b8043, before this work. Lines include comments and blank lines.

| Kotlin | Files before | Lines before | Files now | Lines now |
|---|---|---|---|---|
| `shared` main | 34 | 3,706 | 53 | 6,201 |
| `shared` test | 33 | 3,472 | 49 | 4,974 |
| Phone main | 65 | 10,940 | 48 | 8,685 |
| Phone test | 32 | 2,691 | 22 | 1,709 |
| TV main | 132 | 22,573 | 119 | 20,285 |
| TV test | 61 | 6,228 | 49 | 5,104 |

- Shared code is 42% of the phone app's source and 23% of the TV app's.
- There are 283 shared tests. 282 run in both apps; one needs a real server and is skipped without it.
- `scripts/check-shared-kotlin.sh` fails CI when a file is copied between the apps. Its list of allowed copies is empty.
- What is shared: the API client and its models, playback events, converted streams, skip markers, listens, podcast and book rules, settings, the token store, the device probe, finding servers, the home network client and the opening splash.
- What is not: every screen, and the players themselves.

How much of the shared code could leave Android? A text search for imports gives a first idea. Nobody has compiled it for another platform.

| Shared main files | Count |
|---|---|
| All | 53 |
| No Android, AndroidX, OkHttp or Java class named | 27 (2,537 lines, 41%) |
| Import Android classes | 13 |
| Import OkHttp | 12 |
| Import Java classes | 13 |

A file can be in more than one of the last three rows.

## The options

### A. Keep the shared source folder

**For.** It works. There is no module to set up, and no version to publish. Each app keeps its own build, its own R8 rules and its own Docker build. A change in `shared/` runs both apps' CI.

**Against.** Shared code is compiled twice. Nothing but review stops it from using something only one app has; the other app's build then fails. `internal` hides nothing from the app. It can only serve Android apps.

**Cost.** None.

### B. A real Gradle module

An Android library that both apps depend on.

**For.** A real border: `internal` works, and the module lists its own dependencies. Its tests run once.

**Against.** The two apps are separate builds, so either they become one build or each includes the same module from outside its folder. The Docker builds, the lock files and the TV's FFmpeg module all have to follow. R8 rules for the shared classes would move to the module. It still serves only Android.

**Cost.** Small to medium: build files, not code. The gain is small while there are two apps and the folder has a CI check.

### C. Kotlin Multiplatform for the logic

The shared code becomes a multiplatform module. Screens stay native: Compose on Android, SwiftUI on Apple.

**For.** One API client and one set of rules on every platform. The core is [stable on Android, iOS and desktop, and beta on tvOS and watchOS](https://kotlinlang.org/docs/multiplatform/supported-platforms.html). [Google supports it](https://developer.android.com/kotlin/multiplatform) for logic shared between Android and iOS.

**Against.**

- 26 of the 53 shared files need work first, the network client most of all (see the table of dependencies).
- With Android Gradle Plugin 9, which both apps use, a multiplatform module needs [its own plugin and an app module apart from it](https://kotlinlang.org/docs/multiplatform/multiplatform-project-agp-9-migration.html). That plugin has [one build variant, tests off until turned on, and keep rules that are not published until asked for](https://developer.android.com/kotlin/multiplatform/plugin).
- The parts that differ most between devices, the player and the screens, are not shared.

**Cost.** Medium to large, and it touches every request both apps make. All of it is risk for the two apps that exist, and none of it helps them.

### D. Compose Multiplatform for the screens too

**For.** Screens in one language. It is [stable on Android, iOS and desktop](https://kotlinlang.org/docs/multiplatform/supported-platforms.html).

**Against.**

- That page lists no tvOS for the UI, so an Apple TV app would still need its own screens.
- The TV app is built on Compose for TV, a library [for Android TV](https://developer.android.com/training/tv/playback/compose). Google says the mobile Material library is "not optimized" for a TV remote, and advises against mixing the two. The TV and phone screens would stay apart even on Android.
- The video itself is still native on each platform.

**Cost.** Large: all of C, and the phone's screens. Not worth it for one more device.

## What the main dependencies mean

| We use | Outside Android | What a new platform needs |
|---|---|---|
| Media3 (player, media session) | [A library for Android apps](https://developer.android.com/media/media3). It is not on Google's [list of multiplatform libraries](https://developer.android.com/kotlin/multiplatform). By default it [uses Android's own decoders](https://developer.android.com/media/media3/exoplayer/supported-formats). | A different player, and a probe that tells the server honestly what it can play. |
| OkHttp | Android and Java, so also a Java desktop app. [Version 5 dropped native targets](https://github.com/square/okhttp/blob/master/CHANGELOG.md) before its release: "Drop support for Kotlin Multiplatform". The README still calls it a multiplatform project; it names Android and Java as what it runs on. | On Apple: another client, such as Ktor, behind one interface. Sign-in, pinned addresses, timeouts and error handling must be proven again. |
| Coil 3 (posters) | [Android, JVM, iOS, macOS, JavaScript and WASM](https://coil-kt.github.io/coil/upgrading_to_coil3/). Loading over the network is a separate part. | Only useful with Compose screens. Its OkHttp part has to be replaced on Apple. |
| Android Keystore (the sign-in token) | [Part of Android](https://developer.android.com/privacy-and-security/keystore). | Keychain on Apple, and the system's own store on Windows and Linux. A small interface, but a security review for each. |
| Compose for TV | Android TV only. | New TV screens. |
| kotlinx.serialization, coroutines | Multiplatform. | Nothing. |
| JUnit 4 tests | Java only. 48 shared test files use it. | `kotlin.test` for tests that must run on every platform. |

## Platform by platform

| Platform | What works today | What is hard |
|---|---|---|
| iPhone, iPad | The web app, in Safari. The server already sends HLS to it. | A player that is not Media3. Background audio, downloads and CarPlay are Apple's own. Building needs [a Mac with Xcode](https://kotlinlang.org/docs/multiplatform/quickstart.html), and giving the app to others needs [a paid Apple membership](https://developer.apple.com/support/compare-memberships/). With a free account an installed app stops after 7 days. That does not suit people who host their own server. |
| Apple TV | Nothing. | The same, plus its own focus and remote. The logic is only beta there, and there are no shared screens. |
| macOS | The web app. | Little to gain over a browser. Compose needs [macOS 13 on Apple silicon](https://kotlinlang.org/docs/multiplatform/compose-compatibility-and-versioning.html). |
| Windows | The web app. | Compose runs on Windows 10 and later, on Java. A desktop app needs a player that is not Media3, and an installer that is signed. |
| Linux | The web app. | The same. Compose lists Ubuntu 20.04 and later. |

A desktop app would only be worth it for files the browser cannot play, such as some surround sound and HDR. The server converts those today ([what plays where](../PLAYBACK-COMPATIBILITY.md)).

## Tests

Today shared tests run on the computer's own Java, twice, and need no device. In a multiplatform module they would run again on each platform, and the Apple ones need a Mac in CI. No option removes the need to try playback on real devices.

## Why not now

1. The [backlog](../BACKLOG.md) says the next device is "chosen by what those people use. If nobody asks, build none." This repo records no such request yet.
2. Both apps are Android. What C adds over A is other platforms.
3. The shared code is ready to be moved later. It has no copies, and 27 files name no platform class.
4. If the next device is a Roku, or a better web app, none of this Kotlin would be used.

## The steps, when a device is chosen

Each step is useful alone, and each can be the last.

1. **Now, at no cost.** Put new rules in `shared/` as plain Kotlin that takes values and returns values, as `SkipMarkers` does. Keep Android and OkHttp at the edges.
2. **When an Apple or desktop app is chosen.** First try playback alone, in a small throwaway app: one film, one converted film, subtitles, a seek. If that is not good, stop. No shared code will save it.
3. Make a multiplatform module of the 27 files, with Android and the new platform as targets. Both Android apps use it. Check: the same tests pass, and the minified builds keep every serializer.
4. Put an interface in front of the network client. Android stays on OkHttp. Prove that the requests are the same with `ServerApiRequestsTest` and the contract test.
5. Add the new platform's token store and its probe.
6. Build its screens natively. Think about shared screens only if a second new platform follows.

**What would change this decision:** several outside users ask for the same Apple or desktop device, somebody can test on it every week, and the playback trial in step 2 works.

## Not known

- Nothing was compiled for another platform. The counts are from a text search.
- Sizes of work are judgements, not measurements.
- The linked pages were read on 2026-12-29. Check them again before starting.
