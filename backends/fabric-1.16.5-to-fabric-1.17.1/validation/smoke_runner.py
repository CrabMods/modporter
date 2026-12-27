"""Cold component smoke. Supply a verified pair via FABRIC_1165_SDK_LOCK."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.16.5-to-fabric-1.17.1"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def yarn(lock, side, version):
    matches = [Path(a["path"]).name for a in lock[side + "Classpath"]
               if re.fullmatch("yarn-" + re.escape(version) + r"\+build\.\d+-v2\.jar", Path(a["path"]).name)]
    if len(matches) != 1:
        raise ValueError(f"Expected one Yarn archive for {version}")
    return matches[0][5:-7]


def fixture(root, mappings):
    source = root / "src/main/java/example"
    resources = root / "src/main/resources"
    wrapper = root / "gradle/wrapper"
    for folder in (source, resources, wrapper):
        folder.mkdir(parents=True)
    shutil.copyfile(Path(__file__).resolve().parents[3] / "gradle/wrapper/gradle-wrapper.jar",
                    wrapper / "gradle-wrapper.jar")
    (wrapper / "gradle-wrapper.properties").write_text(
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n",
        encoding="utf8")
    (root / "settings.gradle").write_text("""pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'route-probe'
""", encoding="utf8")
    (root / "gradle.properties").write_text(
        f"minecraft_version=1.16.5\nyarn_mappings={mappings}\nloader_version=0.16.14\n"
        "mod_version=1.0.0\nmaven_group=example\n", encoding="utf8")
    (root / "build.gradle").write_text("""plugins {
    id 'fabric-loom' version '1.8.13'
}
version = project.mod_version
group = project.maven_group
sourceCompatibility = JavaVersion.VERSION_1_8
targetCompatibility = JavaVersion.VERSION_1_8
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
}
tasks.withType(JavaCompile).configureEach { options.release = 8 }
""", encoding="utf8")
    (resources / "fabric.mod.json").write_text(json.dumps({
        "schemaVersion": 1, "id": "route_probe", "version": "1.0.0",
        "entrypoints": {"main": ["example.Probe"]},
        "depends": {"minecraft": "1.16.x", "java": ">=8", "fabricloader": ">=0.16.14"},
    }), encoding="utf8")
    (resources / "pack.mcmeta").write_text('{"pack":{"pack_format":6,"description":"Probe"}}', encoding="utf8")
    (source / "Probe.java").write_text("""package example;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.CompoundTag;

public class Probe implements ModInitializer {
    public void onInitialize() {
        CompoundTag value = new CompoundTag();
        value.putString("config", FabricLoader.getInstance().getConfigDirectory().getName());
    }
}
""", encoding="utf8")


def main():
    parser = argparse.ArgumentParser()
    for name in ("jar", "work", "result"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FABRIC_1165_SDK_LOCK"))
    args = parser.parse_args()
    if not args.sdk_lock:
        parser.error("Supply --sdk-lock or FABRIC_1165_SDK_LOCK for the named SDK pair")
    sdk = args.sdk_lock.resolve(strict=True)
    lock = json.loads(sdk.read_bytes())
    if lock["route"] != ROUTE or lock["schema"] != "modporter.sdk-pair.v1":
        raise ValueError("Wrong SDK pair")
    work = args.work.resolve(strict=True)
    jar = args.jar.resolve(strict=True)
    src, out, report = work / "source", work / "ported", work / "report.md"
    if any(p.exists() for p in (src, out, report, args.result)):
        raise FileExistsError("Component smoke requires fresh output paths")
    fixture(src, yarn(lock, "source", "1.16.5"))
    env = dict(os.environ, JAVA_HOME=os.environ["MODPORTER_GATE_JAVA_17_HOME"])
    exe = "java.exe" if os.name == "nt" else "java"

    def build(directory, task):
        subprocess.run([Path(env["JAVA_HOME"]) / "bin" / exe, "-cp", "gradle/wrapper/gradle-wrapper.jar",
                        "org.gradle.wrapper.GradleWrapperMain", "--no-daemon", "--max-workers=2", task],
                       cwd=directory, env=env, check=True)

    build(src, "compileJava")
    subprocess.run([Path(os.environ["MODPORTER_GATE_JAVA_21_HOME"]) / "bin" / exe, "-jar", jar, "port",
                    "--src", src, "--out", out, "--experimental", "--offline", "--sdk-lock", sdk,
                    "--from", "fabric@1.16.5", "--to", "fabric@1.17.1", "--report", report], check=True)
    lines = report.read_text(encoding="utf8").splitlines()
    if not all(f"**Total {k}**: 0" in lines for k in ("errors", "skipped")):
        raise ValueError("Unclean conversion report")
    java = (out / "src/main/java/example/Probe.java").read_text(encoding="utf8")
    if ("new NbtCompound()" not in java or "getConfigDir().toFile()" not in java or
            yarn(lock, "target", "1.17.1") not in (out / "gradle.properties").read_text(encoding="utf8")):
        raise ValueError("Missing target rewrites")
    build(out, "remapJar")
    built = [p for p in (out / "build/libs").glob("*.jar")
             if not p.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    if len(built) != 1:
        raise ValueError("Expected one production JAR")
    with zipfile.ZipFile(built[0]) as z:
        depends = json.loads(z.read("fabric.mod.json"))["depends"]
        if (depends["minecraft"] != ">=1.17.1 <1.18" or depends["java"] != ">=16" or
                json.loads(z.read("pack.mcmeta"))["pack"]["pack_format"] != 7 or
                int.from_bytes(z.read("example/Probe.class")[6:8], "big") != 60 or z.testzip()):
            raise ValueError("Invalid converted metadata, class version or JAR")
    args.result.write_text(json.dumps({
        "passed": True, "producer": digest(jar), "sdkLock": digest(sdk),
        "report": report.name, "project": out.name, "built": [built[0].relative_to(work).as_posix()],
    }, indent=2) + "\n", encoding="utf8")


if __name__ == "__main__":
    main()
