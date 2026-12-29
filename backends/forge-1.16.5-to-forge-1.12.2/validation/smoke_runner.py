"""Component smoke runner for forge@1.16.5 -> forge@1.12.2."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROUTE_ID = "forge-1.16.5-to-forge-1.12.2"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_jdk(major: str, *env_keys: str) -> Path:
    for k in env_keys:
        raw = os.environ.get(k, "").strip()
        if not raw:
            continue
        home = Path(raw)
        rel = home / "release"
        exe = home / "bin" / ("java.exe" if os.name == "nt" else "java")
        if not rel.is_file() or not exe.is_file():
            continue
        for line in rel.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.startswith("JAVA_VERSION="):
                ver = line.split("=", 1)[1].strip('"').removeprefix("1.").split(".", 1)[0]
                if ver == major:
                    return home.resolve()
    raise FileNotFoundError(f"Could not locate JDK {major} from env keys {env_keys}")


def write_fixture(root: Path, repo_root: Path) -> None:
    root.mkdir(parents=True, exist_ok=True)
    wrapper_dir = root / "gradle/wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src = repo_root / fname
        if src.is_file():
            shutil.copy2(src, root / fname)
    shutil.copy2(repo_root / "gradle/wrapper/gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-6.8.3-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (root / "gradle.properties").write_text(
        "minecraft_version=1.16.5\nforge_version=36.2.42\nmod_id=smoke1165\nmod_version=1.0.0\nmod_group_id=com.example.smoke1165\n",
        encoding="utf-8",
    )
    (root / "settings.gradle").write_text("rootProject.name = 'smoke1165'\n", encoding="utf-8")
    (root / "build.gradle").write_text(
        """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net' }; mavenCentral() }
    dependencies { classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '4.1.+', changing: true }
}
apply plugin: 'net.minecraftforge.gradle'
version = '1.0.0'
group = 'com.example.smoke1165'
archivesBaseName = 'smoke1165'
minecraft { mappings channel: 'snapshot', version: '20210309-1.16.5' }
dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.42' }
""",
        encoding="utf-8",
    )
    meta = root / "src/main/resources/META-INF/mods.toml"
    meta.parent.mkdir(parents=True, exist_ok=True)
    meta.write_text(
        """modLoader="javafml"
