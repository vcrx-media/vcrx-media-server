# VCRX on Linux without Docker

For a Linux computer with systemd, on an Intel or AMD (`amd64`) or 64-bit ARM (`arm64`) processor. The Docker way is in [INSTALL.md](INSTALL.md). The download exists from the release after v0.4.1.

**Tested** in containers with systemd on Debian and Fedora, on `arm64`. **Not tried:** `amd64` natively, real hardware, a reboot, a firewall, and going back to an older version.

## Install

1. Install ffmpeg: `sudo apt install ffmpeg` on Debian or Ubuntu. Fedora's own `ffmpeg-free` plays files as they are but cannot convert video; for that, enable [RPM Fusion](https://rpmfusion.org/Configuration) and run `sudo dnf install --allowerasing ffmpeg`.
2. From the [latest release](https://github.com/vcrx-media/vcrx-media-server/releases/latest), download `vcrx-server-<version>-linux-amd64.tar.gz` (or `-arm64`) and `SHA256SUMS.txt` into one folder.
3. Check the download, unpack it and run the installer. On the first line, put the version and processor you downloaded:

```bash
f=vcrx-server-vX.Y.Z-linux-amd64
grep " $f.tar.gz\$" SHA256SUMS.txt | sha256sum -c &&
  tar -xzf "$f.tar.gz" &&
  cd "$f" &&
  sudo ./install.sh
```

Then open `http://<server-ip>:3750/` from a device on the same network, create the admin account, and add your libraries in Settings > Libraries. Set up at once: until the admin exists, anyone on your network can claim the server. If a firewall is on, allow TCP 3750.

Converting video on an Intel graphics processor is not available in this install yet: the service cannot open the graphics device.

## What it sets up

| | |
|---|---|
| `/usr/local/bin/vcrx` | the server |
| `/etc/vcrx/` | your settings: `vcrx.env` and `vcrx.yaml` |
| `/var/lib/vcrx/` | the database and its backups |
| `/var/cache/vcrx/` | files it can make again |
| `vcrx` | a system user that cannot log in, which runs the service |

The service sees the whole system as read-only and writes only its data and cache folders.

## Your media

The `vcrx` user must be able to read it. Check with `sudo -u vcrx ls /path/to/media`. If that is refused, give `vcrx` the group that owns the files (`sudo usermod -aG <group> vcrx`), then `sudo systemctl restart vcrx`.

Libraries can be under `/srv`, `/media` or `/mnt`. For another folder, add it to `VCRX_MEDIA_ROOTS` in `/etc/vcrx/vcrx.env` and restart.

## Commands

```bash
systemctl status vcrx
journalctl -u vcrx -f
sudo -u vcrx sh -c 'set -a; . /etc/vcrx/vcrx.env; /usr/local/bin/vcrx user list'
```

The last line runs any command from the [CLI list](INSTALL.md#cli): change `user list`.

## Update

Download and check the new release as above, and run its `sudo ./install.sh`. It keeps your settings, stops the server, copies the database to `/var/lib/vcrx/backups/pre-update-<time>` and starts the new version. If something fails while the server is stopped, it starts the old version again. It first tries the new version on a copy of the database, and changes nothing if that fails. The copies are never deleted for you.

## Go back to an older version

An older server cannot open a newer database, so put the copy from before the update back first. Everything since that copy is lost.

```bash
sudo systemctl stop vcrx
sudo -u vcrx sh -c 'cd /var/lib/vcrx && mkdir newer && mv vcrx.db* newer/ && cp -p backups/pre-update-<time>/vcrx.db* .'
```

Then run `sudo ./install.sh` from the older release's folder.

## Remove

```bash
sudo ./install.sh --uninstall                 # keeps settings and database
sudo ./install.sh --uninstall --delete-data   # removes them too
```
