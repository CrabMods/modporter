"""Cold component smoke for a native 1.8.9 input. No release receipt until the target builds."""
import argparse
import functools
import http.server
import json
import os
from pathlib import Path
import sys
import threading
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
import legacy_forge_standalone as legacy
from standalone_release_inputs import sha256
from standalone_release_gate import java, require

ROUTE = "forge-1.8.9-to-forge-1.7.10"
SOURCE_FILE = "src/main/java/example/Example.java"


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


def smoke(work, jar, java8, java17, env, metadata, port):
    source, _ = legacy.bootstrap(work, env, java8, "1.8.9", port, metadata)
    target, home = legacy.bootstrap(work, env, java8, "1.7.10", port, metadata)
    libs = [work / path for path in metadata["sourceClasspath"]]

    def artifact(file):
        return {"path": file.relative_to(work).as_posix(), "sha256": sha256(file)}

    lock = work / "sdk.json"
    lock.write_text(json.dumps({
        "schema": "modporter.sdk-pair.v1", "route": ROUTE,
        "source": artifact(source), "target": artifact(target),
        "sourceClasspath": list(map(artifact, libs)), "targetClasspath": list(map(artifact, libs)),
    }), encoding="utf-8")
    original, converted, report = work / "source", work / "converted", work / "rules.json"
    fixture(original)
    javac = java8.with_name("javac" + java8.suffix)
    classes = work / "source-classes"
    classes.mkdir()
    legacy.invoke([javac, "-proc:none", "-classpath", os.pathsep.join(map(str, [source, *libs])),
                   "-d", classes, original / SOURCE_FILE], work, env, work / "source.log")
    legacy.invoke([java17, "-jar", jar, "port", "--experimental", "--offline",
                   "--from", "forge@1.8.9", "--to", "forge@1.7.10", "--sdk-lock", lock,
                   "--src", original, "--out", converted, "--rule-report", report], work, env, work / "port.log")
    result = json.loads(report.read_bytes())
    require(result["route"] == ROUTE and result["dryRun"] is False and result["passes"] and
            all(p["status"] == "ran" and not any(p[k] for k in ("errors", "refusals", "skipped", "fallbacks"))
                for p in result["passes"]), "Incomplete backport")
    output = (converted / SOURCE_FILE).read_text(encoding="utf-8")
    require(all(token in output for token in ("cpw.mods.fml.common.Mod", "ForgeDirection.UP", "side.offsetY",
            "world.isAirBlock(pX, pY, pZ)", "world.setBlock(pX, pY, pZ, stateBlock, stateMeta, 3)")),
            "Required backport operations missing")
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
            task.url = task.url.class.getConstructor(org.gradle.api.Project, String).newInstance(p, url)
        }}
    }}
}}
""", encoding="utf-8")
    legacy.gradle(work, "2.14", java8, home, converted, env, work / "build.log", "--init-script", init, "build")
    jars = [p for p in (converted / "build/libs").glob("*.jar")
            if not p.name.endswith(("-sources.jar", "-dev.jar", "-api.jar", "-deobf.jar"))]
    require(len(jars) == 1, "Expected one target binary")
    with zipfile.ZipFile(jars[0]) as built:
        require(built.testzip() is None and "example/Example.class" in built.namelist() and
                json.loads(built.read("mcmod.info"))[0]["mcversion"] == "1.7.10", "Wrong target payload")
    return {"report": report.name, "project": converted.name, "sdkLock": sha256(lock),
            "built": [jars[0].relative_to(work).as_posix()]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    for key in ("work", "jar", "result"):
        parser.add_argument("--" + key, required=True, type=Path)
    args = parser.parse_args()
    work, jar = args.work.resolve(strict=True), args.jar.resolve(strict=True)
    require(not args.result.exists() and not (work / "source").exists() and not (work / "converted").exists(),
            "Fresh smoke workspace required")
    digest = sha256(jar)
    java8 = java(Path(os.environ["MODPORTER_GATE_JAVA_8_HOME"]), "8")
    java17 = java(Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]), "17")
    metadata = legacy.prepare(work, work / "raw")
    env = {k: v for k, v in os.environ.items() if k not in {"JAVA_TOOL_OPTIONS", "CLASSPATH", "_JAVA_OPTIONS",
                                                            "JAVA_OPTS", "GRADLE_OPTS", "JDK_JAVA_OPTIONS"}}
    env.update(HOME=str(work), USERPROFILE=str(work), JAVA_HOME=str(java8.parent.parent))
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=work / "downloads")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            receipt = smoke(work, jar, java8, java17, env, metadata, server.server_port)
        finally:
            server.shutdown()
            thread.join()
    require(sha256(jar) == digest, "Producer changed")
    with args.result.open("x", encoding="utf-8") as handle:
        json.dump(dict(receipt, passed=True, producer=digest), handle, indent=2)


if __name__ == "__main__":
    main()
