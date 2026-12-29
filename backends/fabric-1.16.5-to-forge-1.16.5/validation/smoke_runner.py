"""Cold component smoke. Only a successful conversion and target build produce a receipt."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE = "fabric-1.16.5-to-forge-1.16.5"
BACKEND = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BACKEND.parents[1] / "scripts"))
import zip_consumer
from zip_consumer import digest

# Exact edits in the bundled fixture. The common initializer and its dedicated
# Forge class are separate edits. KeyBinding uses verified Yarn 1.16.5+build.10 singular option package.
FIXTURE_COUNTS = {
    "gradle": 2, "properties": 1, "wrapper": 1, "metadata": 2, "pack": 1,
    "entrypoint": 2, "client": 1, "lifecycle": 1, "tick": 2, "registry": 1,
    "item-group": 2, "networking": 3, "tooltip": 1, "keybind": 1,
    "layout": 0, "scope": 0,
}


def check_rules(path):
    def unique(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError("Duplicate structured report field")
        return result

    evidence = json.loads(path.read_bytes(), object_pairs_hook=unique)
    if (not isinstance(evidence, dict) or evidence.get("route") != ROUTE or evidence.get("dryRun") is not False
            or type(evidence.get("schemaVersion")) is not int or evidence["schemaVersion"] != 1):
        raise ValueError("Expected an applied rule report for this route")
    passes = evidence.get("passes")
    if not isinstance(passes, list) or len(passes) != 1 or not isinstance(passes[0], dict):
        raise ValueError("Expected exactly one project pass")
    step = passes[0]
    if (step.get("pass") != "Fabric 1.16.5 to Forge 1.16.5" or step.get("status") != "ran"
            or any(step.get(key) != [] for key in ("errors", "skipped", "refusals", "fallbacks"))
            or not isinstance(step.get("rules"), list)):
        raise ValueError("Missing or unclean project pass")
    remaining = {"f2f.1165." + name: count for name, count in FIXTURE_COUNTS.items()}
    for rule in step["rules"]:
        if not isinstance(rule, dict) or not isinstance(rule.get("ruleId"), str):
            raise ValueError("Missing rule identity")
        count = remaining.pop(rule["ruleId"], None)
        if (count is None or rule.get("registered") is not True
                or any(type(rule.get(key)) is not int or rule[key] != expected for key, expected in (
                    ("changes", count), ("accepted", count), ("hiddenChanges", 0), ("refused", 0), ("fallbacks", 0)))):
            raise ValueError("Unverified, unexpected or duplicate rule outcome")
    if remaining:
        raise ValueError("Missing fixture rule outcomes")


def verified_cli(distribution, work, producer):
    # Never inherit an outer gate's sibling CLI or extra JARs on its wildcard classpath.
    # The canonical extractor checks the archive digest, lock inventory and each file
    # both inside the ZIP and after extraction into a new directory.
    root = work / "verified-cli"
    if os.path.lexists(root):
        raise ValueError("Expected a fresh CLI extraction directory")
    cli = zip_consumer.extract(distribution, root, producer)
    lock = root / "components.lock.json"
    with zipfile.ZipFile(distribution) as archive:
        if lock.read_bytes() != archive.read(lock.name):
            raise ValueError("Extracted component lock differs from ZIP")
    component = zip_consumer.backend(root, ROUTE)
    return cli, {path.relative_to(root).as_posix(): digest(path) for path in (lock, cli, component)}


def jdk(major):
    for key in (f"MODPORTER_GATE_JAVA_{major}_HOME", f"MODPORTER_JAVA_{major}_HOME"):
        value = os.environ.get(key, "").strip()
        if value:
            home = Path(value).resolve(strict=True)
            break
    else:
        raise KeyError(f"MODPORTER_GATE_JAVA_{major}_HOME")
    version = "1.8" if major == "8" else major
    if not any(line.startswith(f'JAVA_VERSION="{version}.') for line in (home / "release").read_text().splitlines()):
        raise ValueError(f"Expected JDK {major}")
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    args = parser.parse_args()
    work = args.work.resolve(strict=True)
    result = args.result.resolve()
    distribution = args.distribution.resolve(strict=True)
    producer = digest(distribution)
    java21, target, compiler = jdk("21"), jdk("17"), jdk("8")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    source, project, report = work / "source", work / "converted", work / "report.md"
    rules = work / "rules.json"
    if result.parent != work or any(path.exists() for path in (source, project, report, rules, result)):
        raise ValueError("Expected a fresh component work directory and receipt")
    shutil.copytree(BACKEND / "src/test/resources/loom", source)
    wrapper = Path("gradle/wrapper/gradle-wrapper.jar")
    shutil.copyfile(BACKEND.parents[1] / wrapper, source / wrapper)
    cli_env = dict(os.environ, JAVA_HOME=str(java21.parents[1]),
                   PATH=f"{java21.parent}{os.pathsep}{os.environ.get('PATH', '')}")
    cli, verified = verified_cli(distribution, work, producer)
    subprocess.run([cli, "port", "--src", str(source), "--out", str(project),
                    "--from", "fabric@1.16.5", "--to", "forge@1.16.5", "--experimental",
                    "--report", str(report), "--rule-report", str(rules)],
                   check=True, cwd=work, env=cli_env, timeout=900)
    check_rules(rules)
    summary = report.read_text(encoding="utf-8").splitlines()
    if any(f"**Total {field}**: 0" not in [s.removeprefix("- ").strip() for s in summary]
           for field in ("errors", "skipped")):
        raise ValueError("Expected zero migration errors and skipped cases")
    env = dict(os.environ, JAVA_HOME=str(target.parents[1]), GRADLE_USER_HOME=str(home))
    subprocess.run([target, "-cp", project / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    f"-Porg.gradle.java.installations.paths={compiler.parents[1]}",
                    "-Porg.gradle.java.installations.auto-download=false",
                    "jar", "--no-daemon", "--max-workers=3", "--console=plain"],
                   check=True, cwd=project, env=env, timeout=1800)
    artifacts = list((project / "build/libs").glob("*.jar"))
    if len(artifacts) != 1 or digest(distribution) != producer:
        raise ValueError("Missing or ambiguous target artifact, or producer changed")
    with zipfile.ZipFile(artifacts[0]) as built:
        expected = {"org/example/Bootstrap.class", "org/example/BootstrapForgeEntry.class",
                    "org/example/ClientHooks.class", "META-INF/mods.toml", "pack.mcmeta"}
        if not expected.issubset(built.namelist()) or "fabric.mod.json" in built.namelist() or built.testzip():
            raise ValueError("Incomplete or corrupt target mod")
        if json.loads(built.read("pack.mcmeta"))["pack"]["pack_format"] != 6:
            raise ValueError("Wrong resource pack format")
        if len(built.namelist()) != len(set(built.namelist())):
            raise ValueError("Duplicate target entry")
        for name in built.namelist():
            if name.endswith(".class"):
                data = built.read(name)
                if data[:4] != bytes.fromhex("cafebabe") or int.from_bytes(data[6:8], "big") != 52:
                    raise ValueError(f"Expected Java 8 bytecode in {name}")
                if b"net/fabricmc/" in data:
                    raise ValueError(f"Residual Fabric reference in {name}")
    with result.open("x", encoding="utf-8") as stream:
        json.dump(dict(smoke=ROUTE, passed=True, producer=producer, report=report.name, project=project.name,
                       ruleReport=rules.name, verifiedCliSha256=verified,
                       built=[artifacts[0].relative_to(work).as_posix()]), stream, indent=2)


if __name__ == "__main__":
    main()
