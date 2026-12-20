<div align="center">

<img src="docs/images/shiori/hero-banner.jpg" alt="Shiori — Japanese Immersion Reader for Android and Boox E-Ink" width="100%">

<br />

[![Download Latest APK](https://img.shields.io/badge/Download-Shiori%20APK-111111?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android/releases/latest)
[![Android CI](https://github.com/Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android/actions/workflows/android-ci.yml/badge.svg)](https://github.com/Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android/actions/workflows/android-ci.yml)
![Platform](https://img.shields.io/badge/Android-8.0%2B%20%7C%20Boox%20E--Ink-555555)
![License](https://img.shields.io/badge/License-GPLv3-blue)

**Shiori (栞)** is an open-source Japanese immersion reader for **Android & Onyx Boox E-Ink** devices — a customized fork of [Hoshi Reader Android](https://github.com/HuangAntimony/Hoshi-Reader-Android) adding **contextual AI + offline full-sentence translation** for EPUBs and a full **CBZ / PDF / JPG-folder manga reader** with **`.mokuro`**, **offline ML Kit OCR**, **Claude / OpenRouter Vision OCR**, and **inline Yomitan lookup**.

[Download APK](https://github.com/Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android/releases/latest) · [Quick Start](#quick-start-2-minutes) · [What Shiori Adds](#what-shiori-adds-on-top-of-hoshi-reader) · [Boox E-Ink Tips](#boox-e-ink-tips) · [Upstream Attribution](#attribution)

</div>

---

## Feature Showcase

> *UI previews of Shiori's E-Ink monochrome extensions (left to right: EPUB Sentence Translation, Zoomed Manga OCR + Yomitan, Manga & PDFs Library).*

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/images/shiori/feature-sentence-translation.png" alt="Shiori EPUB Sentence Translation" width="100%">
      <br />
      <sub><strong>EPUB Sentence Translation</strong><br />Contextual AI + Grammar Notes + Offline ML Kit</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/shiori/feature-manga-ocr.jpg" alt="Shiori Manga OCR and Yomitan Lookup" width="100%">
      <br />
      <sub><strong>Manga &amp; PDF OCR + Yomitan</strong><br />Drag-a-box ML Kit &amp; Vision AI + Tap-a-word Lookup</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/shiori/feature-manga-library.png" alt="Shiori Manga and PDFs Library" width="100%">
      <br />
      <sub><strong>CBZ, PDF &amp; JPG Folder Library</strong><br />Auto-paired <code>.mokuro</code> Sidecars &amp; Series Import</sub>
    </td>
  </tr>
</table>

<details>
<summary><strong>Core Hoshi Reader screenshots</strong> (Bookshelf, Yomitan Popup, E-Ink Mode, Anki Mining, Audiobooks, Stats)</summary>
<br />
<table>
  <tr>
    <td><img src="docs/images/readme/bookshelf.jpg" alt="Bookshelf" width="100%"></td>
    <td><img src="docs/images/readme/reader-lookup-popup.jpg" alt="Reader lookup popup" width="100%"></td>
    <td><img src="docs/images/readme/reader-dark-theme.jpg" alt="Dark reader" width="100%"></td>
    <td><img src="docs/images/readme/reader-eink-mode.jpg" alt="E-ink reader" width="100%"></td>
  </tr>
  <tr>
    <td><img src="docs/images/readme/sasayaki-audiobook.jpg" alt="Sasayaki audiobook" width="100%"></td>
    <td><img src="docs/images/readme/reader-statistics.jpg" alt="Reader statistics" width="100%"></td>
    <td><img src="docs/images/readme/reader-highlights.jpg" alt="Reader highlights" width="100%"></td>
    <td><img src="docs/images/readme/dictionary-recursive-lookup.jpg" alt="Dictionary recursive lookup" width="100%"></td>
  </tr>
  <tr>
    <td><img src="docs/images/readme/reader-appearance-settings.jpg" alt="Reader appearance settings" width="100%"></td>
    <td><img src="docs/images/readme/dictionary-management.jpg" alt="Dictionary management" width="100%"></td>
    <td><img src="docs/images/readme/anki-card-settings.jpg" alt="Anki card settings" width="100%"></td>
    <td><img src="docs/images/readme/sync-settings.jpg" alt="Sync settings" width="100%"></td>
  </tr>
</table>
</details>

---

## Quick Start (2 Minutes)

1. **Install the APK:** Grab the latest `Shiori-*.apk` from **[GitHub Releases](https://github.com/Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android/releases/latest)** directly on your Boox or Android device and tap to install.
   - Installs side-by-side as **Shiori** (`moe.antimony.hoshi.shiori`), so it won't overwrite an existing Hoshi Reader install.
   - **Had `v1.5.0-shiori.1` or `.2`?** Those test builds were signed with a throwaway key, so Android refuses to update them ("conflicts with an existing package"). Back up first (**Settings → Advanced → Backup → Books** and **Dictionaries**), uninstall, install the new APK, then restore. This is a one-time step: every release from `v1.5.0-shiori.3` on is signed with the same permanent key and updates in place.
2. **Add a Yomitan Dictionary:** Open **Settings → Dictionaries** and import or download a Japanese dictionary (e.g., JMdict, Jitendex, pitch accent, frequency).
3. **Set Up Translation & Vision OCR:** Go to **Settings → Advanced → Sentence Translation**:
   - Tap **Download offline model (~30 MB)** for instant, completely offline Japanese → English translations.
   - *(Optional, recommended)* Choose **Claude API** (default `claude-haiku-5-5`) or **OpenRouter** (default `google/gemini-3.8-flash`), paste your own API key (encrypted on-device with Android Keystore), tap **Save key**, and hit **Test AI connection**.
4. **Import Books & Manga:**
   - **EPUB light novels:** Tap **`+`** on Bookshelf → **Import Files** or **Import Folder**.
   - **Manga & PDFs (`.cbz`, `.pdf`, or folders of `.jpg`/`.png`/`.webp`):** Tap **`+`** on Bookshelf → **Open Manga & PDFs**, then tap the **folder icon** (for a volume of loose JPGs or a whole series folder) or **`+`** (for `.cbz`, `.pdf`, or multi-selected images).

---

## Updates

- **In the app:** Shiori checks this repo's GitHub Releases once a day (toggle: **Settings → Behavior → Automatically Check for Updates**). When a new version is out it offers to download it; tap **Install** and Android updates Shiori in place, keeping your books, dictionaries and keys. You can also check by hand in **Settings → About**.
- **Preview builds (for testing new features):** every push to `main` that passes CI and the emulator smoke test becomes a signed **preview** prerelease (`Shiori-preview-<commit>-…-arm64-v8a.apk`). Install it from **Settings → About → Get latest preview**. Previews are signed with the same key as releases, so they install over a release and keep your data; only the newest preview is kept. The normal update check ignores previews.
- **Upstream Hoshi Reader:** Shiori is a fork, so upstream releases do not arrive by themselves. A weekly GitHub Action watches upstream and opens an issue here when a new Hoshi version is out, saying whether it merges cleanly. After it is merged, a `vX.Y.Z-shiori.N` tag publishes a new signed Shiori release.
- **Versions:** `1.5.0-shiori.3` means upstream Hoshi `1.5.0` plus Shiori build 3. Its Android version code is `(major × 10000 + minor × 100 + patch) × 100 + build`, so `v1.5.0-shiori.3` is `1050003`.
- **Preview version codes:** a preview reuses the newest release's name and code (a preview built after `v1.5.0-shiori.3` is `1.5.0-shiori.3`, code `1050003`; the About page shows its commit). Android installs an APK with an equal code over the old one, so a preview installs over that release, a newer preview installs over a preview, and the next release (`v1.5.0-shiori.4` = `1050004`, or `v1.6.0-shiori.1` = `1060001`) always has a higher code and installs over any preview. To go back from a preview to the release with the same number, install that release's APK from GitHub Releases by hand (the app treats them as the same version). The math lives in [`tools/shiori_version.py`](tools/shiori_version.py).
- **CI test builds** (the `shiori-apk` artifact on each Actions run) install separately as **Shiori Debug**, so they never block a real release.

---

## What Shiori Adds on Top of Hoshi Reader

| Feature | How it works in Shiori |
| --- | --- |
| **EPUB Sentence Translation** | Tap any word while reading → tap the **Translate** button in the lookup popup bar. Shows both **contextual AI translation** (with surrounding sentences from the chapter so omitted subjects/tone stay accurate + 1–3 concise grammar & nuance bullets) and **offline ML Kit translation**, backed by a durable offline cache. |
| **BYOK AI Providers** | Supports **direct Anthropic Claude API** (`claude-haiku-5-5`, `claude-sonnet-5-5`, `claude-opus-5-5`), **OpenRouter** (`google/gemini-3.8-flash`, `google/gemini-4-hydrogen`, `anthropic/claude-haiku-5.5`, `anthropic/claude-sonnet-5.5`), or any custom OpenAI-compatible/LAN endpoint — each with its own Android Keystore AES-256-GCM encrypted key slot. |
| **CBZ, PDF & JPG Folder Reader** | Read `.cbz`/`.zip` (including Japanese **Shift-JIS** archives), `.pdf` textbooks/novels, and **loose `.jpg`/`.png`/`.webp` folders** (single volume OR multi-volume series folders) with natural numeric sorting, cover thumbnails, saved progress, RTL/LTR toggle, Fit Page / Fit Width panning, and hardware page-turn buttons. |
| **`.mokuro` Sidecar Support** | Auto-extracts embedded `.mokuro` inside `.cbz` files, auto-pairs sibling `Vol 01.mokuro` files when importing folders, or lets you attach `.mokuro` from any book's `⋮` menu. Speech-bubble tap targets stay pixel-locked across pan & zoom, and neighboring bubbles are sent as AI translation context. |
| **Zoomed Drag-Box OCR** | Works on any CBZ, JPG, or PDF page even without `.mokuro`. Tap the floating crop icon (zoom in 2× on tiny text if you want!), drag a box around a bubble or paragraph: **offline ML Kit Japanese OCR** runs instantly (handling vertical RTL manga columns & horizontal PDF lines), and one tap upgrades to **Claude / OpenRouter Vision AI** (strips furigana cleanly and translates in a single call). |
| **Inline & Full Yomitan Lookup** | Tap any character in OCR or Mokuro text to see inline Yomitan definitions right in the sheet, or tap the book icon to launch Shiori's full Yomitan popup + Anki card mining overlay. |

---

## Boox E-Ink Tips

- Turn on **Settings → Display → E-ink Optimization** for crisp pure black-and-white contrast with zero grey dithering.
- **Physical page-turn / volume buttons** work in both EPUBs and the Manga/PDF reader (with key-repeat filtering so holding a button won't skip 5 pages).
- In the Manga/PDF reader, **double-tap** zooms 2× on tiny furigana or notes; you can drag an OCR box directly while zoomed in and Shiori maps the crop back to the exact pixels on the high-resolution page.
- **Fit Width** starts each tall manga page cleanly at the top edge and lets you pan smoothly down the page.

---

## Everything From Upstream Hoshi Reader Included

Shiori inherits Hoshi Reader Android's complete feature set:

- **EPUB Reading:** Vertical & horizontal writing, paginated or continuous scroll, paragraph mode, custom fonts, furigana controls, full-book search, and illustration viewer.
- **Yomitan Dictionaries:** Offline term, frequency, pitch-accent, and kanji dictionaries with deinflection, recursive lookups, kanji stroke order, and local/online word audio.
- **Anki Card Mining:** AnkiDroid & AnkiConnect integration with Lapis/Kiku/Senren presets, duplicate checking, cover images, and word/sentence audio.
- **Audiobook Read-Along (Sasayaki) & TTS:** Synced `.srt` read-along, on-device Japanese audio transcription, and device/online/self-hosted TTS.
- **Sync, Backup & Statistics:** Google Drive sync (compatible with Hoshi iOS/Desktop and ッツ Reader), reading streaks, character/speed heatmaps, and `.hoshi` backups.

---

## Privacy & Data

- All books, manga, PDFs, dictionaries, reading stats, and cached translations stay locally on your device.
- **Offline ML Kit translation & OCR** run 100% on-device after downloading the language model.
- **AI translation & Vision OCR** only send the selected sentence/context or cropped image region to the provider you configure (Claude API, OpenRouter, or your own custom endpoint). Your API keys are encrypted locally using Android Keystore and are never logged or sent anywhere else.
- **Daily NHK News** (on by default) downloads NHK's public RSS feeds (headlines and lead paragraphs) and saves them as a local book; nothing about you or your library is sent. Turn it off in **Settings → Advanced → NHK News**.

---

## Building From Source

Android CI builds and tests every commit on `main` via [`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml):

```bash
git submodule update --init --recursive third_party/hoshidicts-kotlin-bridge
./gradlew test lint assembleDebug
```

Requires JDK 21, Android SDK (API 37 / NDK 29), CMake 3.31+, and Rust (`cargo-ndk` with `aarch64-linux-android` & `x86_64-linux-android`).

Emulator smoke test (launch, Sentence Translation settings, manga library, a generated CBZ: open, turn a page, offline OCR), on any running emulator or device:

```bash
tools/shiori-smoke-run.sh                  # debug build
tools/shiori-smoke-run.sh shioriMinified   # the R8-minified release build, debug-signed
```

[`.github/workflows/shiori-smoke.yml`](.github/workflows/shiori-smoke.yml) runs it on every push to `main`, and on the minified build before every release and preview.

---

## Attribution

Shiori is a GPLv3 fork of **[Hoshi Reader Android](https://github.com/HuangAntimony/Hoshi-Reader-Android)** by HuangAntimony, built on:

- [Hoshi Reader iOS](https://github.com/Manhhao/Hoshi-Reader), [hoshidicts](https://github.com/Manhhao/hoshidicts), and [hoshidicts-kotlin-bridge](https://github.com/Manhhao/hoshidicts-kotlin-bridge)
- [rbook](https://github.com/DevinSterling/rbook) (EPUB parsing via UniFFI)
- [Yomitan](https://github.com/yomidevs/yomitan) · [AnkiDroid](https://github.com/ankidroid/Anki-Android) · [Mokuro](https://github.com/kha-white/mokuro) · [ッツ Ebook Reader](https://github.com/ttu-ttu/ebook-reader)
- [Google ML Kit](https://developers.google.com/ml-kit) (on-device Japanese OCR & translation)

## License

Distributed under the GNU General Public License v3.0. See [LICENSE](LICENSE) for details.
