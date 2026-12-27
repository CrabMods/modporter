"""Component smoke runner for the neoforge-26.1.2-to-fabric-26.1.2 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
from target_members import parse_class

ROUTE_ID = "neoforge-26.1.2-to-fabric-26.1.2"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokeneo2612"
    res_dir = src_dir / "src" / "main" / "resources" / "META-INF"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n"
        "distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }\n"
        "        gradlePluginPortal()\n"
        "        mavenCentral()\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smokeneo2612'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.1.2\n"
        "neo_version=26.1.2.126\n"
        "mod_group_id=com.example.smokeneo2612\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'java'
    id 'net.neoforged.moddev' version '2.0.148'
}
group = project.mod_group_id
version = project.mod_version
java.toolchain.languageVersion = JavaLanguageVersion.of(25)
neoForge {
    version = project.neo_version
    mods {
        smokeneo2612 {
            sourceSet(sourceSets.main)
        }
    }
}
tasks.withType(JavaCompile).configureEach {
    options.encoding = 'UTF-8'
    options.release = 25
}
""",
        encoding="utf-8",
    )
    (res_dir / "neoforge.mods.toml").write_text(
        """license = "MIT"

[[mods]]
modId = "smokeneo2612"
version = "${mod_version}"
displayName = "Smoke NeoForge 26.1.2"
authors = "ModPorter"
description = '''
Cross-loader reverse smoke fixture.
'''

[[dependencies.smokeneo2612]]
modId = "neoforge"
type = "required"
versionRange = "[26.1.2.126,)"
ordering = "NONE"
side = "BOTH"

[[dependencies.smokeneo2612]]
modId = "minecraft"
type = "required"
versionRange = "[26.1.2]"
ordering = "NONE"
side = "BOTH"
""",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeNeo2612Mod.java").write_text(
        """package com.example.smokeneo2612;

import net.minecraft.commands.Commands;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod("smokeneo2612")
public class SmokeNeo2612Mod {
    public static final String MOD_ID = "smokeneo2612";
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    public static final DeferredItem<Item> SMOKE_GEM = ITEMS.registerSimpleItem("smoke_gem");

    public SmokeNeo2612Mod(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
        modEventBus.addListener(this::onCommonSetup);
        modEventBus.addListener(this::onBuildTabs);

        boolean isClient = FMLLoader.getCurrent().getDist() == Dist.CLIENT;
        boolean loaded = ModList.get().isLoaded(MOD_ID);
        if (FMLPaths.CONFIGDIR.get() == null) {
            throw new IllegalStateException("missing config dir");
        }

        NeoForge.EVENT_BUS.addListener((ServerStartedEvent ev) -> {
            if (isClient && loaded && ev.getServer() == null) {
                throw new IllegalStateException("unreachable");
            }
        });
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post ev) -> {});
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent ev) -> {
            ev.getDispatcher().register(Commands.literal("smokeneo2612"));
        });
        NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock ev) -> {
            if (ev.getPos() == null) {
                ev.setCanceled(true);
                ev.setCancellationResult(InteractionResult.FAIL);
            }
        });
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {});
    }

    private void onBuildTabs(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            event.accept(SMOKE_GEM);
        }
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeNeo2612Client.java").write_text(
        """package com.example.smokeneo2612;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

@EventBusSubscriber(modid = "smokeneo2612", value = Dist.CLIENT)
public class SmokeNeo2612Client {
    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {});
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {}
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "ShadowedOwnerControl.java").write_text(
        """package com.example.smokeneo2612;

public class ShadowedOwnerControl {
    static class ModList {
        static ModList get() { return new ModList(); }
        boolean isLoaded(String id) { return "user".equals(id); }
    }

    public boolean checkUserLoader() {
        // ModList.get().isLoaded("comment")
        return ModList.get().isLoaded("user");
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


def _cli_env(base_env: dict[str, str], jdk_home: Path) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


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
        "static class ModList {",
        '// ModList.get().isLoaded("comment")',
        'return ModList.get().isLoaded("user");',
    ):
        if needle not in text:
            raise RuntimeError(f"ShadowedOwnerControl corrupted; missing {needle!r}:\n{text}")
    if "FabricLoader" in text:
        raise RuntimeError(f"ShadowedOwnerControl erroneously rewrote shadowed ModList to FabricLoader:\n{text}")


def _payload_contract(project: Path, source: Path) -> tuple[dict, set[str]]:
    """Capture the converted descriptor and original mod classes before executing the target build."""
    metadata = json.loads((project / "src/main/resources/fabric.mod.json").read_text(encoding="utf-8"))
    entries = metadata.get("entrypoints")
    if not isinstance(entries, dict) or not entries or not any(k in entries for k in ("main", "client", "server")):
        raise RuntimeError("Missing generated Fabric entrypoints")
    if not re.fullmatch(r"[a-z][a-z0-9_-]{1,63}", metadata.get("id", "")):
        raise RuntimeError("Invalid generated mod identity")
    required = set()
    for group in entries.values():
        if not isinstance(group, list) or not group:
            raise RuntimeError("Invalid Fabric entrypoint group")
        for name in group:
            if not isinstance(name, str) or not re.fullmatch(r"[\w$]+(?:\.[\w$]+)*", name):
                raise RuntimeError("Unproven Fabric entrypoint class")
            required.add(name.replace(".", "/") + ".class")
    for root in (source / "src/main/java", source / "src/client/java"):
        for java in root.rglob("*.java"):
            text = java.read_text(encoding="utf-8")
            # A proven unreachable datagen subscriber may have been retired. @Mod classes may not.
            if re.search(r"@(?:net\.neoforged\.fml\.common\.)?Mod\s*\(", text) or (
                re.search(r"@(?:net\.neoforged\.fml\.common\.)?EventBusSubscriber\b", text)
                and (project / java.relative_to(source)).is_file()
            ):
                package = re.search(r"(?m)^\s*package\s+([\w.]+)\s*;", text)
                prefix = package[1].replace(".", "/") + "/" if package else ""
                required.add(prefix + java.stem + ".class")
    return metadata, required


def _verify_payload(zf: zipfile.ZipFile, metadata: dict, required: set[str]) -> None:
    names = set(zf.namelist())
    if len(names) != len(zf.namelist()) or "fabric.mod.json" not in names:
        raise RuntimeError("Missing or ambiguous Fabric descriptor")
    if names.intersection({"META-INF/neoforge.mods.toml", "META-INF/mods.toml", "META-INF/accesstransformer.cfg"}):
        raise RuntimeError("Fabric payload contains retired loader metadata")
    built = json.loads(zf.read("fabric.mod.json"))
    if built.get("schemaVersion") != 1 or not built.get("version") or "${" in built["version"]:
        raise RuntimeError("Invalid or unresolved Fabric loader metadata")
    for key in ("id", "entrypoints", "depends", "breaks", "mixins", "accessWidener"):
        if built.get(key) != metadata.get(key):
            raise RuntimeError(f"Built Fabric descriptor changed {key}")
    depends = built.get("depends")
    if not isinstance(depends, dict) or not all(depends.get(k) for k in ("fabricloader", "fabric-api", "minecraft", "java")):
        raise RuntimeError("Incomplete Fabric loader dependencies")
    hooks = {
        "main": ("ModInitializer", "onInitialize"),
        "client": ("ClientModInitializer", "onInitializeClient"),
        "server": ("DedicatedServerModInitializer", "onInitializeServer"),
    }
    for name in required:
        if name not in names:
            raise RuntimeError(f"Missing required class {name}")
        try:
            owner, members, parents = parse_class(zf.read(name))
        except (ValueError, IndexError, TypeError, struct.error) as exc:
            raise RuntimeError(f"Invalid class payload {name}") from exc
        if owner != name.removesuffix(".class"):
            raise RuntimeError(f"Class identity mismatch for {name}")
        for group, (interface, method) in hooks.items():
            if owner.replace("/", ".") not in built["entrypoints"].get(group, []):
                continue
            if ("net/fabricmc/api/" + interface, "implements") not in parents or not any(
                kind == "M" and member == method and desc == "()V" and flags & 0x409 == 1
                for kind, member, desc, flags, _ in members
            ):
                raise RuntimeError(f"Missing Fabric {group} initializer on {name}")
    resources = list(built.get("mixins", []))
    if "accessWidener" in built:
        resources.append(built["accessWidener"])
    if any(name not in names or not zf.read(name).strip() for name in resources):
        raise RuntimeError("Missing Fabric Mixin or access widener payload")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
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
    jar_path = args.jar.resolve(strict=True)
    producer_sha = _sha256(jar_path)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    cli_java_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_NEO2FABRIC2612_GRADLE_HOME"])
        if os.environ.get("MODPORTER_NEO2FABRIC2612_GRADLE_HOME", "").strip()
        else (
            Path(os.environ["GRADLE_USER_HOME"])
            if os.environ.get("GRADLE_USER_HOME", "").strip()
            else work / "gradle-user"
        )
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_NEO2FABRIC2612_SDK_LOCK"])
        if os.environ.get("MODPORTER_NEO2FABRIC2612_SDK_LOCK", "").strip()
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
        extra_tc = [f"-Porg.gradle.java.installations.paths={cli_java_home},{jdk25_home}"]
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
                *extra_tc,
                "--console=plain",
            ],
            cwd=str(input_dir),
            env=src_env,
            check=True,
        )

    subprocess.run(
        [
            _java_exe(cli_java_home), "-jar", str(jar_path), "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "neoforge@26.1.2", "--to", "fabric@26.1.2",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
            "--rule-report", str(rule_report_path),
        ],
        env=_cli_env(os.environ, cli_java_home),
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError("Port report recorded errors or skipped inputs")

    if not args.source:
        _verify_shadowed_control(
            ported_dir / "src/main/java/com/example/smokeneo2612/ShadowedOwnerControl.java"
        )

    metadata, required = _payload_contract(ported_dir, input_dir)
    if not args.source:
        required.update({
            "com/example/smokeneo2612/SmokeNeo2612Mod.class",
            "com/example/smokeneo2612/SmokeNeo2612Client.class",
            "com/example/smokeneo2612/ShadowedOwnerControl.class",
            "com/example/smokeneo2612/modporter_fabric/ModporterFabricBootstrap.class",
            "com/example/smokeneo2612/modporter_fabric/ModporterFabricClientBootstrap.class",
            "com/example/smokeneo2612/modporter_fabric/ModporterFabricRegistry.class",
            "com/example/smokeneo2612/modporter_fabric/ModporterFabricEvents.class",
        })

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
    for built in built_jars:
        with zipfile.ZipFile(built) as archive:
            _verify_payload(archive, metadata, required)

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
                "requiredClasses": sorted(required),
                "fixtureOnlyChecksSkipped": ["shadowedOwner", "syntheticClasses"] if args.source else [],
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
