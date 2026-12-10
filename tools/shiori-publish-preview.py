#!/usr/bin/env python3
"""Publish a Shiori preview prerelease with upstream Hoshi's publisher (tools/publish-preview.py).

Same tag (apk-preview-<sha7>-<run>-<attempt>), annotated-tag and body marker, and the same
"publish the new one, then delete only older owned previews" logic, so the app's preview
channel (GitHubPreviewRepository) reads it as is. Only the repository, the APK name prefix,
the ABIs and the release title are Shiori's. Same arguments as tools/publish-preview.py.
"""

import importlib.util
from pathlib import Path

SHIORI = {
    "REPOSITORY": "Daiwa-Scholars-Two-Thousand-Twenty-VIBE/Hoshi-Reader-Android",
    # Must match previewApkNames() in app/src/main/java/moe/antimony/hoshi/shiori/ShioriPreviewAssets.kt.
    "APK_PREFIX": "Shiori-preview",
    "APK_ABIS": ("arm64-v8a",),
    "RELEASE_NAME": "Shiori Preview",
}


def load():
    """Upstream's publisher module, configured for Shiori."""
    spec = importlib.util.spec_from_file_location(
        "shiori_publish_preview_upstream", Path(__file__).with_name("publish-preview.py"),
    )
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    for name, value in SHIORI.items():
        if not hasattr(module, name):
            raise RuntimeError(f"tools/publish-preview.py lost the Shiori hook {name}")
        setattr(module, name, value)
    return module


if __name__ == "__main__":
    load().main()
