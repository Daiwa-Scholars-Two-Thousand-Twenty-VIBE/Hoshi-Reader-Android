# Shiori fork seams

Shiori stays mergeable with upstream Hoshi Reader by keeping its code in its own places
and touching upstream files only through small, listed hooks. When an upstream merge
conflicts, this is the list of what Shiori changed in each upstream file and why.

Check the live list any time:

```sh
git fetch upstream
git diff --stat upstream/main -- . ':!docs' ':!**/features/translation' ':!**/features/comic' ':!**/shiori' ':!**/strings_shiori.xml'
```

## Shiori-owned (never in upstream, never conflict)

| Path | What |
| --- | --- |
| `app/src/main/java/moe/antimony/hoshi/features/translation/` | Sentence translation (ML Kit offline, Claude / OpenRouter / custom AI) |
| `app/src/main/java/moe/antimony/hoshi/features/comic/` | CBZ / image folder / PDF reader, Mokuro, OCR |
| `app/src/main/java/moe/antimony/hoshi/shiori/` | Shiori Hilt bindings and other glue |
| `app/src/main/res/values*/strings_shiori.xml` | All Shiori UI text (English + Simplified Chinese) |
| `app/shiori.gradle` | Package name, app label, minify switch, extra dependencies |
| `.github/workflows/shiori-release.yml` | Signed Shiori releases from `vX.Y.Z-shiori.N` tags |
| `.github/workflows/upstream-watch.yml` | Weekly upstream merge onto `upstream-sync` + tracking issue |
| `docs/SHIORI_*.md`, `docs/images/shiori/` | Shiori docs and images |

## Hooks in upstream files

Resolve conflicts by taking upstream's version and re-adding the Shiori hook.

| Upstream file | Shiori change |
| --- | --- |
| `README.md` | Fully Shiori's. `merge=ours` in `.gitattributes` (needs `git config merge.ours.driver true`) |
| `app/build.gradle.kts` | One line at the end: `apply(from = "shiori.gradle")` |
| `res/values*/strings.xml` | `app_name` = Shiori; `about_update_check_github` says Shiori |
| `res/drawable/ic_launcher_*.xml`, `ic_stat_hoshi.xml` | 栞 icon |
| `navigation/AppRoute.kt` | `ComicLibraryRoute`, `ComicReaderRoute` (sealed interface, cannot live elsewhere) |
| `navigation/AppShell.kt` | `openComicLibrary()`, the two comic routes, `onOpenComics` pass-through, Shiori issue URL |
| `navigation/MainShellSceneDecorator.kt` | Comic routes count as Books tab |
| `features/bookshelf/BookshelfView.kt`, `BookshelfHomeControls.kt` | `onOpenComics` parameter and the "Open Manga & PDFs" menu item |
| `features/settings/AdvancedSettingsView.kt` | Sentence Translation settings row and destination |
| `features/reader/ReaderWebView.kt` | Translation view model, `TranslateSentence` bridge message, translation sheet (its callbacks, including `onRevealTranslation` for "Try first") |
| `features/reader/ReaderLookupPopupBridge.kt`, `ReaderLookupPopupLayer.kt` | `translateVisible` / `translateAvailable` flags, `translateSentence` message |
| `features/dictionary/LookupPopupStack.kt`, `DictionarySearchView.kt`, `ProcessTextLookupActivity.kt` | Pass-through of the translate flag |
| `assets/hoshi-web/popup/reader-popup-host.js` (+ `icons/translate.svg`) | Translate button in the popup action bar |
| `features/update/GitHubReleaseUpdateRepository.kt` | Shiori repo URL, `-shiori.N` versions, `Shiori-v*.apk` assets |
| `features/update/GitHubPreviewRepository.kt`, `AboutView.kt`, `BuildCommit.kt` | Shiori repo URLs; upstream preview channel hidden |
| `.github/workflows/android-ci.yml` | Uploads the `shiori-apk` artifact |
| `.github/workflows/release-apk.yml` | Gated to the upstream repo (Shiori uses `shiori-release.yml`) |
| Tests: `AdvancedSettingsRowsTest`, `MainShellSceneDecoratorTest`, `GitHubReleaseUpdateRepositoryTest`, diagnostics tests, `reader-popup-host.test.mjs` | Match the hooks above |

Keep this table current when adding a hook. A new hook in an upstream file is the last
resort: prefer a Shiori-owned file plus a one-line call.

## Upstream code Shiori calls (no edits, but a rename breaks the build)

| Upstream symbol | Used by |
| --- | --- |
| `ReaderSettingsRepository`, `ReaderSettings` (`volumeKeysTurnPages`, `reverseVolumeKeyDirection`, `pageSwipeThresholdPx`) | Comic reader: page keys, volume keys and swipes follow Hoshi's EPUB settings |
| `readerHardwareKeyEventForKeyEvent`, `ReaderSwipeGestureTracker`, `readerNavigationDirectionForSwipe` | `features/comic/ComicReaderInput.kt` |
| `ReaderBottomPanel`, `ReaderSheetSliderRow`, `ReaderSheetSwitchRow`, `LocalHoshiEInkMode` | Comic reader sheets and e-ink mode |
