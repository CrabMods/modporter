"""Standalone component gate. Requires a prepared route-specific private SDK lock."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tomllib
import zipfile

ROUTE = "forge-1.19.2-to-fabric-1.19.2"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_rules(path):
    report = json.loads(path.read_bytes())
    if report["route"] != ROUTE or report["schemaVersion"] != 1 or report["dryRun"] is not False:
        raise ValueError("Expected an applied 1.19.2 cross-loader report")
    step, = report["passes"]
    if step["status"] != "ran" or any(step[k] for k in ("errors", "refusals", "skipped", "fallbacks")):
        raise ValueError("Missing or unclean project pass")
    matched = set()
    for rule in step["rules"]:
        if not rule["registered"] or rule["hiddenChanges"] or rule["refused"] or rule["fallbacks"]:
            raise ValueError("Unverified outcome for " + rule["ruleId"])
        if rule["accepted"] > 0:
            matched.add(rule["ruleId"])
    required = {"gradle", "metadata", "entrypoint", "registry", "lifecycle", "tick", "command",
                "interaction", "keybinding", "render", "tooltip"}
    missing = {"forge2fabric." + key for key in required} - matched
    if missing:
        raise ValueError(f"Missing fixture matches: {sorted(missing)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FORGE1192_FABRIC1192_SDK_LOCK"))
    args = parser.parse_args()
    if not args.sdk_lock:
        parser.error("Provide --sdk-lock or FORGE1192_FABRIC1192_SDK_LOCK for the paired 1.19.2 SDKs")
    lock = args.sdk_lock.resolve(strict=True)
    producer = args.jar.resolve(strict=True)
    producer_hash, lock_hash = digest(producer), digest(lock)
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
    shutil.copytree(BACKEND / "src/test/resources/forge1192", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    subprocess.run([java, "-jar", producer, "port", "--src", src, "--out", out, "--experimental",
                    "--from", "forge@1.19.2", "--to", "fabric@1.19.2", "--offline",
                    "--sdk-lock", lock, "--report", report, "--rule-report", rules],
                   env=env, cwd=work, check=True, timeout=900)
    check_rules(rules)
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    subprocess.run([java, "-cp", out / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "remapJar", "--no-daemon", "--console=plain", "--max-workers=2"],
                   cwd=out, env=env, check=True, timeout=1800)
    jar, = [f for f in (out / "build/libs").glob("*.jar")
            if not f.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    with zipfile.ZipFile(jar) as archive:
        descriptor = json.loads(archive.read("fabric.mod.json"))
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
