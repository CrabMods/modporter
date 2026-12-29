"""Fail-closed smoke for the exact component ZIP shipped by the release workflow."""

import argparse
import sys
import components
import zip_consumer
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile
import forge1122_standalone as forge1122
import legacy_forge_standalone as legacy
from standalone_release_inputs import (
    FIXTURE_ARCHIVE,
    FIXTURE_REVISION,
    fetch_archive,
    sha256,
    stage_gradle_archives,
    verify_archive,
)

ROUTES = (
    ("forge@1.20.1", "neoforge@1.21.1", "port-1211", "21"),
    ("neoforge@1.21.1", "neoforge@26.1.2", "port-2612", "25"),
)


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def runner_command(runner, archive, route, base, receipt):
    return [sys.executable, "-B", runner, "--distribution", archive, "--route", route,
            "--work", base, "--result", receipt]


def component_runners():
    root = Path(__file__).resolve().parents[1]
    return components.load(root).custom_runners(root)


def verify_release_route_coverage(archive):
    routes = zip_consumer.routes(archive)
    expected = {(source, target) for source, target, _, _ in ROUTES}
    listed = set()
    enabled = set()
    for route in routes:
        pair = route["from"], route["to"]
        require(pair not in listed, "Release ZIP contains a duplicate route: " + " -> ".join(pair))
        listed.add(pair)
        status = route["status"]
        require(status in {"PLANNED", "EXPERIMENTAL", "AVAILABLE"}, f"Unknown release route status: {status}")
        if status != "PLANNED":
            enabled.add(pair)
    legacy_enabled = legacy.ROUTE in enabled
    if legacy_enabled:
        expected.add(legacy.ROUTE)
    forge1122_enabled = forge1122.ROUTE in enabled
    if forge1122_enabled:
        expected.add(forge1122.ROUTE)
    expected.update(component_runners())
    unexpected = sorted(enabled - expected)
    if unexpected:
        raise RuntimeError("No standalone coverage for " + ", ".join(" -> ".join(pair) for pair in unexpected))
    require(enabled == expected, "The release ZIP does not enable all independently verified routes")
    return legacy_enabled, forge1122_enabled


def java(home, major):
    home = home.resolve(strict=True)
    release = (home / "release").read_text(encoding="utf-8").splitlines()
    version = next(line.split("=", 1)[1].strip('"') for line in release
                   if line.startswith("JAVA_VERSION="))
    require(version.removeprefix("1.").split(".", 1)[0] == major, f"Expected Java {major} at {home}, found {version}")
    return (home / "bin" / ("java.exe" if os.name == "nt" else "java")).resolve(strict=True)


def run(command, *, cwd, env, log, timeout=2100):
    print(f"Running {log.stem} in {cwd}", flush=True)
    with log.open("wb") as output:
        subprocess.run([str(part) for part in command], cwd=cwd, env=env,
                       stdout=output, stderr=subprocess.STDOUT, check=True, timeout=timeout)


def extract_fixture(work, archive):
    verify_archive(archive, FIXTURE_ARCHIVE)
    with zipfile.ZipFile(archive) as container:
        for member in container.infolist():
            target = (work / member.filename).resolve()
            require(target.is_relative_to(work), f"Unexpected archive member: {member.filename}")
        container.extractall(work)
    fixture = work / f"ConstructionWand-{FIXTURE_REVISION}"
    require((fixture / "gradle.properties").is_file(), "Expected pinned ConstructionWand build input")
    return fixture


def selected_toolchains(selected, homes, java8):
    # A component can need a different JDK for source SDK generation than for the target build.
    profiles = components.load(Path(__file__).resolve().parents[1]).profiles
    if any(profiles[platform]["javaRelease"] == 8 for pair in selected for platform in pair):
        require(java8, "Selected source or target SDK requires --java-8")
        return {**homes, "8": java8.resolve()}
    return homes


