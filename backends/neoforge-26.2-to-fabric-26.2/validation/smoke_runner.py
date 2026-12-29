"""Standalone package smoke. Run only in a prepared JVM build lane."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[3]
ROUTE = "neoforge-26.2-to-fabric-26.2"
SPEC = json.loads((Path(__file__).resolve().parents[1] / "component.json").read_bytes())
SOURCE, TARGET = SPEC["profiles"]
API = "0.161.0+26.2"
PROBE = "src/main/java/probe/Probe.java"
PREFIX = "neo262-fabric262."
# This fixed probe emits 13 import removals, three source writes, two
# common annotation removals and two common initializers under entrypoint.
COUNTS = {
    "layout": 0, "sdk": 0, "build.loom": 2, "build.properties": 1, "build.wrapper": 1,
    "metadata.fabric-mod-json": 2, "entrypoint": 20, "event.lifecycle": 3,
    "event.client": 4, "event.commands": 3, "registry.items": 5,
    "java.scope": 0, "java.reflection": 0, "validate": 0,
}


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8", newline="\n") as stream:
        stream.write(text)


def project(root, profile, *, early_read=False, launchers=True):
    version = profile["gradleVersion"]
    wrapper = root / "gradle/wrapper"
    write(wrapper / "gradle-wrapper.properties",
          f"distributionUrl=https\\://services.gradle.org/distributions/gradle-{version}-bin.zip\n"
          f"distributionSha256Sum={profile['gradleDistributionSha256']}\n"
          "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n"
          "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n")
    shutil.copy2(ROOT / "gradle/wrapper/gradle-wrapper.jar", wrapper)
    if launchers:
        for script in ("gradlew", "gradlew.bat"):
            shutil.copy2(ROOT / script, root)
    maven = "https://maven.neoforged.net/releases" if profile == SOURCE else "https://maven.fabricmc.net/"
    write(root / "settings.gradle", "pluginManagement { repositories {\n"
          f"    maven {{ url = uri('{maven}') }}\n"
          "    gradlePluginPortal()\n    mavenCentral()\n} }\nrootProject.name = 'portcheck'\n")
    plugin = f"id '{profile['buildPlugin']}' version '{profile['buildPluginVersion']}'"
    configuration = ("neoForge { version = project.neo_version }\n" if profile == SOURCE else
                     "dependencies {\n    minecraft 'com.mojang:minecraft:26.2'\n"
                     f"    implementation 'net.fabricmc:fabric-loader:{TARGET['loaderVersion']}'\n"
                     f"    implementation 'net.fabricmc.fabric-api:fabric-api:{API}'\n}}\n")
    write(root / "build.gradle", "plugins {\n    id 'java'\n    " + plugin + "\n}\n"
          "group = 'probe'\nversion = '1.0.0'\n"
          "java.toolchain.languageVersion = JavaLanguageVersion.of(25)\n" + configuration)
    if profile == TARGET:
        write(root / "src/main/java/probe/Target.java", "package probe; class Target {}\n")
        return
    write(root / "gradle.properties", f"minecraft_version=26.2\nneo_version={SOURCE['loaderVersion']}\n")
    write(root / "src/main/resources/META-INF/neoforge.mods.toml", """license="MIT"
[[mods]]
modId="portcheck"
version="1.0.0"
displayName="Port check"
[[dependencies.portcheck]]
modId="minecraft"
type="required"
versionRange="[26.2]"
""")
    src = root / "src/main/java/probe"
    probe = """package probe;

import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod("portcheck")
public final class Probe {
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("portcheck");
    private static final DeferredItem<Item> GEM = ITEMS.registerSimpleItem("gem");
    private Item observed;

    public Probe(IEventBus bus) {
        ITEMS.register(bus);
        NeoForge.EVENT_BUS.addListener(this::onStarted);
    }

    private Item item() { return GEM.get(); }

    private void onStarted(ServerStartedEvent event) {
        observed = item();
        if (event.getServer() == null || observed == null) throw new AssertionError();
    }
}
"""
    if early_read:
        probe = probe.replace("ITEMS.register(bus);", "ITEMS.register(bus);\n        observed = item();")
    write(root / PROBE, probe)
    write(src / "CommandsHook.java", """package probe;

import net.minecraft.commands.Commands;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@EventBusSubscriber(modid = "portcheck")
public final class CommandsHook {
    public CommandsHook() { throw new AssertionError("Static registration only"); }

    @SubscribeEvent
    public static void registerCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("portcheck"));
    }
}
""")
    write(src / "Client.java", """package probe;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

