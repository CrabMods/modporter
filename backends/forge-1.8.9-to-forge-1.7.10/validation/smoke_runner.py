"""Cold component smoke and public ZIP SDK preparation for forge@1.8.9 -> forge@1.7.10."""
import argparse
import functools
import http.server
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
import legacy_forge_standalone as legacy
from prepare_legacy_sdk import pin_sdk
from standalone_release_inputs import sha256

ROUTE = "forge-1.8.9-to-forge-1.7.10"
SOURCE_FILE = "src/main/java/example/Example.java"

# Forge 1614's dev.json requests these exact coordinates in addition to the shared
# bootstrap inputs. The Scala artifacts use Forge's historical group and bytes.
FORGE_1710 = {
    "com.google.code.findbugs:jsr305:1.3.9": "905721a0eea90a81534abb7ee6ef4ea2e5e645fa1def0a5cd88402df1b46c9ed",
    "com.mojang:authlib:1.5.16": "2c149735a093b6c65a27db760896ad5c5b06e29100bb8969937667784fef4ba0",
    "com.mojang:realms:1.3.5": "a8ced4924d0e285ab287d94889e9920f855b9e13ef42e1c7468377b3c13bdb2b",
    "io.netty:netty-all:4.0.10.Final": "96eaa32232b5a5b0f9afc121a0e1b2416e3dca50657b31e5431c0a04ae650552",
    "java3d:vecmath:1.3.1": "dbaa088690a23a954eff669a99d2452a24dd9f10d866725ff5d29ff4740a897e",
    "net.sf.jopt-simple:jopt-simple:4.5": "64335a48be6b142a7d0c13ec5c82a707857aa58c0234e6eda3eaca0e96eea51b",
    "org.lwjgl.lwjgl:lwjgl:2.9.1": "c118f8d84313980f79e1e7f7ae4b14b10c2f20c77ea4a1c29f6f0b02bc139077",
    "org.lwjgl.lwjgl:lwjgl_util:2.9.1": "32d7e73005a2dc0ccc3c62470c435b351f6501de8e8718e26960534754570a77",
    "org.scala-lang:scala-parser-combinators_2.11:1.0.1": "19495ce701fd9ba3c499c137e3ad5364acee8f87a01ef99e912f995a23fd4cb1",
    "org.scala-lang:scala-swing_2.11:1.0.1": "4a7c757d4d87dd37382bd777ad611b5875748aef148277cf25bb39eebb496d07",
    "org.scala-lang:scala-xml_2.11:1.0.2": "6c3338a4062c13dc2ce61630d9854d361a81656a4050e5080302f500dd4a8832",
    "tv.twitch:twitch:5.16": "f921abc9c792f594f7fc6fc06b4a7ea330b646ea5ed3785e3589f90b16b2aad1",
}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def _java(home, major):
    home = home.resolve(strict=True)
    release = (home / "release").read_text(encoding="utf-8").splitlines()
    version = next(line.split("=", 1)[1].strip('"') for line in release
                   if line.startswith("JAVA_VERSION="))
    require(version.removeprefix("1.").split(".", 1)[0] == major, f"Expected Java {major} at {home}, found {version}")
    return (home / "bin" / ("java.exe" if os.name == "nt" else "java")).resolve(strict=True)


def _clean_legacy_env(base, java8, env):
    removed = {"JAVA_TOOL_OPTIONS", "CLASSPATH", "_JAVA_OPTIONS", "JAVA_OPTS",
               "GRADLE_OPTS", "JDK_JAVA_OPTIONS", "GRADLE_RO_DEP_CACHE"}
    clean = {k: v for k, v in env.items() if k not in removed and not k.startswith(("MODPORTER_", "SHOWCASE_"))}
    clean.update(HOME=str(base), USERPROFILE=str(base), TEMP=str(base), TMP=str(base), TMPDIR=str(base),
                 JAVA_HOME=str(java8.parent.parent))
    return clean


