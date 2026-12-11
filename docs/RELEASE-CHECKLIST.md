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
- [ ] The release is a tag on `main` (`git tag vX.Y.Z && git push origin vX.Y.Z`) and its `release` workflow
      passed: the image is on ghcr.io, labelled with the version, with an SBOM and build provenance, and its
      `Image pulls without a login` job passed (a server pulls without a login; a new package starts private).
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

Across a schema change, rolling back means putting back the database from before the deploy: everything written
since is lost. That includes watch progress, invites minted and devices revoked, so a device revoked after the
deploy works again until it is revoked again. When the data since matters, roll forward with a fix instead.

1. Write down what will have to be redone: devices revoked, invites minted, settings changed since the deploy.
2. Stop the container: `docker compose stop vcrx` in `deploy/`.
3. Only if the deploy ran a migration (`deploy.sh` printed `schema version N -> M`): copy
   `data/config/backups/vcrx-pre-migrate-v<N>-*.db` over `data/config/vcrx.db` and delete the `-wal` and `-shm` files
   beside it.
4. Take out of `vcrx.yaml` any key the previous version does not know: its parser refuses unknown keys, and the
   old binary would not start.
5. `deploy/deploy.sh --force --release <previous version>` (from cypher: `ssh nix1-deploy vcrx-deploy --force
   --release vX.Y.Z`). `--force` is needed because the server is stopped, so the "is anyone watching" check cannot
   sign in. It pulls that image, dry-runs its migrations and records it in `.env`. A build deployed without
   `--release` has nothing to roll back to but a release, which is why deploys go by release.
6. Check the served version, `/readyz` and the smoke test, as above.

Drills:
- **2026-11-01:** step 3 on copies of real backups, never the live database. A pre-migration backup one schema version older started, migrated forward and kept every row.
- **2026-11-02:** step 5 on the live host with v0.1.0 and v0.2.0 (no migration between them).
- **2026-12-11:** the database half across a real migration (0029), on a copy of a schema-28 dev database. The new binary migrated it and left `pre-migrate-v28`. The old binary refused the migrated database ("refusing to run an older VCRX against a newer database"). After the restore, the old binary ran on the same rows, and the integrity check passed.

Not yet drilled: step 5 between two releases with a migration between them on the live host. v0.3.0 is the first release since v0.2.0.

## TV APK

- [ ] Built from `main` with `tv/build-apk.sh`, signed with the release key (not a throwaway key).
- [ ] `versionCode` is higher than the installed one (Android refuses a downgrade).
- [ ] Installed only when the TV is idle; nobody is watching.
- [ ] On the TV: sign in or stay signed in, play one direct and one converted title, seek, resume, captions, Back
      from the player, music stops on Home.

## Builds still to make reproducible

- ffmpeg in the image is Debian's, unpinned: a rebuild of the same commit can change playback behaviour.
- A host that runs `deploy.sh` without `--release` still builds its own image; releases are built once in CI.
- The released image is linux/amd64 only.
