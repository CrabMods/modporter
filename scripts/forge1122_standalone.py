"""Cold Forge 1.8.9 -> Forge 1.12.2 verification without pre-installed SDKs."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

from prepare_legacy_sdk import pin_sdk
from standalone_release_inputs import (
    BIGTREES_ARCHIVE,
    GRADLE_49_ARCHIVE,
    fetch_archive,
    sha256,
    verify_archive,
)

ROUTE = ("forge@1.8.9", "forge@1.12.2")
TARGET_SDK_REL = (
    "caches/forge_gradle/minecraft_user_repo/net/minecraftforge/forge/"
    "1.12.2-14.23.5.2860_mapped_snapshot_20171003-1.12/"
    "forge-1.12.2-14.23.5.2860_mapped_snapshot_20171003-1.12.jar"
)


def check(value, message):
    if not value:
        raise ValueError(message)


def _extract_zip(source: Path, output: Path) -> None:
    resolved_out = output.resolve()
    with zipfile.ZipFile(source) as archive:
        for member in archive.infolist():
            check((output / member.filename).resolve().is_relative_to(resolved_out),
                  f"Archive path escapes output: {member.filename}")
        archive.extractall(output)


def _invoke(command, cwd: Path, env: dict, output: Path, timeout: int = 900) -> None:
    with output.open("xb") as log:
        subprocess.run([str(part) for part in command], cwd=cwd, env=env,
                       check=True, stdout=log, stderr=subprocess.STDOUT, timeout=timeout)


def _gradle49(work: Path, java8: Path, target_home: Path, project: Path, env: dict, log: Path, *tasks: str) -> None:
    launch = work / "gradle-4.9" / "lib" / "*"
    _invoke([java8, f"-Duser.home={work}", "-Duser.language=en", "-Djava.awt.headless=true",
             "-Dfile.encoding=UTF-8", "-Xmx2048m", "-cp", launch,
             "org.gradle.launcher.GradleMain", "--no-daemon", "--stacktrace", *tasks],
            project, {**env, "JAVA_HOME": str(java8.parent.parent), "GRADLE_USER_HOME": str(target_home)}, log)
    check("BUILD SUCCESSFUL" in log.read_text(encoding="utf-8", errors="replace"),
          f"Gradle 4.9 did not finish cleanly: {log}")


def _bootstrap_1122_sdk(work: Path, env: dict, java8: Path) -> tuple[Path, Path]:
    project = work / "workspace-1.12.2"
    home = work / "gradle-1.12.2"
    (project / "src/main/java").mkdir(parents=True)
    home.mkdir()
    (project / "src/main/java/SdkProbe.java").write_text(
        "public class SdkProbe { net.minecraft.util.math.BlockPos p; }\n",
        encoding="utf-8",
    )
    (project / "build.gradle").write_text(
        """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies {
        classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197'
    }
}
apply plugin: 'net.minecraftforge.gradle'
sourceCompatibility = targetCompatibility = '1.8'
minecraft {
    mappings channel: 'snapshot', version: '20171003-1.12'
}
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
}
""",
        encoding="utf-8",
    )
    _gradle49(work, java8, home, project, env, work / "setup-1.12.2.log", "compileJava")
    sdk_jar = home / TARGET_SDK_REL
    check(sdk_jar.is_file(), f"Expected Forge 1.12.2 mapped SDK JAR at {sdk_jar}")
    return sdk_jar, home


def _find_189_sdk(source_sdk_dir: Path) -> tuple[Path, list[Path]]:
    src_candidates = sorted((source_sdk_dir / "source").glob("*.jar"))
    check(len(src_candidates) == 1, f"Expected unique 1.8.9 SDK JAR in {source_sdk_dir / 'source'}")
    libs = sorted((source_sdk_dir / "source-libs").glob("*.jar"))
    check(libs, f"Expected 1.8.9 source-libs JARs in {source_sdk_dir / 'source-libs'}")
    return src_candidates[0], libs


def isolated_environment(work, env):
    clean_env = {k: v for k, v in env.items()
                 if k not in {"_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JAVA_OPTS", "GRADLE_OPTS",
                              "JDK_JAVA_OPTIONS", "CLASSPATH", "GRADLE_RO_DEP_CACHE"}
                 and not k.startswith(("MODPORTER_", "SHOWCASE_"))}
    clean_env.update(HOME=str(work), USERPROFILE=str(work), TEMP=str(work), TMP=str(work), TMPDIR=str(work))
    return clean_env


def prepare_pair(work, source_sdk_dir, inputs_dir, java8, env):
    work = work.resolve()
    check(not work.exists(), f"A clean 1.12.2 workspace is required: {work}")
    work.mkdir(parents=True)
    clean_env = isolated_environment(work, env)
    check('JAVA_VERSION="1.8.' in (java8.parent.parent / "release").read_text(encoding="utf-8"),
          "Expected Java 8 for ForgeGradle 3")

    inputs_dir = inputs_dir.resolve()
    for name in (GRADLE_49_ARCHIVE,):
        if not (inputs_dir / name).is_file():
            fetch_archive(inputs_dir, name)
        verify_archive(inputs_dir / name, name)

    _extract_zip(inputs_dir / GRADLE_49_ARCHIVE, work)
    target_jar, target_home = _bootstrap_1122_sdk(work, clean_env, java8)
    source_189, libs_189 = _find_189_sdk(source_sdk_dir.resolve(strict=True))

    sdk_dir = work / "sdk"
    (sdk_dir / "source").mkdir(parents=True)
    (sdk_dir / "source-libs").mkdir(parents=True)
    (sdk_dir / "target").mkdir(parents=True)
    staged_source = shutil.copyfile(source_189, sdk_dir / "source" / source_189.name)
    staged_libs = [shutil.copyfile(p, sdk_dir / "source-libs" / p.name) for p in libs_189]
    staged_target = shutil.copyfile(target_jar, sdk_dir / "target" / "forge-1.12.2-14.23.5.2860-named.jar")
    sdk = sdk_dir / "sdk.json"
    pin_sdk(sdk, staged_source, staged_target, staged_libs, [], route="forge-1.8.9-to-forge-1.12.2")

    return sdk


def run_forge1122(work: Path, source_sdk_dir: Path, inputs_dir: Path, jar: Path, java8: Path, java17: Path, env: dict):
    sdk = prepare_pair(work, source_sdk_dir, inputs_dir, java8, env)
    work = work.resolve()
    inputs_dir = inputs_dir.resolve()
    target_home = work / "gradle-1.12.2"
    clean_env = isolated_environment(work, env)
    if not (inputs_dir / BIGTREES_ARCHIVE).is_file():
        fetch_archive(inputs_dir, BIGTREES_ARCHIVE)
    verify_archive(inputs_dir, BIGTREES_ARCHIVE)

    fixture_zip = inputs_dir / BIGTREES_ARCHIVE
    _extract_zip(fixture_zip, work / "upstream")
    original, = (work / "upstream").iterdir()
    check((original / "build.gradle").is_file(), "Empty 1.8.9 source fixture")

    candidate = work / "converted"
    report = work / "rules.json"
    digest = sha256(jar)
    import zip_consumer
    sdk = zip_consumer.prepared_lock(jar, "forge-1.8.9-to-forge-1.12.2")
    _invoke([zip_consumer.launcher(jar.parent / "cli"), "port", "--experimental",
             "--from", ROUTE[0], "--to", ROUTE[1], "--src", original, "--out", candidate,
             "--rule-report", report], work, {**env, **clean_env,
             "MODPORTER_JAVA_8_HOME": str(java8.parent.parent),
             "JAVA_HOME": str(java17.parent.parent)}, work / "port.log")
    prepared = json.loads(sdk.read_bytes())
    results = json.loads(report.read_bytes())
    check(results["route"] == "forge-1.8.9-to-forge-1.12.2" and not results["dryRun"] and results["passes"]
          and all(p["status"] == "ran" and not p["errors"] and not p["skipped"] and not p["refusals"]
                  for p in results["passes"]),
          "Incomplete Forge 1.8.9 -> 1.12.2 migration")

    _gradle49(work, java8, target_home, candidate, clean_env, work / "build.log", "build")
    products = [p for p in (candidate / "build/libs").glob("*.jar")
                if not p.name.endswith(("-dev.jar", "-deobf.jar", "-sources.jar", "-api.jar"))]
    check(len(products) == 1 and sha256(jar) == digest, "Missing unique reobfuscated product or changed producer")
    with zipfile.ZipFile(products[0]) as product:
        check(product.testzip() is None and any(n.endswith(".class") for n in product.namelist()), "Empty product")

    return {
        "from": ROUTE[0],
        "to": ROUTE[1],
        "producer": digest,
        "sdkLock": sha256(sdk),
        "sourceSDK": prepared["source"]["sha256"],
        "targetSDK": prepared["target"]["sha256"],
        "fixtureSha256": sha256(fixture_zip),
        "reportSha256": sha256(report),
        "built": [{"name": p.name, "sha256": sha256(p)} for p in products],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar", "java8", "java17", "source-sdk-dir", "inputs-dir", "work", "receipt"):
        parser.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    check(not args.receipt.exists(), "Existing receipt")
    result = run_forge1122(args.work, args.source_sdk_dir, args.inputs_dir,
                           args.jar.resolve(strict=True), args.java8.resolve(strict=True),
                           args.java17.resolve(strict=True), os.environ)
    with args.receipt.open("x", encoding="utf-8") as stream:
        json.dump(result, stream, indent=2)
