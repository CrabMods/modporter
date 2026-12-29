"""Component smoke runner for the fabric-26.2-to-neoforge-26.2 route."""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

ROUTE_ID = "fabric-26.2-to-neoforge-26.2"
PREFIX = "fabric262-neo262."
PASSES = (
    "Loader & Fabric API", "Entrypoints & Runtime Bridges",
    "Build, Metadata & AccessWidener", "Strict Validation",
)
OWNERS = (
    {"entrypoint.strip-initializer-interface", "entrypoint.environment-annotation", "loader.fabric-loader",
     "loader.env-type", "build.datagen-cleanup"} | {
        "api." + name for name in (
            "server-lifecycle-events", "array-backed-event", "tick-events", "world-entity-events",
            "connection-events", "command-registration", "creative-tabs", "item-tooltip", "key-mappings",
            "resource-reload", "screen-events", "interaction-events", "networking", "registry-register",
            "loot-tables", "entities", "biome-modifications",
        )
    },
    {"entrypoint.generate-mod-bootstrap", "entrypoint.generate-client-bootstrap", "entrypoint.generate-runtime-bridge"},
    {"build.gradle-wrapper", "build.settings-gradle", "build.moddev-gradle", "build.gradle-properties",
     "metadata.neoforge-mods-toml", "metadata.mixin-config", "accesswidener.to-access-transformer"},
    {"validate.no-residual-fabric-apis", "validate.portable-mixins"},
)
FIXTURE_MINIMUM = {
    "entrypoint.strip-initializer-interface": 2, "loader.fabric-loader": 3, "api.registry-register": 1,
    "api.creative-tabs": 1, "api.server-lifecycle-events": 1, "api.tick-events": 2,
    "api.command-registration": 1, "api.item-tooltip": 1, "entrypoint.generate-client-bootstrap": 1,
    "entrypoint.generate-runtime-bridge": 2, "build.gradle-wrapper": 1, "build.settings-gradle": 1,
    "build.gradle-properties": 3,
}
UNSAFE = re.compile(r"(?i)\b[a-z]:[\\/]|\\\\|(?<![\w.-])(?:/|~/|\.\.[\\/])|"
                    r"%(?:userprofile|appdata|localappdata|homepath)%|\$\{?(?:env:)?(?:home|userprofile)\b|"
                    r"(?:password|secret|credential|token|api[_-]?key)['\"]?\s*[:=]")


def _require(ok: bool, message: str) -> None:
    if not ok:
        raise ValueError(message)


def _safe(value: object) -> None:
    if isinstance(value, str):
        _require(not UNSAFE.search(value), "Unsafe report or receipt")
    elif isinstance(value, dict):
        for key, item in value.items():
            _safe(key)
            _safe(item)
    elif isinstance(value, list):
        for item in value:
            _safe(item)


def _unique(pairs: list[tuple]) -> dict:
    result = dict(pairs)
    _require(len(result) == len(pairs), "Duplicate ledger key")
    return result


def _check_reports(markdown: str, ledger: bytes, fixture: bool) -> None:
    report = json.loads(ledger, object_pairs_hook=_unique)
    _safe(report)
    _safe(markdown)
    _require(type(report["schemaVersion"]) is int and report["schemaVersion"] == 1
             and report["route"] == ROUTE_ID and report["dryRun"] is False, "Wrong route, schema or preview")
    passes = report["passes"]
    _require(isinstance(passes, list) and len(passes) == len(PASSES), "Incomplete pass sequence")
    activity = {}
    total = 0
    for index, (stage, name, owners) in enumerate(zip(passes, PASSES, OWNERS)):
        _require(stage["pass"] == "Fabric 26.2 -> NeoForge 26.2 " + name and stage["status"] == "ran",
                 "Unexpected pass or status")
        _require(all(stage[k] == [] for k in ("errors", "skipped", "refusals", "fallbacks")), "Blocking diagnosis")
        seen = set()
        for row in stage["rules"]:
            key = row["ruleId"].removeprefix(PREFIX)
            _require(row["ruleId"] == PREFIX + key and key not in seen and row["registered"] is True,
                     "Unknown, duplicate or unregistered rule")
            seen.add(key)
            for field in ("changes", "accepted", "hiddenChanges", "refused", "fallbacks"):
                _require(type(row[field]) is int and row[field] >= 0, "Invalid rule count")
            _require(row["hiddenChanges"] == row["refused"] == row["fallbacks"] == 0, "Non-clean rule ledger")
            if row["accepted"] or row["changes"]:
                _require(index == 3 and key in set.union(*OWNERS), "Activity outside the commit gate")
                activity[key] = (row["changes"], row["accepted"])
                total += row["changes"]
        _require(seen == (owners | set(activity) if index == 3 else owners), "Wrong registered rules")
    required = {"build.moddev-gradle": 1, "metadata.neoforge-mods-toml": 1, "entrypoint.generate-mod-bootstrap": 1}
    if fixture:
        required.update(FIXTURE_MINIMUM)
    for key, minimum in required.items():
        _require(min(activity.get(key, (0, 0))) >= minimum, "Missing expected activity for " + key)
    _require(activity.get("validate.no-residual-fabric-apis") == (0, 1), "Missing final validation")
    for key, expected in (("Mode", "APPLIED"), ("Total errors", "0"), ("Total skipped", "0"),
                          ("Total changes", str(total))):
        prefix = f"**{key}**: "
        _require([line for line in markdown.splitlines() if line.startswith(prefix)] == [prefix + expected],
                 "Inconsistent Markdown totals or mode")


def _verify_inputs(jar: Path, lock: Path, expected: tuple[str, str]) -> None:
    _require((_sha256(jar), _sha256(lock)) == expected, "Producer or SDK lock changed during smoke")


