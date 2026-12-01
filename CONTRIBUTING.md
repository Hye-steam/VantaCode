# Contributing

## One Repo, Four Products

This repository holds four products in separate branches with **no common
history** between them. Do not try to merge one product branch into another.

| Product | Branch | Tag prefix |
|---|---|---|
| VantaCode Desktop | `main` | `desktop-v` |
| VantaCode Android | `vantacode-android` | `v` (legacy; new tags should use `android-v`) |
| VantaGate Android | `vantagate-android` | `vantagate-v` |
| VantaGate Desktop | `vantagate-desktop` | `vantagate-desktop-v` |

The branch map is the source of truth: see
[docs/repo-guide.md](docs/repo-guide.md) before you start.

## Branches and Pull Requests

- Temporary work goes on `product/topic` branches, for example
  `desktop/fix-155` or `vantagate-android/fix-icon`. Never commit directly
  to `main` or a product branch.
- One PR per change, with a clear title and a short description of what
  changed and how it was tested. CI must be green before merging.
- Delete the branch after it is merged. Stale merged branches are removed
  in bulk; do not leave them lying around.
- Open an issue first for anything larger than a small fix, so work does
  not duplicate what is already in progress.

## Releases

- Tag, commit and branch must match before pushing a tag (see
  `docs/repo-guide.md` §3). A tag pointing at the wrong commit has
  happened before and is not fixed by moving the tag.
- After a release, update the download table in `README.md`,
  `DOWNLOADS.md`, `website/data.json` and `docs/repo-guide.md`. Do not
  rely on the Releases list alone. The sync workflows
  (`sync-downloads.yml`, `website.yml`) help, but check their result:
  they have raced the asset upload before.
- Desktop installers are built with Inno Setup (`packageExeZh`), in
  Simplified Chinese. WiX is no longer used.

## Workflow Files

`.github/workflows/` files cannot be pushed by the Muse GitHub App (no
Workflows permission, 403). Workflow changes must be applied in the web
UI, logged in as the repository owner, or by a maintainer with direct
push access.

## Reporting Bugs

Use the issue templates in `.github/ISSUE_TEMPLATE/`. Include the product
and version, steps to reproduce, expected vs actual behaviour, and logs
(`~/.vantacode/logs` on desktop). Screenshots help. Security issues go
through [SECURITY.md](SECURITY.md), not a public issue.
