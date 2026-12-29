"""Component smoke runner for the neoforge-26.1.2-to-neoforge-1.21.1 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE_ID = "neoforge-26.1.2-to-neoforge-1.21.1"
DEFAULT_JDK21 = Path(
    os.getenv("MODPORTER_JAVA_21_HOME")
    or os.getenv("JAVA_HOME_21_X64")
    or r"C:\Program Files\Java\jdk-21"
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java(explicit_home: Path | None, *env_keys: str) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    if explicit_home is not None:
        candidates.append(explicit_home)
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    if DEFAULT_JDK21.is_dir():
        candidates.append(DEFAULT_JDK21)
    for home in candidates:
        bin_java = home.resolve() / "bin" / exe
        if bin_java.is_file():
            return str(bin_java)
    found = shutil.which(exe)
    if found:
        return found
    raise FileNotFoundError(f"Could not locate {exe}")


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg = src_dir / "src/main/java/com/example/smoke2612"
    meta = src_dir / "src/main/resources/META-INF"
    wrapper_dir = src_dir / "gradle/wrapper"
    pkg.mkdir(parents=True, exist_ok=True)
    meta.mkdir(parents=True, exist_ok=True)
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src = repo_root / fname
        if src.is_file():
            shutil.copy2(src, src_dir / fname)
    shutil.copy2(repo_root / "gradle/wrapper/gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n"
        "distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        gradlePluginPortal()\n"
        "        maven { url = 'https://maven.neoforged.net/releases' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smoke2612'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.1.2\n"
        "neo_version=26.1.2.126\n"
        "minecraft_version_range=[26.1.2]\n"
        "neo_version_range=[26.1.2.126,)\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.neoforged.moddev' version '2.0.148'
}

version = '1.0.0'
group = 'com.example.smoke2612'
base.archivesName = 'smoke2612'

java.toolchain.languageVersion = JavaLanguageVersion.of(25)

neoForge {
    version = project.neo_version
}
""",
        encoding="utf-8",
    )
    (meta / "neoforge.mods.toml").write_text(
        """modLoader="javafml"
loaderVersion="[1,)"
license="MIT"

[[mods]]
modId="smoke2612"
version="1.0.0"
displayName="Smoke 2612"

[[dependencies.smoke2612]]
    modId="neoforge"
    type="required"
    versionRange="[26.1.2.126,)"
    ordering="NONE"
    side="BOTH"

[[dependencies.smoke2612]]
    modId="minecraft"
    type="required"
    versionRange="[26.1.2]"
    ordering="NONE"
    side="BOTH"
""",
        encoding="utf-8",
    )
    (src_dir / "src/main/resources/pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke 2612", "min_format": [84, 0], "max_format": [84, 0]}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg / "SmokeMod.java").write_text(
        """package com.example.smoke2612;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.neoforged.fml.common.Mod;

@Mod("smoke2612")
public class SmokeMod {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("smoke2612", "sample");

    public static String readName(CompoundTag tag, String key) {
        return tag.getStringOr(key, "");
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
        p
        for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar"))
        and p.is_file()
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
    import zip_consumer
    distribution = args.distribution.resolve(strict=True)
    cli_root = distribution.parent / "cli"
    cli = str(zip_consumer.launcher(cli_root))

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    producer_sha = _sha256(distribution)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]
    input_dir = args.source.resolve(strict=True) if args.source is not None else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if args.source is None:
        _write_smoke_fixture(input_dir, repo_root)
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    java21 = _resolve_java(None, "MODPORTER_JAVA_21_HOME", "JAVA_HOME")
    jdk21_home = Path(java21).parent.parent
    offline_args = ["--offline"] if os.getenv("MODPORTER_SMOKE_OFFLINE") == "1" else []
    subprocess.run(
        [
            cli, "port",
            "--src",
            str(input_dir),
            "--out",
            str(ported_dir),
            "--from",
            "neoforge@26.1.2",
            "--to",
            "neoforge@1.21.1",
            "--experimental",
            *offline_args,
            "--report",
            str(report_path),
        ],
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk21_home)
    env["PATH"] = f"{jdk21_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    existing_tool_opts = env.get("JAVA_TOOL_OPTIONS", "").strip()
    env["JAVA_TOOL_OPTIONS"] = f"{existing_tool_opts} -Duser.language=en -Duser.country=US".strip()
    subprocess.run(
        [
            java21,
            "-Xmx2g",
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "build",
            "--no-daemon",
            *offline_args,
            "--max-workers=3",
            "--console=plain",
        ],
        cwd=str(ported_dir),
        env=env,
        check=True,
    )
    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError(f"No built production JAR in {ported_dir / 'build' / 'libs'}")
    for b in built_jars:
        if not zipfile.is_zipfile(b):
            raise RuntimeError(f"Invalid JAR: {b}")

    payload = {
        "passed": True,
        "producer": producer_sha,
        "report": report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
