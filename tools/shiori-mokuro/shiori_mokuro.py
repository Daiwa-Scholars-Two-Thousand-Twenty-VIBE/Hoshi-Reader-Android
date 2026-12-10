#!/usr/bin/env python3
"""shiori-mokuro: run Mokuro on a manga volume and pack a .cbz with the .mokuro inside.

The output is shaped for Shiori's comic importer
(app/src/main/java/moe/antimony/hoshi/features/comic/):

* ComicRepository.importFromStream takes the first zip entry whose name ends in
  ".mokuro" (any folder, any case) and parses it with MokuroParser. We write
  exactly one, at the zip root, and drop any old .mokuro from the input.
* ComicRepository.sortedCbzImageEntries lists pages: entries ending in
  jpg/jpeg/png/webp/bmp, not under "__MACOSX/", basename not starting with ".",
  sorted by NaturalSortComparator on the full entry name.
* MokuroParser.findPage matches a page by normalized full path first, then
  basename, then stem, then falls back to the page index. We set every
  page's img_path to the exact image entry name, and list pages in the same
  natural order, so both the name match and the index fallback agree.

Mokuro itself only reads jpg/jpeg/png/webp/avif and keys pages by path without
extension, so we never run it on the user's files directly. Each page is copied
into a temp folder as 0001.<ext>, 0002.<ext>, ... (bmp pages are converted to
png for OCR only), Mokuro runs there, and the results are mapped back to the
original entry names. The images in the output cbz are the original bytes.

Only the standard library is needed to import this module, so the tests run
with a plain python3. Mokuro (and Pillow, for bmp pages) load only for a real run.
"""

from __future__ import annotations

import argparse
import functools
import json
import os
import shutil
import sys
import tempfile
import time
import uuid
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Optional

# Same list as ComicFolderImportPlanner.IMAGE_EXTENSIONS in Shiori.
SHIORI_IMAGE_EXTS = {"jpg", "jpeg", "png", "webp", "bmp"}
# Formats Mokuro reads directly; anything else in SHIORI_IMAGE_EXTS is converted for OCR.
MOKURO_IMAGE_EXTS = {"jpg", "jpeg", "png", "webp"}
ARCHIVE_EXTS = {"cbz", "zip"}
OUTPUT_SUFFIX = ".mokuro.cbz"

# An OCR runner takes a folder of images (flat, named 0001.png ...) and returns a
# Mokuro document (dict) whose pages carry img_path relative to that folder.
OcrRunner = Callable[[Path], dict]


class InputError(Exception):
    """Bad command-line input. Printed as one line, exit code 2."""


# --------------------------------------------------------------------------- #
# Natural sort, ported from Shiori's NaturalSortComparator (MokuroParser.kt).
# --------------------------------------------------------------------------- #

def natural_compare(a: str, b: str) -> int:
    ia = ib = 0
    while ia < len(a) and ib < len(b):
        ca, cb = a[ia], b[ib]
        if ca.isdigit() and cb.isdigit():
            start_a = ia
            while ia < len(a) and a[ia].isdigit():
                ia += 1
            start_b = ib
            while ib < len(b) and b[ib].isdigit():
                ib += 1
            num_a = a[start_a:ia].lstrip("0")
            num_b = b[start_b:ib].lstrip("0")
            if len(num_a) != len(num_b):
                return -1 if len(num_a) < len(num_b) else 1
            if num_a != num_b:
                return -1 if num_a < num_b else 1
            raw_a, raw_b = ia - start_a, ib - start_b
            if raw_a != raw_b:
                return -1 if raw_a < raw_b else 1
        else:
            la, lb = ca.lower(), cb.lower()
            if la != lb:
                return -1 if la < lb else 1
            ia += 1
            ib += 1
    rest_a, rest_b = len(a) - ia, len(b) - ib
    return (rest_a > rest_b) - (rest_a < rest_b)


natural_key = functools.cmp_to_key(natural_compare)


def natural_sorted(items, key=lambda x: x):
    return sorted(items, key=lambda item: natural_key(key(item)))


# --------------------------------------------------------------------------- #
# Name rules shared with Shiori.
# --------------------------------------------------------------------------- #

def ext_of(name: str) -> str:
    base = name.replace("\\", "/").rsplit("/", 1)[-1]
    return base.rsplit(".", 1)[-1].lower() if "." in base else ""


def is_ignored_name(name: str) -> bool:
    trimmed = name.strip()
    return not trimmed or trimmed.startswith(".") or trimmed.lower() == "__macosx"


