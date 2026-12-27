"""Standalone component smoke. Run only inside the prepared Linux verification workspace."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.17.1-to-fabric-1.16.5"
ROOT = Path(__file__).resolve().parents[3]
GRADLE_SHA = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
VERSIONS = (("1.17.1", "1.17.1+build.65", 16), ("1.16.5", "1.16.5+build.1", 8))


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fixture(folder, mc, yarn, release):
    wrapper = folder / "gradle/wrapper"
    wrapper.mkdir(parents=True)
    shutil.copyfile(ROOT / "gradle/wrapper/gradle-wrapper.jar", wrapper / "gradle-wrapper.jar")
    (wrapper / "gradle-wrapper.properties").write_text(
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        f"distributionSha256Sum={GRADLE_SHA}\n", encoding="utf-8")
    (folder / "settings.gradle").write_text("""pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        mavenCentral()
        gradlePluginPortal()
    }
}
rootProject.name = 'fabric-backport-smoke'
""", encoding="utf-8")
    (folder / "gradle.properties").write_text(
        f"minecraft_version={mc}\nyarn_mappings={yarn}\nloader_version=0.16.10\n", encoding="utf-8")
    (folder / "build.gradle").write_text("""plugins {
    id 'fabric-loom' version '1.8.13'
}
version = project.mod_version
repositories { mavenCentral() }
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
}
tasks.withType(JavaCompile).configureEach {
    options.release = %d
}
""" % release, encoding="utf-8")
    with (folder / "gradle.properties").open("a", encoding="utf-8") as props:
        props.write("mod_version=1.0.0\n")
    if release == 16:
        resources = folder / "src/main/resources"
        resources.mkdir(parents=True)
        (resources / "fabric.mod.json").write_text(json.dumps(dict(
            schemaVersion=1, id="backport_smoke", version="1.0.0",
            entrypoints={"main": ["example.Probe"]},
            depends={"minecraft": "1.17.1", "java": ">=16", "fabricloader": ">=0.16.10"}
        )), encoding="utf-8")
        (resources / "pack.mcmeta").write_text(
            '{"pack":{"pack_format":7,"description":"Backport probe"}}', encoding="utf-8")
        package = folder / "src/main/java/example"
        package.mkdir(parents=True)
        (package / "Probe.java").write_text("""package example;
import net.fabricmc.api.ModInitializer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import java.util.Objects;
public class Probe implements ModInitializer {
    public void onInitialize() {}
    public NbtCompound tag(ItemStack stack) {
        return Objects.requireNonNullElse(stack.getNbt(), new NbtCompound());
    }
}
""", encoding="utf-8")


def java(major):
    return (Path(os.environ[f"MODPORTER_GATE_JAVA_{major}_HOME"]) / "bin" /
            ("java.exe" if os.name == "nt" else "java")).resolve(strict=True)


def gradle(folder, *tasks):
    launcher = java(17)
    subprocess.run([launcher, "-cp", "gradle/wrapper/gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                    "--no-daemon", "--max-workers=3", "--console=plain", *tasks],
                   cwd=folder, env={**os.environ, "JAVA_HOME": str(launcher.parent.parent)}, check=True)


def export(work, label, folder, versions):
    fixture(folder, *versions)
    # An init script on the disposable fixture keeps export tasks out of the migration input.
    init = work / "export.gradle"
    if not init.exists():
        init.write_text("""allprojects {
    afterEvaluate { p ->
        p.tasks.register('exportNamedClasspath') {
            dependsOn p.tasks.named('compileJava')
            doLast {
                def yarn = p.dependencies.create("net.fabricmc:yarn:${p.yarn_mappings}:v2")
                def archive = p.configurations.detachedConfiguration(yarn).singleFile
                def files = p.configurations.compileClasspath.files + [archive]
                p.file('build/export.json').text = groovy.json.JsonOutput.toJson(files.collect { it.absolutePath })
            }
        }
    }
}
""", encoding="utf-8")
    gradle(folder, "-I", init, "exportNamedClasspath")
    named, libraries = [], []
    for index, raw in enumerate(json.loads((folder / "build/export.json").read_text(encoding="utf-8"))):
        path = Path(raw).resolve(strict=True)
        with zipfile.ZipFile(path) as jar:
            bucket = named if "net/minecraft/item/ItemStack.class" in jar.namelist() else libraries
        copy = work / "sdk" / label / str(index) / path.name
        copy.parent.mkdir(parents=True)
        shutil.copyfile(path, copy)
        bucket.append({"path": copy.relative_to(work).as_posix(), "sha256": digest(copy)})
    if len(named) != 1:
        raise ValueError(f"Expected one named Minecraft SDK for {versions[0]}")
    return {label: named[0], label + "Classpath": libraries}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--route", choices=[ROUTE], required=True)
    for name in ("work", "result", "jar"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    work = args.work.resolve(strict=True)
    src, out, report = work / "source", work / "ported", work / "report.md"
    producer = digest(args.jar)
    lock = {"schema": "modporter.sdk-pair.v1", "route": ROUTE}
    lock.update(export(work, "source", src, VERSIONS[0]))
    lock.update(export(work, "target", work / "target", VERSIONS[1]))
    sdk = work / "sdk-lock.json"
    sdk.write_text(json.dumps(lock), encoding="utf-8")
    subprocess.run([java(21), "-jar", args.jar.resolve(), "port", "--src", src, "--out", out,
                    "--from", "fabric@1.17.1", "--to", "fabric@1.16.5", "--experimental",
                    "--offline", "--sdk-lock", sdk, "--report", report], check=True)
    text = report.read_text(encoding="utf-8")
    if any(f"**Total {metric}**: 0" not in text for metric in ("errors", "skipped")):
        raise ValueError("Incomplete or refused conversion")
    gradle(out, "remapJar")
    built = [path for path in (out / "build/libs").glob("*.jar")
             if not path.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    if len(built) != 1 or digest(args.jar) != producer:
        raise ValueError("Ambiguous production output or changed producer")
    with zipfile.ZipFile(built[0]) as archive:
        metadata = json.loads(archive.read("fabric.mod.json"))
        if (metadata["depends"]["minecraft"] != "1.16.5" or metadata["depends"]["java"] != ">=8"
                or json.loads(archive.read("pack.mcmeta"))["pack"]["pack_format"] != 6
                or int.from_bytes(archive.read("example/Probe.class")[6:8], "big") != 52):
            raise ValueError("Wrong platform, pack format or class release in remapped mod")
    with args.result.open("x", encoding="utf-8") as receipt:
        json.dump(dict(passed=True, producer=producer, sdkLock=digest(sdk), report=report.name, project=out.name,
                       built=[built[0].relative_to(work).as_posix()]), receipt)


if __name__ == "__main__":
    main()
