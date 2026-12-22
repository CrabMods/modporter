"""Generate verified Forge 1.19.2 (Official) -> Forge 1.20.1 (Official/SRG) mapping tables from paired SDKs."""

from __future__ import annotations

import argparse
import gzip
from pathlib import Path
import re
import struct
import zipfile

# Verified Forge 1.19.2 -> Forge 1.20.1 class moves/renames checked against target SDK + classpath jars.
CURATED_CLASS_RENAMES = {
    "com.mojang.math.Vector3f": "org.joml.Vector3f",
    "com.mojang.math.Vector4f": "org.joml.Vector4f",
    "com.mojang.math.Quaternion": "org.joml.Quaternionf",
    "com.mojang.math.Matrix3f": "org.joml.Matrix3f",
    "com.mojang.math.Matrix4f": "org.joml.Matrix4f",
    "net.minecraft.world.level.material.MaterialColor": "net.minecraft.world.level.material.MapColor",
    "net.minecraft.data.BuiltinRegistries": "net.minecraft.core.registries.BuiltInRegistries",
    "net.minecraft.client.gui.components.Widget": "net.minecraft.client.gui.components.Renderable",
}

CURATED_FIELD_RENAMES: list[tuple[str, str, str]] = [
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_BUILDING_BLOCKS", "BUILDING_BLOCKS"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_DECORATIONS", "NATURAL_BLOCKS"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_REDSTONE", "REDSTONE_BLOCKS"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_TRANSPORTATION", "FUNCTIONAL_BLOCKS"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_MISC", "INGREDIENTS"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_FOOD", "FOOD_AND_DRINKS"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_TOOLS", "TOOLS_AND_UTILITIES"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_COMBAT", "COMBAT"),
    ("net.minecraft.world.item.CreativeModeTabs", "TAB_BREWING", "FOOD_AND_DRINKS"),
]

# (target_1201_owner, old_method_name, arity, new_method_name)
CURATED_METHOD_RENAMES: list[tuple[str, str, int, str]] = [
    ("net.minecraft.server.level.ServerPlayer", "getLevel", 0, "serverLevel"),
    ("net.minecraft.world.entity.Entity", "getLevel", 0, "level"),
    ("net.minecraft.world.entity.Entity", "isOnGround", 0, "onGround"),
    ("net.minecraft.client.gui.components.EditBox", "setFocus", 1, "setFocused"),
    ("net.minecraft.client.gui.screens.Screen", "renderBackground", 1, "renderBackground"),
    ("net.minecraft.client.gui.components.AbstractWidget", "renderButton", 4, "renderWidget"),
    ("net.minecraft.world.item.TooltipFlag", "isAdvanced", 0, "isAdvanced"),
]


def _read_cp_entry(buf: memoryview, pos: int, tag: int):
    if tag == 1:
        length = struct.unpack_from(">H", buf, pos)[0]
        raw = bytes(buf[pos + 2 : pos + 2 + length]).decode("utf-8", errors="replace")
        return pos + 2 + length, raw
    if tag in (3, 4):
        return pos + 4, None
    if tag in (5, 6):
        return pos + 8, None
    if tag in (7, 8, 16, 19, 20):
        idx = struct.unpack_from(">H", buf, pos)[0]
        return pos + 2, idx
    if tag in (9, 10, 11, 12, 17, 18):
        return pos + 4, None
    if tag == 15:
        return pos + 3, None
    raise ValueError(f"Unknown constant pool tag {tag} at {pos}")


