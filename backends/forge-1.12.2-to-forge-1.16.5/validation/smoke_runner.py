"""Component smoke runner for the Forge 1.12.2 -> Forge 1.16.5 backend."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile


EXPECTED_ROUTE = "forge-1.12.2-to-forge-1.16.5"


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as stream:
        while True:
            chunk = stream.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def run_step(command: list[str], *, cwd: Path, env: dict[str, str], log: Path, timeout: int = 1200) -> None:
    with log.open("wb") as output:
        result = subprocess.run(command, cwd=cwd, env=env, stdout=output, stderr=subprocess.STDOUT, timeout=timeout)
    if result.returncode:
        tail = log.read_text(encoding="utf8", errors="replace")[-3000:]
        raise RuntimeError(f"{log.name} exited {result.returncode}\n{tail}")


def java_binary(home: Path | None) -> Path:
    if home is not None:
        exe = home.resolve(strict=True) / "bin" / ("java.exe" if os.name == "nt" else "java")
        return exe.resolve(strict=True)
    return Path("java")


def smoke_source(work: Path, repo: Path) -> Path:
    """Create a redistributable input from the same pinned wrapper as the CLI."""
    source = work / "source"
    java = source / "src/main/java/example"
    assets = source / "src/main/resources"
    wrapper = source / "gradle/wrapper"
    for folder in (java, assets, wrapper):
        folder.mkdir(parents=True)
    shutil.copyfile(repo / "gradle/wrapper/gradle-wrapper.jar", wrapper / "gradle-wrapper.jar")
    for script in ("gradlew", "gradlew.bat"):
        shutil.copyfile(repo / script, source / script)
    (wrapper / "gradle-wrapper.properties").write_text(
        "distributionUrl=https://services.gradle.org/distributions/gradle-4.9-bin.zip\n"
        "distributionSha256Sum=e66e69dce8173dd2004b39ba93586a184628bc6c28461bc771d6835f7f9b0d28\n", encoding="utf8")
    (source / "settings.gradle").write_text("rootProject.name = 'migrationprobe'\n", encoding="utf8")
    (source / "gradle.properties").write_text("minecraft_version=1.12.2\n", encoding="utf8")
    (source / "build.gradle").write_text("""buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net/' }; mavenCentral() }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197' }
}
apply plugin: 'net.minecraftforge.gradle'
version = '1.0'
group = 'example'
archivesBaseName = 'migrationprobe'
sourceCompatibility = targetCompatibility = '1.8'
minecraft { mappings channel: 'stable', version: '39-1.12' }
dependencies { minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860' }
""", encoding="utf8")
    (assets / "mcmod.info").write_text(json.dumps([dict(modid="migrationprobe", name="Migration Probe",
                                                        version="1.0", mcversion="1.12.2",
                                                        description="Forge migration smoke example")]), encoding="utf8")
    (java / "MigrationProbe.java").write_text("""package example;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.Mod;

@Mod(modid = "migrationprobe", name = "Migration Probe", version = "1.0")
public class MigrationProbe {
    public static String namespace(ResourceLocation id) {
        return id.getResourceDomain();
    }
}
""", encoding="utf8")
    return source


def dimension_smoke_source(work: Path, repo: Path) -> Path:
    """Exercise two separately persisted worlds through the legacy provider API."""
    source = smoke_source(work, repo)
    entry = source / "src/main/java/example/MigrationProbe.java"
    header = "public class MigrationProbe {"
    before = entry.read_text(encoding="utf8")
    require(before.count(header) == 1, "Expected the smoke mod entry point")
    entry.write_bytes(before.replace(header, """public class MigrationProbe {
    @Mod.EventHandler public void setup(net.minecraftforge.fml.common.event.FMLPreInitializationEvent event) {
        DimensionProbe.register();
    }
    @Mod.EventHandler public void started(net.minecraftforge.fml.common.event.FMLServerStartedEvent event) {
        DimensionProbe.inspect(net.minecraftforge.fml.common.FMLCommonHandler.instance().getMinecraftServerInstance());
    }
""").encode("utf8"))
    shutil.copyfile(Path(__file__).with_name("DimensionProbe.java"), entry.with_name("DimensionProbe.java"))
    return source


def bootstrap(work: Path, repo: Path, java8: Path, java17: Path, env: dict[str, str]) -> Path:
    """Resolve both named classpaths on a clean release runner. No private SDK or source checkout."""
    sys.path.insert(0, str(repo / "scripts"))
    from prepare_forge1165_sdk import pin_sdk

    def resolve(label: str, java: Path, gradle: str, digest: str, fg: str, forge: str, channel: str, mapping: str):
        project = work / label
        wrapper = project / "gradle/wrapper"
        wrapper.mkdir(parents=True)
        shutil.copyfile(repo / "gradle/wrapper/gradle-wrapper.jar", wrapper / "gradle-wrapper.jar")
        (wrapper / "gradle-wrapper.properties").write_text(
            f"distributionUrl=https://services.gradle.org/distributions/gradle-{gradle}.zip\n"
            f"distributionSha256Sum={digest}\n", encoding="utf8")
        (project / "settings.gradle").write_text("rootProject.name = 'sdk'\n", encoding="utf8")
        script = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net/' }; mavenCentral() }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:@fg@' }
}
apply plugin: 'net.minecraftforge.gradle'
minecraft { mappings channel: '@channel@', version: '@mapping@' }
dependencies { minecraft 'net.minecraftforge:forge:@forge@' }
task writeClasspath {
    doLast {
        def files = configurations.compileClasspath.files.collect { it.absolutePath }
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(files), 'UTF-8')
    }
}
"""
        for name, value in (("fg", fg), ("channel", channel), ("mapping", mapping), ("forge", forge)):
            script = script.replace("@" + name + "@", value)
        (project / "build.gradle").write_text(script, encoding="utf8")
        local = {**env, "JAVA_HOME": str(java.parent.parent), "PATH": str(java.parent) + os.pathsep + env["PATH"]}
        if gradle.startswith("4."):
            # Old Gradle cannot read init scripts or properties targeting Gradle 8.
            local["GRADLE_USER_HOME"] = str(work / "gradle-4")
        run_step([str(java), "-cp", str(wrapper / "gradle-wrapper.jar"),
                  "org.gradle.wrapper.GradleWrapperMain", "writeClasspath", "--no-daemon", "--max-workers=3",
                  "--console=plain", "-Dorg.gradle.jvmargs=-Xmx3g"],
                 cwd=project, env=local, log=work / (label + ".log"))
        files = [Path(item).resolve(strict=True) for item in json.loads((project / "classpath.json").read_bytes())]
        named, = [p for p in files if p.name == f"forge-{forge}_mapped_{channel}_{mapping}.jar"]
        folder = work / "sdk" / label
        folder.mkdir(parents=True)
        def stage(p: Path, i: int):
            copy = folder / f"{i:03d}-{p.name}"
            shutil.copyfile(p, copy)
            require(sha256_file(copy) == sha256_file(p), f"Changed SDK file {p.name}")
            return copy
        libraries = []
        for i, path in enumerate(files, 1):
            if path == named or path.suffix != ".jar":
                continue
            # LWJGL 2 ships an empty ZIP alongside its platform classifiers.
            # Only this exact zero-entry artifact contributes no classpath inputs.
            if (path.name == "lwjgl-platform-2.9.4-nightly-20150209.jar"
                    and sha256_file(path) == "8739c76e681f900923b900c9df0ef75cf421d39cabb54650c4b9ad19b6a76d85"):
                continue
            libraries.append(stage(path, i))
        return stage(named, 0), libraries

    old, old_cp = resolve("from", java8, "4.9-bin",
                          "e66e69dce8173dd2004b39ba93586a184628bc6c28461bc771d6835f7f9b0d28",
                          "3.0.197", "1.12.2-14.23.5.2860", "stable", "39-1.12")
    new, new_cp = resolve("to", java17, "8.4-all",
                          "f2b9ed0faf8472cbe469255ae6c86eddb77076c75191741b4a462f33128dd419",
                          "6.0.54", "1.16.5-36.2.42", "snapshot", "20210309-1.16.5")
    lock = work / "sdk/sdk.json"
    pin_sdk(lock, old, new, old_cp, new_cp)
    return lock


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--source", type=Path, default=None)
    parser.add_argument("--dimension-fixture", action="store_true", help="Build the two-world isolation fixture for the paired runner")
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java8", type=Path, default=None)
    parser.add_argument("--gradle-user-home", type=Path, default=None)
    args = parser.parse_args()

    require(args.route == EXPECTED_ROUTE, f"Unsupported route {args.route!r}; expected {EXPECTED_ROUTE!r}")
    jar = args.jar.resolve(strict=True)
    producer_sha = sha256_file(jar)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    result_path = args.result.resolve()
    require(not result_path.exists(), f"Refusing to overwrite existing smoke result: {result_path}")

    source_raw = args.source or (Path(os.environ["MODPORTER_FORGE1165_SMOKE_SOURCE"]) if os.environ.get("MODPORTER_FORGE1165_SMOKE_SOURCE") else None)
    sdk_raw = args.sdk_lock or (Path(os.environ["MODPORTER_FORGE1165_SMOKE_SDK"]) if os.environ.get("MODPORTER_FORGE1165_SMOKE_SDK") else None)
    java8_raw = args.java8 or (Path(os.environ["MODPORTER_FORGE1165_SMOKE_JAVA8"]) if os.environ.get("MODPORTER_FORGE1165_SMOKE_JAVA8") else None)
    gradle_home_raw = args.gradle_user_home or (Path(os.environ["MODPORTER_FORGE1165_SMOKE_GRADLE_HOME"]) if os.environ.get("MODPORTER_FORGE1165_SMOKE_GRADLE_HOME") else None)

    repo_root = Path(__file__).resolve().parents[3]
    java8_home = java8_raw or os.getenv("MODPORTER_GATE_JAVA_8_HOME") or os.getenv("MODPORTER_JAVA_8_HOME")
    java17_home = os.getenv("MODPORTER_GATE_JAVA_17_HOME") or os.getenv("MODPORTER_JAVA_17_HOME")
    require(java8_home and java17_home, "Provide JDK 8 for the toolchain and JDK 17 for Gradle 8.4")
    java8 = java_binary(Path(java8_home))
    java17 = java_binary(Path(java17_home))
    env = os.environ.copy()
    if gradle_home_raw:
        env["GRADLE_USER_HOME"] = str(gradle_home_raw.resolve())
    require(not (args.dimension_fixture and source_raw), "Choose a source or the built-in dimension fixture")
    make_source = dimension_smoke_source if args.dimension_fixture else smoke_source
    source = source_raw.resolve(strict=True) if source_raw else make_source(work, repo_root)
    sdk_lock = sdk_raw.resolve(strict=True) if sdk_raw else bootstrap(work, repo_root, java8, java17, env)
    scope_script = (repo_root / "scripts/verify_forge1165_rule_scope.py").resolve(strict=True)

    run_step(
        [sys.executable, "-B", str(scope_script), "--repo", str(repo_root), "--jar", str(jar)],
        cwd=work,
        env=os.environ.copy(),
        log=work / "scope-jar.log",
    )

    converted = work / "converted"
    report = work / "rules.json"
    port_cmd = [
        str(java17),
        "-jar", str(jar),
        "port",
        "--offline",
        "--experimental",
        "--from", "forge@1.12.2",
        "--to", "forge@1.16.5",
        "--sdk-lock", str(sdk_lock),
        "--src", str(source),
        "--out", str(converted),
        "--rule-report", str(report),
    ]
    run_step(port_cmd, cwd=work, env=os.environ.copy(), log=work / "port.log")

    report_data = json.loads(report.read_text(encoding="utf-8"))
    require(
        report_data.get("route") == EXPECTED_ROUTE
        and report_data.get("dryRun") is False
        and bool(report_data.get("passes"))
        and all(
            p.get("status") == "ran" and not p.get("errors") and not p.get("skipped") and not p.get("refusals")
            for p in report_data["passes"]
        ),
        "Incomplete Forge 1.12.2 -> 1.16.5 migration in rule report",
    )

    run_step(
        [
            sys.executable, "-B", str(scope_script),
            "--repo", str(repo_root),
            "--jar", str(jar),
            "--upstream", str(source),
            "--converted", str(converted),
        ],
        cwd=work,
        env=os.environ.copy(),
        log=work / "scope-converted.log",
    )

    build_env = {**env, "JAVA_HOME": str(java17.parent.parent), "PATH": str(java17.parent) + os.pathsep + env["PATH"]}
    wrapper = (converted / "gradle/wrapper/gradle-wrapper.jar").resolve(strict=True)
    build_cmd = [str(java17), "-cp", str(wrapper), "org.gradle.wrapper.GradleWrapperMain",
                 "assemble", "--no-daemon", "--max-workers=3", "--console=plain",
                 f"-Dorg.gradle.java.installations.paths={java8.parent.parent},{java17.parent.parent}"]
    if sdk_raw:
        build_cmd.append("--offline")
    run_step(build_cmd, cwd=converted, env=build_env, log=work / "build.log")

    products = [
        p for p in sorted((converted / "build/libs").glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-api.jar"))
    ]
    require(bool(products), "No mod JAR assembled for forge-1.12.2-to-forge-1.16.5")
    for product in products:
        with zipfile.ZipFile(product) as archive:
            require(
                archive.testzip() is None and any(name.endswith(".class") for name in archive.namelist()),
                f"Invalid or empty mod JAR: {product.name}",
            )
    require(sha256_file(jar) == producer_sha, "Producer JAR changed during smoke run")

    payload = {
        "passed": True,
        "producer": producer_sha,
        "report": report.relative_to(work).as_posix(),
        "project": converted.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in products],
    }
    result_path.parent.mkdir(parents=True, exist_ok=True)
    with result_path.open("x", encoding="utf-8", newline="\n") as stream:
        json.dump(payload, stream, indent=2)
        stream.write("\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
