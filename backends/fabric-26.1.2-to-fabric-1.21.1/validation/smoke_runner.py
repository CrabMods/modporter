"""Component smoke runner for the fabric-26.1.2-to-fabric-1.21.1 route."""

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

ROUTE_ID = "fabric-26.1.2-to-fabric-1.21.1"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric2612"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n"
        "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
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
        "rootProject.name = 'smokefabric2612'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.1.2\n"
        "loader_version=0.19.5\n"
        "fabric_version=0.155.5+26.1.2\n"
        "maven_group=com.example.smokefabric2612\n"
        "archives_base_name=smokefabric2612\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.17.21'
}
repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
    withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository).configureEach { repo ->
        if (repo.url?.host == 'maven.fabricmc.net') {
            repo.content {
                includeGroupByRegex 'net\\\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }
        }
    }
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
                "id": "smokefabric2612",
                "version": "1.0.0",
                "environment": "*",
                "entrypoints": {"main": ["com.example.smokefabric2612.SmokeFabric2612Mod"]},
                "depends": {"fabricloader": ">=0.19.5", "minecraft": "~26.1.2", "java": ">=25", "fabric-api": "*"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (res_dir / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke", "min_format": [84, 0], "max_format": [101, 1]}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (res_dir / "assets" / "smokefabric2612").mkdir(parents=True, exist_ok=True)
    (res_dir / "data" / "smokefabric2612").mkdir(parents=True, exist_ok=True)
    (pkg_dir / "SmokeFabric2612Mod.java").write_text(
        """package com.example.smokefabric2612;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;
public class SmokeFabric2612Mod implements ModInitializer {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("smokefabric2612", "ping");
    @Override public void onInitialize() {
        if (ID.getPath().isEmpty()) throw new IllegalStateException("empty");
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "UnrelatedSymbolsGuard.java").write_text(
        """package com.example.smokefabric2612;

import java.util.Map;
import java.util.Stack;
import net.minecraft.resources.Identifier;

public class UnrelatedSymbolsGuard {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("smokefabric2612", "guard");

    // GuiGraphicsExtractor getString()
    public String level() {
        return "level(";
    }

    public String resolveLabel(Map<String, String> labels) {
        return labels.getOrDefault("key", "GuiGraphicsExtractor");
    }

    public void pushPop(Stack<String> s) {
        s.push("a");
        s.pop();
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


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _verify_guard_preserved(guard_path: Path) -> None:
    text = guard_path.read_text(encoding="utf-8")
    for needle in (
        "import net.minecraft.util.Identifier;",
        'Identifier.of("smokefabric2612", "guard")',
        "// GuiGraphicsExtractor getString()",
        "public String level()",
        'return "level(";',
        'labels.getOrDefault("key", "GuiGraphicsExtractor")',
        's.push("a");',
        "s.pop();",
    ):
        if needle not in text:
            raise RuntimeError(f"UnrelatedSymbolsGuard was altered or missing {needle!r}:\n{text}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-21", type=Path, default=None)
    parser.add_argument("--java-25", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")
    jar_path = args.jar.resolve(strict=True)
    producer_sha = _sha256(jar_path)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    cli_java_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["GRADLE_USER_HOME"])
        if os.environ.get("GRADLE_USER_HOME", "").strip()
        else work / "gradle-user"
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FABRIC2612_BACKPORT_SDK_LOCK"])
        if os.environ.get("MODPORTER_FABRIC2612_BACKPORT_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk25_home, gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        src_env = _gradle_env(os.environ, jdk25_home, gradle_home)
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
            env=src_env,
            check=True,
        )

    subprocess.run(
        [
            _java_exe(cli_java_home), "-jar", str(jar_path), "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@26.1.2", "--to", "fabric@1.21.1",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
        ],
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    if not args.source:
        _verify_guard_preserved(
            ported_dir / "src/main/java/com/example/smokefabric2612/UnrelatedSymbolsGuard.java"
        )

    tgt_env = _gradle_env(os.environ, jdk25_home, gradle_home)
    subprocess.run(
        [
            _java_exe(jdk25_home),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "build",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
        ],
        cwd=str(ported_dir),
        env=tgt_env,
        check=True,
    )
    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError("No built JAR produced")
    for b in built_jars:
        if not zipfile.is_zipfile(b):
            raise RuntimeError(f"Invalid JAR: {b}")
    if not args.source:
        with zipfile.ZipFile(built_jars[0]) as zf:
            names = set(zf.namelist())
            for req in (
                "com/example/smokefabric2612/SmokeFabric2612Mod.class",
                "com/example/smokefabric2612/UnrelatedSymbolsGuard.class",
            ):
                if req not in names:
                    raise RuntimeError(f"Built JAR {built_jars[0]} missing expected class {req}")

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