def prepare_target_libraries(work):
    additions = {}
    userdev, = (work / "maven/net/minecraftforge/forge").glob("1.7.10-*/forge-*-userdev.jar")
    with zipfile.ZipFile(userdev) as sdk:
        declared = {entry["name"] for entry in json.loads(sdk.read("dev.json"))["libraries"]}
    require(FORGE_1710.keys() <= declared, "Unexpected Forge 1.7.10 library coordinates")
    for coordinate, digest in FORGE_1710.items():
        group, module, version = coordinate.split(":")
        path = f"{group.replace('.', '/')}/{module}/{version}/{module}-{version}.jar"
        if group == "org.scala-lang":
            base = "https://maven.minecraftforge.net/"
        elif group == "com.google.code.findbugs":
            base = "https://repo.maven.apache.org/maven2/"
        else:
            base = "https://libraries.minecraft.net/"
        target = work / "maven" / path
        cache = work / "raw" / digest
        if not cache.exists():
            with tempfile.TemporaryDirectory(dir=cache.parent) as folder:
                part = Path(folder) / "download"
                subprocess.run(["curl.exe" if os.name == "nt" else "curl", "-fsSL", "--proto", "=https",
                                "--retry", "2", "--max-time", "180", "-o", part, base + path],
                               check=True, timeout=600)
                require(sha256(part) == digest, f"Publisher checksum mismatch for {coordinate}")
                part.replace(cache)
        require(not target.exists() and sha256(cache) == digest, f"Conflicting or damaged input for {coordinate}")
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(cache, target)
        require(sha256(target) == digest and zipfile.is_zipfile(target), f"Bad target library for {coordinate}")
        additions[target.parent.parent] = target
    return additions


def prepare_sdk(work, java8, env):
    """Public SDK recipe invoked by <zip>/sdk/scripts/zip_sdk.py without a source checkout."""
    base = (Path(work) / "legacy").resolve()
    require(not base.exists(), "A clean legacy SDK workspace is required")
    base.mkdir(parents=True)
    java8 = Path(java8).resolve(strict=True)
    require('JAVA_VERSION="1.8.' in (java8.parent.parent / "release").read_text(encoding="utf-8"),
            "Expected Java 8 for ForgeGradle")
    metadata = legacy.prepare(base, base / "raw", include_fixture=False)
    additions = prepare_target_libraries(base)
    clean_env = _clean_legacy_env(base, java8, env)
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=base / "downloads")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            source, _ = legacy.bootstrap(base, clean_env, java8, "1.8.9", server.server_port, metadata)
            target, _ = legacy.bootstrap(base, clean_env, java8, "1.7.10", server.server_port, metadata)
        finally:
            server.shutdown()
            thread.join()
    libs = [base / path for path in metadata["sourceClasspath"]]
    target_libs = [lib for lib in libs if lib.parent.parent not in additions] + list(additions.values())
    lock = base / "sdk.json"
    pin_sdk(lock, source, target, libs, target_libs, route=ROUTE)
    return lock


def fixture(root):
    java_file = root / SOURCE_FILE
    java_file.parent.mkdir(parents=True)
    resources = root / "src/main/resources"
    resources.mkdir()
    (root / "build.gradle").write_text("""buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net/' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-20211118.174922-42' }
}
apply plugin: 'net.minecraftforge.gradle.forge'
version = '1.0'
group = 'example'
minecraft {
    version = '1.8.9-11.15.1.2318-1.8.9'
    mappings = 'stable_22'
    runDir = 'run'
}
""", encoding="utf-8")
    (resources / "mcmod.info").write_text(
        '[{"modid":"example","name":"Example","version":"1.0","mcversion":"1.8.9"}]', encoding="utf-8")
    java_file.write_text("""package example;
import net.minecraft.world.World;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraftforge.fml.common.Mod;

@Mod(modid="example", name="Example", version="1.0", acceptedMinecraftVersions="[1.8.9]")
public class Example {
    public boolean place(World world, int x, int y, int z) {
        BlockPos p = new BlockPos(x, y, z);
        EnumFacing side = EnumFacing.UP;
        IBlockState state = Blocks.wool.getStateFromMeta(5);
        return side.getFrontOffsetY() == 1 && world.isAirBlock(p) && world.setBlockState(p, state, 3);
    }
}
""", encoding="utf-8")


