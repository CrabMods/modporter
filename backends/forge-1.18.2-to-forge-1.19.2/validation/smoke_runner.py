"""Component smoke runner for the forge-1.18.2-to-forge-1.19.2 route."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE_ID = "forge-1.18.2-to-forge-1.19.2"
_REPO_ROOT = Path(__file__).resolve().parents[3]
_SCRIPTS_DIR = str(_REPO_ROOT / "scripts")
if _SCRIPTS_DIR not in sys.path:
    sys.path.insert(0, _SCRIPTS_DIR)

from prepare_forge1192_sdk import (  # noqa: E402
    _load_component_pins,
    bootstrap_sdks,
    merge_java_tool_options,
    resolve_java,
    sha256_file,
    verify_sdk_lock,
)


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smoke1182"
    res_meta = src_dir / "src" / "main" / "resources" / "META-INF"
    pkg_dir.mkdir(parents=True, exist_ok=True)
    res_meta.mkdir(parents=True, exist_ok=True)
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
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )

    (src_dir / "settings.gradle").write_text("rootProject.name = 'smoke1182'\n", encoding="utf-8")
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.18.2\n"
        "forge_version=40.3.0\n"
        "mapping_channel=official\n"
        "mapping_version=1.18.2\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net' }
        mavenCentral()
    }
    dependencies {
        classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+', changing: true
    }
}
apply plugin: 'net.minecraftforge.gradle'

version = '1.0.0'
group = 'com.example.smoke1182'
archivesBaseName = 'smoke1182'

java.toolchain.languageVersion = JavaLanguageVersion.of(17)

minecraft {
    mappings channel: 'official', version: '1.18.2'
}

dependencies {
    minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
}
""",
        encoding="utf-8",
    )
    (res_meta / "mods.toml").write_text(
        """modLoader="javafml"
loaderVersion="[40,)"
license="MIT"

[[mods]]
modId="smoke1182"
version="1.0.0"
displayName="Smoke 1182"

[[dependencies.smoke1182]]
    modId="forge"
    mandatory=true
    versionRange="[40,)"
    ordering="NONE"
    side="BOTH"

[[dependencies.smoke1182]]
    modId="minecraft"
    mandatory=true
    versionRange="[1.18.2,1.19)"
    ordering="NONE"
    side="BOTH"
""",
        encoding="utf-8",
    )
    (src_dir / "src" / "main" / "resources" / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke 1182", "pack_format": 8}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeMod.java").write_text(
        """package com.example.smoke1182;

import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.Material;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

@Mod("smoke1182")
public class SmokeMod {
    public static final DeferredRegister<Block> BLOCKS =
        DeferredRegister.create(ForgeRegistries.BLOCKS, "smoke1182");
    public static final DeferredRegister<Item> ITEMS =
        DeferredRegister.create(ForgeRegistries.ITEMS, "smoke1182");

    public static final RegistryObject<Block> SMOKE_BLOCK = BLOCKS.register(
        "smoke_block",
        () -> new Block(BlockBehaviour.Properties.of(Material.STONE))
    );
    public static final RegistryObject<Item> SMOKE_ITEM = ITEMS.register(
        "smoke_block",
        () -> new BlockItem(SMOKE_BLOCK.get(), new Item.Properties().tab(CreativeModeTab.TAB_BUILDING_BLOCKS))
    );

    public SmokeMod() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        BLOCKS.register(bus);
        ITEMS.register(bus);
        MinecraftForge.EVENT_BUS.addListener(this::onJoin);
    }

    private void onJoin(EntityJoinWorldEvent event) {
        if (!event.getWorld().isClientSide()) {
            new TranslatableComponent("smoke1182.joined");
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
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar"))
        and p.is_file()
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    jar_path = args.jar.resolve(strict=True)
    producer_sha = sha256_file(jar_path)
    repo_root = _REPO_ROOT
    pins = _load_component_pins(repo_root)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)

    jdk17_java = resolve_java(
        args.java_17,
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_17_HOME",
        "JAVA_HOME_17_X64",
        "JAVA_HOME",
        required_major=17,
        repo_root=repo_root,
    )
    cli_java = resolve_java(
        None,
        "MODPORTER_JAVA_21_HOME",
        "MODPORTER_GATE_JAVA_21_HOME",
        "JAVA_HOME_21_X64",
        "JAVA_HOME",
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_17_HOME",
        "JAVA_HOME_17_X64",
        min_major=17,
        repo_root=repo_root,
    )

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_FORGE1192_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FORGE1192_GRADLE_HOME", "").strip()
        else None
    )
    if gradle_home_raw is not None:
        effective_gradle_home = gradle_home_raw.resolve(strict=True)
    elif os.environ.get("GRADLE_USER_HOME", "").strip():
        effective_gradle_home = Path(os.environ["GRADLE_USER_HOME"]).resolve()
        effective_gradle_home.mkdir(parents=True, exist_ok=True)
    else:
        effective_gradle_home = (work / "gradle-home").resolve()
        effective_gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FORGE1192_SDK_LOCK"])
        if os.environ.get("MODPORTER_FORGE1192_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is not None:
        sdk_lock = sdk_lock_raw.resolve(strict=True)
        lock_data = verify_sdk_lock(sdk_lock)
        sdk_mode = "explicit"
    else:
        sdk_lock = bootstrap_sdks(
            work=work / "sdk-bootstrap",
            output_lock=work / "sdk" / "sdk.json",
            repository=repo_root,
            java17=jdk17_java,
            gradle_home=effective_gradle_home,
        )
        lock_data = verify_sdk_lock(sdk_lock)
        sdk_mode = "bootstrapped"

    input_dir = work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    _write_smoke_fixture(input_dir, repo_root)

    port_cmd = [
        str(cli_java),
        "-jar",
        str(jar_path),
        "port",
        "--src",
        str(input_dir),
        "--out",
        str(ported_dir),
        "--from",
        "forge@1.18.2",
        "--to",
        "forge@1.19.2",
        "--experimental",
        "--offline",
        "--sdk-lock",
        str(sdk_lock),
        "--report",
        str(report_path),
    ]
    subprocess.run(port_cmd, check=True)
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    rule_scope_script = repo_root / "scripts" / "verify_forge1192_rule_scope.py"
    if rule_scope_script.is_file():
        subprocess.run(
            [
                sys.executable,
                "-B",
                str(rule_scope_script),
                "--repo",
                str(repo_root),
                "--jar",
                str(jar_path),
                "--upstream",
                str(input_dir),
                "--converted",
                str(ported_dir),
            ],
            check=True,
        )

    wrapper_props = ported_dir / "gradle" / "wrapper" / "gradle-wrapper.properties"
    if not wrapper_props.is_file():
        raise FileNotFoundError(f"Missing generated gradle-wrapper.properties: {wrapper_props}")
    expected_dist_pin = f"distributionSha256Sum={pins['gradleDistributionSha256']}"
    if expected_dist_pin not in wrapper_props.read_text(encoding="utf-8"):
        raise RuntimeError(f"Generated wrapper is missing pinned Gradle checksum: {expected_dist_pin}")

    jdk17_home = jdk17_java.parent.parent
    gradle_env = os.environ.copy()
    gradle_env["JAVA_HOME"] = str(jdk17_home)
    gradle_env["PATH"] = f"{jdk17_home / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
    gradle_env["GRADLE_USER_HOME"] = str(effective_gradle_home)
    gradle_env["JAVA_TOOL_OPTIONS"] = merge_java_tool_options(gradle_env.get("JAVA_TOOL_OPTIONS"))

    gradlew = ported_dir / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if not gradlew.is_file():
        raise FileNotFoundError(f"Missing generated Gradle wrapper: {gradlew}")
    build_cmd = [
        str(jdk17_java),
        "-cp",
        str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
        "org.gradle.wrapper.GradleWrapperMain",
        "build",
        "--no-daemon",
        "--max-workers=3",
        "--console=plain",
    ]
    if gradle_home_raw is not None and sdk_lock_raw is not None:
        build_cmd.append("--offline")
    subprocess.run(build_cmd, cwd=str(ported_dir), env=gradle_env, check=True)

    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError(f"No built production JAR produced in {ported_dir / 'build' / 'libs'}")
    for built in built_jars:
        if not zipfile.is_zipfile(built):
            raise RuntimeError(f"Built artifact is not a valid ZIP archive: {built}")
        with zipfile.ZipFile(built) as archive:
            bad_member = archive.testzip()
            if bad_member is not None:
                raise RuntimeError(f"Corrupt ZIP entry {bad_member} in {built}")
            names = set(archive.namelist())
            if "META-INF/mods.toml" not in names:
                raise RuntimeError(f"Built artifact is missing META-INF/mods.toml: {built}")
            if "com/example/smoke1182/SmokeMod.class" not in names:
                raise RuntimeError(f"Built artifact is missing SmokeMod.class: {built}")

    if sha256_file(jar_path) != producer_sha:
        raise RuntimeError("Producer JAR bytes changed during smoke run")

    result_payload = {
        "passed": True,
        "sdkMode": sdk_mode,
        "sdkLock": sha256_file(sdk_lock),
        "sourceSdk": lock_data["source"]["sha256"],
        "targetSdk": lock_data["target"]["sha256"],
        "producer": producer_sha,
        "report": report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_payload, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
