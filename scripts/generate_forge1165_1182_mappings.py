"""Generate verified Forge 1.16.5 (MCP/Official) -> Forge 1.18.2 (Official/SRG) mapping tables."""
from __future__ import annotations

import argparse
import gzip
from pathlib import Path
import re
import struct
import zipfile

PRIMITIVES = {
    "void": "V", "boolean": "Z", "byte": "B", "char": "C", "short": "S",
    "int": "I", "long": "J", "float": "F", "double": "D",
}

OFFICIAL_1165_TO_1182_DELTAS = {
    "net.minecraft.world.entity.AgableMob": "net.minecraft.world.entity.AgeableMob",
    "net.minecraft.world.entity.AgableMob$AgableMobGroupData": "net.minecraft.world.entity.AgeableMob$AgeableMobGroupData",
    "net.minecraft.world.level.block.GrassPathBlock": "net.minecraft.world.level.block.DirtPathBlock",
    "net.minecraft.util.WeighedRandom": "net.minecraft.util.random.WeightedRandom",
    "net.minecraft.util.WeighedRandom$WeighedRandomItem": "net.minecraft.util.random.WeightedEntry",
    "net.minecraft.server.packs.resources.SimpleReloadableResourceManager": "net.minecraft.server.packs.resources.ReloadableResourceManager",
    "net.minecraft.tags.Tag$Named": "net.minecraft.tags.TagKey",
    "net.minecraft.data.worldgen.Features": "net.minecraft.data.worldgen.features.FeatureUtils",
    "net.minecraft.client.gui.components.TickableWidget": "net.minecraft.client.gui.components.AbstractWidget",
    "net.minecraft.advancements.critereon.MinMaxBounds$Floats": "net.minecraft.advancements.critereon.MinMaxBounds$Doubles",
    "net.minecraft.world.item.FishBucketItem": "net.minecraft.world.item.MobBucketItem",
    "net.minecraft.world.level.block.entity.TickableBlockEntity": "net.minecraft.world.level.block.entity.BlockEntityTicker",
}


def _read_cp_entry(buf: memoryview, pos: int, tag: int):
    if tag == 1:  # UTF8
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


def index_sdk_jar(jar_path: Path):
    """Return (classes_set, fields_by_class, methods_by_class) from compiled .class files."""
    classes: set[str] = set()
    fields: dict[str, set[str]] = {}
    methods: dict[str, set[tuple[str, str]]] = {}

    with zipfile.ZipFile(jar_path) as zf:
        for info in zf.infolist():
            if not info.filename.endswith(".class"):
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

            # access_flags(2), this_class(2), super_class(2), interfaces_count(2)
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
            end = params.index(";", i)
            i = end + 1
            count += 1
        else:
            i += 1
            count += 1
    return count


def proguard_type_desc(named_type: str, named_to_obf: dict[str, str] | None) -> str:
    dims = named_type.count("[]")
    base = named_type.replace("[]", "")
    if base in PRIMITIVES:
        core = PRIMITIVES[base]
    else:
        internal = base.replace(".", "/")
        if named_to_obf is not None and base in named_to_obf:
            internal = named_to_obf[base].replace(".", "/")
        core = "L" + internal + ";"
    return "[" * dims + core


def parse_proguard(paths: list[Path]):
    class_re = re.compile(r"^(\S+) -> (\S+):$")
    method_re = re.compile(r"^\s+(?:\d+:\d+:)?(\S+) (\S+)\((.*?)\) -> (\S+)$")
    field_re = re.compile(r"^\s+(\S+) (\S+) -> (\S+)$")

    obf_to_official: dict[str, str] = {}
    official_to_obf: dict[str, str] = {}
    raw_blocks: list[tuple[str, list[str]]] = []

    for path in paths:
        current: list[str] | None = None
        for line in path.read_text(encoding="utf-8").splitlines():
            if not line.strip() or line.startswith("#"):
                continue
            m = class_re.match(line)
            if m:
                official, obf = m.groups()
                obf_to_official.setdefault(obf, official)
                official_to_obf.setdefault(official, obf)
                current = []
                raw_blocks.append((obf, current))
            elif current is not None:
                current.append(line)

    members: dict[str, dict] = {}
    for obf_cls, body in raw_blocks:
        target = members.setdefault(obf_cls, {"fields": {}, "methods": {}})
        for line in body:
            mm = method_re.match(line)
            if mm:
                ret, name, args, obf = mm.groups()
                arg_types = [a.strip() for a in args.split(",") if a.strip()]
                obf_desc = "(" + "".join(proguard_type_desc(a, official_to_obf) for a in arg_types) + ")" + proguard_type_desc(ret, official_to_obf)
                off_desc = "(" + "".join(proguard_type_desc(a, None) for a in arg_types) + ")" + proguard_type_desc(ret, None)
                target["methods"].setdefault((obf, obf_desc), (name, off_desc))
                continue
            mf = field_re.match(line)
            if mf:
                _ftype, name, obf = mf.groups()
                target["fields"].setdefault(obf, name)
    return obf_to_official, members


