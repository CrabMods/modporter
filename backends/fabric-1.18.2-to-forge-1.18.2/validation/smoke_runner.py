"""Cold component smoke. Only a successful conversion and target build produce a receipt."""

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tomllib
import zipfile

ROUTE = "fabric-1.18.2-to-forge-1.18.2"
BACKEND = Path(__file__).resolve().parents[1]
# Exact edits in the official-mappings Loom fixture. The two guard rules are
# registered without edits. The common entry now owns two different source files.
FIXTURE_COUNTS = {
    "f2f.1182." + rule: count for rule, count in {
        "layout": 0, "scope": 0, "gradle": 2, "properties": 1, "wrapper": 1,
        "metadata": 2, "pack": 1, "entrypoint": 2, "client": 1, "lifecycle": 1,
        "tick": 2, "registry": 1, "item-group": 1, "networking": 3, "keybind": 1, "tooltip": 1,
    }.items()
}


def unique_object(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate key in structured rule report")
    return result


def check_rules(path):
    report = json.loads(path.read_bytes(), object_pairs_hook=unique_object)
    if (not isinstance(report, dict) or type(report.get("schemaVersion")) is not int
            or report["schemaVersion"] != 1 or report.get("route") != ROUTE or report.get("dryRun") is not False):
        raise ValueError("Expected an applied 1.18.2 route report")
    passes = report.get("passes")
    if not isinstance(passes, list) or len(passes) != 1 or not isinstance(passes[0], dict):
        raise ValueError("Expected exactly one project pass")
    step = passes[0]
    if (step.get("pass") != "Fabric 1.18.2 to Forge 1.18.2" or step.get("status") != "ran"
            or any(step.get(key) != [] for key in ("errors", "skipped", "refusals", "fallbacks"))):
        raise ValueError("Missing or unclean project pass")
    rules = step.get("rules")
    if not isinstance(rules, list):
        raise ValueError("Missing rule outcomes")
    remaining = FIXTURE_COUNTS.copy()
    for rule in rules:
        name = rule.get("ruleId") if isinstance(rule, dict) else None
        if not isinstance(name, str) or name not in remaining or rule.get("registered") is not True:
            raise ValueError("Unknown, duplicate or unregistered rule")
        count = remaining.pop(name)
        expected = dict(accepted=count, changes=count, hiddenChanges=0, refused=0, fallbacks=0)
        if any(type(rule.get(key)) is not int or rule[key] != value for key, value in expected.items()):
            raise ValueError(f"Unexpected fixture outcome for {name}")
    if remaining:
        raise ValueError("Missing fixture rules: " + ", ".join(sorted(remaining)))


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jdk(major):
    home = Path(os.environ[f"MODPORTER_GATE_JAVA_{major}_HOME"]).resolve(strict=True)
    if not any(line.startswith(f'JAVA_VERSION="{major}.') for line in (home / "release").read_text().splitlines()):
        raise ValueError(f"Expected JDK {major}")
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FABRIC1182_FORGE1182_SDK_LOCK"))
    args = parser.parse_args()
    work = args.work.resolve(strict=True)
    result = args.result.resolve()
    jar = args.jar.resolve(strict=True)
    producer = digest(jar)
    cli, target = jdk("21"), jdk("17")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    source, project, report = work / "source", work / "converted", work / "report.md"
    rules = work / "rules.json"
    if result.parent != work or any(path.exists() for path in (source, project, report, rules, result)):
        raise ValueError("Expected a fresh component work directory and receipt")
    if args.sdk_lock is not None:
        lock = args.sdk_lock.resolve(strict=True)
    else:
        spec = importlib.util.spec_from_file_location("route_sdk", BACKEND / "validation/prepare_sdk.py")
        recipe = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(recipe)
        lock = Path(recipe.prepare_sdks(work / "sdk", BACKEND.parents[1], gradle_home=home,
                                        jdk17_home=target.parents[1], mappings="official")["sdkLock"])
    lock_hash = digest(lock)
    shutil.copytree(BACKEND / "src/test/resources/loom", source)
    wrapper = Path("gradle/wrapper/gradle-wrapper.jar")
    shutil.copyfile(BACKEND.parents[1] / wrapper, source / wrapper)
    subprocess.run([cli, "-jar", jar, "port", "--src", source, "--out", project,
                    "--from", "fabric@1.18.2", "--to", "forge@1.18.2", "--experimental",
                    "--sdk-lock", lock, "--report", report, "--rule-report", rules], check=True, cwd=work, timeout=900)
    check_rules(rules)
    summary = report.read_text(encoding="utf-8").splitlines()
    required = {"**Mode**: APPLIED", "**Total errors**: 0", "**Total skipped**: 0", f"- Route: `{ROUTE}`",
                f"**Total changes**: {sum(FIXTURE_COUNTS.values())}"}
    if not required.issubset(summary):
        raise ValueError("Expected this applied route with zero migration errors and skipped cases")
    env = dict(os.environ, JAVA_HOME=str(target.parents[1]), GRADLE_USER_HOME=str(home))
    subprocess.run([target, "-cp", project / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "jar", "--no-daemon", "--max-workers=3", "--console=plain"],
                   check=True, cwd=project, env=env, timeout=1800)
    artifacts = list((project / "build/libs").glob("*.jar"))
    if digest(lock) != lock_hash:
        raise ValueError("SDK lock changed during smoke")
    if len(artifacts) != 1 or digest(jar) != producer:
        raise ValueError("Missing or ambiguous target artifact, or producer changed")
    with zipfile.ZipFile(artifacts[0]) as built:
        expected = {"org/example/Bootstrap.class", "org/example/BootstrapForgeEntry.class",
                    "org/example/ClientHooks.class", "META-INF/mods.toml", "pack.mcmeta"}
        if not expected.issubset(built.namelist()) or "fabric.mod.json" in built.namelist() or built.testzip():
            raise ValueError("Incomplete or corrupt target mod")
        pack = json.loads(built.read("pack.mcmeta"))["pack"]
        if (pack["pack_format"], pack["forge:resource_pack_format"], pack["forge:data_pack_format"]) != (8, 8, 9):
            raise ValueError("Wrong 1.18.2 resource or data format")
        metadata = tomllib.loads(built.read("META-INF/mods.toml").decode("utf-8"))
        original = json.loads((source / "src/main/resources/fabric.mod.json").read_bytes())
        if (metadata["modLoader"] != "javafml" or len(metadata["mods"]) != 1
                or metadata["mods"][0]["modId"] != original["id"]):
            raise ValueError("Missing or changed mod identity")
        for name in built.namelist():
            if name.endswith(".class") and b"net/fabricmc/" in built.read(name):
                raise ValueError(f"Residual Fabric reference in {name}")
    with result.open("x", encoding="utf-8") as stream:
        json.dump(dict(smoke=ROUTE, passed=True, producer=producer, sdkLock=lock_hash, report=report.name, rules=rules.name,
                       project=project.name,
                       built=[artifacts[0].relative_to(work).as_posix()]), stream, indent=2)


if __name__ == "__main__":
    main()
