# How the apps share code

Status: accepted on 2026-12-29.

**Decision.** iPhone and iPad were chosen on 2026-12-29 as the next devices, and Apple TV after them.

1. First a playback trial, in a small app of its own. If playback is not good enough, the work stops there.
2. If it is, the logic with no Android in it becomes a Kotlin Multiplatform module (option C). Both Android apps and the new app use it.
3. The screens are native: SwiftUI on Apple, Compose on Android. Compose Multiplatform for the screens (option D) stays a no.
4. Apple TV comes after iPhone and iPad. It uses the same shared logic and Apple's own player (AVPlayer), with SwiftUI screens of its own.

Until the trial says go, the two Android apps keep the shared source folder (option A).

The owner made this choice. It does not come from requests: this repo records none for any Apple app yet, and an earlier version of this page said to wait for them. The costs below have not changed.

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

**Cost.** Medium for the rules and models. Large with the network client, which touches every request both apps make. All of it is risk for the two apps that exist, and none of it helps them.

### D. Compose Multiplatform for the screens too

**For.** Screens in one language. It is [stable on Android, iOS and desktop](https://kotlinlang.org/docs/multiplatform/supported-platforms.html).

**Against.**

- That page lists no tvOS for the UI, so an Apple TV app would still need its own screens.
- The TV app is built on Compose for TV, a library [for Android TV](https://developer.android.com/training/tv/playback/compose). Google says the mobile Material library is "not optimized" for a TV remote, and advises against mixing the two. The TV and phone screens would stay apart even on Android.
- The video itself is still native on each platform.

**Cost.** Large: all of C, and the phone's screens. Not worth it for iPhone and iPad.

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
| Apple TV | Nothing. | The same, plus screens moved by focus, and its own remote. For the shared logic, Kotlin [supports it one tier below iPhone](https://kotlinlang.org/docs/native-target-support.html): its makers test that it compiles, and may not test that it runs. |
| macOS | The web app. | Little to gain over a browser. Compose needs [macOS 13 on Apple silicon](https://kotlinlang.org/docs/multiplatform/compose-compatibility-and-versioning.html). |
| Windows | The web app. | Compose runs on Windows 10 and later, on Java. A desktop app needs a player that is not Media3, and an installer that is signed. |
| Linux | The web app. | The same. Compose lists Ubuntu 20.04 and later. |

A desktop app would only be worth it for files the browser cannot play, such as some surround sound and HDR. The server converts those today ([what plays where](../PLAYBACK-COMPATIBILITY.md)).

## Tests

Today shared tests run on the computer's own Java, twice, and need no device. In a multiplatform module they would run again on each platform, and the Apple ones need a Mac in CI. No option removes the need to try playback on real devices.

## Why this way

1. **The trial comes first** because the player is the part that cannot be shared, and the part most likely to fail. It costs little and touches neither Android app.
2. **The logic is worth sharing with a third app.** The API client, its models and the rules for playback, books and podcasts would otherwise be written again in Swift, and then every fix made twice.
3. **The screens are not.** An iPhone app should look and move like one. Sharing screens would bring the phone's Compose code into it and still leave the player, downloads and background audio to write natively.
4. **The shared code is ready to be moved.** It has no copies, and 27 files name no platform class.

What it costs, plainly:

- The two Android apps gain nothing from it, and carry the risk of the move. So a move changes no behaviour, and is tested on real devices before it merges.
- There will be a third app to build, test and keep up to date, in a second language, and a fourth with Apple TV.
- **Apple TV is separate work, not a larger iPhone app.** Its screens move by focus, with no touch: the rows, the player's controls and the way back must be designed and built for that. The remote sends presses and swipes that need handling and testing of their own. It shares the logic, and can share Swift code that has no screen in it, such as sign-in and the player's own rules. The focus rules of the Google TV app are a guide; its code cannot be used.
- Building it needs a Mac with Xcode. CI can use GitHub's macOS machines, which are [free for a public repo](https://docs.github.com/en/actions/reference/runners/github-hosted-runners).
- Giving it to anyone else needs a paid Apple membership. The server and the Android apps would still need no account anywhere.
- Updates of the build tools get slower. JetBrains [lists the versions](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html) it tests each Kotlin release with. For 2.4.21 that is the Android Gradle plugin up to 9.3.1 and Gradle up to 9.7.0. This repo already has 9.5.0 and 9.8.2. The module builds with them, but a later update of either can break it before JetBrains supports that version. Then the update waits.
- If the trial fails, or nobody uses the apps, the module is work the Android apps did not need.

## The steps

Each step can be the last.

1. **Always.** Put new rules in `shared/` as plain Kotlin that takes values and returns values, as `SkipMarkers` does. Keep Android and OkHttp at the edges.
2. **Now.** Try playback alone, in a small app on iPhone and iPad: one film, one converted film, subtitles, a seek. If that is not good, stop. No shared code will save it.
3. Make a multiplatform module of the files that name no platform, for Android, iPhone and iPad, and the simulator. Both Android apps use it. Check: the same tests pass, and the minified builds keep every serializer. It is prepared next to the trial, and merges only after the trial says go and both Android apps have run on real devices.
4. Put an interface in front of the network client. Android stays on OkHttp. Prove that the requests are the same with `ServerApiRequestsTest` and the contract test.
5. Add the token store (Keychain) and the probe for iPhone and iPad.
6. Build the iPhone and iPad screens in SwiftUI.
7. Then Apple TV. Try playback alone on a real one first, as in step 2: what plays on an iPhone may not be what plays there. After that, its own screens for focus and the remote.

**What would change this decision:** the trial shows that playback is not good enough, or nobody can test on an iPhone and an iPad every week. Apple TV needs the same: a real one to test on.

## Not known

- The counts are from a text search. Some of the 27 files use a type from a file that does name a platform, so the module holds fewer: 22 in its first draft, which is not merged. Its tests pass on the iPhone simulator, and not yet on a real device.
- Nothing has been tried on an Apple TV.
- Sizes of work are judgements, not measurements.
- The linked pages were read on 2026-12-29. Check them again before starting.
