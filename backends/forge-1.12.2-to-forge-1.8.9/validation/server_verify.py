"""Forge 1.8.9-11.15.1.2318 Dedicated Server Boot #1/#2 & verified-upstream-and-vanilla.v2 log audit."""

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
import struct
import subprocess
import sys
import threading
import time
import urllib.request
import zipfile

_SCRIPTS_DIR = Path(__file__).resolve().parents[3] / "scripts"
if _SCRIPTS_DIR.is_dir() and str(_SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(_SCRIPTS_DIR))
from strict_artifacts import runtime_payload  # noqa: E402

FORGE_189_VERSION = "1.8.9-11.15.1.2318-1.8.9"
FORGE_INSTALLER_URL = (
    f"https://maven.minecraftforge.net/net/minecraftforge/forge/{FORGE_189_VERSION}/"
    f"forge-{FORGE_189_VERSION}-installer.jar"
)
UNIVERSAL_JAR_NAME = f"forge-{FORGE_189_VERSION}-universal.jar"
VANILLA_SERVER_NAME = "minecraft_server.1.8.9.jar"

ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")
TIME_RE = re.compile(r"^\[\d{2}:\d{2}:\d{2}\]\s+")
DIAG_LEVEL_RE = re.compile(r"/(WARN(?:ING)?|ERROR|FATAL|SEVERE)\]")
FATAL_CRASH_RE = re.compile(r"Exception in thread|/(FATAL|SEVERE)\]|There was a severe problem during mod loading|cpw\.mods\.fml|net\.minecraftforge\.fml\.common\.LoaderException")
OVERLOAD_RE = re.compile(r"Can't keep up! Did the system time change, or is the server overloaded\?")
MOD_STATE_RE = re.compile(r"^\s*([ULCHIJADE]{5,7})\s+([^\s{]+)\{([^}]+)\}\s+\[([^\]]+)\]")
FML_SENT_EVENT_RE = re.compile(r"Sent event (FMLPostInitializationEvent|FMLServerStartedEvent|FMLServerStoppedEvent) to mod ([^\s]+)")
FML_LOADED_COUNT_RE = re.compile(r"Forge Mod Loader has successfully loaded (\d+) mods")
TEMPLATE_TOKEN_RE = re.compile(r"(@[^@\s]+@|\$\{[^}]+\}|%[^%\s]+%)")
VALID_MODID_RE = re.compile(r"^[A-Za-z0-9_.-]+$")
MCMOD_MODID_RE = re.compile(r'"modid"\s*:\s*"([^"]+)"')


def _skip_element_value(data: bytes, pos: int) -> int:
    tag = chr(data[pos])
    pos += 1
    if tag in "BCDFIJSZs":
        return pos + 2
    if tag == "e":
        return pos + 4
    if tag == "c":
        return pos + 2
    if tag == "@":
        _, pos = _parse_annotation(data, pos, {})
        return pos
    if tag == "[":
        count = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        for _ in range(count):
            pos = _skip_element_value(data, pos)
        return pos
    raise ValueError(f"Unsupported JVM annotation element tag {tag!r}")


def _parse_annotation(data: bytes, pos: int, cp: dict[int, object]) -> tuple[tuple[str | None, dict[str, object]], int]:
    type_idx, num_pairs = struct.unpack_from(">HH", data, pos)
    pos += 4
    desc = cp.get(type_idx)
    values: dict[str, object] = {}
    for _ in range(num_pairs):
        name_idx = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        key = cp.get(name_idx)
        tag = chr(data[pos])
        if tag == "s":
            val_idx = struct.unpack_from(">H", data, pos + 1)[0]
            pos += 3
            if isinstance(key, str):
                values[key] = cp.get(val_idx)
        elif tag == "Z":
            val_idx = struct.unpack_from(">H", data, pos + 1)[0]
            pos += 3
            if isinstance(key, str):
                values[key] = bool(cp.get(val_idx))
        else:
            pos = _skip_element_value(data, pos)
    return (desc if isinstance(desc, str) else None, values), pos