@EventBusSubscriber(modid = "portcheck", value = Dist.CLIENT)
public final class Client {
    public Client() { throw new AssertionError("Static registration only"); }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) { ticks++; }
    private static int ticks;
}
""")


def verify_ledger(ledger, *, early_read=False):
    if (ledger["route"] != ROUTE or ledger["dryRun"] is not False or len(ledger["passes"]) != 1):
        raise ValueError("Expected one applied migration pass")
    row = ledger["passes"][0]
    if (row["pass"] != "NeoForge 26.2 to Fabric 26.2" or row["status"] != "ran"
            or any(row[k] != [] for k in ("errors", "skipped", "fallbacks"))):
        raise ValueError("Incomplete port or unexpected rule outcomes")
    refusals = row["refusals"]
    registry = PREFIX + "registry.items"
    if early_read:
        if (len(refusals) != 1 or refusals[0]["ruleId"] != registry or refusals[0]["file"] != PROBE
                or not refusals[0]["reason"].strip() or refusals[0]["line"] <= 0):
            raise ValueError("Missing explicit pre-event registry refusal")
    elif refusals != []:
        raise ValueError("Unexpected refusal")
    rules = {rule["ruleId"]: rule for rule in row["rules"]}
    if len(rules) != len(row["rules"]) or rules.keys() != {PREFIX + name for name in COUNTS}:
        raise ValueError("Unexpected, missing or duplicate rule IDs")
    for name, count in COUNTS.items():
        rule = rules[PREFIX + name]
        matched = 0 if early_read else count
        counts = {"changes": matched, "accepted": matched, "hiddenChanges": 0,
                  "refused": int(early_read and rule["ruleId"] == registry), "fallbacks": 0}
        if rule["registered"] is not True or any(type(rule[k]) is not int or rule[k] != v for k, v in counts.items()):
            raise ValueError(f"Unexpected outcomes for {name}")


# Compare whole fixture sources, including enclosing methods. A comment, dead
# branch or unrelated method containing the right call is not a positive match.
EXPECTED_SOURCES = {
    "Probe": """package probe;
import net.minecraft.world.item.Item;
public final class Probe {
    private static net.minecraft.world.item.Item GEM;
    private Item observed;
    public Probe() {
        net.minecraft.resources.ResourceKey<net.minecraft.world.item.Item> mpKey_GEM = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath("portcheck", "gem"));
        GEM = net.minecraft.core.Registry.register(net.minecraft.core.registries.BuiltInRegistries.ITEM, mpKey_GEM, new net.minecraft.world.item.Item(new net.minecraft.world.item.Item.Properties().setId(mpKey_GEM)));
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.register(this::onStarted);
    }
    private Item item() { return GEM; }
    private void onStarted(net.minecraft.server.MinecraftServer event) {
        observed = item();
        if (event == null || observed == null) throw new AssertionError();
    }
}""",
    "CommandsHook": """package probe;
import net.minecraft.commands.Commands;
public final class CommandsHook {
    public CommandsHook() { throw new AssertionError("Static registration only"); }
    public static void registerCommands(com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack> event, net.minecraft.commands.CommandBuildContext mpBuildContext, net.minecraft.commands.Commands.CommandSelection mpSelection) {
        event.register(Commands.literal("portcheck"));
    }
}""",
    "Client": """package probe;
public final class Client {
    public Client() { throw new AssertionError("Static registration only"); }
    public static void tick(net.minecraft.client.Minecraft event) { ticks++; }
    private static int ticks;
}""",
    "ProbeFabricModInitializer": """package probe;
public final class ProbeFabricModInitializer implements net.fabricmc.api.ModInitializer {
    @Override
    public void onInitialize() {
        new Probe();
    }
}""",
    "CommandsHookFabricSubscriber": """package probe;
public final class CommandsHookFabricSubscriber implements net.fabricmc.api.ModInitializer {
    @Override
    public void onInitialize() {
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register(CommandsHook::registerCommands);
    }
}""",
    "ClientFabricSubscriber": """package probe;
