# VCRX on a Mac

For a Mac with Apple silicon and [Homebrew](https://brew.sh). It needs a release with a Mac download, and `Formula/vcrx.rb` in this repository; if `brew install` finds no `vcrx`, there is no such release yet.

**Tested** with a separate, temporary Homebrew: install, run, upgrade and remove. **Not tried:** `brew services start` (starting at login), the macOS permission prompts described below, and the Mac program as a release builds it, on Linux.

## Install

```bash
brew tap vcrx-media/vcrx https://github.com/vcrx-media/vcrx-media-server
brew install vcrx-media/vcrx/vcrx
brew services start vcrx-media/vcrx/vcrx
```

The second command also installs ffmpeg, and tells Homebrew to trust this one formula. If Homebrew says your Command Line Tools are too old, update them in Software Update first.

Then open `http://localhost:3750/` on the Mac, or `http://<mac-address>:3750/` from another device at home. Create the admin account at once (until then anyone on your network can), and add your libraries in **Settings > Libraries**. If macOS asks whether `vcrx` may accept incoming connections, allow it.

The service starts when you log in and stops when you log out. For a Mac that serves all day, keep a user logged in and stop it from sleeping.

## Where things are

`$(brew --prefix)` is `/opt/homebrew` on most Macs.

| | |
|---|---|
| Settings | `$(brew --prefix)/etc/vcrx.yaml` |
| Database and backups | `$(brew --prefix)/var/vcrx/` |
| Log | `$(brew --prefix)/var/log/vcrx.log` |

Libraries can be under `/Users` or `/Volumes`; `media_roots` in the settings file changes that. If a library in Documents, Downloads, Desktop or on an external drive shows no files, macOS is blocking the service: move the media, or allow the folder in **System Settings > Privacy & Security**.

The `vcrx` command runs the [CLI](INSTALL.md#cli), for example `vcrx user list`. Restart after a settings change: `brew services restart vcrx-media/vcrx/vcrx`.

Homebrew's ffmpeg cannot tone map, so HDR video that has to be converted for a screen without HDR looks washed out.

## Update

```bash
brew update
brew upgrade vcrx-media/vcrx/vcrx
brew services restart vcrx-media/vcrx/vcrx
```

Settings and the database stay. The server backs the database up before it changes its format.

## Remove

```bash
brew services stop vcrx-media/vcrx/vcrx
brew uninstall vcrx-media/vcrx/vcrx
brew untap vcrx-media/vcrx
```

The settings, database and backups stay. Delete them from the folders above if you want them gone.
