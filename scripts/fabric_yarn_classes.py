#!/usr/bin/env python3
"""Read-only Fabric Yarn named-class and JVM descriptor bridge, never a source rewrite."""
import argparse
from pathlib import Path
import re
import sys
from zipfile import BadZipFile, ZipFile

from fabric.artifact import _bounded_hash, _check_small_index, _open_artifact
from fabric.route import HASH, HOPS, Refused, render_json, require

OWNER = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*(?:/[A-Za-z_$][A-Za-z0-9_$]*)*")
CLASSES = re.compile(r"net/minecraft/class_[0-9]+(?:\$class_[0-9]+)*")
TINY = "mappings/mappings.tiny"
MANIFEST = "META-INF/MANIFEST.MF"


def yarn_index(path: Path, expected_sha: str, expected_version: str):
    require(isinstance(expected_sha, str) and HASH.fullmatch(expected_sha),
            "a reviewed SHA-256 for each Yarn v2 archive is required")
    with _open_artifact(path, 48 * 1024**2) as (raw, size):
        require(_bounded_hash(raw, size) == expected_sha, "Yarn archive SHA-256 differs")
        _check_small_index(raw, size)
        try:
            with ZipFile(raw) as z:
                names = z.namelist()
                require(len(names) == len(set(names)) and TINY in names and MANIFEST in names,
                        "Yarn archive must carry exactly one Tiny table and manifest")
                def read(member, cap):
                    item = z.getinfo(member)
                    require(0 < item.file_size <= cap and not item.flag_bits & 1, "invalid Yarn member size or encryption")
                    return z.read(item)
                manifest = read(MANIFEST, 16384).decode("utf-8").splitlines()
                version_rows = [line for line in manifest if line.lower().startswith("minecraft-version-id:")]
                require(version_rows == [f"Minecraft-Version-Id: {expected_version}"],
                        "Yarn manifest has wrong or ambiguous Minecraft version")
                table = read(TINY, 32 * 1024**2).decode("utf-8").splitlines()
        except (BadZipFile, NotImplementedError, RuntimeError) as err:
            raise Refused("invalid Yarn v2 archive") from err
    require(table and table[0] == "tiny\t2\t0\tintermediary\tnamed",
            "expected Tiny v2 intermediary-to-Yarn-named table")
    require(len(table) <= 800_000, "Yarn table row limit")
    by_named, by_intermediary = {}, {}
    for line in table[1:]:
        if not line or line.startswith("\t"):
            continue
        cells = line.split("\t")
        require(len(cells) == 3 and cells[0] == "c" and
                all(len(name) <= 1024 and OWNER.fullmatch(name) for name in cells[1:]),
                "invalid Tiny class mapping row")
        source, name = cells[1:]
        require(name not in by_named and source not in by_intermediary, "ambiguous Tiny class aliases")
        by_named[name] = source
        by_intermediary[source] = name
    require(by_named, "empty Tiny class mapping")
    return by_named, by_intermediary


def translate_type(type_name, src, target):
    require(isinstance(type_name, str) and OWNER.fullmatch(type_name),
            "invalid JVM internal class name")
    # This operation is explicitly only Minecraft class identity; leaving other
    # JVM types alone is not evidence of their availability or compatibility.
    if not type_name.startswith("net/minecraft/"):
        return type_name
    require(type_name in src and CLASSES.fullmatch(src[type_name]) and src[type_name] in target,
            f"no one-to-one intermediary class: {type_name}")
    return target[src[type_name]]


def descriptor_types(text, src, target):
    require(len(text) <= 4096, "descriptor outside supported length")
    def part(pos, void=False):
        start = pos
        while pos < len(text) and text[pos] == "[":
            pos += 1
        dim = pos - start
        require(dim <= 255 and pos < len(text), "invalid JVM descriptor array")
        code = text[pos]
        if code == "L":
            end = text.find(";", pos + 1)
            require(end != -1, "unterminated JVM object descriptor")
            actual = "L" + translate_type(text[pos + 1:end], src, target) + ";"
            return end + 1, "[" * dim + actual
        require(code in "BCDFIJSZ" or (void and dim == 0 and code == "V"), "invalid JVM descriptor type")
        return pos + 1, "[" * dim + code
    at, out, slots = 0, [], 0
    if text.startswith("("):
        at = 1
        out.append("(")
        while at < len(text) and text[at] != ")":
            at, typ = part(at)
            slots += 2 if typ in ("J", "D") else 1
            require(slots <= 255, "JVM method descriptor exceeds slot limit")
            out.append(typ)
        require(at < len(text) and text[at] == ")", "unterminated JVM method descriptor")
        pos, ret = part(at + 1, void=True)
        out += [")", ret]
    else:
        pos, typ = part(at)
        out.append(typ)
    require(pos == len(text), "trailing data in JVM descriptor")
    return "".join(out)


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("source", "target"):
        p.add_argument(f"--{k}-yarn", type=Path, required=True)
        p.add_argument(f"--{k}-sha256", required=True, help="independently reviewed exact Yarn v2 archive SHA-256")
    p.add_argument("--from", dest="source", required=True)
    p.add_argument("--to", dest="target", required=True)
    g = p.add_mutually_exclusive_group(required=True)
    g.add_argument("--class", dest="owner", help="internal Yarn class name (slash notation)")
    g.add_argument("--descriptor", help="JVM field or method descriptor; no member name")
    a = p.parse_args(argv)
    try:
        require(HOPS.get(a.source) == a.target and a.target != "26.1.2",
                "this bridge covers only the obfuscated Fabric first hop, not modern official-name targets")
        left, left_rev = yarn_index(a.source_yarn, a.source_sha256, a.source)
        right, right_rev = yarn_index(a.target_yarn, a.target_sha256, a.target)
        if a.owner is not None:
            require(a.owner.startswith("net/minecraft/"), "pass an exact Minecraft class")
            translated = translate_type(a.owner, left, right_rev)
            intermediate = left[a.owner]
        else:
            intermediate = descriptor_types(a.descriptor, left, {k:k for k in left_rev})
            translated = descriptor_types(a.descriptor, left, right_rev)
        doc = {"from": a.source, "to": a.target, "source_yarn_sha256": a.source_sha256,
               "target_yarn_sha256": a.target_sha256,
               "kind": "fabric-yarn-class-bridge", "intermediary": intermediate, "target_named": translated,
               "scope": "CLASS_AND_DESCRIPTOR_ONLY", "member_exists": "NOT_CHECKED", "source_write": "NOT_RUN",
               "build": "NOT_RUN", "strict": "NOT_VERIFIED"}
    except (Refused, OSError, UnicodeError, ValueError) as err:
        print(f"Fabric Yarn class bridge refused: {err}", file=sys.stderr)
        return 2
    sys.stdout.buffer.write(render_json(doc))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
