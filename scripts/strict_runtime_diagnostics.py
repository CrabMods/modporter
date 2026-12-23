"""Strict runtime diagnostics shared by world readers and native receipt replay."""

import hashlib
import json
from pathlib import Path
import re

POLICY = "strict-functional.v3"
ANSI = re.compile(r"\x1b\[[0-9;]*m")
LEVEL = re.compile(r"(?:[/\[](WARN(?:ING)?|ERROR|FATAL|SEVERE)\]|^(WARN(?:ING)?|ERROR|FATAL|SEVERE)\b)")
EVENT = re.compile(r"^\[[^\[\]]*\d\d:\d\d:\d\d(?:\.\d+)?\] \[([^/\]]+)/WARN\] \[([^\]]+)\]: (.*)$")
OVERLOAD = re.compile(r"Can't keep up! Is the server overloaded\? Running \d+ms or \d+ ticks behind")
SERVERS = {"minecraft/MinecraftServer", "net.minecraft.server.MinecraftServer/"}
CATALOG = (Path(__file__).resolve().parents[1] / "backends/neoforge-1.21.1-to-neoforge-26.1.2"
           / "validation/config/known-log-conditions.json")


FORGE_LOGS = {
    "serverInitialLog": "server-initial.log", "serverInitialLatestLog": "server-initial-latest.log",
    "clientLog": "client.log", "clientLatestLog": "client-latest.log",
    "serverReopenLog": "server-reopen.log", "serverReopenLatestLog": "server-reopen-latest.log",
}


def forge_log_records(directory):
    """Seal the game file and the process console separately for all three launches."""
    records = {}
    for role, name in FORGE_LOGS.items():
        path = directory / name
        if path.is_symlink() or not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Missing or linked log: {name}")
        records[role] = str(path.resolve())
        records[role + "Sha256"] = hashlib.sha256(path.read_bytes()).hexdigest()
    if records["serverReopenLatestLogSha256"] == records["serverInitialLatestLogSha256"]:
        raise ValueError("Stale server log after reopening the world")
    return records


def host_overload(line):
    match = EVENT.fullmatch(line)
    return bool(match and match[1] == "Server thread" and match[2] in SERVERS and OVERLOAD.fullmatch(match[3]))


def forge_findings(text, label):
    """Existing loader-specific crash checks still apply, including exceptions without a level."""
    for number, raw in enumerate(text.splitlines(), 1):
        line = ANSI.sub("", raw)
        if LEVEL.search(line) and not host_overload(line):
            yield f"{label}:{number} unverified runtime diagnostic: {line[:250]}"


def _platform_notice(line, lane, notices):
    if host_overload(line):
        return "vanilla-server-overload-warning"
    match = EVENT.fullmatch(line)
    if not match:
        return None
    thread, logger, message = match.groups()
    # Console uses a short logger and the game file uses its fully qualified name.
    if thread in {"main", "Server thread", "Render thread"} and logger in {
        "minecraft/Commands", "net.minecraft.commands.Commands/"
    }:
        key = "[minecraft/Commands]: " + message
    elif lane == "client" and thread == "Render thread" and logger in {
        "mojang/GlProgram", "com.mojang.blaze3d.opengl.GlProgram/"
    }:
        key = "[mojang/GlProgram]: " + message
    elif lane == "client" and thread == "Render thread" and logger in {
        "minecraft/ClientPacketListener", "net.minecraft.client.multiplayer.ClientPacketListener/"
    }:
        key = "[minecraft/ClientPacketListener]: " + message
    else:
        return None
    return notices.get(key)


def verify_native_diagnostics(audit, lane, artifacts):
    """Re-read both sealed logs. A passed flag or historical origin proof alone is insufficient."""
    if audit.get("runtimeWarningPolicy") != POLICY:
        raise ValueError(f"Runtime log audit predates the functional warning policy: {lane}")
    if (audit.get("passed") is not True or audit.get("findingCount") != 0 or audit.get("findings") != []
            or audit.get("lane") != lane):
        raise ValueError(f"Strict log failure: {lane}")
    rows = audit.get("allowedConditions")
    if not isinstance(rows, list) or audit.get("allowedConditionCount") != len(rows):
        raise ValueError("Invalid diagnostic count")
    notices = {item["value"]: item["id"] for item in json.loads(CATALOG.read_bytes())["conditions"]
               if lane in item["lanes"] and item["matchKind"] == "suffix"
               and re.fullmatch(r"vanilla-2612-(?:command-ambiguity-(?:[1-9]|10)|client-diagnostic-1[123])", item["id"])}
    records = {}
    for row in rows:
        if not isinstance(row, dict) or type(row.get("line")) is not int:
            raise ValueError("Malformed diagnostic record")
        key = (row.get("log", "console"), row["line"])
        if key in records:
            raise ValueError("Duplicate diagnostic record")
        records[key] = row
    for role, artifact, digest in (("console", "runtimeLog", audit.get("logSha256")),
                                   ("game", "gameLog", (audit.get("gameLog") or {}).get("sha256"))):
        ref = artifacts[artifact]
        raw = Path(ref["path"]).read_bytes()
        if not raw or not hashlib.sha256(raw).hexdigest() == digest == ref["sha256"]:
            raise ValueError(f"Changed or missing {lane} {role} log")
        for number, raw_line in enumerate(raw.decode("utf-8-sig").splitlines(), 1):
            line = ANSI.sub("", raw_line)
            if not LEVEL.search(line):
                continue
            row = records.pop((role, number), None)
            allowed = _platform_notice(line, lane, notices)
            # A mirrored game event may have only a console record. Validate its own text anyway.
            if row is None and role == "game" and allowed:
                continue
            if row and row.get("text") == line.strip():
                if allowed and row.get("conditionId") == allowed and not row.get("evidence"):
                    continue
                # The caller also re-derives the vanilla asset proof from the inventory and both logs.
                if (lane == "client" and (row.get("evidence") or {}).get("kind") == "vanilla-empty-sound"
                        and str(row.get("conditionId", "")).startswith("vanilla-empty-sound:minecraft:")):
                    continue
            raise ValueError(f"Unverified runtime diagnostic: {lane} {role}:{number} {line[:180]}")
    if records:
        raise ValueError("Diagnostic record lacks an original log occurrence")