def is_shiori_page_entry(entry_name: str) -> bool:
    """Mirror of the filter in ComicRepository.sortedCbzImageEntries."""
    normalized = entry_name.replace("\\", "/")
    base = normalized.rsplit("/", 1)[-1]
    return (
        not normalized.startswith("__MACOSX/")
        and not base.startswith(".")
        and ext_of(base) in SHIORI_IMAGE_EXTS
    )


def is_image_file(path: Path) -> bool:
    return path.is_file() and not is_ignored_name(path.name) and ext_of(path.name) in SHIORI_IMAGE_EXTS


def output_name(volume_name: str) -> str:
    return f"{volume_name}{OUTPUT_SUFFIX}"


# --------------------------------------------------------------------------- #
# Volumes.
# --------------------------------------------------------------------------- #

@dataclass
class Page:
    entry_name: str           # name inside the output cbz (and the img_path we write)
    read_bytes: Callable[[], bytes]


@dataclass
class Volume:
    name: str                 # used for the output file name and the "volume" field
    source: Path              # the cbz/zip file or the image folder
    kind: str                 # "archive" or "folder"
    title: str = ""           # series title for the "title" field
    extras: list = field(default_factory=list)  # (entry_name, bytes-loader) kept as-is


def fix_zip_name(info: zipfile.ZipInfo) -> str:
    """Recover entry names from zips written without the UTF-8 flag (often Shift_JIS)."""
    name = info.filename
    if info.flag_bits & 0x800 or name.isascii():
        return name
    try:
        raw = name.encode("cp437")
    except UnicodeEncodeError:
        return name
    for codec in ("utf-8", "cp932"):
        try:
            return raw.decode(codec)
        except UnicodeDecodeError:
            continue
    return name


def load_archive_pages(path: Path) -> tuple[list[Page], list[tuple[str, Callable[[], bytes]]]]:
    pages: list[Page] = []
    extras: list[tuple[str, Callable[[], bytes]]] = []
    try:
        zf = zipfile.ZipFile(path)
    except zipfile.BadZipFile as exc:
        raise InputError(f"not a valid zip/cbz file: {path}") from exc
    with zf:
        for info in zf.infolist():
            if info.is_dir():
                continue
            name = fix_zip_name(info)
            loader = functools.partial(_read_zip_member, path, info.filename)
            if is_shiori_page_entry(name):
                pages.append(Page(name, loader))
            elif name.lower().endswith(".mokuro") or name.replace("\\", "/").startswith("__MACOSX/"):
                continue  # old OCR data is replaced; macOS junk is dropped
            else:
                extras.append((name, loader))
    return natural_sorted(pages, key=lambda p: p.entry_name), extras


def _read_zip_member(path: Path, member: str) -> bytes:
    with zipfile.ZipFile(path) as zf:
        return zf.read(member)


def load_folder_pages(folder: Path) -> list[Page]:
    pages = []
    for root, dirs, files in os.walk(folder):
        dirs[:] = [d for d in dirs if not is_ignored_name(d) and d != "_ocr"]
        for fname in files:
            full = Path(root) / fname
            if is_image_file(full):
                rel = full.relative_to(folder).as_posix()
                pages.append(Page(rel, full.read_bytes))
    return natural_sorted(pages, key=lambda p: p.entry_name)


def folder_has_images_recursive(folder: Path) -> bool:
    for root, dirs, files in os.walk(folder):
        dirs[:] = [d for d in dirs if not is_ignored_name(d) and d != "_ocr"]
        if any(is_image_file(Path(root) / f) for f in files):
            return True
    return False


def is_our_output(path: Path) -> bool:
    return path.name.lower().endswith(OUTPUT_SUFFIX)


def detect_volumes(input_path: Path) -> tuple[str, list[Volume]]:
    """Return (mode, volumes). mode is "archive", "folder" or "series"."""
    if not input_path.exists():
        raise InputError(f"no such file or folder: {input_path}")

    if input_path.is_file():
        if ext_of(input_path.name) not in ARCHIVE_EXTS:
            raise InputError(f"expected a .cbz, .zip or folder, got: {input_path.name}")
        if not zipfile.is_zipfile(input_path):
            raise InputError(f"not a valid zip/cbz file: {input_path}")
        name = input_path.name[: -len(OUTPUT_SUFFIX)] if is_our_output(input_path) else input_path.stem
        return "archive", [Volume(name, input_path, "archive", title=input_path.parent.name)]

    children = [c for c in input_path.iterdir() if not is_ignored_name(c.name) and c.name != "_ocr"]
    direct_images = [c for c in children if is_image_file(c)]
    archives = [
        c for c in children
        if c.is_file() and ext_of(c.name) in ARCHIVE_EXTS and not is_our_output(c)
    ]
    subdirs = [c for c in children if c.is_dir()]

    # Same rule as ComicFolderImportPlanner.plan: a folder with only a cover or two
    # next to volume subfolders (or with archives) is a series, not one volume.
    subdirs_with_images = [d for d in subdirs if folder_has_images_recursive(d)]
    series_like = bool(archives) or (len(direct_images) <= 2 and bool(subdirs_with_images))

    if direct_images and not series_like:
        return "folder", [Volume(input_path.name, input_path, "folder", title=input_path.parent.name)]

    volumes = [Volume(a.stem, a, "archive", title=input_path.name) for a in archives]
    volumes += [Volume(d.name, d, "folder", title=input_path.name) for d in subdirs_with_images]
    if not volumes:
        raise InputError(f"no images, volume folders or .cbz files found in: {input_path}")
    return "series", natural_sorted(volumes, key=lambda v: v.source.name)


