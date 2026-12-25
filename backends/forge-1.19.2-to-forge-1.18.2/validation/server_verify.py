"""Linux Candidate Dedicated Server Boot #1 / Boot #2 reload + verified-upstream-and-vanilla.v2 log audit for Forge 1.18.2."""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import zipfile

POLICY = "verified-upstream-and-vanilla.v2"
VERIFICATION_TIER = "Linux Candidate Verified (pending final Windows Client Strict)"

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
CONSOLE_EVENT_RE = re.compile(
    r"^\[(\d{2}:\d{2}:\d{2})\] \[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$"
)
GAME_EVENT_RE = re.compile(
    r"^\[([^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?)\] \[([^\]/]+)/([A-Z]+)\] \[([^\]]+)\]: (.*)$"
)
DIAG_ERROR_FATAL_RE = re.compile(
    r"(?:"
    r"[/\[](?:ERROR|FATAL|SEVERE)\]"
    r"|\[(?:ERROR|FATAL|SEVERE)[:/\s]"
    r"|^\s*(?:\[[^\]\r\n]*\]\s*)*(?:ERROR|FATAL|SEVERE)(?:[:\s\[]|$)"
    r"|^\s*(?:\d{4}-\d{2}-\d{2}[T\s])?\d{2}:\d{2}:\d{2}(?:[.,]\d{1,9})?\s+(?:\S+\s+)?(?:ERROR|FATAL|SEVERE)(?:[:\s\[]|$)"
    r")"
)
DIAG_WARN_RE = re.compile(
    r"(?:"
    r"[/\[](?:WARN|WARNING)\]"
    r"|\[(?:WARN|WARNING)[:/\s]"
    r"|^\s*(?:\[[^\]\r\n]*\]\s*)*(?:WARN|WARNING)(?:[:\s\[]|$)"
    r"|^\s*(?:\d{4}-\d{2}-\d{2}[T\s])?\d{2}:\d{2}:\d{2}(?:[.,]\d{1,9})?\s+(?:\S+\s+)?(?:WARN|WARNING)(?:[:\s\[]|$)"
    r")"
)
LOG4J_NON_TTY_RE = re.compile(
    r"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2},\d{3} main WARN Advanced terminal features are not available in this environment$"
)
LOG_FATAL_PATTERNS = (
    re.compile(r"\[minecraft/ArgumentTypes\]: Could not (?:serialize|deserialize)\b"),
    re.compile(r"\bjava\.util\.ConcurrentModificationException\b"),
    re.compile(r"\bMixin apply failed\b"),
    re.compile(r"\bFatal error occurred launching Minecraft\b"),
    re.compile(r"\bModLoadingException\b"),
    re.compile(r"\bMod loading has failed\b"),
    re.compile(r"\bhas failed to load correctly\b"),
    re.compile(r"\bencountered an error while dispatching\b"),
    re.compile(r"---- Minecraft Crash Report ----"),
    re.compile(r"\bCrash report saved\b"),
    re.compile(r"\bFailed to start (?:the )?[Mm]inecraft server\b"),
    re.compile(r"\bFailed to create mod instance\b"),
    re.compile(r"\bErrors occurred during loading\b"),
    re.compile(r"\bAttempted to load class .* for invalid dist\b"),
    re.compile(r"\bjava\.lang\.NoSuchMethodError\b"),
    re.compile(r"\bjava\.lang\.NoSuchFieldError\b"),
    re.compile(r"\bjava\.lang\.NoClassDefFoundError\b"),
    re.compile(r"\bjava\.lang\.ClassNotFoundException\b"),
    re.compile(r"Exception caught during firing event"),
    re.compile(r"\bUnsafe Referent usage found\b"),
)
OVERLOAD_MSG_RE = re.compile(
    r"^Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind$"
)
OFFLINE_MESSAGES = frozenset({
    "**** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
    "The server will make no attempt to authenticate usernames. Beware.",
    "While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.",
    'To change this, set "online-mode" to "true" in the server.properties file.',
})
VANILLA_1182_COMMAND_AMBIGUITIES = frozenset({
    "Ambiguity between arguments [teleport, location] and [teleport, destination] with inputs: [0.1 -0.5 .9, 0 0 0]",
    "Ambiguity between arguments [teleport, location] and [teleport, targets] with inputs: [0.1 -0.5 .9, 0 0 0]",
    "Ambiguity between arguments [teleport, destination] and [teleport, targets] with inputs: [Player, 0123, @e, dd12be42-52a9-4a91-a8a1-11c01849e498]",
    "Ambiguity between arguments [teleport, targets] and [teleport, destination] with inputs: [Player, 0123, dd12be42-52a9-4a91-a8a1-11c01849e498]",
    "Ambiguity between arguments [teleport, targets, location] and [teleport, targets, destination] with inputs: [0.1 -0.5 .9, 0 0 0]",
})
LANG_PROVIDER_MSG_RE = re.compile(
    r"^Mod file .+[/\\](?:javafmllanguage|lowcodelanguage|mclanguage|fmlcore)-1\.18\.2-40\.3\.0\.jar is missing mods\.toml file$"
)
UNION_PACK_MSG_RE = re.compile(
    r"^Assets URL 'union:/[^']+/forge-1\.18\.2-40\.3\.0_mapped_official_1\.18\.2\.jar%\d+!/(?:assets|data)/\.mcassetsroot' uses unexpected schema$"
)
FORGE_CFG_HEADER_RE = re.compile(
    r"^Configuration file .+[/\\](?:config|serverconfig)[/\\]([^/\\]+\.toml) is not correct\. Correcting\s*$"
)
FORGE_CFG_NULL_DEFAULT_RE = re.compile(
    r"^Incorrect key [A-Za-z0-9_.\-/ \[\]]+ was corrected from null to its default, .+\.\s*$"
)
FORGE_CFG_THREAD_RE = re.compile(r"^(?:modloading-worker-\d+|Server thread|main)$")
DONE_MARKER_RE = re.compile(r'Done \([^)]+\)! For help, type "help"')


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


