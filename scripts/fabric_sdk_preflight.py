#!/usr/bin/env python3
"""Read-only generic Fabric H1 build-pin preflight. It never resolves or builds."""
from __future__ import annotations

import argparse
from hashlib import sha256
import os
from pathlib import Path
import re
import stat
import sys
from xml.etree import ElementTree as ET

from fabric.route import HASH, REMAP, Refused, pin_lock, render_json, require

PROFILE = "fabric-1.21.1-loom-1.14"
TARGET = "1.21.1"
MARKER = REMAP + ".gradle.plugin"
IMPLEMENTATION = "net.fabricmc:fabric-loom"
RELEASE = re.compile(r"[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}")
MAVEN = "{http://maven.apache.org/POM/4.0.0}"
MAX_METADATA = 1024**2
MAX_GRADLE_ZIP = 512 * 1024**2


def check_file(path: Path, limit: int, expected: str | None = None):
    require(stat.S_ISREG(path.lstat().st_mode), f"expected a regular file: {path.name}")
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0)
    with os.fdopen(os.open(path, flags), "rb") as f:
        first = os.fstat(f.fileno())
        require(stat.S_ISREG(first.st_mode) and 0 < first.st_size <= limit,
                f"invalid preflight file size: {path.name}")
        bytes_left = first.st_size
        if expected is None or limit == MAX_METADATA:
            raw = f.read(bytes_left + 1)
            require(len(raw) == bytes_left, f"preflight file changed: {path.name}")
            fingerprint = sha256(raw).hexdigest()
        else:
            hasher = sha256()
            while bytes_left:
                block = f.read(min(bytes_left, 1024**2))
                require(block, f"preflight file truncated: {path.name}")
                bytes_left -= len(block)
                hasher.update(block)
            fingerprint = hasher.hexdigest()
            require(not f.read(1), f"preflight file grew: {path.name}")
            raw = None
        last = os.fstat(f.fileno())
        require((first.st_dev, first.st_ino, first.st_size, first.st_mtime_ns, first.st_ctime_ns) ==
                (last.st_dev, last.st_ino, last.st_size, last.st_mtime_ns, last.st_ctime_ns),
                f"preflight file changed: {path.name}")
    require(expected is None or fingerprint == expected, f"SHA-256 mismatch: {path.name}")
    return raw, fingerprint, first.st_size


def version(value: str) -> tuple[int, ...]:
    require(RELEASE.fullmatch(value), "this preflight requires exact three-part release versions")
    return tuple(map(int, value.split(".")))


def marker_fields(raw: bytes, loom: str) -> None:
    # Parse only bounded, independently pinned UTF-8 metadata; no DTD/entity
    # expansion or network. Marker and implementation have different roles.
    xml = raw.decode("utf-8")
    require("<!DOCTYPE" not in xml and "<!ENTITY" not in xml,
            "marker POM must not contain declarations")
    try:
        root = ET.fromstring(xml)
    except ET.ParseError as err:
        raise Refused("malformed marker POM") from err

    def child(node, name):
        tags = node.findall(MAVEN + name)
        require(len(tags) == 1, f"marker POM needs one {name}")
        return tags[0]

    def val(node, name):
        tag = child(node, name)
        require(len(tag) == 0, f"marker POM needs literal {name}")
        return (tag.text or "").strip()

    require(root.tag == MAVEN + "project" and val(root, "modelVersion") == "4.0.0",
            "unsupported marker POM model")
    require(tuple(val(root, k) for k in ("groupId", "artifactId", "version", "packaging")) ==
            (REMAP, MARKER, loom, "pom"), "wrong Fabric H1 marker coordinates")
    require(not any(root.find(MAVEN + k) is not None for k in
                    ("parent", "profiles", "dependencyManagement", "repositories", "pluginRepositories", "distributionManagement", "relocation")),
            "marker POM includes unsupported indirect resolution")
    ds = child(root, "dependencies")
    deps = list(ds)
    require(len(deps) == 1 and deps[0].tag == MAVEN + "dependency" and
            tuple(val(deps[0], k) for k in ("groupId", "artifactId", "version")) == ("net.fabricmc", "fabric-loom", loom) and
            {e.tag for e in deps[0]} == {MAVEN + k for k in ("groupId", "artifactId", "version")},
            "marker POM does not point to the exact Loom implementation")


