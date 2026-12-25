#!/usr/bin/env python3
"""SDK bytecode diff, lockfile generator, and api-types.json provenance verifier for neoforge@26.1.2 -> neoforge@26.2."""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys
import zipfile


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def parse_class_header(data: bytes):
    """Minimal JVM classfile parser extracting FQN, public fields, and public methods."""
    if len(data) < 10 or data[:4] != b"\xca\xfe\xba\xbe":
        return None
    pos = 8
    cp_count = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    cp: list[object] = [None] * cp_count
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == 1:  # Utf8
            ln = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            cp[i] = ("utf8", data[pos:pos + ln].decode("utf-8", errors="replace"))
            pos += ln
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            idx = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            cp[i] = (tag, idx)
        elif tag == 15:
            pos += 3
        else:
            return None
        i += 1

    def utf8(idx: int) -> str:
        if 0 < idx < cp_count and isinstance(cp[idx], tuple) and cp[idx][0] == "utf8":
            return cp[idx][1]
        return ""

    def cls_name(idx: int) -> str:
        if 0 < idx < cp_count and isinstance(cp[idx], tuple) and cp[idx][0] == 7:
            return utf8(cp[idx][1]).replace("/", ".")
        return ""

    _access, this_cls, _super_cls = struct.unpack_from(">HHH", data, pos)
    pos += 6
    iface_count = struct.unpack_from(">H", data, pos)[0]
    pos += 2 + 2 * iface_count

    fields: set[tuple[str, str, bool]] = set()
    fc = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    for _ in range(fc):
        f_acc, f_name, f_desc, attr_c = struct.unpack_from(">HHHH", data, pos)
        pos += 8
        if f_acc & 0x0001:  # ACC_PUBLIC
            fields.add((utf8(f_name), utf8(f_desc), bool(f_acc & 0x0008)))
        for _a in range(attr_c):
            _an, al = struct.unpack_from(">HI", data, pos)
            pos += 6 + al

    methods: set[tuple[str, str, bool]] = set()
    mc = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    for _ in range(mc):
        m_acc, m_name, m_desc, attr_c = struct.unpack_from(">HHHH", data, pos)
        pos += 8
        if m_acc & 0x0001:  # ACC_PUBLIC
            methods.add((utf8(m_name), utf8(m_desc), bool(m_acc & 0x0008)))
        for _a in range(attr_c):
            _an, al = struct.unpack_from(">HI", data, pos)
            pos += 6 + al

    return cls_name(this_cls), fields, methods


def scan_jars(jar_paths: list[Path]) -> tuple[dict[str, tuple[set, set]], dict | None]:
    classes: dict[str, tuple[set, set]] = {}
    version_json: dict | None = None
    for jar_path in jar_paths:
        with zipfile.ZipFile(jar_path) as zf:
            if version_json is None and "version.json" in zf.namelist():
                version_json = json.loads(zf.read("version.json").decode("utf-8"))
            for name in zf.namelist():
                if not name.endswith(".class"):
                    continue
                if not (
                    name.startswith("net/minecraft/")
                    or name.startswith("com/mojang/blaze3d/")
                    or name.startswith("net/neoforged/")
                ):
                    continue
                info = parse_class_header(zf.read(name))
                if info:
                    classes[info[0]] = (info[1], info[2])
    return classes, version_json


def moved_static_fields(c1: dict, c2: dict, old_cls: str, new_cls: str) -> list[str]:
    if old_cls not in c1 or new_cls not in c2:
        return []
    f1 = {n for (n, _d, st) in c1[old_cls][0] if st}
    f1_now = {n for (n, _d, st) in c2[old_cls][0] if st} if old_cls in c2 else set()
    f2 = {n for (n, _d, st) in c2[new_cls][0] if st}
    return sorted((f1 - f1_now) & f2)


