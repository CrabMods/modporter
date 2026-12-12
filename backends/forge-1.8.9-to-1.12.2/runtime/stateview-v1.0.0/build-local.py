#!/usr/bin/env python3
"""Build the isolated 2859 metadata view component without loading or repackaging game classes."""
import argparse
import csv
from io import StringIO
import re
from hashlib import sha256
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
PACKAGE = "com/modporter/runtime/forge1122/stateview/"
BLOCKS = ("BlockTripWire", "BlockCommandBlock")
PINS = {
    "config": "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
    "mcp": "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
    "old": "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192",
    "named": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "minecraft": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
    "asm": "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e",
}
RUNTIME = "2103ec750a21e8af588e6d8d57b529742438d4c2fc8f47cbbfb6381da57c371e"


def pin(file, expected):
    if not file.is_file() or file != file.resolve(strict=True) or sha256(file.read_bytes()).hexdigest() != expected:
        raise ValueError("Unverified physical input: " + str(file))
    return file


def pack(stage, classes):
    expected = sorted(PACKAGE + n + ".class" for n in (
        "Anchor", "NativeStateViews", "NativeStateViews$Tables"))
    actual = sorted(p.relative_to(classes).as_posix() for p in classes.rglob("*") if p.is_file())
    if actual != expected:
        raise ValueError("Unexpected runtime classes")
    files = {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\r\n\r\n"}
    for name in expected:
        content = (classes / name).read_bytes()
        if content[:8] != b"\xca\xfe\xba\xbe\x00\x00\x00\x34":
            raise ValueError("Not Java 8: " + name)
        if any(s in content for s in (b"java/lang/reflect", b"java/lang/invoke", b"java/lang/Class",
                                       b"getClass", b"getDeclared", b"setAccessible", b"ReflectionHelper")):
            raise ValueError("Unexpected dynamic lookup: " + name)
        files[name] = content
    with ZipFile(stage, "x", compression=ZIP_STORED) as archive:
        for name, content in files.items():
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, content)


def bindings(paths):
    block = "net/minecraft/block/Block"
    state = "net/minecraft/block/state/IBlockState"
    registry = "net/minecraft/init/Blocks"
    flags = "net/minecraft/block/properties/PropertyBool"
    prop = "net/minecraft/block/properties/IProperty"
    specs = [
        (registry, "TRIPWIRE", "L" + block + ";", "field_150473_bD"),
        (registry, "COMMAND_BLOCK", "L" + block + ";", "field_150483_bI"),
        (block, "getDefaultState", "()L" + state + ";", "func_176223_P"),
        (block, "getStateFromMeta", "(I)L" + state + ";", "func_176203_a"),
        (block, "getMetaFromState", "(L" + state + ";)I", "func_176201_c"),
        (state, "getBlock", "()L" + block + ";", "func_177230_c"),
        (state, "getValue", "(L" + prop + ";)Ljava/lang/Comparable;", "func_177229_b"),
        (flags, "create", "(Ljava/lang/String;)L" + flags + ";", "func_177716_a"),
        ("net/minecraft/block/state/BlockStateContainer", "getValidStates",
         "()Lcom/google/common/collect/ImmutableList;", "func_177619_a"),
    ]
    for name, slot in (("POWERED", "176293_a"), ("ATTACHED", "176294_M"), ("DISARMED", "176295_N"),
                       ("NORTH", "176296_O"), ("EAST", "176291_P"), ("SOUTH", "176289_Q"), ("WEST", "176292_R")):
        specs.append((block + "TripWire", name, "L" + flags + ";", "field_" + slot))
    with ZipFile(paths["mcp"]) as mcp:
        names = {row["searge"]: row["name"] for csvname in ("methods.csv", "fields.csv")
                 for row in csv.DictReader(StringIO(mcp.read(csvname).decode("utf-8")))}
    with ZipFile(paths["config"]) as config:
        lines = config.read("config/joined.tsrg").decode("utf-8").splitlines()
    classes = dict(line.split() for line in lines if not line.startswith("\t"))
    members = set()
    for line in lines:
        parts = line.split()
        if not line.startswith("\t"):
            owner = parts[1]
            continue
        desc = "" if len(parts) == 2 else re.sub(
            "L([^;]+);", lambda m: "L" + classes.get(m[1], m[1]) + ";", parts[1])
        members.add((owner, parts[-1], desc))
    for owner, name, desc, srg in specs:
        signature = "" if srg.startswith("field_") else desc
        if names[srg] != name or (owner, srg, signature) not in members:
            raise ValueError("Unbound 2859 member " + name)
    specs.extend([
        ("net/minecraft/block/state/BlockStateContainer", "<init>", "(L" + block + ";[L" + prop + ";)V", "<init>"),
        ("net/minecraft/util/ResourceLocation", "<init>", "(Ljava/lang/String;)V", "<init>"),
    ])
    return "".join(" ".join(row) + "\n" for row in specs)


def build(args):
    paths = {k: pin(getattr(args, k).absolute(), sha) for k, sha in PINS.items()}
    target = args.output.absolute()
    if os.path.lexists(target):
        raise FileExistsError(target)
    env = os.environ.copy()
    for k in ("CLASSPATH", "_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS"):
        env.pop(k, None)
    env.update(LC_ALL="C", TZ="UTC")
    jdk = args.java_home.resolve(strict=True) / "bin"
    version = subprocess.run([jdk / "java", "-version"], capture_output=True, text=True, env=env, check=True).stderr
    if 'openjdk version "1.8.0_514"' not in version or "(Temurin)(build 1.8.0_514-b01)" not in version:
        raise ValueError("Use Temurin 8u514-b01")
    with TemporaryDirectory(prefix=".state-view-", dir=target.parent) as d:
        temp = Path(d)
        classes, tools = (temp / name for name in ("classes", "tools"))
        for folder in (classes, tools):
            folder.mkdir()
        for name in ("old", "named"):
            with ZipFile(paths[name]) as sdk:
                for role in BLOCKS:
                    (temp / (name + role + ".class")).write_bytes(sdk.read("net/minecraft/block/" + role + ".class"))
        (temp / "bindings").write_text(bindings(paths), encoding="utf-8")
        javac = [jdk / "javac", "-J-Xmx230m", "-J-XX:+UseSerialGC", "-J-XX:ActiveProcessorCount=1",
                 "-encoding", "UTF-8", "-proc:none", "-Xlint:all", "-Werror"]
        cp = os.pathsep.join(str(f) for k, f in paths.items() if k not in ("old", "mcp", "config"))

        def run(argv):
            subprocess.run(argv, check=True, cwd=temp, env=env)

        run(javac + ["-cp", cp, "-d", classes, *sorted((ROOT / "src").glob("*.java"))])
        run(javac + ["-cp", cp, "-d", tools, ROOT / "tools/Bind.java"])
        run([jdk / "java", "-Xmx150m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1", "-cp",
             os.pathsep.join([str(tools), cp]), "Bind", temp, temp / "bindings",
             classes / PACKAGE / "NativeStateViews.class", classes / PACKAGE / "NativeStateViews$Tables.class"])
        for k, path in paths.items():
            pin(path, PINS[k])
        stage = temp / "checked.jar"
        pack(stage, classes)
        sha = sha256(stage.read_bytes()).hexdigest()
        if sha != RUNTIME:
            raise ValueError("Unexpected runtime digest " + sha)
        os.link(stage, target)
        print(sha, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in (*PINS, "java-home", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    build(parser.parse_args())
