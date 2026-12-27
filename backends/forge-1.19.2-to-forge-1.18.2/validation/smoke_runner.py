"""Component smoke runner for the forge-1.19.2-to-forge-1.18.2 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import tomllib
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE_ID = "forge-1.19.2-to-forge-1.18.2"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java(*env_keys: str) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidate = Path(val).resolve() / "bin" / exe
            if candidate.is_file():
                return str(candidate)
    found = shutil.which(exe)
    if found:
        return found
    raise FileNotFoundError(f"Could not locate {exe}")


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smoke1192"
    res_meta = src_dir / "src" / "main" / "resources" / "META-INF"
    for d in (pkg_dir, res_meta):
        d.mkdir(parents=True, exist_ok=True)

    wrapper_dir = src_dir / "gradle" / "wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src_script = repo_root / fname
        if src_script.is_file():
            shutil.copy2(src_script, src_dir / fname)
    shutil.copy2(repo_root / "gradle" / "wrapper" / "gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n"
        "distributionSha256Sum=a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'MinecraftForge'; url = 'https://maven.minecraftforge.net/' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smoke1192'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.19.2\n"
        "forge_version=43.5.0\n"
        "mapping_channel=official\n"
        "mapping_version=1.19.2\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}

version = '1.0.0'
group = 'com.example.smoke1192'
archivesBaseName = 'smoke1192'

java.toolchain.languageVersion = JavaLanguageVersion.of(17)

minecraft {
    mappings channel: 'official', version: '1.19.2'
}

dependencies {
    minecraft 'net.minecraftforge:forge:1.19.2-43.5.0'
}
""",
        encoding="utf-8",
    )
    (res_meta / "mods.toml").write_text(
        """modLoader="javafml"
loaderVersion="[43,)"
license="MIT"

[[mods]]
modId="smoke1192"
version="1.0.0"
displayName="Smoke 1192"

[[dependencies.smoke1192]]
    modId="forge"
    mandatory=true
    versionRange="[43,)"
    ordering="NONE"
    side="BOTH"

[[dependencies.smoke1192]]
    modId="minecraft"
    mandatory=true
    versionRange="[1.19.2,1.20)"
    ordering="NONE"
    side="BOTH"
""",
        encoding="utf-8",
    )
    (src_dir / "src" / "main" / "resources" / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke 1192", "pack_format": 9, "forge:data_pack_format": 10}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeMod.java").write_text(
        """package com.example.smoke1192;

import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.fml.common.Mod;

@Mod("smoke1192")
public class SmokeMod {
    public static final RandomSource RNG = RandomSource.create(1234L);

    public SmokeMod() {
        MinecraftForge.EVENT_BUS.addListener(this::onJoin);
    }

    public static Component greeting() {
        return Component.literal("hello 1182");
    }

    public static Component emptyText() {
        return Component.empty();
    }

    private void onJoin(EntityJoinLevelEvent event) {
        if (RNG.nextInt(10) < 0 && greeting() != null && emptyText() != null) {
            return;
        }
    }
}
""",
        encoding="utf-8",
    )


def _find_built_jars(project_dir: Path) -> list[Path]:
    libs_dir = project_dir / "build" / "libs"
    if not libs_dir.is_dir():
        return []
    return [
        p for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar")) and p.is_file()
    ]


def _fixture_identity(source: Path) -> tuple[str, str, str, str]:
    # Bind the archive to the original synthetic fixture, never the converted descriptor.
    java, = (source / "src/main/java").rglob("*.java")
    code = java.read_text(encoding="utf-8")
    package, = re.findall(r"(?m)^package ([\w.]+);", code)
    mod_id, = re.findall(r'@Mod\("(\w+)"\)', code)
    metadata = tomllib.loads((source / "src/main/resources/META-INF/mods.toml").read_text(encoding="utf-8"))
    mod, = metadata["mods"]
    if mod["modId"] != mod_id:
        raise RuntimeError("Fixture annotation and loader identity disagree")
    build = (source / "build.gradle").read_text(encoding="utf-8")
    base, = re.findall(r"(?m)^archivesBaseName = '([^']+)'", build)
    version = mod["version"]
    return f"{base}-{version}.jar", package.replace(".", "/") + "/" + java.stem + ".class", mod_id, version


