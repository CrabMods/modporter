"""Standalone component gate. Requires a prepared route-specific private SDK lock."""
import argparse
import base64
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
ICON = "Signal-lamp.png"
# A one-pixel RGB PNG. Exercise resource copying through the CLI and Loom.
PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGN4dVYYAARvActYKF6UAAAAAElFTkSuQmCC")
PASS = "Forge 1.20.1 to Fabric 1.20.1 (PROTOCOL_V1)"
# (visible edits, accepted source constructs) for the bundled fixture.
EXPECTED = {"forge2fabric." + name: counts for name, counts in {
    "layout": (0, 0), "sdk": (0, 0), "gradle": (4, 0), "metadata": (2, 0),
    "scope": (29, 0), "entrypoint": (16, 4), "registry": (4, 1),
    "lifecycle": (2, 1), "tick": (4, 2), "interaction": (4, 2), "command": (2, 1),
    "keybinding": (2, 1), "render": (2, 1), "tooltip": (2, 1),
}.items()}


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON key")
        result[key] = value
    return result


def read_json(raw):
    def invalid_constant(_):
        raise ValueError("Non-finite JSON number")
    return json.loads(raw, object_pairs_hook=unique_object, parse_constant=invalid_constant)


def verify_report(raw, *, dry=False, refusal_file=None):
    data = read_json(raw)
    if (type(data["schemaVersion"]) is not int or data["schemaVersion"] != 1
            or data["route"] != ROUTE or data["dryRun"] is not dry
            or not isinstance(data["passes"], list) or len(data["passes"]) != 1):
        raise ValueError("Unexpected rule report schema, route, mode or pass count")
    step, = data["passes"]
    if (step["pass"] != PASS or step["status"] != "ran"
            or any(step[key] != [] for key in ("errors", "skipped", "fallbacks"))
            or not isinstance(step["rules"], list) or len(step["rules"]) != len(EXPECTED)):
        raise ValueError("Missing or blocked Forge to Fabric pass")
    failed = refusal_file is not None
    if not failed:
        if step["refusals"] != []:
            raise ValueError("Unexpected refusal on apply")
    else:
        refusal, = step["refusals"]
        if (refusal["ruleId"] != "forge2fabric.scope" or refusal["file"] != refusal_file
                or type(refusal["line"]) is not int or refusal["line"] != 1
                or not refusal["reason"].startswith("Fabric target rejected:")):
            raise ValueError("Wrong refusal cause or location")
    seen = set()
    for rule in step["rules"]:
        name = rule["ruleId"]
        if name in seen or name not in EXPECTED or rule["registered"] is not True:
            raise ValueError("Duplicate, unknown or unregistered rule")
        seen.add(name)
        changes, accepted = (0, 0) if failed else EXPECTED[name]
        expected = dict(changes=changes, accepted=accepted, hiddenChanges=0, fallbacks=0,
                        refused=int(failed and name == "forge2fabric.scope"))
        for key, value in expected.items():
            if type(rule[key]) is not int or rule[key] != value:
                raise ValueError(f"Unexpected {name} {key}: expected {value}, got {rule[key]!r}")
    return step


def check_paths(path, *roots):
    text = path.read_text(encoding="utf-8").replace("\\\\", "\\").replace("\\", "/")
    if any(root.as_posix() in text for root in roots):
        raise ValueError("Host path exposed in report")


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
        stream.write("package org.example; class Unmapped { net.minecraftforge.event.server.ServerStartedEvent event; }\n")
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
        verify_report(report.read_bytes(), dry=dry, refusal_file=probe.relative_to(project).as_posix())
        check_paths(report, work, Path.home())
    return {"rule": "forge2fabric.scope", "snapshot": before, "modes": ["preview", "apply"]}


def verify_icon(archive, descriptor):
    if (descriptor.get("icon") != ICON or archive.namelist().count(ICON) != 1
            or archive.read(ICON) != PNG):
        raise RuntimeError("Expected the declared, byte-identical root icon in the remapped jar")
    return hashlib.sha256(PNG).hexdigest()


