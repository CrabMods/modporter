"""Self-contained, pinned public SDK bootstrapper for forge-1.16.5-to-fabric-1.16.5.

Resolves named Forge 1.16.5-36.2.42 (MCP snapshot 20210309-1.16.5) and Fabric 1.16.5
(Yarn 1.16.5+build.10, fabric-loader 0.16.10, fabric-api 0.42.0+1.16) SDK JARs and
ordered compile classpaths from official public Mojang, Forge, Fabric, and Gradle URLs.
No non-JAR mapping files are required. Zero dependence on pre-populated machine paths.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE_ID = "forge-1.16.5-to-fabric-1.16.5"
GRADLE_VERSION = "8.10.2"
GRADLE_DIST_URL = "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
GRADLE_DIST_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"

FORGE_GRADLE_VERSION = "6.0.54"
FORGE_VERSION = "1.16.5-36.2.42"
MCP_CHANNEL = "snapshot"
MCP_VERSION = "20210309-1.16.5"

FABRIC_LOOM_VERSION = "1.8.13"
MC_VERSION = "1.16.5"
YARN_VERSION = "1.16.5+build.10"
FABRIC_LOADER_VERSION = "0.16.10"
FABRIC_API_VERSION = "0.42.0+1.16"

PUBLIC_REPOSITORIES = (
    "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip",
    "https://maven.minecraftforge.net/",
    "https://maven.fabricmc.net/",
    "https://plugins.gradle.org/m2/",
    "https://repo.maven.apache.org/maven2/",
    "https://libraries.minecraft.net/",
    "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
)

SOURCE_MARKERS = (
    "net/minecraftforge/fml/common/Mod.class",
    "net/minecraft/client/settings/KeyBinding.class",
    "net/minecraft/world/World.class",
)

TARGET_MARKERS = (
    "net/minecraft/client/option/KeyBinding.class",
    "net/minecraft/world/World.class",
)

TARGET_CLASSPATH_MARKERS = (
    "net/fabricmc/api/ModInitializer.class",
    "net/fabricmc/fabric/api/client/keybinding/v1/KeyBindingHelper.class",
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _has_entries(jar_path: Path, required: tuple[str, ...]) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names = set(zf.namelist())
            return all(entry in names for entry in required)
    except zipfile.BadZipFile:
        return False


def _verify_jdk(home: Path, major: int) -> Path:
    resolved = home.expanduser().resolve(strict=True)
    exe = resolved / "bin" / ("java.exe" if os.name == "nt" else "java")
    release = resolved / "release"
    if not exe.is_file() or not release.is_file():
        raise ValueError(f"Invalid JDK {major} home: {resolved}")
    if not re.search(
        r'^JAVA_VERSION="(?:1\.)?' + str(major) + r'(?:\.|")',
        release.read_text(encoding="utf-8"),
        re.M,
    ):
        raise ValueError(f"Expected JDK {major} at {resolved}")
    return resolved


def _write_wrapper(ws_dir: Path, wrapper_jar: Path, dist_url: str, dist_sha256: str) -> None:
    wrapper_dir = ws_dir / "gradle" / "wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(wrapper_jar, wrapper_dir / "gradle-wrapper.jar")
    escaped_url = dist_url.replace("://", r"\://")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        f"distributionUrl={escaped_url}\n"
        f"distributionSha256Sum={dist_sha256}\n"
        "networkTimeout=60000\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
        newline="\n",
    )


def _stage_classpath(
    files: list[Path],
    named: Path,
    out_dir: Path,
) -> tuple[dict[str, str], list[dict[str, str]]]:
    out_dir.mkdir(parents=True, exist_ok=True)
    sdk_root = out_dir.parent

    def copy_verified(src: Path, index: int) -> dict[str, str]:
        src_sha = _sha256(src)
        dest = out_dir / f"{index:03d}-{src.name}"
        shutil.copyfile(src, dest)
        dst_sha = _sha256(dest)
        if src_sha != dst_sha:
            raise RuntimeError(f"Changed classpath file during staging: {src.name}")
        return {"path": dest.relative_to(sdk_root).as_posix(), "sha256": dst_sha}

    primary = copy_verified(named, 0)
    seen = {named.resolve()}
    cp_entries: list[dict[str, str]] = []
    idx = 1
    for item in files:
        resolved = item.resolve(strict=True)
        if resolved in seen or resolved.suffix != ".jar":
            continue
        seen.add(resolved)
        cp_entries.append(copy_verified(resolved, idx))
        idx += 1
    return primary, cp_entries


def _run_gradle_classpath(
    ws_dir: Path,
    java17_exe: Path,
    env: dict[str, str],
) -> list[Path]:
    subprocess.run(
        [
            str(java17_exe),
            "-cp",
            str(ws_dir / "gradle" / "wrapper" / "gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "writeClasspath",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
            "-Dorg.gradle.jvmargs=-Xmx3g",
        ],
        cwd=str(ws_dir),
        env=env,
        check=True,
        timeout=960,
    )
    raw = json.loads((ws_dir / "classpath.json").read_text(encoding="utf-8"))
    return [Path(p).resolve(strict=True) for p in raw]


def _prepare_forge_source(
    ws_dir: Path,
    wrapper_jar: Path,
    dist_url: str,
    dist_sha256: str,
    java17_exe: Path,
    env: dict[str, str],
    out_dir: Path,
) -> tuple[dict[str, str], list[dict[str, str]]]:
    _write_wrapper(ws_dir, wrapper_jar, dist_url, dist_sha256)
    (ws_dir / "settings.gradle").write_text("rootProject.name = 'sdk-forge-1165'\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        f"""buildscript {{
    repositories {{
        maven {{ url = 'https://maven.minecraftforge.net/' }}
        mavenCentral()
    }}
    dependencies {{ classpath 'net.minecraftforge.gradle:ForgeGradle:{FORGE_GRADLE_VERSION}' }}
}}
apply plugin: 'net.minecraftforge.gradle'

