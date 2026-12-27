"""Cold-gate-compatible component smoke runner for forge-1.12.2-to-forge-1.8.9."""

from __future__ import annotations

import argparse
import functools
import hashlib
import http.server
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import threading
import zipfile

ROUTE_ID = "forge-1.12.2-to-forge-1.8.9"
FROM_PLATFORM = "forge@1.12.2"
TO_PLATFORM = "forge@1.8.9"
TARGET_1122_SDK_REL = (
    "caches/forge_gradle/minecraft_user_repo/net/minecraftforge/forge/"
    "1.12.2-14.23.5.2860_mapped_snapshot_20171003-1.12/"
    "forge-1.12.2-14.23.5.2860_mapped_snapshot_20171003-1.12.jar"
)


def _check(value, message: str) -> None:
    if not value:
        raise RuntimeError(message)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _has_class_entries(jar_path: Path) -> bool:
    if not jar_path.is_file() or jar_path.stat().st_size == 0:
        return False
    try:
        with zipfile.ZipFile(jar_path) as zf:
            return any(n.endswith(".class") for n in zf.namelist())
    except zipfile.BadZipFile:
        return False


def _resolve_java(explicit_home: Path | None, *env_keys: str, required_major: str | None = None) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    if explicit_home is not None:
        candidates.append(explicit_home)
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    for default in (
        Path("/opt/jdks/jdk8") if required_major == "1.8" else Path("/opt/jdks/jdk17"),
        Path("/opt/jdks/jdk21") if required_major != "1.8" else Path("/usr/lib/jvm/java-8-openjdk-amd64"),
    ):
        if default.is_dir():
            candidates.append(default)
    for home in candidates:
        bin_java = home.resolve() / "bin" / exe
        if not bin_java.is_file():
            continue
        if required_major:
            rel = home.resolve() / "release"
            if rel.is_file() and f'JAVA_VERSION="{required_major}.' not in rel.read_text(encoding="utf-8", errors="ignore"):
                continue
        return bin_java
    if not required_major:
        found = shutil.which(exe)
        if found:
            return Path(found).resolve()
    raise FileNotFoundError(f"Could not locate Java (major={required_major}) from {env_keys}")


def _append_java_tool_options(env: dict[str, str], *extra_opts: str) -> dict[str, str]:
    """Append options to JAVA_TOOL_OPTIONS without overwriting existing caller flags."""
    updated = dict(env)
    existing = updated.get("JAVA_TOOL_OPTIONS", "").strip()
    parts = [existing] if existing else []
    for opt in extra_opts:
        if not opt:
            continue
        key = opt.split("=", 1)[0] + "=" if "=" in opt else opt
        if key in existing:
            continue
        formatted = f'"{opt}"' if " " in opt else opt
        parts.append(formatted)
    if parts:
        updated["JAVA_TOOL_OPTIONS"] = " ".join(parts)
    return updated


def _invoke(command: list, cwd: Path, env: dict[str, str], log: Path, timeout: int = 900) -> None:
    log.parent.mkdir(parents=True, exist_ok=True)
    with log.open("wb") as stream:
        proc = subprocess.run(
            [str(part) for part in command],
            cwd=cwd,
            env=env,
            stdout=stream,
            stderr=subprocess.STDOUT,
            timeout=timeout,
        )
    if proc.returncode != 0:
        tail = log.read_text(encoding="utf-8", errors="replace").splitlines()[-60:]
        raise RuntimeError(
            f"Command exited with {proc.returncode}: {' '.join(str(x) for x in command)}\n"
            + "\n".join(tail)
        )