def _resolve_server_spec(sdk_ws: Path, output_dir: Path, at_forge_jar: Path | None) -> dict[str, str]:
    spec = json.loads((sdk_ws / "launch-spec.json").read_text(encoding="utf-8"))
    runtime_cp = [Path(p) for p in spec["runtimeClasspath"]]
    by_name = {p.name: str(p) for p in runtime_cp}
    module_jars = [by_name[m] for m in BOOTSTRAP_MODULES]
    cp_file = sdk_ws / "build" / "classpath" / "runServer_minecraftClasspath.txt"
    if not cp_file.is_file():
        raise FileNotFoundError(f"Missing {cp_file}")
    if at_forge_jar is not None and at_forge_jar.is_file():
        patched = output_dir / "runServer_minecraftClasspath.txt"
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
        raise FileNotFoundError("Missing mapping-*-mapping.zip in Forge 1.18.2 classpath")
    return {
        "modulePath": os.pathsep.join(module_jars),
        "mappingZip": str(mapping_zip),
        "classpathFile": str(cp_file),
    }


def _write_server_configs(server_dir: Path, port: int) -> None:
    cfg = server_dir / "config"
    cfg.mkdir(parents=True, exist_ok=True)
    (cfg / "fml.toml").write_text(
        "versionCheck = false\n"
        'defaultConfigPath = "defaultconfigs"\n'
        "maxThreads = -1\n"
        "splashscreen = false\n",
        encoding="utf-8",
    )
    (server_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (server_dir / "server.properties").write_text(
        f"server-ip=127.0.0.1\n"
        f"server-port={port}\n"
        "online-mode=false\n"
        "enable-command-block=true\n"
        "spawn-protection=0\n"
        "max-tick-time=120000\n"
        "level-name=world\n"
        "level-type=default\n"
        "gamemode=creative\n"
        "difficulty=peaceful\n"
        "allow-flight=true\n"
        "view-distance=6\n",
        encoding="utf-8",
    )


def _server_cmd(
    java_exe: str,
    boot_spec: dict[str, str],
    extra_jvm_args: list[str],
    probe_classes: Path,
) -> tuple[list[str], dict[str, str]]:
    cmd = [
        java_exe,
        "-Xmx2G",
        "-XX:+IgnoreUnrecognizedVMOptions",
        f"-DlegacyClassPath.file={boot_spec['classpathFile']}",
        f"-DignoreList={IGNORE_LIST}",
        f"-DmergeModules={MERGE_MODULES}",
        "-Dforge.logging.console.level=info",
        "-Dforge.logging.markers=REGISTRIES",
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
        "cpw.mods.bootstraplauncher.BootstrapLauncher",
        "--launchTarget",
        "forgeserveruserdev",
        "--gameDir",
        ".",
        "--fml.forgeVersion",
        "40.3.0",
        "--fml.mcVersion",
        "1.18.2",
        "--fml.forgeGroup",
        "net.minecraftforge",
        "--fml.mcpVersion",
        "20220404.173914",
        "--nogui",
    ]
    env = os.environ.copy()
    env["MCP_MAPPINGS"] = "official_1.18.2"
    env["MOD_CLASSES"] = f"modporterprobe%%{probe_classes}"
    return cmd, env


def _classify_log(
    path: Path,
    role: str,
    log_kind: str,
    phase: str,
    vanilla_warn_keys: Counter[str],
    target_namespaces: list[str],
) -> dict:
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    has_done = any(DONE_MARKER_RE.search(l) for l in lines)
    blocking: list[str] = []
    env_notices: list[dict] = []
    pre_existing: list[dict] = []
    warn_keys: Counter[str] = Counter()

    datapack_pats = [
        re.compile(rf"(?:Parsing error loading recipe|Couldn't parse loot table|Couldn't parse loot modifier|Parsing error loading.*?) {re.escape(ns)}:")
        for ns in target_namespaces
    ]

    for idx, raw in enumerate(lines, start=1):
        clean = ANSI_RE.sub("", raw)
        is_fatal = bool(DIAG_ERROR_FATAL_RE.search(clean)) or any(p.search(clean) for p in LOG_FATAL_PATTERNS) or any(p.search(clean) for p in datapack_pats)
        is_warn = (not is_fatal) and bool(DIAG_WARN_RE.search(clean))
        if not is_fatal and not is_warn:
            continue

        if is_fatal:
            blocking.append(f"{role}:{idx}: FATAL/ERROR: {clean[:260]}")
            continue

        # Console-only Log4j2 non-TTY notice
        if log_kind == "console" and LOG4J_NON_TTY_RE.fullmatch(clean):
            env_notices.append({"role": role, "line": idx, "kind": "log4j2-non-tty", "text": clean})
            continue

        pat = CONSOLE_EVENT_RE if log_kind == "console" else GAME_EVENT_RE
        m = pat.fullmatch(clean)
        if not m:
            blocking.append(f"{role}:{idx}: nonstandard WARN: {clean[:260]}")
            continue
        thread, level, logger, msg = m.group(2), m.group(3), m.group(4), m.group(5)
        if level != "WARN":
            blocking.append(f"{role}:{idx}: unexpected level {level}: {clean[:260]}")
            continue

        if logger.startswith(("minecraft/", "mojang/")):
            simple_logger = logger.split("/", 1)[1].rstrip("/")
        else:
            simple_logger = logger.split("/", 1)[0].split(".")[-1]
        key = f"{thread}|{level}|{simple_logger}|{msg.strip()}"
        warn_keys[key] += 1

        # Strictly verified non-functional Forge 1.18.2 environment notices
        if thread == "Server thread" and simple_logger == "MinecraftServer" and OVERLOAD_MSG_RE.fullmatch(msg):
            env_notices.append({"role": role, "line": idx, "kind": "server-overload", "key": key})
            continue
        if thread == "Server thread" and simple_logger == "DedicatedServer" and msg in OFFLINE_MESSAGES:
            env_notices.append({"role": role, "line": idx, "kind": "offline-mode-banner", "key": key})
            continue
        if thread == "main" and simple_logger == "Commands" and msg in VANILLA_1182_COMMAND_AMBIGUITIES:
            env_notices.append({"role": role, "line": idx, "kind": "vanilla-1182-command-ambiguity", "key": key})
            continue
        if simple_logger == "ModFileParser" and LANG_PROVIDER_MSG_RE.fullmatch(msg):
            env_notices.append({"role": role, "line": idx, "kind": "forge-lang-jar-no-mods-toml", "key": key})
            continue
        if simple_logger == "VanillaPackResources" and UNION_PACK_MSG_RE.fullmatch(msg):
            env_notices.append({"role": role, "line": idx, "kind": "forgegradle-union-assets-url", "key": key})
            continue
        if phase == "initial" and FORGE_CFG_THREAD_RE.fullmatch(thread) and simple_logger == "ForgeConfigSpec" and (
            FORGE_CFG_HEADER_RE.fullmatch(msg) or FORGE_CFG_NULL_DEFAULT_RE.fullmatch(msg)
        ):
            env_notices.append({"role": role, "line": idx, "kind": "first-boot-forge-config-init", "key": key})
            continue

        if vanilla_warn_keys.get(key, 0) > 0:
            pre_existing.append({"role": role, "line": idx, "origin": "vanilla-1.18.2-control", "key": key})
            continue

        blocking.append(f"{role}:{idx}: unverified WARN: {clean[:260]}")

    if not has_done:
        blocking.append(f"{role}: missing server Done startup marker")

    return {
        "role": role,
        "sha256": _sha256(path),
        "hasDoneMarker": has_done,
        "blockingDiagnostics": blocking,
        "allowedEnvironmentNotices": env_notices,
        "verifiedPreExistingDiagnostics": pre_existing,
        "warnKeyCounts": dict(warn_keys),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-ws", type=Path, required=True)
    parser.add_argument("--probe-dir", type=Path, required=True)
    parser.add_argument("--jdk-home", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--target-project", type=Path, default=None)
    parser.add_argument("--target-mod-ids", default="")
    parser.add_argument("--vanilla-control", action="store_true")
    parser.add_argument("--vanilla-baseline-json", type=Path, default=None)
    parser.add_argument("--extra-mod", type=Path, action="append", default=[])
    parser.add_argument("--timeout", type=int, default=240)
    args = parser.parse_args(argv)

    out = args.output_dir.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True, exist_ok=True)

    probe_manifest = json.loads((args.probe_dir / "probe-manifest.json").read_text(encoding="utf-8"))
    probe_classes = Path(probe_manifest["probeClasses"])

    server_dir = out / "server"
    (server_dir / "mods").mkdir(parents=True, exist_ok=True)

    prod_jar: Path | None = None
    prod_jar_sha: str | None = None
    at_forge_jar: Path | None = None
    if not args.vanilla_control:
        if args.target_project is None:
            raise ValueError("--target-project is required unless --vanilla-control is set")
        proj = args.target_project.resolve(strict=True)
        prod_jar = _find_production_jar(proj)
        prod_jar_sha = _sha256(prod_jar)
        at_forge_jar = _find_at_forge_jar(proj)
        userdev_jar = _build_userdev_jar(proj, prod_jar, out / "target-userdev.jar")
        shutil.copy2(userdev_jar, server_dir / "mods" / userdev_jar.name)
        for em in args.extra_mod:
            shutil.copy2(em, server_dir / "mods" / em.name)

    port = _free_port()
    _write_server_configs(server_dir, port)

    java_exe = str((args.jdk_home / "bin" / "java").resolve(strict=True))
    boot_spec = _resolve_server_spec(args.sdk_ws, out, at_forge_jar)
    srg_to_mcp = args.sdk_ws / "build" / "createSrgToMcp" / "output.srg"
    mixin_args = (
        ["-Dmixin.env.remapRefMap=true", f"-Dmixin.env.refMapRemappingFile={srg_to_mcp}"]
        if srg_to_mcp.is_file()
        else []
    )
    target_props = [f"-Dmodporter.probe.targetModIds={args.target_mod_ids}"] if args.target_mod_ids else []

    state_path = out / "placed-state.json"
    init_receipt_path = out / "server-initial-receipt.json"
    reopen_receipt_path = out / "server-reopen-receipt.json"

    # Boot #1 (Initial world setup, block/BE/item/entity verification, save & clean stop)
    init_cmd, env = _server_cmd(
        java_exe,
        boot_spec,
        [
            *mixin_args,
            "-Dmodporter.probe.mode=server-initial",
            "-Dmodporter.probe.waitForClient=false",
            f"-Dmodporter.probe.statePath={state_path}",
            f"-Dmodporter.probe.receiptPath={init_receipt_path}",
            *target_props,
        ],
        probe_classes,
    )
    init_console = out / "server-initial.log"
    p1_rc = 124
    p1_timeout = False
    try:
        with init_console.open("w", encoding="utf-8") as lf:
            p1 = subprocess.run(init_cmd, cwd=str(server_dir), env=env, stdout=lf, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, timeout=args.timeout)
            p1_rc = p1.returncode
    except subprocess.TimeoutExpired:
        p1_timeout = True
    init_game = out / "server-initial-latest.log"
    if (server_dir / "logs" / "latest.log").is_file():
        shutil.copy2(server_dir / "logs" / "latest.log", init_game)

    # Boot #2 (Reopen saved world, verify block/BE/dimension persistence & clean stop)
    reopen_cmd, _ = _server_cmd(
        java_exe,
        boot_spec,
        [
            *mixin_args,
            "-Dmodporter.probe.mode=server-reopen",
            f"-Dmodporter.probe.statePath={state_path}",
            f"-Dmodporter.probe.receiptPath={reopen_receipt_path}",
            *target_props,
        ],
        probe_classes,
    )
    reopen_console = out / "server-reopen.log"
    p2_rc = 124
    p2_timeout = False
    if not p1_timeout:
        try:
            with reopen_console.open("w", encoding="utf-8") as lf:
                p2 = subprocess.run(reopen_cmd, cwd=str(server_dir), env=env, stdout=lf, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, timeout=args.timeout)
                p2_rc = p2.returncode
        except subprocess.TimeoutExpired:
            p2_timeout = True
    reopen_game = out / "server-reopen-latest.log"
    if (server_dir / "logs" / "latest.log").is_file():
        shutil.copy2(server_dir / "logs" / "latest.log", reopen_game)

    init_receipt = json.loads(init_receipt_path.read_text(encoding="utf-8")) if init_receipt_path.is_file() else None
    reopen_receipt = json.loads(reopen_receipt_path.read_text(encoding="utf-8")) if reopen_receipt_path.is_file() else None

    vanilla_keys: dict[str, Counter[str]] = {}
    if args.vanilla_baseline_json and args.vanilla_baseline_json.is_file():
        vb = json.loads(args.vanilla_baseline_json.read_text(encoding="utf-8"))
        for role, entry in vb.get("logAudits", {}).items():
            vanilla_keys[role] = Counter(entry.get("warnKeyCounts", {}))

    target_ns = [s.strip() for s in args.target_mod_ids.split(",") if s.strip()]
    if not target_ns and init_receipt:
        target_ns = list(init_receipt.get("targetModIds", []))

    audits = {}
    for role, path, kind, phase in (
        ("serverInitialLog", init_console, "console", "initial"),
        ("serverInitialGameLog", init_game, "game", "initial"),
        ("serverReopenLog", reopen_console, "console", "reopen"),
        ("serverReopenGameLog", reopen_game, "game", "reopen"),
    ):
        if path.is_file():
            audits[role] = _classify_log(path, role, kind, phase, vanilla_keys.get(role, Counter()), target_ns)
        else:
            audits[role] = {"role": role, "missing": True, "blockingDiagnostics": [f"Missing log {role}"]}

    errors: list[str] = []
    if p1_timeout:
        errors.append(f"server-initial timed out after {args.timeout}s")
    elif p1_rc != 0:
        errors.append(f"server-initial exit={p1_rc}")
    if p2_timeout:
        errors.append(f"server-reopen timed out after {args.timeout}s")
    elif p2_rc != 0:
        errors.append(f"server-reopen exit={p2_rc}")
    if init_receipt is None or init_receipt.get("passed") is not True:
        errors.append(f"server-initial receipt failed: {init_receipt}")
    if reopen_receipt is None or reopen_receipt.get("passed") is not True:
        errors.append(f"server-reopen receipt failed: {reopen_receipt}")
    if not args.vanilla_control and init_receipt and reopen_receipt:
        if not init_receipt.get("loadedTargetModIds"):
            errors.append("zero target mod IDs loaded")
        for field in ("placedBlockCount", "verifiedBlockEntityCount", "verifiedDimensionCount"):
            if reopen_receipt.get(field) != init_receipt.get(field):
                errors.append(f"reopen {field}={reopen_receipt.get(field)} != initial {init_receipt.get(field)}")
    for role, audit in audits.items():
        errors.extend(audit.get("blockingDiagnostics", []))

    passed = len(errors) == 0
    summary = {
        "policy": POLICY,
        "verificationTier": VERIFICATION_TIER,
        "vanillaControl": args.vanilla_control,
        "passed": passed,
        "productionJar": str(prod_jar) if prod_jar else None,
        "productionJarSha256": prod_jar_sha,
        "serverInitialExit": p1_rc,
        "serverReopenExit": p2_rc,
        "serverInitialReceipt": init_receipt,
        "serverReopenReceipt": reopen_receipt,
        "logAudits": audits,
        "errors": errors,
    }
    summary_path = out / "summary.json"
    summary_path.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({
        "passed": passed,
        "verificationTier": VERIFICATION_TIER,
        "loadedTargetModIds": (init_receipt or {}).get("loadedTargetModIds"),
        "placedBlockCount": (init_receipt or {}).get("placedBlockCount"),
        "verifiedBlockEntityCount": (init_receipt or {}).get("verifiedBlockEntityCount"),
        "verifiedItemCount": (init_receipt or {}).get("verifiedItemCount"),
        "verifiedEntityCount": (init_receipt or {}).get("verifiedEntityCount"),
        "reopenPlacedBlockCount": (reopen_receipt or {}).get("placedBlockCount"),
        "reopenBlockEntityCount": (reopen_receipt or {}).get("verifiedBlockEntityCount"),
        "blockingErrors": errors[:15],
        "summary": str(summary_path),
    }, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