def verify_catalog(catalog_path: Path, c1: dict, c2: dict) -> list[str]:
    errors: list[str] = []
    data = json.loads(catalog_path.read_text(encoding="utf-8"))
    for entry in data.get("types", []):
        src = entry["from"]
        dst = entry["to"]
        if src not in c1:
            errors.append(f"type.from missing from 26.1.2 SDK: {src}")
        if src in c2:
            errors.append(f"type.from still present in 26.2 SDK: {src}")
        if dst not in c2:
            errors.append(f"type.to missing from 26.2 SDK: {dst}")

    for entry in data.get("fields", []):
        owner = entry["owner"]
        name = entry["name"]
        t_owner = entry["targetOwner"]
        t_name = entry["targetName"]
        if owner not in c1 or not any(fn == name and st for (fn, _d, st) in c1[owner][0]):
            errors.append(f"field source missing in 26.1.2 SDK: {owner}.{name}")
        if owner in c2 and any(fn == name and st for (fn, _d, st) in c2[owner][0]):
            errors.append(f"field source still exists in 26.2 SDK: {owner}.{name}")
        if t_owner not in c2 or not any(fn == t_name and st for (fn, _d, st) in c2[t_owner][0]):
            errors.append(f"field target missing in 26.2 SDK: {t_owner}.{t_name}")

    for entry in data.get("methods", []):
        owner = entry["owner"]
        name = entry["name"]
        t_owner = entry["targetOwner"]
        t_name = entry["targetName"]
        if owner not in c1 or not any(mn == name for (mn, _d, _st) in c1[owner][1]):
            errors.append(f"method source missing in 26.1.2 SDK: {owner}#{name}")
        if owner in c2 and any(mn == name for (mn, _d, _st) in c2[owner][1]):
            errors.append(f"method source still exists in 26.2 SDK: {owner}#{name}")
        if t_owner not in c2 or not any(mn == t_name for (mn, _d, _st) in c2[t_owner][1]):
            errors.append(f"method target missing in 26.2 SDK: {t_owner}#{t_name}")

    for entry in data.get("refusedTypes", []):
        fqn = entry["fqn"]
        if fqn not in c1:
            errors.append(f"refusedType missing in 26.1.2 SDK: {fqn}")
        if fqn in c2:
            errors.append(f"refusedType still exists in 26.2 SDK: {fqn}")

    colors = (
        "WHITE", "ORANGE", "MAGENTA", "LIGHT_BLUE", "YELLOW", "LIME", "PINK", "GRAY",
        "LIGHT_GRAY", "CYAN", "PURPLE", "BLUE", "BROWN", "GREEN", "RED", "BLACK",
    )
    expected_single_desc = {
        "net.minecraft.world.level.block.Blocks": "Lnet/minecraft/world/level/block/Block;",
        "net.minecraft.world.item.Items": "Lnet/minecraft/world/item/Item;",
    }
    for entry in data.get("colorCollections", []):
        owner = entry["owner"]
        suffix = entry["suffix"]
        coll = entry["collectionField"]
        f1 = {fn: fd for (fn, fd, st) in c1.get(owner, (set(), set()))[0] if st}
        f2 = {fn: fd for (fn, fd, st) in c2.get(owner, (set(), set()))[0] if st}
        if coll not in f2 or "ColorCollection" not in f2[coll]:
            errors.append(f"colorCollection target missing or wrong type in 26.2 SDK: {owner}.{coll}")
        for color in colors:
            old_name = f"{color}_{suffix}"
            if f1.get(old_name) != expected_single_desc.get(owner):
                errors.append(f"colorCollection source missing/wrong type in 26.1.2 SDK: {owner}.{old_name}")
            if old_name in f2:
                errors.append(f"colorCollection source still exists in 26.2 SDK: {owner}.{old_name}")

    for entry in data.get("copperCollections", []):
        owner = entry["owner"]
        base = entry["baseField"]
        stem = entry["weatheredStem"]
        coll = entry["collectionField"]
        f1 = {fn: fd for (fn, fd, st) in c1.get(owner, (set(), set()))[0] if st}
        f2 = {fn: fd for (fn, fd, st) in c2.get(owner, (set(), set()))[0] if st}
        if coll not in f2 or "WeatheringCopperCollection" not in f2[coll]:
            errors.append(f"copperCollection target missing or wrong type in 26.2 SDK: {owner}.{coll}")
        all_names = (
            base,
            f"EXPOSED_{stem}", f"WEATHERED_{stem}", f"OXIDIZED_{stem}",
            f"WAXED_{base}",
            f"WAXED_EXPOSED_{stem}", f"WAXED_WEATHERED_{stem}", f"WAXED_OXIDIZED_{stem}",
        )
        for old_name in all_names:
            if f1.get(old_name) != expected_single_desc.get(owner):
                errors.append(f"copperCollection source missing/wrong type in 26.1.2 SDK: {owner}.{old_name}")
            if old_name != coll and old_name in f2:
                errors.append(f"copperCollection source still exists in 26.2 SDK: {owner}.{old_name}")

    bit2 = {fn: fd for (fn, fd, st) in c2.get("net.minecraft.tags.BlockItemTags", (set(), set()))[0] if st}
    for entry in data.get("blockItemTags", []):
        owner = entry["owner"]
        name = entry["name"]
        f1 = {fn: fd for (fn, fd, st) in c1.get(owner, (set(), set()))[0] if st}
        f2 = {fn: fd for (fn, fd, st) in c2.get(owner, (set(), set()))[0] if st}
        if name not in f1:
            errors.append(f"blockItemTag source missing in 26.1.2 SDK: {owner}.{name}")
        if name in f2:
            errors.append(f"blockItemTag source still exists in 26.2 SDK: {owner}.{name}")
        if name not in bit2 or "BlockItemTagId" not in bit2[name]:
            errors.append(f"blockItemTag target missing in 26.2 SDK: BlockItemTags.{name}")

    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-jar", action="append", type=Path, required=True, help="26.1.2 SDK JAR(s)")
    parser.add_argument("--target-jar", action="append", type=Path, required=True, help="26.2 SDK JAR(s)")
    parser.add_argument("--out-lock", type=Path, default=None, help="Output SDK lock JSON path")
    parser.add_argument("--out-diff", type=Path, default=None, help="Output SDK diff JSON path")
    parser.add_argument("--verify-catalog", type=Path, default=None, help="api-types.json path to verify")
    args = parser.parse_args(argv)

    src_jars = [p.resolve(strict=True) for p in args.source_jar]
    dst_jars = [p.resolve(strict=True) for p in args.target_jar]

    c1, v1 = scan_jars(src_jars)
    c2, v2 = scan_jars(dst_jars)

    removed = sorted(set(c1) - set(c2))
    added = sorted(set(c2) - set(c1))
    added_by_simple: dict[str, list[str]] = {}
    for cls in added:
        added_by_simple.setdefault(cls.rsplit(".", 1)[-1], []).append(cls)

    summary = {
        "route": "neoforge-26.1.2-to-neoforge-26.2",
        "sourceClassCount": len(c1),
        "targetClassCount": len(c2),
        "removedCount": len(removed),
        "addedCount": len(added),
        "entityTypeMovedFields": moved_static_fields(
            c1, c2, "net.minecraft.world.entity.EntityType", "net.minecraft.world.entity.EntityTypes"
        ),
        "blockEntityTypeMovedFields": moved_static_fields(
            c1, c2, "net.minecraft.world.level.block.entity.BlockEntityType",
            "net.minecraft.world.level.block.entity.BlockEntityTypes",
        ),
        "removedTopLevel": [r for r in removed if "$" not in r],
        "addedBySimple": {
            k: added_by_simple[k]
            for k in sorted(added_by_simple)
            if len(added_by_simple[k]) == 1 and "$" not in added_by_simple[k][0]
        },
    }

    if args.out_lock:
        lock = {
            "schema": "modporter.sdk-lock.v1",
            "route": "neoforge-26.1.2-to-neoforge-26.2",
            "source": {
                "platform": "neoforge@26.1.2",
                "versionJson": v1,
                "jars": [{"name": p.name, "size": p.stat().st_size, "sha256": sha256_file(p)} for p in src_jars],
            },
            "target": {
                "platform": "neoforge@26.2",
                "versionJson": v2,
                "jars": [{"name": p.name, "size": p.stat().st_size, "sha256": sha256_file(p)} for p in dst_jars],
            },
        }
        args.out_lock.parent.mkdir(parents=True, exist_ok=True)
        args.out_lock.write_text(json.dumps(lock, indent=2) + "\n", encoding="utf-8")

    if args.out_diff:
        args.out_diff.parent.mkdir(parents=True, exist_ok=True)
        args.out_diff.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")

    catalog_errors: list[str] = []
    if args.verify_catalog:
        catalog_errors = verify_catalog(args.verify_catalog.resolve(strict=True), c1, c2)

    result = {
        "sourceClassCount": len(c1),
        "targetClassCount": len(c2),
        "removedCount": len(removed),
        "addedCount": len(added),
        "entityTypeMovedFieldsCount": len(summary["entityTypeMovedFields"]),
        "blockEntityTypeMovedFieldsCount": len(summary["blockEntityTypeMovedFields"]),
        "catalogVerified": args.verify_catalog is not None and not catalog_errors,
        "catalogErrors": catalog_errors,
    }
    print(json.dumps(result, indent=2))
    return 1 if catalog_errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
