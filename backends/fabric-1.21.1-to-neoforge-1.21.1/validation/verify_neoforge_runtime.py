"""Standalone NeoForge 1.21.1 Dedicated Server Boot #1 / Boot #2 + verified-upstream-and-vanilla.v2 verifier.

Installs a pinned official NeoForge 21.1.230 dedicated server once under --server-template,
captures a clean vanilla NeoForge 21.1.230 baseline (Boot #1 + Boot #2), and verifies each
converted production mod JAR in its own isolated server runtime directory with strict
console + logs/latest.log auditing under `verified-upstream-and-vanilla.v2`.

All Linux results are explicitly labeled:
  "Linux Candidate Verified (pending final Windows Client Strict)"
"""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import zipfile

NEOFORGE_VERSION = "21.1.230"
NEOFORGE_INSTALLER_URL = (
    f"https://maven.neoforged.net/releases/net/neoforged/neoforge/"
    f"{NEOFORGE_VERSION}/neoforge-{NEOFORGE_VERSION}-installer.jar"
)
POLICY_NAME = "verified-upstream-and-vanilla.v2"
VERIFICATION_LABEL = "Linux Candidate Verified (pending final Windows Client Strict)"

DIAG_LINE_RE = re.compile(
    r"(\[(?:[^\]]*/)?(?:WARN|ERROR|FATAL)\]|Exception\b|MixinApplyError|InvalidMixinException|"
    r"ClassNotFoundException|NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError|"
    r"VerifyError|LinkageError|IllegalStateException|RuntimeException|Caused by:)"
)
TIMESTAMP_PREFIX_RE = re.compile(r"^\[[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]+)?\]\s*")
DATE_PREFIX_RE = re.compile(r"^\[[0-9]{2}[A-Za-z]{3}[0-9]{4}\s+[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]+\]\s*")
TIME_SECONDS_RE = re.compile(r"\([0-9]+(?:\.[0-9]+)?s\)")
PORT_RE = re.compile(r"(?:localhost|127\.0\.0\.1|\*):[0-9]+")
HEX_ADDR_RE = re.compile(r"@[0-9a-fA-F]{6,}")
UNION_MOD_INDEX_RE = re.compile(r"(server-[0-9.]+-[0-9.]+-srg\.jar)%23[0-9]+!")
SERVER_DONE_RE = re.compile(r"Done \([0-9]+(?:\.[0-9]+)?s\)! For help, type \"help\"")


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _normalize_diag(line: str, run_dir: Path | None = None) -> str:
    s = line.strip()
    s = DATE_PREFIX_RE.sub("", s)
    s = TIMESTAMP_PREFIX_RE.sub("", s)
    s = TIME_SECONDS_RE.sub("(Xs)", s)
    s = PORT_RE.sub("HOST:PORT", s)
    s = HEX_ADDR_RE.sub("@ADDR", s)
    if run_dir is not None:
        s = s.replace(str(run_dir.resolve()), "<RUN_DIR>")
    s = UNION_MOD_INDEX_RE.sub(r"\1%23<MOD>!", s)
    return s


def extract_diagnostics(text: str, run_dir: Path | None = None) -> list[str]:
    out: list[str] = []
    for raw in text.splitlines():
        if DIAG_LINE_RE.search(raw):
            out.append(_normalize_diag(raw, run_dir))
    return out


def ensure_neoforge_server_template(template_dir: Path, jdk21_home: Path) -> Path:
    template_dir = template_dir.resolve()
    unix_args = template_dir / "libraries" / "net" / "neoforged" / "neoforge" / NEOFORGE_VERSION / "unix_args.txt"
    if unix_args.is_file() and (template_dir / "run.sh").is_file():
        return template_dir
    template_dir.mkdir(parents=True, exist_ok=True)
    installer = template_dir / f"neoforge-{NEOFORGE_VERSION}-installer.jar"
    if not installer.is_file():
        print(f"[verify_runtime] downloading {NEOFORGE_INSTALLER_URL}", flush=True)
        req = urllib.request.Request(NEOFORGE_INSTALLER_URL, headers={"User-Agent": "ModPorter-Verify/1.0"})
        tmp = installer.with_suffix(".jar.part")
        with urllib.request.urlopen(req, timeout=180) as resp, tmp.open("wb") as out:
            shutil.copyfileobj(resp, out)
        tmp.replace(installer)
    java_exe = str(jdk21_home.resolve() / "bin" / "java")
    print(f"[verify_runtime] installing NeoForge {NEOFORGE_VERSION} dedicated server into {template_dir}", flush=True)
    subprocess.run(
        [java_exe, "-jar", str(installer), "--installServer"],
        cwd=str(template_dir),
        check=True,
    )
    if not unix_args.is_file():
        raise RuntimeError(f"NeoForge server installation missing {unix_args}")
    return template_dir