public final class ClientFabricSubscriber implements net.fabricmc.api.ClientModInitializer {
    @Override
    public void onInitializeClient() {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(Client::tick);
    }
}""",
}


def verify_sources(root):
    def lines(text):
        return [line.strip() for line in text.splitlines() if line.strip()]

    for name, expected in EXPECTED_SOURCES.items():
        code = (root / "src/main/java/probe" / (name + ".java")).read_text(encoding="utf-8")
        if lines(code) != lines(expected):
            raise ValueError(f"Incorrect generated registration or handler in {name}")


def jdk(major):
    home = Path(os.environ[f"MODPORTER_JAVA_{major}_HOME"]).resolve(strict=True)
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def build(root, *tasks):
    exe = jdk(25)
    env = dict(os.environ, JAVA_HOME=str(exe.parent.parent))
    subprocess.run([exe, "-cp", root / "gradle/wrapper/gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                    "--no-daemon", "--max-workers=2", "--console=plain", *tasks], cwd=root, env=env, check=True)


def capture(root, work, key):
    # Export the exact compile classpath, never an arbitrary JAR from a shared cache.
    init = work / (key + ".gradle")
    write(init, """gradle.projectsEvaluated {
    def p = gradle.rootProject
    p.tasks.register('exportSmokeSdk') {
        dependsOn p.tasks.named('compileJava')
        doLast {
            def cp = p.configurations.compileClasspath.files.collect { it.absolutePath }
            p.file('build/sdk.json').setText(groovy.json.JsonOutput.toJson(cp), 'UTF-8')
        }
    }
}
""")
    build(root, "--init-script", init, "exportSmokeSdk")
    main, libs = [], []
    for i, name in enumerate(json.loads((root / "build/sdk.json").read_bytes())):
        path = Path(name)
        if path.suffix != ".jar":
            raise ValueError(f"Non-JAR compile input {path}")
        with zipfile.ZipFile(path) as archive:
            names = set(archive.namelist())
        game = "net/minecraft/resources/Identifier.class" in names
        # Only direct compile-time owners belong here. Including the aggregate
        # Fabric API distribution alongside its Gradle modules duplicates their classes.
        if not game and not any(n.endswith(".class") and n.startswith(("net/neoforged/", "net/fabricmc/"))
                                for n in names):
            continue
        copy = work / f"{key}-{i}.jar"
        shutil.copyfile(path, copy)
        (main if game else libs).append({"path": copy.name, "sha256": sha(copy)})
    if len(main) != 1:
        raise ValueError(f"Expected one unobfuscated {key} game JAR, found {len(main)}")
    return {key: main[0], key + "Classpath": libs}


def distribution_args():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for name in ("distribution", "work", "result"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    args = parser.parse_args()
    sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
    import zip_consumer
    archive = args.distribution.resolve(strict=True)
    work = args.work.resolve(strict=True)
    if args.result.resolve().parent != work or args.result.exists():
        raise ValueError("Expected a fresh receipt inside the gate workspace")
    producer = zip_consumer.digest(archive)
    dist = work / "dist"
    cli = zip_consumer.extract(archive, dist, producer)
    zip_consumer.backend(dist, ROUTE)
    cache = Path(os.environ["MODPORTER_SDK_CACHE"]).resolve()
    key = zip_consumer.digest(dist / "components.lock.json")[:16]
    lock = cache / (ROUTE + "-" + key) / "sdk.json"
    if lock.parent.exists() or lock.parent.is_symlink():
        raise ValueError("Expected a cold route SDK cache")
    start, end = (part.replace("-", "@", 1) for part in ROUTE.split("-to-"))
    command = [cli, "port", "--experimental", "--from", start, "--to", end]
    return args, archive, producer, work, command, lock


def offline(command, lock, work):
    import zip_consumer
    checksum = zip_consumer.digest(lock)
    subprocess.run([command[0], "sdk", *command[3:], "--offline"], cwd=work, check=True)
    if zip_consumer.digest(lock) != checksum:
        raise ValueError("Offline reuse changed the prepared SDK")
    return checksum


def main():
    args, archive_path, producer, work, command, lock = distribution_args()
    source, out = work / "source", work / "ported"
    negative, negative_rules = work / "pre-event", work / "pre-event.json"
    if any(p.exists() for p in (source, out, negative, negative_rules, args.result)):
        raise FileExistsError("Smoke requires fresh output directories")
    project(source, SOURCE)
    report, rules = work / "report.md", work / "rules.json"
    subprocess.run([*command, "--src", source, "--out", out,
                    "--report", report, "--rule-report", rules], cwd=work, check=True)
    lock_hash = offline(command, lock, work)
    project(negative, SOURCE, early_read=True)

    def snapshot():
        return {p.relative_to(negative): sha(p) if p.is_file() else None for p in negative.rglob("*")}

    before = snapshot()
    refused = subprocess.run([*command, "--offline", "--src", negative, "--out", negative, "--rule-report", negative_rules], cwd=work)
    if refused.returncode <= 0 or before != snapshot():
        raise ValueError("Pre-event holder read must be refused without writing")
    verify_ledger(json.loads(negative_rules.read_bytes()), early_read=True)
    verify_ledger(json.loads(rules.read_bytes()))
    verify_sources(out)
    build(out, "jar")
    built = [p for p in (out / "build/libs").glob("*.jar") if not p.name.endswith(("-sources.jar", "-javadoc.jar"))]
    if len(built) != 1 or sha(archive_path) != producer or sha(lock) != lock_hash:
        raise ValueError("Ambiguous smoke build or changed producer")
    with zipfile.ZipFile(built[0]) as archive:
        names = set(archive.namelist())
        metadata = json.loads(archive.read("fabric.mod.json"))
        expected = {"main": ["probe.ProbeFabricModInitializer", "probe.CommandsHookFabricSubscriber"],
                    "client": ["probe.ClientFabricSubscriber"]}
        if metadata["entrypoints"] != expected or "META-INF/neoforge.mods.toml" in names or any(
                "probe/" + name + ".class" not in names for name in EXPECTED_SOURCES):
            raise ValueError("Unexpected Fabric entrypoints or residual NeoForge descriptor")
    write(args.result, json.dumps({"passed": True, "producer": producer, "sdkLock": lock_hash,
          "report": report.name, "ruleReport": rules.name, "preEventReport": negative_rules.name, "project": out.name,
          "built": [built[0].relative_to(work).as_posix()]}, indent=2) + "\n")


if __name__ == "__main__":
    main()