loaderVersion="[36,)"
license="MIT"
[[mods]]
modId="smoke1165"
version="${file.jarVersion}"
displayName="Smoke1165"
description='''Smoke fixture'''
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
    (root / "src/main/resources/pack.mcmeta").write_text(
        '{"pack":{"description":"smoke","pack_format":6}}\n', encoding="utf-8"
    )
    lang = root / "src/main/resources/assets/smoke1165/lang/en_us.json"
    lang.parent.mkdir(parents=True, exist_ok=True)
    lang.write_text('{"item.smoke1165.probe_item":"Probe Item"}\n', encoding="utf-8")
    recipe = root / "src/main/resources/data/smoke1165/recipes/probe.json"
    recipe.parent.mkdir(parents=True, exist_ok=True)
    recipe.write_text(
        '{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"item":"minecraft:torch","count":1}}\n',
        encoding="utf-8",
    )
    src = root / "src/main/java/com/example/smoke1165/Smoke1165Mod.java"
    src.parent.mkdir(parents=True, exist_ok=True)
    src.write_text(
        """package com.example.smoke1165;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraft.util.text.StringTextComponent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.RegistryObject;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
@Mod("smoke1165")
public class Smoke1165Mod {
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "smoke1165");
    public static final RegistryObject<Item> PROBE_ITEM = ITEMS.register("probe_item", () -> new Item(new Item.Properties().maxStackSize(16).group(ItemGroup.MISC)));
    public Smoke1165Mod() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(bus);
        bus.addListener(this::setup);
    }
    private void setup(FMLCommonSetupEvent event) {
        new StringTextComponent("ready");
    }
}
""",
        encoding="utf-8",
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", default=ROUTE_ID)
    parser.add_argument("--work", type=Path, default=None)
    parser.add_argument("--result", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    repo_root = Path(__file__).resolve().parents[3]
    sys.path.insert(0, str(repo_root / "scripts"))
    import zip_consumer

    distribution = args.distribution.resolve(strict=True)
    cli_root = distribution.parent / "cli"
    cli = str(zip_consumer.launcher(cli_root))
    component = zip_consumer.backend(cli_root, args.route)
    producer_sha = _sha256(distribution)
    jdk8 = _resolve_jdk("8", "MODPORTER_JAVA_8_HOME", "MODPORTER_GATE_JAVA_8_HOME", "JAVA_HOME_8_X64")
    exe = "java.exe" if os.name == "nt" else "java"

    cleanup = False
    if args.work is None:
        work = Path(tempfile.mkdtemp(prefix="mp-f1165-1122-smoke-"))
        cleanup = True
    else:
        work = args.work.resolve()
        work.mkdir(parents=True, exist_ok=True)

    try:
        src = args.source.resolve(strict=True) if args.source is not None else work / "src"
        out = work / "out"
        rep = work / "report.md"
        if args.source is None:
            write_fixture(src, repo_root)

        env_cli = os.environ.copy()
        existing_tool_opts = env_cli.get("JAVA_TOOL_OPTIONS", "").strip()
        extra_opts = "-Duser.language=en -Duser.country=US -Dfile.encoding=UTF-8"
        env_cli["JAVA_TOOL_OPTIONS"] = f"{existing_tool_opts} {extra_opts}".strip()
        port_cmd = [
            cli, "port",
            "--src", str(src), "--out", str(out),
            "--from", "forge@1.16.5", "--to", "forge@1.12.2",
            "--experimental", "--report", str(rep),
        ]
        res = subprocess.run(
            port_cmd,
            env=env_cli, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=1800,
        )
        if res.returncode != 0:
            print(res.stdout)
            print(res.stderr, file=sys.stderr)
            return res.returncode

        report_text = rep.read_text(encoding="utf-8")
        if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
            raise RuntimeError(f"Port report recorded errors in {rep}")

        if not (out / "src/main/resources/mcmod.info").is_file():
            raise RuntimeError("Missing generated src/main/resources/mcmod.info")
        if (out / "src/main/resources/META-INF/mods.toml").exists():
            raise RuntimeError("Residual src/main/resources/META-INF/mods.toml was not removed")
        if args.source is None:
            if not (out / "src/main/resources/assets/smoke1165/lang/en_us.lang").is_file():
                raise RuntimeError("Missing backported en_us.lang in smoke fixture")
            if not (out / "src/main/resources/assets/smoke1165/recipes/probe.json").is_file():
                raise RuntimeError("Missing relocated probe.json recipe in smoke fixture")

        rule_scope = repo_root / "scripts/verify_forge1122_backport_rule_scope.py"
        if rule_scope.is_file():
            subprocess.run(
                [sys.executable, "-B", str(rule_scope), "--repo", str(repo_root),
                 "--jar", str(component), "--upstream", str(src), "--converted", str(out)],
                check=True, timeout=300,
            )

        # Build converted Forge 1.12.2 fixture on JDK 8 with isolated Gradle 4.9 home
        env8 = os.environ.copy()
        env8["JAVA_HOME"] = str(jdk8)
        env8["PATH"] = f"{jdk8 / 'bin'}{os.pathsep}{env8.get('PATH', '')}"
        existing_tool_opts8 = env8.get("JAVA_TOOL_OPTIONS", "").strip()
        env8["JAVA_TOOL_OPTIONS"] = f"{existing_tool_opts8} {extra_opts}".strip()
        env8.setdefault("GRADLE_OPTS", "-Xmx2g")
        gradle_home = args.gradle_home.resolve() if args.gradle_home is not None else (work / "gradle-4")
        gradle_home.mkdir(parents=True, exist_ok=True)
        if args.gradle_home is None:
            caller_gradle = Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle")))
            caller_init = caller_gradle / "init.d"
            if caller_init.is_dir():
                dst_init = gradle_home / "init.d"
                dst_init.mkdir(parents=True, exist_ok=True)
                for script in sorted(caller_init.glob("*.gradle")):
                    if script.is_file():
                        shutil.copy2(script, dst_init / script.name)
        env8["GRADLE_USER_HOME"] = str(gradle_home)
        subprocess.run(
            [
                str(jdk8 / "bin" / exe), "-Xmx2g",
                "-cp", str(out / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain", "jar",
                "--no-daemon", "--max-workers=3", "--console=plain",
            ],
            cwd=str(out), env=env8, check=True, timeout=1800,
        )
        libs = out / "build/libs"
        excluded_suffixes = ("-sources.jar", "-javadoc.jar", "-dev.jar", "-deobf.jar", "-api.jar")
        built_jars = [p for p in sorted(libs.glob("*.jar")) if p.is_file() and not p.name.endswith(excluded_suffixes)]
        if not built_jars or not all(zipfile.is_zipfile(b) for b in built_jars):
            raise RuntimeError(f"Missing or invalid Forge 1.12.2 JAR under {libs}")
        if args.source is None:
            with zipfile.ZipFile(built_jars[0]) as zf:
                bridge_bytes = zf.read("com/example/smoke1165/Smoke1165Mod$ModPorterRegistryBridge.class")
                if b"func_77625_d" not in bridge_bytes or b"func_77637_a" not in bridge_bytes:
                    raise RuntimeError(
                        f"Built Forge 1.12.2 JAR {built_jars[0].name} is NOT SRG-reobfuscated (missing func_77625_d/func_77637_a)"
                    )

        receipt = {
            "smoke": ROUTE_ID,
            "passed": True,
            "producer": producer_sha,
            "report": rep.relative_to(work).as_posix(),
            "project": out.relative_to(work).as_posix(),
            "built": [p.relative_to(work).as_posix() for p in built_jars],
        }
        if args.result is not None:
            args.result.parent.mkdir(parents=True, exist_ok=True)
            args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(receipt))
        return 0
    finally:
        if cleanup and work.exists():
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
