"""Orchestrate Forge 1.16.5 paired dedicated-server (initial + reopen) and silent client world verification."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import time
import zipfile

from build_forge1165_world_probe import build_all, sha256_file

SCRIPTS_DIR = Path(__file__).resolve().parent
RUNTIME_SESSION_PS1 = SCRIPTS_DIR / "Invoke-ModporterRuntimeSession.ps1"


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def mapped_coordinate(role: str, source: Path) -> str:
    # ForgeGradle stores remapped artifacts by Maven coordinate across workspaces.
    # Bound the path length on Windows, retaining per-input and per-role separation.
    digest = sha256_file(source)
    return f"mp{digest[:24]}:{role}{digest[24:36]}:1.0"


def prepare_runner_classpath(
    runner_dir: Path,
    template_mdk_dir: Path,
    gradle_user_home: Path,
    gradle_java_home: Path,
    candidate_jar: Path,
    dep_jars: list[Path],
    probe_jar: Path,
    mod_id: str,
) -> dict[str, object]:
    runner_dir.mkdir(parents=True, exist_ok=True)
    wrapper_src = template_mdk_dir / "gradle/wrapper"
    wrapper_dst = runner_dir / "gradle/wrapper"
    if wrapper_dst.exists():
        shutil.rmtree(wrapper_dst)
    shutil.copytree(wrapper_src, wrapper_dst)
    for script in ("gradlew", "gradlew.bat"):
        src_script = template_mdk_dir / script
        if src_script.is_file():
            shutil.copy2(src_script, runner_dir / script)

    (runner_dir / "settings.gradle").write_text(
        """pluginManagement {
    repositories {
        gradlePluginPortal()
        maven { url = 'https://maven.minecraftforge.net/' }
    }
}
rootProject.name = 'modporter-runner'
""",
        encoding="utf-8",
    )

    flat_repo = runner_dir / "flatrepo"
    flat_repo.mkdir(parents=True, exist_ok=False)
    sources = [("candidate", candidate_jar), *((f"dep{idx}", dep) for idx, dep in enumerate(dep_jars))]
    coordinates = []
    for role, source in sources:
        coordinate = mapped_coordinate(role, source)
        _, artifact, version = coordinate.split(":")
        shutil.copy2(source, flat_repo / f"{artifact}-{version}.jar")
        coordinates.append(coordinate)

    deps_block = "\n".join(
        [
            *(f"    implementation fg.deobf('{coord}')" for coord in coordinates),
            f"    implementation files('{probe_jar.as_posix()}')",
        ]
    )
    spec_file = runner_dir / "launch-spec.json"
    build_gradle = f"""plugins {{
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}}
version = '1.0.0'
group = 'com.modporter.runner'
java.toolchain.languageVersion = JavaLanguageVersion.of(8)
minecraft {{
    mappings channel: 'snapshot', version: '20210309-1.16.5'
    runs {{
        client {{
            workingDirectory project.file('run')
            mods {{
                "{mod_id}" {{ source sourceSets.main }}
            }}
        }}
        server {{
            workingDirectory project.file('run')
            args '--nogui'
        }}
    }}
}}
repositories {{
    flatDir {{ dir 'flatrepo' }}
    mavenCentral()
}}
dependencies {{
    minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'
{deps_block}
}}
tasks.register('exportLaunchSpec') {{
    dependsOn 'prepareRunClient', 'prepareRunServer'
    doLast {{
        def cp = project.configurations.runtimeClasspath.files.collect {{ it.absolutePath }}
        def spec = [
            classpath: cp,
            nativesDirectory: project.file('build/natives').absolutePath,
            assetsDirectory: new File('{gradle_user_home.as_posix()}/caches/forge_gradle/assets').absolutePath,
            assetIndex: '1.16',
            mcpMappings: 'snapshot_20210309-1.16.5',
            mcpVersion: '20210115.111550',
            forgeVersion: '36.2.42',
            mcVersion: '1.16.5',
        ]
        new File('{spec_file.as_posix()}').setText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(spec)), 'UTF-8')
    }}
}}
"""
    (runner_dir / "build.gradle").write_text(build_gradle, encoding="utf-8")

    env = os.environ.copy()
    env["JAVA_HOME"] = str(gradle_java_home)
    env["PATH"] = f"{gradle_java_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_user_home)

    gradlew = runner_dir / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.run(
        [str(gradlew), "exportLaunchSpec", "--offline", "--no-daemon"],
        cwd=runner_dir,
        env=env,
        check=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    spec = json.loads(spec_file.read_text(encoding="utf-8"))
    for (role, source), coordinate in zip(sources, coordinates):
        group, artifact, version = coordinate.split(":")
        matches = [Path(p) for p in spec["classpath"] if Path(p).name.startswith(f"{artifact}-{version}_mapped_")]
        if len(matches) != 1 or group not in matches[0].parts:
            raise ValueError(f"Missing or ambiguous mapped classpath for {role}: {coordinate}")
        with zipfile.ZipFile(source) as original, zipfile.ZipFile(matches[0]) as mapped:
            descriptor = "META-INF/mods.toml"
            if (role == "candidate" or descriptor in original.namelist()) and original.read(descriptor) != mapped.read(descriptor):
                raise ValueError(f"Wrong mapped mod descriptor for {role}: {coordinate}")
    # Keep full runtimeClasspath (including deobfuscated flatDir candidate/dep JARs and probe JAR)
    # on -cp and do not set MOD_CLASSES so Forge's ClasspathLocator loads every mods.toml + AT JAR directly.
    return spec


def unpack_jar(jar_path: Path, dst_dir: Path) -> None:
    dst_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jar_path) as zf:
        zf.extractall(dst_dir)


def run_runtime_session(
    *,
    runtime_dir: Path,
    java8_home: Path,
    jvm_args: list[str],
    main_class: str,
    program_args: list[str],
    classpath: list[str],
    runtime_kind: str,
    receipt_path: Path,
    extra_env: dict[str, str],
    timeout_seconds: int = 240,
) -> None:
    runtime_dir.mkdir(parents=True, exist_ok=True)
    java_exe = java8_home / "bin" / ("java.exe" if os.name == "nt" else "java")

    def ps_quote(val: str) -> str:
        return "'" + val.replace("'", "''") + "'"

    launch_script = runtime_dir / f"launch-{runtime_kind}.ps1"
    jvm_array = ", ".join(ps_quote(a) for a in jvm_args)
    prog_array = ", ".join(ps_quote(a) for a in program_args)
    script_body = f"""Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$jvmArgs = @({jvm_array})
