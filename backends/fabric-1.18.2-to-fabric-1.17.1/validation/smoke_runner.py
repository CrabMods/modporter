"""Offline component smoke using a prepared wrapper home, named SDK pair and the candidate producer."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROUTE = "fabric-1.18.2-to-fabric-1.17.1"
ROOT = Path(__file__).resolve().parents[3]
BUILD = "fabric.1182.loom"
API = "fabric.1182.yarn-method"
METADATA = "fabric.1182.dependencies"
PACK = "fabric.1182.pack-format"
COMMIT = "fabric.1182.commit"
PASS_PREFIX = "Fabric 1.18.2 to 1.17.1 / "


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("Duplicate field in rule report")
    return fields


def validate_reports(markdown, ledger):
    """Check the exact v1 ledger of the fixed fixture, including inactive counters."""
    if re.search(r"(?i)(?:[a-z]:[\\/]|(?<![\w.-])[/\\]\S|~[\w.-]*[/\\]|"
                 r"(?:\$[{]?|\$env:|%)(?:HOME|USERPROFILE|HOMEPATH|APPDATA|LOCALAPPDATA)\b|"
                 r"(?:password|token|secret)\s*[:=])", markdown):
        raise ValueError("Unsafe path or credential in smoke report")
    for prefix, value in (("**Mode**: ", "APPLIED"), ("- Route: ", f"`{ROUTE}`"),
                          ("**Total errors**: ", "0"), ("**Total skipped**: ", "0"),
                          ("**Total changes**: ", "6")):
        if [line for line in markdown.splitlines() if line.startswith(prefix)] != [prefix + value]:
            raise ValueError("Missing or inconsistent smoke report field " + prefix)

    data = json.loads(ledger, object_pairs_hook=unique_fields)
    if (not isinstance(data, dict) or set(data) != {"schemaVersion", "route", "dryRun", "requiredWorldGates", "passes"}
            or type(data["schemaVersion"]) is not int or data["schemaVersion"] != 1
            or data["route"] != ROUTE or data["dryRun"] is not False
            or data["requiredWorldGates"] != ["modporter.dimension-visits.v1", "modporter.world-content.v1"]):
        raise ValueError("Unexpected route, mode or rule report schema")

    # The fixture already pins Loom, Loader and the wrapper. Its three build edits
    # are Minecraft, Yarn and Java. The unchanged clamp call still needs Yarn proof.
    expected = [
        (BUILD, {BUILD: (0, 0)}),
        (API, {API: (0, 1)}),
        (METADATA, {METADATA: (0, 0), PACK: (0, 0)}),
        (COMMIT, {BUILD: (3, 0), METADATA: (2, 0), PACK: (1, 0), COMMIT: (0, 1)}),
    ]
    passes = data["passes"]
    if not isinstance(passes, list) or len(passes) != len(expected):
        raise ValueError("Missing or unexpected migration pass")
    for row, (owner, activity) in zip(passes, expected):
        empty = ("errors", "skipped", "refusals", "fallbacks")
        if (not isinstance(row, dict) or set(row) != {"pass", "status", "rules", *empty}
                or row["pass"] != PASS_PREFIX + owner or row["status"] != "ran"
                or any(row[field] != [] for field in empty)
                or not isinstance(row["rules"], list) or len(row["rules"]) != len(activity)):
            raise ValueError("Unclean or out-of-order pass for " + owner)
        for outcome, rule in zip(row["rules"], sorted(activity)):
            changes, accepted = activity[rule]
            counts = dict(changes=changes, accepted=accepted, hiddenChanges=0, refused=0, fallbacks=0)
            if (not isinstance(outcome, dict) or set(outcome) != {"ruleId", "registered", *counts}
                    or outcome["ruleId"] != rule or outcome["registered"] is not True
                    or any(type(outcome[k]) is not int or outcome[k] != v for k, v in counts.items())):
                raise ValueError("Unexpected smoke rule activity for " + rule)


def receipt_path(work, path):
    relative = path.relative_to(work).as_posix()
    if (not re.fullmatch(r"[A-Za-z0-9_.+-]+(?:/[A-Za-z0-9_.+-]+)*", relative)
            or any(part in (".", "..") for part in relative.split("/"))
            or path.resolve(strict=True) != path):
        raise ValueError("Unsafe smoke receipt path")
    return relative


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fixture(src, lock):
    names = [Path(row["path"]).name for row in json.loads(lock.read_bytes())["sourceClasspath"]]
    yarn, = [name[5:-7] for name in names if re.fullmatch(r"yarn-1\.18\.2\+build\.\d+-v2\.jar", name)]
    src.mkdir()
    for script in ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar"):
        (src / script).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / script, src / script)
    files = {
        "gradle/wrapper/gradle-wrapper.properties": (
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
            "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n"
        ),
        "settings.gradle": """pluginManagement {
    repositories {
        maven { url = 'https://maven.fabricmc.net/' }
        gradlePluginPortal()
        mavenCentral()
    }
}
rootProject.name = 'route-smoke'
""",
        "gradle.properties": f"minecraft_version=1.18.2\nyarn_mappings={yarn}\nloader_version=0.16.10\n",
        "build.gradle": """plugins { id 'fabric-loom' version '1.8.13' }
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
}
tasks.withType(JavaCompile).configureEach { options.release = 17 }
""",
        "src/main/resources/fabric.mod.json": json.dumps({
            "schemaVersion": 1, "id": "route_smoke", "version": "1.0.0",
            "entrypoints": {"main": ["example.RouteSmoke"]},
            "depends": {"minecraft": "1.18.2", "java": ">=17", "fabricloader": ">=0.16.10"},
        }),
        "src/main/resources/pack.mcmeta": '{"pack":{"pack_format":8,"description":"Smoke"}}',
        "src/main/java/example/RouteSmoke.java": """package example;
