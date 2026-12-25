"""Component smoke runner for the fabric-1.21.1-to-neoforge-1.21.1 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

ROUTE_ID = "fabric-1.21.1-to-neoforge-1.21.1"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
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
        "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text("rootProject.name = 'smokef2n'\n", encoding="utf-8")
    (src_dir / "gradle.properties").write_text(
        "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\n"
        "maven_group=com.example.smokef2n\narchives_base_name=smokef2n\nmod_version=1.0.0\n",
        encoding="utf-8",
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
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", default=ROUTE_ID)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    args = parser.parse_args(argv)

    repo_root = Path(__file__).resolve().parents[3]
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    src_dir = work / "source"
    out_dir = work / "converted"
    report = work / "report.json"
    if src_dir.exists():
        shutil.rmtree(src_dir)
    if out_dir.exists():
        shutil.rmtree(out_dir)
    _write_smoke_fixture(src_dir, repo_root)

    sdk_lock = args.sdk_lock
    if sdk_lock is None:
        env_lock = os.environ.get("MODPORTER_F2N_SDK_LOCK")
        if env_lock:
            sdk_lock = Path(env_lock)
    if sdk_lock is None or not sdk_lock.is_file():
        raise FileNotFoundError("Pass --sdk-lock or set MODPORTER_F2N_SDK_LOCK for smoke verification")

    java_home = Path(os.environ.get("MODPORTER_JAVA_21_HOME") or os.environ["JAVA_HOME"])
    java_exe = str(java_home / "bin" / ("java.exe" if os.name == "nt" else "java"))

    subprocess.run(
        [
            java_exe,
            "-jar",
            str(args.jar.resolve()),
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
            str(sdk_lock.resolve()),
            "--report",
            str(report),
        ],
        check=True,
    )

    result_body = {
        "passed": report.is_file() and (out_dir / "src/main/resources/META-INF/neoforge.mods.toml").is_file(),
        "producer": _sha256(args.jar),
        "report": report.relative_to(work).as_posix(),
        "project": out_dir.relative_to(work).as_posix(),
        "built": [],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_body, indent=2) + "\n", encoding="utf-8")
    return 0 if result_body["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
