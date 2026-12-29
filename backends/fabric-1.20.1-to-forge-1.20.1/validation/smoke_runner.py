"""Cold component smoke. Only a successful conversion and target build produce a receipt."""

import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE = "fabric-1.20.1-to-forge-1.20.1"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jdk(major):
    home = Path(os.environ[f"MODPORTER_GATE_JAVA_{major}_HOME"]).resolve(strict=True)
    if not any(line.startswith(f'JAVA_VERSION="{major}.') for line in (home / "release").read_text().splitlines()):
        raise ValueError(f"Expected JDK {major}")
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def snapshot(root):
    return {
        path.relative_to(root): (path.stat().st_mtime_ns, None if path.is_dir() else digest(path))
        for path in (root, *root.rglob("*"))
    }


# Expected edits for this fixture, including the separate Forge entry class.
COUNTS = {"layout": 0, "scope": 0, "gradle": 2, "properties": 1, "wrapper": 1, "metadata": 2,
          "pack": 1, "entrypoint": 2, "client": 1, "lifecycle": 1, "tick": 2, "registry": 1,
          "networking": 3, "keybind": 1, "tooltip": 1, "item-group": 1}
RULES = {f"f2f.1201.{name}": count for name, count in COUNTS.items()}
WORLD_GATES = ["modporter.dimension-visits.v1", "modporter.world-content.v1"]
SCOPE = "f2f.1201.scope"
LATE = "src/main/java/zz/Last.java"


def unique(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError("Duplicate JSON key")
        obj[key] = value
    return obj


def check_paths(text, work):
    if (str(work) in text or work.as_posix() in text
            or re.search(r"(?i)(?:[a-z]:[\\/]|\\\\[^\\]|/(?:home|var|tmp|Users|opt|private|mnt)/)", text)):
        raise ValueError("Host path in migration report")


def verify_report(path, *, refusal=False, dry=False):
    raw = path.read_text(encoding="utf-8")
    check_paths(raw, path.parent)
    result = json.loads(raw, object_pairs_hook=unique)
    if (type(result["schemaVersion"]) is not int or result["schemaVersion"] != 1 or result["route"] != ROUTE
            or result["dryRun"] is not dry or result["requiredWorldGates"] != WORLD_GATES):
        raise ValueError("Wrong rule report context")
    entry, = result["passes"]
    if (entry["pass"] != "Fabric 1.20.1 to Forge 1.20.1" or entry["status"] != "ran"
            or any(entry[key] != [] for key in ("errors", "skipped", "fallbacks"))):
        raise ValueError("Unexpected pass or blocking outcome")
    if refusal:
        decision, = entry["refusals"]
        if (decision["ruleId"] != SCOPE or decision["file"] != LATE or not decision["reason"]
                or type(decision["line"]) is not int or decision["line"] < 1):
            raise ValueError("Expected exactly the late Java refusal")
        check_paths(decision["reason"], path.parent)
    elif entry["refusals"] != []:
        raise ValueError("Unexpected refusal on the success fixture")
    seen = set()
    for rule in entry["rules"]:
        name = rule["ruleId"]
        if name in seen or name not in RULES or rule["registered"] is not True:
            raise ValueError("Duplicate, unknown or unregistered rule")
        seen.add(name)
        count = 0 if refusal else RULES[name]
        expected = dict(changes=count, accepted=count, refused=int(refusal and name == SCOPE),
                        hiddenChanges=0, fallbacks=0)
        if any(type(rule[key]) is not int or rule[key] != value for key, value in expected.items()):
            raise ValueError(f"Unexpected outcome for {name}")
    if seen != RULES.keys():
        raise ValueError("Missing rule coverage")


def check_refusal(command, source, work):
    # Sorted after both entrypoints, so build, metadata and Java edits are already planned.
    invalid = work / "refusal"
    shutil.copytree(source, invalid)
    last = invalid / LATE
    last.parent.mkdir()
    last.write_text("package zz; class Last {", encoding="utf-8")
    before = snapshot(invalid)
    for dry in (True, False):
        report = work / ("preview.json" if dry else "apply.json")
        if report.exists():
            raise ValueError("Expected a fresh refusal report")
        run = subprocess.run([*command, "--src", invalid, "--out", invalid, "--rule-report", report,
                              *(["--dry-run"] if dry else [])], cwd=work, timeout=900)
        if run.returncode <= 0 or snapshot(invalid) != before:
            raise ValueError("Expected a nonzero refusal with no changes to the project")
        verify_report(report, refusal=True, dry=dry)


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
    result = args.result.resolve()
    target = jdk("17")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    source, project, report = work / "source", work / "converted", work / "report.md"
    rules = work / "rules.json"
    if result.parent != work or any(path.exists() for path in (source, project, report, rules, result)):
        raise ValueError("Expected a fresh component work directory and receipt")
    shutil.copytree(BACKEND / "src/test/resources/loom", source)
    wrapper = Path("gradle/wrapper/gradle-wrapper.jar")
    shutil.copyfile(BACKEND.parents[1] / wrapper, source / wrapper)
    subprocess.run([*command, "--src", source, "--out", project, "--report", report, "--rule-report", rules],
                   check=True, cwd=work, timeout=900)
    lock_hash = offline(command, lock, work)
    check_refusal([*command, "--offline"], source, work)
    verify_report(rules)
    markdown = report.read_text(encoding="utf-8")
    check_paths(markdown, work)
    summary = markdown.splitlines()
    if f"**Total changes**: {sum(RULES.values())}" not in summary or "## Cleanup warning" in summary:
        raise ValueError("Unexpected Markdown change count or cleanup failure")
    if any(f"**Total {field}**: 0" not in [s.removeprefix("- ").strip() for s in summary]
           for field in ("errors", "skipped")):
        raise ValueError("Expected zero migration errors and skipped cases")
    env = dict(os.environ, JAVA_HOME=str(target.parents[1]), GRADLE_USER_HOME=str(home))
    subprocess.run([target, "-cp", project / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "jar", "--no-daemon", "--max-workers=2", "--console=plain"],
                   check=True, cwd=project, env=env, timeout=1800)
    artifacts = list((project / "build/libs").glob("*.jar"))
    if len(artifacts) != 1 or digest(archive_path) != producer or digest(lock) != lock_hash:
        raise ValueError("Missing or ambiguous target artifact, or producer changed")
    with zipfile.ZipFile(artifacts[0]) as built:
        expected = {"org/example/Bootstrap.class", "org/example/BootstrapForgeEntry.class",
                    "org/example/ClientHooks.class", "META-INF/mods.toml", "pack.mcmeta"}
        if not expected.issubset(built.namelist()) or "fabric.mod.json" in built.namelist() or built.testzip():
            raise ValueError("Incomplete or corrupt target mod")
        if json.loads(built.read("pack.mcmeta"))["pack"]["pack_format"] != 15:
            raise ValueError("Wrong resource pack format")
        for name in expected:
            if name.endswith(".class") and b"net/fabricmc/" in built.read(name):
                raise ValueError(f"Residual Fabric reference in {name}")
    with result.open("x", encoding="utf-8") as stream:
        json.dump(dict(smoke=ROUTE, passed=True, producer=producer, sdkLock=lock_hash, report=report.name, project=project.name,
                       ruleReport=rules.name, atomicRefusal=["preview", "apply"], built=[artifacts[0].relative_to(work).as_posix()]),
                  stream, indent=2)


if __name__ == "__main__":
    main()
