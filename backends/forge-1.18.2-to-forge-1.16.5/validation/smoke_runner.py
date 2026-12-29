"""Component smoke runner for the forge-1.18.2-to-forge-1.16.5 backport route."""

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

ROUTE_ID = "forge-1.18.2-to-forge-1.16.5"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java(explicit_home: Path | None, *env_keys: str) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    if explicit_home is not None:
        candidates.append(explicit_home)
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    for home in candidates:
        bin_java = home.resolve() / "bin" / exe
        if bin_java.is_file():
            return bin_java
    found = shutil.which(exe)
    if found:
        return Path(found).resolve()
    raise FileNotFoundError(f"Could not locate {exe} from explicit path or env keys {env_keys}")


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
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-deobf.jar", "-api.jar"))
        and p.is_file()
    ]


def _with_en_us_locale(
    base_env: dict[str, str] | None = None,
    *,
    java_home: Path | None = None,
    gradle_home: Path | None = None,
) -> dict[str, str]:
    """Build a subprocess env preserving existing JAVA_TOOL_OPTIONS (e.g. -Duser.home=...) while enforcing en_US."""
    env = dict(os.environ if base_env is None else base_env)
    if java_home is not None:
        env["JAVA_HOME"] = str(java_home)
        env["PATH"] = f"{java_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    if gradle_home is not None:
        env["GRADLE_USER_HOME"] = str(gradle_home)
    existing_opts = env.get("JAVA_TOOL_OPTIONS", "").strip()
    existing_tokens = existing_opts.split()
    extra_opts = [opt for opt in ("-Duser.language=en", "-Duser.country=US") if opt not in existing_tokens]
    env["JAVA_TOOL_OPTIONS"] = " ".join([p for p in (existing_opts, *extra_opts) if p])
    return env


