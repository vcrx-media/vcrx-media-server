# VCRX on a Synology NAS

For DSM 7.2 with Container Manager, on a model that Container Manager runs on. Intel and AMD models work with every release. ARM models need a release that has an `arm64` image (the release page says `linux/arm64`).

**Not yet tried on a real Synology.** The compose file has been run with Docker on a Mac. Every DSM screen below, the folder permissions and the user numbers come from how DSM and Docker work, not from a test.

A Synology processor is slow at converting video. Files your device can play as they are play fine; a film that has to be converted may stutter.

## 1. A user for VCRX

In **Control Panel > User & Group**, create a user `vcrx` with a long password. Give it **Read only** on the shared folders that hold your media, and **No access** to the others. It needs no applications.

Its numbers: turn on **Control Panel > Terminal & SNMP > Enable SSH service**, run `ssh <your-admin-user>@<nas-address> id vcrx`, and turn SSH off again. Note `uid` and the `gid` of `users`, for example `uid=1027 gid=100`. The compose file has `SET_UID` where that `uid` goes.

## 2. Folders

In **File Station**, in the `docker` shared folder, create `vcrx`, and in it `config` and `cache`. Right-click `vcrx` > **Properties > Permission > Create**: user `vcrx`, **Read and Write**, applied to this folder, sub-folders and files.

## 3. The project

1. Download [compose.yaml](../packaging/synology/compose.yaml) and change the lines marked `CHANGE`: the version, the user numbers, the memory limit, the time zone and your media folders. A folder's full path is in File Station under **Properties > Location**.
2. In **Container Manager > Project > Create**: name `vcrx`, path `/volume1/docker/vcrx`, source **Upload compose.yaml**. Finish the wizard and let it start.
3. Open `http://<nas-address>:3750/` from your home network, create the admin account at once (until then anyone on your network can), and add your libraries in **Settings > Libraries** from `/media`.

If the DSM firewall is on, allow TCP 3750. If port 3750 is taken, change `VCRX_PORT`. Never forward the port on your router; see [internet access](INTERNET-ACCESS.md).

If a library shows no files, the `vcrx` user cannot read the folder: check step 1.

## Update

1. **Project > vcrx > Action > Stop.**
2. In File Station, copy `docker/vcrx/config` somewhere safe.
3. **YAML Configuration:** change the version, save, and **Build**.

An older version cannot open a database a newer one has changed. To go back, stop the project, put your copy of `config` back, set the old version and build.

## Backups

Include `docker/vcrx/config` in Hyper Backup. It holds the database and your settings. The server writes a consistent copy of the database to `config/backups` every night and before each change of its format; restore from those rather than from `vcrx.db` as it was copied while running. The `cache` folder needs no backup. To restore: stop the project, delete `vcrx.db`, `vcrx.db-wal` and `vcrx.db-shm` from `config`, copy a backup there as `vcrx.db`, and start it.
