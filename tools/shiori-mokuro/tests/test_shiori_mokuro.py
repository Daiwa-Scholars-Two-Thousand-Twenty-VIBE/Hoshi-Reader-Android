"""Tests for shiori-mokuro with a fake OCR runner (no model, no mokuro needed).

Run from tools/shiori-mokuro/:
    python3 -m unittest discover -s tests
or with the venv:
    ~/.local/opt/mokuro-venv/bin/python -m pytest tests
"""

import contextlib
import io
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import shiori_mokuro as sm  # noqa: E402

PNG = b"\x89PNG\r\n\x1a\nfake"
JPG = b"\xff\xd8\xfffake"


class FakeRunner:
    """Mimics Mokuro: one page per image file in the folder, img_path relative to it."""

    def __init__(self):
        self.calls = []

    def __call__(self, volume_dir: Path) -> dict:
        names = sorted(p.name for p in volume_dir.iterdir() if p.is_file())
        self.calls.append(names)
        pages = [
            {
                "version": "0.2.5",
                "img_width": 100,
                "img_height": 200,
                "blocks": [
                    {
                        "box": [1, 2, 30, 40],
                        "vertical": True,
                        "font_size": 12.0,
                        "lines_coords": [],
                        "lines": [f"text of {name}"],
                    }
                ],
                "img_path": name,
            }
            for name in names
        ]
        return {"version": "0.2.5", "title": "x", "volume": "y", "pages": pages}


def make_cbz(path: Path, entries: dict) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as zf:
        for name, data in entries.items():
            zf.writestr(name, data)
    return path


def make_folder(path: Path, names) -> Path:
    for name in names:
        f = path / name
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(PNG if name.endswith(".png") else JPG)
    return path


def shiori_pages(zf: zipfile.ZipFile):
    """Python copy of ComicRepository.sortedCbzImageEntries."""
    names = [i.filename for i in zf.infolist() if not i.is_dir()]
    return sm.natural_sorted([n for n in names if sm.is_shiori_page_entry(n)])


def shiori_mokuro(zf: zipfile.ZipFile) -> dict:
    """Python copy of the embedded-.mokuro lookup in ComicRepository.importFromStream."""
    entry = next(i for i in zf.infolist() if not i.is_dir() and i.filename.lower().endswith(".mokuro"))
    return json.loads(zf.read(entry).decode("utf-8"))