def parse_tsrg_1165_joined(path: Path):
    """Parse obf -> (srg_class, fields: {obf: srg}, methods: {(obf, obf_desc): srg})."""
    classes: dict[str, str] = {}
    fields: dict[str, dict[str, str]] = {}
    methods: dict[str, dict[tuple[str, str], str]] = {}
    cur_obf: str | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("tsrg2"):
            continue
        if not line.startswith("\t"):
            parts = line.split()
            if len(parts) >= 2:
                cur_obf = parts[0].replace("/", ".")
                classes[cur_obf] = parts[1].replace("/", ".")
                fields.setdefault(cur_obf, {})
                methods.setdefault(cur_obf, {})
            continue
        if cur_obf is None or line.startswith("\t\t"):
            continue
        parts = line.strip().split()
        if len(parts) == 2:
            fields[cur_obf][parts[0]] = parts[1]
        elif len(parts) == 3:
            methods[cur_obf][(parts[0], parts[1])] = parts[2]
    return classes, fields, methods


def parse_srg_to_snapshot_1165(path: Path):
    """Parse srg -> mcp snapshot (classes: {srg_cls: mcp_cls}, fields: {srg: mcp}, methods: {srg: mcp})."""
    srg_cls_to_mcp: dict[str, str] = {}
    srg_field_to_mcp: dict[str, str] = {}
    srg_method_to_mcp: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("tsrg2"):
            continue
        if not line.startswith("\t"):
            parts = line.split()
            if len(parts) >= 2:
                srg_cls_to_mcp[parts[0].replace("/", ".")] = parts[1].replace("/", ".")
            continue
        if line.startswith("\t\t"):
            continue
        parts = line.strip().split()
        if len(parts) == 2:
            srg_field_to_mcp[parts[0]] = parts[1]
        elif len(parts) == 3:
            srg_method_to_mcp[parts[0]] = parts[2]
    return srg_cls_to_mcp, srg_field_to_mcp, srg_method_to_mcp


def parse_srg_to_official_1182(path: Path):
    """Parse 1.18.2 TSRG2 (srg -> official). Return srg_rows and member->srg maps."""
    srg_rows: list[tuple[str, str, str, str, str]] = []
    field_srg: dict[tuple[str, str], str] = {}
    method_srg: dict[tuple[str, str, str], str] = {}
    cur_moj: str | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("tsrg2"):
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


