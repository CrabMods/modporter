"""Universal Forge 1.20.1 silent paired Strict world runner."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import time
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "scripts"))

from build_forge1201_world_probe import (
    DEFAULT_JDK17,
    DEFAULT_SDK_WS,
    DEFAULT_WORK_ROOT,
    build_probe,
)
from hidden_desktop import run_hidden_desktop
from strict_artifacts import runtime_key, runtime_payload, sha256

DEFAULT_GRADLE_HOME = DEFAULT_WORK_ROOT / "sdk" / "gradle-home-1201"


def _stage_dev_icons(mod: Path, runtime: Path) -> list[str]:
    """Recreate source-relative development icons only when shipped and explicitly requested."""
    with zipfile.ZipFile(mod) as archive:
        prefix = "../src/main/resources/"
        pngs = {
            i.filename
            for i in archive.infolist()
            if i.filename.endswith(".png")
            and "/" not in i.filename
            and "\\" not in i.filename
            and ":" not in i.filename
            and i.file_size <= 1024 * 1024
        }
        if not pngs:
            return []
        references = set()
        for info in archive.infolist():
            if not info.filename.endswith(".class"):
                continue
            data = archive.read(info)
            references.update(name for name in pngs if (prefix + name).encode() in data)
        for name in sorted(references):
            target = runtime / "src/main/resources" / name
            target.parent.mkdir(parents=True, exist_ok=True)
            if not target.resolve().is_relative_to(runtime.resolve()):
                raise ValueError("Icon outside disposable game layout")
            data = archive.read(name)
            if not data.startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Invalid development icon")
            with target.open("xb") as stream:
                stream.write(data)
    return sorted(references)


def _filter_jarjar_duplicates(jars: list[Path]) -> list[Path]:
    embedded_stems: set[str] = set()
    for jar in jars:
        if not jar.is_file():
            continue
        with zipfile.ZipFile(jar, "r") as zf:
            for name in zf.namelist():
                if name.startswith("META-INF/jarjar/") and name.lower().endswith(".jar"):
                    embedded_stems.add(Path(name).stem.lower())
    if not embedded_stems:
        return list(jars)
    kept: list[Path] = []
    for jar in jars:
        raw_stem = jar.stem.lower()
        base_stem = raw_stem.split("_mapped_", 1)[0]
        if raw_stem in embedded_stems or base_stem in embedded_stems:
            continue
        kept.append(jar)
    return kept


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
    seen_files: set[Path] = set()
    for d in dirs:
        for jar in sorted(d.glob("*.jar")):
            rp = jar.resolve()
            if rp not in seen_files:
                seen_files.add(rp)
                jars.append(jar)
    return jars


def _find_at_forge_jar(project_dir: Path, mod_root: Path | None = None) -> Path | None:
    for base in (mod_root, project_dir):
        if base is None:
            continue
        fg_cache = base / "build" / "fg_cache"
        at_jars = sorted(fg_cache.rglob("forge-*_mapped_official_1.20.1.jar")) if fg_cache.is_dir() else []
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
        *([p / "build" / "libs" for p in sorted(project_dir.glob("*/*")) if p.is_dir()]),
        *([p / "build" / "distributions" for p in sorted(project_dir.glob("*/*")) if p.is_dir()]),
    ):
        cand_dir = project_dir / rel
        if cand_dir.is_dir() and cand_dir not in jar_dirs:
            jar_dirs.append(cand_dir)
    candidates = [
        p
        for d in jar_dirs
        for p in sorted(d.glob("*.jar"))
        if not p.name.endswith("-sources.jar")
        and not p.name.endswith("-javadoc.jar")
        and not p.name.endswith("-dev.jar")
        and not p.name.endswith("-api.jar")
        and not p.name.endswith("-nodep.jar")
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
    import re
    for prefix in BOOTSTRAP_MODULE_PREFIXES:
        pat = re.compile(rf"^{re.escape(prefix)}\d")
        match = next(
            (p for p in runtime_cp if pat.match(p.name) and p.name.endswith(".jar") and "-natives-" not in p.name),
            None,
        )
        if match is None:
            raise FileNotFoundError(f"Missing BootstrapLauncher module matching {prefix}<version>*.jar in launch-spec.json")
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
        found_at = _find_at_forge_jar(target_project)
        if found_at is not None:
            resolved_at_jar = str(found_at)

    if resolved_at_jar is not None and output_dir is not None:
        patched_cp = output_dir / f"{kind}_minecraftClasspath.txt"
        lines = cp_file.read_text(encoding="utf-8").splitlines()
        rewritten = [
            resolved_at_jar if (Path(line).name.startswith("forge-") and Path(line).name.endswith("_mapped_official_1.20.1.jar")) else line
            for line in lines
        ]
        patched_cp.write_text("\n".join(rewritten) + "\n", encoding="utf-8")
        cp_file = patched_cp

    mapping_zip = next(
        (p for p in runtime_cp if p.name.startswith("mapping-") and p.name.endswith("-mapping.zip")),
        None,
    )
    if mapping_zip is None:
        cp_lines = cp_file.read_text(encoding="utf-8").splitlines()
        mapping_zip = next(
            (
                Path(line)
                for line in cp_lines
                if Path(line).name.startswith("mapping-") and Path(line).name.endswith("-mapping.zip")
            ),
            None,
        )
    if mapping_zip is None or not mapping_zip.is_file():
        raise FileNotFoundError(
            "Missing mapping-*-mapping.zip in launch-spec runtimeClasspath and classpath file for MCPNamingService"
        )

    props = spec.get("clientProperties" if is_client else "serverProperties") or {}
    run_args = [str(a) for a in (spec.get("clientArgs" if is_client else "serverArgs") or [])]
    jvm_args = [str(a) for a in (spec.get("clientJvmArgs" if is_client else "serverJvmArgs") or [])]

    assets_dir = Path(spec["gradleUserHome"]) / "caches" / "forge_gradle" / "assets"
    natives_dir = sdk_ws / "build" / "natives"
    return {
        "modulePath": os.pathsep.join(module_jars),
        "mappingZip": str(mapping_zip),
        "classpathFile": str(cp_file),
        "assetsDir": str(assets_dir),
        "nativesDir": str(natives_dir),
        "ignoreList": str(props.get("ignoreList") or ""),
        "mergeModules": str(props.get("mergeModules") or ""),
        "forgeVersion": _arg_value(run_args, "--fml.forgeVersion", "47.4.0"),
        "mcVersion": _arg_value(run_args, "--fml.mcVersion", "1.20.1"),
        "mcpVersion": _arg_value(run_args, "--fml.mcpVersion", "20230612.114412"),
        "assetIndex": "5",
        "jvmFlags": jvm_args,
    }


def _write_common_configs(game_dir: Path) -> None:
    cfg = game_dir / "config"
    cfg.mkdir(parents=True, exist_ok=True)
    (cfg / "fml.toml").write_text(
        "earlyWindowHeight = 480\n"
        "versionCheck = false\n"
        "earlyWindowControl = false\n"
        "earlyWindowFBScale = 1\n"
        "earlyWindowProvider = \"fmlearlywindow\"\n"
        "earlyWindowWidth = 854\n"
        "earlyWindowMaximized = false\n"
        "defaultConfigPath = \"defaultconfigs\"\n"
        "disableOptimizedDFU = true\n"
        "earlyWindowSkipGLVersions = []\n"
        "earlyWindowLogHelpMessage = false\n"
        "maxThreads = -1\n"
        "earlyWindowSquir = false\n"
        "earlyWindowShowCPU = false\n",
        encoding="utf-8",
    )


def _write_server_configs(server_dir: Path, port: int) -> None:
    _write_common_configs(server_dir)
    (server_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (server_dir / "server.properties").write_text(
        f"server-ip=127.0.0.1\n"
        f"server-port={port}\n"
        "online-mode=false\n"
        "enable-command-block=true\n"
        "spawn-protection=0\n"
        "max-tick-time=120000\n"
        "level-name=world\n"
        "level-type=minecraft\\:normal\n"
        "gamemode=creative\n"
        "difficulty=peaceful\n"
        "allow-flight=true\n"
        "view-distance=6\n",
        encoding="utf-8",
    )


def _write_client_configs(client_dir: Path) -> None:
    _write_common_configs(client_dir)
    (client_dir / "options.txt").write_text(
        "version:3465\n"
        "soundCategory_master:0.0\n"
        "pauseOnLostFocus:false\n"
        "fullscreen:false\n"
        "overrideWidth:854\n"
        "overrideHeight:480\n"
        "guiScale:2\n"
        "renderDistance:4\n"
        "skipMultiplayerWarning:true\n"
        "joinedFirstServer:true\n"
        "onboardAccessibility:false\n"
        "tutorialStep:none\n",
        encoding="utf-8",
    )


def _build_bootstrap_cmd(
    java_exe: str,
    boot_spec: dict,
    is_client: bool,
    extra_jvm_args: list[str],
    game_dir: Path,
    probe_classes: Path,
) -> tuple[list[str], dict[str, str]]:
    ignore_list = boot_spec.get("ignoreList") or (
        "bootstraplauncher,securejarhandler,asm-commons,asm-util,asm-analysis,asm-tree,"
        "asm,JarJarFileSystems,client-extra,fmlcore,javafmllanguage,lowcodelanguage,mclanguage,forge-"
    )
    merge_modules = boot_spec.get("mergeModules") or "jna-5.12.1.jar,jna-platform-5.12.1.jar"
    jvm_args = [
        java_exe,
        "-Xmx2G",
        "-XX:+IgnoreUnrecognizedVMOptions",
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
        "-cp",
        boot_spec["mappingZip"],
        "-p",
        boot_spec["modulePath"],
        "--add-modules",
        "ALL-MODULE-PATH",
        "--add-opens",
        "java.base/java.util.jar=cpw.mods.securejarhandler",
        "--add-opens",
        "java.base/java.lang.invoke=cpw.mods.securejarhandler",
        "--add-exports",
        "java.base/sun.security.util=cpw.mods.securejarhandler",
        "--add-exports",
        "jdk.naming.dns/com.sun.jndi.dns=java.naming",
    ]
    if is_client:
        jvm_args.extend([
            f"-DnativesDirectory={boot_spec['nativesDir']}",
            "-Dos.name=Windows 10",
            "-Dos.version=10.0",
        ])

    jvm_args.append("cpw.mods.bootstraplauncher.BootstrapLauncher")
    forge_ver = boot_spec.get("forgeVersion", "47.4.0")
    mc_ver = boot_spec.get("mcVersion", "1.20.1")
    mcp_ver = boot_spec.get("mcpVersion", "20230612.114412")
    asset_index = boot_spec.get("assetIndex", "5")
    if is_client:
        prog_args = [
            "--launchTarget",
            "forgeclientuserdev",
            "--version",
            "MOD_DEV",
            "--assetIndex",
            asset_index,
            "--assetsDir",
            boot_spec["assetsDir"],
            "--gameDir",
            ".",
            "--username",
            "ModPorterProbe",
            "--fml.forgeVersion",
            forge_ver,
            "--fml.mcVersion",
            mc_ver,
            "--fml.forgeGroup",
            "net.minecraftforge",
            "--fml.mcpVersion",
            mcp_ver,
        ]
    else:
        prog_args = [
            "--launchTarget",
            "forgeserveruserdev",
            "--gameDir",
            ".",
            "--fml.forgeVersion",
            forge_ver,
            "--fml.mcVersion",
            mc_ver,
            "--fml.forgeGroup",
            "net.minecraftforge",
            "--fml.mcpVersion",
            mcp_ver,
            "--nogui",
        ]
    env = os.environ.copy()
    env["MCP_MAPPINGS"] = f"official_{mc_ver}"
    env["MOD_CLASSES"] = f"modporterprobe%%{probe_classes}"
    return jvm_args + prog_args, env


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
    prebuilt_jar: Path | None = None,
    prebuilt_userdev_jar: Path | None = None,
    at_forge_jar: Path | None = None,
    client_only: bool = False,
    player_placement: bool = False,
    vanilla_control: bool = False,
    dependency_control: bool = False,
    auto_libs: bool = True,
    verify_client_reopen: bool = False,
    verify_datapack_reload: bool = False,
) -> dict:
    if vanilla_control and dependency_control:
        raise ValueError("--vanilla-control and --dependency-control are mutually exclusive")
    if vanilla_control:
        target_project = None
        prebuilt_jar = None
        prebuilt_userdev_jar = None
        target_mod_ids = ""
        skip_build = True
        extra_mods = []
        modporter_jar = None
    elif dependency_control:
        if not extra_mods:
            raise ValueError("--dependency-control requires at least one --extra-mod")
        target_project = None
        prebuilt_jar = None
        prebuilt_userdev_jar = None
        target_mod_ids = ""
        skip_build = True
        modporter_jar = None
    target_project = target_project.resolve() if target_project is not None else None
    output_dir = output_dir.resolve()
    sdk_ws = sdk_ws.resolve()
    gradle_home = gradle_home.resolve()
    jdk_home = jdk_home.resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    if (output_dir / "runtime").exists():
        raise FileExistsError(f"Use a fresh game directory: {output_dir}")
    probe_dir = output_dir / "probe"
    probe_manifest = build_probe(sdk_ws, probe_dir, jdk_home)
    probe_classes = Path(probe_manifest["probeClasses"])
    agent_jar = Path(probe_manifest["agentJar"])

    build_log = output_dir / "gradle-build.log"
    build_exit = 0
    production_jar: Path | None = None
    target_jar_sha256: str | None = None
    userdev_jar: Path | None = None
    if vanilla_control or dependency_control:
        pass
    elif prebuilt_jar is not None:
        if prebuilt_userdev_jar is None or not prebuilt_userdev_jar.is_file():
            raise FileNotFoundError("--prebuilt-userdev-jar is required with --prebuilt-jar")
        production_jar = prebuilt_jar.resolve(strict=True)
        target_jar_sha256 = _sha256(production_jar)
        userdev_jar = shutil.copy2(prebuilt_userdev_jar.resolve(strict=True), output_dir / "target-userdev.jar")
    else:
        if target_project is None:
            raise ValueError("Either --target-project or --prebuilt-jar must be supplied")
        gradlew = target_project / ("gradlew.bat" if os.name == "nt" else "gradlew")
        if not gradlew.is_file():
            raise FileNotFoundError(f"Missing Gradle wrapper in target project: {gradlew}")

        if not skip_build:
            gradle_env = os.environ.copy()
            gradle_env["JAVA_HOME"] = str(jdk_home)
            gradle_env["GRADLE_USER_HOME"] = str(gradle_home)
            gradle_env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{gradle_env.get('PATH', '')}"
            gradle_env["JAVA_TOOL_OPTIONS"] = "-Duser.language=en -Duser.country=US"
            with build_log.open("w", encoding="utf-8") as lf:
                proc = subprocess.run(
                    [str(gradlew), "build", "--no-daemon", "--offline", "--console=plain"],
                    cwd=str(target_project),
                    env=gradle_env,
                    stdout=lf,
                    stderr=subprocess.STDOUT,
                    timeout=max(timeout_sec, 300),
                )
                build_exit = proc.returncode
            if build_exit != 0:
                raise RuntimeError(f"Target mod ./gradlew build failed (exit {build_exit}); see {build_log}")

        production_jar = _find_production_jar(target_project)
        target_jar_sha256 = _sha256(production_jar)
        userdev_jar = _build_userdev_jar(target_project, production_jar, output_dir / "target-userdev.jar")

    mod_root = _mod_root_from_jar(target_project, production_jar) if target_project is not None and production_jar is not None else None
    if at_forge_jar is None and target_project is not None:
        at_forge_jar = _find_at_forge_jar(target_project, mod_root)

    runtime_root = output_dir / "runtime"
    server_dir = _write_clean_dir(runtime_root / "server")
    client_dir = _write_clean_dir(runtime_root / "client")
    staged_icons = _stage_dev_icons(production_jar, runtime_root) if production_jar is not None else []
    state_path = output_dir / "placed-state.json"
    ready_flag = output_dir / "server-initial.ready"
    client_done_flag = output_dir / "client.done"
    server_initial_receipt = output_dir / "server-initial-receipt.json"
    server_reopen_receipt = output_dir / "server-reopen-receipt.json"
    client_receipt = output_dir / "client-receipt.json"
    isolation_receipt = output_dir / "desktop-isolation.json"
    screenshot_path = output_dir / "client-screenshot.png"
    for stale in (
        state_path,
        Path(f"{state_path}.reloaded"),
        ready_flag,
        client_done_flag,
        server_initial_receipt,
        server_reopen_receipt,
        client_receipt,
        isolation_receipt,
        screenshot_path,
    ):
        if stale.is_file():
            stale.unlink()

    resolved_extra_mods = list(extra_mods or [])
    libs_jars = _collect_libs_jars(target_project, mod_root) if (target_project is not None and auto_libs) else []
    if libs_jars:
        deobf_cache = gradle_home / "caches" / "forge_gradle"
        for lib_jar in libs_jars:
            stem = lib_jar.stem.lower()
            matches = (
                sorted(
                    p for p in deobf_cache.rglob("*.jar")
                    if p.name.lower().startswith(stem) and "mapped_official_1.20.1" in p.name.lower()
                )
                if deobf_cache.is_dir()
                else []
            )
            resolved_extra_mods.append(matches[0] if matches else lib_jar)

    resolved_extra_mods = _filter_jarjar_duplicates(resolved_extra_mods)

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
    server_spec = _resolve_bootstrap_spec(sdk_ws, is_client=False, target_project=target_project, output_dir=output_dir, at_forge_jar=at_forge_jar)
    client_spec = _resolve_bootstrap_spec(sdk_ws, is_client=True, target_project=target_project, output_dir=output_dir, at_forge_jar=at_forge_jar)
    asset_index_path = Path(client_spec["assetsDir"]) / "indexes" / f"{client_spec['assetIndex']}.json"
    if not asset_index_path.is_file():
        raise FileNotFoundError(f"Missing asset index file before client launch: {asset_index_path}")

    srg_to_mcp = sdk_ws / "build" / "createSrgToMcp" / "output.srg"
    mixin_args = (
        ["-Dmixin.env.remapRefMap=true", f"-Dmixin.env.refMapRemappingFile={srg_to_mcp}"]
        if srg_to_mcp.is_file()
        else []
    )
    target_id_props = [f"-Dmodporter.probe.targetModIds={target_mod_ids}"] if target_mod_ids else []
    client_only_props = ["-Dmodporter.probe.clientOnly=true"] if client_only else []

    server_initial_cmd, server_env = _build_bootstrap_cmd(
        java_exe,
        server_spec,
        is_client=False,
        extra_jvm_args=[
            *mixin_args,
            "-Dmodporter.probe.mode=server-initial",
            f"-Dmodporter.probe.playerPlacement={str(player_placement).lower()}",
            "-Dmodporter.probe.waitForClient=true",
            f"-Dmodporter.probe.maxServerWaitTicks={max(2400, timeout_sec * 25)}",
            f"-Dmodporter.probe.statePath={state_path}",
            f"-Dmodporter.probe.readyFlag={ready_flag}",
            f"-Dmodporter.probe.placedFlag={state_path}.placed",
            f"-Dmodporter.probe.clientDoneFlag={client_done_flag}",
            f"-Dmodporter.probe.receiptPath={server_initial_receipt}",
            *target_id_props,
            *client_only_props,
        ],
        game_dir=server_dir,
        probe_classes=probe_classes,
    )
    server_initial_log = output_dir / "server-initial.log"
    client_log = output_dir / "client.log"

    client_cmd, client_env = _build_bootstrap_cmd(
        java_exe,
        client_spec,
        is_client=True,
        extra_jvm_args=[
            *mixin_args,
            f"-XX:ErrorFile={output_dir / 'client-hs_err.log'}",
            f"-javaagent:{agent_jar}",
            f"-Dmodporter.isolation.receipt={isolation_receipt}",
            "-Dmodporter.probe.mode=client",
            f"-Dmodporter.probe.playerPlacement={str(player_placement).lower()}",
            f"-Dmodporter.probe.verifyDatapackReload={str(verify_datapack_reload).lower()}",
            f"-Dmodporter.probe.serverPort={port}",
            f"-Dmodporter.probe.statePath={state_path}",
            f"-Dmodporter.probe.clientDoneFlag={client_done_flag}",
            f"-Dmodporter.probe.screenshot={screenshot_path}",
            f"-Dmodporter.probe.receiptPath={client_receipt}",
            *target_id_props,
        ],
        game_dir=client_dir,
        probe_classes=probe_classes,
    )

    server_rc: dict[str, int] = {"code": -1}
    server_log_f = server_initial_log.open("w", encoding="utf-8")
    server_proc = subprocess.Popen(
        server_initial_cmd,
        cwd=str(server_dir),
        env=server_env,
        stdout=server_log_f,
        stderr=subprocess.STDOUT,
        stdin=subprocess.DEVNULL,
    )

    client_exit = -1
    try:
        deadline = time.monotonic() + timeout_sec
        while not ready_flag.is_file():
            if server_proc.poll() is not None:
                raise RuntimeError(f"server-initial exited early with code {server_proc.returncode}; see {server_initial_log}")
            if time.monotonic() > deadline:
                raise TimeoutError(f"Timed out waiting for server-initial ready flag; see {server_initial_log}")
            time.sleep(0.5)

        try:
            with client_log.open("w", encoding="utf-8") as cf:
                if os.name == "nt":
                    client_exit = run_hidden_desktop(client_cmd, client_dir, cf, env=client_env, timeout_sec=timeout_sec)
                else:
                    cp = subprocess.run(client_cmd, cwd=str(client_dir), env=client_env, stdout=cf, stderr=subprocess.STDOUT, timeout=timeout_sec)
                    client_exit = cp.returncode
        except TimeoutError:
            client_done_flag.write_text("done\n", encoding="utf-8")
            raise
        latest_client_log = client_dir / "logs" / "latest.log"
        if not latest_client_log.is_file():
            raise FileNotFoundError(f"Missing raw client game log: {latest_client_log}")
        shutil.copy2(latest_client_log, output_dir / "client-game.log")
        shutil.copy2(latest_client_log, output_dir / "client-latest.log")
        debug_client_log = client_dir / "logs" / "debug.log"
        if debug_client_log.is_file():
            shutil.copy2(debug_client_log, output_dir / "client-debug.log")
        client_done_flag.write_text("done\n", encoding="utf-8")

        if client_exit != 0 or not client_receipt.is_file():
            raise RuntimeError(f"Client exited with code {client_exit} before completing the probe; see {client_log}")
        remaining = max(10.0, deadline - time.monotonic())
        server_rc["code"] = server_proc.wait(timeout=remaining)
        debug_server_log = server_dir / "logs" / "debug.log"
        if debug_server_log.is_file():
            shutil.copy2(debug_server_log, output_dir / "server-initial-debug.log")
        latest_server_log = server_dir / "logs" / "latest.log"
        if not latest_server_log.is_file():
            raise FileNotFoundError(f"Missing raw server-initial game log: {latest_server_log}")
        shutil.copy2(latest_server_log, output_dir / "server-initial-game.log")
        shutil.copy2(latest_server_log, output_dir / "server-initial-latest.log")
    except BaseException:
        if server_proc.poll() is None:
            server_proc.kill()
        raise
    finally:
        server_log_f.close()

    reopen_client_fields: dict = {}
    reopen_extra_jvm: list[str] = []
    reopen_ready_flag = output_dir / "server-reopen.ready"
    reopen_client_done_flag = output_dir / "client-reopen.done"
    client_reopen_receipt = output_dir / "client-reopen-receipt.json"
    client_reopen_iso = output_dir / "client-reopen-isolation.json"
    client_reopen_shot = output_dir / "client-reopen-screenshot.png"
    client_reopen_log = output_dir / "client-reopen.log"
    client_reopen_game_log = output_dir / "client-reopen-game.log"
    if verify_client_reopen:
        for stale_r in (
            reopen_ready_flag,
            reopen_client_done_flag,
            client_reopen_receipt,
            client_reopen_iso,
            client_reopen_shot,
        ):
            if stale_r.is_file():
                stale_r.unlink()
        reopen_port = _free_port()
        srv_props_path = server_dir / "server.properties"
        if srv_props_path.is_file():
            srv_props_text = srv_props_path.read_text(encoding="utf-8")
            srv_props_path.write_text(
                "\n".join(
                    f"server-port={reopen_port}" if ln.startswith("server-port=") else ln
                    for ln in srv_props_text.splitlines()
                ) + "\n",
                encoding="utf-8",
            )
        for old_cli_log in (client_dir / "logs" / "latest.log", client_dir / "logs" / "debug.log"):
            if old_cli_log.is_file():
                old_cli_log.unlink()
        reopen_extra_jvm = [
            "-Dmodporter.probe.waitForClient=true",
            f"-Dmodporter.probe.maxServerWaitTicks={max(2400, timeout_sec * 25)}",
            f"-Dmodporter.probe.readyFlag={reopen_ready_flag}",
            f"-Dmodporter.probe.clientDoneFlag={reopen_client_done_flag}",
        ]
    server_reopen_cmd, _ = _build_bootstrap_cmd(
        java_exe,
        server_spec,
        is_client=False,
        extra_jvm_args=[
            *mixin_args,
            "-Dmodporter.probe.mode=server-reopen",
            f"-Dmodporter.probe.statePath={state_path}",
            f"-Dmodporter.probe.receiptPath={server_reopen_receipt}",
            *reopen_extra_jvm,
            *target_id_props,
            *client_only_props,
        ],
        game_dir=server_dir,
        probe_classes=probe_classes,
    )
    server_reopen_log = output_dir / "server-reopen.log"
    if verify_client_reopen:
        reopen_log_f = server_reopen_log.open("w", encoding="utf-8")
        reopen_srv_proc = subprocess.Popen(
            server_reopen_cmd,
            cwd=str(server_dir),
            env=server_env,
            stdout=reopen_log_f,
            stderr=subprocess.STDOUT,
            stdin=subprocess.DEVNULL,
        )
        client_reopen_exit = -1
        try:
            r_deadline = time.monotonic() + timeout_sec
            while not reopen_ready_flag.is_file():
                if reopen_srv_proc.poll() is not None:
                    raise RuntimeError(f"server-reopen exited early with code {reopen_srv_proc.returncode}; see {server_reopen_log}")
                if time.monotonic() > r_deadline:
                    raise TimeoutError(f"Timed out waiting for server-reopen ready flag; see {server_reopen_log}")
                time.sleep(0.5)
            client_reopen_cmd, client_reopen_env = _build_bootstrap_cmd(
                java_exe,
                client_spec,
                is_client=True,
                extra_jvm_args=[
                    *mixin_args,
                    f"-XX:ErrorFile={output_dir / 'client-reopen-hs_err.log'}",
                    f"-javaagent:{agent_jar}",
                    f"-Dmodporter.isolation.receipt={client_reopen_iso}",
                    "-Dmodporter.probe.mode=client-reopen",
                    "-Dmodporter.probe.playerPlacement=false",
                    "-Dmodporter.probe.verifyDatapackReload=false",
                    f"-Dmodporter.probe.serverPort={reopen_port}",
                    f"-Dmodporter.probe.statePath={state_path}",
                    f"-Dmodporter.probe.clientDoneFlag={reopen_client_done_flag}",
                    f"-Dmodporter.probe.screenshot={client_reopen_shot}",
                    f"-Dmodporter.probe.receiptPath={client_reopen_receipt}",
                    *target_id_props,
                ],
                game_dir=client_dir,
                probe_classes=probe_classes,
            )
            try:
                with client_reopen_log.open("w", encoding="utf-8") as cf:
                    if os.name == "nt":
                        client_reopen_exit = run_hidden_desktop(client_reopen_cmd, client_dir, cf, env=client_reopen_env, timeout_sec=timeout_sec)
                    else:
                        cp = subprocess.run(client_reopen_cmd, cwd=str(client_dir), env=client_reopen_env, stdout=cf, stderr=subprocess.STDOUT, timeout=timeout_sec)
                        client_reopen_exit = cp.returncode
            except TimeoutError:
                reopen_client_done_flag.write_text("done\n", encoding="utf-8")
                raise
            latest_reopen_cli = client_dir / "logs" / "latest.log"
            if not latest_reopen_cli.is_file():
                raise FileNotFoundError(f"Missing raw client-reopen game log: {latest_reopen_cli}")
            shutil.copy2(latest_reopen_cli, client_reopen_game_log)
            debug_reopen_cli = client_dir / "logs" / "debug.log"
            if debug_reopen_cli.is_file():
                shutil.copy2(debug_reopen_cli, output_dir / "client-reopen-debug.log")
            reopen_client_done_flag.write_text("done\n", encoding="utf-8")
            if client_reopen_exit != 0 or not client_reopen_receipt.is_file():
                raise RuntimeError(f"client-reopen exited with code {client_reopen_exit}; see {client_reopen_log}")
            server_reopen_exit = reopen_srv_proc.wait(timeout=max(10.0, r_deadline - time.monotonic()))
        except BaseException:
            if reopen_srv_proc.poll() is None:
                reopen_srv_proc.kill()
            raise
        finally:
            reopen_log_f.close()
        reopen_client_fields = {
            "reopenPort": reopen_port,
            "clientReopenExit": client_reopen_exit,
            "clientReopenReceipt": str(client_reopen_receipt),
            "clientReopenReceiptSha256": _sha256(client_reopen_receipt) if client_reopen_receipt.is_file() else None,
            "clientReopenIsolationReceipt": str(client_reopen_iso),
            "clientReopenIsolationReceiptSha256": _sha256(client_reopen_iso) if client_reopen_iso.is_file() else None,
            "clientReopenScreenshotPath": str(client_reopen_shot),
            "clientReopenScreenshotPathSha256": _sha256(client_reopen_shot) if client_reopen_shot.is_file() else None,
            "clientReopenLog": str(client_reopen_log),
            "clientReopenLogSha256": _sha256(client_reopen_log),
            "clientReopenGameLog": str(client_reopen_game_log),
            "clientReopenGameLogSha256": _sha256(client_reopen_game_log),
        }
    else:
        with server_reopen_log.open("w", encoding="utf-8") as rf:
            reopen_proc = subprocess.run(
                server_reopen_cmd,
                cwd=str(server_dir),
                env=server_env,
                stdout=rf,
                stderr=subprocess.STDOUT,
                stdin=subprocess.DEVNULL,
                timeout=timeout_sec,
            )
        server_reopen_exit = reopen_proc.returncode
    latest_reopen_log = server_dir / "logs" / "latest.log"
    if not latest_reopen_log.is_file():
        raise FileNotFoundError(f"Missing raw server-reopen game log: {latest_reopen_log}")
    server_initial_game_log = output_dir / "server-initial-game.log"
    client_game_log = output_dir / "client-game.log"
    server_reopen_game_log = output_dir / "server-reopen-game.log"
    shutil.copy2(latest_reopen_log, server_reopen_game_log)

    target_runtime_payload = runtime_payload(production_jar) if production_jar is not None else None
    case_label = target_mod_ids or (
        production_jar.stem
        if production_jar is not None
        else ("dependency-control" if dependency_control else "vanilla-control")
    )
    rkey = None if vanilla_control or dependency_control or production_jar is None else runtime_key(
        "forge-1.19.2-to-forge-1.20.1",
        case_label,
        production_jar,
        resolved_extra_mods,
        environment=f"forge-{server_spec['mcVersion']}-{server_spec['forgeVersion']}-jdk17",
        scenario=(
            ("paired-player-placement-v1" if player_placement else "paired-silent-world-v1")
            + ("+reopen-client" if verify_client_reopen else "")
            + ("+reload" if verify_datapack_reload else "")
        ),
    )
    manifest = {
        "runtimeWarningPolicy": "verified-upstream-and-vanilla.v2",
        "vanillaControl": vanilla_control,
        "dependencyControl": dependency_control,
        "playerPlacement": player_placement,
        "verifyClientReopen": verify_client_reopen,
        "verifyDatapackReload": verify_datapack_reload,
        "stagedDevIcons": staged_icons,
        "clientOnlyTarget": client_only,
        "assetsDir": client_spec["assetsDir"],
        "assetIndex": client_spec["assetIndex"],
        "targetProject": str(target_project) if target_project else None,
        "productionJar": str(production_jar) if production_jar else None,
        "targetJarSha256": target_jar_sha256,
        "targetJarRuntimePayloadSha256": target_runtime_payload,
        "targetUserdevJar": str(userdev_jar) if userdev_jar is not None else None,
        "targetUserdevJarSha256": _sha256(userdev_jar) if userdev_jar is not None else None,
        "targetUserdevJarRuntimePayloadSha256": runtime_payload(userdev_jar) if userdev_jar is not None else None,
        "runtimeKey": rkey,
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
        "serverInitialExit": server_rc["code"],
        "clientExit": client_exit,
        "serverReopenExit": server_reopen_exit,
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
        **reopen_client_fields,
    }
    (output_dir / "run-manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    return manifest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Run paired silent Forge 1.20.1 strict world verification.")
    parser.add_argument("--target-project", type=Path, default=None)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--sdk-ws", type=Path, default=DEFAULT_SDK_WS)
    parser.add_argument("--gradle-home", type=Path, default=DEFAULT_GRADLE_HOME)
    parser.add_argument("--jdk-home", type=Path, default=DEFAULT_JDK17)
    parser.add_argument("--modporter-jar", type=Path, default=None)
    parser.add_argument("--extra-mod", type=Path, action="append", default=[])
    parser.add_argument("--prebuilt-jar", type=Path, default=None)
    parser.add_argument("--prebuilt-userdev-jar", type=Path, default=None)
    parser.add_argument("--at-forge-jar", type=Path, default=None)
    parser.add_argument("--target-mod-ids", default="")
    parser.add_argument("--timeout", type=int, default=240)
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--client-only", action="store_true")
    parser.add_argument("--player-placement", action="store_true")
    parser.add_argument("--vanilla-control", action="store_true")
    parser.add_argument("--dependency-control", action="store_true")
    parser.add_argument("--no-auto-libs", action="store_true")
    parser.add_argument("--verify-client-reopen", action="store_true")
    parser.add_argument("--verify-datapack-reload", action="store_true")
    args = parser.parse_args(argv)
    manifest = run_world_probe(
        target_project=args.target_project,
        output_dir=args.output_dir,
        sdk_ws=args.sdk_ws,
        gradle_home=args.gradle_home,
        jdk_home=args.jdk_home,
        modporter_jar=args.modporter_jar,
        extra_mods=args.extra_mod,
        target_mod_ids=args.target_mod_ids,
        timeout_sec=args.timeout,
        skip_build=args.skip_build,
        prebuilt_jar=args.prebuilt_jar,
        prebuilt_userdev_jar=args.prebuilt_userdev_jar,
        at_forge_jar=args.at_forge_jar,
        client_only=args.client_only,
        player_placement=args.player_placement,
        vanilla_control=args.vanilla_control,
        dependency_control=args.dependency_control,
        auto_libs=not args.no_auto_libs,
        verify_client_reopen=args.verify_client_reopen,
        verify_datapack_reload=args.verify_datapack_reload,
    )
    print(json.dumps(manifest, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
