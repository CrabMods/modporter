"""Explicit stage driver (convert / build / native + fail-closed verifiers) for scripts/case_graph.py on Forge 1.18.2->1.19.2."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(REPO_ROOT / "scripts"))

from build_forge1192_world_probe import DEFAULT_JDK17, DEFAULT_SDK_WS
from run_forge1192_world import (
    DEFAULT_GRADLE_HOME,
    _build_userdev_jar,
    _collect_libs_jars,
    _filter_jarjar_duplicates,
    _find_at_forge_jar,
    _find_production_jar,
    _mod_root_from_jar,
    run_world_probe,
)
from strict_artifacts import runtime_payload, sha256
from verify_forge1192_world import verify_run_with_audit

DEFAULT_JDK21 = Path(os.getenv("MODPORTER_JAVA_21_HOME") or os.getenv("JAVA_HOME_21_X64")
                     or os.getenv("JAVA_HOME") or ".modporter/jdk21")


def _java_exe(jdk_home: Path) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    cand = jdk_home / "bin" / exe
    if not cand.is_file():
        raise FileNotFoundError(f"Missing java executable at {cand}")
    return str(cand)


def _dir_digest(directory: Path) -> str:
    h = hashlib.sha256()
    for p in sorted(directory.rglob("*")):
        rel = p.relative_to(directory).as_posix()
        if p.is_file():
            h.update(f"F:{rel}:{sha256(p)}\n".encode("utf-8"))
        elif p.is_dir():
            h.update(f"D:{rel}\n".encode("utf-8"))
    return h.hexdigest()


def cmd_convert(args: argparse.Namespace) -> int:
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    project_out = out / "project"
    if project_out.exists():
        shutil.rmtree(project_out)
    report_out = out / "report.md"

    jar = args.jar.resolve(strict=True)
    src = args.src.resolve(strict=True)
    sdk_lock = args.sdk_lock.resolve(strict=True)

    cmd = [
        _java_exe(args.jdk21_home),
        "-jar",
        str(jar),
        "port",
        "--src",
        str(src),
        "--out",
        str(project_out),
        "--from",
        "forge@1.18.2",
        "--to",
        "forge@1.19.2",
        "--experimental",
        "--offline",
        "--sdk-lock",
        str(sdk_lock),
        "--report",
        str(report_out),
    ]
    if args.port_candidates is not None:
        cmd.extend(["--port-catalog", str(args.port_candidates.resolve(strict=True))])

    proc = subprocess.run(cmd, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"ModPorter convert failed with exit {proc.returncode}")

    receipt = {
        "schema": "modporter.forge1192-convert-receipt.v1",
        "producerJar": str(jar),
        "producerSha256": sha256(jar),
        "reportSha256": sha256(report_out),
        "projectDigest": _dir_digest(project_out),
    }
    (out / "convert-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return verify_convert_dir(out, jar, src)


def verify_convert_dir(out: Path, jar: Path, src: Path) -> int:
    receipt_path = out / "convert-receipt.json"
    report_path = out / "report.md"
    project_out = out / "project"
    if not receipt_path.is_file() or not report_path.is_file() or not project_out.is_dir():
        print(f"FAIL: Missing convert artifacts in {out}", file=sys.stderr)
        return 1
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    if receipt.get("producerSha256") != sha256(jar):
        print("FAIL: convert producerSha256 mismatch", file=sys.stderr)
        return 1
    if receipt.get("reportSha256") != sha256(report_path):
        print("FAIL: convert reportSha256 mismatch", file=sys.stderr)
        return 1
    if receipt.get("projectDigest") != _dir_digest(project_out):
        print("FAIL: convert projectDigest mismatch", file=sys.stderr)
        return 1
    report_text = report_path.read_text(encoding="utf-8")
    if "**Total errors**: 0" not in report_text:
        print(f"FAIL: convert report has errors: {report_path}", file=sys.stderr)
        return 1
    scope = subprocess.run(
        [
            sys.executable,
            "-B",
            str(REPO_ROOT / "scripts" / "verify_forge1192_rule_scope.py"),
            "--repo",
            str(REPO_ROOT),
            "--jar",
            str(jar),
            "--upstream",
            str(src),
            "--converted",
            str(project_out),
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    if scope.returncode != 0:
        print(f"FAIL: rule scope/reflection check failed: {(scope.stderr or scope.stdout).strip()}", file=sys.stderr)
        return 1
    return 0


def cmd_build(args: argparse.Namespace) -> int:
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    project_src = args.project.resolve(strict=True)
    gradle_home = args.gradle_home.resolve(strict=True)
    jdk_home = args.jdk_home.resolve(strict=True)

    with tempfile.TemporaryDirectory(prefix="forge1192-build-") as td:
        work_project = Path(td) / "project"
        shutil.copytree(project_src, work_project)

        gradlew = work_project / ("gradlew.bat" if os.name == "nt" else "gradlew")
        if not gradlew.is_file():
            raise FileNotFoundError(f"Missing Gradle wrapper in {work_project}")

        gradle_env = os.environ.copy()
        gradle_env["JAVA_HOME"] = str(jdk_home)
        gradle_env["GRADLE_USER_HOME"] = str(gradle_home)
        gradle_env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
        gradle_env["JAVA_TOOL_OPTIONS"] = "-Duser.language=en -Duser.country=US"

        log_path = out / "gradle-build.log"
        build_cmd = [str(gradlew), "build", "--no-daemon", "--console=plain"]
        if os.getenv("MODPORTER_BUILD_ONLINE", "").strip() != "1":
            build_cmd.append("--offline")
        with log_path.open("w", encoding="utf-8") as lf:
            proc = subprocess.run(
                build_cmd,
                cwd=str(work_project),
                env=gradle_env,
                stdout=lf,
                stderr=subprocess.STDOUT,
                timeout=max(args.timeout, 300),
            )
        if proc.returncode != 0:
            raise RuntimeError(f"Target mod ./gradlew build failed (exit {proc.returncode}); see {log_path}")

        prod_jar = _find_production_jar(work_project)
        mod_root = _mod_root_from_jar(work_project, prod_jar)

        mod_jar_out = out / "mod.jar"
        shutil.copy2(prod_jar, mod_jar_out)
        shutil.copy2(prod_jar, out / prod_jar.name)

        userdev_out = _build_userdev_jar(work_project, prod_jar, out / "target-userdev.jar")

        extras_dir = out / "runtime-extras"
        if extras_dir.exists():
            shutil.rmtree(extras_dir)
        extras_dir.mkdir(parents=True, exist_ok=True)

        libs_jars = _collect_libs_jars(work_project, mod_root)
        deobf_cache = gradle_home / "caches" / "forge_gradle"
        resolved_deps: list[Path] = []
        for lib_jar in libs_jars:
            stem = lib_jar.stem.lower()
            matches = (
                sorted(
                    p for p in deobf_cache.rglob("*.jar")
                    if p.name.lower().startswith(stem) and "mapped_official_1.19.2" in p.name.lower()
                )
                if deobf_cache.is_dir()
                else []
            )
            resolved_deps.append(matches[0] if matches else lib_jar)
        resolved_deps = _filter_jarjar_duplicates(resolved_deps)

        deps_meta = []
        deps_dir = extras_dir / "deps"
        deps_dir.mkdir(parents=True, exist_ok=True)
        for dep in resolved_deps:
            copied = shutil.copy2(dep, deps_dir / dep.name)
            deps_meta.append({"name": copied.name, "sha256": sha256(copied), "runtimePayloadSha256": runtime_payload(copied)})

        at_forge = _find_at_forge_jar(work_project, mod_root)
        at_meta = None
        if at_forge is not None and at_forge.is_file():
            at_copy = shutil.copy2(at_forge, extras_dir / at_forge.name)
            at_meta = {"name": at_copy.name, "sha256": sha256(at_copy)}

        (extras_dir / "extras.json").write_text(json.dumps({"deps": deps_meta, "atForgeJar": at_meta}, indent=2) + "\n", encoding="utf-8")

        receipt = {
            "schema": "modporter.forge1192-build-receipt.v1",
            "modJarName": prod_jar.name,
            "jarSha256": sha256(mod_jar_out),
            "runtimePayloadSha256": runtime_payload(mod_jar_out),
            "userdevSha256": sha256(userdev_out),
            "userdevRuntimePayloadSha256": runtime_payload(userdev_out),
        }
        (out / "build-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")

    return verify_build_dir(out)


def verify_build_dir(out: Path) -> int:
    receipt_path = out / "build-receipt.json"
    mod_jar = out / "mod.jar"
    userdev_jar = out / "target-userdev.jar"
    extras_json = out / "runtime-extras" / "extras.json"
    if not receipt_path.is_file() or not mod_jar.is_file() or not userdev_jar.is_file() or not extras_json.is_file():
        print(f"FAIL: Missing build artifacts in {out}", file=sys.stderr)
        return 1
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    named_name = receipt.get("modJarName")
    named_jar = (out / named_name) if named_name else None
    if named_jar is None or not named_jar.is_file():
        print(f"FAIL: Missing named JAR {named_name}", file=sys.stderr)
        return 1
    if sha256(mod_jar) != receipt.get("jarSha256") or runtime_payload(mod_jar) != receipt.get("runtimePayloadSha256"):
        print("FAIL: mod.jar digest mismatch", file=sys.stderr)
        return 1
    if sha256(named_jar) != receipt.get("jarSha256"):
        print("FAIL: named JAR digest mismatch", file=sys.stderr)
        return 1
    if sha256(userdev_jar) != receipt.get("userdevSha256") or runtime_payload(userdev_jar) != receipt.get("userdevRuntimePayloadSha256"):
        print("FAIL: target-userdev.jar digest mismatch", file=sys.stderr)
        return 1
    extras = json.loads(extras_json.read_text(encoding="utf-8"))
    for dep in extras.get("deps", []):
        dep_path = out / "runtime-extras" / "deps" / dep["name"]
        if not dep_path.is_file() or sha256(dep_path) != dep["sha256"]:
            print(f"FAIL: dep mismatch for {dep_path}", file=sys.stderr)
            return 1
    at_entry = extras.get("atForgeJar")
    if isinstance(at_entry, dict):
        at_path = out / "runtime-extras" / at_entry["name"]
        if not at_path.is_file() or sha256(at_path) != at_entry["sha256"]:
            print(f"FAIL: AT forge jar mismatch for {at_path}", file=sys.stderr)
            return 1
    elif isinstance(at_entry, str) and not (out / "runtime-extras" / at_entry).is_file():
        print(f"FAIL: Missing AT forge jar {at_entry}", file=sys.stderr)
        return 1
    return 0


def cmd_native(args: argparse.Namespace) -> int:
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    extras_dir = args.extras.resolve(strict=True)
    extras = json.loads((extras_dir / "extras.json").read_text(encoding="utf-8"))
    extra_mods = [extras_dir / "deps" / dep["name"] for dep in extras.get("deps", [])]
    extra_mods.extend(p.resolve(strict=True) for p in args.extra_mod)
    at_entry = extras.get("atForgeJar")
    at_name = at_entry["name"] if isinstance(at_entry, dict) else at_entry
    at_forge_jar = (extras_dir / at_name) if at_name else None

    run_world_probe(
        target_project=None,
        output_dir=out,
        sdk_ws=args.sdk_ws.resolve(strict=True),
        gradle_home=args.gradle_home.resolve(strict=True),
        jdk_home=args.jdk_home.resolve(strict=True),
        modporter_jar=args.modporter_jar.resolve() if args.modporter_jar else None,
        extra_mods=extra_mods,
        target_mod_ids=args.target_mod_ids,
        timeout_sec=args.timeout,
        skip_build=True,
        prebuilt_jar=args.mod.resolve(strict=True),
        prebuilt_userdev_jar=args.userdev.resolve(strict=True),
        at_forge_jar=at_forge_jar,
    )
    return verify_native_dir(
        out,
        modporter_jar=args.modporter_jar.resolve() if args.modporter_jar else None,
        diagnostic_evidence=args.diagnostic_evidence.resolve(strict=True) if args.diagnostic_evidence else None,
        audit_out=args.audit_out.resolve() if args.audit_out else None,
    )


def verify_native_dir(
    out: Path,
    *,
    modporter_jar: Path | None = None,
    diagnostic_evidence: Path | None = None,
    audit_out: Path | None = None,
) -> int:
    evidence = (
        json.loads(diagnostic_evidence.read_text(encoding="utf-8"))
        if diagnostic_evidence is not None
        else None
    )
    ok, errors, audit = verify_run_with_audit(
        out,
        repo_root=REPO_ROOT,
        expected_modporter_jar=modporter_jar,
        diagnostic_evidence=evidence,
    )
    if audit_out is not None and audit is not None:
        audit_out.parent.mkdir(parents=True, exist_ok=True)
        audit_out.write_text(json.dumps(audit, indent=2) + "\n", encoding="utf-8")
    if not ok:
        for err in errors:
            print(f"FAIL: {err}", file=sys.stderr)
        return 1
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_conv = sub.add_parser("convert")
    p_conv.add_argument("--jar", type=Path, required=True)
    p_conv.add_argument("--src", type=Path, required=True)
    p_conv.add_argument("--sdk-lock", type=Path, required=True)
    p_conv.add_argument("--port-candidates", type=Path, default=None)
    p_conv.add_argument("--jdk21-home", type=Path, default=DEFAULT_JDK21)
    p_conv.add_argument("--out", type=Path, required=True)

    p_vconv = sub.add_parser("verify-convert")
    p_vconv.add_argument("--jar", type=Path, required=True)
    p_vconv.add_argument("--src", type=Path, required=True)
    p_vconv.add_argument("--out", type=Path, required=True)

    p_build = sub.add_parser("build")
    p_build.add_argument("--project", type=Path, required=True)
    p_build.add_argument("--gradle-home", type=Path, default=DEFAULT_GRADLE_HOME)
    p_build.add_argument("--jdk-home", type=Path, default=DEFAULT_JDK17)
    p_build.add_argument("--timeout", type=int, default=300)
    p_build.add_argument("--out", type=Path, required=True)

    p_vbuild = sub.add_parser("verify-build")
    p_vbuild.add_argument("--out", type=Path, required=True)

    p_nat = sub.add_parser("native")
    p_nat.add_argument("--mod", type=Path, required=True)
    p_nat.add_argument("--userdev", type=Path, required=True)
    p_nat.add_argument("--extras", type=Path, required=True)
    p_nat.add_argument("--extra-mod", type=Path, action="append", default=[])
    p_nat.add_argument("--modporter-jar", type=Path, default=None)
    p_nat.add_argument("--diagnostic-evidence", type=Path, default=None)
    p_nat.add_argument("--audit-out", type=Path, default=None)
    p_nat.add_argument("--sdk-ws", type=Path, default=DEFAULT_SDK_WS)
    p_nat.add_argument("--gradle-home", type=Path, default=DEFAULT_GRADLE_HOME)
    p_nat.add_argument("--jdk-home", type=Path, default=DEFAULT_JDK17)
    p_nat.add_argument("--target-mod-ids", default="")
    p_nat.add_argument("--timeout", type=int, default=420)
    p_nat.add_argument("--out", type=Path, required=True)

    p_vnat = sub.add_parser("verify-native")
    p_vnat.add_argument("--modporter-jar", type=Path, default=None)
    p_vnat.add_argument("--diagnostic-evidence", type=Path, default=None)
    p_vnat.add_argument("--audit-out", type=Path, default=None)
    p_vnat.add_argument("--out", type=Path, required=True)

    args = parser.parse_args(argv)
    if args.cmd == "convert":
        return cmd_convert(args)
    if args.cmd == "verify-convert":
        return verify_convert_dir(args.out.resolve(), args.jar.resolve(strict=True), args.src.resolve(strict=True))
    if args.cmd == "build":
        return cmd_build(args)
    if args.cmd == "verify-build":
        return verify_build_dir(args.out.resolve())
    if args.cmd == "native":
        return cmd_native(args)
    if args.cmd == "verify-native":
        return verify_native_dir(
            args.out.resolve(),
            modporter_jar=args.modporter_jar.resolve(strict=True) if args.modporter_jar else None,
            diagnostic_evidence=args.diagnostic_evidence.resolve(strict=True) if args.diagnostic_evidence else None,
            audit_out=args.audit_out.resolve() if args.audit_out else None,
        )
    raise AssertionError(args.cmd)


if __name__ == "__main__":
    raise SystemExit(main())
