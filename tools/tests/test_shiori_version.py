import contextlib
import importlib.util
import io
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location(
    "shiori_version", Path(__file__).resolve().parents[1] / "shiori_version.py"
)
version = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(version)


class ShioriVersionCodeTest(unittest.TestCase):
    def test_current_stable_keeps_its_published_code(self):
        # v1.5.0-shiori.3 is installed on devices with versionCode 1050003.
        self.assertEqual(1050003, version.version_code("v1.5.0-shiori.3"))
        self.assertEqual("1.5.0-shiori.3", version.version_name("v1.5.0-shiori.3"))

    def test_codes_follow_version_order(self):
        ordered = ["v1.5.0-shiori.1", "v1.5.0-shiori.3", "v1.5.0-shiori.99", "v1.5.1-shiori.1",
                   "v1.6.0-shiori.1", "v1.99.99-shiori.99", "v2.0.0-shiori.1"]
        codes = [version.version_code(tag) for tag in ordered]
        self.assertEqual(sorted(codes), codes)
        self.assertEqual(len(set(codes)), len(codes))

    def test_codes_stay_below_android_limit(self):
        self.assertLess(version.version_code("v99.99.99-shiori.99"), 2_100_000_000)

    def test_rejects_malformed_or_out_of_range_tags(self):
        for tag in ["v1.5.0", "1.5.0-shiori.3", "v1.5.0-shiori.0", "v1.5.0-shiori.100",
                    "v1.100.0-shiori.1", "v1.5.100-shiori.1", "v1.5.0-shiori.3-preview", "apk-preview-aaaaaaa-1-1"]:
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                version.version_code(tag)


class ShioriPreviewVersionTest(unittest.TestCase):
    def test_preview_uses_newest_stable_name_and_code(self):
        tags = ["v1.4.0-shiori.9", "v1.5.0-shiori.3", "v1.5.0-shiori.10", "v1.5.0", "apk-preview-aaaaaaa-1-1"]
        self.assertEqual("v1.5.0-shiori.10", version.newest(tags))

    def test_preview_installs_over_stable_and_next_stable_installs_over_preview(self):
        stable = "v1.5.0-shiori.3"
        preview_code = version.version_code(version.newest([stable, "v1.4.2-shiori.7"]))
        # Android refuses only a lower versionCode.
        self.assertGreaterEqual(preview_code, version.version_code(stable))
        for next_stable in ["v1.5.0-shiori.4", "v1.5.1-shiori.1", "v1.6.0-shiori.1"]:
            self.assertGreater(version.version_code(next_stable), preview_code)

    def test_no_stable_tag_is_an_error(self):
        with self.assertRaises(ValueError):
            version.newest(["v1.5.0", "nightly"])

    def test_cli_prints_github_outputs(self):
        for argv, expected in [
            (["release", "v1.5.0-shiori.3"], "tag=v1.5.0-shiori.3\nversion_name=1.5.0-shiori.3\nversion_code=1050003\n"),
            (["preview", "v1.5.0-shiori.2", "v1.5.0-shiori.3"],
             "tag=v1.5.0-shiori.3\nversion_name=1.5.0-shiori.3\nversion_code=1050003\n"),
        ]:
            with self.subTest(argv=argv):
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    self.assertEqual(0, version.main(argv))
                self.assertEqual(expected, out.getvalue())

    def test_cli_fails_on_bad_tag(self):
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, version.main(["release", "v1.5.0"]))



class ReleaseWorkflowAgreesTest(unittest.TestCase):
    """shiori-release.yml computes the stable code in bash; it must match this module."""

    def test_release_workflow_math_matches(self):
        import os, subprocess, tempfile
        import yaml

        root = Path(__file__).resolve().parents[2]
        workflow = yaml.safe_load((root / ".github/workflows/shiori-release.yml").read_text())
        step = next(s for s in workflow["jobs"]["release"]["steps"] if s.get("id") == "tag")
        for tag in ["v1.5.0-shiori.3", "v1.6.12-shiori.45", "v2.0.0-shiori.1"]:
            with self.subTest(tag=tag), tempfile.NamedTemporaryFile("r") as output:
                env = dict(os.environ, GITHUB_EVENT_NAME="push", GITHUB_REF_NAME=tag,
                           GITHUB_OUTPUT=output.name, INPUT_TAG="")
                subprocess.run(["bash", "-c", step["run"]], env=env, check=True)
                written = dict(line.split("=", 1) for line in output.read().splitlines())
                self.assertEqual(version.outputs(tag), written)


if __name__ == "__main__":
    unittest.main()
