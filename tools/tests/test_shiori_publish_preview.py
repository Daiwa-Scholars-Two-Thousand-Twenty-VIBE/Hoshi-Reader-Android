import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location(
    "shiori_publish_preview", Path(__file__).resolve().parents[1] / "shiori-publish-preview.py"
)
wrapper = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(wrapper)
preview = wrapper.load()

SHA = "a" * 40
TAG = "apk-preview-aaaaaaa-42-1"
APK = "Shiori-preview-aaaaaaa-42-1-arm64-v8a.apk"
MARKER = "<!-- hoshi-apk-preview -->"


class FakeGitHub:
    """Release storage only; every publishing decision stays in upstream's publisher."""

    def __init__(self):
        self.releases, self.files, self.tags, self.names = {}, {}, {}, {}

    def main_sha(self):
        return SHA

    def list_releases(self):
        return list(self.releases.values())

    def ensure_tag(self, tag, sha):
        self.tags[tag] = sha

    def create_draft(self, tag, sha, notes):
        self.releases[tag] = dict(id=tag, tag_name=tag, draft=True, prerelease=True, body=notes)
        self.files[tag] = {}
        self.names[tag] = preview.RELEASE_NAME
        return self.releases[tag]

    def assets(self, release_id):
        return [dict(id=(release_id, name), name=name) for name in self.files[release_id]]

    def upload(self, tag, path):
        self.files[tag][path.name] = path.read_bytes()

    def verify(self, asset, path):
        tag, name = asset["id"]
        if self.files[tag][name] != path.read_bytes():
            raise preview.AssetMismatchError(name)

    def publish(self, release_id, notes):
        self.releases[release_id].update(draft=False, body=notes)
        return self.releases[release_id]

    def owned_preview_tags(self):
        return list(self.tags)

    def delete_release(self, release_id):
        del self.releases[release_id]

    def delete_tag(self, tag):
        self.tags.pop(tag, None)


class ShioriPublishPreviewTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        (self.directory / "LICENSE").write_text("license")
        self.changelog = self.directory / "CHANGELOG.md"
        self.changelog.write_text("## [Unreleased]\n\n- Shiori change\n")

    def publish(self, api):
        return preview.publish_preview(
            api, directory=self.directory, sha=SHA, build_id="42-1", changelog=self.changelog,
            run_url="https://example/run", built_at="2026-12-10T10:00:00Z",
        )

    def test_publishes_shiori_named_arm64_apk_under_the_upstream_tag_and_marker(self):
        (self.directory / APK).write_bytes(b"apk")
        api = FakeGitHub()
        self.assertTrue(self.publish(api))
        release = api.releases[TAG]
        self.assertFalse(release["draft"])
        self.assertTrue(release["prerelease"])
        self.assertIn(MARKER, release["body"])
        self.assertIn(f"https://github.com/{wrapper.SHIORI['REPOSITORY']}/tree/{SHA}", release["body"])
        self.assertIn("- Shiori change", release["body"])
        self.assertEqual({APK, "LICENSE"}, set(api.files[TAG]))
        self.assertEqual("Shiori Preview", api.names[TAG])
        self.assertTrue(preview.is_owned_preview(release))

    def test_missing_shiori_apk_is_refused_before_anything_is_created(self):
        (self.directory / "Hoshi-Reader-preview-aaaaaaa-42-1-arm64-v8a.apk").write_bytes(b"apk")
        api = FakeGitHub()
        with self.assertRaises(FileNotFoundError):
            self.publish(api)
        self.assertEqual({}, api.releases)
        self.assertEqual({}, api.tags)

    def test_app_side_name_matches(self):
        kotlin = (Path(__file__).resolve().parents[2]
                  / "app/src/main/java/moe/antimony/hoshi/shiori/ShioriPreviewAssets.kt").read_text()
        self.assertIn(f'"{wrapper.SHIORI["APK_PREFIX"]}"', kotlin)


if __name__ == "__main__":
    unittest.main()
