"""Component smoke runner for the fabric-26.1.2-to-neoforge-26.1.2 route."""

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

ROUTE_ID = "fabric-26.1.2-to-neoforge-26.1.2"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric2612"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n"
        "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smokefabric2612'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.1.2\n"
        "loader_version=0.19.5\n"
        "fabric_version=0.155.5+26.1.2\n"
        "maven_group=com.example.smokefabric2612\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.17.21'
}
repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
}
java.sourceCompatibility = JavaVersion.VERSION_25
java.targetCompatibility = JavaVersion.VERSION_25
group = project.maven_group
version = project.mod_version
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    implementation "net.fabricmc:fabric-loader:${project.loader_version}"
    implementation "net.fabricmc.fabric-api:fabric-api:${project.fabric_version}"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 25
}
""",
        encoding="utf-8",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric2612",
                "version": "${mod_version}",
                "name": "Smoke Fabric 26.1.2",
                "description": "Cross-loader smoke fixture.",
                "authors": ["ModPorter"],
                "license": "MIT",
                "environment": "*",
                "entrypoints": {
                    "main": ["com.example.smokefabric2612.SmokeFabric2612Mod"],
                    "client": ["com.example.smokefabric2612.SmokeFabric2612Client"],
                },
                "depends": {"fabricloader": ">=0.19.0", "fabric-api": "*", "minecraft": "26.1.2", "java": ">=25"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric2612Mod.java").write_text(
        """package com.example.smokefabric2612;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.Commands;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;

public class SmokeFabric2612Mod implements ModInitializer {
    public static final String MOD_ID = "smokefabric2612";
    public static final Identifier SMOKE_ITEM_ID = Identifier.fromNamespaceAndPath(MOD_ID, "smoke_token");
    public static final Item SMOKE_ITEM = Registry.register(
        BuiltInRegistries.ITEM,
        SMOKE_ITEM_ID,
        new Item(new Item.Properties().setId(ResourceKey.create(Registries.ITEM, SMOKE_ITEM_ID)))
    );

