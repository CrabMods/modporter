"""Compile test-only 1.12.2 placement probes against the exact offline Forge .2860 SDK.
Never modifies input jars, remaps an author mod, or invokes a migration.
"""
import argparse
import csv
from functools import lru_cache
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "backends/forge-1.8.9-to-forge-1.12.2/src/test/resources/routes/world"
PINS = {
    "forge2860-SERVER-named.jar": "12afc57a5c5c7e634519d615bbad615c87bc3b44592444d222d7069bb47fb84c",
    "forge2860-CLIENT-installed-r2.jar": "1a1dfdcc64e51027c332bf1651dd5c8784476df624d00178413461821f15103b",
    "forge-1.12.2-14.23.5.2860-userdev3.jar": "9040f8f95d7296eb2f4ae9dd638021b6af43cedfa1ca4d30a2beae5491e9f3e2",
    "mcp_config-1.12.2-20200226.224830.zip": "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
    "mcp_snapshot-20171003-1.12.zip": "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
    "minecraft-1.12.2-server.jar": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
    "launchwrapper-1.12.jar": "57f402b626d16cc2705bf2a37add7adbb074f0ca3b3102fa6e23aa303dae682f",
    "asm-debug-all-5.2.jar": "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e",
    "guava-21.0.jar": "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480",
}


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_mappings(sdk):
    with zipfile.ZipFile(sdk / "mcp_snapshot-20171003-1.12.zip") as mcp:
        aliases = {row["searge"]: row["name"] for kind in ("fields", "methods")
                   for row in csv.DictReader(io.StringIO(mcp.read(kind + ".csv").decode()))}
    with zipfile.ZipFile(sdk / "mcp_config-1.12.2-20200226.224830.zip") as config:
        lines = config.read("config/joined.tsrg").decode().splitlines()
    class_names = dict(line.split() for line in lines if not line.startswith("\t"))
    names = {}
    for line in lines:
        cells = line.split()
        if not line.startswith("\t"):
            owner = cells[-1]
            continue
        symbol = cells[-1]
        if symbol.startswith(("func_", "field_")) and symbol not in aliases:
            continue
        desc = "" if len(cells) == 2 else re.sub(
            r"L([^;]+);", lambda match: "L" + class_names.get(match[1], match[1]) + ";", cells[1])
        names[owner, symbol] = aliases.get(symbol, symbol), desc
    return names


class ClassFile:
    """Minimal JVM constant-pool and declaration reader, not a name-only grep."""
    def __init__(self, data):
        self.data = data
        self.offset = 0
        require(self.integer(4) == 0xcafebabe, "Invalid class")
        self.take(4)
        count = self.integer(2)
        self.pool = [None]
        while len(self.pool) < count:
            tag = self.integer(1)
            if tag == 1:
                self.pool.append((tag, self.take(self.integer(2)).decode("utf-8", "replace")))
            elif tag in (7, 8, 16, 19, 20):
                self.pool.append((tag, self.integer(2)))
            elif tag in (3, 4):
                self.pool.append((tag, self.integer(4)))
            elif tag in (5, 6):
                self.take(8)
                self.pool.extend((None, None))
            elif tag == 15:
                self.pool.append((tag, self.integer(1), self.integer(2)))
            elif tag in (9, 10, 11, 12, 17, 18):
                self.pool.append((tag, self.integer(2), self.integer(2)))
            else:
                raise ValueError(f"Unknown class constant {tag}")
        self.integer(2)
        self.name = self.name_at(self.integer(2))
        self.parent = self.name_at(self.integer(2))
        self.interfaces = [self.name_at(self.integer(2)) for _ in range(self.integer(2))]
        self.fields = self.members()
        self.methods = self.members()
        self.skip_attributes()
        require(self.offset == len(data), "Trailing class bytes")

    def take(self, size):
        start = self.offset
        self.offset += size
        require(self.offset <= len(self.data), "Truncated class")
        return self.data[start:self.offset]

    def integer(self, size):
        return int.from_bytes(self.take(size), "big")

    def name_at(self, index):
        if index == 0:
            return ""
        tag, value = self.pool[index]
        if tag == 7:
            return self.name_at(value)
        require(tag == 1, "Expected JVM identifier")
        return value

    def members(self):
        result = set()
        for _ in range(self.integer(2)):
            self.integer(2)
            result.add((self.name_at(self.integer(2)), self.name_at(self.integer(2))))
            self.skip_attributes()
        return result

    def skip_attributes(self):
        for _ in range(self.integer(2)):
            self.integer(2)
            self.take(self.integer(4))

    def refs(self):
        for entry in self.pool:
            if entry and entry[0] in (9, 10, 11):
                tag, owner, name_type = entry
                kind, member, desc = self.pool[name_type]
                require(kind == 12, "Expected NameAndType")
                yield tag, self.name_at(owner), self.name_at(member), self.name_at(desc)