def cold_environment(work, homes):
    removed = {"GRADLE_OPTS", "JAVA_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS",
               "_JAVA_OPTIONS", "CLASSPATH", "GRADLE_RO_DEP_CACHE"}
    env = {name: value for name, value in os.environ.items()
           if not name.startswith(("MODPORTER_", "SHOWCASE_")) and name not in removed}
    env.update({
        "GRADLE_USER_HOME": str(work / "gradle-user"),
        "JAVA_HOME": str(homes["21"]),
        "MODPORTER_JAVA_21_HOME": str(homes["21"]),
        "MODPORTER_JAVA_25_HOME": str(homes["25"]),
    })
    return env


def configure_java_toolchains(gradle_home, env, homes):
    toolchains = {f"MODPORTER_GATE_JAVA_{major}_HOME": str(path) for major, path in homes.items()}
    env.update(toolchains)
    (gradle_home / "gradle.properties").write_text(
        f"org.gradle.java.installations.fromEnv={','.join(toolchains)}\n"
        "org.gradle.java.installations.auto-detect=false\n"
        "org.gradle.java.installations.auto-download=false\n",
        encoding="ascii",
    )


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scope", default=os.getenv("MODPORTER_RELEASE_SCOPE"),
                        help="JSON scope computed against the previous published release")
    parser.add_argument("--distribution",type=Path,required=True)
    parser.add_argument("--checksums",type=Path,required=True)
    parser.add_argument("--inputs-dir", type=Path, help="Verified public archives to reuse")
    parser.add_argument("--maven-init-script", type=Path,
                        help="Verified dependency setup for the fresh Gradle home")
    parser.add_argument("--public-central-mirror", action="store_true",
                        help="Use the public Maven Central mirror in the fresh Gradle home")
    parser.add_argument("--work-dir",type=Path,required=True)
    parser.add_argument("--receipt",type=Path,required=True)
    parser.add_argument("--java-8", type=Path, help="JDK 8 for a package containing the old Forge route")
    parser.add_argument("--legacy-cache", type=Path, help="Reusable raw archive cache for Forge")
    parser.add_argument("--java-17",type=Path,required=True)
    parser.add_argument("--java-21",type=Path,required=True)
    parser.add_argument("--java-25",type=Path,required=True)
    args=parser.parse_args()
    work=args.work_dir.resolve()
    require(not work.exists(), f"Cold workspace already exists: {work}")
    work.mkdir(parents=True)
    require(not args.receipt.exists(), "Refusing to overwrite a standalone verification receipt")
    published=args.distribution.resolve(strict=True)
    original_sha=sha256(published)
    require(args.checksums.read_text(encoding="ascii").split()==[original_sha,published.name],
            "Packaged release bytes do not match ZIP checksum")
    legacy_enabled, forge1122_enabled = verify_release_route_coverage(published)
    scope = json.loads(args.scope) if args.scope else None
    enabled = {(start, end) for start, end, *_ in ROUTES}
    if legacy_enabled:
        enabled.add(legacy.ROUTE)
    if forge1122_enabled:
        enabled.add(forge1122.ROUTE)
    runners = component_runners()
    enabled.update(runners)
    selected = {tuple(p) for p in scope["smoke"]} if scope else enabled
    require(selected <= enabled, "Release scope names an unavailable route")
    legacy_enabled = legacy.ROUTE in selected
    forge1122_enabled = forge1122.ROUTE in selected
    consumer=work/"consumer"
    consumer.mkdir()
    archive=shutil.copy2(published,consumer/published.name)
    cli=zip_consumer.extract(archive, consumer/"cli", original_sha)
    sdk_cache=work/"sdk-cache"
    homes={"17":args.java_17.resolve(),"21":args.java_21.resolve(),"25":args.java_25.resolve()}
    homes = selected_toolchains(selected, homes, args.java_8)
    hosts={major:java(home,major) for major,home in homes.items()}
    env=cold_environment(work,homes)
    env["MODPORTER_SDK_CACHE"] = str(sdk_cache)
    env["PATH"] = str(homes["21"] / "bin") + os.pathsep + env["PATH"]
    # The two legacy fixture helpers are called in this process.
    os.environ["MODPORTER_SDK_CACHE"] = str(sdk_cache)
    for major, home in homes.items():
        env[f"MODPORTER_JAVA_{major}_HOME"] = str(home)
    run([cli, "routes"], cwd=consumer, env=env, log=work/"routes.log")
    for route in zip_consumer.routes(archive):
        if route["status"] != "PLANNED":
            require("ID: " + route["id"] + ";" in (work/"routes.log").read_text(encoding="utf8"),
                    "Public launcher omitted " + route["id"])
    gradle_home = Path(env["GRADLE_USER_HOME"])
    gradle_home.mkdir()
    configure_java_toolchains(gradle_home, env, homes)
    if args.inputs_dir is None:
        fixture_archive = work / FIXTURE_ARCHIVE
        if any((a,b) in selected for a,b,*_ in ROUTES):
            fetch_archive(work, FIXTURE_ARCHIVE)
    else:
        fixture_archive = args.inputs_dir / FIXTURE_ARCHIVE
        stage_gradle_archives(args.inputs_dir, gradle_home)
    init_script = args.maven_init_script
    if init_script is None and args.public_central_mirror:
        init_script = Path(__file__).resolve().parents[1] / "gradle/ci-central-mirror.init.gradle"
    if init_script is not None:
        init = gradle_home / "init.d" / "modporter-dependencies.gradle"
        init.parent.mkdir(parents=True)
        shutil.copyfile(init_script, init)
    isolated_java_home=work/"java-user"
    isolated_java_home.mkdir()
    user_option=f"-Duser.home={isolated_java_home}"
    env["JAVA_TOOL_OPTIONS"]=f'"{user_option}"'
    results=[]
    projects = {}
    legacy_sdk = None
    if any((start, end) in selected for start, end, *_ in ROUTES):
        probe=Path(__file__).resolve().with_name("StandaloneLegacySdkProbe.java")
        probe_dir=work/"sdk-probe"
        run([hosts["21"], "-classpath", zip_consumer.classpath(cli.parent), probe, probe_dir], cwd=consumer, env=env, log=work/"legacy-sdk.log")
        graph=json.loads((probe_dir/"source-sdk.json").read_text(encoding="utf-8"))
        require(graph["phase"]=="source" and graph["schema"]=="modporter-legacy-plant-resolved-graph-v1",
                "Packaged resolver did not produce the Forge SDK graph")
        require(graph["platformIdentity"]["resolvedLoaderCoordinate"]=="net.minecraftforge:forge:1.20.1-47.1.33",
                "Packaged resolver produced the wrong Forge SDK coordinate")
        require(not graph["unresolved"], "Packaged resolver graph has unresolved dependencies")

        source=extract_fixture(work, fixture_archive)
        for start,end,name,major in ROUTES:
            if (start, end) not in selected:
                continue
            out=work/name
            report=work/(name+".md")
            options=["--experimental"] if major=="25" else []
            run([cli, "port", "--src", source, "--out", out,
                 "--from", start, "--to", end, "--report", report, *options],
                cwd=consumer, env={**env,"JAVA_HOME":str(homes[major])}, log=work/(name+"-cli.log"))
            text=report.read_text(encoding="utf-8")
            require("**Total errors**: 0" in text and "**Total skipped**: 0" in text,
                    f"Migration report did not record a clean {start} -> {end} conversion")
            wrapper=(out/"gradle/wrapper/gradle-wrapper.jar").resolve(strict=True)
            run([hosts[major], "-classpath", wrapper, "org.gradle.wrapper.GradleWrapperMain",
                 "jar", "--no-daemon", "--console=plain", "--max-workers=3"],
                cwd=out, env={**env,"JAVA_HOME":str(homes[major])}, log=work/(name+"-build.log"))
            binaries=list((out/"build/libs").glob("*.jar"))
            require(binaries, f"No candidate JAR after building {end}")
            results.append({"from":start,"to":end,"reportSha256":sha256(report),
                            "built":[{"name":f.name,"sha256":sha256(f)} for f in sorted(binaries)]})
            projects[start, end] = out
            source=out
        legacy_sdk = graph["platformIdentity"]["resolvedLoaderCoordinate"]
    if legacy_enabled or forge1122_enabled:
        cache = args.legacy_cache or work / "raw-legacy-inputs"
        export_189_dir = (work / "forge189-sdk-export") if forge1122_enabled else None
        legacy_result = legacy.run_legacy(work / "legacy", cache, archive, hosts["8"], hosts["17"], env,
                                          export_189_sdk_dir=export_189_dir, sdk_only=not legacy_enabled)
        if legacy_enabled:
            results.append(legacy_result)
    if forge1122_enabled:
        inputs_root = args.inputs_dir or (work / "forge1122-inputs")
        results.append(forge1122.run_forge1122(work / "forge1122", work / "forge189-sdk-export",
                                               inputs_root, archive, hosts["8"], hosts["17"], env))
    import zip_sdk
    mapping_options = {}
    if runners:
        catalog = components.load(Path(__file__).resolve().parents[1])
        for pair, (route_id, runner) in runners.items():
            if pair not in selected:
                continue
            base = work / runner.parent.name / components.relative(route_id)
            base.mkdir(parents=True, exist_ok=False)
            receipt = base / "result.json"
            args_for_runner = runner_command(runner, archive, route_id, base, receipt)
            for prior in catalog.smoke[route_id].get("requires", []):
                edge = catalog.routes[prior]
                project = projects.get((edge["from"], edge["to"]))
                require(project and project.is_dir(), f"Missing converted prerequisite {prior}")
                args_for_runner.extend(["--source", project])
            run(args_for_runner, cwd=consumer, env=env, log=base / "runner.log",
                timeout=6000 if route_id in zip_sdk.CROSS_LOADER else 2100)
            proof = json.loads(receipt.read_bytes())
            if route_id in zip_sdk.CROSS_LOADER:
                mode = proof["mappings"]
                require(mode in ("official", "yarn") and
                        (route_id in zip_sdk.CROSS_LOADER_FABRIC_ROUTES or mode == "yarn"),
                        f"Invalid smoke mapping for {route_id}")
                mapping_options[route_id] = ["--mappings", mode]
            def artifact(name):
                path = (base / components.relative(name)).resolve(strict=True)
                require(path.is_relative_to(base.resolve()), "Component output escaped its workspace")
                return path
            report = artifact(proof["report"])
            binaries = [artifact(name) for name in proof["built"]]
            projects[pair] = artifact(proof["project"])
            require(proof["passed"] is True and proof["producer"] == original_sha
                    and projects[pair].is_dir() and report.stat().st_size and binaries
                    and all(p.suffix == ".jar" and zipfile.is_zipfile(p) for p in binaries),
                    f"Incomplete component smoke for {route_id}")
            results.append({"from":pair[0], "to":pair[1], "producer":original_sha,
                            "reportSha256":sha256(report),
                            "built":[{"name":p.name, "sha256":sha256(p)} for p in binaries]})
    # Check that port created an offline-ready cache. Never pass an internal lock path.
    cold_routes = []
    for start, end in sorted(selected):
        rid = (start + "-to-" + end).replace("@", "-")
        if rid in zip_sdk.JDKS:
            options = mapping_options[rid] if rid in zip_sdk.CROSS_LOADER else []
            run([cli, "sdk", "--from", start, "--to", end, "--offline", *options],
                cwd=consumer, env=env, log=work/(rid+"-offline.log"))
            cold_routes.append(rid)
    require({(row["from"], row["to"]) for row in results} == selected and len(results) == len(selected),
            "Incomplete or duplicate ZIP smoke results")
    require(sha256(archive)==original_sha and sha256(published)==original_sha,
            "Release ZIP bytes changed during the smoke")
    args.receipt.parent.mkdir(parents=True, exist_ok=True)
    with args.receipt.open("x",encoding="utf-8") as file:
        json.dump({"schema":"modporter-standalone-release-v1","verified":True,
                   "candidateSha256":original_sha,"distribution":"components.zip","sdkRoutes":cold_routes,"fixtureRevision":FIXTURE_REVISION,
                   "publicCentralMirror":args.public_central_mirror,
                   "legacyForgeSdk":legacy_sdk, "scope":scope,
                   "routes":results},file,indent=2)
    print("Cold ZIP release gate passed for",original_sha,flush=True)


if __name__=="__main__":
    main()
