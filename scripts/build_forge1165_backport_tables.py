"""Build strictly-unique reverse mapping tables for forge-1.18.2-to-forge-1.16.5.

Reads the paired forward tables in backends/forge-1.16.5-to-forge-1.18.2/src/main/resources/
and emits only uniquely invertible 1.18.2 Mojang -> 1.16.5 MCP/SRG rows, recording every
excluded ambiguous or semantic-only entry in ambiguous-exclusions.tsv.
"""

from __future__ import annotations

import collections
import gzip
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
SRC_DIR = ROOT / "backends" / "forge-1.16.5-to-forge-1.18.2" / "src" / "main" / "resources" / "routes" / "forge1165to1182"
OUT_DIR = ROOT / "backends" / "forge-1.18.2-to-forge-1.16.5" / "src" / "main" / "resources" / "routes" / "forge1182to1165"

SRG_FIELD_RE = re.compile(r"^field_\d+_[a-zA-Z0-9_]+$")
SRG_METHOD_RE = re.compile(r"^func_\d+_[a-zA-Z0-9_]+$")

# Forward diffs omit unchanged MCP names. These exact SRG bindings were checked in
# de.oceanlabs.mcp:mcp_snapshot:20210309-1.16.5 methods.csv (archive SHA-256
# 10f594cba619b5380e78886adfa9c5dc453106abb7ab0f19db9ee320b3cd57e7).
# Absence of an MCP row alone is never evidence for reusing the Mojang name.
REVIEWED_MCP_IDENTITIES = {
    "func_148195_a": "updateOnlineServers",
    "func_184133_a": "playSound",
    "func_71410_x": "getInstance",
    "func_77973_b": "getItem",
    "func_175599_af": "getItemRenderer",
    "func_201520_a": "init",
}

# Classes whose 1.16.5 <-> 1.18.2 contract changed semantically (not a drop-in rename).
# These are excluded from automatic class renaming and handled explicitly/refused in AST passes.
SEMANTIC_NON_DROPIN_CLASSES = {
    "net.minecraft.world.level.block.entity.BlockEntityTicker": "ITickableTileEntity uses no-arg tick(); 1.18.2 BlockEntityTicker is a static functional interface",
    "net.minecraft.tags.TagKey": "ITag$INamedTag differs in generic/factory/registry-key contract from 1.18.2 TagKey",
    "net.minecraft.tags.ITag": "TagKey is not a drop-in replacement for ITag",
    "net.minecraft.util.valueproviders.UniformInt": "1.18.2 UniformInt has different factory/codec contract vs 1.16.5 FeatureSpread/RangedInteger",
    "net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement": "1.18.2 structure placement model differs from 1.16.5 StructureSeparationSettings",
    "net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement": "1.18.2 structure placement model differs from 1.16.5 StructureSpreadSettings",
    "net.minecraft.data.worldgen.features.FeatureUtils": "1.18.2 Holder-based FeatureUtils differs from 1.16.5 Features",
    "net.minecraft.world.level.storage.loot.providers.number.BinomialDistributionGenerator": "1.18.2 NumberProvider hierarchy differs from 1.16.5 BinomialRange",
    "net.minecraft.world.level.storage.loot.providers.number.BinomialDistributionGenerator$Serializer": "1.18.2 NumberProvider serializer hierarchy differs from 1.16.5 BinomialRange$Serializer",
    "net.minecraft.world.level.storage.loot.providers.number.ConstantValue": "1.18.2 NumberProvider hierarchy differs from 1.16.5 ConstantRange",
    "net.minecraft.world.level.storage.loot.providers.number.UniformGenerator": "1.18.2 NumberProvider hierarchy differs from 1.16.5 RandomValueRange",
    "net.minecraft.world.level.storage.loot.IntRange": "1.18.2 IntRange factory/codec differs from 1.16.5 RangedInteger",
    "net.minecraft.world.item.MobBucketItem": "1.16.5 FishBucketItem accepts EntityType directly vs 1.18.2 Supplier<EntityType>",
}


def _descriptor_arity(desc: str) -> int:
    end = desc.find(")")
    if not desc.startswith("(") or end < 0:
        return 0
    count = 0
    i = 1
    while i < end:
        ch = desc[i]
        if ch == "[":
            i += 1
        elif ch == "L":
            semi = desc.find(";", i)
            if semi < 0:
                break
            i = semi + 1
            count += 1
        else:
            i += 1
            count += 1
    return count


