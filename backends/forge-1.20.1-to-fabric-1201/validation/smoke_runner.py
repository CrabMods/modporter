"""Standalone component gate. Requires a prepared route-specific private SDK lock."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE = "forge-1.20.1-to-fabric-1.20.1"
BACKEND = Path(__file__).resolve().parents[1]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def snapshot(root):
    entries = {}
    for path in sorted(root.rglob("*")):
        if path.is_symlink() or not (path.is_dir() or path.is_file()):
            raise RuntimeError("Unexpected entry in smoke project")
        entries[path.relative_to(root).as_posix()] = None if path.is_dir() else digest(path)
    return hashlib.sha256(json.dumps(entries, sort_keys=True).encode()).hexdigest()


def verify_refusal(command, src, work, env):
    project = work / "refusal"
    shutil.copytree(src, project)
    # Valid on the Forge classpath, intentionally unmapped on the Yarn classpath.
    probe = project / "src/main/java/org/example/Unmapped.java"
    with probe.open("x", encoding="utf-8") as stream:
        stream.write("package org.example; class Unmapped { net.minecraft.world.item.ItemStack stack; }\n")
    before = snapshot(project)
    for mode in ("preview", "apply"):
        report = work / f"refusal-{mode}.json"
        if report.exists():
            raise FileExistsError(report)
        dry = mode == "preview"
        args = [*command, "--src", project, "--out", project, "--rule-report", report]
        if dry:
            args.append("--dry-run")
        result = subprocess.run(args, env=env, cwd=work)
        if result.returncode <= 0 or snapshot(project) != before:
            raise RuntimeError(f"Expected a clean refusal with unchanged project in {mode}")
        data = json.loads(report.read_bytes())
        step, = data["passes"]
        refusal, = step["refusals"]
        if (data["schemaVersion"] != 1 or data["route"] != ROUTE or data["dryRun"] is not dry
                or step["status"] != "ran" or step["errors"] or step["skipped"] or step["fallbacks"]
                or refusal["ruleId"] != "forge2fabric.scope" or Path(refusal["file"]) != probe
                or not refusal["reason"].startswith("Fabric target rejected:")
                or [r["ruleId"] for r in step["rules"] if r["refused"]] != [refusal["ruleId"]]
                or sum(r["refused"] for r in step["rules"]) != 1
                or any(r[k] for r in step["rules"] for k in ("changes", "hiddenChanges", "accepted", "fallbacks"))):
            raise RuntimeError(f"Unexpected rule outcomes for late target refusal in {mode}")
    return {"rule": "forge2fabric.scope", "snapshot": before, "modes": ["preview", "apply"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--result", required=True, type=Path)
    parser.add_argument("--sdk-lock", type=Path, default=os.environ.get("FORGE1201_FABRIC1201_SDK_LOCK"))
    parser.add_argument("--dependencies", type=Path, help="Pinned modporter_dependencies.py for wrapper preparation")
    parser.add_argument("--pipeline", help="Dependency pipeline for the generated Fabric project")
    args = parser.parse_args()
    if bool(args.dependencies) != bool(args.pipeline):
        parser.error("Provide --dependencies and --pipeline together")
    if not args.sdk_lock:
        parser.error("Provide --sdk-lock or FORGE1201_FABRIC1201_SDK_LOCK for the paired 1.20.1 SDKs")
    lock = args.sdk_lock.resolve(strict=True)
    producer = args.jar.resolve(strict=True)
    producer_hash, lock_hash = digest(producer), digest(lock)
    work = args.work.resolve(strict=True)
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home))
    src, out, report = work / "native", work / "ported", work / "report.md"
    if any(p.exists() for p in (src, out, report, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    shutil.copytree(BACKEND / "src/test/resources/forge1201", src)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    command = [java, "-jar", producer, "port", "--experimental", "--from", "forge@1.20.1",
               "--to", "fabric@1.20.1", "--offline", "--sdk-lock", lock]
    refusal = verify_refusal(command, src, work, env)
    original = snapshot(src)
    subprocess.run([*command, "--src", src, "--out", out, "--report", report], env=env, cwd=work, check=True)
    if snapshot(src) != original:
        raise RuntimeError("Port modified its source")
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    if args.dependencies:
        subprocess.run([sys.executable, "-B", args.dependencies.resolve(strict=True), "prepare",
                        "--pipeline", args.pipeline, "--wrapper", out / "gradle/wrapper/gradle-wrapper.properties",
                        "--gradle-home", home], env=env, cwd=work, check=True)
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
    if digest(producer) != producer_hash or digest(lock) != lock_hash:
        raise RuntimeError("Producer or SDK lock changed during smoke")
    receipt = dict(passed=True, producer=producer_hash, sdkLock=lock_hash, project="ported",
                   report="report.md", built=[jar.relative_to(work).as_posix()], builtSha256=digest(jar),
                   atomicRefusal=refusal)
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