class Base(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)
        self.runner = FakeRunner()

    def tearDown(self):
        self._tmp.cleanup()

    def run_cli(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = sm.main([str(a) for a in argv], runner_factory=lambda: self.runner)
        return code, out.getvalue(), err.getvalue()


class NaturalSortTest(unittest.TestCase):
    def test_numbers_sort_by_value(self):
        names = ["p10.jpg", "p2.jpg", "p1.jpg", "P3.jpg", "p02.jpg"]
        self.assertEqual(sm.natural_sorted(names), ["p1.jpg", "p2.jpg", "p02.jpg", "P3.jpg", "p10.jpg"])

    def test_folders_sort_naturally(self):
        names = ["ch10/001.jpg", "ch2/010.jpg", "ch2/002.jpg"]
        self.assertEqual(sm.natural_sorted(names), ["ch2/002.jpg", "ch2/010.jpg", "ch10/001.jpg"])


class DetectTest(Base):
    def test_cbz(self):
        cbz = make_cbz(self.tmp / "Vol 1.cbz", {"1.png": PNG})
        mode, vols = sm.detect_volumes(cbz)
        self.assertEqual(mode, "archive")
        self.assertEqual([v.name for v in vols], ["Vol 1"])

    def test_image_folder(self):
        folder = make_folder(self.tmp / "Vol 1", ["1.png", "2.png", "3.png"])
        mode, vols = sm.detect_volumes(folder)
        self.assertEqual(mode, "folder")
        self.assertEqual(vols[0].source, folder)

    def test_series_folder(self):
        series = self.tmp / "Series"
        make_folder(series / "Vol 10", ["1.png"])
        make_folder(series / "Vol 2", ["1.png"])
        make_cbz(series / "Vol 3.cbz", {"1.png": PNG})
        make_cbz(series / "Vol 2.mokuro.cbz", {"1.png": PNG})  # our own output: ignored
        (series / "_ocr").mkdir()
        (series / "notes").mkdir()  # no images: ignored
        mode, vols = sm.detect_volumes(series)
        self.assertEqual(mode, "series")
        self.assertEqual([v.name for v in vols], ["Vol 2", "Vol 3", "Vol 10"])
        self.assertTrue(all(v.title == "Series" for v in vols))

    def test_series_with_cover_image_is_still_series(self):
        series = self.tmp / "Series"
        make_folder(series, ["cover.jpg"])
        make_folder(series / "Vol 1", ["1.png", "2.png", "3.png"])
        mode, vols = sm.detect_volumes(series)
        self.assertEqual(mode, "series")
        self.assertEqual([v.name for v in vols], ["Vol 1"])

    def test_bad_inputs(self):
        (self.tmp / "a.txt").write_text("x")
        (self.tmp / "bad.cbz").write_text("not a zip")
        (self.tmp / "empty").mkdir()
        for path in ["missing.cbz", "a.txt", "bad.cbz", "empty"]:
            with self.subTest(path=path), self.assertRaises(sm.InputError):
                sm.detect_volumes(self.tmp / path)

    def test_bad_input_exit_code_and_one_line(self):
        code, out, err = self.run_cli(self.tmp / "missing.cbz")
        self.assertEqual(code, 2)
        self.assertEqual(len(err.strip().splitlines()), 1)
        self.assertIn("no such file", err)


class PackageTest(Base):
    def test_cbz_layout_matches_shiori(self):
        cbz = make_cbz(
            self.tmp / "Vol 1.cbz",
            {
                "Vol 1/p10.jpg": JPG,
                "Vol 1/p2.png": PNG,
                "Vol 1/p1.jpg": JPG,
                "Vol 1/old.mokuro": "{}",
                "Vol 1/ComicInfo.xml": "<ComicInfo/>",
                "__MACOSX/Vol 1/._p1.jpg": "junk",
            },
        )
        code, out, err = self.run_cli(cbz)
        self.assertEqual(code, 0, err)
        dest = self.tmp / "Vol 1.mokuro.cbz"
        self.assertTrue(dest.is_file())
        self.assertIn(str(dest), out)
        self.assertTrue(cbz.is_file())  # input untouched

        with zipfile.ZipFile(dest) as zf:
            names = zf.namelist()
            mokuro_entries = [n for n in names if n.lower().endswith(".mokuro")]
            self.assertEqual(mokuro_entries, ["Vol 1.mokuro"])
            self.assertIn("Vol 1/ComicInfo.xml", names)
            self.assertFalse(any(n.startswith("__MACOSX/") for n in names))
            pages = shiori_pages(zf)
            self.assertEqual(pages, ["Vol 1/p1.jpg", "Vol 1/p2.png", "Vol 1/p10.jpg"])
            doc = shiori_mokuro(zf)
            # img_path is the exact entry name, and page order equals Shiori's page order.
            self.assertEqual([p["img_path"] for p in doc["pages"]], pages)
            self.assertEqual(doc["volume"], "Vol 1")
            # Each page's OCR came from the image now named by its img_path.
            self.assertEqual(doc["pages"][2]["blocks"][0]["lines"], ["text of 0003.jpg"])
            # Original bytes kept, stored uncompressed.
            self.assertEqual(zf.read("Vol 1/p2.png"), PNG)
            self.assertEqual(zf.getinfo("Vol 1/p2.png").compress_type, zipfile.ZIP_STORED)
        # The runner saw a flat, renamed copy, never the user's files.
        self.assertEqual(self.runner.calls, [["0001.jpg", "0002.png", "0003.jpg"]])

    def test_image_folder_nested_and_unicode(self):
        # Three or more top-level pages make it one volume, even with subfolders
        # (Shiori's ComicFolderImportPlanner rule); subfolder pages are included.
        folder = make_folder(
            self.tmp / "第1巻",
            ["10.png", "2.png", "1.png", "extra/b10.png", "extra/b2.png", ".hidden.png", "notes.txt"],
        )
        code, out, err = self.run_cli(folder)
        self.assertEqual(code, 0, err)
        dest = self.tmp / "第1巻.mokuro.cbz"
        with zipfile.ZipFile(dest) as zf:
            pages = shiori_pages(zf)
            self.assertEqual(pages, ["1.png", "2.png", "10.png", "extra/b2.png", "extra/b10.png"])
            doc = shiori_mokuro(zf)
            self.assertEqual([p["img_path"] for p in doc["pages"]], pages)
            self.assertEqual(zf.namelist()[0], "第1巻.mokuro")
            self.assertNotIn("notes.txt", zf.namelist())

    def test_shift_jis_names_are_recovered(self):
        # A name stored as raw Shift_JIS bytes without the UTF-8 flag, as old
        # Japanese zip tools write it. Python's zipfile stores a cp437 name as-is.
        # Python's zipfile always flags non-ASCII names as UTF-8, so write an ASCII
        # placeholder of the same byte length and patch the raw bytes in.
        cbz = self.tmp / "sjis.cbz"
        sjis = "ページ1.png".encode("cp932")
        placeholder = b"X" * len(sjis)
        with zipfile.ZipFile(cbz, "w") as zf:
            zf.writestr(placeholder.decode("ascii"), PNG)
        cbz.write_bytes(cbz.read_bytes().replace(placeholder, sjis))
        with zipfile.ZipFile(cbz) as zf:
            self.assertFalse(zf.infolist()[0].flag_bits & 0x800)
        code, _, err = self.run_cli(cbz)
        self.assertEqual(code, 0, err)
        with zipfile.ZipFile(self.tmp / "sjis.mokuro.cbz") as zf:
            self.assertEqual(shiori_pages(zf), ["ページ1.png"])

    def test_series_out_dir_skip_and_force(self):
        series = self.tmp / "Series"
        make_folder(series / "Vol 2", ["1.png"])
        make_folder(series / "Vol 10", ["1.png", "2.png"])
        make_cbz(series / "Vol 1.zip", {"a.png": PNG})
        out_dir = self.tmp / "out"

        code, out, _ = self.run_cli(series, "--out", out_dir)
        self.assertEqual(code, 0)
        made = sorted(p.name for p in out_dir.iterdir())
        self.assertEqual(made, ["Vol 1.mokuro.cbz", "Vol 10.mokuro.cbz", "Vol 2.mokuro.cbz"])
        self.assertEqual(len(self.runner.calls), 3)
        # Processed in natural order.
        self.assertLess(out.index("Vol 2"), out.index("Vol 10"))
        self.assertFalse(any(p.name.endswith(".mokuro.cbz") for p in series.iterdir()))
        with zipfile.ZipFile(out_dir / "Vol 10.mokuro.cbz") as zf:
            self.assertEqual(shiori_mokuro(zf)["title"], "Series")

        code, out, _ = self.run_cli(series, "--out", out_dir)
        self.assertEqual(code, 0)
        self.assertEqual(len(self.runner.calls), 3)  # all skipped
        self.assertEqual(out.count("skip"), 3)

        code, _, _ = self.run_cli(series, "--out", out_dir, "--force")
        self.assertEqual(code, 0)
        self.assertEqual(len(self.runner.calls), 6)

    def test_output_next_to_input_by_default(self):
        folder = make_folder(self.tmp / "books" / "Vol 1", ["1.png"])
        code, _, _ = self.run_cli(folder)
        self.assertEqual(code, 0)
        self.assertTrue((self.tmp / "books" / "Vol 1.mokuro.cbz").is_file())

    def test_missing_ocr_page_still_lines_up(self):
        folder = make_folder(self.tmp / "Vol 1", ["1.png", "2.png", "3.png"])

        def partial_runner(volume_dir):
            doc = FakeRunner()(volume_dir)
            doc["pages"].pop(1)
            return doc

        self.runner = partial_runner
        code, _, err = self.run_cli(folder)
        self.assertEqual(code, 0)
        self.assertIn("warning", err)
        with zipfile.ZipFile(self.tmp / "Vol 1.mokuro.cbz") as zf:
            doc = shiori_mokuro(zf)
            self.assertEqual([p["img_path"] for p in doc["pages"]], ["1.png", "2.png", "3.png"])
            self.assertEqual(doc["pages"][1]["blocks"], [])

    def test_runner_failure_exits_nonzero(self):
        folder = make_folder(self.tmp / "Vol 1", ["1.png"])

        def broken(_):
            raise RuntimeError("model exploded")

        self.runner = broken
        code, out, err = self.run_cli(folder)
        self.assertEqual(code, 1)
        self.assertIn("model exploded", err)
        self.assertFalse((self.tmp / "Vol 1.mokuro.cbz").exists())
        self.assertFalse((self.tmp / "Vol 1.mokuro.cbz.part").exists())

    @unittest.skipUnless(__import__("importlib").util.find_spec("PIL"), "Pillow not installed")
    def test_bmp_page_is_converted_for_ocr_but_kept_in_cbz(self):
        from PIL import Image

        buf = io.BytesIO()
        Image.new("RGB", (4, 4), "white").save(buf, format="BMP")
        bmp = buf.getvalue()
        cbz = make_cbz(self.tmp / "v.cbz", {"1.bmp": bmp, "2.png": PNG})
        code, _, err = self.run_cli(cbz)
        self.assertEqual(code, 0, err)
        self.assertEqual(self.runner.calls, [["0001.png", "0002.png"]])
        with zipfile.ZipFile(self.tmp / "v.mokuro.cbz") as zf:
            self.assertEqual(zf.read("1.bmp"), bmp)
            self.assertEqual([p["img_path"] for p in shiori_mokuro(zf)["pages"]], ["1.bmp", "2.png"])


if __name__ == "__main__":
    unittest.main()
