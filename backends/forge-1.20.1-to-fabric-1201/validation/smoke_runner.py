"""Standalone component gate. Use the public ZIP launcher with a cold cache."""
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


def distribution_args():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    for name in ("distribution", "work", "result"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--route", required=True, choices=[ROUTE])
    args = parser.parse_args()
    sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
    import zip_consumer
    archive = args.distribution.resolve(strict=True)
    work = args.work.resolve(strict=True)
    if args.result.resolve().parent != work or args.result.exists():
        raise ValueError("Expected a fresh receipt inside the gate workspace")
    producer = zip_consumer.digest(archive)
    dist = work / "dist"
    cli = zip_consumer.extract(archive, dist, producer)
    zip_consumer.backend(dist, ROUTE)
    cache = Path(os.environ["MODPORTER_SDK_CACHE"]).resolve()
    key = zip_consumer.digest(dist / "components.lock.json")[:16]
    lock = cache / (ROUTE + "-" + key) / "sdk.json"
    if lock.parent.exists() or lock.parent.is_symlink():
        raise ValueError("Expected a cold route SDK cache")
    start, end = (part.replace("-", "@", 1) for part in ROUTE.split("-to-"))
    command = [cli, "port", "--experimental", "--from", start, "--to", end]
    return args, archive, producer, work, command, lock


def offline(command, lock, work):
    import zip_consumer
    checksum = zip_consumer.digest(lock)
    subprocess.run([command[0], "sdk", *command[3:], "--offline"], cwd=work, check=True)
    if zip_consumer.digest(lock) != checksum:
        raise ValueError("Offline reuse changed the prepared SDK")
    return checksum


def main():
    args, archive_path, producer, work, command, lock = distribution_args()
    jdk = Path(os.environ["MODPORTER_GATE_JAVA_17_HOME"]).resolve(strict=True)
    java = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    home = Path(os.environ["GRADLE_USER_HOME"]).resolve(strict=True)
    env = dict(os.environ, JAVA_HOME=str(jdk), GRADLE_USER_HOME=str(home),
               PATH=str(jdk / "bin") + os.pathsep + os.environ.get("PATH", ""))
    src, out, report = work / "native", work / "ported", work / "report.md"
    rules = work / "rules.json"
    if any(p.exists() for p in (src, out, report, rules, args.result)):
        raise FileExistsError("Smoke requires fresh input, output, report and result paths")
    shutil.copytree(BACKEND / "src/test/resources/forge1201", src)
    resources = src / "src/main/resources"
    toml = resources / "META-INF/mods.toml"
    toml.write_text(toml.read_text().replace("[[mods]]", f'[[mods]]\nlogoFile="{ICON}"'))
    (resources / ICON).write_bytes(PNG)
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(BACKEND.parents[1] / wrapper, src / wrapper)
    original = snapshot(src)
    subprocess.run([*command, "--src", src, "--out", out, "--report", report, "--rule-report", rules],
                   cwd=work, check=True)
    lock_hash = offline(command, lock, work)
    refusal = verify_refusal([*command, "--offline"], src, work, os.environ)
    if snapshot(src) != original:
        raise RuntimeError("Port modified its source")
    if (out / "src/main/resources/META-INF/mods.toml").exists() or not report.stat().st_size:
        raise RuntimeError("Incomplete migration or empty report")
    applied = verify_report(rules.read_bytes())
    for path in (rules, report):
        check_paths(path, work, home, jdk, lock.parent, archive_path.parent, Path.home())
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
    if digest(archive_path) != producer or digest(lock) != lock_hash:
        raise RuntimeError("Distribution ZIP or SDK lock changed during smoke")
    receipt = dict(passed=True, cliMode="component-launcher", producer=producer, sdkLock=lock_hash, project="ported",
                   report="report.md", built=[jar.relative_to(work).as_posix()], builtSha256=digest(jar),
                   ruleReport="rules.json", ruleReportSha256=digest(rules), rules=applied["rules"],
                   atomicRefusal=refusal, iconSha256=icon_hash)
    with args.result.open("x", encoding="utf-8") as stream:
        json.dump(receipt, stream, indent=2)
        stream.write("\n")


if __name__ == "__main__":
    main()