def index_sdk_jars(jar_paths: list[Path]):
    classes: set[str] = set()
    fields: dict[str, set[str]] = {}
    methods: dict[str, set[tuple[str, str]]] = {}
    for jar_path in jar_paths:
        if not jar_path.is_file():
            continue
        with zipfile.ZipFile(jar_path) as zf:
            for info in zf.infolist():
                if not info.filename.endswith(".class") or info.filename.startswith("META-INF/"):
                    continue
                data = zf.read(info.filename)
                buf = memoryview(data)
                if len(buf) < 12 or struct.unpack_from(">I", buf, 0)[0] != 0xCAFEBABE:
                    continue
                cp_count = struct.unpack_from(">H", buf, 8)[0]
                cp: list[object] = [None] * cp_count
                pos = 10
                idx = 1
                while idx < cp_count:
                    tag = buf[pos]
                    pos += 1
                    pos, val = _read_cp_entry(buf, pos, tag)
                    cp[idx] = val
                    idx += 2 if tag in (5, 6) else 1

                this_idx = struct.unpack_from(">H", buf, pos + 2)[0]
                class_internal = cp[cp[this_idx]] if isinstance(cp[this_idx], int) else info.filename[:-6]
                class_fqn = str(class_internal).replace("/", ".")
                classes.add(class_fqn)

                iface_count = struct.unpack_from(">H", buf, pos + 6)[0]
                pos += 8 + iface_count * 2

                def skip_attributes(p: int) -> int:
                    attr_count = struct.unpack_from(">H", buf, p)[0]
                    p += 2
                    for _ in range(attr_count):
                        attr_len = struct.unpack_from(">I", buf, p + 2)[0]
                        p += 6 + attr_len
                    return p

                f_count = struct.unpack_from(">H", buf, pos)[0]
                pos += 2
                cls_fields = fields.setdefault(class_fqn, set())
                for _ in range(f_count):
                    name_idx, _desc_idx = struct.unpack_from(">HH", buf, pos + 2)
                    cls_fields.add(str(cp[name_idx]))
                    pos = skip_attributes(pos + 6)

                m_count = struct.unpack_from(">H", buf, pos)[0]
                pos += 2
                cls_methods = methods.setdefault(class_fqn, set())
                for _ in range(m_count):
                    name_idx, desc_idx = struct.unpack_from(">HH", buf, pos + 2)
                    cls_methods.add((str(cp[name_idx]), str(cp[desc_idx])))
                    pos = skip_attributes(pos + 6)
    return classes, fields, methods


def descriptor_arity(desc: str) -> int:
    if not desc.startswith("(") or ")" not in desc:
        return 0
    params = desc[1 : desc.index(")")]
    count = 0
    i = 0
    while i < len(params):
        ch = params[i]
        if ch == "[":
            i += 1
            continue
        if ch == "L":
            i = params.index(";", i) + 1
            count += 1
        else:
            i += 1
            count += 1
    return count


def parse_srg_to_official(path: Path):
    """Parse either SRG (CL:/FD:/MD:) or TSRG2 output.srg into (rows, field_srg, method_srg)."""
    srg_rows: list[tuple[str, str, str, str, str]] = []
    field_srg: dict[tuple[str, str], str] = {}
    method_srg: dict[tuple[str, str, str], str] = {}
    cur_moj: str | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("tsrg2"):
            continue
        if line.startswith("FD: "):
            parts = line.split()
            if len(parts) >= 3:
                left, right = parts[1], parts[2]
                srg = left.rsplit("/", 1)[-1]
                owner, moj = right.rsplit("/", 1)
                owner_fqn = owner.replace("/", ".")
                if srg != moj:
                    srg_rows.append(("F", owner_fqn, moj, "", srg))
                    field_srg[(owner_fqn, moj)] = srg
            continue
        if line.startswith("MD: "):
            parts = line.split()
            if len(parts) >= 5:
                srg_full, _srg_desc, moj_full, moj_desc = parts[1], parts[2], parts[3], parts[4]
                srg = srg_full.rsplit("/", 1)[-1]
                owner, moj = moj_full.rsplit("/", 1)
                owner_fqn = owner.replace("/", ".")
                if srg != moj and not moj.startswith("<"):
                    srg_rows.append(("M", owner_fqn, moj, moj_desc, srg))
                    method_srg[(owner_fqn, moj, moj_desc)] = srg
            continue
        if line.startswith("CL: ") or line.startswith("PK: "):
            continue
        if not line.startswith("\t"):
            parts = line.split()
            if len(parts) >= 2:
                cur_moj = parts[1].replace("/", ".")
            continue
        if cur_moj is None or line.startswith("\t\t"):
            continue
        parts = line.strip().split()
        if len(parts) == 2:
            srg, moj = parts
            if srg != moj:
                srg_rows.append(("F", cur_moj, moj, "", srg))
                field_srg[(cur_moj, moj)] = srg
        elif len(parts) == 3:
            srg, desc, moj = parts
            if srg != moj and not moj.startswith("<"):
                srg_rows.append(("M", cur_moj, moj, desc, srg))
                method_srg[(cur_moj, moj, desc)] = srg
    return srg_rows, field_srg, method_srg


def _same_domain_move(old_cls: str, new_cls: str) -> bool:
    old_pkg = old_cls.rsplit(".", 1)[0].split(".")
    new_pkg = new_cls.rsplit(".", 1)[0].split(".")
    common = 0
    for a, b in zip(old_pkg, new_pkg):
        if a != b:
            break
        common += 1
    if common >= 3:
        return True
    return common >= 2 and old_pkg[0] == "net" and old_pkg[1] == "minecraftforge"