def bind(sdk, named, compiled):
    names = read_mappings(sdk)
    with zipfile.ZipFile(sdk / "forge-1.12.2-14.23.5.2860-userdev3.jar") as patched:
        patch = patched.read("patches/net/minecraft/world/WorldProvider.java.patch").decode().splitlines()
        player_list_patch = patched.read("patches/net/minecraft/server/management/PlayerList.java.patch").decode().splitlines()
    require("+    public int getDimension()" in patch, "Missing Forge dimension accessor")
    require("+    public void transferPlayerToDimension(EntityPlayerMP p_187242_1_, int p_187242_2_, net.minecraftforge.common.util.ITeleporter teleporter)" in player_list_patch,
            "Missing Forge PlayerList transferPlayerToDimension accessor")
    result = {}
    with zipfile.ZipFile(named) as classes:
        paths = set(classes.namelist())

        @lru_cache(None)
        def lookup(owner):
            return ClassFile(classes.read(owner + ".class"))

        def closure(owner, seen):
            if owner in seen or owner + ".class" not in paths:
                return
            seen.add(owner)
            cls = lookup(owner)
            yield cls
            for parent in [cls.parent, *cls.interfaces]:
                yield from closure(parent, seen)

        for path in compiled:
            for tag, owner, member, desc in ClassFile(path.read_bytes()).refs():
                key = owner, member, desc
                if member.startswith("<") or not owner.startswith(("net/minecraft/", "net/minecraftforge/")):
                    continue
                if owner.startswith("net/minecraft/launchwrapper/"):
                    continue
                declaring = []
                for cls in closure(owner, set()):
                    if (member, desc) in (cls.fields if tag == 9 else cls.methods):
                        declaring.append(cls.name)
                        if tag == 9:
                            break
                slots = {symbol for (container, symbol), ref in names.items()
                         if container in declaring and ref == (member, "" if tag == 9 else desc)}
                if slots:
                    require(len(slots) == 1, f"Ambiguous override: {key}")
                    result[key], = slots
                elif ((member, desc) == ("name", "()Ljava/lang/String;") and not declaring
                      and lookup(owner).parent == "java/lang/Enum"):
                    result[key] = member
                elif (key == ("net/minecraft/world/WorldProvider", "getDimension", "()I")
                      and declaring == [owner]):
                    result[key] = member
                elif (key == ("net/minecraft/server/management/PlayerList", "transferPlayerToDimension",
                              "(Lnet/minecraft/entity/player/EntityPlayerMP;ILnet/minecraftforge/common/util/ITeleporter;)V")
                      and declaring == [owner]):
                    result[key] = member
                elif owner.startswith("net/minecraftforge/") and any(
                        candidate.startswith("net/minecraftforge/") for candidate in declaring):
                    continue
                elif ((member, desc) == ("getRegistryName", "()Lnet/minecraft/util/ResourceLocation;")
                      and "net/minecraftforge/registries/IForgeRegistryEntry" in declaring):
                    result[key] = member
                else:
                    raise ValueError(f"Unresolved member: {key}")
    return "".join(" ".join((*key, value)) + "\n" for key, value in sorted(result.items()))



