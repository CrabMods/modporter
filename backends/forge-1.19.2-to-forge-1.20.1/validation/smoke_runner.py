"""Component smoke runner for the forge-1.19.2-to-forge-1.20.1 route."""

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

ROUTE_ID = "forge-1.19.2-to-forge-1.20.1"
DEFAULT_JDK17 = Path(
    os.getenv("MODPORTER_JAVA_17_HOME")
    or os.getenv("JAVA_HOME_17_X64")
    or r"C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot"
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
    if DEFAULT_JDK17.is_dir():
        candidates.append(DEFAULT_JDK17)
    for home in candidates:
        bin_java = home.resolve() / "bin" / exe
        if bin_java.is_file():
            return str(bin_java)
    found = shutil.which(exe)
    if found:
        return found
    raise FileNotFoundError(f"Could not locate {exe} from explicit path or env keys {env_keys}")


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smoke1192"
    res_meta = src_dir / "src" / "main" / "resources" / "META-INF"
    blockstates_dir = src_dir / "src" / "main" / "resources" / "assets" / "smoke1192" / "blockstates"
    models_block_dir = src_dir / "src" / "main" / "resources" / "assets" / "smoke1192" / "models" / "block"
    models_item_dir = src_dir / "src" / "main" / "resources" / "assets" / "smoke1192" / "models" / "item"
    textures_dir = src_dir / "src" / "main" / "resources" / "assets" / "smoke1192" / "textures" / "block"
    pkg_dir.mkdir(parents=True, exist_ok=True)
    res_meta.mkdir(parents=True, exist_ok=True)
    blockstates_dir.mkdir(parents=True, exist_ok=True)
    models_block_dir.mkdir(parents=True, exist_ok=True)
    models_item_dir.mkdir(parents=True, exist_ok=True)
    textures_dir.mkdir(parents=True, exist_ok=True)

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

    (src_dir / "settings.gradle").write_text("rootProject.name = 'smoke1192'\n", encoding="utf-8")
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.19.2\n"
        "forge_version=43.5.0\n"
        "mapping_channel=official\n"
        "mapping_version=1.19.2\n",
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
    (blockstates_dir / "smoke_block.json").write_text(
        json.dumps({"variants": {"": {"model": "smoke1192:block/smoke_block"}}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (models_block_dir / "smoke_block.json").write_text(
        json.dumps({"parent": "minecraft:block/stone"}, indent=2) + "\n",
        encoding="utf-8",
    )
    (models_item_dir / "smoke_block.json").write_text(
        json.dumps({"parent": "smoke1192:block/smoke_block"}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeMod.java").write_text(
        """package com.example.smoke1192;

import com.mojang.math.Vector3f;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.Material;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

@Mod("smoke1192")
public class SmokeMod {
    public static final DeferredRegister<Block> BLOCKS =
        DeferredRegister.create(ForgeRegistries.BLOCKS, "smoke1192");
    public static final DeferredRegister<Item> ITEMS =
        DeferredRegister.create(ForgeRegistries.ITEMS, "smoke1192");
    public static final DeferredRegister<SoundEvent> SOUNDS =
        DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, "smoke1192");

    public static final RegistryObject<Block> SMOKE_BLOCK = BLOCKS.register(
        "smoke_block",
        () -> new Block(BlockBehaviour.Properties.of(Material.STONE))
    );
    public static final RegistryObject<Item> SMOKE_ITEM = ITEMS.register(
        "smoke_block",
        () -> new BlockItem(SMOKE_BLOCK.get(), new Item.Properties().tab(CreativeModeTab.TAB_BUILDING_BLOCKS))
    );
    public static final RegistryObject<SoundEvent> SMOKE_SOUND = SOUNDS.register(
        "smoke_ping",
        () -> new SoundEvent(new ResourceLocation("smoke1192", "smoke_ping"))
    );

    public SmokeMod() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        BLOCKS.register(bus);
        ITEMS.register(bus);
        SOUNDS.register(bus);
        MinecraftForge.EVENT_BUS.addListener(this::onJoin);
    }

    private void onJoin(EntityJoinLevelEvent event) {
        Entity entity = event.getEntity();
        if (!entity.level.isClientSide()) {
            new Vector3f(0.0f, 1.0f, 0.0f);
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
    producer_sha = _sha256(jar_path)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FORGE1201_SDK_LOCK"])
        if os.environ.get("MODPORTER_FORGE1201_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        # The hosted release gate gives each runner a fresh workspace and toolchains.
        sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
        from prepare_forge1201_sdk import prepare_sdks
        java = _resolve_java(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME")
        work_root = args.work.resolve()
        spec = prepare_sdks(work_root, work_root / "dep-cache", Path(java).parent.parent)
        sdk_lock_raw = Path(spec["sdkLock"])
        # Reuse the named target SDK Gradle cache. Allow the fixture build to resolve
        # any additional dependencies through the same public repositories.
        os.environ["GRADLE_USER_HOME"] = str(work_root / "sdk" / "gradle-home-1201")
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]
    input_dir = work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    _write_smoke_fixture(input_dir, repo_root)

    cli_java = _resolve_java(
        None,
        "MODPORTER_JAVA_21_HOME",
        "MODPORTER_GATE_JAVA_21_HOME",
        "JAVA_HOME",
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_17_HOME",
    )
    port_cmd = [
        cli_java,
        "-jar",
        str(jar_path),
        "port",
        "--src",
        str(input_dir),
        "--out",
        str(ported_dir),
        "--from",
        "forge@1.19.2",
        "--to",
        "forge@1.20.1",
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

    rule_scope_script = repo_root / "scripts" / "verify_forge1201_rule_scope.py"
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

    jdk17_java = Path(
        _resolve_java(
            args.java_17,
            "MODPORTER_JAVA_17_HOME",
            "MODPORTER_GATE_JAVA_17_HOME",
        )
    )
    jdk17_home = jdk17_java.parent.parent
    gradle_env = os.environ.copy()
    gradle_env["JAVA_HOME"] = str(jdk17_home)
    gradle_env["PATH"] = f"{jdk17_home / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
    gradle_env["JAVA_TOOL_OPTIONS"] = "-Duser.language=en -Duser.country=US"

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_FORGE1201_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FORGE1201_GRADLE_HOME", "").strip()
        else None
    )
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
    if gradle_home_raw is not None:
        gradle_env["GRADLE_USER_HOME"] = str(gradle_home_raw.resolve(strict=True))
        build_cmd.append("--offline")
    subprocess.run(build_cmd, cwd=str(ported_dir), env=gradle_env, check=True)

    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError(f"No built production JAR produced in {ported_dir / 'build' / 'libs'}")
    for built in built_jars:
        if not zipfile.is_zipfile(built):
            raise RuntimeError(f"Built artifact is not a valid ZIP archive: {built}")

    result_payload = {
        "passed": True,
        "sdkLock": _sha256(sdk_lock),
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
