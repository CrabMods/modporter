"""Standalone component gate. Requires a prepared route-specific private SDK lock."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROUTE = "forge-1.16.5-to-fabric-1.16.5"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_report(path, work, *, refusal=False):
    text = path.read_text(encoding="utf-8")
    data = json.loads(text)
    if (data["schemaVersion"] != 1 or data["route"] != ROUTE or data["dryRun"] is not False
            or str(work) in text or work.as_posix() in text):
        raise RuntimeError("Wrong route, mode or nonportable report")
    run, = data["passes"]
    if run["status"] != "ran" or run["errors"] or run["skipped"] or run["fallbacks"]:
        raise RuntimeError("Incomplete component pass")
    prefix = "forge1165.fabric1165."
    rules = {item["ruleId"]: item for item in run["rules"]}
    if len(rules) != len(run["rules"]) or any(
            not r["registered"] or r["hiddenChanges"] or r["fallbacks"] for r in rules.values()):
        raise RuntimeError("Duplicate, hidden, unregistered or fallback outcome")
    if refusal:
        decision, = run["refusals"]
        if (decision["ruleId"] != prefix + "entrypoint" or decision["line"] <= 1
                or decision["file"].replace("\\", "/") != "src/main/java/org/example/Lamp.java"
                or "initializer conflicts" not in decision["reason"]
                or any(r["accepted"] or r["changes"] for r in rules.values())
                or sum(r["refused"] for r in rules.values()) != 1):
            raise RuntimeError("Expected only a guarded initializer refusal")
        return
    expected = {"gradle": (4, 0), "metadata": (2, 0), "registry": (3, 1), "entrypoint": (12, 4),
                "lifecycle": (1, 1), "tick": (2, 2), "interaction": (2, 2), "command": (1, 1),
                "keybinding": (1, 1), "tooltip": (1, 1)}
    if run["refusals"] or any(r["refused"] for r in rules.values()):
        raise RuntimeError("Unexpected refusal")
    for key, counts in expected.items():
        item = rules[prefix + key]
        if (item["changes"], item["accepted"]) != counts:
            raise RuntimeError(f"Incorrect edit or match count for {key}")


def snapshot(root):
    return {path.relative_to(root): (path.stat().st_ino, path.stat().st_mtime_ns,
                                     digest(path) if path.is_file() else None)
            for path in [root, *root.rglob("*")]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FORGE1165_FABRIC1165_SDK_LOCK"))
    args = parser.parse_args()
    if not args.sdk_lock:
        parser.error("Provide --sdk-lock or FORGE1165_FABRIC1165_SDK_LOCK for the paired 1.16.5 SDKs")
    lock = args.sdk_lock.resolve(strict=True)
    producer = args.jar.resolve(strict=True)
    producer_hash, lock_hash = digest(producer), digest(lock)
    work = args.work.resolve(strict=True)
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home))
    src, out, report = work / "native", work / "ported", work / "report.md"
    rules, bad, negative = work / "rules.json", work / "conflict", work / "refusal.json"
    sdk = json.loads(lock.read_text(encoding="utf-8"))
    with zipfile.ZipFile(lock.parent / sdk["target"]["path"]) as target:
        if "net/minecraft/client/option/KeyBinding.class" not in target.namelist():
            raise RuntimeError("Expected Yarn 1.16.5+build.10 class_304 in named target SDK")
    if any(p.exists() for p in (src, out, report, rules, bad, negative, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    shutil.copytree(BACKEND / "src/test/resources/forge1165", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    port = [java, "-jar", producer, "port", "--experimental", "--from", "forge@1.16.5",
            "--to", "fabric@1.16.5", "--offline", "--sdk-lock", lock]
    shutil.copytree(src, bad)
    lamp = bad / "src/main/java/org/example/Lamp.java"
    lamp.write_text("""package org.example;
import net.minecraftforge.fml.common.Mod;
@Mod(Lamp.ID)
public class Lamp {
    public static final String ID = "%s";
    public Lamp() { onInitialize(); }
    static void onInitialize(Object... args) {}
}
""" % dict(line.split("=", 1) for line in (src / "gradle.properties").read_text().splitlines()
           if line)["mod_id"], encoding="utf-8")
    before = snapshot(bad)
    rejected = subprocess.run([*port, "--src", bad, "--out", bad, "--rule-report", negative], env=env, cwd=work)
    if rejected.returncode == 0 or snapshot(bad) != before:
        raise RuntimeError("Initializer conflict was accepted or changed the input")
    check_report(negative, work, refusal=True)
    subprocess.run([*port, "--src", src, "--out", out, "--report", report, "--rule-report", rules],
                   env=env, cwd=work, check=True)
    check_report(rules, work)
    if str(work) in report.read_text(encoding="utf-8"):
        raise RuntimeError("Nonportable Markdown report")
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    subprocess.run([java, "-cp", out / wrapper, "org.gradle.wrapper.GradleWrapperMain",
                    "remapJar", "--offline", "--no-daemon", "--console=plain", "--max-workers=2"],
                   cwd=out, env=env, check=True)
    jar, = [f for f in (out / "build/libs").glob("*.jar")
            if not f.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    props = dict(line.split("=", 1) for line in (src / "gradle.properties").read_text(encoding="utf-8").splitlines()
                 if line)
    verify_package(jar, props)
    if digest(producer) != producer_hash or digest(lock) != lock_hash:
        raise RuntimeError("Producer or SDK lock changed during smoke")
    receipt = dict(passed=True, producer=producer_hash, sdkLock=lock_hash, project="ported",
                   report="report.md", ruleReport="rules.json", atomicRefusal=True,
                   refusal="refusal.json", built=[jar.relative_to(work).as_posix()])
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


def verify_package(jar, props):
    with zipfile.ZipFile(jar) as archive:
        descriptor = json.loads(archive.read("fabric.mod.json"))
        entries = descriptor["entrypoints"]
        names = archive.namelist()
        if (names.count("fabric.mod.json") != 1 or "META-INF/mods.toml" in names
                or descriptor["id"] != props["mod_id"] or descriptor["version"] != props["mod_version"]
                or descriptor["depends"] != {"minecraft": "1.16.5", "java": ">=8",
                                             "fabricloader": ">=0.16.10", "fabric": "0.42.0+1.16"}
                or entries != {"main": ["org.example.Lamp", "org.example.Hooks"],
                               "client": ["org.example.Display", "org.example.Keys"]}):
            raise RuntimeError("Unexpected loader metadata or entrypoint order")
        for entry in entries["main"] + entries["client"]:
            name = entry.replace(".", "/") + ".class"
            if names.count(name) != 1:
                raise RuntimeError(f"Missing or duplicate entrypoint {entry}")
            data = archive.read(name)
            if (data[:4] != bytes.fromhex("cafebabe") or int.from_bytes(data[6:8], "big") != 52
                    or b"net/minecraftforge/" in data):
                raise RuntimeError(f"Expected Java 8 entrypoint without Forge linkage: {entry}")


if __name__ == "__main__":
    main()
