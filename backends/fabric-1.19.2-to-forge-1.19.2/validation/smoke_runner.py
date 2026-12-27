"""Cold component smoke. Only a successful conversion and target build produce a receipt."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tomllib
import zipfile

ROUTE = "fabric-1.19.2-to-forge-1.19.2"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jdk(major):
    home = Path(os.environ[f"MODPORTER_GATE_JAVA_{major}_HOME"]).resolve(strict=True)
    if not any(line.startswith(f'JAVA_VERSION="{major}.') for line in (home / "release").read_text().splitlines()):
        raise ValueError(f"Expected JDK {major}")
    return home / "bin" / ("java.exe" if os.name == "nt" else "java")


def check_rules(path):
    evidence = json.loads(path.read_bytes())
    if evidence["route"] != ROUTE or evidence["dryRun"] is not False or evidence["schemaVersion"] != 1:
        raise ValueError("Wrong route or preview report")
    accepted = set()
    for step in evidence["passes"]:
        if step["status"] != "ran" or any(step[key] for key in ("errors", "skipped", "refusals", "fallbacks")):
            raise ValueError(f"Unclean or missing pass {step['pass']}")
        for rule in step["rules"]:
            if rule["refused"] or rule["fallbacks"] or rule["hiddenChanges"] or not rule["registered"]:
                raise ValueError(f"Unverified rule {rule['ruleId']}")
            if rule["changes"] > 0 and rule["accepted"] == rule["changes"]:
                accepted.add(rule["ruleId"])
    required = {"gradle", "properties", "wrapper", "metadata", "pack", "entrypoint", "client",
                "lifecycle", "tick", "registry", "item-group", "networking", "keybind", "tooltip"}
    if not {"f2f.1192." + rule for rule in required} <= accepted:
        raise ValueError("The fixture did not exercise every migration rule")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", choices=[ROUTE], required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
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
    shutil.copytree(BACKEND / "src/test/resources/loom", source)
    wrapper = Path("gradle/wrapper/gradle-wrapper.jar")
    shutil.copyfile(BACKEND.parents[1] / wrapper, source / wrapper)
    subprocess.run([cli, "-jar", jar, "port", "--src", source, "--out", project,
                    "--from", "fabric@1.19.2", "--to", "forge@1.19.2", "--experimental",
                    "--report", report, "--rule-report", rules], check=True, cwd=work, timeout=900)
    check_rules(rules)
    summary = report.read_text(encoding="utf-8").splitlines()
    if any(f"**Total {field}**: 0" not in [s.removeprefix("- ").strip() for s in summary]
           for field in ("errors", "skipped")):
        raise ValueError("Expected zero migration errors and skipped cases")
    env = dict(os.environ, JAVA_HOME=str(target.parents[1]), GRADLE_USER_HOME=str(home))
    subprocess.run([target, "-cp", project / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "jar", "--no-daemon", "--max-workers=3", "--console=plain"],
                   check=True, cwd=project, env=env, timeout=1800)
    artifacts = list((project / "build/libs").glob("*.jar"))
    if len(artifacts) != 1 or digest(jar) != producer:
        raise ValueError("Missing or ambiguous target artifact, or producer changed")
    with zipfile.ZipFile(artifacts[0]) as built:
        expected = {"org/example/Bootstrap.class", "org/example/ClientHooks.class", "META-INF/mods.toml", "pack.mcmeta"}
        if not expected.issubset(built.namelist()) or "fabric.mod.json" in built.namelist() or built.testzip():
            raise ValueError("Incomplete or corrupt target mod")
        if json.loads(built.read("pack.mcmeta"))["pack"]["pack_format"] != 9:
            raise ValueError("Wrong resource pack format")
        mods = tomllib.loads(built.read("META-INF/mods.toml").decode())
        fabric = json.loads((source / "src/main/resources/fabric.mod.json").read_bytes())
        if (mods["modLoader"] != "javafml" or mods["loaderVersion"] != "[43,)" or
                [mod["modId"] for mod in mods["mods"]] != [fabric["id"]] or
                {d["modId"]: d["versionRange"] for d in mods["dependencies"][fabric["id"]]} !=
                {"minecraft": "[1.19.2]", "forge": "[43.5.0,44)"}):
            raise ValueError("Incorrect Forge descriptor or version bindings")
        for name in built.namelist():
            if name.endswith(".class") and b"net/fabricmc/" in built.read(name):
                raise ValueError(f"Residual Fabric reference in {name}")
    with result.open("x", encoding="utf-8") as stream:
        json.dump(dict(smoke=ROUTE, passed=True, producer=producer, report=report.name, project=project.name,
                       built=[artifacts[0].relative_to(work).as_posix()]), stream, indent=2)


if __name__ == "__main__":
    main()
