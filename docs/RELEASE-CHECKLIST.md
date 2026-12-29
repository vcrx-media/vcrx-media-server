# Release checklist

For every server deploy and every TV APK. A box is ticked only when the step ran, not when it should have.

## Before merging to main

- [ ] Every check on the PR passed: `test` (race detector, OpenAPI drift, access walk), `web` (headless Chrome
      smoke), `image`, `gitleaks`, and `tv` when the TV app changed.
- [ ] A fix carries the regression test that fails without it, and the PR names the control.
- [ ] A new route has its probes in the access walk (404 probe, list probe, or a reasoned exemption).
- [ ] A new migration has the next free number on `main` and among open PRs (the loader refuses gaps).
- [ ] Public API, database behaviour, authentication or anything a user sees changed only on purpose, and the PR
      says so.

## Before deploying the server

- [ ] Nothing is playing (`deploy.sh` refuses; if its check cannot run it now refuses too, and `--force` is a
      deliberate choice).
- [ ] `appVersionName` in `tv/gradle.properties` and `android/gradle.properties` is the new version, merged before the tag
      (the `release` workflow refuses a tag they do not match).
- [ ] Before the tag, the last `android` and `tv` runs on `main` are green, not cancelled: a tag does not run them,
      and `build-apk.sh` runs the unit tests but not lint.
- [ ] The release is a tag on `main` (`git tag vX.Y.Z && git push origin vX.Y.Z`) and its `release` workflow
      passed: the image is on ghcr.io for linux/amd64 and linux/arm64, labelled with the version, with an SBOM and
      build provenance, and its `Image pulls without a login` job passed, and then `latest` and the `X.Y` tag moved to it. Neither moves backwards: if a higher `vX.Y.Z` tag exists that was never published and never will be, delete that tag and run the `Move the 0.x and latest tags` job again (a server pulls without a login; a new package starts private).
- [ ] Once v0.5.0 is out, the release workflow of v0.4.1 or older is never run again: a re-run uses
      its own tag's workflow file, and those still set `latest` directly.
- [ ] The release text names both image platforms, `linux/amd64` and `linux/arm64`: the Synology guide tells owners
      of ARM models to look for `linux/arm64` there.
- [ ] The release page holds the server downloads and their `SHA256SUMS.txt` (the workflow attaches them). **Append
      the app checksums to that file; never replace it,** or the server downloads lose theirs:
      `gh release download vX.Y.Z -p SHA256SUMS.txt`, then `shasum -a 256 vcrx-*.apk >> SHA256SUMS.txt`, then
      `gh release upload vX.Y.Z vcrx-*.apk SHA256SUMS.txt --clobber`.
      Servers that check for updates offer the apps only once both the files and their checksums are there, under
      exactly these names (`vcrx-tv-vX.Y.Z.apk`, `vcrx-phone-vX.Y.Z.apk`).
      After any re-run of the `GitHub release` job, append the app checksums again: the action replaces
      `SHA256SUMS.txt` with the server downloads alone.
- [ ] If `apiVersion` in `server/internal/api/handlers.go` changed: `API_VERSION` in `shared/.../update/UpdateOffer.kt` too, and
      `needs_server_api` in both manifests when the apps no longer work with older servers.
- [ ] The Mac install points at the release: `scripts/release-formula.sh vX.Y.Z`, then commit
      `Formula/vcrx.rb` in a pull request and merge it.
- [ ] The version running now is noted, so there is something to go back to.
- [ ] A migration is coming: the pre-migration backup will be written to `data/config/backups`; there is free space
      for another copy of the database.
- [ ] `deploy.sh` printed `migrations, integrity_check and foreign_key_check passed` before it restarted anything
      (its migration dry run on a copy of the live database; a failure stops the deploy with the old server up).
- [ ] Config keys added by this release go into `vcrx.yaml` only after the new binary is running (the parser
      refuses unknown keys, so the old binary would not start).

## After deploying the server

- [ ] The served version equals the commit just built (`/api/v1/server`).
- [ ] `/readyz` answers ok (it touches the database; `/healthz` does not).
- [ ] `scripts/smoke-api.sh` passes against the live server.
- [ ] The logs since start show no `converted stream failed`, no migration error, no scan aborted unexpectedly.

## Rolling back

A server refuses a database newer than itself. So going back past a migration means putting back an older copy of
the database, and **everything written after that copy was made is lost**: watch progress, new invites, changed
passwords and limits. A device revoked since then works again until it is revoked again, which is why the server
stays closed to clients until step 7. When the data since matters, roll forward with a fix instead.

`T` below is the release to go back to. Commands run on the host, in `deploy/`. Do steps 1 to 4 while the current
server is still up; nothing in them touches it.

1. **Compare schemas.** The live one is the `schema` number in the server's `starting` log line
   (`docker compose logs vcrx | grep '"starting"' | tail -1`). The target's is its highest migration number:
   `git ls-tree --name-only T ../server/internal/db/migrations/ | tail -1`. If they are equal, no database needs to go back:
   skip steps 2 and 5, and in step 4 rehearse on a copy of the newest backup.
