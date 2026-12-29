"""Standalone component smoke runner exercising the installed components.zip CLI."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE = "forge-1.16.5-to-fabric-1.16.5"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def resolve_jdk(explicit, *env_keys):
    exe = "java.exe" if os.name == "nt" else "java"
    candidates = [explicit] if explicit else []
    for key in env_keys:
        value = os.environ.get(key, "").strip()
        if value:
            candidates.append(Path(value))
    for home in candidates:
        resolved = home.expanduser().resolve()
        if (resolved / "bin" / exe).is_file():
            return resolved
    raise FileNotFoundError(f"Could not locate JDK containing bin/{exe} from {env_keys}")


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
    parser.add_argument("--distribution", required=True, type=Path)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--offline-build", action="store_true")
    args = parser.parse_args()

    repo_root = BACKEND.parents[1]
    sys.path.insert(0, str(repo_root / "scripts"))
    import zip_consumer

    distribution = args.distribution.resolve(strict=True)
    cli_root = distribution.parent / "cli"
    cli = str(zip_consumer.launcher(cli_root))
    producer_hash = digest(distribution)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    sdk_lock = zip_consumer.prepared_lock(distribution, args.route)

    jdk17 = resolve_jdk(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME", "JAVA_HOME")
    java17 = jdk17 / "bin" / ("java.exe" if os.name == "nt" else "java")
    gradle_home = (args.gradle_home or Path(os.environ.get("GRADLE_USER_HOME") or (work / "gradle-user"))).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)
    build_env = dict(os.environ, JAVA_HOME=str(jdk17), GRADLE_USER_HOME=str(gradle_home))
    build_env["PATH"] = str(jdk17 / "bin") + os.pathsep + build_env.get("PATH", "")

    src, out, report = work / "native", work / "ported", work / "report.md"
    rules, bad, negative = work / "rules.json", work / "conflict", work / "refusal.json"
    if any(p.exists() for p in (src, out, report, rules, bad, negative, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")

    shutil.copytree(BACKEND / "src/test/resources/forge1165", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(repo_root / wrapper, src / wrapper)

    port_cmd = [
        cli, "port",
        "--experimental",
        "--from", "forge@1.16.5",
        "--to", "fabric@1.16.5",
    ]
    subprocess.run(
        [*port_cmd, "--src", str(src), "--out", str(out), "--report", str(report), "--rule-report", str(rules)],
        cwd=work, check=True,
    )
    if not sdk_lock.is_file():
        raise RuntimeError(f"Public zero-lock port did not populate expected SDK cache: {sdk_lock}")
    sdk = json.loads(sdk_lock.read_text(encoding="utf-8"))
    with zipfile.ZipFile(sdk_lock.parent / sdk["target"]["path"]) as target:
        if "net/minecraft/client/option/KeyBinding.class" not in target.namelist():
            raise RuntimeError("Expected Yarn 1.16.5+build.10 class_304 in named target SDK")
    lock_hash = digest(sdk_lock)
    check_report(rules, work)
    if str(work) in report.read_text(encoding="utf-8"):
        raise RuntimeError("Nonportable Markdown report")
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")

    shutil.copytree(src, bad)
    lamp = bad / "src/main/java/org/example/Lamp.java"
    mod_id = dict(line.split("=", 1) for line in (src / "gradle.properties").read_text().splitlines() if line)["mod_id"]
    lamp.write_text(
        """package org.example;
import net.minecraftforge.fml.common.Mod;
@Mod(Lamp.ID)
public class Lamp {
    public static final String ID = "%s";
    public Lamp() { onInitialize(); }
    static void onInitialize(Object... args) {}
}
""" % mod_id,
        encoding="utf-8",
    )
    before = snapshot(bad)
    rejected = subprocess.run(
        [*port_cmd, "--offline", "--src", str(bad), "--out", str(bad), "--rule-report", str(negative)],
        cwd=work,
    )
    if rejected.returncode == 0 or snapshot(bad) != before:
        raise RuntimeError("Initializer conflict was accepted or changed the input")
    check_report(negative, work, refusal=True)

    remap_cmd = [
        str(java17), "-cp", str(out / wrapper), "org.gradle.wrapper.GradleWrapperMain",
        "remapJar", "--no-daemon", "--console=plain", "--max-workers=2",
    ]
    if args.offline_build:
        remap_cmd.append("--offline")
    subprocess.run(remap_cmd, cwd=out, env=build_env, check=True)
    jar, = [f for f in (out / "build/libs").glob("*.jar")
            if not f.name.endswith(("-sources.jar", "-dev.jar", "-javadoc.jar"))]
    props = dict(line.split("=", 1) for line in (src / "gradle.properties").read_text().splitlines() if line)
    verify_package(jar, props)
    if digest(distribution) != producer_hash or digest(sdk_lock) != lock_hash:
        raise RuntimeError("Distribution or SDK lock changed during smoke")
    receipt = dict(
        passed=True, producer=producer_hash, sdkLock=lock_hash, project="ported",
        report="report.md", ruleReport="rules.json", atomicRefusal=True,
        refusal="refusal.json", built=[jar.relative_to(work).as_posix()],
    )
    args.result.parent.mkdir(parents=True, exist_ok=True)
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
