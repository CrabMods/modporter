"""Component smoke runner for the fabric-1.20.1-to-fabric-1.19.2 route."""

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

ROUTE_ID = "fabric-1.20.1-to-fabric-1.19.2"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric1201"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n"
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
        "rootProject.name = 'smokefabric1201'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.20.1\n"
        "yarn_mappings=1.20.1+build.10\n"
        "loader_version=0.16.10\n"
        "fabric_version=0.92.6+1.20.1\n"
        "maven_group=com.example.smokefabric1201\n"
        "archives_base_name=smokefabric1201\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'fabric-loom' version '1.8.13'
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
java.sourceCompatibility = JavaVersion.VERSION_17
java.targetCompatibility = JavaVersion.VERSION_17
group = project.maven_group
base { archivesName = project.archives_base_name }
version = project.mod_version
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:${project.fabric_version}"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 17
}
""",
        encoding="utf-8",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric1201",
                "version": "1.0.0",
                "environment": "*",
                "entrypoints": {"main": ["com.example.smokefabric1201.SmokeFabric1201Mod"]},
                "depends": {"fabricloader": ">=0.16.10", "minecraft": "~1.20.1", "java": ">=17", "fabric-api": "*"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (res_dir / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke", "pack_format": 15}}, indent=2) + "\n",
        encoding="utf-8",
    )
    loot_dir = res_dir / "data" / "smokefabric1201" / "loot_tables" / "blocks"
    loot_dir.mkdir(parents=True, exist_ok=True)
    (loot_dir / "ping.json").write_text(
        json.dumps({"pools": [{"conditions": [{"condition": "minecraft:any_of", "terms": []}]}]}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric1201Mod.java").write_text(
        """package com.example.smokefabric1201;

import net.fabricmc.api.ModInitializer;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

public class SmokeFabric1201Mod implements ModInitializer {
    public static final Identifier ID = new Identifier("smokefabric1201", "ping");
    public static final SoundEvent PING = SoundEvent.of(ID);
    public static final TagKey<Item> ITEM_TAG = TagKey.of(RegistryKeys.ITEM, ID);

    public BlockPos floorPos(double x, double y, double z) {
        return BlockPos.ofFloored(x, y, z);
    }

    public void notify(ServerCommandSource src) {
        src.sendFeedback(() -> Text.literal(BlockTags.LOGS.id().toString()), false);
    }

    @Override
    public void onInitialize() {
        Registry.register(Registries.SOUND_EVENT, ID, PING);
        if (Registries.ITEM.getIds().isEmpty() || ITEM_TAG == null) {
            throw new IllegalStateException("empty");
        }
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "UnrelatedSymbolsGuard.java").write_text(
        """package com.example.smokefabric1201;

import java.util.Map;

public class UnrelatedSymbolsGuard {
    static class SoundEvent {
        static SoundEvent of(String s) { return new SoundEvent(); }
    }

    // SoundEvent.of("comment") and Registries.ITEM
    public SoundEvent userScoped() {
        return SoundEvent.of("user");
    }

    public String resolveLabel(Map<String, String> labels) {
        return labels.getOrDefault("key", "Registries.ITEM");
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


def _cli_env(base_env: dict[str, str]) -> dict[str, str]:
    env = base_env.copy()
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = _cli_env(base_env)
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    return env


def _verify_guard_preserved(guard_path: Path) -> None:
    text = guard_path.read_text(encoding="utf-8")
    for needle in (
        '// SoundEvent.of("comment") and Registries.ITEM',
        'return SoundEvent.of("user");',
        'labels.getOrDefault("key", "Registries.ITEM")',
    ):
        if needle not in text:
            raise RuntimeError(f"UnrelatedSymbolsGuard was altered or missing {needle!r}:\n{text}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    producer_group = parser.add_mutually_exclusive_group(required=True)
    producer_group.add_argument("--jar", type=Path, default=None)
    producer_group.add_argument("--components-zip", type=Path, default=None)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--java-21", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    if args.components_zip is not None:
        comp_zip = args.components_zip.resolve(strict=True)
        producer_sha = _sha256(comp_zip)
        cli_root = work / "components-cli"
        if cli_root.exists():
            raise FileExistsError(cli_root)
        with zipfile.ZipFile(comp_zip) as zf:
            zf.extractall(cli_root)
        cli_bin = cli_root / ("modporter.cmd" if os.name == "nt" else "modporter")
        if not cli_bin.is_file():
            raise FileNotFoundError(f"Missing CLI launcher inside {comp_zip}: {cli_bin}")
        if os.name != "nt":
            cli_bin.chmod(0o755)
        jar_path = None
    else:
        jar_path = args.jar.resolve(strict=True)
        producer_sha = _sha256(jar_path)
        cli_bin = None
    repo_root = Path(__file__).resolve().parents[3]

    jdk17_home = _resolve_java_home(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME", "JAVA_HOME")
    jdk21_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME", "MODPORTER_JAVA_17_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["GRADLE_USER_HOME"])
        if os.environ.get("GRADLE_USER_HOME", "").strip()
        else work / "gradle-user"
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FABRIC1201_TO_1192_SDK_LOCK"])
        if os.environ.get("MODPORTER_FABRIC1201_TO_1192_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk17_home, gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        src_env = _gradle_env(os.environ, jdk17_home, gradle_home)
        subprocess.run(
            [
                _java_exe(jdk17_home),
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

    cli_env = _cli_env(os.environ)
    cli_env["JAVA_HOME"] = str(jdk21_home)
    cli_env["PATH"] = f"{jdk21_home / 'bin'}{os.pathsep}{cli_env.get('PATH', '')}"
    if cli_bin is not None:
        port_cmd = [
            str(cli_bin), "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@1.20.1", "--to", "fabric@1.19.2",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
        ]
    else:
        port_cmd = [
            _java_exe(jdk21_home), "-jar", str(jar_path), "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@1.20.1", "--to", "fabric@1.19.2",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
        ]
    subprocess.run(port_cmd, env=cli_env, check=True)
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    if not args.source:
        _verify_guard_preserved(
            ported_dir / "src/main/java/com/example/smokefabric1201/UnrelatedSymbolsGuard.java"
        )

    tgt_env = _gradle_env(os.environ, jdk17_home, gradle_home)
    subprocess.run(
        [
            _java_exe(jdk17_home),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "remapJar",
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
                "com/example/smokefabric1201/SmokeFabric1201Mod.class",
                "com/example/smokefabric1201/UnrelatedSymbolsGuard.class",
                "com/example/smokefabric1201/UnrelatedSymbolsGuard$SoundEvent.class",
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
