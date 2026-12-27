"""Standalone component gate. Requires a prepared route-specific private SDK lock."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE = "forge-1.18.2-to-fabric-1.18.2"
BACKEND = Path(__file__).resolve().parents[1]

# Exact (visible edits, accepted matches) for the checked-in project. Scope edits are
# 27 removed imports plus the three retained Item/KeyMapping type references.
EXPECTED = {
    "layout": (0, 0), "sdk": (0, 0), "gradle": (4, 0), "metadata": (2, 0),
    "scope": (30, 0), "entrypoint": (12, 4), "registry": (3, 1),
    "lifecycle": (1, 1), "tick": (2, 2), "interaction": (2, 2), "command": (1, 1),
    "keybinding": (1, 1), "render": (1, 1), "tooltip": (1, 1),
}


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("Ambiguous rule report")
    return fields


def verify_report(path):
    report = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
    if (type(report.get("schemaVersion")) is not int or report["schemaVersion"] != 1
            or report.get("route") != ROUTE or report.get("dryRun") is not False
            or not isinstance(report.get("passes"), list) or len(report["passes"]) != 1):
        raise ValueError("Expected one applied pass on the 1.18.2 route")
    result, = report["passes"]
    if (result.get("pass") != "Forge 1.18.2 to Fabric 1.18.2 (PROTOCOL_V1)" or result.get("status") != "ran"
            or any(result.get(key) != [] for key in ("errors", "skipped", "refusals", "fallbacks"))):
        raise ValueError("Skipped or blocked migration pass")
    expected = {"forge1182.fabric1182." + key: counts for key, counts in EXPECTED.items()}
    for rule in result["rules"]:
        counts = expected.pop(rule["ruleId"], None)
        if (counts is None or rule.get("registered") is not True
                or any(type(rule.get(k)) is not int for k in ("changes", "accepted", "hiddenChanges", "refused", "fallbacks"))
                or (rule["changes"], rule["accepted"]) != counts
                or any(rule[k] != 0 for k in ("hiddenChanges", "refused", "fallbacks"))):
            raise ValueError("Unexpected rule or unverified outcome")
    if expected:
        raise ValueError("Missing registered rule outcomes")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FORGE1182_FABRIC1182_SDK_LOCK"))
    args = parser.parse_args()
    if not args.sdk_lock:
        parser.error("Provide --sdk-lock or FORGE1182_FABRIC1182_SDK_LOCK for the paired 1.18.2 SDKs")
    lock = args.sdk_lock.resolve(strict=True)
    producer = args.jar.resolve(strict=True)
    producer_hash, lock_hash = digest(producer), digest(lock)
    work = args.work.resolve(strict=True)
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home))
    src, out, report = work / "native", work / "ported", work / "report.md"
    rules = work / "rule-report.json"
    if any(p.exists() for p in (src, out, report, rules, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    shutil.copytree(BACKEND / "src/test/resources/forge1182", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    subprocess.run([java, "-jar", producer, "port", "--src", src, "--out", out, "--experimental",
                    "--from", "forge@1.18.2", "--to", "fabric@1.18.2", "--offline",
                    "--sdk-lock", lock, "--report", report, "--rule-report", rules], env=env, cwd=work, check=True)
    rules_hash = digest(rules)
    verify_report(rules)
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    subprocess.run([java, "-cp", out / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "remapJar", "--no-daemon", "--console=plain", "--max-workers=2"],
                   cwd=out, env=env, check=True)
    jar, = [f for f in (out / "build/libs").glob("*.jar")
            if not f.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    with zipfile.ZipFile(jar) as archive:
        descriptor = json.loads(archive.read("fabric.mod.json"))
        entries = descriptor["entrypoints"]
        if ("META-INF/mods.toml" in archive.namelist() or not entries["main"] or not entries["client"]
                or any(name.replace(".", "/") + ".class" not in archive.namelist()
                       for name in entries["main"] + entries["client"])):
            raise RuntimeError("Missing or conflicting packaged entrypoints")
    if digest(producer) != producer_hash or digest(lock) != lock_hash or digest(rules) != rules_hash:
        raise RuntimeError("Producer, SDK lock or rule report changed during smoke")
    receipt = dict(passed=True, producer=producer_hash, sdkLock=lock_hash, project="ported",
                   report="report.md", ruleReport=rules.name, ruleReportSha256=rules_hash,
                   built=[jar.relative_to(work).as_posix()])
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