def generate(
    *,
    joined_1165: Path,
    snapshot_1165: Path,
    proguard_1165: list[Path],
    srg_official_1182: Path,
    sdk_1182_jar: Path,
    out_dir: Path,
) -> dict[str, int]:
    out_dir.mkdir(parents=True, exist_ok=True)
    sdk_classes, sdk_fields, sdk_methods = index_sdk_jar(sdk_1182_jar)

    # Auto-detect unique package moves from 1.16.5 official -> 1.18.2 SDK classes
    obf_to_off1165, off_members_1165 = parse_proguard(proguard_1165)
    by_simple_1182: dict[str, list[str]] = {}
    for cls in sdk_classes:
        by_simple_1182.setdefault(cls.split(".")[-1], []).append(cls)

    official_1165_to_1182: dict[str, str] = dict(OFFICIAL_1165_TO_1182_DELTAS)
    for off_cls in sorted(set(obf_to_off1165.values())):
        if off_cls in sdk_classes or off_cls in official_1165_to_1182:
            continue
        cands = by_simple_1182.get(off_cls.split(".")[-1], [])
        if len(cands) == 1:
            official_1165_to_1182[off_cls] = cands[0]

    def resolve_1182_class(off_cls_1165: str) -> str | None:
        if off_cls_1165 in sdk_classes:
            return off_cls_1165
        mapped = official_1165_to_1182.get(off_cls_1165)
        if mapped and mapped in sdk_classes:
            return mapped
        return None

    joined_cls, joined_fields, joined_methods = parse_tsrg_1165_joined(joined_1165)
    srg_cls_to_mcp, srg_field_to_mcp, srg_method_to_mcp = parse_srg_to_snapshot_1165(snapshot_1165)
    srg_rows_1182, field_srg_1182, method_srg_1182 = parse_srg_to_official_1182(srg_official_1182)

    mcp_to_1182_classes: dict[str, str] = {}
    field_rows: set[tuple[str, str, str, str]] = set()
    method_rows: set[tuple[str, str, str, str, str, str]] = set()

    for obf_cls, srg_cls in joined_cls.items():
        mcp_cls = srg_cls_to_mcp.get(srg_cls, srg_cls)
        off_cls = obf_to_off1165.get(obf_cls, mcp_cls)
        target_cls = resolve_1182_class(off_cls)
        if target_cls is None:
            continue
        if mcp_cls != target_cls:
            mcp_to_1182_classes[mcp_cls] = target_cls

        off_cls_data = off_members_1165.get(obf_cls, {"fields": {}, "methods": {}})
        target_cls_fields = sdk_fields.get(target_cls, set())
        target_cls_methods = sdk_methods.get(target_cls, set())

        for obf_field, srg_field in joined_fields.get(obf_cls, {}).items():
            mcp_field = srg_field_to_mcp.get(srg_field, srg_field)
            off_field = off_cls_data["fields"].get(obf_field)
            if not off_field or off_field not in target_cls_fields:
                continue
            new_srg = field_srg_1182.get((target_cls, off_field), "")
            if mcp_field != off_field:
                field_rows.add((target_cls, mcp_field, off_field, new_srg))
            if srg_field != mcp_field and srg_field != off_field:
                field_rows.add((target_cls, srg_field, off_field, new_srg))

        for (obf_m, obf_desc), srg_m in joined_methods.get(obf_cls, {}).items():
            mcp_m = srg_method_to_mcp.get(srg_m, srg_m)
            off_entry = off_cls_data["methods"].get((obf_m, obf_desc))
            if not off_entry:
                continue
            off_m, off_desc = off_entry
            if off_m.startswith("<") or off_m.startswith("lambda$"):
                continue
            # Remap descriptor classes from 1.16.5 official -> 1.18.2 official
            remapped_desc = re.sub(
                r"L([^;]+);",
                lambda m: "L" + (resolve_1182_class(m.group(1).replace("/", ".")) or m.group(1).replace("/", ".")).replace(".", "/") + ";",
                off_desc,
            )
            matching_desc = None
            if (off_m, remapped_desc) in target_cls_methods:
                matching_desc = remapped_desc
            else:
                arity = descriptor_arity(off_desc)
                same_arity = [d for (n, d) in target_cls_methods if n == off_m and descriptor_arity(d) == arity]
                if len(same_arity) == 1:
                    matching_desc = same_arity[0]
            if matching_desc is None:
                continue
            arity_str = str(descriptor_arity(matching_desc))
            new_srg = method_srg_1182.get((target_cls, off_m, matching_desc), "")
            if mcp_m != off_m:
                method_rows.add((target_cls, mcp_m, arity_str, off_m, matching_desc, new_srg))
            if srg_m != mcp_m and srg_m != off_m:
                method_rows.add((target_cls, srg_m, arity_str, off_m, matching_desc, new_srg))

    # 1. class-renames.tsv
    class_lines = [f"{k}\t{v}\n" for k, v in sorted(mcp_to_1182_classes.items())]
    (out_dir / "class-renames.tsv").write_text("".join(class_lines), encoding="utf-8", newline="\n")

    # 2. official-1165-to-1182-classes.tsv
    off_delta_lines = [
        f"{k}\t{v}\n"
        for k, v in sorted(official_1165_to_1182.items())
        if v in sdk_classes and k != v
    ]
    (out_dir / "official-1165-to-1182-classes.tsv").write_text("".join(off_delta_lines), encoding="utf-8", newline="\n")

    # 3. field-renames.tsv.gz
    with gzip.open(out_dir / "field-renames.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(field_rows):
            fh.write("\t".join(row) + "\n")

    # 4. method-renames.tsv.gz
    with gzip.open(out_dir / "method-renames.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(method_rows):
            fh.write("\t".join(row) + "\n")

    # 5. srg-1182.tsv.gz (all verified 1.18.2 Mojmap -> SRG entries for AT & Mixin)
    with gzip.open(out_dir / "srg-1182.tsv.gz", "wt", encoding="utf-8", newline="\n") as fh:
        for row in sorted(set(srg_rows_1182)):
            kind, owner, moj, desc, srg = row
            if kind == "F" and moj in sdk_fields.get(owner, set()):
                fh.write("\t".join(row) + "\n")
            elif kind == "M" and (moj, desc) in sdk_methods.get(owner, set()):
                fh.write("\t".join(row) + "\n")

    return {
        "sdk_classes": len(sdk_classes),
        "class_renames": len(class_lines),
        "official_deltas": len(off_delta_lines),
        "field_renames": len(field_rows),
        "method_renames": len(method_rows),
        "srg_1182_rows": len(srg_rows_1182),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--joined-1165", type=Path, required=True)
    parser.add_argument("--snapshot-1165", type=Path, required=True)
    parser.add_argument("--proguard-1165", type=Path, action="append", required=True)
    parser.add_argument("--srg-official-1182", type=Path, required=True)
    parser.add_argument("--sdk-1182-jar", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    args = parser.parse_args()
    stats = generate(
        joined_1165=args.joined_1165,
        snapshot_1165=args.snapshot_1165,
        proguard_1165=args.proguard_1165,
        srg_official_1182=args.srg_official_1182,
        sdk_1182_jar=args.sdk_1182_jar,
        out_dir=args.out_dir,
    )
    for k, v in stats.items():
        print(f"{k}={v}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