def _parse_class_mod_annotations(class_bytes: bytes) -> list[dict[str, object]]:
    """Parse JVM §4.7.16 RuntimeVisibleAnnotations for @net.minecraftforge.fml.common.Mod directly from bytecode."""
    if len(class_bytes) < 10 or struct.unpack_from(">I", class_bytes, 0)[0] != 0xCAFEBABE:
        return []
    pos = 8
    cp_count = struct.unpack_from(">H", class_bytes, pos)[0]
    pos += 2
    cp: dict[int, object] = {}
    idx = 1
    while idx < cp_count:
        tag = class_bytes[pos]
        pos += 1
        if tag == 1:  # Utf8
            length = struct.unpack_from(">H", class_bytes, pos)[0]
            pos += 2
            cp[idx] = class_bytes[pos:pos + length].decode("utf-8", errors="replace")
            pos += length
        elif tag == 3:  # Integer
            cp[idx] = struct.unpack_from(">i", class_bytes, pos)[0]
            pos += 4
        elif tag == 4:  # Float
            pos += 4
        elif tag in (5, 6):  # Long, Double (occupy two CP slots)
            pos += 8
            idx += 1
        elif tag in (7, 8, 16, 19, 20):  # Class, String, MethodType, Module, Package
            pos += 2
        elif tag in (9, 10, 11, 12, 17, 18):  # Fieldref, Methodref, InterfaceMethodref, NameAndType, Dynamic, InvokeDynamic
            pos += 4
        elif tag == 15:  # MethodHandle
            pos += 3
        else:
            return []
        idx += 1

    # Skip access_flags(2), this_class(2), super_class(2), interfaces
    pos += 6
    iface_count = struct.unpack_from(">H", class_bytes, pos)[0]
    pos += 2 + 2 * iface_count
    # Skip fields & methods
    for _ in range(2):
        member_count = struct.unpack_from(">H", class_bytes, pos)[0]
        pos += 2
        for _ in range(member_count):
            pos += 6
            attr_count = struct.unpack_from(">H", class_bytes, pos)[0]
            pos += 2
            for _ in range(attr_count):
                _, attr_len = struct.unpack_from(">HI", class_bytes, pos)
                pos += 6 + attr_len

    # Class attributes -> RuntimeVisibleAnnotations
    mods: list[dict[str, object]] = []
    class_attr_count = struct.unpack_from(">H", class_bytes, pos)[0]
    pos += 2
    for _ in range(class_attr_count):
        attr_name_idx, attr_len = struct.unpack_from(">HI", class_bytes, pos)
        pos += 6
        attr_end = pos + attr_len
        if cp.get(attr_name_idx) == "RuntimeVisibleAnnotations":
            ann_count = struct.unpack_from(">H", class_bytes, pos)[0]
            cur = pos + 2
            for _ in range(ann_count):
                (desc, values), cur = _parse_annotation(class_bytes, cur, cp)
                if desc == "Lnet/minecraftforge/fml/common/Mod;":
                    mods.append({
                        "modid": values.get("modid"),
                        "clientSideOnly": bool(values.get("clientSideOnly", False)),
                    })
        pos = attr_end
    return mods


def inspect_jar_mod_metadata(jar_path: Path) -> dict[str, object]:
    """Extract compiled @Mod bytecode annotations and concrete mcmod.info modids from a built mod JAR."""
    compiled_mods: list[dict[str, object]] = []
    mcmod_ids: list[str] = []
    with zipfile.ZipFile(jar_path) as zf:
        names = zf.namelist()
        if "mcmod.info" in names:
            raw = zf.read("mcmod.info").decode("utf-8", errors="replace")
            for m in MCMOD_MODID_RE.finditer(raw):
                val = m.group(1).strip()
                if val and not TEMPLATE_TOKEN_RE.search(val):
                    mcmod_ids.append(val)
        for name in names:
            if not name.endswith(".class"):
                continue
            raw_cls = zf.read(name)
            if b"Lnet/minecraftforge/fml/common/Mod;" not in raw_cls:
                continue
            for entry in _parse_class_mod_annotations(raw_cls):
                compiled_mods.append({"class": name[:-6].replace("/", "."), **entry})
    return {
        "compiledMods": compiled_mods,
        "mcmodInfoModIds": mcmod_ids,
    }