def _extract_class_utf8_strings(class_bytes: bytes) -> list[str]:
    """Parse JVM classfile constant pool UTF-8 entries to verify SRG reobfuscation."""
    if len(class_bytes) < 10:
        return []
    magic, _, _ = struct.unpack_from(">IHH", class_bytes, 0)
    if magic != 0xCAFEBABE:
        return []
    pos = 8
    cp_count, = struct.unpack_from(">H", class_bytes, pos)
    pos += 2
    strings: list[str] = []
    i = 1
    while i < cp_count and pos < len(class_bytes):
        tag = class_bytes[pos]
        pos += 1
        if tag == 1:
            ln, = struct.unpack_from(">H", class_bytes, pos)
            pos += 2
            strings.append(class_bytes[pos:pos + ln].decode("utf-8", errors="replace"))
            pos += ln
        elif tag in (3, 4):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            pos += 2
        elif tag in (9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag == 15:
            pos += 3
        else:
            break
        i += 1
    return strings


def _verify_srg_jar(jar_path: Path) -> list[str]:
    """Verify the built JAR is valid, non-empty, contains classes, and was SRG-reobfuscated by reobfJar."""
    _check(jar_path.is_file() and jar_path.stat().st_size > 0, f"Built JAR missing or empty: {jar_path}")
    srg_hits: set[str] = set()
    class_count = 0
    with zipfile.ZipFile(jar_path) as zf:
        _check(zf.testzip() is None, f"Corrupt JAR archive: {jar_path}")
        for info in zf.infolist():
            if not info.filename.endswith(".class"):
                continue
            class_count += 1
            for s in _extract_class_utf8_strings(zf.read(info.filename)):
                if s.startswith(("func_", "field_")) and len(s) >= 10:
                    srg_hits.add(s)
    _check(class_count > 0, f"Built JAR contains no compiled classes: {jar_path}")
    _check(len(srg_hits) > 0, f"Built JAR has zero SRG symbols (reobfJar did not reobfuscate): {jar_path}")
    return sorted(srg_hits)


def _write_smoke_fixture(src_dir: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg = src_dir / "src/main/java/com/example/smoke1122"
    res = src_dir / "src/main/resources"
    lang = res / "assets/smoke1122/lang"
    for d in (pkg, lang):
        d.mkdir(parents=True, exist_ok=True)

    (src_dir / "gradle.properties").write_text(
        "minecraft_version=1.12.2\n"
        "forge_version=14.23.5.2860\n"
        "mappings_version=snapshot_20171003\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies {
        classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197'
    }
}
apply plugin: 'net.minecraftforge.gradle'

version = '1.0.0'
group = 'com.example.smoke1122'
archivesBaseName = 'smoke1122'

sourceCompatibility = targetCompatibility = '1.8'

minecraft {
    mappings channel: 'snapshot', version: '20171003-1.12'
}

dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
}
""",
        encoding="utf-8",
    )
    (res / "mcmod.info").write_text(
        json.dumps([{
            "modid": "smoke1122",
            "name": "Smoke 1122",
            "description": "Forge 1.12.2 -> 1.8.9 smoke fixture",
            "version": "1.0.0",
            "mcversion": "1.12.2",
            "authorList": ["ModPorter"],
        }], indent=2) + "\n",
        encoding="utf-8",
    )
    (res / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke 1122", "pack_format": 3}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (lang / "en_us.lang").write_text(
        "tile.smoke1122.marker.name=Smoke Marker\n",
        encoding="utf-8",
    )
    (pkg / "SmokeBlock.java").write_text(
        """package com.example.smoke1122;

import net.minecraft.block.Block;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Biomes;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;

public class SmokeBlock extends Block {
    public SmokeBlock() {
        super(Material.ROCK);
        this.setSoundType(SoundType.STONE);
        this.setUnlocalizedName("smoke1122.marker");
    }

    @Override
    public boolean onBlockActivated(World worldIn, BlockPos pos, IBlockState state, EntityPlayer playerIn,
                                    EnumHand hand, EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (!worldIn.isRemote) {
            Biome biome = worldIn.getBiome(pos);
            String label = biome == Biomes.PLAINS ? "plains" : "other";
            playerIn.sendMessage(new TextComponentString(TextFormatting.GREEN + "Smoke1122: " + label));
        }
        return true;
    }

    public static int inspectStack(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        ItemStack copy = stack.copy();
        copy.grow(1);
        return copy.getCount();
    }

    public static ItemStack emptyStack() {
        return ItemStack.EMPTY;
    }
}
""",
        encoding="utf-8",
    )
    (pkg / "SmokeMod.java").write_text(
        """package com.example.smoke1122;

import java.util.Random;
import net.minecraft.world.World;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.fml.common.IWorldGenerator;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.registry.GameRegistry;

