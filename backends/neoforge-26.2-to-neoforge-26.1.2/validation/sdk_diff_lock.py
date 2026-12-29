#!/usr/bin/env python3
"""SDK bytecode diff, lockfile generator, and api-types.json provenance verifier for neoforge@26.2 -> neoforge@26.1.2."""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re
import struct
import zipfile

ROUTE_ID = "neoforge-26.2-to-neoforge-26.1.2"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def parse_class_header(data: bytes):
    """Minimal JVM classfile parser extracting FQN, public fields/methods, and all non-synthetic members."""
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

    _access, this_cls, super_cls = struct.unpack_from(">HHH", data, pos)
    pos += 6
    iface_count = struct.unpack_from(">H", data, pos)[0]
    pos += 2 + 2 * iface_count

    fields: set[tuple[str, str, bool]] = set()
    all_fields: set[str] = set()
    fc = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    for _ in range(fc):
        f_acc, f_name, f_desc, attr_c = struct.unpack_from(">HHHH", data, pos)
        pos += 8
        fn = utf8(f_name)
        if not (f_acc & 0x1000) and "$" not in fn:
            all_fields.add(fn)
        if f_acc & 0x0001:  # ACC_PUBLIC
            fields.add((fn, utf8(f_desc), bool(f_acc & 0x0008)))
        for _a in range(attr_c):
            _an, al = struct.unpack_from(">HI", data, pos)
            pos += 6 + al

    methods: set[tuple[str, str, bool]] = set()
    all_methods: set[str] = set()
    all_method_descs: set[str] = set()
    mc = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    for _ in range(mc):
        m_acc, m_name, m_desc, attr_c = struct.unpack_from(">HHHH", data, pos)
        pos += 8
        mn = utf8(m_name)
        md = utf8(m_desc)
        if not (m_acc & 0x1000) and not (m_acc & 0x0040) and mn not in ("<init>", "<clinit>") and "$" not in mn:
            all_methods.add(mn)
            all_method_descs.add(f"{mn}{md}")
        if m_acc & 0x0001:  # ACC_PUBLIC
            methods.add((mn, md, bool(m_acc & 0x0008)))
        for _a in range(attr_c):
            _an, al = struct.unpack_from(">HI", data, pos)
            pos += 6 + al

    return cls_name(this_cls), fields, methods, cls_name(super_cls), all_fields, all_methods, all_method_descs


def scan_jars(jar_paths: list[Path]):
    classes: dict[str, tuple[set, set]] = {}
    all_members: dict[str, tuple[str, set[str], set[str], set[str]]] = {}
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
                    all_members[info[0]] = (info[3], info[4], info[5], info[6])
    return classes, version_json, all_members