def audit_mod_jar_metadata(
    jar_path: Path,
    expected_modid: str | None = None,
    client_side_only: bool = False,
) -> tuple[dict[str, object], list[str]]:
    """Fail-closed audit of compiled @Mod(modid) bytecode vs mcmod.info and expected mod ID."""
    meta = inspect_jar_mod_metadata(jar_path)
    findings: list[str] = []
    compiled = meta["compiledMods"]
    mcmod_ids = meta["mcmodInfoModIds"]

    if expected_modid and (TEMPLATE_TOKEN_RE.search(expected_modid) or not VALID_MODID_RE.match(expected_modid)):
        findings.append(f"jar-metadata: expected_modid '{expected_modid}' is invalid or contains an unexpanded template token")

    if not compiled:
        findings.append(f"jar-metadata: no compiled @Mod annotation found in {jar_path.name}")
        return meta, findings

    valid_compiled_ids: list[str] = []
    for entry in compiled:
        mid = entry.get("modid")
        cls_name = entry.get("class")
        if not isinstance(mid, str) or not mid:
            findings.append(f"jar-metadata: compiled @Mod on {cls_name} is missing a string modid")
            continue
        if TEMPLATE_TOKEN_RE.search(mid):
            findings.append(f"jar-metadata: compiled @Mod(modid='{mid}') on {cls_name} contains an unexpanded template token")
            continue
        if not VALID_MODID_RE.match(mid):
            findings.append(f"jar-metadata: compiled @Mod(modid='{mid}') on {cls_name} has invalid Forge modid syntax")
            continue
        valid_compiled_ids.append(mid)
        if mcmod_ids and not any(m.lower() == mid.lower() for m in mcmod_ids):
            findings.append(
                f"jar-metadata: compiled @Mod(modid='{mid}') on {cls_name} conflicts with mcmod.info modid(s) {mcmod_ids}"
            )

    if expected_modid and valid_compiled_ids:
        if not any(mid.lower() == expected_modid.lower() for mid in valid_compiled_ids):
            findings.append(
                f"jar-metadata: expected_modid '{expected_modid}' does not match compiled @Mod modid(s) {valid_compiled_ids}"
            )

    if client_side_only and not any(
        e.get("clientSideOnly") is True and
        (not expected_modid or str(e.get("modid")).lower() == expected_modid.lower())
        for e in compiled
    ):
        findings.append(
            f"jar-metadata: --client-side-only was requested, but compiled @Mod bytecode in {jar_path.name} does not set clientSideOnly=true"
        )

    return meta, findings


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def _resolve_java8(explicit: Path | None) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    for cand in (
        explicit,
        Path(os.environ["MODPORTER_JAVA_8_HOME"]) if os.environ.get("MODPORTER_JAVA_8_HOME") else None,
        Path("/opt/jdks/jdk8"),
    ):
        if cand and (cand / "bin" / exe).is_file():
            return (cand / "bin" / exe).resolve()
    raise FileNotFoundError("Could not locate Java 8 for Forge 1.8.9 dedicated server")


def ensure_server_template(cache_dir: Path, java8: Path, vanilla_server_src: Path | None = None) -> Path:
    """Install Forge 1.8.9-11.15.1.2318 server template once and reuse across all runs."""
    template = cache_dir / "template-1.8.9"
    universal = template / UNIVERSAL_JAR_NAME
    vanilla = template / VANILLA_SERVER_NAME
    if universal.is_file() and vanilla.is_file() and (template / "libraries").is_dir():
        return template

    template.mkdir(parents=True, exist_ok=True)
    if vanilla_server_src and vanilla_server_src.is_file() and not vanilla.is_file():
        shutil.copyfile(vanilla_server_src, vanilla)

    installer = cache_dir / f"forge-{FORGE_189_VERSION}-installer.jar"
    if not installer.is_file():
        print(f"Downloading {FORGE_INSTALLER_URL} ...", flush=True)
        part = cache_dir / f"forge-{FORGE_189_VERSION}-installer.jar.part"
        subprocess.run(
            ["curl.exe" if os.name == "nt" else "curl", "-fsSL", "--retry", "3",
             "--max-time", "180", "-o", str(part), FORGE_INSTALLER_URL],
            check=True,
            timeout=240,
        )
        part.replace(installer)

    log_path = cache_dir / "install-server.log"
    with log_path.open("wb") as log:
        proc = subprocess.run(
            [str(java8), "-Djava.awt.headless=true", "-jar", str(installer), "--installServer"],
            cwd=template,
            stdout=log,
            stderr=subprocess.STDOUT,
            timeout=600,
        )
    if proc.returncode != 0 or not universal.is_file():
        tail = log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-40:]
        raise RuntimeError(f"Forge 1.8.9 --installServer failed (rc={proc.returncode}):\n" + "\n".join(tail))
    return template


