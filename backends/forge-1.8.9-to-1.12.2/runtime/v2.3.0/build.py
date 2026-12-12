#!/usr/bin/env python3
"""Deterministic SRG build of the shared 2.3 runtime. Never package the compiler view."""
import argparse
import csv
from hashlib import sha256
from io import BytesIO, StringIO
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_STORED, ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
ROOT = "com/modporter/runtime/forge1122/legacy/nativeevents/"
ADDED = ("LegacyRuntimeMod", "LegacyStackCount")
PINS = {
    "sdk": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "asm": "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e",
    "guava": "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480",
    "launchwrapper": "57f402b626d16cc2705bf2a37add7adbb074f0ca3b3102fa6e23aa303dae682f",
    "log4j": "1205ab764b1326f7d96d99baa4a4e12614599bf3d735790947748ee116511fa2",
    "base": "8620902fd55277cdfe1500788ab7a63b71a512904c1b272f4021c93dec03ce97",
    "old": "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192",
    "tsrg": "e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42",
    "mcp": "b346508f8d25e7b2bcf7484b3b1d2e549be1b8e1ba477665153ea64fd138f50c",
}
AT = "30e438a18cedc6109f9dd99914929ecac72b5602647f091eab1d6b96bd9444a8"
EXPECTED = "faaf4c0e2cb6778c0fac828f992bd276dc1f1af9a71ff1fc4894c56ae347f58e"


def check(path, expected):
    if not path.is_file() or path != path.resolve(strict=True) or sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError("Not the exact physical input: " + str(path))
    return path


def named_at(cfg, paths):
    with ZipFile(paths["mcp"]) as mcp:
        names = {}
        for row in csv.DictReader(StringIO(mcp.read("fields.csv").decode("utf-8"))):
            if row["searge"] == "field_77994_a":
                if names or row["side"] != "2":
                    raise ValueError("Expected a single sided-neutral field")
                names[row["searge"]] = row["name"]
    with ZipFile(paths["tsrg"]) as config:
        lines = config.read("config/joined.tsrg").decode("utf-8").splitlines()
    stack = "net/minecraft/item/ItemStack"
    bindings = {"field_77994_a": "stackSize"}
    found = {}
    owner = None
    for line in lines:
        parts = line.split()
        if not line.startswith("\t"):
            owner = parts[1]
        elif owner == stack and parts[-1] in bindings:
            srg = parts[-1]
            if srg in found or len(parts) != 2:
                raise ValueError("Ambiguous signed count field")
            found[srg] = names[srg]
    if found != bindings:
        raise ValueError("Expected exact MCP and SRG ItemStack mappings")
    return "".join("public net.minecraft.item.ItemStack " + bindings[line.split()[2]] + "\n"
                   for line in cfg.read_text(encoding="ascii").splitlines())


def pack(classes, cfg, base):
    entries = {"META-INF/MANIFEST.MF": (b"Manifest-Version: 1.0\r\n"
                b"Maven-Artifact: com.modporter:forge1122-legacy-runtime:2.3.0\r\n"
                b"FMLAT: modporter_slots_at.cfg\r\n\r\n")}
    with ZipFile(base) as jar:
        entries["META-INF/modporter_slots_at.cfg"] = jar.read("META-INF/modporter_slots_at.cfg") + cfg.read_bytes()
        for name in sorted(jar.namelist()):
            if name.endswith(".class") and name != ROOT + "LegacyRuntimeMod.class":
                entries[name] = jar.read(name)
    expected = sorted(ROOT + n + ".class" for n in ADDED)
    if sorted(p.relative_to(classes).as_posix() for p in classes.rglob("*") if p.is_file()) != expected:
        raise ValueError("Unexpected runtime classes")
    entries.update({name: (classes / name).read_bytes() for name in expected})
    if len(entries) != 14 or len(entries["META-INF/modporter_slots_at.cfg"].splitlines()) != 14:
        raise ValueError("Unexpected 2.3 runtime contents")
    out = BytesIO()
    with ZipFile(out, "w", compression=ZIP_STORED) as jar:
        for name, data in entries.items():
            if name.endswith(".class"):
                if not name.startswith(ROOT) or data[:8] != b"\xca\xfe\xba\xbe\x00\x00\x00\x34":
                    raise ValueError("Expected Java 8 class in native ABI")
                if any(s in data for s in (b"java/lang/reflect", b"java/lang/invoke", b"java/lang/Class",
                                            b"forName", b"getDeclared", b"setAccessible", b"ReflectionHelper")):
                    raise ValueError("Non-native access in " + name)
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            jar.writestr(info, data)
    return out.getvalue()


def build(args):
    paths = {k: check(getattr(args, k).absolute(), h) for k, h in PINS.items()}
    cfg = check(HERE / "src/main/resources/META-INF/modporter_count_at.cfg", AT)
    sources = sorted((HERE / "src/main/java").rglob("*.java"))
    if [s.relative_to(HERE / "src/main/java").as_posix() for s in sources] != sorted(ROOT+n+".java" for n in ADDED):
        raise ValueError("Unexpected runtime source set")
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
    with TemporaryDirectory(prefix=".count-runtime-", dir=target.parent) as d:
        temp = Path(d)
        view, classes, tools = (temp / name for name in ("view", "classes", "tools"))
        for p in (view, classes, tools):
            p.mkdir()
        named = temp / "count_named_at.cfg"
        named.write_bytes(named_at(cfg, paths).encode("ascii"))
        javac = [jdk / "javac", "-J-Xmx240m", "-J-XX:+UseSerialGC", "-J-XX:ActiveProcessorCount=1",
                 "-encoding", "UTF-8", "-proc:none", "-Xlint:all", "-Werror"]
        cp = os.pathsep.join(str(v) for k, v in paths.items() if k not in ("mcp", "tsrg", "old"))
        run_tool = [jdk / "java", "-Xmx192m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
                    "-cp", str(tools) + os.pathsep + cp]

        def run(argv):
            subprocess.run(argv, check=True, cwd=temp, env=env)

        run(javac + ["-cp", cp, "-d", tools, HERE / "tools/CountCompilerView.java"])
        run(run_tool + ["CountCompilerView", named, paths["old"], paths["sdk"], view])
        run(javac + ["-cp", str(view) + os.pathsep + cp, "-d", classes, *sources])
        run(run_tool + ["CountCompilerView", classes / ROOT / "LegacyStackCount.class"])
        for k, path in paths.items():
            check(path, PINS[k])
        payload = pack(classes, check(cfg, AT), paths["base"])
        digest = sha256(payload).hexdigest()
        if digest != EXPECTED:
            raise ValueError("Unexpected runtime SHA-256 " + digest)
        stage = temp / "approved.jar"
        stage.write_bytes(payload)
        os.link(stage, target)
        print(digest, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in (*PINS, "java-home", "output"):
        parser.add_argument("--"+name, required=True, type=Path)
    build(parser.parse_args())
