"""Standalone component gate. Uses the public recipe or an explicit verified lock."""
import argparse
from collections import Counter
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tomllib
import zipfile

ROUTE = "forge-1.19.2-to-fabric-1.19.2"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def unique_fields(pairs):
    fields = {}
    for key, value in pairs:
        if key in fields:
            raise ValueError(f"Duplicate JSON field: {key}")
        fields[key] = value
    return fields


EXPECTED = json.loads((BACKEND / "src/test/resources/forge1192-outcomes.json").read_bytes(),
                      object_pairs_hook=unique_fields)
EDIT = re.compile(r"^- \*\*([^*\r\n]+):([1-9][0-9]*)\*\* - Convert \[([a-z0-9.-]+)]$", re.MULTILINE)


def check_rules(path, markdown):
    report = json.loads(path.read_bytes(), object_pairs_hook=unique_fields)
    if report["route"] != ROUTE or report["schemaVersion"] != 1 or report["dryRun"] is not False:
        raise ValueError("Expected an applied 1.19.2 cross-loader report")
    step, = report["passes"]
    if step["status"] != "ran" or any(step[k] != [] for k in ("errors", "refusals", "skipped", "fallbacks")):
        raise ValueError("Missing or unclean project pass")
    seen = set()
    expected_edits = Counter()
    for rule in step["rules"]:
        key = rule["ruleId"]
        if key in seen or key not in EXPECTED or rule["registered"] is not True:
            raise ValueError(f"Duplicate, foreign or unregistered rule: {key}")
        seen.add(key)
        expected = EXPECTED[key]
        edits = [(key, file, line) for file, lines in expected["edits"].items() for line in lines]
        expected_edits.update(edits)
        counts = dict(accepted=expected["accepted"], changes=len(edits), hiddenChanges=0, refused=0, fallbacks=0)
        if any(type(rule[name]) is not int or rule[name] != count for name, count in counts.items()):
            raise ValueError(f"Wrong fixture outcome for {key}")
    if seen != EXPECTED.keys():
        raise ValueError(f"Missing fixture rules: {sorted(EXPECTED.keys() - seen)}")

    # Schema v1 exposes totals in JSON and individual Change locations only in Markdown.
    text = markdown.read_text(encoding="utf-8")
    actual = Counter((key, file, int(line)) for file, line, key in EDIT.findall(text))
    if (actual != expected_edits or f"**Total changes**: {expected_edits.total()}" not in text.splitlines()
            or "**Mode**: APPLIED" not in text.splitlines()):
        raise ValueError("Wrong fixture edits by rule, file or source line")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FORGE1192_FABRIC1192_SDK_LOCK"))
    args = parser.parse_args()
    producer = args.jar.resolve(strict=True)
    work = args.work.resolve(strict=True)
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    if not any(line.startswith('JAVA_VERSION="17.') for line in (jdk / "release").read_text().splitlines()):
        raise ValueError("Expected a Java 17 SDK")
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home))
    src, out, report = work / "native", work / "ported", work / "report.md"
    rules = work / "rules.json"
    result = args.result.resolve()
    if result.parent != work or any(p.exists() for p in (src, out, report, rules, result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    if args.sdk_lock is not None:
        lock = args.sdk_lock.resolve(strict=True)
    else:
        spec = importlib.util.spec_from_file_location("route_sdk", BACKEND / "validation/prepare_sdk.py")
        recipe = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(recipe)
        lock = Path(recipe.prepare_sdks(work / "sdk", BACKEND.parents[1], gradle_home=home,
                                        jdk17_home=jdk, mappings="yarn")["sdkLock"])
    lock_hash = digest(lock)
    producer_hash = digest(producer)
    shutil.copytree(BACKEND / "src/test/resources/forge1192", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    subprocess.run([java, "-jar", producer, "port", "--src", src, "--out", out, "--experimental",
                    "--from", "forge@1.19.2", "--to", "fabric@1.19.2", "--offline",
                    "--sdk-lock", lock, "--report", report, "--rule-report", rules],
                   env=env, cwd=work, check=True, timeout=900)
    check_rules(rules, report)
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    subprocess.run([java, "-cp", out / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "remapJar", "--no-daemon", "--console=plain", "--max-workers=2"],
                   cwd=out, env=env, check=True, timeout=1800)
    jar, = [f for f in (out / "build/libs").glob("*.jar")
            if not f.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    with zipfile.ZipFile(jar) as archive:
        descriptor = json.loads(archive.read("fabric.mod.json"), object_pairs_hook=unique_fields)
        source = tomllib.loads((src / "src/main/resources/META-INF/mods.toml").read_text(encoding="utf-8"))
        mod, = source["mods"]
        if (descriptor["id"] != mod["modId"] or descriptor["version"] != mod["version"]
                or descriptor["depends"]["minecraft"] != "1.19.2" or archive.testzip()):
            raise RuntimeError("Wrong packaged mod identity, target or corrupt artifact")
        entries = descriptor["entrypoints"]
        if ("META-INF/mods.toml" in archive.namelist() or not entries["main"] or not entries["client"]
                or any(name.replace(".", "/") + ".class" not in archive.namelist()
                       for name in entries["main"] + entries["client"])):
            raise RuntimeError("Missing or conflicting packaged entrypoints")
        for name in archive.namelist():
            if name.endswith(".class") and b"net/minecraftforge/" in archive.read(name):
                raise RuntimeError(f"Residual Forge class reference in {name}")
    if digest(producer) != producer_hash or digest(lock) != lock_hash:
        raise RuntimeError("Producer or SDK lock changed during smoke")
    receipt = dict(passed=True, producer=producer_hash, sdkLock=lock_hash, project="ported",
                   report="report.md", built=[jar.relative_to(work).as_posix()])
    with result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
