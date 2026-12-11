"""Reuse verified exact-JAR native evidence in the existing offline route runner."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import stat
import sys
import xml.etree.ElementTree as ET
import zipfile

from verify_neo2612_acceptance import artifact, read, verify_lane

SCHEMA = "modporter.neo2612-runtime-evidence-reuse.v1"
LANES = ("server", "gametest")
FILE_PIN = re.compile(r"file:(.+)#sha256=([0-9a-f]{64})")
CONFIG = {"targetModId", "targetJarPath", "targetJarSha256", "expectedContentManifestPath",
          "expectedContentManifestSha256", "runtimeDependencies", "pristineWorldPath", "gameTestDatapackRoot"}
MISS = (OSError, ValueError, KeyError, TypeError, AssertionError, RuntimeError, ET.ParseError, zipfile.BadZipFile)


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def encoded(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def physical(path):
    path = Path(path).absolute()
    require(path.resolve(strict=True) == path and
            not (getattr(path.lstat(), "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT),
            f"Linked or redirected input: {path}")
    return path


def digest_file(path):
    path = physical(path)
    require(path.is_file(), f"Not a regular file: {path}")
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def tree(path, ignore=(), *, gradle=False):
    root = physical(path)
    require(root.is_dir(), f"Missing input tree: {root}")
    rows = {}

    def scan(directory):
        for p in directory.iterdir():
            relative = p.relative_to(root)
            if relative.parts[0] in ignore or "__pycache__" in relative.parts:
                continue
            # Only Gradle's locks, access journals and periodic cleanup markers are volatile.
            if gradle and (p.name.endswith(".lock") or p.name in {"gc.properties", "file-access.bin"}):
                continue
            physical(p)
            if p.is_dir():
                scan(p)
            else:
                rows[relative.as_posix()] = digest_file(p)

    scan(root)
    return hashlib.sha256(encoded(rows)).hexdigest()


def target_identity(config, validation_root):
    props = {}
    for line in physical(config).read_text(encoding="utf-8-sig").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        key, eq, value = line.partition("=")
        require(eq and key in CONFIG and key not in props and "\\" not in value and value == value.strip(),
                f"Unrecognized or ambiguous runtime setting: {key}")
        props[key] = value

    def local(key):
        p = Path(props[key])
        return p if p.is_absolute() else validation_root / p

    identity = {"modId": props["targetModId"], "targetJar": digest_file(local("targetJarPath")),
                "expectedContentManifest": digest_file(local("expectedContentManifestPath"))}
    require(identity["targetJar"] == props["targetJarSha256"] and
            identity["expectedContentManifest"] == props["expectedContentManifestSha256"],
            "Runtime input does not match the target config")
    deps = []
    for spec in filter(None, props.get("runtimeDependencies", "").split(";")):
        pin = FILE_PIN.fullmatch(spec)
        require(pin is not None, "A runtime dependency uses an unresolved Maven coordinate")
        p, expected = pin.groups()
        require(Path(p).is_absolute() and digest_file(p) == expected, "Runtime dependency pin differs")
        deps.append(expected)
    identity["runtimeDependencies"] = deps  # classpath order is part of the test
    if props.get("gameTestDatapackRoot"):
        identity["gametestDatapack"] = tree(local("gameTestDatapackRoot"))
    if props.get("pristineWorldPath"):
        identity["pristineWorld"] = tree(local("pristineWorldPath"))
    return identity


def context_fingerprint(request):
    require(request.get("offline") is True and not os.environ.get("MODPORTER_PRIVATE_FRAMEWORK_ROOT"),
            "Reuse requires an offline public runtime")
    root = physical(request["validationRoot"])
    java = physical(request["javaHome"])
    gradle = physical(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
    modules = gradle / "caches" / "modules-2"
    stable_inputs = [modules / "files-2.1", gradle / "wrapper" / "dists"]
    metadata = sorted(modules.glob("metadata-*"))
    require(metadata, "Missing offline dependency resolution metadata")
    stable_inputs.extend(metadata)
    for p in (gradle / "init.d", gradle / "jdks", gradle / "caches" / "neoformruntime",
              gradle / "caches" / "neoform-runtime", gradle / "caches" / "moddev-gradle"):
        if p.exists():
            stable_inputs.append(p)
    verifier = Path(__file__).resolve().parent
    paths = request["proofFiles"]
    require(isinstance(paths, list), "Proof files must have an ordered role list")
    data = dict(schema=SCHEMA,
                platform=[platform.system(), platform.machine(), platform.release(), platform.node()],
                sourceModule=request["sourceModule"],
                target=target_identity(request["targetConfig"], root),
                harness=tree(root, {"build", ".gradle", ".minecraft-mod-testing", ".modporter", ".agents", ".git"}),
                input=tree(request["inputRoot"], {".git"}),
                original=tree(request["originalSourceRoot"], {".git"}),
                proofFiles=[digest_file(p) if p else None for p in paths],
                acceptedGameTestSource=(tree(request["acceptedGameTestSourceRoot"], {".git"})
                                        if request["acceptedGameTestSourceRoot"] else None),
                java=tree(java),
                gradle=[(p.relative_to(gradle).as_posix(), tree(p, gradle=True)) for p in stable_inputs],
                userGradleFiles={p.name: digest_file(p) for p in
                                 (gradle / "gradle.properties", gradle / "init.gradle", gradle / "init.gradle.kts")
                                 if p.exists()},
                verifier=[digest_file(verifier / f) for f in
                          ("verify_neo2612_acceptance.py", "verify_neo2612_direct_data.py", "verify_strict_acceptance.py",
                           Path(__file__).name)],
                runtimeEnv={k: os.environ.get(k) for k in
                            ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "JAVA_OPTS", "GRADLE_OPTS",
                             "PATH", "TZ", "LANG", "LC_ALL", "LD_LIBRARY_PATH", "LD_PRELOAD")})
    return {"fingerprint": hashlib.sha256(encoded(data)).hexdigest(), "target": data["target"],
            "validationRoot": root, "sourceModule": request["sourceModule"]}


def verify_bound_lane(directory, lane, current):
    run = read(physical(directory / "validation-run.json"))
    config = run["targetConfig"]
    require(config == artifact(config["path"]), "Previous runtime config changed")
    require(run["sourceModule"] == current["sourceModule"] and
            target_identity(config["path"], current["validationRoot"]) == current["target"],
            "Previous runtime used different target inputs")
    audited = verify_lane(directory, lane, current["target"]["targetJar"], current["target"]["modId"])
    require(audited["passed"] is True, "Previous runtime no longer passes")
    return audited


def find_reusable(evidence_root, lane, current):
    require(lane in LANES, "Unsupported cached lane")
    evidence_root = physical(evidence_root)
    if not evidence_root.is_dir():
        return None
    try:
        dirs = sorted(evidence_root.glob(f"{lane}-*"), reverse=True)
    except OSError:
        return None
    for directory in dirs:
        try:
            physical(directory)
            binding = read(physical(directory / "runtime-reuse.json"))
            if (binding["schema"], binding["fingerprint"], binding["lane"]) != (
                    SCHEMA, current["fingerprint"], lane):
                continue
            require(binding["runReceipt"] == artifact(directory / "validation-run.json"),
                    "Cached run receipt changed")
            require(verify_bound_lane(directory, lane, current)["receipt"] == binding["runReceipt"],
                    "Previous runtime receipt differs")
            return dict(evidenceDirectory=str(directory), runReceipt=binding["runReceipt"], recycledRuntime=None,
                        reusedRuntime=True, reuseFingerprint=current["fingerprint"])
        except MISS:
            continue
    return None


def remember(directory, lane, current):
    require(lane in LANES, "Unsupported cached lane")
    directory = physical(directory)
    audited = verify_bound_lane(directory, lane, current)
    binding = dict(schema=SCHEMA, fingerprint=current["fingerprint"], lane=lane,
                   runReceipt=audited["receipt"])
    # The binding lives alongside the existing immutable lane receipt, not in a separate cache store.
    with (directory / "runtime-reuse.json").open("xb") as handle:
        handle.write(encoded(binding) + b"\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("fingerprint", "find", "remember"))
    parser.add_argument("request", type=Path)
    parser.add_argument("--expected")
    parser.add_argument("--lane", choices=LANES)
    parser.add_argument("--evidence", type=Path)
    args = parser.parse_args()
    try:
        request = read(args.request)
        # Route wrapper computes once before and after each native lane; a change is a cache miss,
        # regardless of whether the underlying native run itself succeeded.
        current = context_fingerprint(request)
        if args.mode == "fingerprint":
            print(current["fingerprint"])
        elif args.mode == "find":
            if not args.evidence.exists() or args.expected != current["fingerprint"]:
                return 1
            previous = find_reusable(args.evidence, args.lane, current)
            if previous is None:
                return 1
            print(encoded(previous).decode("ascii"))
        elif args.expected == current["fingerprint"]:
            remember(args.evidence, args.lane, current)
        else:
            return 1
        return 0
    except MISS as error:
        print(f"Runtime evidence not reusable: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
