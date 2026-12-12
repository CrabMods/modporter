"""Build the isolated observer for a named Forge 40.3.0 / official 1.18.2 userdev runtime."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROUTE = Path("backends/forge-1.16.5-to-forge-1.18.2/src/test/resources/routes/placement1182")
SOURCE = Path(__file__).resolve().parents[1] / ROUTE
PACKAGE = "com/modporter/validation/forge1182/"


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def inputs(home, lock):
    exe = ".exe" if os.name == "nt" else ""
    java = (home / "bin" / ("java" + exe)).resolve(strict=True)
    compiler = (home / "bin" / ("javac" + exe)).resolve(strict=True)
    modules = (home / "lib/modules").resolve(strict=True)
    pin = json.loads(lock.read_text(encoding="utf-8"))
    require(pin.get("schema") == "modporter.forge1182-named-probe.v1", "Incorrect build lock")
    require({"java": sha(java), "javac": sha(compiler), "modules": sha(modules)} == pin["jdk"],
            "JDK changed")
    cp = []
    for entry in pin["classpath"]:
        path = (lock.parent / entry["path"]).resolve(strict=True)
        require(path.suffix == ".jar" and path.is_file() and os.pathsep not in str(path)
                and path not in cp and sha(path) == entry["sha256"], "Unverified or repeated library")
        cp.append(path)
    require(cp and cp[0].name == "forge-1.18.2-40.3.0_mapped_official_1.18.2.jar",
            "Expected the official named 1.18.2 Forge SDK first")
    with zipfile.ZipFile(cp[0]) as sdk:
        for role in ("net/minecraft/client/multiplayer/MultiPlayerGameMode",
                     "net/minecraft/server/level/ServerPlayerGameMode"):
            require(b"useItemOn" in sdk.read(role + ".class"), "Missing named interaction owner")
    return compiler, cp, [lock, java, compiler, modules, *cp]


def package(args):
    target = args.output
    receipt = target.with_suffix(".inputs.json")
    require(target.suffix == ".jar" and not target.exists() and not receipt.exists(),
            "Expected a new observer JAR and receipt")
    compiler, cp, fixed = inputs(args.java_home, args.lock)
    java = [SOURCE / name for name in ("Placement1182.java", "ClientPlacement1182.java")]
    metadata = {"META-INF/mods.toml": SOURCE / "mods.toml", "pack.mcmeta": SOURCE / "pack.mcmeta"}
    fixed += [Path(__file__), *java, *metadata.values()]
    before = [sha(p) for p in fixed]
    with tempfile.TemporaryDirectory(dir=target.parent, prefix="placement1182-") as folder:
        classes = Path(folder) / "classes"
        classes.mkdir()
        command = [str(compiler), "-J-Xmx175m", "-J-XX:ActiveProcessorCount=1", "-J-XX:+UseSerialGC",
                   "-J-Djava.io.tmpdir=" + folder, "-proc:none", "--release", "17", "-Xlint:all",
                   "-Werror", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, cp)),
                   "-d", str(classes), *map(str, java)]
        subprocess.run(command, check=True)
        payload = {p.relative_to(classes).as_posix(): p for p in classes.rglob("*.class")}
        require(set(payload) == {PACKAGE + k + ".class" for k in
                ("Placement1182", "Placement1182$Trial", "ClientPlacement1182", "ClientPlacement1182$Step")},
                "Unexpected compiler output")
        payload.update(metadata)
        require(before == [sha(p) for p in fixed], "Inputs changed while building")
        with zipfile.ZipFile(target, "x") as jar:
            for name, path in sorted(payload.items()):
                jar.writestr(zipfile.ZipInfo(name), path.read_bytes())
        with zipfile.ZipFile(target) as jar:
            require(all(jar.read(k) == p.read_bytes() for k, p in payload.items()), "Bad JAR readback")
        proof = dict(scope="named-userdev-only", inputs=before, source=[p.name for p in java],
                     command=command, entries={k: sha(p) for k, p in payload.items()}, observerSHA256=sha(target))
        with receipt.open("x", encoding="utf-8") as stream:
            json.dump(proof, stream, sort_keys=True, indent=2)
            stream.write("\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("java-home", "lock", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    package(parser.parse_args())
