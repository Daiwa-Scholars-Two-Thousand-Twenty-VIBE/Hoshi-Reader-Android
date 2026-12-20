# Shiori fork seams

Shiori stays mergeable with upstream Hoshi Reader by keeping its code in its own places
and touching upstream files only through small, listed hooks. When an upstream merge
conflicts, this is the list of what Shiori changed in each upstream file and why.

Check the live list any time:

```sh
git fetch upstream
git diff --stat upstream/main -- . ':!docs' ':!tools/shiori-mokuro' ':!**/features/translation' ':!**/features/comic' ':!**/features/study' ':!**/features/news' ':!**/shiori' ':!**/strings_shiori.xml'
```

## Shiori-owned (never in upstream, never conflict)

| Path | What |
| --- | --- |
| `app/src/main/java/moe/antimony/hoshi/features/translation/` | Sentence translation (ML Kit offline, Claude / OpenRouter / custom AI) |
| `app/src/main/java/moe/antimony/hoshi/features/comic/` | CBZ / image folder / PDF reader, Mokuro, OCR |
| `app/src/main/java/moe/antimony/hoshi/features/study/` | Study sync: reading time and "Send to Captures" into the N2 drill's gist (`shiori-reading-log.json`, `shiori-captures.json`), its settings screen and daily WorkManager job |
| `app/src/main/java/moe/antimony/hoshi/features/news/` | Daily NHK news: reads NHK ONE's RSS feeds (headlines and leads only), writes one EPUB 3 issue per day, imports it through `BookshelfRepository.importBook` onto the ニュース shelf, keeps the last 3 issues (deletes only books in its own ledger whose folder, id and `shiori-nhk-news-<date>.epub` file still match, and not one opened in the last 12 hours), its settings screen, daily WorkManager job and app-foreground check |
| `app/src/main/java/moe/antimony/hoshi/shiori/` | Shiori Hilt bindings, preview APK names, `KeystoreTextCipher` (Keystore AES-GCM shared by translation keys and the study-sync token), other glue |
| `tools/shiori-mokuro/` | Legion CLI: runs Mokuro (CPU) on a manga volume and packs a `.cbz` with the `.mokuro` embedded for Shiori's comic import |
| `app/src/main/res/values*/strings_shiori.xml` | All Shiori UI text (English + Simplified Chinese) |
| `app/shiori.gradle` | Package name, app label, R8 settings, `shioriMinified` build type (minified, debug-signed, for the smoke test), test build type, extra dependencies |
| `app/shiori-proguard-rules.pro`, `app/shiori-minified-test-rules.pro`, `app/shiori-test-proguard-rules.pro` | R8 rules: Shiori's own (release), test-runner keeps (`shioriMinified` only), the test APK's |
| `.github/workflows/shiori-release.yml` | Signed, R8-minified Shiori releases from `vX.Y.Z-shiori.N` tags, after the minified smoke test passes |
| `.github/workflows/upstream-watch.yml` | Weekly upstream merge onto `upstream-sync` + tracking issue |
| `.github/workflows/shiori-smoke.yml`, `tools/shiori-smoke-run.sh` | Emulator smoke test (debug on every push to `main`; minified before releases) |
| `app/src/androidTest/java/moe/antimony/hoshi/shiori/` | The smoke test itself (UI Automator, no network) |
| `.github/workflows/shiori-preview.yml`, `tools/shiori-publish-preview.py` | Signed rolling preview prerelease after each green push to `main` |
| `tools/shiori_version.py`, `tools/tests/test_shiori_*.py` | Release and preview versionName/versionCode, and their tests |
| `baselineprofile/` | Baseline Profile generator module (`./gradlew :app:generateReleaseBaselineProfile -PreleaseAbi=x86_64` with an emulator running) |
| `app/src/release/generated/baselineProfiles/` | The generated profile (upstream's hand-written one in `app/src/release/baselineProfiles/` stays untouched) |
| `docs/SHIORI_*.md`, `docs/images/shiori/` | Shiori docs and images |

## Hooks in upstream files

Resolve conflicts by taking upstream's version and re-adding the Shiori hook.

| Upstream file | Shiori change |
| --- | --- |
| `README.md` | Fully Shiori's. `merge=ours` in `.gitattributes` (needs `git config merge.ours.driver true`) |
| `app/build.gradle.kts` | One line at the end: `apply(from = "shiori.gradle")` |
| `settings.gradle.kts` | `include(":baselineprofile")` |
| `build.gradle.kts` (root) | `id("androidx.baselineprofile") version "1.5.0" apply false` |
| `res/values*/strings.xml` | `app_name` = Shiori; `about_update_check_github` says Shiori |
| `res/drawable/ic_launcher_*.xml`, `ic_stat_hoshi.xml` | 栞 icon |
| `navigation/AppRoute.kt` | `ComicReaderRoute` (sealed interface, cannot live elsewhere) |
| `navigation/AppShell.kt` | `openComic()`, the comic reader route, `onOpenComic` pass-through, Shiori issue URL |
| `navigation/MainShellSceneDecorator.kt` | The comic reader route counts as Books tab |
| `features/bookshelf/BookshelfView.kt` | One library (about 25 lines, all marked `// Shiori`): `onOpenComic` parameter, `rememberComicShelfState`, the "Manga & PDFs" shelf line in the home grid, `emptyLibrary` also checks comics, the file and folder importers route comic picks through `ComicShelfState` (the folder importer's EPUB call is wrapped in an `importEpubs` lambda), and the picker MIME types add `ComicImportRouting.pickerMimeTypes`. Logic lives in `features/comic/ComicShelf*.kt` and `ComicImportRouting.kt` |
| `di/HoshiBindingsModule.kt` | One line: `StatisticsRepository` is bound to `shiori/ShioriStatisticsRepository`, which wraps upstream's `AndroidStatisticsRepository` and adds manga reading sessions (`Comics/statistics/`) |
| `features/dictionary/ProcessTextLookupActivity.kt` | Manga mining (2 lines, marked `// Shiori`): `rememberComicMiningContext()` reads the comic reader's intent extras, and the first popup goes through `ComicLookupExtras.applyTo` so a mined card gets the bubble as `{sentence}`, the book title as `{document-title}` and the cropped bubble as `{book-cover}`. Logic lives in `features/comic/ComicAnkiMining.kt` |
| `features/backup/HoshiBackupRepository.kt` | Manga in Books backups (3 lines, marked `// Shiori`): a `ComicBackup` constructor parameter (defaults to `ComicBackup.standalone(filesDir, ioDispatcher)` for the file-only constructors), one call after `exportBooksFolder` and one after `reconcileRestoredBookMetadata`. The comic library travels as one regular root-level file (`shiori_comics.zip`, entry comment `moe.antimony.hoshi.shiori.comics.v1`), so upstream builds restore the EPUBs and leave that file in `Books/`. Logic lives in `features/comic/ComicBackup.kt` |
| `features/settings/AdvancedSettingsView.kt` | Sentence Translation, Study Sync and NHK News rows, their destinations, the `Study` and `News` icons (each marked `// Shiori`) |
| `HoshiApplication.kt` | One line in `onCreate`: `features.news.NewsStartup.register(this)` (schedules the daily NHK news job and registers the app-foreground check) |
| `docs/CHANGELOG.md` | NHK News line in `[Unreleased]` → Added. On conflict keep upstream's lines and re-add ours |
| `features/reader/ReaderWebView.kt` | Translation view model, `TranslateSentence` bridge message, translation sheet (its callbacks, including `onRevealTranslation` for "Try first", and `captureSource = book.title` for Send to Captures) |
| `features/reader/ReaderLookupPopupBridge.kt`, `ReaderLookupPopupLayer.kt` | `translateVisible` / `translateAvailable` flags, `translateSentence` message |
| `features/dictionary/LookupPopupStack.kt`, `DictionarySearchView.kt`, `ProcessTextLookupActivity.kt` | Pass-through of the translate flag |
| `assets/hoshi-web/popup/reader-popup-host.js` (+ `icons/translate.svg`) | Translate button in the popup action bar |
| `features/update/GitHubReleaseUpdateRepository.kt` | Shiori repo URL, `-shiori.N` versions, `Shiori-v*.apk` assets |
| `features/update/GitHubPreviewRepository.kt`, `AboutView.kt`, `BuildCommit.kt` | Shiori repo URLs; preview APK names come from `shiori/ShioriPreviewAssets.kt` (one line + import) |
| `tools/publish-preview.py` | `APK_PREFIX`, `APK_ABIS`, `RELEASE_NAME` constants instead of literals, so `tools/shiori-publish-preview.py` can reuse it |
| `.github/workflows/android-ci.yml` | Uploads the `shiori-apk` artifact; Gradle heap 6 GB + Kotlin daemon 3 GB (the 4 GB heap ran out in `:app:packageDebug`) |
| `.github/workflows/release-apk.yml` | Gated to the upstream repo (Shiori uses `shiori-release.yml`) |
| Tests: `AdvancedSettingsRowsTest` (Study Sync and NHK News rows), `MainShellSceneDecoratorTest`, `GitHubReleaseUpdateRepositoryTest`, diagnostics tests, `reader-popup-host.test.mjs` | Match the hooks above (`tools/tests/test_publish_preview.py` passes unchanged) |

Keep this table current when adding a hook. A new hook in an upstream file is the last
resort: prefer a Shiori-owned file plus a one-line call.

## Upstream code Shiori calls (no edits, but a rename breaks the build)

| Upstream symbol | Used by |
| --- | --- |
| `ReaderSettingsRepository`, `ReaderSettings` (`volumeKeysTurnPages`, `reverseVolumeKeyDirection`, `pageSwipeThresholdPx`) | Comic reader: page keys, volume keys and swipes follow Hoshi's EPUB settings |
| `readerHardwareKeyEventForKeyEvent`, `ReaderSwipeGestureTracker`, `readerNavigationDirectionForSwipe` | `features/comic/ComicReaderInput.kt` |
| `ReaderBottomPanel`, `ReaderSheetSliderRow`, `ReaderSheetSwitchRow`, `LocalHoshiEInkMode` | Comic reader sheets and e-ink mode |
| `BookshelfSectionHeader`, `BookCoverCard`, `BookCoverSource`, `BookActionItem`, `BookImportItem`, `bookshelfProgressText`, `MainShellLayoutSpec`, `BookshelfCoverMode`, `BookSortOption`, `HoshiMenuPopup`, `HoshiMenuGroup`, `SafImportDirectoryScanner` | `features/comic/ComicShelf*.kt` (the Manga & PDFs shelf and import routing) |
| `ReaderStatisticsTracker`, `ReaderStatisticsClock`, `ReadingSession(s)`, `StatisticsDay`, `Timestamped`, `isReaderMatchableCodePoint` | `features/comic/ComicReadingStatistics.kt`, `ComicStatisticsStore.kt` (manga sessions use upstream's tracker and file format) |
| `StatisticsRepository`, `AndroidStatisticsRepository`, `StatisticsSnapshot`, `StatisticsDayAggregate`, `StatisticsBookContribution`, `StatisticsBookRecords` | `shiori/ShioriStatisticsRepository.kt` |
| `ProcessTextLookupActivity`, `LookupPopupItem`, `LookupPopupState`, `AnkiMiningContext` (`sentence`, `sentenceOffset`, `documentTitle`, `coverPath`) | `features/comic/ComicAnkiMining.kt` (manga cards go through Hoshi's own Anki pipeline and field mapping) |
| `HoshiBackupRepository` (Books export and restore flow), `remapBooksRestoreEntryName` | `features/comic/ComicBackup.kt` |
| `BookStatisticsStore.loadSnapshot()`, `StoredBookStatistics.days`, `StatisticsDay`, `ReadingSession` | `features/study/StudySyncService.kt` (`HoshiReadingSessionsSource`): per-session reading time for the reading log |
| `StaticSettingsDetailScaffold`, `GroupCard`, `GroupDivider`, `SectionTitle`, `HoshiButton` | Study Sync and NHK News settings screens |
| `BookshelfRepository.importBook`, `createShelf`, `deleteBook`; `BookRepository.loadBookEntry`, `loadAllBooks`, `loadMetadata`; `BookMetadata.epub` | `features/news/NhkNewsService.kt` (`BookshelfNewsLibrary`): news issues are normal library books. Import relies on Hoshi keeping one book per title (an existing title returns the existing book) |
| `EpubBookParser`, `readPackedEpubAuthor` | `NewsEpubWriterTest` checks issues parse as Japanese books by NHK |