$progArgs = @({prog_array})
& {ps_quote(str(java_exe))} @jvmArgs -cp $env:MODPORTER_LAUNCH_CP {ps_quote(main_class)} @progArgs
exit $LASTEXITCODE
"""
    launch_script.write_text(script_body, encoding="utf-8")

    pwsh = shutil.which("pwsh") or shutil.which("powershell")
    if not pwsh:
        raise RuntimeError("pwsh or powershell is required to invoke Invoke-ModporterRuntimeSession.ps1")

    env = os.environ.copy()
    env.pop("MOD_CLASSES", None)
    env.update(extra_env)
    env["MODPORTER_LAUNCH_CP"] = os.pathsep.join(classpath)
    cmd = [
        pwsh,
        "-NoProfile",
        "-NonInteractive",
        "-File",
        str(RUNTIME_SESSION_PS1),
        "-ProjectRoot",
        str(runtime_dir),
        "-RuntimeDirectory",
        str(runtime_dir),
        "-Executable",
        str(launch_script),
        "-RuntimeKind",
        runtime_kind,
        "-ReceiptPath",
        str(receipt_path),
        "-TimeoutSeconds",
        str(timeout_seconds),
    ]
    proc = subprocess.run(
        cmd,
        cwd=runtime_dir,
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(
            f"Runtime session ({runtime_kind}) failed (rc={proc.returncode}):\n"
            f"STDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}"
        )


def verify_probe_receipt(probe_path: Path, runtime_dir: Path, label: str) -> None:
    if probe_path.is_file():
        payload = json.loads(probe_path.read_text(encoding="utf-8"))
        if payload.get("passed") is True:
            return
    log_path = runtime_dir / "logs/latest.log"
    tail = "\n".join(log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-60:]) if log_path.is_file() else "<no latest.log>"
    raise RuntimeError(f"Runtime probe receipt missing or failed for {label} ({probe_path}):\n{tail}")


def write_server_config(server_dir: Path, port: int) -> None:
    server_dir.mkdir(parents=True, exist_ok=True)
    (server_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (server_dir / "server.properties").write_text(
        "\n".join(
            [
                "server-ip=127.0.0.1",
                f"server-port={port}",
                "online-mode=false",
                "enable-command-block=true",
                "spawn-protection=0",
                "level-name=world",
                "level-type=flat",
                # Supply the full 1.16 flat-world codec input instead of an empty object.
                'generator-settings={"structures":{"structures":{}},"layers":[{"height":1,"block":"minecraft:bedrock"},'
                '{"height":2,"block":"minecraft:dirt"},{"height":1,"block":"minecraft:grass_block"}],"biome":"minecraft:plains"}',
                "max-tick-time=120000",
                "",
            ]
        ),
        encoding="utf-8",
    )


def write_silent_client_config(client_dir: Path) -> None:
    (client_dir / "config").mkdir(parents=True, exist_ok=True)
    (client_dir / "config/fml.toml").write_text("splashscreen = false\n", encoding="utf-8")
    (client_dir / "options.txt").write_text(
        "\n".join(
            [
                "version:2586",
                "fullscreen:false",
                "pauseOnLostFocus:false",
                "soundCategory_master:0.0",
                "maxFps:60",
                "renderDistance:4",
                "overrideWidth:854",
                "overrideHeight:480",
                "skipMultiplayerWarning:true",
                "",
            ]
        ),
        encoding="utf-8",
    )


def run_paired(args: argparse.Namespace) -> dict[str, object]:
    run_dir = args.run_dir.resolve()
    if run_dir.exists() and any(run_dir.iterdir()):
        raise ValueError(f"Refusing non-empty run-dir to avoid mixed runtime state: {run_dir}")
    run_dir.mkdir(parents=True, exist_ok=True)

    candidate_jar = args.candidate_jar.resolve(strict=True)
    dep_jars = [p.resolve(strict=True) for p in args.dep_jar]
    # Parallel cases cannot rebuild an agent or probe that another JVM still uses.
    probe_out = args.probe_cache.resolve() / hashlib.sha256(str(run_dir).encode("utf-8")).hexdigest()[:20]
    probe_receipt = build_all(args.gradle_java_home.resolve(), args.sdk_json.resolve(), probe_out)
    agent_jar = Path(probe_receipt["agentJar"])
    probe_jar = Path(probe_receipt["probeJar"])

    runner_dir = run_dir / "runner"
    spec = prepare_runner_classpath(
        runner_dir=runner_dir,
        template_mdk_dir=args.template_mdk_dir.resolve(strict=True),
        gradle_user_home=args.gradle_user_home.resolve(strict=True),
        gradle_java_home=args.gradle_java_home.resolve(strict=True),
        candidate_jar=candidate_jar,
        dep_jars=dep_jars,
        probe_jar=probe_jar,
        mod_id=args.mod_id,
    )

    common_env = {
        "MCP_MAPPINGS": str(spec["mcpMappings"]),
        "MCP_VERSION": str(spec["mcpVersion"]),
        "FORGE_VERSION": str(spec["forgeVersion"]),
        "FORGE_GROUP": "net.minecraftforge",
        "MC_VERSION": str(spec["mcVersion"]),
    }

    # 1. Dedicated server - initial world creation, placement, entity tick, save
    srv_init = run_dir / "server-initial"
    init_port = find_free_port()
    write_server_config(srv_init, init_port)
    state_file = run_dir / "server-state.json"
    srv_init_probe = srv_init / "server-probe.json"
    run_runtime_session(
        runtime_dir=srv_init,
        java8_home=args.java8_home.resolve(),
        jvm_args=[
            "-Xmx2G",
            "-Dforge.logging.markers=REGISTRIES",
            "-Dforge.logging.console.level=info",
            "-Dmodporter.probe.role=server",
            "-Dmodporter.probe.phase=initial",
            f"-Dmodporter.probe.targetModId={args.mod_id}",
            f"-Dmodporter.probe.receipt={srv_init_probe}",
            f"-Dmodporter.probe.stateFile={state_file}",
        ],
        main_class="net.minecraftforge.userdev.LaunchTesting",
        program_args=["--nogui"],
        classpath=list(spec["classpath"]),
        runtime_kind="server",
        receipt_path=srv_init / "session.json",
        extra_env={**common_env, "target": "fmluserdevserver"},
    )
    verify_probe_receipt(srv_init_probe, srv_init, "server-initial")

    # 2. Dedicated server - reopen persisted world in fresh isolated directory
    srv_reopen = run_dir / "server-reopen"
    reopen_port = find_free_port()
    write_server_config(srv_reopen, reopen_port)
    shutil.copytree(srv_init / "world", srv_reopen / "world")
    srv_reopen_probe = srv_reopen / "server-probe.json"
    run_runtime_session(
        runtime_dir=srv_reopen,
        java8_home=args.java8_home.resolve(),
        jvm_args=[
            "-Xmx2G",
            "-Dforge.logging.markers=REGISTRIES",
            "-Dforge.logging.console.level=info",
            "-Dmodporter.probe.role=server",
            "-Dmodporter.probe.phase=reopen",
            f"-Dmodporter.probe.targetModId={args.mod_id}",
            f"-Dmodporter.probe.receipt={srv_reopen_probe}",
            f"-Dmodporter.probe.stateFile={state_file}",
        ],
        main_class="net.minecraftforge.userdev.LaunchTesting",
        program_args=["--nogui"],
        classpath=list(spec["classpath"]),
        runtime_kind="server",
        receipt_path=srv_reopen / "session.json",
        extra_env={**common_env, "target": "fmluserdevserver"},
    )
    verify_probe_receipt(srv_reopen_probe, srv_reopen, "server-reopen")

    # 3. Single-session silent hidden client
    cli_dir = run_dir / "client"
    write_silent_client_config(cli_dir)
    isolation_json = cli_dir / "desktop-isolation.json"
    cli_probe = cli_dir / "client-probe.json"
    screenshot_png = cli_dir / "screenshots/probe-client.png"
    run_runtime_session(
        runtime_dir=cli_dir,
        java8_home=args.java8_home.resolve(),
        jvm_args=[
            "-Xmx2G",
            f"-javaagent:{agent_jar}={isolation_json}",
            "-Dforge.logging.markers=REGISTRIES",
            "-Dforge.logging.console.level=info",
            "-Dmodporter.probe.role=client",
            f"-Dmodporter.probe.targetModId={args.mod_id}",
            f"-Dmodporter.probe.receipt={cli_probe}",
            f"-Dmodporter.probe.screenshot={screenshot_png}",
        ],
        main_class="net.minecraftforge.userdev.LaunchTesting",
        program_args=["--gameDir", str(cli_dir)],
        classpath=list(spec["classpath"]),
        runtime_kind="client",
        receipt_path=cli_dir / "session.json",
        extra_env={
            **common_env,
            "target": "fmluserdevclient",
            "assetIndex": str(spec["assetIndex"]),
            "assetDirectory": str(spec["assetsDirectory"]),
            "nativesDirectory": str(spec["nativesDirectory"]),
        },
    )
    verify_probe_receipt(cli_probe, cli_dir, "client")

    summary = {
        "targetModId": args.mod_id,
        "candidateJar": str(candidate_jar),
        "candidateSha256": sha256_file(candidate_jar),
        "serverInitialPort": init_port,
        "serverReopenPort": reopen_port,
        "isolationReceipt": str(isolation_json),
        "screenshotPath": str(screenshot_png),
    }
    (run_dir / "paired-summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    return summary


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project-root", type=Path, required=True)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--mod-id", required=True)
    parser.add_argument("--candidate-jar", type=Path, required=True)
    parser.add_argument("--dep-jar", type=Path, action="append", default=[])
    parser.add_argument("--sdk-json", type=Path, required=True)
    parser.add_argument("--template-mdk-dir", type=Path, required=True)
    parser.add_argument("--gradle-user-home", type=Path, required=True)
    parser.add_argument("--gradle-java-home", type=Path, required=True)
    parser.add_argument("--java8-home", type=Path, required=True)
    parser.add_argument("--probe-cache", type=Path, required=True)
    args = parser.parse_args()
    summary = run_paired(args)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
