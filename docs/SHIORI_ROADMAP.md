# Shiori roadmap: max it out, stay attached to Hoshi

*Written 10 Dec 2026. Repo: Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android (fork of HuangAntimony/Hoshi-Reader-Android).*

## Where things stand (checked 10 Dec 2026)

- Shiori is 0 commits behind upstream and 12 ahead.
- Upstream is very active: 44 commits from 9 Nov to 9 Dec 2026, 541 stars, and it merges outside pull requests (for example a Sasayaki Bluetooth fix from another contributor).
- Our own code is about 6,300 lines in two separate folders (`features/translation/`, `features/comic/`).
- We also edit **28 upstream files** (about 760 lines). These are where merge conflicts will come from. The worst ones:
  - `res/values/strings.xml` and `values-zh-rCN/strings.xml` (+84 / +82 lines in the middle of upstream's file)
  - `navigation/AppShell.kt` (+36), `reader/ReaderWebView.kt` (+34), `di/HoshiBindingsModule.kt` (+24)
  - `README.md` (rewritten), `build.gradle.kts`, the CI workflow, the popup JavaScript
- The manga reader is an island. It has no Anki mining, no reading stats, is not in backups, and ignores Hoshi's e-ink mode.
- Manga pages are decoded once at screen size (power-of-2 downscale, RGB_565). Zooming in stretches that bitmap, so small furigana and text go soft.
- Release APK was 62 MB unminified. Since the emulator smoke test (10 Dec 2026) R8 is on: about 43 MB for arm64.
- Upstream ships a small hand-written baseline profile (a startup speed-up file, 25 rules). Shiori adds a generated one (10 Dec 2026: about 36,000 rules from cold start, the main tabs, settings, Sentence Translation and the manga library).

## The rule that keeps us attached

**Every change is one of three kinds, in this order of preference:**

1. **Send it upstream.** If it is useful to all Hoshi users, open a PR to HuangAntimony. Once merged, it costs us nothing to maintain.
2. **Shiori-only, in our own folders.** Upstream files only get a one-line hook.
3. **Edit an upstream file.** Last resort. Keep it tiny and list it in `docs/SHIORI_FORK_SEAMS.md` so merges know where to look.

Never: our own EPUB renderer changes, renaming upstream packages, reformatting upstream files, or rewriting upstream features.

---

## Phase 0: make merging cheap (1 session, do first)

The goal is that a normal upstream merge has zero conflicts.

| Change | Why |
| --- | --- |
| Move all Shiori strings to new files `values/strings_shiori.xml` and `values-zh-rCN/strings_shiori.xml` | `strings.xml` is the biggest conflict risk; Android merges resource files automatically |
| One extension seam: a `ShioriExtensions` Hilt module that registers our routes, settings rows, bookshelf entry and popup button | Cuts the edits to `AppShell`, `AdvancedSettingsView`, `BookshelfView`, `HoshiBindingsModule` down to one line each |
| Move the popup JS changes into a separate `shiori-popup.js` loaded after upstream's script | Upstream's `reader-popup-host.js` changes often |
| `.gitattributes`: `README.md merge=ours` | Upstream README edits never conflict |
| Put Shiori Gradle changes in `app/shiori.gradle.kts`, applied with one line | Keeps `build.gradle.kts` close to upstream |
| Weekly sync, not only on releases: the watch job opens a **merge PR** every Monday when upstream has new commits, and CI runs on it | 44 commits a month is too many to merge in one go after a release |
| `docs/SHIORI_FORK_SEAMS.md`: every upstream file we touch and why | Fast conflict fixing |

## Phase 1: send upstream (ongoing, open an issue there first)

Ask the maintainer before writing code. A "no" just means it stays in Shiori.

1. **Extension point for the lookup popup bar** (a hook to add buttons). Small, generic. Lets our Translate button live outside their code.
2. **Sentence translation** (offline ML Kit + bring-your-own-key AI). Opt-in, off by default. Their issue list already asks for "more sentence context" on Anki cards.
3. **Baseline profile** for startup and scroll speed. Pure performance, no behavior change. Easy to accept.
4. **Comic/manga reader (CBZ, image folders, PDF pages, Mokuro).** Biggest win if accepted, because then the fork is almost empty. Pitch it after 1 to 3 land.
5. **Fixes we find on Boox** that are upstream bugs (e-ink, page-turn keys).

## Phase 2: speed on the Boox Go 7 (2 sessions)

| Change | Effect |
| --- | --- |
| **Sharp zoom:** tiled decoding with `BitmapRegionDecoder` when zoomed past 1x | Furigana and small text stay crisp; OCR crops get better |
| **Grayscale pages** on monochrome e-ink (decode to 8-bit gray) | About half the memory of RGB_565; more pages fit in the cache |
| **Stream pages from the CBZ** instead of reading the whole image into a byte array first | Lower memory peaks on big scans |
| **Onyx e-ink refresh control** (Boox SDK, loaded only on Boox, no-op elsewhere): fast mode for page turns and panning, full refresh every N pages | Less ghosting, faster turns. Shiori-only module |
| **Follow Hoshi's e-ink mode** in the manga reader (no animations, pure black/white UI) | Consistency |
| **Contrast and gamma slider** for manga pages | Grey scans become readable on e-ink |
| **Stream AI answers** (show text as it arrives) and **Claude prompt caching** for chapter context | Translation feels about 2x faster and costs less on repeat lookups |
| **Device smoke test in CI** (emulator: launch, open an EPUB, open a CBZ, run OCR on a test page) | Needed before turning R8 back on |
| **Turn R8 back on** once the smoke test passes | Smaller APK (estimate 30 to 40 MB, I have not measured this) and faster start |

## Phase 3: manga as good as novels (2 to 3 sessions)

1. **One library.** Manga and PDFs show on the main Bookshelf next to EPUBs, not on a separate screen. Do this through the seam or the upstream PR.
2. **Anki mining from manga:** sentence = the bubble text, picture = the cropped bubble, through Hoshi's existing Anki pipeline.
3. **Reading stats for manga:** time and characters read (Mokuro gives character counts) count in Hoshi's statistics.
4. **Backup covers manga:** library index, Mokuro files, page progress, and translation settings (not API keys).
5. **Reading quality:** two-page spreads in landscape, auto-crop of white margins (bigger text on a 7-inch screen), Hoshi's tap zones and page-turn keys.
6. **Mokuro on the Legion:** one command, `shiori-mokuro <volume>`, runs Mokuro and packs a `.cbz` with the `.mokuro` inside. No more raw volumes without bubble text. *Done 10 Dec 2026 ([tools/shiori-mokuro](../tools/shiori-mokuro/README.md)). The Legion has no NVIDIA GPU, so it runs on CPU (about 2 s a page on simple test pages). It prints where the file is; moving it to the Boox stays manual (Taildrop or USB).*

## Phase 4: tie it to the study system (1 session)

- **Hours log:** Shiori reading time (novels and manga) posts to the N2 drill's synced hours log. Hours are the main target number, and right now Boox reading is not counted. *Built 10 Dec 2026: Settings → Advanced → Study Sync writes `shiori-reading-log.json` into the drill's gist (per device, per day, per session so a session synced to two devices counts once); the drill shows it as its own "Shiori" column.*
- **"Try first" translation:** translation hidden until you tap; option to explain in simple Japanese instead of English.
- **Send to Captures:** long-press a sentence to append it to `STUDY_NOTES.md` through the existing card pipeline. *Built 10 Dec 2026: a button in the translation sheet and the manga text panel appends to `shiori-captures.json` in the gist; `pull_shiori_captures.py` on the Legion turns new ones into STUDY_NOTES entries.*

## Release channels

- **Stable** (`vX.Y.Z-shiori.N`): for Daiwa friends. Only after CI and the smoke test pass.
- **Preview** (every green `main` build): for you, through the preview channel Hoshi already has, pointed at Shiori (`shiori-preview.yml`, Settings → About → Get latest preview).

## What I would not do

- On-device manga OCR model (about 400 MB, slow on the Go 7). Mokuro on the Legion and AI vision cover it.
- Our own EPUB features inside upstream's reader. Propose them upstream instead.
- A full PDF reader (text selection, reflow). KOReader and NeoReader already do it well.

## Order and size

| Step | Sessions | Payoff |
| --- | --- | --- |
| Phase 0: cheap merges | 1 | Protects everything else |
| Phase 1: items 1 to 3 as upstream PRs | 1 | Smaller fork |
| Phase 2: Boox speed | 2 | Daily feel |
| Phase 3: manga at novel level | 2 to 3 | Manga becomes real study input |
| Phase 4: study tie-ins | 1 | Counts toward the hours target |
