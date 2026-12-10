# shiori-mokuro

Turns a manga volume into a `.cbz` that Shiori can read with OCR text built in.

It runs [Mokuro](https://github.com/kha-white/mokuro) (manga-ocr) on every page.
Then it packs the original page images and the `.mokuro` text file into one
`.cbz`. Import that file in Shiori's manga library and the text boxes are there,
ready for lookups. No phone-side OCR needed.

This runs on the Legion's CPU. The Legion has no NVIDIA GPU, so there is no
GPU speed-up. It still works fine, just slower.

## Install

Needs [uv](https://docs.astral.sh/uv/). From this folder:

```sh
./install.sh
```

What it does (redo by hand if needed):

1. Makes a Python 3.12 venv at `~/.local/opt/mokuro-venv`:
   `uv venv --python 3.12 ~/.local/opt/mokuro-venv`
2. Installs the CPU-only build of PyTorch, so it skips the huge CUDA download:
   `uv pip install --python ~/.local/opt/mokuro-venv/bin/python --index-url https://download.pytorch.org/whl/cpu torch torchvision`
3. Installs Mokuro, Pillow and pytest:
   `uv pip install --python ~/.local/opt/mokuro-venv/bin/python mokuro pillow pytest`
4. Copies `shiori_mokuro.py` to `~/.local/opt/mokuro-venv/share/shiori-mokuro/`.
5. Writes the launcher `~/.local/bin/shiori-mokuro`, which runs that copy with the venv's Python.

Re-run `./install.sh` after you change `shiori_mokuro.py`, so the launcher gets the new copy.

The first real run downloads the OCR models, about 500 MB in total, into
`~/.cache/huggingface` and `~/.cache/manga-ocr`. Later runs reuse them.

Installed on 10 Dec 2026: mokuro 0.2.5, torch 2.15.0+cpu, Python 3.12.16.

## Use

```sh
shiori-mokuro "Vol 01.cbz"            # -> Vol 01.mokuro.cbz next to it
shiori-mokuro "Vol 01/"               # folder of page images -> Vol 01.mokuro.cbz
shiori-mokuro "Frieren/"              # series folder: every volume, in order
shiori-mokuro "Frieren/" --out ~/Manga/ready
shiori-mokuro "Vol 01.cbz" --force    # redo even if the output exists
```

- Input can be a `.cbz` or `.zip`, a folder of page images, or a series folder.
- A series folder holds volume subfolders and/or `.cbz`/`.zip` files. Volumes run in natural order (Vol 2 before Vol 10).
- Output is `<name>.mokuro.cbz`. It goes next to the input, or in `--out DIR`.
- The original file is never changed.
- A volume whose output already exists is skipped. Use `--force` to redo it.
- All work happens in a temp folder. No `_ocr/` or html files are left next to your manga. `--keep-work` keeps the temp folder for debugging.
- At the end it prints the full path of every output file.
- Bad input exits with code 2 and a one-line message. A failed volume gives exit code 1; the other volumes still run.
- `-v` shows Mokuro's own log lines.

Shiori uses the file name as the book title, so the book shows up as
"Vol 01.mokuro". Rename the file before copying it if you want a clean title.

## How fast

Measured on 10 Dec 2026, Intel Core i7-14700HX (28 threads), CPU only:

| Run | Result |
|---|---|
| First run, 3 pages, includes the ~500 MB model download | 25 s for the pages, about 28 s in total |
| Second run, 3 pages, models cached | 1.9 s/page, 8 s in total |
| 30 pages, models cached | 1.65 s/page, 53 s in total |

The test pages were simple: two or three speech bubbles each. Real manga pages
often have 5 to 10 bubbles, and OCR time grows with the amount of text. Expect
about 2 to 5 seconds a page. A 200-page volume takes roughly 7 to 17 minutes.
Loading the model adds about 5 seconds once per run, not once per volume.

## Get it onto the Boox

1. Copy the `.mokuro.cbz` to the Boox. Either:
   - send it to the phone or the Boox with Tailscale (Taildrop), or
   - plug the Boox in with USB and copy it to a folder such as `Books/Manga`.
2. On the Boox, open Shiori, go to the manga library, and import the file.
3. Open the book. The OCR text boxes come from the `.mokuro` inside the file.

## How the file is laid out (why Shiori reads it)

Shiori's importer is in `app/src/main/java/moe/antimony/hoshi/features/comic/`.

- `ComicRepository.importFromStream` takes the first zip entry whose name ends in `.mokuro`.
  We write exactly one, `<volume>.mokuro`, at the zip root. Any old `.mokuro` in the input is dropped.
- `ComicRepository.sortedCbzImageEntries` picks the pages: `jpg`, `jpeg`, `png`, `webp`, `bmp`,
  not under `__MACOSX/`, not starting with a dot, in natural order on the full entry name.
  The image entries keep their original names, folders and bytes. They are stored without compression.
- `MokuroParser.findPage` matches a page by its full path first, then by file name, then by stem,
  then by page number. Every `img_path` in our `.mokuro` is the exact image entry name, and the
  pages are listed in the same natural order. So both the name match and the page-number fallback land on the right page.
- Mokuro itself keys pages by path without the extension, and it cannot read `bmp`.
  So it never sees your files directly. Each page is copied to a temp folder as `0001.png`,
  `0002.jpg` and so on (`bmp` pages become `png` copies), and the results are mapped back to the real names.
- Old zips with Shift_JIS file names (no UTF-8 flag) are decoded and rewritten as UTF-8 names.
- Folder input follows the same rule as Shiori's folder import (`ComicFolderImportPlanner`):
  a folder with 3 or more images at the top is one volume (subfolder images included).
  A folder with no top-level images, only 1 or 2 (a cover), or any `.cbz` files is a series.

## Tests

The tests use a fake OCR runner, so they need no model and no Mokuro.

```sh
cd tools/shiori-mokuro
python3 -m unittest discover -s tests                 # plain Python, no install needed
~/.local/opt/mokuro-venv/bin/python -m pytest tests   # same tests, plus the bmp test (needs Pillow)
```

Plain `python3` skips the one test that needs Pillow if Pillow is missing.

For a real end-to-end check, draw a small fake volume and run it:

```sh
~/.local/opt/mokuro-venv/bin/python tests/make_sample.py /tmp/mokuro-sample
shiori-mokuro /tmp/mokuro-sample/sample-vol
```

`make_sample.py` also writes `expected.json` with the text it drew, to compare against the OCR.
