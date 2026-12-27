"""Component smoke runner for the neoforge-26.2-to-neoforge-26.1.2 reverse route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE_ID = "neoforge-26.2-to-neoforge-26.1.2"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java_home(*env_keys: str) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidate = Path(val).resolve()
            if (candidate / "bin" / exe).is_file():
                return candidate
    raise FileNotFoundError(f"Could not locate JDK home containing bin/{exe} from {env_keys}")


def _java_exe(home: Path) -> str:
    return str(home / "bin" / ("java.exe" if os.name == "nt" else "java"))


def _merge_java_tool_options(existing: str | None) -> str:
    """Append locale defaults while preserving caller-injected JAVA_TOOL_OPTIONS (e.g. -Duser.home=...)."""
    parts = [p for p in (existing or "").strip().split() if p]
    for opt in ("-Duser.language=en", "-Duser.country=US"):
        if opt not in parts:
            parts.append(opt)
    return " ".join(parts)


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg = src_dir / "src/main/java/com/example/smokenf262rev"
    meta = src_dir / "src/main/resources/META-INF"
    pkg.mkdir(parents=True, exist_ok=True)
    meta.mkdir(parents=True, exist_ok=True)
    wrapper_dir = src_dir / "gradle/wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(repo_root / "gradle/wrapper/gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n"
        "distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        maven { url = 'https://maven.neoforged.net/releases' }\n"
        "        gradlePluginPortal()\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smokenf262rev'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.2\n"
        "minecraft_version_range=[26.2]\n"
        "neo_version=26.2.0.95\n"
        "neo_version_range=[26.2.0.95,)\n"
        "mod_id=smokenf262rev\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '2.0.151'
}
version = mod_version
group = 'com.example.smokenf262rev'
java.toolchain.languageVersion = JavaLanguageVersion.of(25)
neoForge {
    version = project.neo_version
    mods {
        "${mod_id}" {
            sourceSet(sourceSets.main)
        }
    }
}
""",
        encoding="utf-8",
    )
    (meta / "neoforge.mods.toml").write_text(
        'license="MIT"\n'
        '[[mods]]\n'
        'modId="smokenf262rev"\n'
        'version="1.0.0"\n'
        'displayName="Smoke NF 26.2 Reverse"\n'
        'description="Smoke fixture for neoforge@26.2 -> neoforge@26.1.2"\n'
        '[[dependencies.smokenf262rev]]\n'
        'modId="neoforge"\n'
        'type="required"\n'
        'versionRange="[26.2.0.95,)"\n'
        'ordering="NONE"\n'
        'side="BOTH"\n'
        '[[dependencies.smokenf262rev]]\n'
        'modId="minecraft"\n'
        'type="required"\n'
        'versionRange="[26.2]"\n'
        'ordering="NONE"\n'
        'side="BOTH"\n',
        encoding="utf-8",
    )
    (src_dir / "src/main/resources/pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "smoke-rev", "min_format": [88, 0], "max_format": [88, 0]}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg / "SmokeRevMod.java").write_text(
        """package com.example.smokenf262rev;
import net.minecraft.advancements.predicates.ItemPredicate;
import net.minecraft.tags.BlockItemTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.neoforged.fml.common.Mod;

@Mod("smokenf262rev")
public class SmokeRevMod {
    public static final String ID = "smokenf262rev";

    public static Object[] probe(ItemPredicate pred) {
        return new Object[] {
            pred,
            EntityTypes.CREEPER,
            BlockEntityTypes.CHEST,
            Slime.class,
            Blocks.WOOL.red(),
            Blocks.COPPER_BLOCK.waxed().exposed(),
            Items.DYE.lightBlue(),
            BlockItemTags.DIAMOND_ORES.block(),
            BlockItemTags.DOORS.item()
        };
    }
}
""",
        encoding="utf-8",
    )


def _find_built_jars(project_dir: Path) -> list[Path]:
    libs_dir = project_dir / "build/libs"
    if not libs_dir.is_dir():
        return []
    return [
        p for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar")) and p.is_file() and p.stat().st_size > 0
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

    _resolve_java_home("MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25 = _resolve_java_home("MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)
    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)

    port_cmd = [
        cli, "port",
        "--src", str(input_dir), "--out", str(ported_dir),
        "--from", "neoforge@26.2", "--to", "neoforge@26.1.2",
        "--experimental", "--report", str(report_path),
    ]

    cli_env = os.environ.copy()
    cli_env["JAVA_TOOL_OPTIONS"] = _merge_java_tool_options(cli_env.get("JAVA_TOOL_OPTIONS"))
    subprocess.run(port_cmd, env=cli_env, check=True)

    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    gradle_env = os.environ.copy()
    gradle_env["JAVA_HOME"] = str(jdk25)
    gradle_env["PATH"] = f"{jdk25 / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
    gradle_env["JAVA_TOOL_OPTIONS"] = _merge_java_tool_options(gradle_env.get("JAVA_TOOL_OPTIONS"))
    subprocess.run(
        [
            _java_exe(jdk25),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "jar",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
            "-Porg.gradle.java.installations.auto-detect=false",
            f"-Porg.gradle.java.installations.paths={jdk25}",
        ],
        cwd=str(ported_dir),
        env=gradle_env,
        check=True,
    )
    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError("No non-empty built JAR produced")
    for b in built_jars:
        if not zipfile.is_zipfile(b):
            raise RuntimeError(f"Invalid JAR: {b}")

    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(
        json.dumps(
            {
                "passed": True,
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
