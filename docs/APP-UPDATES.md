# Updates

How a VCRX server learns about new releases and offers the TV and phone apps their new versions. All of it is optional and off by default.

**The first time is by hand.** Versions of the apps before this feature cannot update themselves. Install the first one that can as before: [tv/README.md](../tv/README.md) and [android/README.md](../android/README.md).

## Turn on update checks

In the web app, open **Settings > Updates**, tick **Look for new versions on GitHub** and save. The page shows this server's version, the newest release with its notes, when it last checked, and which app versions it has ready. **Check now** asks at once.

When a newer server is out, the page also shows the steps for how you installed it. It picks Docker, Linux, Homebrew or Synology by itself when the package says so, and otherwise asks. It only shows the steps: nothing in the web app can update the server or run a command on its computer.

Or in `vcrx.yaml`, then restart the server:

```yaml
updates:
  enabled: true
  interval_hours: 24 # 1 to 720
  prerelease: false  # true also offers test releases
```

`VCRX_UPDATES=true`, `VCRX_UPDATES_INTERVAL_HOURS` and `VCRX_UPDATES_PRERELEASE` do the same. Once an admin saves a choice in Settings, it holds over the file and applies at once.

While checks are on, the server:

- reads the list of releases of `vcrx-media/vcrx-media-server` on GitHub every `interval_hours`. After a failure it tries again within the hour. A restart does not cause a check that is not due.
- downloads the newest `vcrx-tv-vX.Y.Z.apk` and `vcrx-phone-vX.Y.Z.apk`, about 13 MB in all today, into `app-updates` in its cache folder, and deletes its own older downloads there and nothing else.
- offers a file only when its SHA-256 is the one in the release's `SHA256SUMS.txt`.

Which app is offered, decided for the TV and the phone app apart:

- **The newest that is ready.** The apps are attached to a release some time after it appears, so the server looks through the three newest releases for one that has the app and its checksum.
- **It stays until a newer one is ready.** An offered app is never replaced by an older one while its release is published, even if the release's files or checksums go missing for a while, a new download fails, or later releases have no app.
- **It goes when its release does.** When a check works and the release is no longer among the 20 that GitHub lists first (it was withdrawn, made a draft, or is very old), the app is no longer offered, and the search starts again.

When GitHub cannot be reached or its list cannot be read, nothing changes. `GET /api/v1/admin/updates` says why a check failed and when one last worked.

What GitHub sees: the server's internet address and the word `VCRX`. No version, no server id, no counts. The apps never contact GitHub.

The server never updates itself, and has no control over Docker or the computer it runs on.

## Without the internet

Put these in a folder named `updates` under the config directory (`/config/updates` in Docker, `/var/lib/vcrx/updates` with the Linux download):

- `vcrx-tv-vX.Y.Z.apk`, `vcrx-phone-vX.Y.Z.apk`, or both, with their names unchanged
- that release's `SHA256SUMS.txt`

The server offers them at once, with checks on or off, and needs no restart. It must be able to read them. When the folder and a downloaded release both have an app, the higher version is offered. `GET /api/v1/admin/updates` lists what is wrong with a file it will not offer: no checksum, or a checksum that does not match (a copy that has not finished looks like that too).

## Update the server

