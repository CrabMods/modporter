#!/usr/bin/env python3
"""Audit input resources only; this is not a native or whole-mod test."""
import argparse
import collections
import hashlib
import json
import pathlib
import re
import tarfile
import zipfile

RELEASE_SHA = "56d3e2f94deb64ce066bf528477001078d9578b3252113777969c19b764707fb"
TARGET_ARCHIVE_SHA = "9d6b1ce0ff3a1f08cfc8e21d1ac50b9bd11d68a33d7aadba7c23bd74f3c7a765"
ORIGINAL_ARCHIVE_SHA = "8b087513a8873fb70bf1c0f381ea112f50ac804cad7c2906916d5294bd0947d0"
NAMESPACE = re.compile(r"^(?:assets|data)/transport/")

def require_sha(path, expected):
    with open(path, "rb") as stream:
        real = hashlib.file_digest(stream, "sha256").hexdigest() if hasattr(hashlib, "file_digest") else hashlib.sha256(stream.read()).hexdigest()
    if real != expected:
        raise ValueError(f"{path.name}: expected {expected}, got {real}")

def release_files(path):
    with zipfile.ZipFile(path) as archive:
        return {p: archive.read(p) for p in archive.namelist()
                if NAMESPACE.match(p) and not p.endswith("/") and not p.endswith(".cache")}

def source_files(path, donor=False):
    files = {}
    classes = set()
    with tarfile.open(path, "r:gz") as archive:
        scope = re.compile(r"^(?:API/|Transport/)?src/(?:main|generated)/resources/(.*)$" if donor else
                           r"^src/(?:main|generated)/resources/(.*)$")
        java_scope = re.compile(r"^(?:API/|Transport/)?src/main/java/(.+)\.java$" if donor else
                                r"^src/main/java/(.+)\.java$")
        for m in archive:
            if not m.isfile() or "/" not in m.name:
                continue
            p = m.name.split("/", 1)[1]
            java = java_scope.fullmatch(p)
            if java:
                classes.add(java[1])
            resource = scope.fullmatch(p)
            if resource and NAMESPACE.match(resource[1]) and not resource[1].endswith(".cache"):
                key = resource[1]
                with archive.extractfile(m) as member:
                    value = member.read()
                if key in files and files[key] != value:
                    raise ValueError(f"conflicting duplicate resource {key}")
                files[key] = value
    return files, classes

def semantic_hash(path, value):
    if path.endswith(".json"):
        value = json.dumps(json.loads(value), ensure_ascii=False, sort_keys=True,
                           separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(value).hexdigest()

def compare(before, after):
    groups = collections.defaultdict(lambda: collections.defaultdict(list))
    for p in sorted(before.keys() | after.keys()):
        parts = p.split("/", 3)
        top, _, kind = parts[:3]
        if len(parts) == 3:
            kind = "_root"
        group = groups[f"{top}/{kind}"]
        if p not in before:
            group["added"].append(p)
        elif p not in after:
            group["missing"].append(p)
        else:
            status = "same" if semantic_hash(p, before[p]) == semantic_hash(p, after[p]) else "changed"
            group[status].append(p)
    return groups

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("release", "original", "donor"):
        parser.add_argument(key, type=pathlib.Path)
    args = parser.parse_args()
    require_sha(args.release, RELEASE_SHA)
    require_sha(args.original, ORIGINAL_ARCHIVE_SHA)
    require_sha(args.donor, TARGET_ARCHIVE_SHA)
    rf = release_files(args.release)
    of, oc = source_files(args.original)
    tf, tc = source_files(args.donor, donor=True)
    payload = {
        "schema": "transport-resource-audit-v1",
        "status": "STATIC_EVIDENCE_ONLY",
        "original_release_file": 3386772,
        "controls": {"original": ORIGINAL_ARCHIVE_SHA, "donor": TARGET_ARCHIVE_SHA,
                     "release": RELEASE_SHA},
        "metrics": {"release_resources": len(rf), "original_source_resources": len(of),
                    "donor_resources": len(tf), "original_java_paths": len(oc),
                    "donor_java_paths": len(tc), "shared_java_paths": len(oc & tc)},
        "release_to_original_source": compare(rf, of),
        "release_to_target_donor": compare(rf, tf),
        "unmatched_original_java_paths": sorted(oc - tc),
        "note": ("Java path differences may include renames. Static resources and class paths "
                 "do not prove registry, client, server, feature or save compatibility."),
    }
    print(json.dumps(payload, indent=2, sort_keys=True))

if __name__ == "__main__":
    main()