# --------------------------------------------------------------------------- #
# OCR and packing.
# --------------------------------------------------------------------------- #

def stage_pages(pages: list[Page], stage_dir: Path) -> dict[str, str]:
    """Copy pages into stage_dir as 0001.<ext> ... Return {work name: entry name}."""
    stage_dir.mkdir(parents=True, exist_ok=True)
    width = max(4, len(str(len(pages))))
    mapping = {}
    for i, page in enumerate(pages, start=1):
        ext = ext_of(page.entry_name)
        data = page.read_bytes()
        if ext in MOKURO_IMAGE_EXTS:
            work_name = f"{i:0{width}d}.{ext}"
            (stage_dir / work_name).write_bytes(data)
        else:
            work_name = f"{i:0{width}d}.png"
            _convert_to_png(data, stage_dir / work_name)
        mapping[work_name] = page.entry_name
    return mapping


def _convert_to_png(data: bytes, dest: Path) -> None:
    import io

    try:
        from PIL import Image
    except ImportError as exc:  # pragma: no cover - only hit without Pillow
        raise RuntimeError("Pillow is needed to OCR .bmp pages") from exc
    with Image.open(io.BytesIO(data)) as img:
        img.convert("RGB").save(dest, format="PNG")


def remap_document(doc: dict, mapping: dict[str, str], volume: Volume) -> dict:
    """Point every page at its cbz entry name and order pages like Shiori does."""
    by_work = {}
    for page in doc.get("pages", []):
        work = str(page.get("img_path", "")).replace("\\", "/").lstrip("/")
        by_work[work] = page

    pages_out = []
    missing = []
    for work_name, entry_name in mapping.items():
        page = dict(by_work.get(work_name) or {})
        if not page:
            missing.append(entry_name)
            page = {"img_width": 0, "img_height": 0, "blocks": []}
        page["img_path"] = entry_name
        pages_out.append(page)
    pages_out = natural_sorted(pages_out, key=lambda p: p["img_path"])
    if missing:
        print(f"  warning: no OCR result for {len(missing)} page(s), e.g. {missing[0]}", file=sys.stderr)

    out = dict(doc)
    out["title"] = volume.title or volume.name
    out["title_uuid"] = str(uuid.uuid5(uuid.NAMESPACE_URL, f"shiori-mokuro:title:{out['title']}"))
    out["volume"] = volume.name
    out.setdefault("volume_uuid", str(uuid.uuid4()))
    out.setdefault("version", "")
    out["pages"] = pages_out
    return out


def write_cbz(dest: Path, volume_name: str, doc: dict, pages: list[Page], extras) -> None:
    tmp = dest.with_name(dest.name + ".part")
    mokuro_name = f"{volume_name}.mokuro"
    with zipfile.ZipFile(tmp, "w") as zf:
        zf.writestr(
            zipfile.ZipInfo(mokuro_name, date_time=time.localtime()[:6]),
            json.dumps(doc, ensure_ascii=False),
            compress_type=zipfile.ZIP_DEFLATED,
        )
        for page in pages:
            info = zipfile.ZipInfo(page.entry_name, date_time=time.localtime()[:6])
            zf.writestr(info, page.read_bytes(), compress_type=zipfile.ZIP_STORED)
        for name, loader in extras:
            info = zipfile.ZipInfo(name, date_time=time.localtime()[:6])
            zf.writestr(info, loader(), compress_type=zipfile.ZIP_DEFLATED)
    tmp.replace(dest)


def process_volume(volume: Volume, dest: Path, runner: OcrRunner, work_root: Path) -> int:
    if volume.kind == "archive":
        pages, extras = load_archive_pages(volume.source)
    else:
        pages, extras = load_folder_pages(volume.source), []
    if not pages:
        raise InputError(f"no jpg/png/webp/bmp pages in: {volume.source}")

    stage_dir = work_root / "volume"
    if stage_dir.exists():
        shutil.rmtree(stage_dir)
    mapping = stage_pages(pages, stage_dir)
    doc = runner(stage_dir)
    doc = remap_document(doc, mapping, volume)
    write_cbz(dest, volume.name, doc, pages, extras)
    return len(pages)