| Installed with | Steps |
|---|---|
| Docker Compose | [INSTALL.md](INSTALL.md): `docker compose pull && docker compose up -d` |
| A clone and `deploy.sh` | `deploy/deploy.sh --release vX.Y.Z` |
| Synology | [SYNOLOGY.md](SYNOLOGY.md#update) |
| Linux download | [INSTALL-LINUX.md](INSTALL-LINUX.md#update) |
| Homebrew | [INSTALL-MAC.md](INSTALL-MAC.md#update) |

For a clone, the page shows two commands, because the server cannot tell a released image from a source build: use the one for how the server runs now. A test release has no server image or download, so the page offers the newest finished one, and when there is none says to wait for it.

The server reports how it was installed only when its packaging says so, through `VCRX_INSTALL` (set in the image, the clone's compose file, the Linux service, the Homebrew formula and the Synology project). It never guesses. The image says `docker` on a Synology too, unless the project file has the `VCRX_INSTALL: synology` line.

## Update an app

On the TV: **Settings > App updates**. On the phone: the gear at the top, under **App updates**. The app asks your server, and only your server, each time you open its Settings.

1. Press **Install**. The first time, Android wants you to allow VCRX to install apps. The app takes you to that page and never asks for it before you press Install.
2. The app downloads the file from your server and checks it.
3. Android asks you to confirm. The app closes when the update is in: open it again. You stay signed in and keep your downloads.

**Remind me later** says nothing for a week. **Skip this version** says nothing until there is a newer one. Install stays on the page either way. On the phone, nothing else about that version is shown until then.

Nothing is ever installed without your press and Android's own question. There is no pop-up: a version that is ready is one line in Settings. The app does not install while Android says that sound or video is playing on the device, and leaving the page ends a download. Leaving while the app passes the file to Android ends it too, so Android's question never opens over something else. If Android's question does not appear, **Cancel** on the page ends the update and you can try again.

**If an update fails**, the app you have still works, and the page says why. Try Install again. If it fails again, restart the device and check its free space. Do not uninstall first: that signs the device out and deletes its downloads. The last resort is the way you installed the app the first time.

## What the apps check

The app downloads only from the server it is set to: it builds the address itself, whatever the server's answer names, and follows no redirect. After you change servers it forgets what the old one offered.

The server is not what an app trusts. A checksum proves only that a file arrived whole: whoever could change the file on the server could change its checksum too. Before Android's installer opens, the app checks that the file:

- has the SHA-256 and the size the server named
- is the same app (package name)
- is signed with the same certificates as the app that is running
- has a higher version code
- works with this server (below)

Anything else is refused with a plain message and deleted. Android itself also refuses an update signed by someone else, or an older one.

The file goes to Android through a `PackageInstaller` session, on phones and Google TV alike. Opening the file with an intent would need a provider that shares files, lets another app answer in the installer's place, and does not say how the install ended.

## When the app and the server do not match

The API has a version, `api_version`, which changes only when old apps could no longer work with the server.

- **The server is newer than the app supports:** the app says so in Settings. The TV app does not connect to such a server and says that the app needs an update.
- **The new app needs a newer server:** each app file names the oldest API version it works with, in its manifest. The app reads it from the downloaded file and refuses the update, with a message to update the server first.

## Google's developer verification

Checked on 2026-12-29 against Google's [guide](https://developer.android.com/developer-verification/guides), [FAQ](https://developer.android.com/developer-verification/guides/faq) and [help page](https://support.google.com/android-developer-console/answer/16561738).

Google is starting to require that Android apps come from a developer who has proved who they are and registered the app. **VCRX is not registered.** That is the owner's decision to make, and nothing in this feature does it.

- **Now:** nothing changes for VCRX. The rule began on September 30, 2026 in Brazil, Indonesia, Singapore and Thailand, only for apps from seven named app stores. Google says apps installed directly from a file are not covered yet.
- **In 2027:** Google plans to extend it to all apps on certified Android devices worldwide, Android 8 or newer. It has not given a date for each country.
- **Then, if VCRX is still not registered:** new installs and updates both fail unless the person has turned on Android's "advanced flow", or installs over ADB. The advanced flow is set up once: turn on developer options, confirm nobody is coaching you, restart, wait one day, and confirm with a fingerprint, face or PIN. It lasts seven days or for good, and Android still warns at each install. If it is turned off later, updates fail again.
- **Google TV:** in the first four countries, only phones and tablets are covered. Google's pages do not say how the 2027 step will work on a TV, or how the advanced flow looks there.

Google's pages speak of installs and updates only. They say nothing about stopping an app that is already installed.
