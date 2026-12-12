#!/usr/bin/env python3
"""Build exact Forge 40.3.0 -> 43.5.0 interaction, ore, resource-key or JEI compiler roles.

The result is a four-, five-, six-, seven- or eight-entry compiler manifest per side, not an SDK or a runtime.
Supply the original three-entry transition manifests and the named 40.3.0
ForgeGradle build. For 43.5.0, use the official joined binary patch and
mapping, or a previously generated matching owner projection.
"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import zipfile

BASE = {
    "old": (
        "593a438cd5bb93c6165a969d9a508a77d37ef22855ee8fa7c17c8a1a2ee84697",
        "6b7e7177c539669b891fdc5f8ae83cc5500cf235d71d0d2dc3b2ca412376d5b5",
        "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9"),
    "target": (
        "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",
        "81e0cd298805651b982b3db3e024b22692b1d4ec426eeafb3e8bdb03f0be08e9",
        "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897"),
}
OWNERS = {
    "old": "3df507e882ab466faa812878fd48d5ee425bd3770ee7e9435ec123b4dd6c6df1",
    "target": "bbb7e98481b0f8bce39f2abc553e030b6b3a9531fd92fe35879333526d1b4faa",
}
ROOTS = tuple("net/minecraft/world/entity/" + name for name in ("Entity", "LivingEntity", "player/Player"))

ORE_ROOTS = tuple("net/minecraft/" + name for name in (
    "world/level/levelgen/feature/OreFeature", "world/level/levelgen/feature/Feature",
    "world/level/levelgen/feature/FeaturePlaceContext", "world/level/levelgen/feature/ConfiguredFeature",
    "world/level/levelgen/feature/configurations/FeatureConfiguration",
    "world/level/levelgen/feature/configurations/OreConfiguration",
    "world/level/levelgen/structure/templatesystem/RuleTest",
    "world/level/levelgen/BitRandomSource", "world/level/levelgen/LegacyRandomSource",
    "world/level/levelgen/PositionalRandomFactory", "util/RandomSource"))
ORE_OWNERS = {
    "old": "beb8f14d6aa50534d5c7601c1d4501430688f35a30f928654e3997705d9e4c9c",
    "target": "e5e2fad9e17c4cb9256fb522749955552ae261dc9500f03d7b229d7655276649",
}
IDENTITY_ROOTS = ("net/minecraft/resources/ResourceLocation",)
IDENTITY_OWNERS = {
    "old": "14ece6bafc0fc855f927b475572cf9ec62ba9ca2be026b89d708f0411c7abe73",
    "target": "9d389e5f7b2127835e3e0517882a08baf9d00e6d550a51b5cf1e004dd5d72794",
}
JEI = {
    "old": "2a385da4c950cba00c25ff55b250cff5fa4f36fbc71d8d6cf737d26fdd1788bd",
    "target": "9fcd511403b409cdfc8e842e3f62d66e4d4c3c6c9fe2f4284919b4ca9848ab61",
}
BRIGADIER = "edc4926aa4b49010f6e7ac46efd623fb38f9517344d26f6251d79a26a9738c0b"
DFU = {
    "old": "fef342ed9e0bc30de8bd900559e719eac3585ee10c2961a4ebf19fc49a83054f",
    "target": "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",
}

def check(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def pin(path, expected):
    check(path is not None and path.is_file() and digest(path) == expected, f"Wrong input: {path}")
    return path.resolve(strict=True)


def roles(path, side):
    check(path.stat().st_size <= 65536, "Oversize manifest")
    lines = path.read_text(encoding="utf-8").splitlines()
    check(len(lines) == 3, "Exactly three original roles required")
    result = []
    for line, expected in zip(lines, BASE[side], strict=True):
        stated, name = line.split("\t")
        jar = Path(name)
        check(stated == expected and jar.resolve(strict=True) == jar, "Unexpected role order or path")
        result.append(pin(jar, expected))
    return result


def extract(inputs, destination, roots, count):
    # First occurrence wins across patch/joined, never within a single archive.
    found = {}
    for jar in inputs:
        with zipfile.ZipFile(jar) as src:
            chosen = [n for n in src.namelist() if n.endswith(".class") and any(
                n == root + ".class" or n.startswith(root + "$") for root in roots)]
            check(len(set(chosen)) == len(chosen), f"Duplicate named owner in {jar}")
            for name in chosen:
                if name not in found:
                    found[name] = src.read(name)
    check(len(found) == count, "Named class count mismatch; full class bytes are checked after extraction")
    with zipfile.ZipFile(destination, "x") as archive:
        for name in sorted(found):
            archive.writestr(zipfile.ZipInfo(name), found[name])
    return destination


def mapped_target(args, target):
    if args.target_cached_named:
        # The final, deterministic, class-only digest below is mandatory on this path too.
        return args.target_cached_named
    universal, joined, bus = target
    patch = pin(args.target_patch, "9d382e97ed113a076e72e3b6b55cfbc7003755c8ebf485560b956bb69434bfa3")
    mapping = pin(args.target_map, "0f351f2b7943df7eb9145b04941a2a1d5eebd0a99521f8d936ce78aaa972a0d0")
    fart = pin(args.fart, "c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679")
    libs = [patch, joined, universal, bus]
    before = extract(libs[:3], args.output / "target-owners-srg.jar", args.roots, args.counts["target"])
    after = args.output / "target-fart.jar"
    command = [args.java.resolve(strict=True), "-XX:ActiveProcessorCount=2", "-Xmx550m", "-XX:+UseSerialGC",
               "-jar", fart, "--input", before, "--output", after, "--map", mapping, "--threads", "1"]
    for lib in libs:
        command.extend(["--lib", lib])
    with (args.output / "fart.raw").open("xb") as log:
        subprocess.run(command, cwd=args.output, stdout=log, stderr=subprocess.STDOUT, timeout=150, check=True)
    return after


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("old-base", "target-base", "old-named", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    for name in ("target-cached-named", "target-patch", "target-map", "fart", "java"):
        parser.add_argument("--" + name, type=Path)
    parser.add_argument("--profile", choices=("interactions", "ore", "resource-keys", "jei-identity", "jei-ingredients"), default="interactions")
    parser.add_argument("--old-dfu", type=Path)
    parser.add_argument("--target-dfu", type=Path)
    parser.add_argument("--old-jei", type=Path)
    parser.add_argument("--target-jei", type=Path)
    parser.add_argument("--target-jei-forge-api", type=Path)
    parser.add_argument("--brigadier", type=Path)
    args = parser.parse_args()
    ore = args.profile == "ore"
    args.roots = ORE_ROOTS if ore else ROOTS
    args.counts = {"old": 12, "target": 13} if ore else {"old": 11, "target": 11}
    owners = ORE_OWNERS if ore else OWNERS
    suffix = {"old": [], "target": []}
    suffix_hashes = {"old": [], "target": []}
    if args.profile in ("resource-keys", "jei-identity", "jei-ingredients"):
        args.roots = IDENTITY_ROOTS
        args.counts = {"old": 2, "target": 3}
        owners = IDENTITY_OWNERS
        for side, api, dfu in (("old", args.old_jei, args.old_dfu), ("target", args.target_jei, args.target_dfu)):
            suffix[side] = [pin(dfu, DFU[side]), pin(args.brigadier, BRIGADIER)]
            suffix_hashes[side] = [DFU[side], BRIGADIER]
            if args.profile != "resource-keys":
                suffix[side].insert(0, pin(api, JEI[side]))
                suffix_hashes[side].insert(0, JEI[side])
        if args.profile == "jei-ingredients":
            forge_api = "2fe9dcd7bbbf513f3122eb8b5f5fd3e901de7776a711ec7eb13b0645a2394597"
            suffix["target"].append(pin(args.target_jei_forge_api, forge_api))
            suffix_hashes["target"].append(forge_api)
    elif ore:
        for side, jar in (("old", args.old_dfu), ("target", args.target_dfu)):
            suffix[side] = [pin(jar, DFU[side])]
            suffix_hashes[side] = [DFU[side]]
    if not args.target_cached_named and not all((args.java, args.target_patch, args.target_map, args.fart)):
        parser.error("Supply --target-cached-named or all of --target-patch --target-map --fart --java")
    args.output = args.output.absolute()
    check(not any(c in str(args.output) for c in "\t\n\r" + os.pathsep), "Unrepresentable compiler path")
    check(args.output.parent.resolve(strict=True) == args.output.parent, "Expected physical output parent")
    bases = {"old": roles(args.old_base, "old"), "target": roles(args.target_base, "target")}
    args.output.mkdir(mode=0o700)
    projections = {}
    for side, source in (("old", args.old_named), ("target", mapped_target(args, bases["target"]))):
        dest = extract([source], args.output / (side + "-named-owners.jar"), args.roots, args.counts[side])
        projections[side] = pin(dest, owners[side])
    for side in ("old", "target"):
        files = [projections[side], *bases[side], *suffix[side]]
        hashes = [owners[side], *BASE[side]] + suffix_hashes[side]
        for jar, h in zip(files, hashes, strict=True):
            pin(jar, h)
        manifest = args.output / (side + ".tsv")
        manifest.write_bytes("".join(f"{h}\t{p}\n" for h, p in zip(hashes, files, strict=True)).encode())
        print(side, digest(manifest), manifest, sep="\t")


if __name__ == "__main__":
    main()