def _prepare_isolated_server_dir(template_dir: Path, run_dir: Path, port: int, mod_jars: list[Path], clean_world: bool) -> None:
    if clean_world and run_dir.exists():
        shutil.rmtree(run_dir)
    run_dir.mkdir(parents=True, exist_ok=True)
    # Symlink read-only server libraries to stay within VM disk budget
    lib_link = run_dir / "libraries"
    if not lib_link.exists():
        os.symlink(template_dir / "libraries", lib_link)
    (run_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (run_dir / "server.properties").write_text(
        "\n".join([
            "online-mode=false",
            f"server-port={port}",
            "server-ip=127.0.0.1",
            "level-name=world",
            "level-type=minecraft\\:normal",
            "motd=ModPorter Linux Candidate Verification",
            "max-tick-time=-1",
            "spawn-protection=0",
            "view-distance=4",
            "simulation-distance=4",
            "enable-command-block=true",
            "sync-chunk-writes=true",
            "pause-when-empty-seconds=0",
        ]) + "\n",
        encoding="utf-8",
    )
    mods_dir = run_dir / "mods"
    if mods_dir.exists():
        shutil.rmtree(mods_dir)
    mods_dir.mkdir(parents=True, exist_ok=True)
    for jar in mod_jars:
        shutil.copy2(jar, mods_dir / jar.name)


def run_server_boot(
    template_dir: Path,
    run_dir: Path,
    jdk21_home: Path,
    commands: list[str],
    timeout_sec: int = 180,
) -> dict:
    java_exe = str(jdk21_home.resolve() / "bin" / "java")
    unix_args = template_dir / "libraries" / "net" / "neoforged" / "neoforge" / NEOFORGE_VERSION / "unix_args.txt"
    logs_dir = run_dir / "logs"
    latest_log = logs_dir / "latest.log"
    if latest_log.is_file():
        latest_log.unlink()

    cmd = [
        java_exe,
        "-Xms1G",
        "-Xmx3G",
        "-Djava.awt.headless=true",
        f"@{unix_args}",
        "--nogui",
    ]
    start_ts = time.time()
    proc = subprocess.Popen(
        cmd,
        cwd=str(run_dir),
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
    )

    console_lines: list[str] = []
    server_done = threading.Event()

    def _reader() -> None:
        assert proc.stdout is not None
        for line in proc.stdout:
            console_lines.append(line.rstrip("\r\n"))
            if SERVER_DONE_RE.search(line):
                server_done.set()

    t = threading.Thread(target=_reader, daemon=True)
    t.start()

    reached_done = server_done.wait(timeout=timeout_sec)
    if reached_done and proc.stdin is not None:
        try:
            time.sleep(2.0)
            for c in commands:
                proc.stdin.write(c + "\n")
                proc.stdin.flush()
                time.sleep(1.0)
            proc.stdin.write("save-all\n")
            proc.stdin.flush()
            time.sleep(2.0)
            proc.stdin.write("stop\n")
            proc.stdin.flush()
        except BrokenPipeError:
            pass
    else:
        proc.terminate()

    try:
        rc = proc.wait(timeout=60)
    except subprocess.TimeoutExpired:
        proc.kill()
        rc = proc.wait(timeout=15)
    t.join(timeout=10)
    elapsed = round(time.time() - start_ts, 2)

    console_text = "\n".join(console_lines) + "\n"
    game_log_text = latest_log.read_text(encoding="utf-8", errors="replace") if latest_log.is_file() else ""
    level_dat = run_dir / "world" / "level.dat"

    return {
        "exitCode": rc,
        "elapsedSec": elapsed,
        "reachedServerDone": reached_done,
        "worldPersisted": level_dat.is_file() and level_dat.stat().st_size > 0,
        "consoleText": console_text,
        "gameLogText": game_log_text,
        "consoleDiagnostics": extract_diagnostics(console_text, run_dir),
        "gameLogDiagnostics": extract_diagnostics(game_log_text, run_dir),
    }


def audit_against_baseline(boot_res: dict, baseline_res: dict, label: str) -> dict:
    findings: list[dict] = []
    for channel, key in (("console", "consoleDiagnostics"), ("gameLog", "gameLogDiagnostics")):
        cand_counts = Counter(boot_res[key])
        base_counts = Counter(baseline_res[key])
        for diag, count in sorted(cand_counts.items()):
            base_n = base_counts.get(diag, 0)
            if count > base_n:
                findings.append({
                    "boot": label,
                    "channel": channel,
                    "diagnostic": diag,
                    "candidateCount": count,
                    "baselineCount": base_n,
                })
    return {
        "policy": POLICY_NAME,
        "passed": len(findings) == 0,
        "findingCount": len(findings),
        "findings": findings,
    }


def check_mod_loaded(boot_res: dict, mod_id: str) -> bool:
    combined = boot_res["consoleText"] + "\n" + boot_res["gameLogText"]
    patterns = [
        rf"\b{re.escape(mod_id)}\b",
        rf"Mod File:.*{re.escape(mod_id)}",
        rf"Found mod file .* with modid {re.escape(mod_id)}",
    ]
    return any(re.search(p, combined, re.IGNORECASE) for p in patterns)


def inspect_mod_jar(jar_path: Path) -> dict:
    with zipfile.ZipFile(jar_path) as zf:
        names = set(zf.namelist())
        has_toml = "META-INF/neoforge.mods.toml" in names
        has_fabric_json = "fabric.mod.json" in names
        class_count = sum(1 for n in names if n.endswith(".class"))
        mixin_jsons = sorted(n for n in names if n.endswith(".mixins.json"))
    return {
        "jarName": jar_path.name,
        "sha256": _sha256(jar_path),
        "sizeBytes": jar_path.stat().st_size,
        "hasNeoForgeModsToml": has_toml,
        "hasLegacyFabricModJson": has_fabric_json,
        "classCount": class_count,
        "mixinConfigs": mixin_jsons,
    }


def verify_case(
    template_dir: Path,
    work_root: Path,
    jdk21_home: Path,
    baseline: dict,
    mod_id: str,
    mod_jar: Path,
    port_base: int,
    extra_commands: list[str],
    out_dir: Path,
) -> dict:
    run_dir = work_root / f"server-{mod_id}"
    jar_info = inspect_mod_jar(mod_jar)
    cmds = ["list", "seed"] + extra_commands

    # Boot #1 (fresh world)
    _prepare_isolated_server_dir(template_dir, run_dir, port_base, [mod_jar], clean_world=True)
    b1 = run_server_boot(template_dir, run_dir, jdk21_home, cmds)
    b1_loaded = check_mod_loaded(b1, mod_id)
    b1_audit = audit_against_baseline(b1, baseline["boot1"], "boot1")

    # Boot #2 (reopen persisted world)
    _prepare_isolated_server_dir(template_dir, run_dir, port_base + 1, [mod_jar], clean_world=False)
    b2 = run_server_boot(template_dir, run_dir, jdk21_home, cmds)
    b2_loaded = check_mod_loaded(b2, mod_id)
    b2_audit = audit_against_baseline(b2, baseline["boot2"], "boot2")

    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / f"{mod_id}-boot1-console.log").write_text(b1["consoleText"], encoding="utf-8")
    (out_dir / f"{mod_id}-boot1-latest.log").write_text(b1["gameLogText"], encoding="utf-8")
    (out_dir / f"{mod_id}-boot2-console.log").write_text(b2["consoleText"], encoding="utf-8")
    (out_dir / f"{mod_id}-boot2-latest.log").write_text(b2["gameLogText"], encoding="utf-8")

    passed = (
        jar_info["hasNeoForgeModsToml"]
        and not jar_info["hasLegacyFabricModJson"]
        and b1["exitCode"] == 0
        and b1["reachedServerDone"]
        and b1["worldPersisted"]
        and b1_loaded
        and b1_audit["passed"]
        and b2["exitCode"] == 0
        and b2["reachedServerDone"]
        and b2["worldPersisted"]
        and b2_loaded
        and b2_audit["passed"]
    )
    summary = {
        "modId": mod_id,
        "verificationLevel": VERIFICATION_LABEL,
        "policy": POLICY_NAME,
        "neoforgeVersion": NEOFORGE_VERSION,
        "passed": passed,
        "jar": jar_info,
        "boot1": {
            "exitCode": b1["exitCode"],
            "elapsedSec": b1["elapsedSec"],
            "reachedServerDone": b1["reachedServerDone"],
            "worldPersisted": b1["worldPersisted"],
            "modLoadedInLog": b1_loaded,
            "audit": b1_audit,
        },
        "boot2": {
            "exitCode": b2["exitCode"],
            "elapsedSec": b2["elapsedSec"],
            "reachedServerDone": b2["reachedServerDone"],
            "worldPersisted": b2["worldPersisted"],
            "modLoadedInLog": b2_loaded,
            "audit": b2_audit,
        },
    }
    (out_dir / f"{mod_id}-runtime-summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    return summary


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server-template", type=Path, required=True)
    parser.add_argument("--work-root", type=Path, required=True)
    parser.add_argument("--jdk-21", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument("--case", action="append", default=[], help="modId=jarPath[:cmd1;cmd2]")
    parser.add_argument("--base-port", type=int, default=25610)
    args = parser.parse_args(argv)

    template_dir = ensure_neoforge_server_template(args.server_template, args.jdk_21)
    args.out_dir.mkdir(parents=True, exist_ok=True)

    # Capture or load vanilla NeoForge 21.1.230 dedicated server baseline (Boot #1 + Boot #2)
    baseline_cache = args.out_dir / "vanilla-neoforge-baseline.json"
    if baseline_cache.is_file():
        baseline = json.loads(baseline_cache.read_text(encoding="utf-8"))
    else:
        base_dir = args.work_root / "server-vanilla-baseline"
        _prepare_isolated_server_dir(template_dir, base_dir, args.base_port, [], clean_world=True)
        vb1 = run_server_boot(template_dir, base_dir, args.jdk_21, ["list", "seed"])
        _prepare_isolated_server_dir(template_dir, base_dir, args.base_port + 1, [], clean_world=False)
        vb2 = run_server_boot(template_dir, base_dir, args.jdk_21, ["list", "seed"])
        if not (vb1["exitCode"] == 0 and vb1["reachedServerDone"] and vb2["exitCode"] == 0 and vb2["reachedServerDone"]):
            raise RuntimeError(f"Vanilla NeoForge {NEOFORGE_VERSION} server baseline failed: b1={vb1['exitCode']} b2={vb2['exitCode']}")
        (args.out_dir / "vanilla-boot1-console.log").write_text(vb1["consoleText"], encoding="utf-8")
        (args.out_dir / "vanilla-boot1-latest.log").write_text(vb1["gameLogText"], encoding="utf-8")
        (args.out_dir / "vanilla-boot2-console.log").write_text(vb2["consoleText"], encoding="utf-8")
        (args.out_dir / "vanilla-boot2-latest.log").write_text(vb2["gameLogText"], encoding="utf-8")
        baseline = {
            "neoforgeVersion": NEOFORGE_VERSION,
            "policy": POLICY_NAME,
            "boot1": {
                "exitCode": vb1["exitCode"],
                "consoleDiagnostics": vb1["consoleDiagnostics"],
                "gameLogDiagnostics": vb1["gameLogDiagnostics"],
            },
            "boot2": {
                "exitCode": vb2["exitCode"],
                "consoleDiagnostics": vb2["consoleDiagnostics"],
                "gameLogDiagnostics": vb2["gameLogDiagnostics"],
            },
        }
        baseline_cache.write_text(json.dumps(baseline, indent=2) + "\n", encoding="utf-8")

    results = []
    all_ok = True
    for idx, spec in enumerate(args.case):
        mod_id, rest = spec.split("=", 1)
        if "::" in rest:
            jar_str, cmd_str = rest.split("::", 1)
            extra_cmds = [c for c in cmd_str.split(";") if c.strip()]
        else:
            jar_str, extra_cmds = rest, []
        res = verify_case(
            template_dir=template_dir,
            work_root=args.work_root,
            jdk21_home=args.jdk_21,
            baseline=baseline,
            mod_id=mod_id,
            mod_jar=Path(jar_str),
            port_base=args.base_port + 10 + idx * 4,
            extra_commands=extra_cmds,
            out_dir=args.out_dir,
        )
        results.append(res)
        if not res["passed"]:
            all_ok = False
        print(json.dumps({"modId": mod_id, "passed": res["passed"], "b1Audit": res["boot1"]["audit"]["findingCount"], "b2Audit": res["boot2"]["audit"]["findingCount"]}), flush=True)

    batch_summary = {
        "verificationLevel": VERIFICATION_LABEL,
        "policy": POLICY_NAME,
        "neoforgeVersion": NEOFORGE_VERSION,
        "allPassed": all_ok,
        "cases": results,
    }
    (args.out_dir / "batch-runtime-summary.json").write_text(json.dumps(batch_summary, indent=2) + "\n", encoding="utf-8")
    return 0 if all_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
