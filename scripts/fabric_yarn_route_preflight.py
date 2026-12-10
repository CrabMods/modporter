#!/usr/bin/env python3
"""Experimental Fabric route diagnostic, never a route admission or source rewrite."""

import argparse
import json
from pathlib import Path
import re
import sys

from fabric.artifact import _read_artifact
from fabric.route import BUILD, HOPS, Refused, blockers, decode, inspect, json_object, pin_lock, properties, require, scan, tree_digest
from fabric_yarn_classes import descriptor_types, yarn_index

YARN_REASON = "Yarn sources need verified named/official mappings and per-use checks"
CONTRACT = "modporter.fabric-yarn-class-preflight.v1"
# A known literal declaration identifies the authored mapping revision, without
# interpreting arbitrary build logic or pretending the build itself ran.
DECLARATION = re.compile(r"""(?m)^[ \t]*mappings[ \t]+(["'])net\.fabricmc:yarn:(\$\{project\.yarn_mappings\}|[0-9.]+\+build\.[0-9]+):v2\1[ \t]*\r?$""")


def certificate(config_path, source, target, tree, reason):
    cfg = json_object(_read_artifact(config_path, 32768), "Fabric Yarn preflight input")
    require(set(cfg) == {"contract", "source", "target", "descriptors"} and cfg["contract"] == CONTRACT,
            "unexpected Fabric Yarn preflight contract")
    releases = []
    for key, version in (("source", source), ("target", target)):
        entry = cfg[key]
        require(isinstance(entry, dict) and set(entry) == {"revision", "archive", "sha256"} and
                all(isinstance(item, str) for item in entry.values()), "exact reviewed Yarn inputs required for both releases")
        revision = entry["revision"]
        require(re.fullmatch(re.escape(version) + r"\+build\.[0-9]{1,6}", revision),
                f"{key}: exact Minecraft and Yarn build version required")
        require(entry["archive"], f"{key}: Yarn archive path is empty")
        releases.append((revision, entry["sha256"], config_path.parent / entry["archive"], version))
    build = decode(tree, BUILD)
    declarations = list(DECLARATION.finditer(build))
    require(len(declarations) == 1, "authored Yarn coordinate not pinned by one supported declaration")
    authored = declarations[0][2]
    if authored == "${project.yarn_mappings}":
        authored = properties(tree).get("yarn_mappings")
    require(authored == releases[0][0], "source Yarn input revision differs from the authored declaration")
    requested = cfg["descriptors"]
    require(isinstance(requested, list) and 1 <= len(requested) <= 16 and
            all(isinstance(item, str) and re.search(r"Lnet/minecraft/", item) for item in requested),
            "provide one to sixteen requested Minecraft JVM descriptors")
    require(len(requested) == len(set(requested)), "duplicate Yarn descriptor request")
    src_revision, src_hash, src_archive, src_game = releases[0]
    dst_revision, dst_hash, dst_archive, dst_game = releases[1]
    src_names, src_ids = yarn_index(src_archive, src_hash, src_game)
    _, dst_ids = yarn_index(dst_archive, dst_hash, dst_game)
    intermediary = {item: item for item in src_ids}
    descriptors = []
    for query in requested:
        via = descriptor_types(query, src_names, intermediary)
        translated = descriptor_types(query, src_names, dst_ids)
        require(len(via) <= 8192 and len(translated) <= 8192, "translated descriptor exceeds report limit")
        descriptors.append({"source_named": query, "intermediary": via, "target_named": translated})
    return {"kind": CONTRACT, "blocker": reason, "input_tree_sha256": tree_digest(tree),
            "from": source, "to": target,
            "source": {"revision": src_revision, "sha256": src_hash},
            "target": {"revision": dst_revision, "sha256": dst_hash},
            "scope": "OPERATOR_REQUESTED_CLASS_DESCRIPTORS_ONLY",
            "provenance": "OPERATOR_REVIEWED_ARCHIVE_HASHES",
            "effective_gradle_mappings": "NOT_CHECKED", "source_use": "NOT_CHECKED",
            "member_exists": "NOT_CHECKED", "mixin": "NOT_CHECKED",
            "build": "NOT_RUN", "strict": "NOT_VERIFIED", "descriptors": descriptors}


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("command", choices=("plan",))
    p.add_argument("--src", type=Path, required=True)
    p.add_argument("--to", required=True)
    p.add_argument("--lock", type=Path, required=True)
    p.add_argument("--mapping-input", type=Path, required=True)
    a = p.parse_args(argv)
    try:
        require(not a.src.is_symlink(), "source must not be a symlink")
        tree = scan(a.src.resolve(strict=True))
        facts = inspect(tree)
        source = facts["minecraft"]
        require(HOPS.get(source) == a.to and a.to != "26.1.2",
                "Yarn class preflight only supports the obfuscated Fabric first hop")
        pin_lock(a.lock.read_bytes())
        reasons = blockers(tree, facts)
        require(facts["mapping_mode"] == "yarn" and YARN_REASON in reasons,
                "Yarn class preflight requires an existing Yarn source blocker")
        print("Fabric source migration refused: " + "; ".join(reasons), file=sys.stderr)
        try:
            evidence = certificate(a.mapping_input, source, a.to, tree, YARN_REASON)
        except (OSError, ValueError) as err:
            print(f"Yarn class preflight refused: {err}", file=sys.stderr)
            return 2
        print("Yarn blocker detail: " + json.dumps(evidence, ensure_ascii=True, sort_keys=True), file=sys.stderr)
        return 2
    except (OSError, ValueError) as err:
        print(f"Fabric source migration refused: {err}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
