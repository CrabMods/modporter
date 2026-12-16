"""Component smoke runner for the forge-1.16.5-to-forge-1.18.2 route."""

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

ROUTE_ID = "forge-1.16.5-to-forge-1.18.2"
DEFAULT_JDK17 = Path(os.getenv("MODPORTER_JAVA_17_HOME") or os.getenv("JAVA_HOME_17_X64") or os.getenv("JAVA_HOME") or ".modporter/jdk17")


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smoke1165"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-6.8.3-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )

    (src_dir / "settings.gradle").write_text("rootProject.name = 'smoke1165'\n", encoding="utf-8")
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.16.5\n"
        "forge_version=36.2.42\n"
        "mapping_channel=snapshot\n"
        "mapping_version=20210309-1.16.5\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net' }
        mavenCentral()
    }
    dependencies {
        classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '4.1.+', changing: true
    }
}
apply plugin: 'net.minecraftforge.gradle'

version = '1.0.0'
group = 'com.example.smoke1165'
archivesBaseName = 'smoke1165'

java.toolchain.languageVersion = JavaLanguageVersion.of(8)

minecraft {
    mappings channel: 'snapshot', version: '20210309-1.16.5'
}

dependencies {
    minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
}
""",
        encoding="utf-8",
    )
    (res_meta / "mods.toml").write_text(
        """modLoader="javafml"
loaderVersion="[36,)"
license="MIT"

[[mods]]
modId="smoke1165"
version="1.0.0"
displayName="Smoke 1165"

[[dependencies.smoke1165]]
    modId="forge"
    mandatory=true
    versionRange="[36,)"
    ordering="NONE"
    side="BOTH"

[[dependencies.smoke1165]]
    modId="minecraft"
    mandatory=true
    versionRange="[1.16.5,1.17)"
    ordering="NONE"
    side="BOTH"
""",
        encoding="utf-8",
    )
    (src_dir / "src" / "main" / "resources" / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke 1165", "pack_format": 6}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeMod.java").write_text(
        """package com.example.smoke1165;

import net.minecraft.block.AbstractBlock;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraftforge.fml.RegistryObject;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

@Mod("smoke1165")
public class SmokeMod {
    public static final DeferredRegister<Block> BLOCKS =
        DeferredRegister.create(ForgeRegistries.BLOCKS, "smoke1165");
    public static final DeferredRegister<Item> ITEMS =
        DeferredRegister.create(ForgeRegistries.ITEMS, "smoke1165");

    public static final RegistryObject<Block> SMOKE_BLOCK = BLOCKS.register(
        "smoke_block",
        () -> new Block(AbstractBlock.Properties.create(Material.STONE))
    );
    public static final RegistryObject<Item> SMOKE_ITEM = ITEMS.register(
        "smoke_block",
        () -> new BlockItem(SMOKE_BLOCK.get(), new Item.Properties().group(ItemGroup.TAB_BUILDING_BLOCKS))
    );

    public SmokeMod() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        BLOCKS.register(bus);
        ITEMS.register(bus);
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



def _bootstrap_sdks(work: Path, repository: Path, java: Path) -> Path:
    """Resolve named SDKs using the same ForgeGradle setup as the generated build."""
    import sys
    sys.path.insert(0, str(repository / "scripts"))
    from prepare_forge1182_sdk import pin_sdk

    spec = json.loads((repository / "backends" / ROUTE_ID / "component.json").read_bytes())
    target = next(p for p in spec["profiles"] if p["platform"] == "forge@1.18.2")
    wrapper_jar = repository / "gradle" / "wrapper" / "gradle-wrapper.jar"
    distribution = f"gradle-{target['gradleVersion']}-bin.zip"
    home = Path(os.environ.get("GRADLE_USER_HOME", str(work / "gradle-home"))).resolve()
    env = dict(os.environ, JAVA_HOME=str(java.parent.parent), GRADLE_USER_HOME=str(home))
    env["PATH"] = str(java.parent) + os.pathsep + env.get("PATH", "")

    def prepare(label: str, forge: str, mapping: str, version: str):
        folder = work / label
        wrapper = folder / "gradle" / "wrapper"
        wrapper.mkdir(parents=True)
        shutil.copyfile(wrapper_jar, wrapper / "gradle-wrapper.jar")
        (wrapper / "gradle-wrapper.properties").write_text(
            f"distributionUrl=https\\://services.gradle.org/distributions/{distribution}\n"
            f"distributionSha256Sum={target['gradleDistributionSha256']}\n", encoding="utf-8")
        (folder / "settings.gradle").write_text("rootProject.name = 'sdk'\n", encoding="utf-8")
        (folder / "build.gradle").write_text(
            """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54' }
}
apply plugin: 'net.minecraftforge.gradle'
""" + f"minecraft {{ mappings channel: '{mapping}', version: '{version}' }}\n"
            + f"dependencies {{ minecraft 'net.minecraftforge:forge:{forge}' }}\n"
            + """tasks.register('writeClasspath') {
    doLast {
        def cp = configurations.compileClasspath.files.collect { it.absolutePath }
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
    }
}
""", encoding="utf-8")
        subprocess.run([str(java), "-cp", str(wrapper / "gradle-wrapper.jar"),
                        "org.gradle.wrapper.GradleWrapperMain", "writeClasspath", "--no-daemon",
                        "--max-workers=3", "--console=plain", "-Dorg.gradle.jvmargs=-Xmx3g"],
                       cwd=folder, env=env, check=True, timeout=960)
        files = [Path(p).resolve(strict=True) for p in json.loads((folder / "classpath.json").read_bytes())]
        named, = [p for p in files if p.name == f"forge-{forge}_mapped_{mapping}_{version}.jar"]
        out = work / "sdk" / label
        out.mkdir(parents=True)
        def stage(path, i):
            dest = out / f"{i:03d}-{path.name}"
            shutil.copyfile(path, dest)
            if _sha256(path) != _sha256(dest):
                raise RuntimeError(f"Changed classpath file {path.name}")
            return dest
        return stage(named, 0), [stage(p, i) for i, p in enumerate(files, 1) if p != named and p.suffix == ".jar"]

    src, src_cp = prepare("from", "1.16.5-36.2.42", "snapshot", "20210309-1.16.5")
    dst, dst_cp = prepare("to", "1.18.2-40.3.0", "official", "1.18.2")
    lock = work / "sdk" / "sdk.json"
    pin_sdk(lock, src, dst, src_cp, dst_cp)
    return lock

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
        Path(os.environ["MODPORTER_FORGE1182_SDK_LOCK"])
        if os.environ.get("MODPORTER_FORGE1182_SDK_LOCK", "").strip()
        else None
    )
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]
    if sdk_lock_raw is None:
        java17 = Path(_resolve_java(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME"))
        sdk_lock = _bootstrap_sdks(work, repo_root, java17)
    else:
        sdk_lock = sdk_lock_raw.resolve(strict=True)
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
        "forge@1.16.5",
        "--to",
        "forge@1.18.2",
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

    rule_scope_script = repo_root / "scripts" / "verify_forge1182_rule_scope.py"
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
        Path(os.environ["MODPORTER_FORGE1182_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FORGE1182_GRADLE_HOME", "").strip()
        else None
    )
    gradlew = ported_dir / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if not gradlew.is_file():
        raise FileNotFoundError(f"Missing generated Gradle wrapper: {gradlew}")
    build_cmd = [str(jdk17_java), "-cp", str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
                 "org.gradle.wrapper.GradleWrapperMain", "build", "--no-daemon", "--max-workers=3", "--console=plain"]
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
