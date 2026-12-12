#!/usr/bin/env python3
"""Apply Forge's own 3.0.1 access transformer to the two offline stock controls."""
import argparse
import csv
import hashlib
import io
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


# Exact Maven paths. No downloads, classpath wildcards or publisher substitutions.
TOOLS = {
    "net/minecraftforge/accesstransformers/3.0.1/accesstransformers-3.0.1.jar":
        "dcbbf5490aa2eb434870e7ebbd1eaa251a1e1c58e95f73cf01acb030d2a0be63",
    "org/antlr/antlr4-runtime/4.9.1/antlr4-runtime-4.9.1.jar":
        "a80502c3140ae7acfbb1f57847c8eb1c101461a969215ec38c3f1ebdff61ac29",
    "net/sf/jopt-simple/jopt-simple/5.0.4/jopt-simple-5.0.4.jar":
        "df26cc58f235f477db07f753ba5a3ab243ebe5789d9f89ecf68dd62ea9a66c28",
    "org/ow2/asm/asm/9.1/asm-9.1.jar":
        "cda4de455fab48ff0bcb7c48b4639447d4de859a7afc30a094a986f0936beba2",
    "org/ow2/asm/asm-commons/9.1/asm-commons-9.1.jar":
        "afcb26dc1fc12c0c4a99ada670908dd82e18dfc488caf5ee92546996b470c00c",
    "org/ow2/asm/asm-tree/9.1/asm-tree-9.1.jar":
        "fd00afa49e9595d7646205b09cecb4a776a8ff0ba06f2d59b8f7bf9c704b4a73",
    "org/ow2/asm/asm-util/9.1/asm-util-9.1.jar":
        "380e2ecd16f7cc0f1a76ba9ba049179b5760a57b282a87a4c653caeff2cd5bd6",
    "org/ow2/asm/asm-analysis/9.1/asm-analysis-9.1.jar":
        "81a88041b1b8beda5a8a99646098046c48709538270c49def68abff25ac3be34",
    "org/apache/logging/log4j/log4j-api/2.15.0/log4j-api-2.15.0.jar":
        "c8c33e7e8e05496dae69cf0caac8c3092cffd937a164526e92922d2d566d0a55",
    "org/apache/logging/log4j/log4j-core/2.15.0/log4j-core-2.15.0.jar":
        "419a8512895971b7b4f4f33e620d361254e5c9552b904b0474b09ddd4a6a220b",
    "cpw/mods/modlauncher/8.1.3/modlauncher-8.1.3.jar":
        "4e0d846f75ffd0dd5042c9b1aa86b8fcc758acd27a004c259d26aebc100ffdf2",
}
MEMBERS = {
    "client": "c8434301cb39fa56e19ba5ee9ed8b644cfdc3dbb680359fcf319353edbd8ab97",
    "server": "a581ed007f6b44e25d535d2317627e7a79cbc3385afd4bcfa2756c863ad056bc",
}
STOCK = {
    "client": "b4905b126c0ed1ef97b2f1f92ed48af00c2c157b5c740f4531b617d4d558ce48",
    "server": "a886f3e7f1403de0d017109188430e70400d03a32e8256c6ffc80945de05f4d5",
}


def check(file, expected):
    if file.is_symlink() or hashlib.sha256(file.read_bytes()).hexdigest() != expected:
        raise ValueError("Different or linked artifact: " + str(file))


def inspect(side, source, target):
    # ZIPFS stamps changed entries at generation time. Check every uncompressed
    # path and byte against the unaltered control and the full member commitment.
    with ZipFile(source) as before, ZipFile(target) as after:
        names = after.namelist()
        if len(names) != len(set(names)) or sorted(names) != sorted(before.namelist()):
            raise ValueError("Incomplete or duplicate archive members")
        changed = []
        digest = hashlib.sha256()
        for name in sorted(names):
            data = before.read(name)
            if after.getinfo(name).file_size > 1048576:
                raise ValueError("Unexpected archive member size")
            result = after.read(name)
            if data != result:
                changed.append(name)
            digest.update(name.encode("utf-8") + b"\0" + hashlib.sha256(result).digest())
        if changed != ["net/minecraft/util/Direction.class"] or digest.hexdigest() != MEMBERS[side]:
            raise ValueError(f"Unverified {side} access projection")
        print(side, len(names), digest.hexdigest(), changed[0])


def declaration(config, snapshot):
    check(config, "80216a0f4ae79d81a5e11ceccaa97582a1f6a2cf079b7703b88a99a26547b342")
    check(snapshot, "10f594cba619b5380e78886adfa9c5dc453106abb7ab0f19db9ee320b3cd57e7")
    with ZipFile(config) as archive:
        lines = archive.read("config/joined.tsrg").decode().splitlines()
    with ZipFile(snapshot) as archive:
        fields = csv.DictReader(io.StringIO(archive.read("fields.csv").decode()))
        mapping = {row["searge"]: row["name"] for row in fields}
    owner = None
    keys = []
    for row in lines:
        if not row.startswith("\t"):
            owner = row.split()[-1]
        elif owner == "net/minecraft/util/Direction" and len(row.split()) == 2:
            field = row.split()[1]
            if mapping.get(field) == "BY_INDEX":
                keys.append(field)
    if keys != ["field_82609_l"]:
        raise ValueError("Unverified Direction index mapping")
    return f"public net.minecraft.util.Direction {mapping[keys[0]]}\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("maven", "stock", "config", "snapshot", "out"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--java", type=Path, help="Temurin 8u514-b01 java executable")
    parser.add_argument("--verify-only", action="store_true", help="Check existing outputs without rewriting")
    args = parser.parse_args()
    paths = [args.maven / name for name in TOOLS]
    for name, digest in TOOLS.items():
        check(args.maven / name, digest)
    directive = declaration(args.config, args.snapshot)
    for side, digest in STOCK.items():
        check(args.stock / (side + "-stock.jar"), digest)
    if args.verify_only:
        for side in STOCK:
            inspect(side, args.stock / (side + "-stock.jar"), args.out / (side + "-access.jar"))
        return
    if args.java is None or not args.java.is_file() or args.out.exists() or args.out.is_symlink():
        parser.error("Supply --java and a new --out directory")
    with TemporaryDirectory(dir=args.out.parent) as work:
        config = Path(work) / "named.cfg"
        config.write_bytes(directive.encode("utf-8"))
        dest = Path(work) / "access"
        dest.mkdir()
        for side in STOCK:
            source = args.stock / (side + "-stock.jar")
            target = dest / (side + "-access.jar")
            subprocess.run([str(args.java.resolve()), "-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC", "-Xmx150m",
                            "-cp", os.pathsep.join(str(p.resolve()) for p in paths),
                            "net.minecraftforge.accesstransformer.TransformerProcessor",
                            "--inJar", str(source.resolve()), "--outJar", str(target.resolve()),
                            "--atFile", str(config.resolve())], cwd=work, check=True)
            check(source, STOCK[side])
            inspect(side, source, target)
        dest.rename(args.out)


if __name__ == "__main__":
    main()
