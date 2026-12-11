"""Resolve byte-exact inputs from explicit publisher/Gradle caches, never from the project.

This does not trust the cache, fabricate a Gradle execution record, or run Forge.
It records physical local paths for route and runtime builder inputs after SHA checks.
"""
import argparse
from collections import defaultdict
import json
import os
from pathlib import Path
import re
import stat

from managed_exact_native_evidence import _digest_file, _physical, _require

HERE = Path(__file__).resolve().parent
SPECIAL = {
    "forge435-official-srg-map": ("srg_to_official_1.19.2.tsrg", "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7"),
    "runtime-srg": ("forge1192-feature-datagen-runtime-1.0.1.jar", "8da6833d62b01be3dfdc24d96f0dddc1e3d29a683bda7e23fdfea4aada8302d9"),
}


def records(compiler_file, classpath_file):
    checked = re.compile(r"[A-Za-z0-9_.+()-]+")
    digest = re.compile(r"[a-f0-9]{64}")
    groups = {"modern": [], "target": [], "runtimeCompiler": []}
    for row in compiler_file.read_text(encoding="ascii").splitlines():
        role, sha, name = row.split("\t")
        _require(role in {"modern", "target"} and checked.fullmatch(name) and digest.fullmatch(sha), "Invalid compiler pin")
        groups[role].append((name,sha))
    for row in classpath_file.read_text(encoding="ascii").splitlines():
        sha, name = row.split("  ")
        _require(checked.fullmatch(name) and digest.fullmatch(sha), "Invalid runtime compiler pin")
        groups["runtimeCompiler"].append((name,sha))
    _require(tuple(map(len, groups.values())) == (4, 6, 101), "Incomplete published pin list")
    return groups


def resolve(roots, wanted):
    names = {name for name, _ in wanted}
    available = defaultdict(list)
    for root in roots:
        root = _physical(root)
        _require(root.is_dir(), "Cache root must be a physical directory")
        for folder, dirs, files in os.walk(root, followlinks=False):
            dirs.sort()
            for name in sorted(names.intersection(files)):
                path = Path(folder)/name
                if stat.S_ISREG(path.lstat().st_mode):
                    available[name].append(path)
    observed = {}
    selected = {}
    for name, want in sorted(set(wanted)):
        for path in available[name]:
            if path not in observed:
                observed[path] = _digest_file(path)
            if observed[path] == want:
                selected[(name,want)] = str(path)
                break
        else:
            raise ValueError(f"Missing exact {name} sha256={want}; {len(available[name])} same-name local candidates")
    return selected


def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("--cache-root", type=Path, action="append", required=True)
    a.add_argument("--new-output", type=Path, required=True)
    a.add_argument("--bootstrap-runtime", action="store_true", help="Resolve compiler closure before runtime JARs exist")
    p = a.parse_args()
    roots = tuple(p.cache_root)
    groups = records(HERE/"pinned-compiler-inputs.tsv", HERE/"runtime-src/compile-classpath-sha256.txt")
    special = dict(SPECIAL)
    if p.bootstrap_runtime:
        groups["target"] = groups["target"][1:]
        del special["runtime-srg"]
    found = resolve(roots, [x for seq in groups.values() for x in seq] + list(special.values()))
    bundle = {role: [{"path": found[k], "sha256": k[1]} for k in seq] for role,seq in groups.items()}
    bundle["special"] = {role: {"path": found[k], "sha256": k[1]} for role,k in special.items()}
    bundle["bootstrapRuntimeOnly"] = p.bootstrap_runtime
    bundle["schema"] = "modporter-local-exact-input-resolution-v1"
    output = p.new_output
    fd = os.open(output, os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd,"w",encoding="ascii") as f:
        json.dump(bundle, f, sort_keys=True, indent=2, ensure_ascii=True)
        f.write("\n")


if __name__ == "__main__":
    main()
