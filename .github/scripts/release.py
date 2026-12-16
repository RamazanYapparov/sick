"""Validate a pushed tag and collect commit subjects from a full checkout."""

import re
import subprocess
import sys
from pathlib import Path

NUMBER = r"(?:0|[1-9][0-9]*)"
IDENTIFIER = rf"(?:{NUMBER}|[0-9]*[A-Za-z-][0-9A-Za-z-]*)"
TAG = re.compile(
    rf"v?(?P<version>(?P<core>{NUMBER}\.{NUMBER}\.{NUMBER})"
    rf"(?:-(?P<pre>{IDENTIFIER}(?:\.{IDENTIFIER})*))?"
    r"(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?)"
)


def git(*args):
    return subprocess.check_output(["git", *args], encoding="utf-8").strip()


def native_version(core):
    # jpackage on macOS requires a positive major. Compose also checks MSI bounds.
    major, minor, patch = map(int, core.split("."))
    return f"{max(1, min(major, 255))}.{min(minor, 255)}.{min(patch, 65535)}"


def notes(prerelease):
    # A stable release also covers commits already shipped in its release candidates.
    matches = []
    for tag in git("tag", "--merged", "HEAD", "--no-contains", "HEAD").splitlines():
        parsed = TAG.fullmatch(tag)
        if parsed and (prerelease or not parsed["pre"]):
            matches.append("--match=" + tag)
    revision = "HEAD"
    if matches:
        previous = git("describe", "--tags", "--abbrev=0", *matches, "HEAD")
        revision = f"refs/tags/{previous}..HEAD"
    return git("log", "--reverse", "--format=- %s", revision) + "\n"


if __name__ == "__main__":
    tag = TAG.fullmatch(sys.argv[1])
    if not tag:
        print("Ignoring a tag outside SemVer", file=sys.stderr)
        sys.exit(0)

    prerelease = bool(tag["pre"])
    Path("release-notes.md").write_text(notes(prerelease), encoding="utf-8")
    print("version=" + tag["version"])
    print("native=" + native_version(tag["core"]))
    print("prerelease=" + str(prerelease).lower())
    print("commit=" + git("rev-parse", "HEAD"))
