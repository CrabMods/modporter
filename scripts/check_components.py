"""Compute the same impact plan locally and in CI. Default to uncommitted edits."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import components
from release_scope import git, version_only


# Only these routes currently ship a production-scope scanner. Shared changes run all of them.
SCANS = {
    "forge-1.7.10-to-forge-1.8.9": "legacy",
    "forge-1.8.9-to-forge-1.12.2": "forge1122",
    "forge-1.12.2-to-forge-1.16.5": "forge1165",
    "forge-1.16.5-to-forge-1.18.2": "forge1182",
    "forge-1.18.2-to-forge-1.19.2": "forge1192",
    "forge-1.19.2-to-forge-1.20.1": "forge1201",
    "forge-1.20.1-to-forge-1.19.2": "forge1192_backport",
    "neoforge-1.21.1-to-forge-1.20.1": "neo1211_backport",
}


def validation_owners(path):
    if path in {"scripts/verify_fabric_runtime_evidence.py", "scripts/audit_fabric_diagnostics.py"}:
        return {"fabric-1.20.1-to-fabric-1.21.1", "fabric-1.21.1-to-fabric-26.1.2"}
    return {route for route, name in SCANS.items()
            if path in {f"scripts/{prefix}_{name}_world.py" for prefix in ("run", "verify")}
            or path in {f"scripts/verify_{name}_rule_scope.py", f"scripts/build_{name}_world_probe.py",
                        f"scripts/{name}_case_stage.py", f"scripts/prepare_{name}_sdk.py",
                        f"scripts/{name}_diagnostic_audit.py", f"scripts/verify_{name}_inputs.py",
                        f"scripts/build_{name}_srg_table.py"}
            or path.startswith(f"scripts/{name}_probe/")}


def native_routes(selected):
    # Cold smoke may consume an intermediate project. That does not require the
    # prerequisite backend's full native case list.
    return sorted(set(selected["routes"]) | set(selected["revalidate"]))


def plan(changes, catalog, previous=None):
    modules, routes, tasks, scripts, evidence = set(), set(), set(), set(), set()
    full = tools = package = False
    reasons = {}
    for path in sorted(changes):
        owners = catalog.routes_for(path)
        packaged = path in catalog.assets.values()
        if previous:
            owners.update(previous.routes_for(path))
            packaged |= path in previous.assets.values()
        if owners:
            current = owners & catalog.smoke.keys()
            reasons[path] = sorted(owners)
            if not current:
                package = True
                continue
            if "/validation/" in path and not packaged:
                evidence.update(current)
                tools = True
                continue
            if "/src/test/" not in path:
                routes.update(current)
            for name, (directory, spec) in catalog.modules.items():
                if catalog.routes_for(directory + "/") & current:
                    modules.add(name)
                    tasks.add(f":{name}:test")
                    if "/src/test/" not in path:
                        tasks.update(spec.get("testTasks", []))
                        scripts.update(spec.get("pythonTests", []))
            if path.startswith("shared/"):
                tasks.add(":shared-" + path.split("/")[1] + ":test")
            if path.endswith(("/component.json", "/build.gradle.kts")):
                package = True
                scripts.add("test_components.py")
        elif path in {"scripts/check_protocol.py", "docs/rules/protocol-baseline.json", "docs/rules/PROTOCOL_V1.md"}:
            scripts.add("test_protocol_checker.py")
        elif path.startswith("docs/rules/") or path in {
                "scripts/rules.py", "scripts/rule_inventory.py", "scripts/rule_contracts.py"}:
            scripts.add("test_rule_catalog.py")
        elif path == "scripts/export_unified_v2_shadow.py":
            scripts.add("test_unified_rule_v2.py")
        elif path.startswith("scripts/tests/test_") and path.endswith(".py"):
            scripts.add(Path(path).name)
        elif validation_owners(path) & catalog.smoke.keys():
            affected = validation_owners(path) & catalog.smoke.keys()
            evidence.update(affected)
            for directory, spec in catalog.modules.values():
                if catalog.routes_for(directory + "/") & affected:
                    scripts.update(spec.get("pythonTests", []))
        elif path in {".github/workflows/ci.yml", ".github/workflows/release.yml",
                      "scripts/ci_zip.py", "scripts/release_zip.py", "scripts/case_graph.py"}:
            scripts.update(("test_ci_scope.py", "test_components.py", "test_case_graph.py"))
            scripts.update(("test_ci_zip.py", "test_release_zip.py"))
        elif path == "scripts/standalone_release_gate.py":
            scripts.update(("test_legacy_rule_scope.py", "test_strict_artifacts.py", "test_components.py"))
        elif path == "scripts/update_release_readme.py":
            scripts.add("test_update_release_readme.py")
        elif path in {"scripts/check_components.py", "scripts/ci_scope.py", "scripts/release_scope.py",
                      "scripts/release_coverage.py"}:
            scripts.update(("test_release_coverage.py", "test_fabric_to_neoforge_1211_publication.py"))
            scripts.update(("test_ci_zip.py", "test_release_zip.py"))
            scripts.update(("test_ci_scope.py", "test_strict_artifacts.py", "test_components.py",
                            "test_case_graph.py", "test_neo2612_backport_publication.py"))
        elif path.startswith("scripts/"):
            tools = True
            if path == "scripts/components.py":
                full = True
            elif path.startswith(("scripts/verify_", "scripts/strict_", "scripts/reuse_")):
                evidence.update(catalog.smoke)
            elif path.startswith(("scripts/modporter_build", "scripts/run_gradle")):
                full = True
            elif "release" in path or "distribution" in path:
                package = True
        elif path.startswith("src/test/"):
            if path.endswith(".kt") and path.startswith("src/test/kotlin/") and path.endswith("Test.kt") and (
                    Path(path).is_file() and re.search(r"(?m)^class " + re.escape(Path(path).stem) + r"\b",
                                                     Path(path).read_text(encoding="utf-8"))):
                # Only narrow a pure test-file diff. Helpers and fixtures invalidate the suite.
                tasks.add(":testKitTest" if Path(path).stem in {"CompilationVerificationTest",
                          "LegacyPlantResolverTaskDependencyTest"} else ":test")
            else:
                tasks.update({":test", ":testKitTest"})
        elif path == "docs/tested-mods.json" or re.fullmatch("docs/strict-.*[.]json", path):
            scripts.update(("test_tested_mods_catalog.py", "test_update_release_readme.py",
                            "test_strict_artifacts.py"))
        elif path.startswith(("docs/", "examples/", "skills/")) or path.endswith(".md"):
            scripts.add("test_update_release_readme.py")
        else:
            full = True
            reasons[path] = ["shared or unknown input"]
    if full:
        tasks = {"build"}
        package = tools = True
        routes.update(catalog.smoke)
        modules.update(catalog.modules)
    if package:
        tasks.update({":componentZip"})
    if not tools and any(not Path("scripts/tests", s).is_file() for s in scripts):
        tools = True
    check = []
    if not full and len(tasks) == 1 and next(iter(tasks)).endswith((":test", ":testKitTest")) and changes and all(
            "/src/test/kotlin/" in "/" + p and p.endswith("Test.kt") and Path(p).is_file()
            and re.search(r"(?m)^class " + re.escape(Path(p).stem) + r"\b", Path(p).read_text(encoding="utf8"))
            for p in changes):
        check = sorted("*." + Path(p).stem for p in changes)
    scans = sorted(SCANS[key] for key in (routes | evidence) if key in SCANS)
    return dict(scans=scans, full=full, tasks=sorted(tasks), tests=check, modules=sorted(modules),
                routes=sorted(routes), smoke=catalog.closure(sorted(routes)), revalidate=sorted(evidence),
                python=["test_*.py"] if tools else sorted(scripts), reasons=reasons)


def compute(base=None, head=None):
    catalog = components.load()
    if base == "all":
        return plan(["*"], catalog)
    rev = git("rev-parse", "--verify", (base or "HEAD") + "^{commit}")
    diff = ["diff", "--no-renames", "--name-only", "-z", rev]
    if head:
        diff.append(git("rev-parse", "--verify", head + "^{commit}"))
    paths = set(git(*diff).split("\0")) - {""}
    if not head:
        paths.update(set(git("ls-files", "-z", "--others", "--exclude-standard").split("\0")) - {""})
    build = "build.gradle.kts"
    version_bump = build in paths and version_only(
        git("show", f"{rev}:{build}"),
        git("show", f"{head}:{build}") if head else Path(build).read_text(encoding="utf8").strip())
    if version_bump:
        paths.remove(build)
    result = plan(paths, catalog, components.at(git, rev))
    if version_bump:
        result["tasks"] = sorted(set(result["tasks"]) | {":componentZip"})
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="Commit, tag or 'all'. Defaults to HEAD including untracked files.")
    parser.add_argument("--head", help="Use a committed diff (requires that checkout).")
    parser.add_argument("--run", action="store_true")
    parser.add_argument("--package", action="store_true")
    parser.add_argument("--cases", type=Path, default=os.environ.get("MODPORTER_CASE_MANIFEST"), help="Trusted local case graph for the affected routes")
    parser.add_argument("--cache", type=Path, default=os.environ.get("MODPORTER_CASE_CACHE"))
    args = parser.parse_args()
    if args.head:
        components.require(git("rev-parse", args.head+"^{commit}") == git("rev-parse", "HEAD"), "Check out --head first")
    selected = compute(args.base, args.head)
    if args.package:
        selected["tasks"] = sorted(set(selected["tasks"]) | {":componentZip"})
    print(json.dumps(selected, indent=2), flush=True)
    if not args.run:
        return
    # Keep management checks independent of Gradle, producer bytes and native case selection.
    subprocess.run([sys.executable, "-B", "scripts/rules.py", "check"], check=True)
    subprocess.run([sys.executable, "-B", "scripts/rules.py", "check-protocol"], check=True)
    for pattern in selected["python"]:
        subprocess.run([sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests", "-p", pattern], check=True)
    route = "neoforge-1.21.1-to-neoforge-26.1.2"
    if route in native_routes(selected):
        # These tests exercise the PowerShell producer, separate from the Python receipt readers.
        directory = Path("backends") / route / "validation/scripts/tests"
        for pattern in ("test_runtime_log_conditions.py", "test_missing_texture_audit.py",
                        "test_native_gametest_audit.py"):
            components.require((directory / pattern).is_file(), f"Missing diagnostic controls: {pattern}")
            subprocess.run([sys.executable, "-B", "-m", "unittest", "discover",
                            "-s", str(directory), "-p", pattern], check=True)
    if selected["tasks"]:
        cmd = ["build"] if selected["full"] else ["gradle"]
        for task in selected["tasks"]:
            if task == "build":
                continue
            cmd.append(task)
            if task.endswith((":test", ":testKitTest")):
                for test in selected["tests"]:
                    cmd.extend(["--tests", test])
        subprocess.run([sys.executable, "-B", "scripts/run_gradle.py", *cmd, "--build-cache", "--console=plain"], check=True)
    if args.cases and (selected["routes"] or selected["revalidate"]):
        components.require(args.cache is not None, "--cache required for cases")
        cmd = [sys.executable, "-B", "scripts/case_graph.py", str(args.cases), "--cache", str(args.cache)]
        for route in native_routes(selected):
            cmd.extend(["--route", route])
        subprocess.run(cmd, check=True)


if __name__ == "__main__":
    main()