2. **Pick the backup by the target's schema**, not by what the last deploy printed. In `data/config/backups` take the
   `vcrx-pre-migrate-v<N>-<time>.db` with the highest `N` that is not above the target's schema. The last deploy may
   have printed `29 -> 29` because an earlier local build already migrated; the copy needed is then an older one. No
   such file means there is no rollback to that release. The time in its name (UTC) is the moment everything after
   which is lost.
3. **Write down what must be redone** since that time. Access taken away comes first: devices revoked, lent tapes
   returned, friends' servers unlinked, users disabled, and passwords, PINs, limits and library access changed. Then
   invites made and libraries shared over DLNA. Read the migrations between the two schemas as well, because one can
   take access away by itself: going back below schema 29 gives kids' profiles their music and audiobook libraries
   back (`0029_kids_no_audio_by_default.sql`), so those must be unticked again for every kid's profile.
4. **Rehearse with the target's own binary**, on a copy. This checks the config as well as the database: the target
   refuses keys it does not know, and values too (v0.2.0 knows `kind` but refuses `kind: audiobook`).

   ```bash
   image=ghcr.io/vcrx-media/vcrx-media-server:X.Y.Z   # v0.1.0 and v0.2.0: ghcr.io/pete-builds/vcrx-media-server
   try=$(mktemp -d)
   cp data/config/backups/vcrx-pre-migrate-v<N>-<time>.db "$try/vcrx.db"
   cp data/config/vcrx.yaml "$try/vcrx.yaml"            # then edit this copy until the command below passes
   docker run --rm --network none --user "$(id -u):$(id -g)" -v "$try:/config" "$image" migrate
   ```

   It must end with `schema version N -> T's schema`. Run it as a user who can read the config folder. If
   `vcrx.yaml` names secret files in the config folder, copy those too. `deploy.sh` does its own dry run only for
   images that have `migrate-check` (v0.3.0 and later); for v0.2.0 it prints a warning and goes on, so this step is
   the only check. The folder holds a copy of the database: delete it when the rollback is done.
5. **Stop and restore.** `docker compose stop vcrx`. Move `data/config/vcrx.db`, `vcrx.db-wal` and `vcrx.db-shm`
   aside together (the way forward again, if this goes wrong), then copy the chosen backup to `data/config/vcrx.db`
   with the same owner.
6. **Start it closed to clients.** Stop the reverse proxy if there is one (`docker compose stop` in `deploy/caddy`):
   it reaches the server over loopback, so the next line does not shut it out. Put the edited `vcrx.yaml` in place, set
   `VCRX_BIND=127.0.0.1` in `.env`, and run `./deploy.sh --force --release T`. `--force` is needed because the server is
   stopped, so the "is anyone watching" check cannot sign in. Nothing but the host itself can connect now. DLNA is the
   exception: when it is on, it opens its own port on the home network, with the shared libraries the backup had.
7. **Redo step 3's list**, revocations first, from the host or through a tunnel (`ssh -L 3750:127.0.0.1:3750 HOST`,
   then `http://localhost:3750`). Go on only when Settings > Devices shows every device on the list as revoked, Settings >
   Friends no longer lists an unlinked server you watched and shows one that watched yours as Revoked, returned tapes
   show as returned, Settings > Users shows each profile's libraries and limits as they were, and every changed
   password and PIN is set again.
8. **Open it.** Put `VCRX_BIND` back in `.env`, `docker compose up -d --no-build`, start the reverse proxy, then check
   the served version, `/readyz` and the smoke test, as above.

A build deployed without `--release` has nothing to roll back to but a release, which is why deploys go by release.

Drills:

- **2026-11-01:** a restore on copies of real backups, never the live database. A pre-migration backup one schema
  version older started, migrated forward and kept every row.
- **2026-11-02:** `deploy.sh --release` on the live host between v0.1.0 and v0.2.0 (no migration between them).
- **2026-12-11:** the database half across one real migration (0029), on a copy of a schema-28 dev database.
- **2026-12-24:** v0.3.0 back to v0.2.0 across eleven migrations (schema 29 to 18), with the released images on
  throwaway data, started with `docker run` rather than `deploy.sh`. v0.2.0 refused the schema 29 database and refused
  `kind: audiobook`; the rehearsal then passed. After the restore a device revoked under v0.3.0 was signed in again,
  while the port was closed to everything outside the container. Revoked again and opened, it got 401 and another device
  still got 200.

Not yet drilled: the whole list on the live host, between two releases with a migration between them.

## TV APK

- [ ] Built from `main` with `tv/build-apk.sh`, signed with the release key (not a throwaway key).
- [ ] For a release: the TV and phone APKs are built from the tagged commit, each signer matches the last release's app,
      and `vcrx-tv-<version>.apk` and `vcrx-phone-<version>.apk` are attached to the GitHub release, their checksums
      appended to its `SHA256SUMS.txt`.
      Never the debug APKs.
- [ ] `versionCode` is higher than the installed one (Android refuses a downgrade).
- [ ] Installed only when the TV is idle; nobody is watching.
- [ ] On the TV: sign in or stay signed in, play one direct and one converted title, seek, resume, captions, Back
      from the player, music stops on Home.

## Builds still to make reproducible

- ffmpeg in the image is Debian's, unpinned: a rebuild of the same commit can change playback behaviour.
- A host that runs `deploy.sh` without `--release` still builds its own image; releases are built once in CI.