def export_sdk(sdk, java_home, out, role):
    """Publish only a local reproduction recipe. The SDK and the game must stay private."""
    export = ROOT / "src/test/resources/com/modporter/rules/forge189to1122/export-forge1122-named-sdk.js"
    require(digest(export) == "e8d94c900d6d6f03a3a2d29ae5b3af3d95ecae595b9330126fcbb356fb7cab1b",
            "Unexpected exporter; preserve original LF bytes")
    universal = "forge-1.12.2-14.23.5.2860-universal.jar"
    client = role == "integrated"
    toolchain = {
        universal: "cd3fbf85d7ca744507fd6a37a41b90122d43e616a4f8962332b1b658655e8a64",
        "asm-debug-all-5.2.jar": PINS["asm-debug-all-5.2.jar"],
        "launchwrapper-1.12.jar": PINS["launchwrapper-1.12.jar"],
        "lzma-0.0.1.jar": "0c3085cb93c3ef95d731c274b6f2dd195aa0405fe9328d69cab7f5e899d5e124",
        "commons-io-2.5.jar": "a10418348d234968600ccb1d988efcbbd08716e1d96936ccc1880e7d22513474",
        "log4j-api-2.15.0.jar": "c8c33e7e8e05496dae69cf0caac8c3092cffd937a164526e92922d2d566d0a55",
        "log4j-core-2.15.0.jar": "419a8512895971b7b4f4f33e620d361254e5c9552b904b0474b09ddd4a6a220b",
        "guava-21.0.jar": PINS["guava-21.0.jar"],
        "commons-lang3-3.5.jar": "8ac96fc686512d777fca85e144f196cd7cfe0c0aec23127229497d1a38ff651c",
        "jopt-simple-5.0.3.jar": "6f45c00908265947c39221035250024f2caec9a15c1c8cf553ebeecee289f342",
    }
    inputs = {**toolchain, "minecraft-1.12.2-server.jar": PINS["minecraft-1.12.2-server.jar"],
              "mcp_snapshot-20171003-1.12.zip": PINS["mcp_snapshot-20171003-1.12.zip"]}
    if client:
        inputs["minecraft-1.12.2-client.jar"] = "8ada07da5ee77dad3527bd7278fbd05ee1fc8a597813b216a871a2d7d64cc64f"
    for name, pin in inputs.items():
        require(digest(sdk / name) == pin, f"Changed original input {name}")
    output = sdk / ("forge2860-CLIENT-installed-r2.jar" if client else "forge2860-SERVER-named.jar")
    require(not output.exists() and not output.is_symlink(), "Do not overwrite an SDK")
    out.mkdir(mode=0o700, exist_ok=False)
    forge = sdk / universal
    cp = [sdk / name for name in toolchain]
    if client:
        # FML resolves server classes via its manifest during the client export.
        import shutil
        with zipfile.ZipFile(forge) as archive:
            manifest = archive.read("META-INF/MANIFEST.MF").decode().replace("\r\n ", "")
        installed = next(line.partition(": ")[2].split() for line in manifest.splitlines()
                         if line.startswith("Class-Path: "))
        require(installed[-1] == "minecraft_server.1.12.2.jar", "Stock installation expected")
        forge = out / "forge-1.12.2-14.23.5.2860.jar"
        shutil.copyfile(cp[0], forge)
        cp[0] = forge
        shutil.copyfile(sdk / "minecraft-1.12.2-server.jar", out / installed[-1])
        for path in installed[:-1]:
            require(path.startswith("libraries/") and ".." not in Path(path).parts, "Invalid library path")
            if Path(path).name not in toolchain:
                continue
            destination = out / path
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(sdk / Path(path).name, destination)
    environment = dict(os.environ,
                       MODPORTER_FORGE1122_NAMED_SIDE="CLIENT" if client else "SERVER",
                       MODPORTER_FORGE1122_UNIVERSAL=str(forge),
                       MODPORTER_MINECRAFT1122_CLIENT=str(sdk / "minecraft-1.12.2-client.jar"),
                       MODPORTER_MINECRAFT1122_SERVER=str(sdk / "minecraft-1.12.2-server.jar"),
                       MODPORTER_MCP1122_SNAPSHOT=str(sdk / "mcp_snapshot-20171003-1.12.zip"),
                       MODPORTER_FORGE1122_NAMED_EXPORT=str(output))
    java = java_home / "bin" / ("java.exe" if os.name == "nt" else "java")
    cmd = [str(java), "-Xmx650m", "-XX:ActiveProcessorCount=2", "-Dlog4j2.formatMsgNoLookups=true", "-cp",
           os.pathsep.join(map(str, cp)), "jdk.nashorn.tools.Shell", str(export)]
    with (out / "export.log").open("xb") as writer:
        subprocess.run(cmd, env=environment, cwd=out, stdin=subprocess.DEVNULL, stdout=writer,
                       stderr=subprocess.STDOUT, check=True)
    require(all(digest(sdk / k) == v for k, v in inputs.items()), "Changed SDK inputs")
    require(digest(output) == PINS[output.name], "Named SDK mismatch")
    (out / "export.json").write_text(json.dumps({"inputs": inputs, "argv": cmd, "java": digest(java),
                                                  "named": digest(output), "exporter": digest(export)},
                                                 indent=2), encoding="utf-8")
    print(role, output.name, digest(output))


def package(destination, role):
    manifest = "Manifest-Version: 1.0\r\n"
    if role == "integrated":
        manifest += ("FMLCorePlugin: com.modporter.validation.forge1122.observer.\r\n"
                     " InputObserver1122\r\nFMLCorePluginContainsFMLMod: true\r\n")
    output = destination / "probe.jar"
    with zipfile.ZipFile(output, "x") as jar:
        jar.writestr(zipfile.ZipInfo("META-INF/MANIFEST.MF"), manifest + "\r\n")
        for path in sorted((destination / "srg").rglob("*.class")):
            data = path.read_bytes()
            require(not any(value in data for value in (
                b"java/lang/reflect/", b"java/lang/invoke/MethodHandle", b"forName", b"setAccessible")),
                "Reflection or dynamic method access is not supported")
            jar.writestr(zipfile.ZipInfo(path.relative_to(destination / "srg").as_posix()), data)
    return output


