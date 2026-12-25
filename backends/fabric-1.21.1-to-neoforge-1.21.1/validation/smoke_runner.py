"""Component smoke runner for the fabric-1.21.1-to-neoforge-1.21.1 route."""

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

ROUTE_ID = "fabric-1.21.1-to-neoforge-1.21.1"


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


def _resolve_optional_java_home(explicit_home: Path | None, *env_keys: str) -> Path | None:
    try:
        return _resolve_java_home(explicit_home, *env_keys)
    except FileNotFoundError:
        return None


def _java_exe(home: Path) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    return str(home / "bin" / exe)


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


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        shutil.rmtree(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokef2n"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.7.0-bin.zip\n"
        "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
        newline="\n",
    )
    (src_dir / "settings.gradle").write_text("rootProject.name = 'smokef2n'\n", encoding="utf-8", newline="\n")
    (src_dir / "gradle.properties").write_text(
        "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\n"
        "maven_group=com.example.smokef2n\narchives_base_name=smokef2n\nmod_version=1.0.0\n",
        encoding="utf-8",
        newline="\n",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom-remap' version '1.18.2'
}
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
}
""",
        encoding="utf-8",
        newline="\n",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokef2n",
                "version": "1.0.0",
                "name": "Smoke F2N 1.21.1",
                "license": "MIT",
                "entrypoints": {"main": ["com.example.smokef2n.SmokeF2NMod"]},
                "depends": {"fabricloader": ">=0.18.4", "minecraft": "1.21.1"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
        newline="\n",
    )
    (pkg_dir / "SmokeF2NMod.java").write_text(
        """package com.example.smokef2n;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Identifier;

public class SmokeF2NMod implements ModInitializer {
    public static final Identifier ID = Identifier.of("smokef2n", "ping");

    @Override
    public void onInitialize() {
        boolean loaded = FabricLoader.getInstance().isModLoaded("minecraft");
        if (!loaded || ID.getPath().isEmpty()) {
            throw new IllegalStateException("smoke check failed");
        }
    }
}
""",
        encoding="utf-8",
        newline="\n",
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", default=ROUTE_ID)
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

    repo_root = Path(__file__).resolve().parents[3]
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)

    jdk21_home = _resolve_java_home(
        args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME"
    )
    jdk25_home = _resolve_optional_java_home(
        args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME"
    )

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["GRADLE_USER_HOME"])
        if os.environ.get("GRADLE_USER_HOME", "").strip()
        else work / "gradle-user"
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock
    if sdk_lock_raw is None:
        env_lock = os.environ.get("MODPORTER_F2N_SDK_LOCK", "").strip()
        if env_lock:
            sdk_lock_raw = Path(env_lock)
    if sdk_lock_raw is None:
        # Cold-environment self-bootstrap: prepare pinned public SDKs directly under --work/sdk
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk21_home, gradle_home, jdk25_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    src_dir = args.source.resolve(strict=True) if args.source else work / "source"
    out_dir = work / "converted"
    report = work / "report.md"
    if out_dir.exists():
        shutil.rmtree(out_dir)
    if not args.source:
        _write_smoke_fixture(src_dir, repo_root)

    cli_env = os.environ.copy()
    existing_jto = cli_env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing_jto:
        cli_env["JAVA_TOOL_OPTIONS"] = f"{existing_jto} -Duser.language=en -Duser.country=US".strip()

    subprocess.run(
        [
            _java_exe(jdk21_home),
            "-jar",
            str(jar_path),
            "port",
            "--src",
            str(src_dir),
            "--out",
            str(out_dir),
            "--from",
            "fabric@1.21.1",
            "--to",
            "neoforge@1.21.1",
            "--experimental",
            "--sdk-lock",
            str(sdk_lock),
            "--report",
            str(report),
        ],
        env=cli_env,
        check=True,
    )

    report_text = report.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors or skipped items in {report}")

    toml_path = out_dir / "src/main/resources/META-INF/neoforge.mods.toml"
    if not toml_path.is_file():
        raise RuntimeError(f"Missing generated NeoForge metadata: {toml_path}")

    if not args.source:
        migrated_mod = (out_dir / "src/main/java/com/example/smokef2n/SmokeF2NMod.java").read_text(encoding="utf-8")
        for req in ("@Mod(\"smokef2n\")", "ResourceLocation.fromNamespaceAndPath", "ModList.get().isLoaded"):
            if req not in migrated_mod:
                raise RuntimeError(f"Migrated SmokeF2NMod missing {req!r}:\n{migrated_mod}")
        if "net.fabricmc." in migrated_mod:
            raise RuntimeError(f"Residual net.fabricmc import in SmokeF2NMod:\n{migrated_mod}")

    # Build converted NeoForge 1.21.1 candidate JAR via GradleWrapperMain
    build_env = _gradle_env(os.environ, jdk21_home, gradle_home)
    wrapper_jar = (out_dir / "gradle/wrapper/gradle-wrapper.jar").resolve(strict=True)
    gradle_cmd = [
        _java_exe(jdk21_home),
        "-cp",
        str(wrapper_jar),
        "org.gradle.wrapper.GradleWrapperMain",
        "jar",
        "--no-daemon",
        "--max-workers=3",
        "--console=plain",
        f"-Porg.gradle.java.installations.paths={jdk21_home}",
    ]
    subprocess.run(gradle_cmd, cwd=str(out_dir), env=build_env, check=True)

    built_jars = _find_built_jars(out_dir)
    if not built_jars:
        raise RuntimeError(f"No built production JAR produced in {out_dir / 'build' / 'libs'}")
    for built in built_jars:
        if not zipfile.is_zipfile(built):
            raise RuntimeError(f"Built artifact is not a valid ZIP archive: {built}")
    if not args.source:
        with zipfile.ZipFile(built_jars[0]) as zf:
            names = set(zf.namelist())
            for req_entry in (
                "com/example/smokef2n/SmokeF2NMod.class",
                "META-INF/neoforge.mods.toml",
            ):
                if req_entry not in names:
                    raise RuntimeError(f"Built JAR {built_jars[0]} missing expected entry {req_entry}")

    result_body = {
        "passed": True,
        "sdkLock": _sha256(sdk_lock),
        "producer": producer_sha,
        "report": report.relative_to(work).as_posix(),
        "project": out_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_body, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