def generate(
    *,
    sdk_1192_jar: Path,
    sdk_1201_jar: Path,
    srg_official_1201: Path,
    out_dir: Path,
    dst_libs_dir: Path | None = None,
) -> dict[str, int]:
    out_dir.mkdir(parents=True, exist_ok=True)
    src_classes, _src_fields, _src_methods = index_sdk_jars([sdk_1192_jar])
    dst_jars = [sdk_1201_jar]
    if dst_libs_dir is not None and dst_libs_dir.is_dir():
        dst_jars.extend(sorted(dst_libs_dir.glob("*.jar")))
    dst_classes, dst_fields, dst_methods = index_sdk_jars(dst_jars)
    sdk_only_classes, _, _ = index_sdk_jars([sdk_1201_jar])
    srg_rows_1201, field_srg_1201, method_srg_1201 = parse_srg_to_official(srg_official_1201)

    by_simple_1201: dict[str, list[str]] = {}
    for cls in sdk_only_classes:
        by_simple_1201.setdefault(cls.split(".")[-1], []).append(cls)

    class_renames: dict[str, str] = {}
    for old_cls, new_cls in CURATED_CLASS_RENAMES.items():
        if old_cls != new_cls and new_cls in dst_classes:
            class_renames[old_cls] = new_cls

    for old_cls in sorted(src_classes):
        if old_cls in sdk_only_classes or old_cls in class_renames:
            continue
        if not (old_cls.startswith("net.minecraft.") or old_cls.startswith("net.minecraftforge.")):
            continue
        if "$" in old_cls and re.search(r"\$\d+$", old_cls):
            continue
        simple = old_cls.split(".")[-1]
        cands = [
            c for c in by_simple_1201.get(simple, [])
            if (c.startswith("net.minecraft.") or c.startswith("net.minecraftforge.")) and _same_domain_move(old_cls, c)
        ]
        if len(cands) == 1:
            class_renames[old_cls] = cands[0]

    field_rows: set[tuple[str, str, str, str]] = set()
    for owner, old_f, new_f in CURATED_FIELD_RENAMES:
        if owner in dst_classes and new_f in dst_fields.get(owner, set()) and old_f != new_f:
            new_srg = field_srg_1201.get((owner, new_f), "")
            field_rows.add((owner, old_f, new_f, new_srg))

    method_rows: set[tuple[str, str, str, str, str, str]] = set()
    for owner, old_m, arity, new_m in CURATED_METHOD_RENAMES:
        if owner not in dst_classes:
            continue
        matches = [(n, d) for (n, d) in dst_methods.get(owner, set()) if n == new_m and descriptor_arity(d) == arity]
        if not matches and new_m == old_m:
            continue
        for _n, desc in matches:
            new_srg = method_srg_1201.get((owner, new_m, desc), "")
            method_rows.add((owner, old_m, str(arity), new_m, desc, new_srg))

    class_lines = [f"{k}\t{v}\n" for k, v in sorted(class_renames.items())]
    (out_dir / "class-renames.tsv").write_text("".join(class_lines), encoding="utf-8", newline="\n")

    with gzip.open(out_dir / "field-renames.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(field_rows):
            fh.write("\t".join(row) + "\n")

    with gzip.open(out_dir / "method-renames.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(method_rows):
            fh.write("\t".join(row) + "\n")

    verified_srg_rows = [
        row for row in sorted(set(srg_rows_1201))
        if (row[0] == "F" and row[2] in dst_fields.get(row[1], set()))
        or (row[0] == "M" and (row[2], row[3]) in dst_methods.get(row[1], set()))
    ]
    with gzip.open(out_dir / "srg-1201.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in verified_srg_rows:
            fh.write("\t".join(row) + "\n")

    return {
        "src_classes": len(src_classes),
        "dst_classes": len(dst_classes),
        "class_renames": len(class_lines),
        "field_renames": len(field_rows),
        "method_renames": len(method_rows),
        "srg_1201_rows": len(verified_srg_rows),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--sdk-1192-jar",
        type=Path,
        required=True,
    )
    parser.add_argument(
        "--sdk-1201-jar",
        type=Path,
        required=True,
    )
    parser.add_argument(
        "--dst-libs-dir",
        type=Path,
        required=True,
    )
    parser.add_argument(
        "--srg-official-1201",
        type=Path,
        required=True,
    )
    parser.add_argument(
        "--out-dir",
        type=Path,
        required=True,
    )
    args = parser.parse_args()
    stats = generate(
        sdk_1192_jar=args.sdk_1192_jar,
        sdk_1201_jar=args.sdk_1201_jar,
        srg_official_1201=args.srg_official_1201,
        out_dir=args.out_dir,
        dst_libs_dir=args.dst_libs_dir,
    )
    for k, v in stats.items():
        print(f"{k}={v}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