def evaluate(raw: bytes, archive: Path | None, marker: Path | None, marker_pin: str | None) -> dict:
    sdk, lock_sha = pin_lock(raw)
    h1 = sdk[TARGET]
    loom, gradle, _loader = (version(h1[k]) for k in ("loom", "gradle", "loader"))
    # Judge only this explicitly selected profile; never reinterpret source-only
    # route pins. Older and newer unrelated build families remain out of scope.
    require(loom[:2] == (1, 14), "generic H1 preflight covers Loom 1.14.x and the modern remap plugin only")
    require(gradle[0] == 9 and gradle >= (9, 2, 0), "Loom 1.14.x requires Gradle 9.2+ in the reviewed 9.x profile")
    require((marker is None) == (marker_pin is None), "pass marker POM and its independently verified SHA-256 together")
    sources = {
        "gradle_binary_zip": {"name": f"gradle-{h1['gradle']}-bin.zip",
                              "expected_sha256": h1["gradle_sha256"], "state": "NOT_CHECKED"},
        "loom_marker": {"coordinate": f"{REMAP}:{MARKER}:{h1['loom']}", "state": "NOT_CHECKED"},
        "loom_implementation": {"coordinate": f"{IMPLEMENTATION}:{h1['loom']}", "state": "NOT_CHECKED"},
        "loader": {"coordinate": f"net.fabricmc:fabric-loader:{h1['loader']}", "state": "NOT_CHECKED"},
    }
    if archive is not None:
        _, observed, size = check_file(archive, MAX_GRADLE_ZIP, h1["gradle_sha256"])
        sources["gradle_binary_zip"].update(state="MATCHES_LOCK", sha256=observed, bytes=size)
    if marker is not None:
        require(HASH.fullmatch(marker_pin), "invalid independently verified marker SHA-256")
        marker_raw, observed, size = check_file(marker, MAX_METADATA, marker_pin)
        marker_fields(marker_raw, h1["loom"])
        sources["loom_marker"].update(state="MATCHES_EXTERNAL_PIN_AND_COORDINATE", sha256=observed, bytes=size)
    return {
        "kind": "fabric-h1-sdk-pin-preflight", "profile": PROFILE, "target": TARGET,
        "sdk_lock_sha256": lock_sha, "required_java": 21, "required_plugin": REMAP,
        "pins": "COMPATIBLE_IN_REVIEWED_PROFILE", "inputs": sources,
        "java_available": "NOT_CHECKED", "resolution": "NOT_RUN",
        "compilation": "NOT_RUN", "strict": "NOT_VERIFIED",
    }


def main(argv=None):
    parse = argparse.ArgumentParser(description=__doc__)
    parse.add_argument("--lock", required=True, type=Path, help="same exact lock used by the Fabric source route")
    parse.add_argument("--gradle-zip", type=Path, help="optional completed original Gradle binary ZIP")
    parse.add_argument("--marker-pom", type=Path, help="optional official modern Fabric Maven marker")
    parse.add_argument("--trusted-marker-sha256", help="independently verified SHA-256 for that POM")
    args = parse.parse_args(argv)
    try:
        raw, _, _ = check_file(args.lock, MAX_METADATA)
        doc = evaluate(raw, args.gradle_zip, args.marker_pom, args.trusted_marker_sha256)
    except (Refused, OSError, UnicodeError, ValueError) as err:
        print(f"Fabric SDK pin preflight refused: {err}", file=sys.stderr)
        return 2
    sys.stdout.buffer.write(render_json(doc))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
