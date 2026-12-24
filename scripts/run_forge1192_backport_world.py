"""Universal Forge 1.19.2 silent paired Strict world runner."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import time
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "scripts"))

from build_forge1192_backport_world_probe import (
    DEFAULT_JDK17,
    DEFAULT_SDK_WS,
    DEFAULT_WORK_ROOT,
    build_probe,
)
from hidden_desktop import run_hidden_desktop
from strict_artifacts import runtime_key, runtime_payload, sha256

DEFAULT_GRADLE_HOME = Path(os.environ.get("GRADLE_USER_HOME") or (DEFAULT_WORK_ROOT / "sdk" / "gradle-home-1192"))

BOOTSTRAP_MODULE_PREFIXES = (
    "bootstraplauncher-",
    "securejarhandler-",
    "asm-commons-",
    "asm-util-",
    "asm-analysis-",
    "asm-tree-",
    "asm-",
    "JarJarFileSystems-",
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _write_clean_dir(path: Path) -> Path:
    if path.exists():
        shutil.rmtree(path)
    path.mkdir(parents=True, exist_ok=True)
    return path


def _java_exe(jdk_home: Path) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    cand = jdk_home / "bin" / exe
    if not cand.is_file():
        raise FileNotFoundError(f"Missing java binary at {cand}")
    return str(cand)


def _jar_has_mods_toml(jar_path: Path) -> bool:
    try:
        with zipfile.ZipFile(jar_path, "r") as zf:
            return "META-INF/mods.toml" in zf.namelist()
    except zipfile.BadZipFile:
        return False


def _mod_root_from_jar(project_dir: Path, production_jar: Path) -> Path:
    parent = production_jar.parent
    if parent.name in ("libs", "distributions") and parent.parent.name == "build":
        return parent.parent.parent
    return project_dir


def _collect_libs_jars(project_dir: Path, mod_root: Path | None = None) -> list[Path]:
    dirs: list[Path] = []
    for base in (project_dir, mod_root):
        if base is not None:
            d = (base / "libs").resolve()
            if d.is_dir() and d not in dirs:
                dirs.append(d)
    jars: list[Path] = []
    seen: set[Path] = set()
    for d in dirs:
        for jar in sorted(d.glob("*.jar")):
            rp = jar.resolve()
            if rp not in seen:
                seen.add(rp)
                jars.append(jar)
    return jars


def _find_at_forge_jar(project_dir: Path, mod_root: Path | None = None) -> Path | None:
    for base in (mod_root, project_dir):
        if base is None:
            continue
        fg_cache = base / "build" / "fg_cache"
        at_jars = sorted(fg_cache.rglob("forge-*_mapped_official_1.19.2.jar")) if fg_cache.is_dir() else []
        if at_jars:
            return at_jars[0]
    return None


def _find_production_jar(project_dir: Path) -> Path:
    jar_dirs: list[Path] = []
    for rel in (
        Path("build/libs"),
        Path("build/distributions"),
        *([p / "build" / "libs" for p in sorted(project_dir.glob("*")) if p.is_dir()]),
        *([p / "build" / "distributions" for p in sorted(project_dir.glob("*")) if p.is_dir()]),
    ):
        cand = project_dir / rel
        if cand.is_dir() and cand not in jar_dirs:
            jar_dirs.append(cand)
    candidates = [
        p for d in jar_dirs for p in sorted(d.glob("*.jar"))
        if not any(p.name.endswith(s) for s in ("-sources.jar", "-javadoc.jar", "-dev.jar", "-api.jar", "-nodep.jar"))
    ]
    if not candidates:
        raise FileNotFoundError(f"No built production JAR found in {project_dir / 'build' / 'libs'}")
    candidates.sort(key=lambda p: (0 if _jar_has_mods_toml(p) else 1, len(p.name), p.name))
    return candidates[0]


def _build_userdev_jar(project_dir: Path, production_jar: Path, out_jar: Path) -> Path:
    mod_root = _mod_root_from_jar(project_dir, production_jar)
    classes_dir = mod_root / "build" / "classes" / "java" / "main"
    resources_dir = mod_root / "build" / "resources" / "main"
    if not classes_dir.is_dir():
        raise FileNotFoundError(f"Missing compiled classes at {classes_dir}")

    manifest_bytes: bytes | None = None
    refmap_entries: dict[str, bytes] = {}
    bundled_entries: list[tuple[str, bytes]] = []
    with zipfile.ZipFile(production_jar, "r") as prod_zf:
        for info in prod_zf.infolist():
            if info.is_dir():
                continue
            name = info.filename
            if name == "META-INF/MANIFEST.MF":
                manifest_bytes = prod_zf.read(name)
            elif name.endswith(".refmap.json"):
                refmap_entries[name] = prod_zf.read(name)
            elif not (name.startswith("META-INF/") and name.upper().endswith((".SF", ".RSA", ".DSA", ".EC"))):
                bundled_entries.append((name, prod_zf.read(name)))

    out_jar.parent.mkdir(parents=True, exist_ok=True)
    written: set[str] = set()
    with zipfile.ZipFile(out_jar, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        if manifest_bytes is not None:
            zf.writestr("META-INF/MANIFEST.MF", manifest_bytes)
            written.add("META-INF/MANIFEST.MF")
        for ref_name, ref_bytes in sorted(refmap_entries.items()):
            zf.writestr(ref_name, ref_bytes)
            written.add(ref_name)
        for src_root in (classes_dir, resources_dir):
            if not src_root.is_dir():
                continue
            for f in sorted(src_root.rglob("*")):
                if not f.is_file():
                    continue
                rel = f.relative_to(src_root).as_posix()
                if rel in written:
                    continue
                zf.write(f, rel)
                written.add(rel)
        for rel, data in bundled_entries:
            if rel in written:
                continue
            zf.writestr(rel, data)
            written.add(rel)
    return out_jar


def _arg_value(args: list[str], flag: str, default: str = "") -> str:
    for i, item in enumerate(args):
        if item == flag and i + 1 < len(args):
            return str(args[i + 1])
    return default


def _resolve_bootstrap_spec(
    sdk_ws: Path,
    is_client: bool,
    target_project: Path | None = None,
    output_dir: Path | None = None,
    at_forge_jar: Path | None = None,
) -> dict:
    spec = json.loads((sdk_ws / "launch-spec.json").read_text(encoding="utf-8"))
    runtime_cp = [Path(p) for p in spec["runtimeClasspath"]]
    module_jars: list[str] = []
    seen_mods: set[str] = set()
    for prefix in BOOTSTRAP_MODULE_PREFIXES:
        pat = re.compile(rf"^{re.escape(prefix)}\d")
        match = next(
            (p for p in runtime_cp if pat.match(p.name) and p.name.endswith(".jar") and "-natives-" not in p.name),
            None,
        )
        if match is None:
            raise FileNotFoundError(f"Missing BootstrapLauncher module matching {prefix}<version>*.jar")
        if str(match) not in seen_mods:
            seen_mods.add(str(match))
            module_jars.append(str(match))

    kind = "runClient" if is_client else "runServer"
    cp_file = sdk_ws / "build" / "classpath" / f"{kind}_minecraftClasspath.txt"
    if not cp_file.is_file():
        raise FileNotFoundError(f"Missing ForgeGradle classpath file {cp_file}")

    resolved_at_jar: str | None = None
    if at_forge_jar is not None and at_forge_jar.is_file():
        resolved_at_jar = str(at_forge_jar.resolve())
    elif target_project is not None:
        found = _find_at_forge_jar(target_project)
        if found is not None:
            resolved_at_jar = str(found)

    if resolved_at_jar is not None and output_dir is not None:
        patched_cp = output_dir / f"{kind}_minecraftClasspath.txt"
        lines = cp_file.read_text(encoding="utf-8").splitlines()
        rewritten = [
            resolved_at_jar if (Path(line).name.startswith("forge-") and Path(line).name.endswith("_mapped_official_1.19.2.jar")) else line
            for line in lines
        ]
        patched_cp.write_text("\n".join(rewritten) + "\n", encoding="utf-8")
        cp_file = patched_cp

    mapping_zip = next((p for p in runtime_cp if p.name.startswith("mapping-") and p.name.endswith("-mapping.zip")), None)
    if mapping_zip is None:
        mapping_zip = next(
            (Path(line) for line in cp_file.read_text(encoding="utf-8").splitlines()
             if Path(line).name.startswith("mapping-") and Path(line).name.endswith("-mapping.zip")),
            None,
        )
    if mapping_zip is None or not mapping_zip.is_file():
        raise FileNotFoundError("Missing mapping-*-mapping.zip for MCPNamingService")

    props = spec.get("clientProperties" if is_client else "serverProperties") or {}
    run_args = [str(a) for a in (spec.get("clientArgs" if is_client else "serverArgs") or [])]
    assets_dir = Path(spec["gradleUserHome"]) / "caches" / "forge_gradle" / "assets"
    natives_dir = sdk_ws / "build" / "natives"
    raw_asset_index = _arg_value(run_args, "--assetIndex", "1.19").strip()
    asset_index = "1.19" if (not raw_asset_index or raw_asset_index.startswith("{")) else raw_asset_index
    return {
        "modulePath": os.pathsep.join(module_jars),
        "mappingZip": str(mapping_zip),
        "classpathFile": str(cp_file),
        "assetsDir": str(assets_dir),
        "nativesDir": str(natives_dir),
        "ignoreList": str(props.get("ignoreList") or ""),
        "mergeModules": str(props.get("mergeModules") or ""),
        "forgeVersion": _arg_value(run_args, "--fml.forgeVersion", "43.5.0"),
        "mcVersion": _arg_value(run_args, "--fml.mcVersion", "1.19.2"),
        "mcpVersion": _arg_value(run_args, "--fml.mcpVersion", "20220805.130853"),
        "assetIndex": asset_index,
    }


def _write_common_configs(game_dir: Path) -> None:
    cfg = game_dir / "config"
    cfg.mkdir(parents=True, exist_ok=True)
    (cfg / "fml.toml").write_text(
        "versionCheck = false\n"
        "defaultConfigPath = \"defaultconfigs\"\n"
        "splashscreen = false\n"
        "disableOptimizedDFU = true\n"
        "maxThreads = -1\n",
        encoding="utf-8",
    )


def _write_server_configs(server_dir: Path, port: int) -> None:
    _write_common_configs(server_dir)
    (server_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (server_dir / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\n"
        "enable-command-block=true\nspawn-protection=0\nmax-tick-time=120000\n"
        "level-name=world\nlevel-type=minecraft\\:normal\ngamemode=creative\n"
        "difficulty=peaceful\nallow-flight=true\nview-distance=6\n",
        encoding="utf-8",
    )


def _write_client_configs(client_dir: Path) -> None:
    _write_common_configs(client_dir)
    (client_dir / "options.txt").write_text(
        "version:3120\nsoundCategory_master:0.0\npauseOnLostFocus:false\n"
        "fullscreen:false\noverrideWidth:854\noverrideHeight:480\n"
        "guiScale:2\nrenderDistance:4\nskipMultiplayerWarning:true\n"
        "joinedFirstServer:true\ntutorialStep:none\n",
        encoding="utf-8",
    )


def _build_bootstrap_cmd(
    java_exe: str,
    boot_spec: dict,
    is_client: bool,
    extra_jvm_args: list[str],
    probe_classes: Path,
) -> tuple[list[str], dict[str, str]]:
    ignore_list = boot_spec.get("ignoreList") or (
        "bootstraplauncher,securejarhandler,asm-commons,asm-util,asm-analysis,asm-tree,"
        "asm,JarJarFileSystems,client-extra,fmlcore,javafmllanguage,lowcodelanguage,mclanguage,forge-"
    )
    merge_modules = boot_spec.get("mergeModules") or "jna-5.12.1.jar,jna-platform-5.12.1.jar"
    jvm_args = [
        java_exe, "-Xmx2G", "-XX:+IgnoreUnrecognizedVMOptions",
        f"-DlegacyClassPath.file={boot_spec['classpathFile']}",
        f"-DignoreList={ignore_list}",
        f"-DmergeModules={merge_modules}",
        "-Dforge.logging.console.level=info",
        "-Dforge.logging.markers=REGISTRIES",
        "-Dfile.encoding=UTF-8",
        "-Dsun.stdout.encoding=UTF-8",
        "-Dsun.stderr.encoding=UTF-8",
        "-Djava.net.preferIPv6Addresses=system",
        *extra_jvm_args,
        "-cp", boot_spec["mappingZip"],
        "-p", boot_spec["modulePath"],
        "--add-modules", "ALL-MODULE-PATH",
        "--add-opens", "java.base/java.util.jar=cpw.mods.securejarhandler",
        "--add-opens", "java.base/java.lang.invoke=cpw.mods.securejarhandler",
        "--add-exports", "java.base/sun.security.util=cpw.mods.securejarhandler",
        "--add-exports", "jdk.naming.dns/com.sun.jndi.dns=java.naming",
    ]
    if is_client:
        jvm_args.extend([f"-DnativesDirectory={boot_spec['nativesDir']}", "-Dos.name=Windows 10", "-Dos.version=10.0"])
    jvm_args.append("cpw.mods.bootstraplauncher.BootstrapLauncher")
    forge_ver = boot_spec.get("forgeVersion", "43.5.0")
    mc_ver = boot_spec.get("mcVersion", "1.19.2")
    mcp_ver = boot_spec.get("mcpVersion", "20220805.130853")
    asset_index = boot_spec.get("assetIndex", "1.19")
    if is_client:
        prog_args = [
            "--launchTarget", "forgeclientuserdev", "--version", "MOD_DEV",
            "--assetIndex", asset_index, "--assetsDir", boot_spec["assetsDir"],
            "--gameDir", ".", "--username", "ModPorterProbe",
            "--fml.forgeVersion", forge_ver, "--fml.mcVersion", mc_ver,
            "--fml.forgeGroup", "net.minecraftforge", "--fml.mcpVersion", mcp_ver,
        ]
    else:
        prog_args = [
            "--launchTarget", "forgeserveruserdev", "--gameDir", ".",
            "--fml.forgeVersion", forge_ver, "--fml.mcVersion", mc_ver,
            "--fml.forgeGroup", "net.minecraftforge", "--fml.mcpVersion", mcp_ver, "--nogui",
        ]
    env = os.environ.copy()
    env["MCP_MAPPINGS"] = f"official_{mc_ver}"
    env["MOD_CLASSES"] = f"modporterprobe%%{probe_classes}"
    return jvm_args + prog_args, env


def _copy_game_log(game_dir: Path, dest: Path, label: str) -> Path:
    latest = game_dir / "logs" / "latest.log"
    if not latest.is_file():
        raise FileNotFoundError(f"Missing raw game log for {label}: {latest}")
    shutil.copy2(latest, dest)
    return dest


def run_world_probe(
    target_project: Path | None,
    output_dir: Path,
    sdk_ws: Path,
    gradle_home: Path,
    jdk_home: Path,
    modporter_jar: Path | None = None,
    extra_mods: list[Path] | None = None,
    target_mod_ids: str = "",
    timeout_sec: int = 240,
    skip_build: bool = False,
    client_only: bool = False,
    player_placement: bool = False,
    vanilla_control: bool = False,
) -> dict:
    if vanilla_control:
        target_project = None
        target_mod_ids = ""
        skip_build = True
        extra_mods = []
        modporter_jar = None
    elif target_project is None:
        raise ValueError("Either --target-project or --vanilla-control must be supplied")
    target_project = target_project.resolve() if target_project is not None else None
    output_dir = output_dir.resolve()
    sdk_ws = sdk_ws.resolve()
    gradle_home = gradle_home.resolve()
    jdk_home = jdk_home.resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    if (output_dir / "runtime").exists():
        raise FileExistsError(f"Use a fresh game directory: {output_dir}")
    probe_manifest = build_probe(sdk_ws, output_dir / "probe", jdk_home)
    probe_classes = Path(probe_manifest["probeClasses"])
    agent_jar = Path(probe_manifest["agentJar"])

    build_log = output_dir / "gradle-build.log"
    build_exit = 0
    production_jar: Path | None = None
    target_jar_sha256: str | None = None
    userdev_jar: Path | None = None
    mod_root: Path | None = None
    at_forge_jar: Path | None = None
    if not vanilla_control:
        assert target_project is not None
        if not skip_build:
            gradle_env = os.environ.copy()
            gradle_env["JAVA_HOME"] = str(jdk_home)
            gradle_env["GRADLE_USER_HOME"] = str(gradle_home)
            gradle_env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
            gradle_env["JAVA_TOOL_OPTIONS"] = "-Duser.language=en -Duser.country=US"
            gradlew = target_project / ("gradlew.bat" if os.name == "nt" else "gradlew")
            cmd = [str(gradlew), "build", "--no-daemon", "--console=plain"]
            with build_log.open("w", encoding="utf-8") as lf:
                proc = subprocess.run(cmd, cwd=str(target_project), env=gradle_env,
                                      stdout=lf, stderr=subprocess.STDOUT, timeout=max(timeout_sec, 300))
                build_exit = proc.returncode
            if build_exit != 0:
                raise RuntimeError(f"Target mod build failed (exit {build_exit}); see {build_log}")

        production_jar = _find_production_jar(target_project)
        target_jar_sha256 = _sha256(production_jar)
        userdev_jar = _build_userdev_jar(target_project, production_jar, output_dir / "target-userdev.jar")
        mod_root = _mod_root_from_jar(target_project, production_jar)
        at_forge_jar = _find_at_forge_jar(target_project, mod_root)

    runtime_root = output_dir / "runtime"
    server_dir = _write_clean_dir(runtime_root / "server")
    client_dir = _write_clean_dir(runtime_root / "client")
    state_path = output_dir / "placed-state.json"
    ready_flag = output_dir / "server-initial.ready"
    client_done_flag = output_dir / "client.done"
    server_initial_receipt = output_dir / "server-initial-receipt.json"
    server_reopen_receipt = output_dir / "server-reopen-receipt.json"
    client_receipt = output_dir / "client-receipt.json"
    isolation_receipt = output_dir / "desktop-isolation.json"
    screenshot_path = output_dir / "client-screenshot.png"

    resolved_extra_mods = [] if vanilla_control else list(extra_mods or [])
    if not vanilla_control and target_project is not None:
        for lib_jar in _collect_libs_jars(target_project, mod_root):
            deobf_cache = gradle_home / "caches" / "forge_gradle"
            stem = lib_jar.stem.lower()
            matches = (
                sorted(p for p in deobf_cache.rglob("*.jar")
                       if p.name.lower().startswith(stem) and "mapped_official_1.19.2" in p.name.lower())
                if deobf_cache.is_dir() else []
            )
            resolved_extra_mods.append(matches[0] if matches else lib_jar)

    client_mods_dir = client_dir / "mods"
    server_mods_dir = server_dir / "mods"
    client_mods_dir.mkdir(parents=True, exist_ok=True)
    server_mods_dir.mkdir(parents=True, exist_ok=True)
    if userdev_jar is not None:
        shutil.copy2(userdev_jar, client_mods_dir / userdev_jar.name)
        if not client_only:
            shutil.copy2(userdev_jar, server_mods_dir / userdev_jar.name)
    for em in resolved_extra_mods:
        shutil.copy2(em, client_mods_dir / em.name)
        if not client_only:
            shutil.copy2(em, server_mods_dir / em.name)

    port = _free_port()
    _write_server_configs(server_dir, port)
    _write_client_configs(client_dir)

    java_exe = _java_exe(jdk_home)
    server_spec = _resolve_bootstrap_spec(sdk_ws, False, target_project, output_dir, at_forge_jar)
    client_spec = _resolve_bootstrap_spec(sdk_ws, True, target_project, output_dir, at_forge_jar)
    asset_index_path = Path(client_spec["assetsDir"]) / "indexes" / f"{client_spec['assetIndex']}.json"
    if not asset_index_path.is_file():
        raise FileNotFoundError(f"Missing asset index file before client launch: {asset_index_path}")

    srg_to_mcp = sdk_ws / "build" / "createSrgToMcp" / "output.srg"
    mixin_args = ["-Dmixin.env.remapRefMap=true", f"-Dmixin.env.refMapRemappingFile={srg_to_mcp}"] if srg_to_mcp.is_file() else []
    target_id_props = [f"-Dmodporter.probe.targets={target_mod_ids}"] if target_mod_ids else []
    client_only_props = ["-Dmodporter.probe.clientOnly=true"] if client_only else []

    server_initial_cmd, server_env = _build_bootstrap_cmd(
        java_exe, server_spec, False,
        [*mixin_args, "-Dmodporter.probe.mode=server-initial",
         f"-Dmodporter.probe.playerPlacement={str(player_placement).lower()}",
         "-Dmodporter.probe.waitForClient=true",
         f"-Dmodporter.probe.maxServerWaitTicks={max(2400, timeout_sec * 25)}",
         f"-Dmodporter.probe.statePath={state_path}", f"-Dmodporter.probe.readyFlag={ready_flag}",
         f"-Dmodporter.probe.placedFlag={state_path}.placed",
         f"-Dmodporter.probe.clientDoneFlag={client_done_flag}",
         f"-Dmodporter.probe.receiptPath={server_initial_receipt}", *target_id_props, *client_only_props],
        probe_classes,
    )
    client_cmd, client_env = _build_bootstrap_cmd(
        java_exe, client_spec, True,
        [*mixin_args, f"-XX:ErrorFile={output_dir / 'client-hs_err.log'}",
         f"-javaagent:{agent_jar}", f"-Dmodporter.isolation.receipt={isolation_receipt}",
         "-Dmodporter.probe.mode=client",
         f"-Dmodporter.probe.playerPlacement={str(player_placement).lower()}",
         f"-Dmodporter.probe.serverPort={port}",
         f"-Dmodporter.probe.statePath={state_path}", f"-Dmodporter.probe.clientDoneFlag={client_done_flag}",
         f"-Dmodporter.probe.screenshot={screenshot_path}", f"-Dmodporter.probe.receiptPath={client_receipt}",
         *target_id_props],
        probe_classes,
    )

    server_initial_log = output_dir / "server-initial.log"
    client_log = output_dir / "client.log"
    server_initial_game_log = output_dir / "server-initial-game.log"
    client_game_log = output_dir / "client-game.log"
    server_reopen_game_log = output_dir / "server-reopen-game.log"
    server_rc = -1
    server_log_f = server_initial_log.open("w", encoding="utf-8")
    server_proc = subprocess.Popen(server_initial_cmd, cwd=str(server_dir), env=server_env,
                                   stdout=server_log_f, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    client_exit = -1
    try:
        deadline = time.monotonic() + timeout_sec
        while not ready_flag.is_file():
            if server_proc.poll() is not None:
                raise RuntimeError(f"server-initial exited early ({server_proc.returncode}); see {server_initial_log}")
            if time.monotonic() > deadline:
                raise TimeoutError(f"Timed out waiting for server-initial ready flag; see {server_initial_log}")
            time.sleep(0.5)
        try:
            with client_log.open("w", encoding="utf-8") as cf:
                if os.name == "nt":
                    client_exit = run_hidden_desktop(client_cmd, client_dir, cf, env=client_env, timeout_sec=timeout_sec)
                else:
                    cp = subprocess.run(client_cmd, cwd=str(client_dir), env=client_env,
                                        stdout=cf, stderr=subprocess.STDOUT, timeout=timeout_sec)
                    client_exit = cp.returncode
        finally:
            client_done_flag.write_text("done\n", encoding="utf-8")
        _copy_game_log(client_dir, client_game_log, "client")
        if client_exit != 0 or not client_receipt.is_file():
            raise RuntimeError(f"Client exited with code {client_exit}; see {client_log}")
        server_rc = server_proc.wait(timeout=max(10.0, deadline - time.monotonic()))
        _copy_game_log(server_dir, server_initial_game_log, "server-initial")
    except BaseException:
        if server_proc.poll() is None:
            server_proc.kill()
        raise
    finally:
        server_log_f.close()

    server_reopen_cmd, _ = _build_bootstrap_cmd(
        java_exe, server_spec, False,
        [*mixin_args, "-Dmodporter.probe.mode=server-reopen",
         f"-Dmodporter.probe.statePath={state_path}",
         f"-Dmodporter.probe.receiptPath={server_reopen_receipt}", *target_id_props, *client_only_props],
        probe_classes,
    )
    server_reopen_log = output_dir / "server-reopen.log"
    with server_reopen_log.open("w", encoding="utf-8") as rf:
        reopen_proc = subprocess.run(server_reopen_cmd, cwd=str(server_dir), env=server_env,
                                     stdout=rf, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, timeout=timeout_sec)
    _copy_game_log(server_dir, server_reopen_game_log, "server-reopen")
    manifest = {
        "runtimeWarningPolicy": "verified-upstream-and-vanilla.v2",
        "vanillaControl": vanilla_control,
        "playerPlacement": player_placement,
        "clientOnlyTarget": client_only,
        "assetsDir": client_spec["assetsDir"],
        "assetIndex": client_spec["assetIndex"],
        "targetProject": str(target_project) if target_project else None,
        "productionJar": str(production_jar) if production_jar else None,
        "targetJarSha256": target_jar_sha256,
        "targetJarRuntimePayloadSha256": runtime_payload(production_jar) if production_jar else None,
        "targetUserdevJar": str(userdev_jar) if userdev_jar is not None else None,
        "targetUserdevJarSha256": _sha256(userdev_jar) if userdev_jar is not None else None,
        "targetUserdevJarRuntimePayloadSha256": runtime_payload(userdev_jar) if userdev_jar is not None else None,
        "runtimeKey": None if vanilla_control else runtime_key(
            "forge-1.20.1-to-forge-1.19.2", target_mod_ids or production_jar.stem,
            production_jar, resolved_extra_mods,
            environment=f"forge-{server_spec['mcVersion']}-{server_spec['forgeVersion']}-jdk17",
            scenario="paired-player-placement-v1" if player_placement else "paired-silent-world-v1",
        ),
        "extraModPayloads": [
            {"name": p.name, "sha256": sha256(p), "runtimePayloadSha256": runtime_payload(p)}
            for p in resolved_extra_mods
        ],
        "modporterJar": str(modporter_jar) if modporter_jar else None,
        "modporterJarSha256": _sha256(modporter_jar) if modporter_jar and modporter_jar.is_file() else None,
        "probeJarSha256": probe_manifest["probeJarSha256"],
        "agentJarSha256": probe_manifest["agentJarSha256"],
        "port": port,
        "buildExit": build_exit,
        "serverInitialExit": server_rc,
        "clientExit": client_exit,
        "serverReopenExit": reopen_proc.returncode,
        "serverInitialReceipt": str(server_initial_receipt),
        "serverInitialReceiptSha256": _sha256(server_initial_receipt) if server_initial_receipt.is_file() else None,
        "clientReceipt": str(client_receipt),
        "clientReceiptSha256": _sha256(client_receipt) if client_receipt.is_file() else None,
        "serverReopenReceipt": str(server_reopen_receipt),
        "serverReopenReceiptSha256": _sha256(server_reopen_receipt) if server_reopen_receipt.is_file() else None,
        "isolationReceipt": str(isolation_receipt),
        "isolationReceiptSha256": _sha256(isolation_receipt) if isolation_receipt.is_file() else None,
        "screenshotPath": str(screenshot_path),
        "screenshotPathSha256": _sha256(screenshot_path) if screenshot_path.is_file() else None,
        "serverInitialLog": str(server_initial_log),
        "serverInitialLogSha256": _sha256(server_initial_log),
        "serverInitialGameLog": str(server_initial_game_log),
        "serverInitialGameLogSha256": _sha256(server_initial_game_log),
        "clientLog": str(client_log),
        "clientLogSha256": _sha256(client_log),
        "clientGameLog": str(client_game_log),
        "clientGameLogSha256": _sha256(client_game_log),
        "serverReopenLog": str(server_reopen_log),
        "serverReopenLogSha256": _sha256(server_reopen_log),
        "serverReopenGameLog": str(server_reopen_game_log),
        "serverReopenGameLogSha256": _sha256(server_reopen_game_log),
    }
    (output_dir / "run-manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    return manifest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target-project", type=Path, default=None)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--sdk-ws", type=Path, default=DEFAULT_SDK_WS)
    parser.add_argument("--gradle-home", type=Path, default=DEFAULT_GRADLE_HOME)
    parser.add_argument("--jdk-home", type=Path, default=DEFAULT_JDK17)
    parser.add_argument("--modporter-jar", type=Path, default=None)
    parser.add_argument("--extra-mod", type=Path, action="append", default=[])
    parser.add_argument("--target-mod-ids", default="")
    parser.add_argument("--timeout", type=int, default=240)
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--client-only", action="store_true")
    parser.add_argument("--player-placement", action="store_true")
    parser.add_argument("--vanilla-control", action="store_true")
    args = parser.parse_args(argv)
    print(json.dumps(run_world_probe(
        args.target_project, args.output_dir, args.sdk_ws, args.gradle_home, args.jdk_home,
        args.modporter_jar, args.extra_mod, args.target_mod_ids, args.timeout, args.skip_build,
        args.client_only, args.player_placement, args.vanilla_control,
    ), indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