import net.fabricmc.api.ModInitializer;
import net.minecraft.util.math.MathHelper;
public final class RouteSmoke implements ModInitializer {
    public void onInitialize() {
        int i = 1;
        if (MathHelper.clamp(i++, 0, 2) != 1 || i != 2) throw new AssertionError();
    }
}
""",
    }
    for name, text in files.items():
        path = src / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")


def main():
    parser = argparse.ArgumentParser()
    for name in ("jar", "result", "work"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("MODPORTER_FABRIC_1182_1171_SDK_LOCK"))
    args = parser.parse_args()
    if args.sdk_lock is None:
        parser.error("Set MODPORTER_FABRIC_1182_1171_SDK_LOCK to the prepared SDK pair")
    lock = args.sdk_lock.resolve(strict=True)
    jar = args.jar.resolve(strict=True)
    producer, sdk_digest = digest(jar), digest(lock)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    src, out, report = work / "input", work / "ported", work / "report.md"
    ledger = work / "rule-report.json"
    if any(os.path.lexists(path) for path in (src, out, report, ledger, args.result)):
        raise FileExistsError("Smoke requires fresh output paths")
    jdk = Path(os.environ["MODPORTER_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)))

    def build(path, task):
        subprocess.run([java, "-cp", path / "gradle/wrapper/gradle-wrapper.jar", "org.gradle.wrapper.GradleWrapperMain",
                        "--offline", "--no-daemon", "--max-workers=3", task], cwd=path, env=env, check=True)

    fixture(src, lock)
    build(src, "compileJava")
    subprocess.run([java, "-jar", jar, "port", "--src", src, "--out", out, "--from", "fabric@1.18.2",
                    "--to", "fabric@1.17.1", "--experimental", "--offline", "--sdk-lock", lock, "--report", report,
                    "--rule-report", ledger],
                   cwd=work, env=env, check=True)
    project_path = receipt_path(work, out)
    report_path, ledger_path = receipt_path(work, report), receipt_path(work, ledger)
    summary, outcomes = report.read_bytes(), ledger.read_bytes()
    validate_reports(summary.decode("utf-8"), outcomes)
    build(out, "remapJar")
    built, = [p for p in (out / "build/libs").glob("*.jar") if not p.name.endswith(("-dev.jar", "-sources.jar"))]
    built_path = receipt_path(work, built)
    with zipfile.ZipFile(built) as archive:
        deps = json.loads(archive.read("fabric.mod.json"))["depends"]
        metadata = json.loads(archive.read("pack.mcmeta"))["pack"]
        header = archive.read("example/RouteSmoke.class")[:8]
        if (deps["minecraft"] != "1.17.1" or deps["java"] != ">=16" or metadata["pack_format"] != 7
                or header != bytes.fromhex("cafebabe0000003c") or digest(jar) != producer):
            raise RuntimeError("Unexpected producer, target metadata or Java class version")
    if (digest(lock) != sdk_digest or report.read_bytes() != summary or ledger.read_bytes() != outcomes
            or receipt_path(work, report) != report_path or receipt_path(work, ledger) != ledger_path):
        raise RuntimeError("SDK lock or migration reports changed during the smoke run")
    receipt = dict(passed=True, route=ROUTE, producer=producer, report=report_path,
                   reportSha256=hashlib.sha256(summary).hexdigest(),
                   ruleReport=ledger_path, ruleReportSha256=hashlib.sha256(outcomes).hexdigest(),
                   project=project_path, sdkLock=sdk_digest, built=[built_path])
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)


if __name__ == "__main__":
    main()