def verify_refusal(work, command, env):
    """Exercise the packaged CLI in place so an untouched source copy cannot mask writes."""
    root = work / "refused"
    fixture(root)
    blocked = root / "src/main/resources/assets/example/blockstates/wool.json"
    blocked.parent.mkdir(parents=True)
    blocked.write_text('{"multipart":[]}', encoding="utf-8")

    def snapshot():
        return {p.relative_to(root): (p.stat().st_mtime_ns, sha256(p) if p.is_file() else None)
                for p in (root, *root.rglob("*"))}

    before = snapshot()
    for mode, options in (("preview", ["--dry-run"]), ("apply", [])):
        report = work / f"refusal-{mode}.json"
        with (work / f"refusal-{mode}.log").open("xb") as log:
            result = subprocess.run([*command, "--src", root, "--out", root, "--rule-report", report, *options],
                                    cwd=work, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=120)
        require(result.returncode > 0 and snapshot() == before, f"{mode} accepted or mutated a blocked project")
        data = json.loads(report.read_bytes())
        require(data["route"] == ROUTE and data["dryRun"] is (mode == "preview"), "Wrong refusal report")
        step, = data["passes"]
        refusal, = step["refusals"]
        require(step["status"] == "ran" and not any(step[k] for k in ("errors", "skipped", "fallbacks"))
                and refusal["ruleId"] == "forge189-forge1710-assets"
                and Path(refusal["file"]) == blocked.relative_to(root)
                and step["rules"] and all(r["registered"] and r["changes"] == r["hiddenChanges"] == 0
                                          and r["fallbacks"] == 0 for r in step["rules"])
                and sum(r["refused"] for r in step["rules"]) == 1, "Unexpected refusal or partial edits")


