"""Component smoke runner for the fabric-26.2-to-fabric-26.1.2 route."""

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

ROUTE_ID = "fabric-26.2-to-fabric-26.1.2"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java_home(explicit_home: Path | None, *env_keys: str) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    if explicit_home is not None:
        candidates.append(explicit_home)
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    for home in candidates:
        resolved = home.resolve()
        if (resolved / "bin" / exe).is_file():
            return resolved
    raise FileNotFoundError(f"Could not locate JDK home containing bin/{exe} from {env_keys}")


def _java_exe(home: Path) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    return str(home / "bin" / exe)


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric262"
    res_dir = src_dir / "src" / "main" / "resources"
    pkg_dir.mkdir(parents=True, exist_ok=True)
    res_dir.mkdir(parents=True, exist_ok=True)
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.4-bin.zip\n"
        "distributionSha256Sum=b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "        maven {\n"
        "            name = 'Fabric'\n"
        "            url = 'https://maven.fabricmc.net/'\n"
        "            content {\n"
        "                includeGroupByRegex 'net\\\\.fabricmc.*'\n"
        "                includeGroup 'fabric-loom'\n"
        "                includeGroup 'io.github.llamalad7'\n"
        "                includeGroup 'org.spongepowered'\n"
        "                includeGroup 'org.cadixdev'\n"
        "                includeGroup 'net.minecrell'\n"
        "            }\n"
        "        }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smokefabric262'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.2\n"
        "loader_version=0.20.1\n"
        "fabric_version=0.161.2+26.2\n"
        "maven_group=com.example.smokefabric262\n"
        "archives_base_name=smokefabric262\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.20.2'
}
repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
}
java.sourceCompatibility = JavaVersion.VERSION_25
java.targetCompatibility = JavaVersion.VERSION_25
group = project.maven_group
base { archivesName = project.archives_base_name }
version = project.mod_version
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    implementation "net.fabricmc:fabric-loader:${project.loader_version}"
    implementation "net.fabricmc.fabric-api:fabric-api:${project.fabric_version}"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 25
}
""",
        encoding="utf-8",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric262",
                "version": "1.0.0",
                "environment": "*",
                "entrypoints": {"main": ["com.example.smokefabric262.SmokeFabric262Mod"]},
                "depends": {"fabricloader": ">=0.20.1", "minecraft": "~26.2", "java": ">=25", "fabric-api": "*"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric262Mod.java").write_text(
        """package com.example.smokefabric262;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockItemTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
public class SmokeFabric262Mod implements ModInitializer {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("smokefabric262", "ping");
    @Override public void onInitialize() {
        if (ID.getPath().isEmpty() || EntityTypes.PIG == null || Blocks.WOOL.red() == null
                || BlockItemTags.OAK_LOGS.block() == null || BlockTags.CONCRETE_POWDERS == null) {
            throw new IllegalStateException("empty");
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
        p
        for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-api.jar"))
        and p.is_file()
    ]


def _cli_env(base_env: dict[str, str], jdk_home: Path, jdk25_home: Path | None = None) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    if jdk25_home is not None:
        env["MODPORTER_JAVA_25_HOME"] = str(jdk25_home)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = _cli_env(base_env, jdk_home)
    env["GRADLE_USER_HOME"] = str(gradle_home)
    return env


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--java-21", type=Path, default=None)
    parser.add_argument("--java-25", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)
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

    cli_java_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home = (
        args.gradle_home
        or (Path(os.environ["GRADLE_USER_HOME"]) if os.environ.get("GRADLE_USER_HOME", "").strip() else work / "gradle-user")
    ).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock = zip_consumer.prepared_lock(distribution, args.route)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        subprocess.run(
            [
                _java_exe(jdk25_home),
                "-cp",
                str(input_dir / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "compileJava",
                "--no-daemon",
                "--max-workers=3",
                "--console=plain",
            ],
            cwd=str(input_dir),
            env=_gradle_env(os.environ, jdk25_home, gradle_home),
            check=True,
        )

    subprocess.run(
        [
            cli, "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@26.2", "--to", "fabric@26.1.2",
            "--experimental", "--report", str(report_path),
        ],
        env=_cli_env(os.environ, cli_java_home, jdk25_home),
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")
    if not sdk_lock.is_file():
        raise RuntimeError(f"Expected public CLI auto-prepare to populate {sdk_lock}")

    subprocess.run(
        [
            _java_exe(jdk25_home),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "jar",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
        ],
        cwd=str(ported_dir),
        env=_gradle_env(os.environ, jdk25_home, gradle_home),
        check=True,
    )
    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError("No built JAR produced")
    for b in built_jars:
        if b.stat().st_size <= 0 or not zipfile.is_zipfile(b):
            raise RuntimeError(f"Invalid or empty JAR: {b}")
    if not args.source:
        with zipfile.ZipFile(built_jars[0]) as zf:
            if "com/example/smokefabric262/SmokeFabric262Mod.class" not in zf.namelist():
                raise RuntimeError(f"Built JAR {built_jars[0]} missing SmokeFabric262Mod.class")

    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(
        json.dumps(
            {
                "passed": True,
                "sdkLock": _sha256(sdk_lock),
                "producer": producer_sha,
                "report": report_path.relative_to(work).as_posix(),
                "project": ported_dir.relative_to(work).as_posix(),
                "built": [p.relative_to(work).as_posix() for p in built_jars],
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