class MokuroRunner:
    """Real OCR via Mokuro's Python API. The model loads once and is reused."""

    def __init__(self, force_cpu: bool = False, verbose: bool = False):
        try:
            from loguru import logger
            from mokuro import MokuroGenerator
        except ImportError as exc:
            raise RuntimeError(
                "mokuro is not installed in this Python. Use the shiori-mokuro launcher "
                "(see README) or pip install mokuro."
            ) from exc
        if not verbose:
            logger.remove()
            logger.add(sys.stderr, level="WARNING")
        self._generator = MokuroGenerator(force_cpu=force_cpu)

    def __call__(self, volume_dir: Path) -> dict:
        from mokuro.volume import VolumeCollection

        vc = VolumeCollection()
        vc.add_path_in(volume_dir)
        (vol,) = list(vc)
        self._generator.process_volume(vol, ignore_errors=False, no_cache=True)
        with open(vol.path_mokuro, encoding="utf-8") as f:
            return json.load(f)


# --------------------------------------------------------------------------- #
# CLI.
# --------------------------------------------------------------------------- #

def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        prog="shiori-mokuro",
        description="OCR a manga volume with Mokuro and pack a .cbz with the .mokuro inside, for Shiori.",
    )
    p.add_argument("input", help="a .cbz/.zip volume, a folder of page images, or a series folder")
    p.add_argument("--out", metavar="DIR", help="write outputs here (default: next to each input)")
    p.add_argument("--force", action="store_true", help="redo volumes whose output already exists")
    p.add_argument("--keep-work", action="store_true", help="keep the temp work folder and print its path")
    p.add_argument("--cpu", action="store_true", help="never use a GPU (this machine has none anyway)")
    p.add_argument("-v", "--verbose", action="store_true", help="show Mokuro's own log lines")
    return p


def main(argv: Optional[list[str]] = None, runner_factory: Optional[Callable[[], OcrRunner]] = None) -> int:
    args = build_parser().parse_args(argv)
    prog = "shiori-mokuro"
    try:
        input_path = Path(args.input).expanduser().resolve()
        mode, volumes = detect_volumes(input_path)
        out_dir = Path(args.out).expanduser().resolve() if args.out else None
        if out_dir is not None:
            if out_dir.exists() and not out_dir.is_dir():
                raise InputError(f"--out is not a folder: {out_dir}")
            out_dir.mkdir(parents=True, exist_ok=True)
    except InputError as exc:
        print(f"{prog}: error: {exc}", file=sys.stderr)
        return 2

    print(f"{prog}: {mode} input, {len(volumes)} volume(s): {input_path}")

    jobs = []
    for vol in volumes:
        dest = (out_dir or vol.source.parent) / output_name(vol.name)
        if dest.resolve() == vol.source.resolve():
            print(f"{prog}: error: output would overwrite the input: {dest}", file=sys.stderr)
            return 2
        if dest.exists() and not args.force:
            print(f"  skip (exists, use --force to redo): {dest}")
            continue
        jobs.append((vol, dest))

    outputs: list[Path] = []
    failures = 0
    runner: Optional[OcrRunner] = None
    work_parent = Path(tempfile.mkdtemp(prefix="shiori-mokuro-"))
    try:
        for i, (vol, dest) in enumerate(jobs, start=1):
            print(f"[{i}/{len(jobs)}] {vol.name}")
            try:
                if runner is None:
                    t0 = time.monotonic()
                    runner = runner_factory() if runner_factory else MokuroRunner(force_cpu=args.cpu, verbose=args.verbose)
                    print(f"  OCR ready ({time.monotonic() - t0:.1f} s)")
                t0 = time.monotonic()
                n = process_volume(vol, dest, runner, work_parent / f"{i:03d}")
                dt = time.monotonic() - t0
                print(f"  done: {n} pages in {dt:.1f} s ({dt / n:.2f} s/page)")
                outputs.append(dest)
            except InputError as exc:
                failures += 1
                print(f"  error: {exc}", file=sys.stderr)
            except Exception as exc:  # keep going with the next volume
                failures += 1
                print(f"  error: {type(exc).__name__}: {exc}", file=sys.stderr)
                if runner is None:
                    break  # OCR could not start; every volume would fail the same way
    finally:
        if args.keep_work:
            print(f"work folder kept: {work_parent}")
        else:
            shutil.rmtree(work_parent, ignore_errors=True)

    if outputs:
        print("Output files:")
        for path in outputs:
            print(f"  {path}")
    if failures:
        print(f"{prog}: {failures} volume(s) failed", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