def _inspect_artifact(project: Path, fixture: bool) -> tuple[Path, str]:
    jars = _find_built_jars(project)
    _require(len(jars) == 1, "Expected exactly one production JAR")
    jar = jars[0]
    _require(jar.resolve(strict=True) == jar and re.fullmatch(r"[\w.+-]+\.jar", jar.name) is not None,
             "Indirect or unsafe production JAR")
    data = jar.read_bytes()
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        names = set(archive.namelist())
        _require(archive.testzip() is None and len(names) == len(archive.namelist()), "Corrupt or duplicate JAR entry")
        _require("fabric.mod.json" not in names and "META-INF/neoforge.mods.toml" in names
                 and sum(n.endswith("/modporter_neoforge/ModporterNeoForgeBootstrap.class") for n in names) == 1,
                 "Incorrect loader metadata or bootstrap")
        if fixture:
            root = "com/example/smokefabric262/"
            required = {"SmokeFabric262Mod", "SmokeFabric262Client", "ShadowedOwnerControl"} | {
                "modporter_neoforge/ModporterNeoForge" + part
                for part in ("Bootstrap", "ClientBootstrap", "Registry", "Runtime")
            }
            _require(all(root + entry + ".class" in names for entry in required), "Missing fixture classes")
    return jar, hashlib.sha256(data).hexdigest()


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric262"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.4-bin.zip\n"
        "distributionSha256Sum=b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b\n"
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
        "rootProject.name = 'smokefabric262'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.2\n"
        "loader_version=0.20.1\n"
        "fabric_version=0.161.2+26.2\n"
        "maven_group=com.example.smokefabric262\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.20.2'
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
                "id": "smokefabric262",
                "version": "${mod_version}",
                "name": "Smoke Fabric 26.2",
                "description": "Cross-loader smoke fixture.",
                "authors": ["ModPorter"],
                "license": "MIT",
                "environment": "*",
                "entrypoints": {
                    "main": ["com.example.smokefabric262.SmokeFabric262Mod"],
                    "client": ["com.example.smokefabric262.SmokeFabric262Client"],
                },
                "depends": {"fabricloader": ">=0.19.0", "fabric-api": "*", "minecraft": "26.2", "java": ">=25"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric262Mod.java").write_text(
        """package com.example.smokefabric262;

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

public class SmokeFabric262Mod implements ModInitializer {
    public static final String MOD_ID = "smokefabric262";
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
            dispatcher.register(Commands.literal("smokefabric262").executes(ctx -> 1));
        });
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric262Client.java").write_text(
        """package com.example.smokefabric262;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;

public class SmokeFabric262Client implements ClientModInitializer {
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
        """package com.example.smokefabric262;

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
            raise RuntimeError("ShadowedOwnerControl lost a required control")
    if "ModList" in text:
        raise RuntimeError("ShadowedOwnerControl rewrote a project-owned loader")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", default=ROUTE_ID)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--java-21", type=Path, default=None)
    parser.add_argument("--java-25", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)
    sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
    import zip_consumer

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")
    distribution = args.distribution.resolve(strict=True)
    cli_root = distribution.parent / "cli"
    cli = str(zip_consumer.launcher(cli_root))

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_FABRIC2NEO262_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FABRIC2NEO262_GRADLE_HOME", "").strip()
        else (
            Path(os.environ["GRADLE_USER_HOME"])
            if os.environ.get("GRADLE_USER_HOME", "").strip()
            else work / "gradle-user"
        )
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock = zip_consumer.prepared_lock(distribution, args.route)
    producer_sha = _sha256(distribution)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    rule_report_path = work / "rule-report.json"
    _require(not any(os.path.lexists(p) for p in (ported_dir, report_path, rule_report_path, args.result)),
             "Smoke requires fresh output paths")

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

    _require(_sha256(distribution) == producer_sha, "Producer changed before smoke")
    cli_env = os.environ.copy()
    existing_jto = cli_env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing_jto:
        cli_env["JAVA_TOOL_OPTIONS"] = f"{existing_jto} -Duser.language=en -Duser.country=US".strip()

    subprocess.run(
        [
            cli, "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@26.2", "--to", "neoforge@26.2",
            "--experimental",
            "--report", str(report_path),
            "--rule-report", str(rule_report_path),
        ],
        env=cli_env,
        check=True,
    )
    sdk_lock = sdk_lock.resolve(strict=True)
    identity = producer_sha, _sha256(sdk_lock)
    _verify_inputs(distribution, sdk_lock, identity)
    reports = report_path.read_bytes(), rule_report_path.read_bytes()
    _check_reports(reports[0].decode("utf-8"), reports[1], not args.source)

    if not args.source:
        _verify_shadowed_control(
            ported_dir / "src/main/java/com/example/smokefabric262/ShadowedOwnerControl.java"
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
    artifact, digest = _inspect_artifact(ported_dir, not args.source)
    receipt = {
        "passed": True, "route": ROUTE_ID, "sdkLock": identity[1], "producer": identity[0],
        "report": report_path.relative_to(work).as_posix(),
        "ruleReport": rule_report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [artifact.relative_to(work).as_posix()], "artifactSha256": digest,
    }
    _safe(receipt)
    _require(reports == (report_path.read_bytes(), rule_report_path.read_bytes())
             and _sha256(artifact) == digest, "Inspected evidence changed")
    _verify_inputs(distribution, sdk_lock, identity)
    args.result.parent.mkdir(parents=True, exist_ok=True)
    with args.result.open("x", encoding="utf-8") as output:
        output.write(json.dumps(receipt, indent=2) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