def build(sdk, java_home, out, role):
    client = role == "integrated"
    named = "forge2860-CLIENT-installed-r2.jar" if client else "forge2860-SERVER-named.jar"
    deps = [named, "minecraft-1.12.2-server.jar", "launchwrapper-1.12.jar", "asm-debug-all-5.2.jar",
            "guava-21.0.jar"]
    required = [name for name in PINS if not name.startswith("forge2860-") or name == named]
    for name in required:
        require(digest(sdk / name) == PINS[name], f"Wrong SDK input: {name}")
    src = ["LiveContent.java"]
    src.extend(["ClientWorld1122.java", "InputObserver1122.java"] if client else ["ServerPlacement1122.java"])
    javac, java = [java_home / "bin" / (name + (".exe" if os.name == "nt" else "")) for name in ("javac", "java")]
    inputs = [javac, java, Path(__file__).resolve(), *(SOURCES / name for name in src + ["MapStack.java"]),
              *(sdk / name for name in required)]
    lock = {str(path): digest(path) for path in inputs}
    out.mkdir(mode=0o700, exist_ok=False)
    for part in ("classes", "mapper", "srg"):
        (out / part).mkdir()
    commands = []

    def execute(stage, *params):
        command = list(map(str, params))
        commands.append(command)
        (out / (stage + ".argv.json")).write_text(json.dumps(command), encoding="utf-8")
        with (out / (stage + ".log")).open("xb") as stream:
            result = subprocess.run(command, cwd=out, stdin=subprocess.DEVNULL,
                                    stdout=stream, stderr=subprocess.STDOUT, check=False)
        (out / (stage + ".exit")).write_text(str(result.returncode), encoding="ascii")
        result.check_returncode()
        return (out / (stage + ".log")).read_bytes().decode("utf-8", errors="replace")

    require("javac 1.8." in execute("javac-version", javac, "-version"), "A Java 8 JDK is required")
    opts = ["-encoding", "UTF-8", "-proc:none", "-Xlint:all,-path", "-Werror"]
    asm = sdk / "asm-debug-all-5.2.jar"
    execute("mapper", javac, *opts, "-classpath", asm, "-d", "mapper", SOURCES / "MapStack.java")
    execute("javac", javac, *opts, "-classpath", os.pathsep.join(str(sdk / name) for name in deps),
            "-d", "classes", *(SOURCES / name for name in sorted(src)))
    compiled = sorted((out / "classes").rglob("*.class"))
    mapping = bind(sdk, sdk / named, compiled)
    require(mapping, "No game member bindings")
    (out / "map.srg").write_bytes(mapping.encode())
    log = execute("map", java, "-cp", os.pathsep.join(["mapper", str(asm)]),
                  "MapStack", "map.srg", "srg", *compiled)
    require(len(mapping.splitlines()) == log.count("VERIFIED-BINDING: "), "Unobserved remap")
    require(len(compiled) == len(list((out / "srg").rglob("*.class"))), "Missing mapped class")
    probe = package(out, role)
    require(lock == {str(path): digest(path) for path in inputs}, "Build input changed")
    files = {p.relative_to(out).as_posix(): digest(p) for p in sorted(out.rglob("*")) if p.is_file()}
    receipt = dict(schema="modporter.forge1122.probe-build.v1", role=role, inputs=lock, files=files,
                   bindings=len(mapping.splitlines()), artifactSha256=digest(probe), invocations=commands)
    with (out / "build.json").open("x", encoding="utf-8") as writer:
        json.dump(receipt, writer, indent=2, sort_keys=True)
    print(role, probe.name, digest(probe), receipt["bindings"])


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--sdk", type=Path, required=True)
    cli.add_argument("--jdk", type=Path, required=True)
    cli.add_argument("--out", type=Path, required=True)
    cli.add_argument("--role", choices=("dedicated", "integrated"), required=True)
    cli.add_argument("--export-sdk", action="store_true",
                     help="Only export a missing named SDK using original offline files")
    args = cli.parse_args()
    if args.export_sdk:
        return export_sdk(args.sdk.resolve(strict=True), args.jdk.resolve(strict=True), args.out.resolve(), args.role)
    build(args.sdk.resolve(strict=True), args.jdk.resolve(strict=True), args.out.resolve(), args.role)


if __name__ == "__main__":
    main()