@Mod(modid = "smoke1122", name = "Smoke 1122", version = "1.0.0", acceptedMinecraftVersions = "[1.12.2]")
public class SmokeMod implements IWorldGenerator {
    public static SmokeBlock MARKER_BLOCK;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        MARKER_BLOCK = new SmokeBlock();
        GameRegistry.registerWorldGenerator(this, 0);
    }

    @Override
    public void generate(Random random, int chunkX, int chunkZ, World world,
                         IChunkGenerator chunkGenerator, IChunkProvider chunkProvider) {
        if (world.isRemote) {
            return;
        }
    }
}
""",
        encoding="utf-8",
    )


def _prepare_189_env(env_dir: Path, raw_cache: Path, repo_root: Path, java8: Path, base_env: dict[str, str]) -> dict:
    """Bootstrap Forge 1.8.9 SDK + offline Maven repo + Gradle 2.7/2.14 into env_dir."""
    sys.path.insert(0, str(repo_root / "scripts"))
    import legacy_forge_standalone as legacy

    meta_file = env_dir / "env-1.8.9-meta.json"
    if meta_file.is_file():
        return json.loads(meta_file.read_bytes())

    if env_dir.exists():
        shutil.rmtree(env_dir)
    env_dir.mkdir(parents=True)

    metadata = json.loads(legacy.PIN_FILE.read_bytes())
    metadata["inputs"] = {
        name: row for name, row in metadata["inputs"].items()
        if "1.7.10" not in name and "/ForgeGradle/1.2-" not in name and name != "fixture.zip"
    }
    legacy.fetch(raw_cache, sdk_only=False)
    for name, record in metadata["inputs"].items():
        target = env_dir / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(raw_cache / record["sha256"], target)
    for ver in ("2.7", "2.14"):
        legacy.extract(env_dir / f"gradle-{ver}-bin.zip", env_dir)

    clean_env = {
        k: v for k, v in base_env.items()
        if k not in {"_JAVA_OPTIONS", "JAVA_OPTS", "GRADLE_OPTS", "JDK_JAVA_OPTIONS", "CLASSPATH", "GRADLE_RO_DEP_CACHE"}
        and not k.startswith(("MODPORTER_", "SHOWCASE_"))
    }
    clean_env.update(HOME=str(env_dir), USERPROFILE=str(env_dir), TEMP=str(env_dir), TMP=str(env_dir), TMPDIR=str(env_dir))
    clean_env = _append_java_tool_options(clean_env, f"-Duser.home={env_dir}", "-Duser.language=en", "-Duser.country=US")

    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=env_dir / "downloads")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as local:
        thread = threading.Thread(target=local.serve_forever, daemon=True)
        thread.start()
        try:
            forge_jar, forge_home = legacy.bootstrap(env_dir, clean_env, java8, "1.8.9", local.server_port, metadata)
        finally:
            local.shutdown()
            thread.join()

    meta = {
        "forgeJar": str(forge_jar.resolve(strict=True)),
        "gradleHome": str(forge_home.resolve(strict=True)),
        "workDir": str(env_dir.resolve(strict=True)),
        "libs": [str((env_dir / p).resolve(strict=True)) for p in metadata["sourceClasspath"]],
    }
    meta_file.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
    return meta


def _prepare_1122_sdk(sdk_work: Path, raw_cache: Path, repo_root: Path, java8: Path, base_env: dict[str, str]) -> tuple[Path, list[Path]]:
    """Bootstrap Forge 1.12.2-14.23.5.2860 named SDK + compile classpath."""
    sys.path.insert(0, str(repo_root / "scripts"))
    from standalone_release_inputs import GRADLE_49_ARCHIVE, fetch_archive, verify_archive

    inputs_dir = raw_cache / "forge1122"
    if not (inputs_dir / GRADLE_49_ARCHIVE).is_file():
        fetch_archive(inputs_dir, GRADLE_49_ARCHIVE)
    verify_archive(inputs_dir / GRADLE_49_ARCHIVE, GRADLE_49_ARCHIVE)

    gradle_dir = sdk_work / "gradle-4.9"
    if not gradle_dir.is_dir():
        with zipfile.ZipFile(inputs_dir / GRADLE_49_ARCHIVE) as zf:
            zf.extractall(sdk_work)

    project = sdk_work / "workspace-1.12.2"
    gradle_home = sdk_work / "gradle-home-1.12.2"
    (project / "src/main/java").mkdir(parents=True, exist_ok=True)
    gradle_home.mkdir(parents=True, exist_ok=True)
    # Propagate caller init.d/*.gradle (e.g. standalone_release_gate.py --maven-init-script / --public-central-mirror)
    caller_gradle_home = base_env.get("GRADLE_USER_HOME", "").strip()
    if caller_gradle_home:
        caller_init_d = Path(caller_gradle_home) / "init.d"
        if caller_init_d.is_dir():
            dest_init_d = gradle_home / "init.d"
            dest_init_d.mkdir(parents=True, exist_ok=True)
            for script in sorted(caller_init_d.glob("*.gradle")):
                if script.is_file():
                    shutil.copyfile(script, dest_init_d / script.name)
    (project / "src/main/java/SdkProbe.java").write_text(
        "public class SdkProbe { net.minecraft.util.math.BlockPos p; }\n", encoding="utf-8"
    )
    (project / "build.gradle").write_text(
        """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies {
        classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197'
    }
}
apply plugin: 'net.minecraftforge.gradle'
sourceCompatibility = targetCompatibility = '1.8'
minecraft {
    mappings channel: 'snapshot', version: '20171003-1.12'
}
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
}
task writeClasspath {
    doLast {
        def cp = configurations.compileClasspath.files.collect { it.absolutePath }
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }
}
""",
        encoding="utf-8",
    )

    sdk_jar = gradle_home / TARGET_1122_SDK_REL
    cp_json = project / "classpath.json"
    if not (sdk_jar.is_file() and cp_json.is_file()):
        env = {
            k: v for k, v in base_env.items()
            if k not in {"_JAVA_OPTIONS", "JAVA_OPTS", "GRADLE_OPTS", "JDK_JAVA_OPTIONS", "CLASSPATH"}
        }
        env["JAVA_HOME"] = str(java8.parent.parent)
        env["GRADLE_USER_HOME"] = str(gradle_home)
        env = _append_java_tool_options(env, f"-Duser.home={sdk_work}", "-Duser.language=en", "-Duser.country=US")
        launch = str(gradle_dir / "lib" / "*")
        _invoke(
            [java8, "-Duser.language=en", "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
             "-Xmx2048m", "-cp", launch, "org.gradle.launcher.GradleMain",
             "--no-daemon", "--max-workers=3", "--stacktrace", "compileJava", "writeClasspath"],
            project, env, sdk_work / "setup-1.12.2.log", timeout=900,
        )
    _check(sdk_jar.is_file() and cp_json.is_file(), f"Missing 1.12.2 SDK outputs under {sdk_work}")
    cp_files = [
        Path(p).resolve(strict=True)
        for p in json.loads(cp_json.read_bytes())
        if Path(p).suffix == ".jar" and _has_class_entries(Path(p))
    ]
    return sdk_jar.resolve(strict=True), [p for p in cp_files if p != sdk_jar.resolve()]


def _bootstrap_paired_sdk(sdk_work: Path, raw_cache: Path, repo_root: Path, java8: Path, base_env: dict[str, str]) -> tuple[Path, dict]:
    sdk_work.mkdir(parents=True, exist_ok=True)
    env_189 = _prepare_189_env(sdk_work / "env-1.8.9", raw_cache, repo_root, java8, base_env)
    src_jar, src_libs = _prepare_1122_sdk(sdk_work, raw_cache, repo_root, java8, base_env)

    lock_dir = sdk_work / "lock"
    if lock_dir.exists():
        shutil.rmtree(lock_dir)
    for sub in ("source", "source-libs", "target", "target-libs"):
        (lock_dir / sub).mkdir(parents=True)

    def stage(src: Path, subdir: str, prefix: str = "") -> dict:
        dest = lock_dir / subdir / (prefix + src.name)
        shutil.copyfile(src, dest)
        return {"path": dest.relative_to(lock_dir).as_posix(), "sha256": _sha256(dest)}

    tgt_jar = Path(env_189["forgeJar"]).resolve(strict=True)
    tgt_libs = [Path(p).resolve(strict=True) for p in env_189["libs"]]
    lock_body = {
        "schema": "modporter.sdk-pair.v1",
        "route": ROUTE_ID,
        "source": stage(src_jar, "source"),
        "target": stage(tgt_jar, "target"),
        "sourceClasspath": [stage(p, "source-libs", f"{i:03d}-") for i, p in enumerate(src_libs, 1)],
        "targetClasspath": [stage(p, "target-libs", f"{i:03d}-") for i, p in enumerate(tgt_libs, 1)],
    }
    lock_path = lock_dir / "sdk.json"
    lock_path.write_text(json.dumps(lock_body, indent=2) + "\n", encoding="utf-8")
    return lock_path, env_189


def _build_189_project(project_dir: Path, env_189: dict, java8: Path, base_env: dict[str, str], log_path: Path) -> list[Path]:
    env_dir = Path(env_189["workDir"]).resolve(strict=True)
    target_home = Path(env_189["gradleHome"]).resolve(strict=True)
    repository = (env_dir / "maven").as_uri()
    clean_env = {
        k: v for k, v in base_env.items()
        if k not in {"_JAVA_OPTIONS", "JAVA_OPTS", "GRADLE_OPTS", "JDK_JAVA_OPTIONS", "CLASSPATH", "GRADLE_RO_DEP_CACHE"}
        and not k.startswith(("MODPORTER_", "SHOWCASE_"))
    }
    clean_env.update(
        JAVA_HOME=str(java8.parent.parent),
        GRADLE_USER_HOME=str(target_home),
        HOME=str(env_dir),
        USERPROFILE=str(env_dir),
    )
    clean_env = _append_java_tool_options(clean_env, f"-Duser.home={env_dir}", "-Duser.language=en", "-Duser.country=US")

    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=env_dir / "downloads")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as local:
        thread = threading.Thread(target=local.serve_forever, daemon=True)
        thread.start()
        try:
            init = project_dir / ".modporter-189.init.gradle"
            init.write_text(
                "gradle.beforeProject { p ->\n"
                f" p.buildscript.repositories.maven {{ url p.uri('{repository}') }}\n"
                f" p.repositories.maven {{ url p.uri('{repository}') }}\n"
                " p.afterEvaluate {\n"
                "   [downloadClient:'minecraft-1.8.9.jar', downloadServer:'minecraft_server-1.8.9.jar'].each { n, f ->\n"
                "     def t = p.tasks.findByName(n)\n"
                f"     if (t != null) t.url = 'http://127.0.0.1:{local.server_port}/' + f\n"
                "   }\n"
                " }\n"
                "}\n",
                encoding="utf-8",
            )
            launch = str(env_dir / "gradle-2.14" / "lib" / "*")
            _invoke(
                [java8, "-Duser.language=en", "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                 "-XX:ActiveProcessorCount=3", "-Xmx1600m", "-cp", launch,
                 "org.gradle.launcher.GradleMain", "--offline", "--no-daemon", "--stacktrace",
                 "--init-script", init, "build"],
                project_dir, clean_env, log_path, timeout=600,
            )
            init.unlink(missing_ok=True)
        finally:
            local.shutdown()
            thread.join()

    _check("BUILD SUCCESSFUL" in log_path.read_text(encoding="utf-8", errors="replace"),
           f"Forge 1.8.9 Gradle build did not succeed: {log_path}")
    libs = project_dir / "build/libs"
    products = [
        p for p in sorted(libs.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-deobf.jar", "-api.jar"))
        and p.is_file()
    ]
    _check(products, f"No reobfuscated JAR found in {libs}")
    return products


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    producer_group = parser.add_mutually_exclusive_group(required=True)
    producer_group.add_argument("--jar", type=Path, default=None)
    producer_group.add_argument("--component-zip", type=Path, default=None)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--env-189-meta", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    parser.add_argument("--java-8", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--cache", type=Path, default=None)
    args = parser.parse_args()

    _check(args.route == ROUTE_ID, f"Unexpected route {args.route}")
    repo_root = Path(__file__).resolve().parents[3]
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    if args.component_zip is not None:
        producer_artifact = args.component_zip.resolve(strict=True)
        producer_kind = "components-zip"
    else:
        producer_artifact = args.jar.resolve(strict=True)
        producer_kind = "all-jar"
    producer_sha = _sha256(producer_artifact)

    java8 = _resolve_java(
        args.java_8, "MODPORTER_GATE_JAVA_8_HOME", "MODPORTER_JAVA_8_HOME", "JAVA_HOME_8_X64", required_major="1.8"
    )
    java17 = _resolve_java(
        args.java_17,
        "MODPORTER_GATE_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_21_HOME",
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_JAVA_21_HOME",
        "JAVA_HOME",
    )
    raw_cache = (args.cache or Path(os.environ.get("MODPORTER_LEGACY_CACHE", str(work / "raw-cache")))).resolve()

    if args.sdk_lock is not None:
        sdk_lock = args.sdk_lock.resolve(strict=True)
        if args.env_189_meta is not None and args.env_189_meta.is_file():
            env_189 = json.loads(args.env_189_meta.read_bytes())
        else:
            env_189 = _prepare_189_env(work / "sdk/env-1.8.9", raw_cache, repo_root, java8, dict(os.environ))
    else:
        sdk_lock, env_189 = _bootstrap_paired_sdk(work / "sdk", raw_cache, repo_root, java8, dict(os.environ))

    if args.source is not None:
        src_dir = args.source.resolve(strict=True)
    else:
        src_dir = work / "smoke-source"
        _write_smoke_fixture(src_dir)

    out_dir = work / "ported"
    report_md = work / "report.md"
    rule_report = work / "rules.json"

    cli_env = _append_java_tool_options(
        dict(
            os.environ,
            JAVA_HOME=str(java17.parent.parent),
            PATH=f"{java17.parent}{os.pathsep}{os.environ.get('PATH', '')}",
        ),
        f"-Duser.home={work}",
        "-Duser.language=en",
        "-Duser.country=US",
        "-Dfile.encoding=UTF-8",
    )
    if args.component_zip is not None:
        dist_dir = work / "component-dist"
        if dist_dir.exists():
            shutil.rmtree(dist_dir)
        dist_dir.mkdir(parents=True)
        with zipfile.ZipFile(producer_artifact) as zf:
            zf.extractall(dist_dir)
        launcher = dist_dir / ("modporter.cmd" if os.name == "nt" else "modporter")
        _check(launcher.is_file(), f"Missing launcher {launcher.name} inside {producer_artifact}")
        if os.name != "nt":
            launcher.chmod(0o755)
        port_cmd = [
            launcher, "port", "--offline", "--experimental",
            "--from", FROM_PLATFORM, "--to", TO_PLATFORM,
            "--sdk-lock", sdk_lock, "--src", src_dir, "--out", out_dir,
            "--report", report_md, "--rule-report", rule_report,
        ]
    else:
        port_cmd = [
            java17, "-Dfile.encoding=UTF-8", "-jar", producer_artifact, "port", "--offline", "--experimental",
            "--from", FROM_PLATFORM, "--to", TO_PLATFORM,
            "--sdk-lock", sdk_lock, "--src", src_dir, "--out", out_dir,
            "--report", report_md, "--rule-report", rule_report,
        ]
    _invoke(port_cmd, work, cli_env, work / "port.log", timeout=600)

    rules_data = json.loads(rule_report.read_bytes())
    _check(
        rules_data["route"] == ROUTE_ID and not rules_data["dryRun"] and rules_data["passes"]
        and all(p["status"] == "ran" and not p["errors"] and not p["skipped"] and not p["refusals"]
                for p in rules_data["passes"]),
        f"Incomplete or refused conversion for {ROUTE_ID}: see {rule_report}",
    )

    built_jars = _build_189_project(out_dir, env_189, java8, dict(os.environ), work / "build-189.log")
    srg_symbols: list[str] = []
    for built in built_jars:
        srg_symbols.extend(_verify_srg_jar(built))
    _check(_sha256(producer_artifact) == producer_sha, "Producer artifact bytes changed during smoke run")

    receipt = {
        "schema": "modporter-component-smoke-v1",
        "route": ROUTE_ID,
        "from": FROM_PLATFORM,
        "to": TO_PLATFORM,
        "passed": True,
        "producer": producer_sha,
        "producerKind": producer_kind,
        "sdkLockSha256": _sha256(sdk_lock),
        "project": out_dir.relative_to(work).as_posix(),
        "report": report_md.relative_to(work).as_posix(),
        "ruleReport": rule_report.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
        "srgVerified": True,
        "srgSymbolCount": len(set(srg_symbols)),
        "srgSample": sorted(set(srg_symbols))[:12],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(f"Smoke passed for {ROUTE_ID}: built={receipt['built']} srgSymbols={receipt['srgSymbolCount']}", flush=True)


if __name__ == "__main__":
    main()
