"""Move one immutable component ZIP through draft, cold checks, promotion and public readback."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

from zip_consumer import digest, inspect, require


def gh(*args):
    return subprocess.check_output(["gh", *map(str, args)], text=True, encoding="utf8").strip()


def checked(directory, filename, version, expected):
    bundle = directory / filename
    checksum = directory / (filename + ".sha256")
    require(sorted(p.name for p in directory.iterdir()) == [filename, checksum.name],
            "Release must contain exactly the component ZIP and its checksum")
    actual = digest(bundle)
    require(checksum.read_text(encoding="ascii").split() == [actual, filename], "Release ZIP checksum mismatch")
    require(not expected or actual == expected, "Release ZIP differs from the accepted ZIP")
    inspect(bundle, version, actual)
    return actual


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["stage", "draft", "public", "promote"])
    args = parser.parse_args()
    tag = os.environ["MODPORTER_RELEASE_TAG"]
    require(re.fullmatch(r"v\d+\.\d+\.\d+", tag), "Invalid release tag")
    version = tag[1:]
    name = f"modporter-{version}-components.zip"
    expected = os.environ.get("ACCEPTED_SHA256", "")
    if args.action != "public" or expected:
        require(re.fullmatch(r"[0-9a-f]{64}", expected), "Missing accepted ZIP SHA-256")
    notes = Path("docs/releases") / (version + ".md")
    dist = Path("release-final" if args.action == "promote" else "dist")
    files = [name, name + ".sha256"]
    if args.action == "public":
        dist.mkdir()
        for filename in files:
            url = f"https://github.com/{os.environ['GITHUB_REPOSITORY']}/releases/download/{tag}/{filename}"
            subprocess.run(["curl.exe" if os.name == "nt" else "curl", "--proto", "=https",
                            "--proto-redir", "=https", "--fail", "--silent", "--show-error",
                            "--location", "--retry", "4", "--retry-all-errors", "--max-time", "300",
                            "--output", str(dist / filename), url], check=True)
        print("Verified public download", checked(dist, name, version, expected))
        return
    if args.action == "stage":
        require(notes.is_file() and notes.stat().st_size, "Missing release notes")
        releases = json.loads(gh("release", "list", "--limit", "100", "--json", "tagName,isDraft"))
        matches = [r for r in releases if r["tagName"] == tag]
        for host in ["ubuntu", "windows"]:
            checked(Path(host), name, version, expected)
        if not matches:
            require(not os.getenv("BUNDLE_SHA"), "Managed ports require an existing draft")
            gh("release", "create", tag, "--draft", "--prerelease", "--verify-tag",
               "--target", os.environ["RELEASE_COMMIT"], "--title", f"ModPorter {tag} Developer Preview",
               "--notes-file", notes, *(Path("ubuntu") / f for f in files))
        else:
            require(len(matches) == 1 and matches[0]["isDraft"], "Release already published")
            assets = json.loads(gh("release", "view", tag, "--json", "assets"))["assets"]
            missing = [f for f in files if f not in {a["name"] for a in assets}]
            if missing:
                gh("release", "upload", tag, *(Path("ubuntu") / f for f in missing))
    state = json.loads(gh("release", "view", tag, "--json", "isDraft,assets,targetCommitish"))
    require(state["isDraft"], "Refusing to change a published version")
    allowed = sorted(files + (["managed-port-commits.zip"] if os.getenv("BUNDLE_SHA") else []))
    require(sorted(a["name"] for a in state["assets"]) == allowed, "Unexpected draft contents")
    gh("release", "download", tag, "--pattern", name, "--pattern", name + ".sha256", "--dir", dist)
    print("Verified draft download", checked(dist, name, version, expected))
    if args.action == "promote":
        if os.getenv("BUNDLE_SHA"):
            gh("release", "delete-asset", tag, "managed-port-commits.zip", "--yes")
        gh("release", "edit", tag, "--draft=false", "--prerelease", "--verify-tag",
           "--title", f"ModPorter {tag} Developer Preview", "--notes-file", notes)
        result = json.loads(gh("release", "view", tag, "--json", "isDraft,assets"))
        require(not result["isDraft"] and sorted(a["name"] for a in result["assets"]) == files,
                "Unexpected published files")


if __name__ == "__main__":
    main()