def build_mixin_target_index(
    m_src: dict[str, tuple[str, set[str], set[str], set[str]]],
    m_dst: dict[str, tuple[str, set[str], set[str], set[str]]],
    catalog_path: Path | None,
    src_sha: str,
    dst_sha: str,
) -> dict:
    renames: dict[str, str] = {}
    renames_internal: dict[str, str] = {}
    if catalog_path and catalog_path.is_file():
        cat = json.loads(catalog_path.read_text(encoding="utf-8"))
        for row in cat.get("types", []):
            renames[row["from"]] = row["to"]
            renames_internal[row["from"].replace(".", "/")] = row["to"].replace(".", "/")

    desc_re = re.compile(r"L([A-Za-z0-9_$/]+);")

    def remap_desc(sig: str) -> str:
        return desc_re.sub(lambda m: f"L{renames_internal.get(m.group(1), m.group(1))};", sig)

    def find_in_super(cls_dst: str, member: str, is_method: bool) -> str:
        seen = {cls_dst}
        cur = m_dst.get(cls_dst, ("", set(), set(), set()))[0]
        while cur and cur not in seen and cur in m_dst:
            seen.add(cur)
            sup, sf, sm, _ = m_dst[cur]
            if member in (sm if is_method else sf):
                return cur
            cur = sup
        return ""

    targets: dict[str, dict] = {}
    for cls_src in sorted(m_src):
        cls_dst = renames.get(cls_src, cls_src)
        if cls_dst not in m_dst:
            continue
        _, f1, meth1, mdesc1 = m_src[cls_src]
        _, f2, meth2, mdesc2 = m_dst[cls_dst]
        rem_m = sorted(meth1 - meth2)
        rem_f = sorted(f1 - f2)
        rem_m_set = set(rem_m)
        rem_descs = sorted(
            sig for sig in mdesc1
            if sig.split("(", 1)[0] not in rem_m_set and remap_desc(sig) not in mdesc2
        )
        if not rem_m and not rem_f and not rem_descs:
            continue
        entry: dict = {}
        if cls_src != cls_dst:
            entry["sourceClass"] = cls_src
        if rem_m:
            entry["removedMethods"] = {mn: find_in_super(cls_dst, mn, True) for mn in rem_m}
        if rem_f:
            entry["removedFields"] = {fn: find_in_super(cls_dst, fn, False) for fn in rem_f}
        if rem_descs:
            entry["removedMethodDescs"] = rem_descs
            # A surviving name alone cannot prove that a handler still binds.
            changed_names = {sig.split("(", 1)[0] for sig in rem_descs}
            entry["targetOverloads"] = sorted(
                sig for sig in mdesc2 if sig.split("(", 1)[0] in changed_names
            )
        targets[cls_dst] = entry

    return {
        "schema": "modporter.nf262to2612.mixin-target-diff.v2",
        "sourceSha256": src_sha,
        "targetSha256": dst_sha,
        "targetClassCount": len(targets),
        "targets": targets,
    }


def extract_jar_asset_ids(jar_paths: list[Path], prefix: str, suffix: str) -> set[str]:
    ids: set[str] = set()
    for jar_path in jar_paths:
        with zipfile.ZipFile(jar_path) as zf:
            for name in zf.namelist():
                if name.startswith(prefix) and name.endswith(suffix):
                    rel = name[len(prefix):-len(suffix)]
                    if "/" not in rel and rel:
                        ids.add(rel)
    return ids


