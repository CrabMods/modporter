"""Cold public component ZIP smoke for fabric-1.17.1-to-fabric-1.16.5."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
from fabric_ladder_smoke import candidate, validate_markdown

ROUTE = "fabric-1.17.1-to-fabric-1.16.5"
ROOT = Path(__file__).resolve().parents[3]
GRADLE_SHA = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
SOURCE = ("1.17.1", "1.17.1+build.65", 16)
PASSES = ["Fabric 1.17.1 -> 1.16.5 (Yarn)"]
# The fixture already uses the target wrapper and distribution digest.
CHANGES = {"fabric1171." + name: count for name, count in {
    "sdk": 0, "layout": 0, "gradle": 1, "properties": 1, "wrapper": 0,
    "metadata": 1, "pack": 1, "java": 1, "commit": 0,
}.items()}


def unique_object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate JSON field")
    return result


def validate_reports(markdown, raw_ledger):
    ledger = json.loads(raw_ledger, object_pairs_hook=unique_object)
    if (not isinstance(ledger, dict)
            or set(ledger) != {"schemaVersion", "route", "dryRun", "requiredWorldGates", "passes"}
            or type(ledger["schemaVersion"]) is not int or ledger["schemaVersion"] != 1
            or ledger["route"] != ROUTE or ledger["dryRun"] is not False
            or ledger["requiredWorldGates"] != ["modporter.dimension-visits.v1", "modporter.world-content.v1"]):
        raise ValueError("Expected an applied rule report for the exact smoke route")
    passes = ledger["passes"]
    if (not isinstance(passes, list) or not all(isinstance(p, dict) for p in passes)
            or [p.get("pass") for p in passes] != PASSES):
        raise ValueError("Incorrect ordered smoke passes")
    for row in passes:
        issues = {"errors", "skipped", "refusals", "fallbacks"}
        if (set(row) != {"pass", "status", "rules"} | issues or row["status"] != "ran"
                or any(row[key] != [] for key in issues)):
            raise ValueError("Unrun or unclean smoke pass")
        rules = row["rules"]
        if not isinstance(rules, list) or len(rules) != len(CHANGES):
            raise ValueError("Incomplete smoke rule inventory")
        remaining = CHANGES.copy()
        for rule in rules:
            counters = {"changes", "hiddenChanges", "accepted", "refused", "fallbacks"}
            if (not isinstance(rule, dict) or set(rule) != {"ruleId", "registered"} | counters
                    or rule["registered"] is not True or not isinstance(rule["ruleId"], str)
                    or any(type(rule[key]) is not int for key in counters)
                    or rule["changes"] != remaining.pop(rule["ruleId"], None)
                    or any(rule[key] != 0 for key in counters - {"changes"})):
                raise ValueError("Unexpected rule activity, refusal or fallback")

    validate_markdown(markdown, ledger)


def packaged_dependencies(archive):
    if archive.namelist().count("fabric.mod.json") != 1:
        raise ValueError("Expected exactly one packaged Fabric descriptor")
    descriptor = json.loads(archive.read("fabric.mod.json"), object_pairs_hook=unique_object)
    deps = descriptor.get("depends") if isinstance(descriptor, dict) else None
    # The fixture declares a minimum, which must survive even when the build uses a newer Loader.
    if not isinstance(deps, dict) or deps.get("fabricloader") != ">=0.16.14":
        raise ValueError("Unexpected packaged Fabric Loader constraint")
    return deps


def receipt_path(work, path):
    if not path.is_relative_to(work):
        raise ValueError("Smoke artifact outside workspace")
    relative = path.relative_to(work)
    if not relative.parts or any(part in {".", ".."} or not re.fullmatch(r"[\w.+-]+", part)
                                 for part in relative.parts):
        raise ValueError("Unsafe smoke artifact path")
    try:
        resolved = path.resolve(strict=True)
    except OSError:
        raise ValueError("Unavailable smoke artifact") from None
    if resolved != path:
        raise ValueError("Aliased smoke artifact")
    return relative.as_posix()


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
        f"minecraft_version={mc}\nyarn_mappings={yarn}\nloader_version=0.16.14\n", encoding="utf-8")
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
            depends={"minecraft": "1.17.1", "java": ">=16", "fabricloader": ">=0.16.14"}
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


def main():
    parser = argparse.ArgumentParser()
    for name in ("distribution", "work", "result"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    args = parser.parse_args()
    work, distribution = args.work, args.distribution
    cli, sdk, producer = candidate(distribution, work, args.result, ROUTE)
    src, out, report = work / "source", work / "ported", work / "report.md"
    ledger = work / "rule-report.json"
    fixture(src, *SOURCE)
    gradle(src, "compileJava")
    lock_digest = digest(sdk)
    subprocess.run([cli, "port", "--src", src, "--out", out,
                    "--from", "fabric@1.17.1", "--to", "fabric@1.16.5", "--experimental",
                    "--offline", "--report", report, "--rule-report", ledger], check=True)
    if digest(sdk) != lock_digest:
        raise ValueError("Changed SDK lock during conversion")
    project_path = receipt_path(work, out)
    report_path, ledger_path = receipt_path(work, report), receipt_path(work, ledger)
    validate_reports(report.read_text(encoding="utf-8"), ledger.read_bytes())
    evidence = (digest(report), digest(ledger), digest(sdk))
    gradle(out, "remapJar")
    built = [path for path in (out / "build/libs").glob("*.jar")
             if not path.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    if len(built) != 1 or digest(distribution) != producer:
        raise ValueError("Ambiguous production output or changed producer")
    built_path = receipt_path(work, built[0])
    with zipfile.ZipFile(built[0]) as archive:
        deps = packaged_dependencies(archive)
        if (deps["minecraft"] != "1.16.5" or deps["java"] != ">=8"
                or json.loads(archive.read("pack.mcmeta"))["pack"]["pack_format"] != 6
                or int.from_bytes(archive.read("example/Probe.class")[6:8], "big") != 52):
            raise ValueError("Wrong platform, pack format or class release in remapped mod")
    if (receipt_path(work, report) != report_path or receipt_path(work, ledger) != ledger_path
            or evidence != (digest(report), digest(ledger), digest(sdk))):
        raise ValueError("Smoke evidence changed during build")
    result = dict(passed=True, route=ROUTE, producer=producer, sdkLock=evidence[2],
                  report=report_path, reportSha256=evidence[0],
                  ruleReport=ledger_path, ruleReportSha256=evidence[1],
                  project=project_path, built=[built_path])
    with args.result.open("x", encoding="utf-8") as receipt:
        json.dump(result, receipt)


if __name__ == "__main__":
    main()