def _bootstrap_sdks(
    work: Path,
    repository: Path,
    java17: Path,
    java8: Path,
    gradle_home: Path | None = None,
) -> Path:
    """Resolve named 1.18.2 and 1.16.5 Forge SDKs and pin sdk.json via prepare_forge1165_backport_sdk."""
    scripts_dir = str(repository / "scripts")
    if scripts_dir not in sys.path:
        sys.path.insert(0, scripts_dir)
    from prepare_forge1165_backport_sdk import pin_sdk  # noqa: E402

    spec = json.loads((repository / "backends" / ROUTE_ID / "component.json").read_bytes())
    source_profile = next(p for p in spec["profiles"] if p["platform"] == "forge@1.18.2")
    wrapper_jar = repository / "gradle" / "wrapper" / "gradle-wrapper.jar"
    distribution = f"gradle-{source_profile['gradleVersion']}-bin.zip"
    jdk17_home = java17.parent.parent
    jdk8_home = java8.parent.parent
    resolved_gradle_home = (
        gradle_home.resolve()
        if gradle_home is not None
        else Path(os.environ.get("GRADLE_USER_HOME", str(work / "gradle-home"))).resolve()
    )
    env = _with_en_us_locale(java_home=jdk17_home, gradle_home=resolved_gradle_home)

    def prepare(label: str, forge: str, mapping: str, version: str, toolchain_major: int):
        folder = work / "sdk-bootstrap" / label
        wrapper = folder / "gradle" / "wrapper"
        wrapper.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(wrapper_jar, wrapper / "gradle-wrapper.jar")
        (wrapper / "gradle-wrapper.properties").write_text(
            f"distributionUrl=https\\://services.gradle.org/distributions/{distribution}\n"
            f"distributionSha256Sum={source_profile['gradleDistributionSha256']}\n",
            encoding="utf-8",
        )
        (folder / "settings.gradle").write_text(
            "pluginManagement {\n"
            "    repositories {\n"
            "        gradlePluginPortal()\n"
            "        maven { url = 'https://maven.minecraftforge.net/' }\n"
            "    }\n"
            "}\n"
            "rootProject.name = 'sdk'\n",
            encoding="utf-8",
        )
        (folder / "build.gradle").write_text(
            """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54' }
}
apply plugin: 'net.minecraftforge.gradle'
"""
            + f"java.toolchain.languageVersion = JavaLanguageVersion.of({toolchain_major})\n"
            + f"minecraft {{ mappings channel: '{mapping}', version: '{version}' }}\n"
            + f"dependencies {{ minecraft 'net.minecraftforge:forge:{forge}' }}\n"
            + """tasks.register('writeClasspath') {
    doLast {
        def cp = configurations.compileClasspath.files.collect { it.absolutePath }
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }
}
""",
            encoding="utf-8",
        )
        subprocess.run(
            [
                str(java17),
                "-cp",
                str(wrapper / "gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "writeClasspath",
                "--no-daemon",
                "--max-workers=3",
                "--console=plain",
                "-Dorg.gradle.jvmargs=-Xmx3g",
                f"-Porg.gradle.java.installations.paths={jdk8_home.as_posix()},{jdk17_home.as_posix()}",
            ],
            cwd=folder,
            env=env,
            check=True,
            timeout=960,
        )
        files = [Path(p).resolve(strict=True) for p in json.loads((folder / "classpath.json").read_bytes())]
        (named,) = [p for p in files if p.name == f"forge-{forge}_mapped_{mapping}_{version}.jar"]
        out = work / "sdk" / label
        out.mkdir(parents=True, exist_ok=True)

        def stage(path: Path, i: int) -> Path:
            dest = out / f"{i:03d}-{path.name}"
            shutil.copyfile(path, dest)
            if _sha256(path) != _sha256(dest):
                raise RuntimeError(f"Changed classpath file {path.name}")
            return dest

        return stage(named, 0), [stage(p, i) for i, p in enumerate(files, 1) if p != named and p.suffix == ".jar"]

    src, src_cp = prepare("from", "1.18.2-40.3.0", "official", "1.18.2", 17)
    dst, dst_cp = prepare("to", "1.16.5-36.2.42", "snapshot", "20210309-1.16.5", 8)
    lock = work / "sdk" / "sdk.json"
    pin_sdk(lock, src, dst, src_cp, dst_cp)
    return lock


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--java-8", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    repo_root = Path(__file__).resolve().parents[3]
    scripts_dir = str(repo_root / "scripts")
    if scripts_dir not in sys.path:
        sys.path.insert(0, scripts_dir)
    import zip_consumer

    distribution = args.distribution.resolve(strict=True)
    cli_root = distribution.parent / "cli"
    cli = str(zip_consumer.launcher(cli_root))
    producer_sha = _sha256(distribution)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    sdk_lock = zip_consumer.prepared_lock(distribution, args.route)

    java17 = _resolve_java(
        args.java_17,
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_17_HOME",
        "JAVA_HOME_17_X64",
        "JAVA_HOME",
    )
    java8 = _resolve_java(
        args.java_8,
        "MODPORTER_JAVA_8_HOME",
        "MODPORTER_GATE_JAVA_8_HOME",
        "JAVA_HOME_8_X64",
    )
    cli_java = _resolve_java(
        None,
        "MODPORTER_JAVA_21_HOME",
        "MODPORTER_GATE_JAVA_21_HOME",
        "JAVA_HOME_21_X64",
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_17_HOME",
        "JAVA_HOME_17_X64",
        "JAVA_HOME",
    )

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_FORGE1165_BACKPORT_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FORGE1165_BACKPORT_GRADLE_HOME", "").strip()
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

    using_default_fixture = args.source is None
    if args.source is None:
        input_dir = work / "input-smoke"
        _write_smoke_fixture(input_dir, repo_root)
    else:
        input_dir = args.source.resolve(strict=True)

    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    port_cmd = [
        cli, "port",
        "--from",
        "forge@1.18.2",
        "--to",
        "forge@1.16.5",
        "--experimental",
        "--src",
        str(input_dir),
        "--out",
        str(ported_dir),
        "--report",
        str(report_path),
    ]
    cli_env = _with_en_us_locale(java_home=cli_java.parent.parent)
    subprocess.run(port_cmd, env=cli_env, check=True)
    if not sdk_lock.is_file():
        raise RuntimeError(f"First-use CLI did not populate expected public SDK cache lock: {sdk_lock}")
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    wrapper_jar = ported_dir / "gradle" / "wrapper" / "gradle-wrapper.jar"
    if not wrapper_jar.is_file():
        wrapper_jar.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(repo_root / "gradle" / "wrapper" / "gradle-wrapper.jar", wrapper_jar)

    jdk17_home = java17.parent.parent
    jdk8_home = java8.parent.parent
    gradle_env = _with_en_us_locale(java_home=jdk17_home, gradle_home=effective_gradle_home)

    build_cmd = [
        str(java17),
        "-cp",
        str(wrapper_jar),
        "org.gradle.wrapper.GradleWrapperMain",
        "build",
        "-x",
        "test",
        "--no-daemon",
        "--max-workers=3",
        "--console=plain",
        "-Dorg.gradle.jvmargs=-Xmx3g",
        f"-Porg.gradle.java.installations.paths={jdk8_home.as_posix()},{jdk17_home.as_posix()}",
    ]
    if gradle_home_raw is not None:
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
            if using_default_fixture and "com/example/smoke1182/SmokeMod.class" not in names:
                raise RuntimeError(f"Built artifact is missing SmokeMod.class: {built}")

    if _sha256(distribution) != producer_sha:
        raise RuntimeError("Distribution ZIP bytes changed during smoke run")

    result_payload = {
        "route": ROUTE_ID,
        "passed": True,
        "sdkMode": "public-cache",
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