minecraft {{ mappings channel: '{MCP_CHANNEL}', version: '{MCP_VERSION}' }}
dependencies {{ minecraft 'net.minecraftforge:forge:{FORGE_VERSION}' }}

tasks.register('writeClasspath') {{
    doLast {{
        def cp = configurations.compileClasspath.files.collect {{ it.absolutePath }}
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }}
}}
""",
        encoding="utf-8",
        newline="\n",
    )
    files = _run_gradle_classpath(ws_dir, java17_exe, env)
    expected_name = f"forge-{FORGE_VERSION}_mapped_{MCP_CHANNEL}_{MCP_VERSION}.jar"
    named_candidates = [p for p in files if p.name == expected_name]
    if len(named_candidates) != 1:
        raise RuntimeError(f"Expected single Forge 1.16.5 named SDK {expected_name}, found {named_candidates}")
    named = named_candidates[0]
    if not _has_entries(named, SOURCE_MARKERS):
        raise RuntimeError(f"Forge 1.16.5 SDK missing required markers {SOURCE_MARKERS}: {named.name}")
    return _stage_classpath(files, named, out_dir)


def _prepare_fabric_target(
    ws_dir: Path,
    wrapper_jar: Path,
    dist_url: str,
    dist_sha256: str,
    java17_exe: Path,
    env: dict[str, str],
    out_dir: Path,
) -> tuple[dict[str, str], list[dict[str, str]]]:
    _write_wrapper(ws_dir, wrapper_jar, dist_url, dist_sha256)
    (ws_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'sdk-fabric-1165'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "build.gradle").write_text(
        f"""plugins {{
    id 'fabric-loom' version '{FABRIC_LOOM_VERSION}'
}}

repositories {{
    mavenCentral()
    maven {{ name = 'Mojang'; url = 'https://libraries.minecraft.net/' }}
    maven {{ name = 'Fabric'; url = 'https://maven.fabricmc.net/' }}
}}

java {{
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}}

tasks.withType(JavaCompile).configureEach {{
    options.encoding = 'UTF-8'
    options.release = 8
}}

dependencies {{
    minecraft 'com.mojang:minecraft:{MC_VERSION}'
    mappings 'net.fabricmc:yarn:{YARN_VERSION}:v2'
    modImplementation 'net.fabricmc:fabric-loader:{FABRIC_LOADER_VERSION}'
    modImplementation 'net.fabricmc.fabric-api:fabric-api:{FABRIC_API_VERSION}'
}}