    @Override
    public void onInitialize() {
        boolean isDev = FabricLoader.getInstance().isDevelopmentEnvironment();
        boolean isClient = FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
        if (FabricLoader.getInstance().getConfigDir() == null) {
            throw new IllegalStateException("missing config dir");
        }
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.INGREDIENTS).register(entries -> {
            entries.accept(SMOKE_ITEM);
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (isDev && isClient && server == null) {
                throw new IllegalStateException("unreachable");
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {});
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("smokefabric2612"));
        });
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric2612Client.java").write_text(
        """package com.example.smokefabric2612;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;

public class SmokeFabric2612Client implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {});
        ItemTooltipCallback.EVENT.register((stack, ctx, type, lines) -> {});
    }
}
""",
        encoding="utf-8",
    )
    # Negative control: shadowed user class named FabricLoader must remain untouched
    (pkg_dir / "ShadowedOwnerControl.java").write_text(
        """package com.example.smokefabric2612;

public class ShadowedOwnerControl {
    static class FabricLoader {
        static FabricLoader getInstance() { return new FabricLoader(); }
        boolean isModLoaded(String id) { return "user".equals(id); }
    }

    public boolean checkUserLoader() {
        // FabricLoader.getInstance().isModLoaded("comment")
        return FabricLoader.getInstance().isModLoaded("user");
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


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _verify_shadowed_control(path: Path) -> None:
    text = path.read_text(encoding="utf-8")
    for needle in (
        "static class FabricLoader {",
        '// FabricLoader.getInstance().isModLoaded("comment")',
        'return FabricLoader.getInstance().isModLoaded("user");',
    ):
        if needle not in text:
            raise RuntimeError(f"ShadowedOwnerControl corrupted; missing {needle!r}:\n{text}")
    if "ModList" in text:
        raise RuntimeError(f"ShadowedOwnerControl erroneously rewrote shadowed FabricLoader to ModList:\n{text}")


def _extract_component_zip(component_zip: Path, dest_dir: Path) -> Path:
    if dest_dir.exists():
        raise FileExistsError(dest_dir)
    dest_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(component_zip) as zf:
        for info in zf.infolist():
            if info.is_dir():
                continue
            rel = Path(info.filename)
            if rel.is_absolute() or ".." in rel.parts:
                raise RuntimeError(f"Unsafe entry in component zip: {info.filename}")
            target = dest_dir / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(zf.read(info))
            mode = (info.external_attr >> 16) & 0o777
            if os.name != "nt" and (mode or info.filename == "modporter"):
                os.chmod(target, mode or 0o755)
    launcher = dest_dir / ("modporter.cmd" if os.name == "nt" else "modporter")
    if not launcher.is_file():
        raise FileNotFoundError(f"Missing CLI launcher in component zip: {launcher}")
    return launcher


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=None)
    parser.add_argument("--component-zip", type=Path, default=None)
    parser.add_argument("--route", required=True)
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
    if bool(args.jar) == bool(args.component_zip):
        raise RuntimeError("Specify exactly one of --jar or --component-zip")
    producer_path = (args.component_zip or args.jar).resolve(strict=True)
    producer_sha = _sha256(producer_path)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    cli_java_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_FABRIC2NEO2612_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FABRIC2NEO2612_GRADLE_HOME", "").strip()
        else (
            Path(os.environ["GRADLE_USER_HOME"])
            if os.environ.get("GRADLE_USER_HOME", "").strip()
            else work / "gradle-user"
        )
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FABRIC2NEO2612_SDK_LOCK"])
        if os.environ.get("MODPORTER_FABRIC2NEO2612_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk25_home, gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    rule_report_path = work / "rule-report.json"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        src_env = _gradle_env(os.environ, jdk25_home, gradle_home)
        subprocess.run(
            [
                _java_exe(jdk25_home),
                "-cp",
                str(input_dir / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "compileJava",
                "--no-daemon",
                "--max-workers=2",
                "-Dorg.gradle.jvmargs=-Xmx4g",
                "--console=plain",
            ],
            cwd=str(input_dir),
            env=src_env,
            check=True,
        )

    cli_env = os.environ.copy()
    cli_env["JAVA_HOME"] = str(cli_java_home)
    cli_env["PATH"] = f"{cli_java_home / 'bin'}{os.pathsep}{cli_env.get('PATH', '')}"
    if args.component_zip is not None:
        launcher = _extract_component_zip(producer_path, work / "component-dist")
        port_cmd = [str(launcher), "port"]
    else:
        port_cmd = [_java_exe(cli_java_home), "-jar", str(producer_path), "port"]

    subprocess.run(
        port_cmd + [
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@26.1.2", "--to", "neoforge@26.1.2",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
            "--rule-report", str(rule_report_path),
        ],
        env=cli_env,
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    if not args.source:
        _verify_shadowed_control(
            ported_dir / "src/main/java/com/example/smokefabric2612/ShadowedOwnerControl.java"
        )

    tgt_env = _gradle_env(os.environ, jdk25_home, gradle_home)
    subprocess.run(
        [
            _java_exe(jdk25_home),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "jar",
            "--no-daemon",
            "--max-workers=2",
            "-Dorg.gradle.jvmargs=-Xmx4g",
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
                "META-INF/neoforge.mods.toml",
                "com/example/smokefabric2612/SmokeFabric2612Mod.class",
                "com/example/smokefabric2612/SmokeFabric2612Client.class",
                "com/example/smokefabric2612/ShadowedOwnerControl.class",
                "com/example/smokefabric2612/modporter_neoforge/ModporterNeoForgeBootstrap.class",
                "com/example/smokefabric2612/modporter_neoforge/ModporterNeoForgeClientBootstrap.class",
                "com/example/smokefabric2612/modporter_neoforge/ModporterNeoForgeRegistry.class",
                "com/example/smokefabric2612/modporter_neoforge/ModporterNeoForgeRuntime.class",
            ):
                if req not in names:
                    raise RuntimeError(f"Built JAR {built_jars[0]} missing expected entry {req}")
            if "fabric.mod.json" in names:
                raise RuntimeError("Built NeoForge JAR still contains retired fabric.mod.json")

    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(
        json.dumps(
            {
                "passed": True,
                "sdkLock": _sha256(sdk_lock),
                "producer": producer_sha,
                "report": report_path.relative_to(work).as_posix(),
                "ruleReport": rule_report_path.relative_to(work).as_posix(),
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
