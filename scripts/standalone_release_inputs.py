"""Reuse exact public archives without sharing Gradle SDKs or build state."""

import argparse
import hashlib
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
from urllib.request import urlopen

FIXTURE_REPO = "Theta-Dev/ConstructionWand"
FIXTURE_REVISION = "bc64f11a7d799e921995821878a031bcfde4e22a"
FIXTURE_ARCHIVE = "constructionwand-source.zip"
BIGTREES_REPO = "vidaj/bigtrees"
BIGTREES_REVISION = "75170fcd05caa49296f7e2f4a99d352813070277"
BIGTREES_ARCHIVE = "bigtrees-1.8.9-source.zip"
GRADLE_49_ARCHIVE = "gradle-4.9-bin.zip"

# The last column is the Gradle wrapper's URL-specific cache directory.
GRADLE_ARCHIVES = (
    ("gradle-8.14.4-bin.zip",
     "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d",
     "92wwslzcyst3phie3o264zltu"),
    ("gradle-9.2.1-bin.zip",
     "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f",
     "2t0n5ozlw9xmuyvbp7dnzaxug"),
)
ARCHIVES = {
    FIXTURE_ARCHIVE: (
        f"https://codeload.github.com/{FIXTURE_REPO}/zip/{FIXTURE_REVISION}",
        "28ce18525e5adfae916134985ec121270f1738ccfbb72d87fc75f62c4122d90f",
    ),
    BIGTREES_ARCHIVE: (
        f"https://codeload.github.com/{BIGTREES_REPO}/zip/{BIGTREES_REVISION}",
        "a43152b4c6f99cb5e1364db86a1fb19be129d3f0339b41e549d0a265497574f6",
    ),
    GRADLE_49_ARCHIVE: (
        f"https://services.gradle.org/distributions/{GRADLE_49_ARCHIVE}",
        "e66e69dce8173dd2004b39ba93586a184628bc6c28461bc771d6835f7f9b0d28",
    ),
    **{name: (f"https://services.gradle.org/distributions/{name}", checksum)
       for name, checksum, _ in GRADLE_ARCHIVES},
}


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def artifact_name():
    identity = "\n".join(f"{name} {url} {digest}" for name, (url, digest) in ARCHIVES.items())
    return f"modporter-verified-inputs-{hashlib.sha256(identity.encode()).hexdigest()}"


def verify_archive(path, name):
    expected = ARCHIVES[name][1]
    if not path.is_file() or sha256(path) != expected:
        raise RuntimeError(f"Missing or invalid pinned archive: {path} (expected SHA-256 {expected})")


def fetch_archive(directory, name):
    directory.mkdir(parents=True, exist_ok=True)
    destination = directory / name
    url, expected = ARCHIVES[name]
    if destination.is_file() and sha256(destination) == expected:
        print(f"Reused verified {name}", flush=True)
        return
    print(f"Downloading {name}", flush=True)
    with TemporaryDirectory(dir=directory) as staging:
        downloaded = Path(staging) / name
        with urlopen(url, timeout=60) as source, downloaded.open("xb") as target:
            shutil.copyfileobj(source, target)
        verify_archive(downloaded, name)
        downloaded.replace(destination)


def stage_gradle_archives(inputs, gradle_home):
    for name, _, url_cache_key in GRADLE_ARCHIVES:
        destination = gradle_home / "wrapper" / "dists" / Path(name).stem / url_cache_key / name
        destination.parent.mkdir(parents=True)
        shutil.copyfile(inputs / name, destination)
        verify_archive(destination, name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--verify-only", action="store_true")
    arguments = parser.parse_args()
    for archive_name in ARCHIVES:
        if arguments.verify_only:
            verify_archive(arguments.directory / archive_name, archive_name)
        else:
            fetch_archive(arguments.directory, archive_name)