tasks.register('writeClasspath') {{
    dependsOn 'compileJava'
    doLast {{
        def cp = configurations.compileClasspath.files.collect {{ it.absolutePath }}
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }}
}}
""",
        encoding="utf-8",
        newline="\n",
    )
    placeholder = ws_dir / "src" / "main" / "java" / "modporter" / "sdk" / "Placeholder.java"
    placeholder.parent.mkdir(parents=True, exist_ok=True)
    placeholder.write_text("package modporter.sdk; class Placeholder {}\n", encoding="utf-8", newline="\n")
    files = _run_gradle_classpath(ws_dir, java17_exe, env)
    named_candidates = [p for p in files if p.suffix == ".jar" and _has_entries(p, TARGET_MARKERS)]
    if len(named_candidates) != 1:
        raise RuntimeError(f"Expected single Fabric 1.16.5 Yarn SDK with {TARGET_MARKERS}, found {named_candidates}")
    named = named_candidates[0]
    for marker in TARGET_CLASSPATH_MARKERS:
        if not any(p.suffix == ".jar" and _has_entries(p, (marker,)) for p in files if p != named):
            raise RuntimeError(f"Fabric 1.16.5 target classpath missing required marker {marker}")
    return _stage_classpath(files, named, out_dir)


def prepare_sdks(
    work: Path,
    repository: Path,
    jdk8_home: Path,
    jdk17_home: Path,
    gradle_home: Path,
) -> Path:
    work = work.resolve()
    repository = repository.resolve(strict=True)
    jdk8 = _verify_jdk(jdk8_home, 8)
    jdk17 = _verify_jdk(jdk17_home, 17)
    gradle = gradle_home.resolve()
    gradle.mkdir(parents=True, exist_ok=True)

    spec = json.loads((repository / "backends" / ROUTE_ID / "component.json").read_bytes())
    target_profile = next(p for p in spec["profiles"] if p["platform"] == "fabric@1.16.5")
    dist_sha = target_profile["gradleDistributionSha256"]
    if target_profile["gradleVersion"] != GRADLE_VERSION or dist_sha != GRADLE_DIST_SHA256:
        raise RuntimeError("Gradle distribution pin mismatch with component.json")

    wrapper_jar = (repository / "gradle" / "wrapper" / "gradle-wrapper.jar").resolve(strict=True)
    java17_exe = jdk17 / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = dict(os.environ, JAVA_HOME=str(jdk17), GRADLE_USER_HOME=str(gradle))
    env["PATH"] = str(jdk17 / "bin") + os.pathsep + env.get("PATH", "")
    env["MODPORTER_JAVA_8_HOME"] = str(jdk8)
    env["MODPORTER_JAVA_17_HOME"] = str(jdk17)

    sdk_dir = work / "sdk"
    source_entry, source_cp = _prepare_forge_source(
        work / "ws-forge-1165", wrapper_jar, GRADLE_DIST_URL, dist_sha, java17_exe, env, sdk_dir / "source"
    )
    target_entry, target_cp = _prepare_fabric_target(
        work / "ws-fabric-1165", wrapper_jar, GRADLE_DIST_URL, dist_sha, java17_exe, env, sdk_dir / "target"
    )
    if source_entry["sha256"] == target_entry["sha256"]:
        raise RuntimeError("Identical source and target SDKs")

    lock_path = sdk_dir / "sdk.json"
    body = {
        "schema": "modporter.sdk-pair.v1",
        "route": ROUTE_ID,
        "source": source_entry,
        "target": target_entry,
        "sourceClasspath": source_cp,
        "targetClasspath": target_cp,
    }
    lock_path.write_text(json.dumps(body, indent=2) + "\n", encoding="utf-8", newline="\n")
    return lock_path


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--jdk-8", type=Path, required=True)
    parser.add_argument("--jdk-17", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, required=True)
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[3]
    lock = prepare_sdks(args.work, repo_root, args.jdk_8, args.jdk_17, args.gradle_home)
    print(json.dumps({"sdkLock": str(lock), "sha256": _sha256(lock)}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
