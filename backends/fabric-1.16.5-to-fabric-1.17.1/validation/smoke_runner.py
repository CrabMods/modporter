"""Cold component smoke. Supply a verified pair via FABRIC_1165_SDK_LOCK."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.16.5-to-fabric-1.17.1"
PHASES = ("build", "resources", "java")


def unique_object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate JSON key")
    return result


def expected_ledger():
    # Apply withholds planned changes until the Java pass commits all five files.
    # Registration is per pass, while visible edits keep their original rule IDs.
    passes = []
    for phase in PHASES:
        counts = {"build": 2, "java": 1, "resources": 2} if phase == "java" else {phase: 0}
        rules = [
            {"ruleId": "fabric.1165." + owner, "registered": owner == phase, "changes": count,
             "hiddenChanges": 0, "accepted": 0, "refused": 0, "fallbacks": 0}
            for owner, count in counts.items()
        ]
        passes.append({"pass": "Fabric 1.16.5 to 1.17.1 / " + phase, "status": "ran", "rules": rules,
                       "errors": [], "skipped": [], "refusals": [], "fallbacks": []})
    return {"schemaVersion": 1, "route": ROUTE, "dryRun": False, "passes": passes,
            "requiredWorldGates": ["modporter.dimension-visits.v1", "modporter.world-content.v1"]}


def validate_reports(markdown, ledger):
    actual = json.loads(ledger, object_pairs_hook=unique_object)
    # Canonical JSON also distinguishes false from 0 and true from 1.
    if json.dumps(actual, sort_keys=True, allow_nan=False) != json.dumps(expected_ledger(), sort_keys=True):
        raise ValueError("Unexpected route, pass order, decisions or rule activity")
    if re.search(r"(?i)[a-z]:[\\/]|\\\\|(?<![\w.-])[\\/](?![\s|])|(?:^|[\s`/(])\.\.[\\/]|"
                 r"~[\w.-]*[\\/]|\bfile:|%(?:USERPROFILE|HOMEPATH|APPDATA|LOCALAPPDATA)%|"
                 r"\$\{?(?:HOME|USERPROFILE)\b|"
                 r"(?:password|secret|token)\s*[:=]", markdown, re.MULTILINE):
        raise ValueError("Unsafe migration report")
    lines = markdown.splitlines()
    for prefix, value in (("**Mode**", "APPLIED"), ("**Total changes**", "5"), ("**Total errors**", "0"),
                          ("**Total skipped**", "0"), ("- Route", f"`{ROUTE}`")):
        if [line for line in lines if line.startswith(prefix + ":")] != [f"{prefix}: {value}"]:
            raise ValueError("Unclean or inconsistent migration report")
    if any(line in lines for line in ("## Applied Fallbacks", "## Selected Fallbacks", "## Errors",
                                      "## Skipped Source Shapes", "## Recovery required", "## Cleanup warnings")):
        raise ValueError("Unexpected migration diagnostics")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify_inputs(jar, sdk, producer, lock_digest):
    if digest(jar) != producer or digest(sdk) != lock_digest:
        raise ValueError("Producer or SDK lock changed during smoke")


def output_name(path, work):
    name = path.relative_to(work).as_posix()
    if (path.resolve(strict=True) != path or not re.fullmatch(r"[A-Za-z0-9._+-]+(?:/[A-Za-z0-9._+-]+)*", name)
            or any(part in (".", "..") for part in name.split("/"))):
        raise ValueError("Unsafe component output path")
    return name


def production_jar(out):
    built = [p for p in (out / "build/libs").glob("*.jar")
             if not p.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    if len(built) != 1 or not built[0].is_file():
        raise ValueError("Expected one production JAR")
    return built[0]


def inspect_artifact(data):
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        if len(z.namelist()) != len(set(z.namelist())):
            raise ValueError("Duplicate JAR entries")
        depends = json.loads(z.read("fabric.mod.json"), object_pairs_hook=unique_object)["depends"]
        pack = json.loads(z.read("pack.mcmeta"), object_pairs_hook=unique_object)["pack"]
        bytecode = z.read("example/Probe.class")
        if (depends["minecraft"] != ">=1.17.1 <1.18" or depends["java"] != ">=16" or
                pack["pack_format"] != 7 or bytecode[:4] != b"\xca\xfe\xba\xbe" or
                bytecode[6:8] != b"\x00\x3c" or z.testzip()):
            raise ValueError("Invalid converted metadata, class version or JAR")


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
    jar = args.jar.resolve(strict=True)
    producer = digest(jar)
    lock_bytes = sdk.read_bytes()
    lock_digest = hashlib.sha256(lock_bytes).hexdigest()
    lock = json.loads(lock_bytes, object_pairs_hook=unique_object)
    if lock["route"] != ROUTE or lock["schema"] != "modporter.sdk-pair.v1":
        raise ValueError("Wrong SDK pair")
    work = args.work.resolve(strict=True)
    src, out, report, rules = work / "source", work / "ported", work / "report.md", work / "rules.json"
    if any(p.exists() or p.is_symlink() for p in (src, out, report, rules, args.result)):
        raise FileExistsError("Component smoke requires fresh output paths")
    fixture(src, yarn(lock, "source", "1.16.5"))
    env = dict(os.environ, JAVA_HOME=os.environ["MODPORTER_GATE_JAVA_17_HOME"])
    exe = "java.exe" if os.name == "nt" else "java"

    def build(directory, task):
        subprocess.run([Path(env["JAVA_HOME"]) / "bin" / exe, "-cp", "gradle/wrapper/gradle-wrapper.jar",
                        "org.gradle.wrapper.GradleWrapperMain", "--no-daemon", "--max-workers=2", task],
                       cwd=directory, env=env, check=True)

    build(src, "compileJava")
    verify_inputs(jar, sdk, producer, lock_digest)
    subprocess.run([Path(os.environ["MODPORTER_GATE_JAVA_21_HOME"]) / "bin" / exe, "-jar", jar, "port",
                    "--src", src, "--out", out, "--experimental", "--offline", "--sdk-lock", sdk,
                    "--from", "fabric@1.16.5", "--to", "fabric@1.17.1", "--report", report,
                    "--rule-report", rules], check=True)
    verify_inputs(jar, sdk, producer, lock_digest)
    for path in (out, report, rules):
        output_name(path, work)
    markdown, ledger = report.read_bytes(), rules.read_bytes()
    validate_reports(markdown.decode("utf8"), ledger)
    java = (out / "src/main/java/example/Probe.java").read_text(encoding="utf8")
    if ("new NbtCompound()" not in java or "getConfigDir().toFile()" not in java or
            yarn(lock, "target", "1.17.1") not in (out / "gradle.properties").read_text(encoding="utf8")):
        raise ValueError("Missing target rewrites")
    build(out, "remapJar")
    verify_inputs(jar, sdk, producer, lock_digest)
    built = production_jar(out)
    output_name(built, work)
    artifact = built.read_bytes()
    inspect_artifact(artifact)
    artifact_digest = hashlib.sha256(artifact).hexdigest()
    if production_jar(out) != built or digest(built) != artifact_digest:
        raise ValueError("Production JAR changed after inspection")
    if report.read_bytes() != markdown or rules.read_bytes() != ledger:
        raise ValueError("Conversion reports changed during smoke")
    receipt = {
        "passed": True, "route": ROUTE, "producer": producer, "sdkLock": lock_digest,
        "report": output_name(report, work), "reportSha256": hashlib.sha256(markdown).hexdigest(),
        "ruleReport": output_name(rules, work), "ruleReportSha256": hashlib.sha256(ledger).hexdigest(),
        "project": output_name(out, work), "built": [output_name(built, work)], "builtSha256": artifact_digest,
    }
    verify_inputs(jar, sdk, producer, lock_digest)
    with args.result.open("x", encoding="utf8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