def verify_catalog(
    catalog_path: Path,
    c_src: dict,
    c_dst: dict,
    src_jars: list[Path],
    dst_jars: list[Path],
) -> list[str]:
    """Verify reverse 26.2 -> 26.1.2 api-types.json entries against paired SDK bytecode."""
    errors: list[str] = []
    data = json.loads(catalog_path.read_text(encoding="utf-8"))
    if data.get("from") != "neoforge@26.2" or data.get("to") != "neoforge@26.1.2":
        errors.append(f"route mismatch in catalog: {data.get('from')} -> {data.get('to')}")

    for entry in data.get("types", []):
        src = entry["from"]
        dst = entry["to"]
        if src not in c_src:
            errors.append(f"type.from missing from 26.2 SDK: {src}")
        if src in c_dst:
            errors.append(f"type.from still present in 26.1.2 SDK: {src}")
        if dst not in c_dst:
            errors.append(f"type.to missing from 26.1.2 SDK: {dst}")

    for entry in data.get("fields", []):
        owner = entry["owner"]
        name = entry["name"]
        t_owner = entry["targetOwner"]
        t_name = entry["targetName"]
        if owner not in c_src or not any(fn == name and st for (fn, _d, st) in c_src[owner][0]):
            errors.append(f"field source missing in 26.2 SDK: {owner}.{name}")
        if owner in c_dst and any(fn == name and st for (fn, _d, st) in c_dst[owner][0]):
            errors.append(f"field source still exists in 26.1.2 SDK: {owner}.{name}")
        if t_owner not in c_dst or not any(fn == t_name and st for (fn, _d, st) in c_dst[t_owner][0]):
            errors.append(f"field target missing in 26.1.2 SDK: {t_owner}.{t_name}")

    for entry in data.get("methods", []):
        owner = entry["owner"]
        name = entry["name"]
        t_owner = entry["targetOwner"]
        t_name = entry["targetName"]
        if owner not in c_src or not any(mn == name for (mn, _d, _st) in c_src[owner][1]):
            errors.append(f"method source missing in 26.2 SDK: {owner}#{name}")
        if owner in c_dst and any(mn == name for (mn, _d, _st) in c_dst[owner][1]):
            errors.append(f"method source still exists in 26.1.2 SDK: {owner}#{name}")
        if t_owner not in c_dst or not any(mn == t_name for (mn, _d, _st) in c_dst[t_owner][1]):
            errors.append(f"method target missing in 26.1.2 SDK: {t_owner}#{t_name}")
        if (owner, name) == ("net.minecraft.util.LightCoordsUtil", "getLightCoords"):
            params = ["net.minecraft.world.level.BlockAndLightGetter", "net.minecraft.core.BlockPos"]
            desc = "(" + "".join("L" + p.replace(".", "/") + ";" for p in params) + ")I"
            if (entry["parameters"] != params or t_owner != "net.minecraft.client.renderer.LevelRenderer"
                    or t_name != name):
                errors.append("unexpected getLightCoords mapping for block entity rendering")
            for side, classes, cls in (("26.2", c_src, owner), ("26.1.2", c_dst, t_owner)):
                if cls in classes and (name, desc, True) not in classes[cls][1]:
                    errors.append(f"missing public static {cls}#{name}{desc} in {side} SDK")

    for entry in data.get("refusedTypes", []):
        fqn = entry["fqn"]
        if fqn not in c_src:
            errors.append(f"refusedType missing in 26.2 SDK: {fqn}")
        if fqn in c_dst:
            errors.append(f"refusedType still exists in 26.1.2 SDK: {fqn}")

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
        f_src = {fn: fd for (fn, fd, st) in c_src.get(owner, (set(), set()))[0] if st}
        f_dst = {fn: fd for (fn, fd, st) in c_dst.get(owner, (set(), set()))[0] if st}
        if coll not in f_src or "ColorCollection" not in f_src[coll]:
            errors.append(f"colorCollection source missing or wrong type in 26.2 SDK: {owner}.{coll}")
        for color in colors:
            dst_name = f"{color}_{suffix}"
            if f_dst.get(dst_name) != expected_single_desc.get(owner):
                errors.append(f"colorCollection target missing/wrong type in 26.1.2 SDK: {owner}.{dst_name}")
            if dst_name in f_src:
                errors.append(f"colorCollection target still exists in 26.2 SDK: {owner}.{dst_name}")

    for entry in data.get("copperCollections", []):
        owner = entry["owner"]
        base = entry["baseField"]
        stem = entry["weatheredStem"]
        coll = entry["collectionField"]
        f_src = {fn: fd for (fn, fd, st) in c_src.get(owner, (set(), set()))[0] if st}
        f_dst = {fn: fd for (fn, fd, st) in c_dst.get(owner, (set(), set()))[0] if st}
        if coll not in f_src or "WeatheringCopperCollection" not in f_src[coll]:
            errors.append(f"copperCollection source missing or wrong type in 26.2 SDK: {owner}.{coll}")
        all_names = (
            base,
            f"EXPOSED_{stem}", f"WEATHERED_{stem}", f"OXIDIZED_{stem}",
            f"WAXED_{base}",
            f"WAXED_EXPOSED_{stem}", f"WAXED_WEATHERED_{stem}", f"WAXED_OXIDIZED_{stem}",
        )
        for dst_name in all_names:
            if f_dst.get(dst_name) != expected_single_desc.get(owner):
                errors.append(f"copperCollection target missing/wrong type in 26.1.2 SDK: {owner}.{dst_name}")
            if dst_name != coll and dst_name in f_src:
                errors.append(f"copperCollection target still exists in 26.2 SDK: {owner}.{dst_name}")

    bit_src = {fn: fd for (fn, fd, st) in c_src.get("net.minecraft.tags.BlockItemTags", (set(), set()))[0] if st}
    for entry in data.get("blockItemTags", []):
        owner = entry["owner"]
        name = entry["name"]
        f_src = {fn: fd for (fn, fd, st) in c_src.get(owner, (set(), set()))[0] if st}
        f_dst = {fn: fd for (fn, fd, st) in c_dst.get(owner, (set(), set()))[0] if st}
        if name not in bit_src or "BlockItemTagId" not in bit_src[name]:
            errors.append(f"blockItemTag source missing in 26.2 SDK: BlockItemTags.{name}")
        if name in f_src:
            errors.append(f"blockItemTag target already exists in 26.2 SDK: {owner}.{name}")
        if name not in f_dst:
            errors.append(f"blockItemTag target missing in 26.1.2 SDK: {owner}.{name}")

    expected_rem_blocks = sorted(
        extract_jar_asset_ids(src_jars, "assets/minecraft/blockstates/", ".json")
        - extract_jar_asset_ids(dst_jars, "assets/minecraft/blockstates/", ".json")
    )
    actual_rem_blocks = sorted(data.get("removedVanillaBlockIds", []))
    if actual_rem_blocks != expected_rem_blocks:
        errors.append(
            f"removedVanillaBlockIds mismatch: actual={len(actual_rem_blocks)} vs expected={len(expected_rem_blocks)}"
        )

    expected_rem_items = sorted(
        extract_jar_asset_ids(src_jars, "assets/minecraft/items/", ".json")
        - extract_jar_asset_ids(dst_jars, "assets/minecraft/items/", ".json")
    )
    actual_rem_items = sorted(data.get("removedVanillaItemIds", []))
    if actual_rem_items != expected_rem_items:
        errors.append(
            f"removedVanillaItemIds mismatch: actual={len(actual_rem_items)} vs expected={len(expected_rem_items)}"
        )

    b_src_single = {
        fn for (fn, fd, st) in c_src.get("net.minecraft.world.level.block.Blocks", (set(), set()))[0]
        if st and fd == "Lnet/minecraft/world/level/block/Block;"
    }
    b_dst_single = {
        fn for (fn, fd, st) in c_dst.get("net.minecraft.world.level.block.Blocks", (set(), set()))[0]
        if st and fd == "Lnet/minecraft/world/level/block/Block;"
    }
    expected_rem_b_fields = sorted(b_src_single - b_dst_single)
    actual_rem_b_fields = sorted(data.get("removedBlocksFields", []))
    if actual_rem_b_fields != expected_rem_b_fields:
        errors.append(
            f"removedBlocksFields mismatch: actual={len(actual_rem_b_fields)} vs expected={len(expected_rem_b_fields)}"
        )

    i_src_single = {
        fn for (fn, fd, st) in c_src.get("net.minecraft.world.item.Items", (set(), set()))[0]
        if st and fd == "Lnet/minecraft/world/item/Item;"
    }
    i_dst_single = {
        fn for (fn, fd, st) in c_dst.get("net.minecraft.world.item.Items", (set(), set()))[0]
        if st and fd == "Lnet/minecraft/world/item/Item;"
    }
    expected_rem_i_fields = sorted(i_src_single - i_dst_single)
    actual_rem_i_fields = sorted(data.get("removedItemsFields", []))
    if actual_rem_i_fields != expected_rem_i_fields:
        errors.append(
            f"removedItemsFields mismatch: actual={len(actual_rem_i_fields)} vs expected={len(expected_rem_i_fields)}"
        )

    for key, owner in (
        ("removedBlockTagsFields", "net.minecraft.tags.BlockTags"),
        ("removedItemTagsFields", "net.minecraft.tags.ItemTags"),
        ("removedEntityTypeTagsFields", "net.minecraft.tags.EntityTypeTags"),
    ):
        t_src = {
            fn for (fn, fd, st) in c_src.get(owner, (set(), set()))[0]
            if st and fd == "Lnet/minecraft/tags/TagKey;"
        }
        t_dst = {
            fn for (fn, fd, st) in c_dst.get(owner, (set(), set()))[0]
            if st and fd == "Lnet/minecraft/tags/TagKey;"
        }
        expected_rem = sorted(t_src - t_dst)
        actual_rem = sorted(data.get(key, []))
        if actual_rem != expected_rem:
            errors.append(f"{key} mismatch: actual={len(actual_rem)} vs expected={len(expected_rem)}")

    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-jar", action="append", type=Path, required=True, help="26.2 SDK JAR(s)")
    parser.add_argument("--target-jar", action="append", type=Path, required=True, help="26.1.2 SDK JAR(s)")
    parser.add_argument("--out-lock", type=Path, default=None, help="Output SDK lock JSON path")
    parser.add_argument("--verify-catalog", type=Path, default=None, help="api-types.json path to verify")
    parser.add_argument("--out-mixin-index", type=Path, default=None, help="Output gzipped paired-SDK reverse mixin target diff JSON")
    parser.add_argument("--verify-mixin-index", type=Path, default=None, help="Verify gzipped paired-SDK reverse mixin target diff JSON")
    args = parser.parse_args(argv)

    src_jars = [p.resolve(strict=True) for p in args.source_jar]
    dst_jars = [p.resolve(strict=True) for p in args.target_jar]

    c_src, v_src, m_src = scan_jars(src_jars)
    c_dst, v_dst, m_dst = scan_jars(dst_jars)

    if args.out_lock:
        lock = {
            "schema": "modporter.sdk-lock.v1",
            "route": ROUTE_ID,
            "source": {
                "platform": "neoforge@26.2",
                "versionJson": v_src,
                "jars": [{"name": p.name, "size": p.stat().st_size, "sha256": sha256_file(p)} for p in src_jars],
            },
            "target": {
                "platform": "neoforge@26.1.2",
                "versionJson": v_dst,
                "jars": [{"name": p.name, "size": p.stat().st_size, "sha256": sha256_file(p)} for p in dst_jars],
            },
        }
        args.out_lock.parent.mkdir(parents=True, exist_ok=True)
        args.out_lock.write_text(json.dumps(lock, indent=2) + "\n", encoding="utf-8")

    catalog_errors: list[str] = []
    if args.verify_catalog:
        catalog_errors = verify_catalog(args.verify_catalog.resolve(strict=True), c_src, c_dst, src_jars, dst_jars)

    mixin_errors: list[str] = []
    mixin_target_count: int | None = None
    if args.out_mixin_index or args.verify_mixin_index:
        idx = build_mixin_target_index(
            m_src, m_dst,
            args.verify_catalog.resolve(strict=True) if args.verify_catalog else None,
            sha256_file(src_jars[0]),
            sha256_file(dst_jars[0]),
        )
        mixin_target_count = idx["targetClassCount"]
        payload = (json.dumps(idx, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")
        if args.out_mixin_index:
            args.out_mixin_index.parent.mkdir(parents=True, exist_ok=True)
            with gzip.GzipFile(filename="", mode="wb", fileobj=args.out_mixin_index.open("wb"), mtime=0) as gz:
                gz.write(payload)
        if args.verify_mixin_index:
            actual = json.loads(gzip.decompress(args.verify_mixin_index.resolve(strict=True).read_bytes()).decode("utf-8"))
            if actual != idx:
                mixin_errors.append(
                    f"mixin-target-diff mismatch: actual targetClassCount={actual.get('targetClassCount')} vs expected={idx['targetClassCount']}"
                )

    result = {
        "route": ROUTE_ID,
        "sourceClassCount": len(c_src),
        "targetClassCount": len(c_dst),
        "catalogVerified": args.verify_catalog is not None and not catalog_errors,
        "catalogErrors": catalog_errors,
        "mixinTargetClassCount": mixin_target_count,
        "mixinIndexVerified": args.verify_mixin_index is not None and not mixin_errors,
        "mixinIndexErrors": mixin_errors,
    }
    print(json.dumps(result, indent=2))
    return 1 if (catalog_errors or mixin_errors) else 0


if __name__ == "__main__":
    raise SystemExit(main())
