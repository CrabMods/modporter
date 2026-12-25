"""Linux Xvfb+Mesa Early Client Crash Pre-Check ONLY (NEVER substitutes for Windows GPU Client Strict).

Launches the Forge 1.18.2 client headless under `xvfb-run` + Mesa software OpenGL
to catch early client-only classloading, `FMLClientSetupEvent`, `EntityRenderersEvent`,
`MenuScreens`, `OverlayRegistry`, model/texture/atlas stitching, and Mixin crashes on Linux
before final Windows GPU Client Strict acceptance.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
import zipfile

VERIFICATION_TIER = (
    "Linux Xvfb+Mesa Early Client Crash Pre-Check ONLY "
    "(NEVER substitutes for Windows GPU Client Strict)"
)

BOOTSTRAP_MODULES = (
    "bootstraplauncher-1.0.0.jar",
    "securejarhandler-1.0.8.jar",
    "asm-commons-9.7.1.jar",
    "asm-util-9.7.1.jar",
    "asm-analysis-9.7.1.jar",
    "asm-tree-9.7.1.jar",
    "asm-9.7.1.jar",
    "JarJarFileSystems-0.3.19.jar",
)
IGNORE_LIST = (
    "bootstraplauncher,securejarhandler,asm-commons,asm-util,asm-analysis,asm-tree,"
    "asm,JarJarFileSystems,client-extra,fmlcore,javafmllanguage,lowcodelanguage,mclanguage,forge-"
)
MERGE_MODULES = "jna-5.12.1.jar,jna-platform-5.12.1.jar,java-objc-bridge-1.0.0.jar"

ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")
BLOCKS_ATLAS_RE = re.compile(r"Created:\s+\d+x\d+x\d+\s+minecraft:textures/atlas/blocks\.png-atlas")
SOUND_ENGINE_RE = re.compile(r"(?:Sound engine started|OpenAL initialized|Error starting SoundSystem|Failed to initialize OpenAL)")

CLIENT_FATAL_PATTERNS = (
    re.compile(r"---- Minecraft Crash Report ----"),
    re.compile(r"\bCrash report saved\b"),
    re.compile(r"\bFatal error occurred launching Minecraft\b"),
    re.compile(r"\bModLoadingException\b"),
    re.compile(r"\bMod loading has failed\b"),
    re.compile(r"\bhas failed to load correctly\b"),
    re.compile(r"\bencountered an error while dispatching\b"),
    re.compile(r"\bFailed to create mod instance\b"),
    re.compile(r"\bErrors occurred during loading\b"),
    re.compile(r"\bAttempted to load class .* for invalid dist\b"),
    re.compile(r"\bMixin apply failed\b"),
    re.compile(r"\bjava\.lang\.NoSuchMethodError\b"),
    re.compile(r"\bjava\.lang\.NoSuchFieldError\b"),
    re.compile(r"\bjava\.lang\.NoClassDefFoundError\b"),
    re.compile(r"\bjava\.lang\.ClassNotFoundException\b"),
    re.compile(r"\bjava\.lang\.IncompatibleClassChangeError\b"),
    re.compile(r"\bjava\.lang\.VerifyError\b"),
    re.compile(r"\bjava\.lang\.LinkageError\b"),
    re.compile(r"Exception caught during firing event"),
    re.compile(r"ReportedException"),
    re.compile(r"Failed to load resource pack"),
)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _jar_has_mods_toml(jar_path: Path) -> bool:
    try:
        with zipfile.ZipFile(jar_path, "r") as zf:
            return "META-INF/mods.toml" in zf.namelist()
    except zipfile.BadZipFile:
        return False


def _find_production_jar(project_dir: Path) -> Path:
    candidates = [
        p
        for p in sorted((project_dir / "build" / "libs").glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-api.jar"))
    ]
    if not candidates:
        raise FileNotFoundError(f"No built production JAR found under {project_dir / 'build' / 'libs'}")
    candidates.sort(key=lambda p: (0 if _jar_has_mods_toml(p) else 1, len(p.name), p.name))
    return candidates[0]


def _find_at_forge_jar(project_dir: Path) -> Path | None:
    fg_cache = project_dir / "build" / "fg_cache"
    if not fg_cache.is_dir():
        return None
    jars = sorted(fg_cache.rglob("forge-*_mapped_official_1.18.2.jar"))
    return jars[0] if jars else None


def _build_userdev_jar(project_dir: Path, production_jar: Path, out_jar: Path) -> Path:
    classes_dir = project_dir / "build" / "classes" / "java" / "main"
    resources_dir = project_dir / "build" / "resources" / "main"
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


def _resolve_client_spec(sdk_ws: Path, output_dir: Path, at_forge_jar: Path | None) -> dict[str, str]:
    spec = json.loads((sdk_ws / "launch-spec.json").read_text(encoding="utf-8"))
    runtime_cp = [Path(p) for p in spec["runtimeClasspath"]]
    by_name = {p.name: str(p) for p in runtime_cp}
    module_jars = [by_name[m] for m in BOOTSTRAP_MODULES]
    cp_file = sdk_ws / "build" / "classpath" / "runClient_minecraftClasspath.txt"
    if not cp_file.is_file():
        raise FileNotFoundError(f"Missing {cp_file}")
    if at_forge_jar is not None and at_forge_jar.is_file():
        patched = output_dir / "runClient_minecraftClasspath.txt"
        lines = cp_file.read_text(encoding="utf-8").splitlines()
        rewritten = [
            str(at_forge_jar.resolve())
            if (Path(line).name.startswith("forge-") and Path(line).name.endswith("_mapped_official_1.18.2.jar"))
            else line
            for line in lines
        ]
        patched.write_text("\n".join(rewritten) + "\n", encoding="utf-8")
        cp_file = patched
    mapping_zip = next(
        (p for p in runtime_cp if p.name.startswith("mapping-") and p.name.endswith("-mapping.zip")),
        None,
    )
    if mapping_zip is None:
        for line in cp_file.read_text(encoding="utf-8").splitlines():
            p = Path(line)
            if p.name.startswith("mapping-") and p.name.endswith("-mapping.zip"):
                mapping_zip = p
                break
    if mapping_zip is None or not mapping_zip.is_file():
        raise FileNotFoundError("Missing mapping-*-mapping.zip in Forge 1.18.2 client classpath")
    env_gradle_home = os.environ.get("GRADLE_USER_HOME")
    assets_candidates = []
    if env_gradle_home:
        assets_candidates.append(Path(env_gradle_home) / "caches" / "forge_gradle" / "assets")
    assets_candidates.append(Path(spec["gradleUserHome"]) / "caches" / "forge_gradle" / "assets")
    assets_dir = next((p for p in assets_candidates if (p / "indexes" / "1.18.json").is_file()), assets_candidates[0])
    natives_dir = sdk_ws / "build" / "natives"
    return {
        "modulePath": os.pathsep.join(module_jars),
        "mappingZip": str(mapping_zip),
        "classpathFile": str(cp_file),
        "assetsDir": str(assets_dir),
        "nativesDir": str(natives_dir),
    }


def _write_client_configs(client_dir: Path) -> None:
    cfg = client_dir / "config"
    cfg.mkdir(parents=True, exist_ok=True)
    (cfg / "fml.toml").write_text(
        "versionCheck = false\n"
        'defaultConfigPath = "defaultconfigs"\n'
        "maxThreads = -1\n"
        "splashscreen = false\n",
        encoding="utf-8",
    )
    (client_dir / "options.txt").write_text(
        "version:2975\n"
        "soundCategory_master:0.0\n"
        "pauseOnLostFocus:false\n"
        "fullscreen:false\n"
        "overrideWidth:854\n"
        "overrideHeight:480\n"
        "guiScale:2\n"
        "renderDistance:4\n"
        "skipMultiplayerWarning:true\n"
        "joinedFirstServer:true\n"
        "tutorialStep:none\n",
        encoding="utf-8",
    )


def _audit_client_logs(
    console_log: Path,
    latest_log: Path | None,
    crash_reports_dir: Path,
    target_mod_ids: list[str],
) -> dict:
    blocking: list[str] = []
    blocks_atlas_created = False
    sound_stage_reached = False
    mod_markers_seen: dict[str, bool] = {mid: False for mid in target_mod_ids}

    asset_err_pats = [
        re.compile(
            rf"(?:Unable to load model|Missing texture|Using missing texture|Couldn't parse|Failed to load).*?\b{re.escape(mid)}:"
        )
        for mid in target_mod_ids
    ]

    crash_files = sorted(crash_reports_dir.glob("*.txt")) if crash_reports_dir.is_dir() else []
    for cf in crash_files:
        blocking.append(f"crash-report:{cf.name}")

    logs_to_scan: list[tuple[str, Path]] = [("console", console_log)]
    if latest_log is not None and latest_log.is_file():
        logs_to_scan.append(("latest.log", latest_log))

    for role, path in logs_to_scan:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        for idx, raw in enumerate(lines, start=1):
            clean = ANSI_RE.sub("", raw)
            if BLOCKS_ATLAS_RE.search(clean):
                blocks_atlas_created = True
            if SOUND_ENGINE_RE.search(clean):
                sound_stage_reached = True
            for mid in target_mod_ids:
                if mid in clean and ("Mod" in clean or "mod" in clean or f"{mid}:" in clean or f"'{mid}'" in clean):
                    mod_markers_seen[mid] = True
            for pat in CLIENT_FATAL_PATTERNS:
                if pat.search(clean):
                    blocking.append(f"{role}:{idx}: FATAL: {clean[:260]}")
                    break
            for pat in asset_err_pats:
                if pat.search(clean):
                    blocking.append(f"{role}:{idx}: ASSET: {clean[:260]}")
                    break

    if not blocks_atlas_created:
        blocking.append("client: never completed minecraft:textures/atlas/blocks.png-atlas stitch (did not reach title screen)")

    return {
        "blocksAtlasCreated": blocks_atlas_created,
        "soundStageReached": sound_stage_reached,
        "modMarkersSeen": mod_markers_seen,
        "crashReportFiles": [cf.name for cf in crash_files],
        "blockingDiagnostics": blocking,
        "consoleLogSha256": _sha256(console_log) if console_log.is_file() else None,
        "latestLogSha256": _sha256(latest_log) if (latest_log and latest_log.is_file()) else None,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-ws", type=Path, required=True)
    parser.add_argument("--probe-dir", type=Path, default=None)
    parser.add_argument("--jdk-home", type=Path, required=True)
    parser.add_argument("--target-project", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--target-mod-ids", required=True)
    parser.add_argument("--extra-mod", type=Path, action="append", default=[])
    parser.add_argument("--timeout", type=int, default=150)
    parser.add_argument("--settle-seconds", type=int, default=8)
    args = parser.parse_args(argv)

    out = args.output_dir.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True, exist_ok=True)

    target_mod_ids = [m.strip() for m in args.target_mod_ids.split(",") if m.strip()]
    client_dir = out / "client"
    mods_dir = client_dir / "mods"
    mods_dir.mkdir(parents=True, exist_ok=True)

    prod_jar = _find_production_jar(args.target_project.resolve())
    prod_jar_sha = _sha256(prod_jar)
    at_forge_jar = _find_at_forge_jar(args.target_project.resolve())
    userdev_jar = _build_userdev_jar(args.target_project.resolve(), prod_jar, out / "target-userdev.jar")
    shutil.copy2(userdev_jar, mods_dir / userdev_jar.name)
    for extra in args.extra_mod:
        shutil.copy2(extra.resolve(), mods_dir / extra.name)

    _write_client_configs(client_dir)
    boot_spec = _resolve_client_spec(args.sdk_ws.resolve(), out, at_forge_jar)

    java_exe = str(args.jdk_home.resolve() / "bin" / "java")
    xvfb = shutil.which("xvfb-run")
    if not xvfb:
        raise FileNotFoundError("xvfb-run not found on PATH")

    cmd = [
        xvfb,
        "-a",
        "-s",
        "-screen 0 854x480x24",
        java_exe,
        "-Xmx2G",
        "-XX:+IgnoreUnrecognizedVMOptions",
        f"-DlegacyClassPath.file={boot_spec['classpathFile']}",
        f"-DignoreList={IGNORE_LIST}",
        f"-DmergeModules={MERGE_MODULES}",
        "-Dforge.logging.console.level=info",
        "-Dforge.logging.markers=REGISTRIES",
        "-Djava.net.preferIPv6Addresses=system",
        f"-DnativesDirectory={boot_spec['nativesDir']}",
        f"-Dorg.lwjgl.librarypath={boot_spec['nativesDir']}",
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
        "cpw.mods.bootstraplauncher.BootstrapLauncher",
        "--launchTarget",
        "forgeclientuserdev",
        "--version",
        "MOD_DEV",
        "--assetIndex",
        "1.18",
        "--assetsDir",
        boot_spec["assetsDir"],
        "--gameDir",
        ".",
        "--username",
        "ModPorterProbe",
        "--fml.forgeVersion",
        "40.3.0",
        "--fml.mcVersion",
        "1.18.2",
        "--fml.forgeGroup",
        "net.minecraftforge",
        "--fml.mcpVersion",
        "20220404.173914",
    ]

    env = os.environ.copy()
    env["MCP_MAPPINGS"] = "official_1.18.2"
    if args.probe_dir is not None:
        probe_manifest = json.loads((args.probe_dir.resolve() / "probe-manifest.json").read_text(encoding="utf-8"))
        env["MOD_CLASSES"] = f"modporterprobe%%{probe_manifest['probeClasses']}"
    else:
        classes_dir = args.target_project.resolve() / "build" / "classes" / "java" / "main"
        env["MOD_CLASSES"] = f"{target_mod_ids[0]}%%{classes_dir}"
    env["LIBGL_ALWAYS_SOFTWARE"] = "1"
    env["MESA_GL_VERSION_OVERRIDE"] = "3.3"
    env["GALLIUM_DRIVER"] = "llvmpipe"

    console_log = out / "client-console.log"
    start_ts = time.monotonic()
    reached_ready_at: float | None = None
    timed_out = False
    early_exit_code: int | None = None

    with console_log.open("wb") as log_fh:
        proc = subprocess.Popen(
            cmd,
            cwd=client_dir,
            env=env,
            stdout=log_fh,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        try:
            while True:
                rc = proc.poll()
                if rc is not None:
                    early_exit_code = rc
                    break
                now = time.monotonic()
                if console_log.is_file():
                    text = console_log.read_text(encoding="utf-8", errors="replace")
                    if reached_ready_at is None and BLOCKS_ATLAS_RE.search(text):
                        reached_ready_at = now
                    if any(
                        marker in text
                        for marker in (
                            "---- Minecraft Crash Report ----",
                            "Fatal error occurred launching Minecraft",
                            "Mod loading has failed",
                        )
                    ):
                        time.sleep(2.0)
                        break
                if reached_ready_at is not None and (now - reached_ready_at) >= args.settle_seconds:
                    break
                if (now - start_ts) >= args.timeout:
                    timed_out = True
                    break
                time.sleep(1.5)
        finally:
            if proc.poll() is None:
                try:
                    os.killpg(proc.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    try:
                        os.killpg(proc.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    proc.wait(timeout=5)

    elapsed_sec = round(time.monotonic() - start_ts, 2)
    latest_log = client_dir / "logs" / "latest.log"
    audit = _audit_client_logs(console_log, latest_log, client_dir / "crash-reports", target_mod_ids)
    passed = (
        audit["blocksAtlasCreated"]
        and not audit["blockingDiagnostics"]
        and not timed_out
        and (early_exit_code is None or early_exit_code == 0)
    )

    summary = {
        "verificationTier": VERIFICATION_TIER,
        "earlyCrashPrecheckOnly": True,
        "substitutesForWindowsClientStrict": False,
        "passed": passed,
        "elapsedSeconds": elapsed_sec,
        "timedOut": timed_out,
        "earlyExitCode": early_exit_code,
        "productionJar": prod_jar.name,
        "productionJarSha256": prod_jar_sha,
        "targetModIds": target_mod_ids,
        "audit": audit,
    }
    summary_path = out / "client-precheck-summary.json"
    summary_path.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
