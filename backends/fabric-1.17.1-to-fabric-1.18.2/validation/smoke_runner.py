"""Cold, source-to-remapped-JAR component smoke. Requires an independently prepared SDK lock."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.17.1-to-fabric-1.18.2"
ROOT = Path(__file__).resolve().parents[3]
PASSES = ("fabric1171.loom", "fabric1171.resources", "fabric1171.yarn")
PROBE = Path("src/main/java/example/Probe.java")


def unique_object(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("Duplicate rule ledger key")
    return obj


def validate_reports(markdown, ledger, *, yarn_changed):
    """Match the fixture against the complete v1 ledger, including deferred publication."""
    loom, resources, yarn = PASSES

    def rule(name, changes=0, accepted=0):
        return dict(ruleId=name, registered=True, changes=changes, hiddenChanges=0,
                    accepted=accepted, refused=0, fallbacks=0)

    def ran(name, *rules):
        return {"pass": name, "status": "ran", "rules": list(rules),
                "errors": [], "skipped": [], "refusals": [], "fallbacks": []}

    # Only the final stage reports changes. The wrapper is already pinned. The paired
    # Java proof must run even when the two SDKs have identical names for both calls.
    expected = dict(schemaVersion=1, route=ROUTE, dryRun=False,
                    requiredWorldGates=["modporter.dimension-visits.v1", "modporter.world-content.v1"],
                    passes=[ran(loom, rule(loom)), ran(resources, rule(resources)),
                            ran(yarn, rule(loom, 2), rule(resources, 2), rule(yarn, int(yarn_changed), 1))])
    actual = json.loads(ledger, object_pairs_hook=unique_object)
    # Canonical serialization also distinguishes booleans and floats from integer counts.
    if json.dumps(actual, sort_keys=True) != json.dumps(expected, sort_keys=True):
        raise ValueError("Unexpected migration rule ledger")
    if re.search(r"(?i)[a-z]:[/\\]|\\|(?<![a-z0-9_.-])/|\.\./|file:|~[/\\]|"
                 r"\$(?:\{)?(?:home|userprofile)\b|%(?:userprofile|appdata)%", markdown):
        raise ValueError("Nonportable location in migration report")
    lines = markdown.splitlines()
    for prefix, value in (("**Mode**: ", "APPLIED"), ("**Total errors**: ", "0"),
                          ("**Total skipped**: ", "0"), ("**Total changes**: ", str(4 + yarn_changed)),
                          ("- Route: ", f"`{ROUTE}`")):
        if [line for line in lines if line.startswith(prefix)] != [prefix + value]:
            raise ValueError("Unexpected migration summary")


def receipt_path(work, file):
    if file.resolve(strict=True) != file or not file.is_file() or not file.is_relative_to(work):
        raise ValueError("Receipt file outside the smoke workspace or aliased")
    relative = file.relative_to(work)
    if not all(re.fullmatch(r"[A-Za-z0-9_+-][A-Za-z0-9_.+-]*", part) for part in relative.parts):
        raise ValueError("Nonportable receipt path")
    return relative.as_posix()


def digest(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fixture(root, lock):
    """Use the source lock's single exact Loader and Yarn coordinates, without executing its jars."""
    data = json.loads(lock.read_bytes())
    if data["route"] != ROUTE or data["schema"] != "modporter.sdk-pair.v1":
        raise ValueError("Wrong route or SDK lock schema")
    yarn, loaders = [], []
    for item in data["sourceClasspath"]:
        path = (lock.parent / item["path"]).resolve(strict=True)
        if not path.is_relative_to(lock.parent) or digest(path) != item["sha256"]:
            raise ValueError("Unverified smoke SDK library")
        match = re.fullmatch(r"yarn-(1\.17\.1\+build\.\d+)-v2\.jar", path.name)
        if match:
            yarn.append(match[1])
        with zipfile.ZipFile(path) as archive:
            if "fabric.mod.json" in archive.namelist():
                meta = json.loads(archive.read("fabric.mod.json"))
                if meta["id"] == "fabricloader":
                    loaders.append(meta["version"])
    if len(yarn) != 1 or len(loaders) != 1 or not re.fullmatch(r"\d+\.\d+\.\d+", loaders[0]):
        raise ValueError("Missing or ambiguous smoke coordinates")

    root.mkdir()
    wrapper = root / "gradle/wrapper"
    wrapper.mkdir(parents=True)
    shutil.copy2(ROOT / "gradle/wrapper/gradle-wrapper.jar", wrapper)
    (wrapper / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n"
        "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n", encoding="utf8")
    (root / "gradle.properties").write_text(
        f"minecraft_version=1.17.1\nyarn_mappings={yarn[0]}\nloader_version={loaders[0]}\n"
        "mod_version=1.0.0\nmaven_group=example\n", encoding="utf8")
    (root / "settings.gradle").write_text("""pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'portprobe'
""", encoding="utf8")
    (root / "build.gradle").write_text("""plugins { id 'fabric-loom' version '1.8.13' }
group = project.maven_group
version = project.mod_version
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
}
tasks.withType(JavaCompile).configureEach { options.release = 16 }
""", encoding="utf8")
    resources = root / "src/main/resources"
    resources.mkdir(parents=True)
    (resources / "fabric.mod.json").write_text(json.dumps({
        "schemaVersion": 1, "id": "portprobe", "version": "1.0.0",
        "entrypoints": {"main": ["example.Probe"]},
        "depends": {"minecraft": "1.17.1", "java": ">=16", "fabricloader": ">=" + loaders[0]}
    }), encoding="utf8")
    (resources / "pack.mcmeta").write_text(
        '{"pack":{"pack_format":7,"description":"resource pack"}}\n', encoding="utf8")
    code = root / "src/main/java/example"
    code.mkdir(parents=True)
    (code / "Probe.java").write_text("""package example;
import net.fabricmc.api.ModInitializer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.world.HeightLimitView;
public final class Probe implements ModInitializer {
    public int bottom(HeightLimitView view) { return view.getBottomY(); }
    public String read(NbtCompound tag, String key) { return tag.getString(key); }
    @Override public void onInitialize() {}
}
""", encoding="utf8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar", "work", "result"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FABRIC_1171_SDK_LOCK"))
    args = parser.parse_args()
    if not args.sdk_lock:
        parser.error("Supply --sdk-lock or FABRIC_1171_SDK_LOCK with the named 1.17.1 and 1.18.2 SDKs")
    work = args.work.resolve(strict=True)
    lock = args.sdk_lock.resolve(strict=True)
    jar = args.jar.resolve(strict=True)
    producer = digest(jar)
    lock_digest = digest(lock)
    source, out, report = work / "source", work / "ported", work / "report.md"
    ledger = work / "rules.json"
    if any(path.exists() or path.is_symlink() for path in (source, out, report, ledger, args.result)):
        raise FileExistsError("Smoke requires a fresh workspace and receipt")
    home = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = home / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = dict(os.environ, JAVA_HOME=str(home))
    fixture(source, lock)

    def build(project, task):
        subprocess.run([java, "-cp", project / "gradle/wrapper/gradle-wrapper.jar",
                        "org.gradle.wrapper.GradleWrapperMain", task, "--no-daemon",
                        "--max-workers=2", "--console=plain"], check=True, cwd=project, env=env)

    build(source, "compileJava")
    subprocess.run([java, "-jar", jar, "port", "--src", source, "--out", out,
                    "--from", "fabric@1.17.1", "--to", "fabric@1.18.2", "--experimental", "--offline",
                    "--sdk-lock", lock, "--report", report, "--rule-report", ledger], check=True, cwd=work, env=env)
    markdown_path, ledger_path = receipt_path(work, report), receipt_path(work, ledger)
    markdown, outcomes = report.read_bytes(), ledger.read_bytes()
    validate_reports(markdown.decode("utf8"), outcomes,
                     yarn_changed=(source / PROBE).read_bytes() != (out / PROBE).read_bytes())
    build(out, "remapJar")
    jars = [path for path in (out / "build/libs").glob("*.jar")
            if not path.name.endswith(("-dev.jar", "-sources.jar", "-javadoc.jar"))]
    if (len(jars) != 1 or digest(jar) != producer or digest(lock) != lock_digest or
            markdown != report.read_bytes() or outcomes != ledger.read_bytes()):
        raise RuntimeError("Expected unchanged inputs, reports and one remapped artifact")
    artifact = receipt_path(work, jars[0])
    with zipfile.ZipFile(jars[0]) as archive:
        deps = json.loads(archive.read("fabric.mod.json"))["depends"]
        if (deps["minecraft"] != "1.18.2" or deps["java"] != ">=17" or
                json.loads(archive.read("pack.mcmeta"))["pack"]["pack_format"] != 8 or
                int.from_bytes(archive.read("example/Probe.class")[6:8], "big") != 61 or archive.testzip()):
            raise RuntimeError("Wrong target metadata, class version or archive")
    with args.result.open("x", encoding="utf8") as receipt:
        json.dump(dict(passed=True, route=ROUTE, producer=producer, sdkLock=lock_digest, project="ported",
                       report=markdown_path, ruleReport=ledger_path, built=[artifact],
                       ruleReportSha256=hashlib.sha256(outcomes).hexdigest(),
                       reportSha256=hashlib.sha256(markdown).hexdigest()), receipt, indent=2)


if __name__ == "__main__":
    main()