def _normalize_line(raw: str, run_dir: Path) -> str:
    line = ANSI_RE.sub("", raw).strip()
    line = TIME_RE.sub("", line)
    line = line.replace(str(run_dir.resolve()), "<runtime>")
    return line


def _extract_diagnostics(text: str, run_dir: Path) -> Counter:
    counts: Counter = Counter()
    for raw in text.splitlines():
        norm = _normalize_line(raw, run_dir)
        if not norm:
            continue
        if OVERLOAD_RE.search(norm):
            continue
        if DIAG_LEVEL_RE.search(norm):
            counts[norm] += 1
    return counts


def _extract_loaded_mods(fml_log_text: str) -> dict[str, dict]:
    mods: dict[str, dict] = {}
    for line in fml_log_text.splitlines():
        m = MOD_STATE_RE.search(line)
        if m:
            state, modid, version, name = m.groups()
            mods[modid] = {"state": state, "version": version, "name": name}
            continue
        em = FML_SENT_EVENT_RE.search(line)
        if em:
            evt, modid = em.groups()
            row = mods.setdefault(modid, {"state": "AVAILABLE", "events": []})
            if evt not in row.setdefault("events", []):
                row["events"].append(evt)
    return mods


def _run_single_boot(run_dir: Path, java8: Path, boot_name: str, timeout_sec: int = 180) -> dict:
    port = _free_port()
    (run_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (run_dir / "server.properties").write_text(
        f"server-port={port}\n"
        "online-mode=false\n"
        "level-name=world\n"
        "level-seed=123456\n"
        "spawn-protection=0\n"
        "snooper-enabled=false\n"
        "max-players=4\n"
        "view-distance=4\n"
        "motd=ModPorter 1.8.9 Dedicated Verify\n",
        encoding="utf-8",
    )

    console_log = run_dir / f"{boot_name}-console.log"
    cmd = [
        str(java8),
        "-Xms256m",
        "-Xmx1024m",
        "-Djava.awt.headless=true",
        "-Dfile.encoding=UTF-8",
        "-Dforge.disableVersionCheck=true",
        "-Dlog4j2.formatMsgNoLookups=true",
        "-jar",
        UNIVERSAL_JAR_NAME,
        "nogui",
    ]
    env = dict(os.environ, JAVA_HOME=str(java8.parent.parent))
    env.pop("JAVA_TOOL_OPTIONS", None)

    done_event = threading.Event()
    crash_event = threading.Event()
    lines: list[str] = []

    proc = subprocess.Popen(
        cmd,
        cwd=run_dir,
        env=env,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
    )

    def reader_thread():
        assert proc.stdout is not None
        with console_log.open("w", encoding="utf-8", newline="\n") as out:
            for line in proc.stdout:
                out.write(line)
                out.flush()
                lines.append(line)
                if "Done (" in line and "For help, type" in line:
                    done_event.set()
                if "This crash report has been saved to:" in line or "Fatal errors were detected" in line:
                    crash_event.set()

    t = threading.Thread(target=reader_thread, daemon=True)
    t.start()

    start = time.monotonic()
    reached_done = False
    while time.monotonic() - start < timeout_sec:
        if done_event.is_set():
            reached_done = True
            break
        if crash_event.is_set() or proc.poll() is not None:
            break
        time.sleep(0.25)

    if reached_done and proc.poll() is None:
        try:
            assert proc.stdin is not None
            proc.stdin.write("save-all\n")
            proc.stdin.flush()
            time.sleep(2.5)
            proc.stdin.write("stop\n")
            proc.stdin.flush()
        except Exception:
            pass

    try:
        rc = proc.wait(timeout=60)
    except subprocess.TimeoutExpired:
        proc.kill()
        rc = proc.wait(timeout=15)
    t.join(timeout=10)

    latest_log = run_dir / "logs/latest.log"
    fml_log = run_dir / "logs/fml-server-latest.log"
    saved_latest = run_dir / f"{boot_name}-latest.log"
    saved_fml = run_dir / f"{boot_name}-fml.log"
    if latest_log.is_file():
        shutil.copyfile(latest_log, saved_latest)
    if fml_log.is_file():
        shutil.copyfile(fml_log, saved_fml)

    console_text = console_log.read_text(encoding="utf-8", errors="replace") if console_log.is_file() else ""
    latest_text = saved_latest.read_text(encoding="utf-8", errors="replace") if saved_latest.is_file() else ""
    fml_text = saved_fml.read_text(encoding="utf-8", errors="replace") if saved_fml.is_file() else ""

    level_dat = run_dir / "world/level.dat"
    has_crash = bool(FATAL_CRASH_RE.search(console_text) or FATAL_CRASH_RE.search(latest_text))
    loaded_mods = _extract_loaded_mods(fml_text)

    return {
        "boot": boot_name,
        "reachedDone": reached_done,
        "exitCode": rc,
        "worldSaved": level_dat.is_file() and level_dat.stat().st_size > 0,
        "hasCrash": has_crash,
        "consoleLogSha256": _sha256(console_log) if console_log.is_file() else None,
        "latestLogSha256": _sha256(saved_latest) if saved_latest.is_file() else None,
        "consoleDiagnostics": dict(_extract_diagnostics(console_text, run_dir)),
        "latestDiagnostics": dict(_extract_diagnostics(latest_text, run_dir)),
        "loadedMods": loaded_mods,
        "fmlLoadedCount": int(m.group(1)) if (m := FML_LOADED_COUNT_RE.search(console_text)) else 0,
        "erroredMods": [k for k, v in loaded_mods.items() if "E" in v["state"] and v["state"] != "AVAILABLE"],
    }


def _stage_runtime_dir(template: Path, run_dir: Path, mod_jars: list[Path]) -> None:
    if run_dir.exists():
        shutil.rmtree(run_dir)
    run_dir.mkdir(parents=True)
    for name in (UNIVERSAL_JAR_NAME, VANILLA_SERVER_NAME):
        shutil.copyfile(template / name, run_dir / name)
    os.symlink(template / "libraries", run_dir / "libraries")
    mods_dir = run_dir / "mods"
    mods_dir.mkdir()
    for jar in mod_jars:
        shutil.copyfile(jar, mods_dir / jar.name)


def ensure_vanilla_control(cache_dir: Path, template: Path, java8: Path) -> dict:
    control_file = cache_dir / "vanilla-1.8.9-control.json"
    if control_file.is_file():
        return json.loads(control_file.read_bytes())
    run_dir = cache_dir / "vanilla-control-run"
    _stage_runtime_dir(template, run_dir, [])
    boot1 = _run_single_boot(run_dir, java8, "boot1")
    boot2 = _run_single_boot(run_dir, java8, "boot2")
    if not (boot1["reachedDone"] and boot1["exitCode"] == 0 and boot1["worldSaved"]
            and boot2["reachedDone"] and boot2["exitCode"] == 0):
        raise RuntimeError(f"Clean vanilla Forge 1.8.9 control failed: boot1={boot1} boot2={boot2}")
    data = {
        "schema": "modporter.forge189-vanilla-control.v1",
        "forgeVersion": FORGE_189_VERSION,
        "boot1": boot1,
        "boot2": boot2,
    }
    control_file.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    return data


def audit_against_vanilla(boot: dict, vanilla_boot: dict) -> list[str]:
    findings: list[str] = []
    if not boot["reachedDone"]:
        findings.append(f"{boot['boot']}: server did not reach Done state")
    if boot["exitCode"] != 0:
        findings.append(f"{boot['boot']}: non-zero exit code {boot['exitCode']}")
    if not boot["worldSaved"]:
        findings.append(f"{boot['boot']}: world/level.dat missing or empty")
    if boot["hasCrash"]:
        findings.append(f"{boot['boot']}: fatal/crash marker detected in logs")
    if boot["erroredMods"]:
        findings.append(f"{boot['boot']}: errored FML mods {boot['erroredMods']}")
    if not boot.get("consoleLogSha256"):
        findings.append(f"{boot['boot']}: missing console log stream (consoleLogSha256 is absent)")
    if not boot.get("latestLogSha256"):
        findings.append(f"{boot['boot']}: missing latest game log stream (latestLogSha256 is absent)")
    if not vanilla_boot.get("consoleLogSha256"):
        findings.append(f"{boot['boot']}: vanilla baseline missing consoleLogSha256")
    if not vanilla_boot.get("latestLogSha256"):
        findings.append(f"{boot['boot']}: vanilla baseline missing latestLogSha256")
    for role in ("consoleDiagnostics", "latestDiagnostics"):
        actual = Counter(boot[role])
        base = Counter(vanilla_boot[role])
        extra = actual - base
        for line, count in sorted(extra.items()):
            findings.append(f"{boot['boot']}/{role} (x{count}): {line}")
    return findings


def audit_log_stream_integrity(boot1: dict, boot2: dict) -> list[str]:
    """Reject missing, duplicated, stale, or cross-swapped console/latest log streams across Boot #1 and Boot #2."""
    findings: list[str] = []
    b1c = boot1.get("consoleLogSha256")
    b1l = boot1.get("latestLogSha256")
    b2c = boot2.get("consoleLogSha256")
    b2l = boot2.get("latestLogSha256")
    if not b1c:
        findings.append("boot1: missing console log stream (consoleLogSha256 is absent)")
    if not b1l:
        findings.append("boot1: missing latest game log stream (latestLogSha256 is absent)")
    if not b2c:
        findings.append("boot2: missing console log stream (consoleLogSha256 is absent)")
    if not b2l:
        findings.append("boot2: missing latest game log stream (latestLogSha256 is absent)")
    if b1c and b1l and b1c == b1l:
        findings.append("boot1: console and latest log digests are identical (cross-swap or duplicated stream)")
    if b2c and b2l and b2c == b2l:
        findings.append("boot2: console and latest log digests are identical (cross-swap or duplicated stream)")
    if b1c and b2c and b1c == b2c:
        findings.append("boot2: console log digest matches boot1 (stale or cross-swapped log)")
    if b1l and b2l and b1l == b2l:
        findings.append("boot2: latest.log digest matches boot1 (stale log)")
    if (b1c and b2l and b1c == b2l) or (b1l and b2c and b1l == b2c):
        findings.append("boot1/boot2: console and latest log digests cross-swapped across boots")
    return findings


def compiled_identities(jar_metadata: list[dict], client_side_only: bool) -> tuple[dict[str, bool], list[str]]:
    """Bind the check to every compiled @Mod, even when --expected-modid was omitted."""
    identities: dict[str, bool] = {}
    findings: list[str] = []
    for jar in jar_metadata:
        for entry in jar["compiledMods"]:
            mid = entry.get("modid")
            if not isinstance(mid, str) or not VALID_MODID_RE.fullmatch(mid):
                findings.append(f"jar-metadata: invalid compiled modid {mid!r}")
                continue
            key = mid.lower()
            if key in {"forge", "fml", "mcp"} or key in identities:
                findings.append(f"jar-metadata: duplicate or built-in compiled modid '{mid}'")
                continue
            identities[key] = entry.get("clientSideOnly") is True
    if not identities:
        findings.append("jar-metadata: no candidate mod identity to verify")
    elif client_side_only != all(identities.values()):
        findings.append("jar-metadata: --client-side-only mode does not match the compiled mod set")
    return identities, findings


def audit_boot_identities(boot: dict, identities: dict[str, bool], console: str) -> list[str]:
    findings: list[str] = []
    loaded = {k.lower(): v for k, v in boot["loadedMods"].items()}
    for mid, client_only in identities.items():
        row = loaded.get(mid)
        if client_only:
            marker = f"disabling mod {mid} it is client side only."
            if marker not in console.lower() or row is not None:
                findings.append(f"{boot['boot']}: client-only mod '{mid}' was not unambiguously disabled")
            continue
        # A single post-init event also creates a row in _extract_loaded_mods.
        # It does not prove the candidate was available when the server started.
        lifecycle = ("FMLPostInitializationEvent", "FMLServerStartedEvent", "FMLServerStoppedEvent")
        if not row or "A" not in row["state"] or tuple(row.get("events", ())) != lifecycle:
            findings.append(f"{boot['boot']}: expected modid '{mid}' missing full FML server lifecycle")
    return findings


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server-cache", type=Path, required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--mod-jar", type=Path, action="append", default=[])
    parser.add_argument("--expected-modid", default=None)
    parser.add_argument("--client-side-only", action="store_true",
                        help="Expect FML to log 'Disabling mod <id> it is client side only.' on Dedicated Server")
    parser.add_argument("--vanilla-server-jar", type=Path, default=None)
    parser.add_argument("--java-8", type=Path, default=None)
    args = parser.parse_args()

    java8 = _resolve_java8(args.java_8)
    cache_dir = args.server_cache.resolve()
    cache_dir.mkdir(parents=True, exist_ok=True)
    template = ensure_server_template(cache_dir, java8, args.vanilla_server_jar)
    vanilla = ensure_vanilla_control(cache_dir, template, java8)

    mod_jars = [p.resolve(strict=True) for p in args.mod_jar]
    work = args.work.resolve()
    _stage_runtime_dir(template, work, mod_jars)

    jar_meta_findings: list[str] = []
    jar_metadata: list[dict[str, object]] = []
    for p in mod_jars:
        meta, mf = audit_mod_jar_metadata(p, args.expected_modid, args.client_side_only)
        jar_metadata.append({"jar": p.name, **meta})
        jar_meta_findings.extend(mf)
    identities, identity_findings = compiled_identities(jar_metadata, args.client_side_only)
    jar_meta_findings.extend(identity_findings)

    boot1 = _run_single_boot(work, java8, "boot1")
    boot2 = _run_single_boot(work, java8, "boot2")

    findings = (
        jar_meta_findings
        + audit_against_vanilla(boot1, vanilla["boot1"])
        + audit_against_vanilla(boot2, vanilla["boot2"])
        + audit_log_stream_integrity(boot1, boot2)
    )

    non_builtin = {
        k: v for k, v in boot1["loadedMods"].items()
        if k not in {"mcp", "FML", "Forge"}
    }
    for boot in (boot1, boot2):
        log = work / f"{boot['boot']}-console.log"
        console = log.read_text(encoding="utf-8", errors="replace") if log.is_file() else ""
        findings.extend(audit_boot_identities(boot, identities, console))

    passed = len(findings) == 0
    control_file = cache_dir / "vanilla-1.8.9-control.json"
    verification_scope = (
        "client-side-only-server-compatible" if args.client_side_only else "server-loaded"
    )
    receipt = {
        "schema": "modporter.forge189-server-verify.v1",
        "policy": "verified-upstream-and-vanilla.v2",
        "verificationTier": "Linux Candidate Verified (pending final Windows Client Strict)",
        "verificationScope": verification_scope,
        "clientRuntimeVerified": False,
        "forgeVersion": FORGE_189_VERSION,
        "passed": passed,
        "vanillaControlSha256": _sha256(control_file) if control_file.is_file() else None,
        "modJars": [
            {
                "name": p.name,
                "sha256": _sha256(p),
                "runtimePayloadSha256": runtime_payload(p),
            }
            for p in mod_jars
        ],
        "jarMetadata": jar_metadata,
        "expectedModId": args.expected_modid,
        "compiledClientOnlyByModId": identities,
        "loadedNonBuiltinMods": non_builtin,
        "blockingFindingCount": len(findings),
        "blockingFindings": findings,
        "boot1": boot1,
        "boot2": boot2,
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({
        "passed": passed,
        "loadedMods": list(non_builtin.keys()),
        "blockingFindingCount": len(findings),
        "findingsSample": findings[:5],
    }), flush=True)
    if not passed:
        sys.exit(1)


if __name__ == "__main__":
    main()