def smoke(work, cli, sdk_lock, java8, cli_env, build_env, metadata, port):
    original, converted, report = work / "source", work / "converted", work / "rules.json"
    fixture(original)
    command = [cli, "port", "--experimental", "--from", "forge@1.8.9", "--to", "forge@1.7.10"]
    # First invocation runs with a cold MODPORTER_SDK_CACHE to prove public auto-prepare.
    with (work / "port.log").open("xb") as log:
        subprocess.run([*command, "--src", original, "--out", converted, "--rule-report", report],
                       cwd=work, env=cli_env, check=True, stdout=log, stderr=subprocess.STDOUT, timeout=1800)
    require(sdk_lock.is_file(), "Public SDK preparation did not populate the expected route cache")
    prepared = json.loads(sdk_lock.read_bytes())
    source = sdk_lock.parent / prepared["source"]["path"]
    libs = [sdk_lock.parent / entry["path"] for entry in prepared["sourceClasspath"]]
    javac = java8.with_name("javac" + java8.suffix)
    classes = work / "source-classes"
    classes.mkdir()
    legacy.invoke([javac, "-proc:none", "-classpath", os.pathsep.join(map(str, [source, *libs])),
                   "-d", classes, original / SOURCE_FILE], work, build_env, work / "source.log")
    result = json.loads(report.read_bytes())
    require(result["route"] == ROUTE and result["dryRun"] is False and result["passes"] and
            all(p["status"] == "ran" and not any(p[k] for k in ("errors", "refusals", "skipped", "fallbacks"))
                for p in result["passes"]), "Incomplete backport")
    output = (converted / SOURCE_FILE).read_text(encoding="utf-8")
    require(all(token in output for token in ("cpw.mods.fml.common.Mod", "ForgeDirection.UP", "side.offsetY",
            "world.isAirBlock(pX, pY, pZ)", "world.setBlock(pX, pY, pZ, stateBlock, stateMeta, 3)")),
            "Required backport operations missing")
    # Reuse the auto-prepared cache strictly offline without passing any lock path.
    verify_refusal(work, [*command, "--offline"], cli_env)
    prepare_target_libraries(work)
    _, home = legacy.bootstrap(work, build_env, java8, "1.7.10", port, metadata)
    # ForgeGradle 1.2 uses DelayedString download URLs. Only serve the verified publisher bytes.
    repo = (work / "maven").as_uri()
    init = work / "local.init.gradle"
    init.write_text(f"""gradle.beforeProject {{ p ->
    p.buildscript.repositories.maven {{ url p.uri('{repo}') }}
    p.repositories.maven {{ url p.uri('{repo}') }}
    p.afterEvaluate {{
        [downloadClient:'minecraft-1.7.10.jar',downloadServer:'minecraft_server-1.7.10.jar'].each {{ n, f ->
            def url = 'http://127.0.0.1:{port}/' + f
            def task = p.tasks.getByName(n)
            // The getter returns a resolved String, but the setter takes the plugin's DelayedString.
            def delayed = task.class.classLoader.loadClass('net.minecraftforge.gradle.delayed.DelayedString')
            task.setUrl(delayed.getConstructor(org.gradle.api.Project, String).newInstance(p, url))
        }}
    }}
}}
""", encoding="utf-8")
    legacy.gradle(work, "2.14", java8, home, converted, build_env, work / "build.log", "--init-script", init, "build")
    jars = [p for p in (converted / "build/libs").glob("*.jar")
            if not p.name.endswith(("-sources.jar", "-dev.jar", "-api.jar", "-deobf.jar"))]
    require(len(jars) == 1, "Expected one target binary")
    with zipfile.ZipFile(jars[0]) as built:
        require(built.testzip() is None and "example/Example.class" in built.namelist() and
                json.loads(built.read("mcmod.info"))[0]["mcversion"] == "1.7.10", "Wrong target payload")
    return {"report": report.name, "project": converted.name, "sdkLock": sha256(sdk_lock),
            "built": [jars[0].relative_to(work).as_posix()]}


def main():
    import zip_consumer
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    for key in ("work", "distribution", "result"):
        parser.add_argument("--" + key, required=True, type=Path)
    args = parser.parse_args()
    work = args.work.resolve(strict=True)
    distribution = args.distribution.resolve(strict=True)
    require(not args.result.exists() and not (work / "source").exists() and not (work / "converted").exists(),
            "Fresh smoke workspace required")
    digest = sha256(distribution)
    cli = str(zip_consumer.launcher(distribution.parent / "cli"))
    sdk_lock = zip_consumer.prepared_lock(distribution, ROUTE)
    java8 = _java(Path(os.environ.get("MODPORTER_JAVA_8_HOME") or os.environ["MODPORTER_GATE_JAVA_8_HOME"]), "8")
    cli_env = {k: v for k, v in os.environ.items() if k not in {"JAVA_TOOL_OPTIONS", "CLASSPATH", "_JAVA_OPTIONS",
                                                                "JAVA_OPTS", "GRADLE_OPTS", "JDK_JAVA_OPTIONS"}}
    cli_env["MODPORTER_JAVA_8_HOME"] = str(java8.parent.parent)
    build_env = _clean_legacy_env(work, java8, os.environ)
    metadata = legacy.prepare(work, work / "raw", include_fixture=False)
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=work / "downloads")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            receipt = smoke(work, cli, sdk_lock, java8, cli_env, build_env, metadata, server.server_port)
        finally:
            server.shutdown()
            thread.join()
    require(sha256(distribution) == digest, "Producer changed")
    with args.result.open("x", encoding="utf-8") as handle:
        json.dump(dict(receipt, passed=True, producer=digest), handle, indent=2)


if __name__ == "__main__":
    main()