def read_tsv(path: Path) -> list[list[str]]:
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rt", encoding="utf-8") as handle:
        return [line.rstrip("\n").split("\t") for line in handle if line.strip()]


def write_tsv(path: Path, rows: list[tuple[str, ...]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    content = "".join("\t".join(row) + "\n" for row in sorted(rows))
    if path.suffix == ".gz":
        with gzip.GzipFile(filename="", mode="wb", fileobj=path.open("wb"), mtime=0) as gz:
            gz.write(content.encode("utf-8"))
    else:
        with path.open("w", encoding="utf-8", newline="\n") as handle:
            handle.write(content)


def build() -> dict[str, int]:
    exclusions: list[tuple[str, ...]] = []

    # 1. Reverse class renames: 1.18.2 Mojang FQN -> 1.16.5 MCP FQN
    cls_by_target: dict[str, set[str]] = collections.defaultdict(set)
    for row in read_tsv(SRC_DIR / "class-renames.tsv"):
        if len(row) >= 2:
            cls_by_target[row[1]].add(row[0])

    out_classes: list[tuple[str, ...]] = []
    for target, sources in sorted(cls_by_target.items()):
        if target in SEMANTIC_NON_DROPIN_CLASSES:
            exclusions.append(("CLASS_SEMANTIC", target, ",".join(sorted(sources)), SEMANTIC_NON_DROPIN_CLASSES[target]))
        elif len(sources) > 1:
            exclusions.append(("CLASS_CONFLICT", target, ",".join(sorted(sources)), "Multiple 1.16.5 MCP classes map to this 1.18.2 class"))
        else:
            src = next(iter(sources))
            if src != target:
                out_classes.append((target, src))

    # 2. Reverse field renames: (owner_1182, moj_1182) -> (mcp_1165, srg_1165)
    f_mcp_by_target: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    f_srg_by_target: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    f_srg1182_by_target: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    for row in read_tsv(SRC_DIR / "field-renames.tsv.gz"):
        if len(row) < 4:
            continue
        owner, old_name, moj_name, srg1182 = row[:4]
        if srg1182.startswith("f_"):
            f_srg1182_by_target[(owner, moj_name)].add(srg1182)
        if SRG_FIELD_RE.match(old_name):
            f_srg_by_target[(owner, moj_name)].add(old_name)
        else:
            f_mcp_by_target[(owner, moj_name)].add(old_name)

    out_fields: list[tuple[str, ...]] = []
    out_srg_rows: list[tuple[str, ...]] = []
    srg_f_by_key: dict[tuple[str, str], set[tuple[str, str, str]]] = collections.defaultdict(set)
    all_field_keys = sorted(set(f_mcp_by_target) | set(f_srg_by_target))
    for key in all_field_keys:
        owner, moj_name = key
        mcp_set = f_mcp_by_target.get(key, set())
        srg_set = f_srg_by_target.get(key, set())
        if len(mcp_set) > 1:
            exclusions.append(("FIELD_CONFLICT", f"{owner}#{moj_name}", ",".join(sorted(mcp_set)), "Multiple 1.16.5 MCP fields map to this 1.18.2 field"))
            continue
        if len(srg_set) > 1:
            exclusions.append(("FIELD_SRG_CONFLICT", f"{owner}#{moj_name}", ",".join(sorted(srg_set)), "Multiple 1.16.5 SRG fields map to this 1.18.2 field"))
        mcp_val = next(iter(mcp_set)) if len(mcp_set) == 1 else ""
        srg_val = next(iter(srg_set)) if len(srg_set) == 1 else ""
        if srg_val:
            for srg1182 in sorted(f_srg1182_by_target.get(key, set())):
                srg_f_by_key[(owner, srg1182)].add((moj_name, srg_val, mcp_val))
        if not mcp_val and not srg_val:
            continue
        if mcp_val == moj_name and not srg_val:
            continue
        out_fields.append((owner, moj_name, mcp_val, srg_val))

    for (owner, srg1182), entries in sorted(srg_f_by_key.items()):
        srg1165_set = {e[1] for e in entries}
        if len(srg1165_set) == 1 and len(entries) == 1:
            moj_name, srg_val, mcp_val = next(iter(entries))
            out_srg_rows.append(("F", srg1182, owner, moj_name, srg_val, mcp_val))
        elif len(srg1165_set) > 1:
            exclusions.append(("SRG_FIELD_CONFLICT", f"{owner}#{srg1182}", ",".join(sorted(srg1165_set)), "Multiple 1.16.5 SRG fields map to this 1.18.2 SRG field"))

    # 3. Reverse method renames: (owner_1182, moj_1182, desc_1182) -> (mcp_1165, srg_1165)
    m_mcp_by_target: dict[tuple[str, str, str], set[str]] = collections.defaultdict(set)
    m_srg_by_target: dict[tuple[str, str, str], set[str]] = collections.defaultdict(set)
    m_srg1182_by_target: dict[tuple[str, str, str], set[str]] = collections.defaultdict(set)
    for row in read_tsv(SRC_DIR / "method-renames.tsv.gz"):
        if len(row) < 6:
            continue
        owner, old_name, _arity, moj_name, desc, srg1182 = row[:6]
        key = (owner, moj_name, desc)
        if srg1182.startswith("m_"):
            m_srg1182_by_target[key].add(srg1182)
        if SRG_METHOD_RE.match(old_name):
            m_srg_by_target[key].add(old_name)
            if old_name in REVIEWED_MCP_IDENTITIES:
                verified = REVIEWED_MCP_IDENTITIES[old_name]
                if verified != moj_name:
                    raise ValueError(f"Reviewed MCP binding changed: {old_name} -> {moj_name}")
                m_mcp_by_target[key].add(verified)
        else:
            m_mcp_by_target[key].add(old_name)

    out_methods: list[tuple[str, ...]] = []
    srg_m_by_key: dict[tuple[str, str, str], set[tuple[str, str, str]]] = collections.defaultdict(set)
    all_method_keys = sorted(set(m_mcp_by_target) | set(m_srg_by_target))
    for key in all_method_keys:
        owner, moj_name, desc = key
        mcp_set = m_mcp_by_target.get(key, set())
        srg_set = m_srg_by_target.get(key, set())
        if len(mcp_set) > 1:
            exclusions.append(("METHOD_CONFLICT", f"{owner}#{moj_name}{desc}", ",".join(sorted(mcp_set)), "Multiple 1.16.5 MCP methods map to this 1.18.2 method"))
            continue
        if len(srg_set) > 1:
            exclusions.append(("METHOD_SRG_CONFLICT", f"{owner}#{moj_name}{desc}", ",".join(sorted(srg_set)), "Multiple 1.16.5 SRG methods map to this 1.18.2 method"))
        mcp_val = next(iter(mcp_set)) if len(mcp_set) == 1 else ""
        srg_val = next(iter(srg_set)) if len(srg_set) == 1 else ""
        if srg_val:
            for srg1182 in sorted(m_srg1182_by_target.get(key, set())):
                srg_m_by_key[(owner, srg1182, desc)].add((moj_name, srg_val, mcp_val))
        if not mcp_val and not srg_val:
            continue
        if mcp_val == moj_name and not srg_val:
            continue
        arity = str(_descriptor_arity(desc))
        out_methods.append((owner, moj_name, arity, mcp_val, desc, srg_val))

    for (owner, srg1182, desc), entries in sorted(srg_m_by_key.items()):
        srg1165_set = {e[1] for e in entries}
        if len(srg1165_set) == 1 and len(entries) == 1:
            moj_name, srg_val, mcp_val = next(iter(entries))
            out_srg_rows.append(("M", srg1182, owner, moj_name, desc, srg_val, mcp_val))
        elif len(srg1165_set) > 1:
            exclusions.append(("SRG_METHOD_CONFLICT", f"{owner}#{srg1182}{desc}", ",".join(sorted(srg1165_set)), "Multiple 1.16.5 SRG methods map to this 1.18.2 SRG method"))

    write_tsv(OUT_DIR / "class-renames.tsv", out_classes)
    write_tsv(OUT_DIR / "field-renames.tsv.gz", out_fields)
    write_tsv(OUT_DIR / "method-renames.tsv.gz", out_methods)
    write_tsv(OUT_DIR / "srg-1182-to-1165.tsv.gz", out_srg_rows)
    write_tsv(OUT_DIR / "ambiguous-exclusions.tsv", exclusions)
    return {
        "classes": len(out_classes),
        "fields": len(out_fields),
        "methods": len(out_methods),
        "srg_reverse": len(out_srg_rows),
        "exclusions": len(exclusions),
    }


if __name__ == "__main__":
    stats = build()
    print("Built forge-1.18.2-to-forge-1.16.5 reverse mapping tables:", stats)
