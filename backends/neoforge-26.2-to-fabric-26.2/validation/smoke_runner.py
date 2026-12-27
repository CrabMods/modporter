"""Standalone package smoke. Run only in a prepared JVM build lane."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[3]
ROUTE = "neoforge-26.2-to-fabric-26.2"
SPEC = json.loads((Path(__file__).resolve().parents[1] / "component.json").read_bytes())
SOURCE, TARGET = SPEC["profiles"]
API = "0.161.0+26.2"


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8", newline="\n") as stream:
        stream.write(text)


def project(root, profile):
    version = profile["gradleVersion"]
    wrapper = root / "gradle/wrapper"
    write(wrapper / "gradle-wrapper.properties",
          f"distributionUrl=https\\://services.gradle.org/distributions/gradle-{version}-bin.zip\n"
          f"distributionSha256Sum={profile['gradleDistributionSha256']}\n"
          "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n"
          "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n")
    shutil.copy2(ROOT / "gradle/wrapper/gradle-wrapper.jar", wrapper)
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
    write(src / "Probe.java", """package probe;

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

    public Probe(IEventBus bus) {
        ITEMS.register(bus);
        NeoForge.EVENT_BUS.addListener(this::onStarted);
    }

    private void onStarted(ServerStartedEvent event) {
        if (event.getServer() == null || GEM.get() == null) throw new AssertionError();
    }
}
""")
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
    public static void tick(ClientTickEvent.Post event) {}
}
""")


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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("jar", "work", "result"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    digest = sha(jar)
    work = args.work.resolve()
    source, target, out = work / "source", work / "target-sdk", work / "ported"
    if any(p.exists() for p in (source, target, out, args.result)):
        raise FileExistsError("Smoke requires fresh output directories")
    project(source, SOURCE)
    project(target, TARGET)
    lock = work / "sdk-lock.json"
    write(lock, json.dumps({"schema": "modporter.sdk-pair.v1", "route": ROUTE,
                            **capture(source, work, "source"), **capture(target, work, "target")}))
    report, rules = work / "report.md", work / "rules.json"
    subprocess.run([jdk(21), "-jar", jar, "port", "--experimental", "--offline", "--sdk-lock", lock,
                    "--src", source, "--out", out, "--from", SOURCE["platform"], "--to", TARGET["platform"],
                    "--report", report, "--rule-report", rules], check=True)
    ledger = json.loads(rules.read_bytes())
    if ledger["route"] != ROUTE or ledger["dryRun"] or not ledger["passes"] or any(
            row["status"] != "ran" or any(row[k] for k in ("errors", "skipped", "refusals", "fallbacks"))
            for row in ledger["passes"]):
        raise ValueError("Incomplete port or unexpected rule outcomes")
    build(out, "jar")
    built = [p for p in (out / "build/libs").glob("*.jar") if not p.name.endswith(("-sources.jar", "-javadoc.jar"))]
    if len(built) != 1 or sha(jar) != digest:
        raise ValueError("Ambiguous smoke build or changed producer")
    with zipfile.ZipFile(built[0]) as archive:
        names = set(archive.namelist())
        metadata = json.loads(archive.read("fabric.mod.json"))
        expected = {"main": ["probe.ProbeFabricModInitializer", "probe.CommandsHookFabricSubscriber"],
                    "client": ["probe.ClientFabricSubscriber"]}
        if metadata["entrypoints"] != expected or "META-INF/neoforge.mods.toml" in names or any(
                owner.replace(".", "/") + ".class" not in names for group in expected.values() for owner in group):
            raise ValueError("Unexpected Fabric entrypoints or residual NeoForge descriptor")
    write(args.result, json.dumps({"passed": True, "producer": digest, "sdkLock": sha(lock),
          "report": report.name, "ruleReport": rules.name, "project": out.name,
          "built": [built[0].relative_to(work).as_posix()]}, indent=2) + "\n")


if __name__ == "__main__":
    main()