def _verify_payload(archive: zipfile.ZipFile, identity: tuple[str, str, str, str]) -> None:
    name, entry, mod_id, version = identity
    if not archive.filename or Path(archive.filename).name != name:
        raise RuntimeError("Unexpected production archive identity")
    names = archive.namelist()
    stale = {"fabric.mod.json", "quilt.mod.json", "meta-inf/neoforge.mods.toml", "mcmod.info"}
    if len(set(names)) != len(names) or archive.testzip() is not None:
        raise RuntimeError("Duplicate or damaged production archive entry")
    if stale.intersection(n.lower().replace("\\", "/") for n in names):
        raise RuntimeError("Stale loader descriptor in production archive")
    if "META-INF/mods.toml" not in names or entry not in names:
        raise RuntimeError("Missing Forge loader descriptor or fixture entrypoint")
    payload = archive.read(entry)
    required = (entry[:-6].encode(), b"Lnet/minecraftforge/fml/common/Mod;", mod_id.encode())
    if not payload.startswith(b"\xca\xfe\xba\xbe") or any(token not in payload for token in required):
        raise RuntimeError("Fixture entrypoint lacks the expected class or Forge annotation")
    doc = tomllib.loads(archive.read("META-INF/mods.toml").decode("utf-8"))
    mods = doc.get("mods", [])
    if (doc.get("modLoader") != "javafml" or doc.get("loaderVersion") != "[40,)" or len(mods) != 1
            or mods[0].get("modId") != mod_id or mods[0].get("version") != version):
        raise RuntimeError("Wrong Forge loader, mod identity or version")
    dependencies = doc.get("dependencies", {}).get(mod_id, [])
    expected = {"forge": "[40,)", "minecraft": "[1.18.2,1.19)"}
    if (len(dependencies) != len(expected) or any(row.get("mandatory") is not True for row in dependencies)
            or {row.get("modId"): row.get("versionRange") for row in dependencies} != expected):
        raise RuntimeError("Incorrect target dependency descriptors")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    jar_path = args.jar.resolve(strict=True)
    producer_sha = _sha256(jar_path)
    repo_root = Path(__file__).resolve().parents[3]
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)

    cli_java = _resolve_java("MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME", "MODPORTER_JAVA_17_HOME")
    if args.java_17 is not None:
        j17_cand = args.java_17.resolve(strict=True)
        jdk17_java = j17_cand if j17_cand.is_file() else (j17_cand / "bin" / ("java.exe" if os.name == "nt" else "java")).resolve(strict=True)
    else:
        jdk17_java = Path(_resolve_java("MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME", "JAVA_HOME_17_X64", "JAVA_HOME"))
    jdk17_home = jdk17_java.parent.parent

    if args.gradle_home is not None:
        effective_gradle_home = args.gradle_home.resolve()
        effective_gradle_home.mkdir(parents=True, exist_ok=True)
    elif os.environ.get("GRADLE_USER_HOME", "").strip():
        effective_gradle_home = Path(os.environ["GRADLE_USER_HOME"]).resolve()
        effective_gradle_home.mkdir(parents=True, exist_ok=True)
    else:
        effective_gradle_home = (work / "gradle-home").resolve()
        effective_gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FORGE1182_BACKPORT_SDK_LOCK"])
        if os.environ.get("MODPORTER_FORGE1182_BACKPORT_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is not None:
        sdk_lock = sdk_lock_raw.resolve(strict=True)
        sdk_mode = "explicit"
    else:
        prep_script = repo_root / "scripts" / "prepare_forge1182_backport_sdk.py"
        if not prep_script.is_file():
            raise FileNotFoundError(f"Missing SDK bootstrap script: {prep_script}")
        sdk_bootstrap = work / "sdk-bootstrap"
        sdk_lock = work / "sdk" / "sdk-lock.json"
        subprocess.run([
            sys.executable, "-B", str(prep_script),
            "--work", str(sdk_bootstrap),
            "--output", str(sdk_lock),
            "--java-17", str(jdk17_home),
            "--gradle-home", str(effective_gradle_home),
            "--repo", str(repo_root),
        ], check=True)
        sdk_lock = sdk_lock.resolve(strict=True)
        sdk_mode = "bootstrapped"

    input_dir = work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"

    _write_smoke_fixture(input_dir, repo_root)
    identity = _fixture_identity(input_dir)

    subprocess.run([
        cli_java, "-jar", str(jar_path), "port",
        "--src", str(input_dir),
        "--out", str(ported_dir),
        "--from", "forge@1.19.2",
        "--to", "forge@1.18.2",
        "--experimental", "--offline",
        "--sdk-lock", str(sdk_lock),
        "--report", str(report_path),
    ], check=True)
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError("Port report recorded errors or skipped shapes")

    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk17_home)
    env["PATH"] = f"{jdk17_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(effective_gradle_home)

    subprocess.run([
        str(jdk17_java), "-cp", str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
        "org.gradle.wrapper.GradleWrapperMain",
        "build", "--no-daemon", "--max-workers=3", "--console=plain",
    ], cwd=str(ported_dir), env=env, check=True)

    built_jars = _find_built_jars(ported_dir)
    if len(built_jars) != 1:
        raise RuntimeError("Expected exactly one production archive")
    with zipfile.ZipFile(built_jars[0]) as archive:
        _verify_payload(archive, identity)

    result_payload = {
        "passed": True,
        "sdkMode": sdk_mode,
        "sdkLock": _sha256(sdk_lock),
        "producer": producer_sha,
        "targetSha256": _sha256(built_jars[0]),
        "report": report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_payload, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
