#!/usr/bin/env python3
"""Shiori version names and Android versionCodes, for stable releases and previews.

Stable tag ``vX.Y.Z-shiori.N`` (upstream Hoshi version + Shiori build number):
    versionName = X.Y.Z-shiori.N
    versionCode = (X * 10000 + Y * 100 + Z) * 100 + N        v1.5.0-shiori.3 -> 1050003

Preview (every green push to main): the newest stable tag's name and code, unchanged.
Android installs an APK over one with the same versionCode, so a preview installs over the
newest stable, the next preview installs over it, and the next stable tag (always a higher
code) installs over any preview. The in-app updater reads the name the same way, so on a
preview it offers the next stable release and nothing older.

    python3 tools/shiori_version.py release v1.5.0-shiori.3   # GITHUB_OUTPUT lines
    python3 tools/shiori_version.py preview                    # newest tag from `git tag`
"""

import argparse
import re
import subprocess
import sys

TAG = re.compile(r"^v([0-9]+)\.([0-9]+)\.([0-9]+)-shiori\.([0-9]+)$")


def parse(tag):
    """Returns (major, minor, patch, build) or raises ValueError."""
    match = TAG.fullmatch(tag)
    if match is None:
        raise ValueError(f"Tag must look like v1.5.0-shiori.3. Got: {tag}")
    major, minor, patch, build = (int(part) for part in match.groups())
    if not (1 <= build <= 99 and minor <= 99 and patch <= 99):
        raise ValueError(f"Out of range (minor and patch 0-99, Shiori build 1-99): {tag}")
    return major, minor, patch, build


def version_code(tag):
    major, minor, patch, build = parse(tag)
    return (major * 10000 + minor * 100 + patch) * 100 + build


def version_name(tag):
    parse(tag)
    return tag.removeprefix("v")


def newest(tags):
    """The highest stable tag; anything that is not a valid Shiori tag is ignored."""
    valid = []
    for tag in tags:
        try:
            valid.append((version_code(tag), tag))
        except ValueError:
            continue
    if not valid:
        raise ValueError("No vX.Y.Z-shiori.N tag found")
    return max(valid)[1]


def outputs(tag):
    return {"tag": tag, "version_name": version_name(tag), "version_code": str(version_code(tag))}


def git_tags():
    result = subprocess.run(
        ["git", "tag", "--list", "v*-shiori.*"], check=True, capture_output=True, text=True,
    )
    return result.stdout.split()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    release = commands.add_parser("release", help="name and code for one stable tag")
    release.add_argument("tag")
    preview = commands.add_parser("preview", help="name and code for a preview build")
    preview.add_argument("tags", nargs="*", help="stable tags to choose from (default: git tag)")
    args = parser.parse_args(argv)
    try:
        tag = args.tag if args.command == "release" else newest(args.tags or git_tags())
        values = outputs(tag)
    except ValueError as error:
        print(error, file=sys.stderr)
        return 1
    for key, value in values.items():
        print(f"{key}={value}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