def verify_and_unpack_components(archive_path, dest):
    if dest.exists():
        raise FileExistsError(dest)
    archive_sha = digest(archive_path)
    with zipfile.ZipFile(archive_path) as z:
        if z.testzip() is not None:
            raise ValueError("Corrupt components ZIP archive")
        lock = read_json(z.read("components.lock.json"))
        if lock.get("format") != 1 or lock.get("api") != 1:
            raise ValueError("Unsupported components.lock.json format or API")
        producer_sha = lock.get("producerSha256")
        if not isinstance(producer_sha, str) or len(producer_sha) != 64 or any(c not in "0123456789abcdef" for c in producer_sha):
            raise ValueError("Invalid producerSha256 in components.lock.json")
        files = lock.get("files")
        if not isinstance(files, dict) or not files:
            raise ValueError("Missing files map in components.lock.json")
        if sorted(z.namelist()) != sorted([*files.keys(), "components.lock.json"]):
            raise ValueError("Unexpected components ZIP contents")
        for name, expected_sha in files.items():
            if (not isinstance(name, str) or not name or "\\" in name or ":" in name
                    or name.startswith("/") or ".." in name.split("/")):
                raise ValueError(f"Unsafe entry in components.lock.json: {name}")
            if hashlib.sha256(z.read(name)).hexdigest() != expected_sha:
                raise ValueError(f"SHA-256 mismatch for {name} in components ZIP")
        dest.mkdir(parents=True)
        z.extractall(dest)
    launcher = dest / ("modporter.cmd" if os.name == "nt" else "modporter")
    if not launcher.is_file():
        raise ValueError("Missing modporter CLI launcher in components ZIP")
    if os.name != "nt":
        launcher.chmod(0o755)
    return launcher, producer_sha, archive_sha


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    cli_group = parser.add_mutually_exclusive_group(required=True)
    cli_group.add_argument("--jar", type=Path)
    cli_group.add_argument("--components-zip", type=Path)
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
    lock_hash = digest(lock)
    work = args.work.resolve(strict=True)
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home),
               PATH=str(jdk / "bin") + os.pathsep + os.environ.get("PATH", ""))
    src, out, report = work / "native", work / "ported", work / "report.md"
    rules = work / "rules.json"
    if any(p.exists() for p in (src, out, report, rules, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    extra_roots = []
    if args.components_zip is not None:
        comp_zip = args.components_zip.resolve(strict=True)
        dist_dir = work / "dist"
        launcher, producer_hash, comp_zip_hash = verify_and_unpack_components(comp_zip, dist_dir)
        command = [str(launcher), "port", "--experimental", "--from", "forge@1.20.1",
                   "--to", "fabric@1.20.1", "--offline", "--sdk-lock", lock]
        extra_roots.extend([comp_zip.parent, dist_dir])
        cli_mode = "component-launcher"
        producer = None
    else:
        producer = args.jar.resolve(strict=True)
        producer_hash = digest(producer)
        comp_zip = None
        comp_zip_hash = None
        command = [java, "-jar", producer, "port", "--experimental", "--from", "forge@1.20.1",
                   "--to", "fabric@1.20.1", "--offline", "--sdk-lock", lock]
        extra_roots.append(producer.parent)
        cli_mode = "producer-jar"
    shutil.copytree(BACKEND / "src/test/resources/forge1201", src)
    resources = src / "src/main/resources"
    toml = resources / "META-INF/mods.toml"
    toml.write_text(toml.read_text().replace("[[mods]]", f'[[mods]]\nlogoFile="{ICON}"'))
    (resources / ICON).write_bytes(PNG)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    refusal = verify_refusal(command, src, work, env)
    original = snapshot(src)
    subprocess.run([*command, "--src", src, "--out", out, "--report", report, "--rule-report", rules],
                   env=env, cwd=work, check=True)
    if snapshot(src) != original:
        raise RuntimeError("Port modified its source")
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    applied = verify_report(rules.read_bytes())
    for path in (rules, report):
        check_paths(path, work, home, jdk, lock.parent, *extra_roots, Path.home())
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
        descriptor = read_json(archive.read("fabric.mod.json"))
        icon_hash = verify_icon(archive, descriptor)
        entries = descriptor["entrypoints"]
        if ("META-INF/mods.toml" in archive.namelist() or not entries["main"] or not entries["client"]
                or any(name.replace(".", "/") + ".class" not in archive.namelist()
                       for name in entries["main"] + entries["client"])):
            raise RuntimeError("Missing or conflicting packaged entrypoints")
    if (producer is not None and digest(producer) != producer_hash) or (
            comp_zip is not None and digest(comp_zip) != comp_zip_hash) or digest(lock) != lock_hash:
        raise RuntimeError("Producer, components ZIP or SDK lock changed during smoke")
    receipt = dict(passed=True, cliMode=cli_mode, producer=producer_hash, sdkLock=lock_hash, project="ported",
                   report="report.md", built=[jar.relative_to(work).as_posix()], builtSha256=digest(jar),
                   ruleReport="rules.json", ruleReportSha256=digest(rules), rules=applied["rules"],
                   atomicRefusal=refusal, iconSha256=icon_hash)
    if comp_zip_hash is not None:
        receipt["componentZipSha256"] = comp_zip_hash
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
