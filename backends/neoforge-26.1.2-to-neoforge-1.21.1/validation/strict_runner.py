"""Isolated silent NeoForge 1.21.1 full Strict validation runner for Hop 1 backport artifacts.

Stages the repository's own 1.21.1 client-world harness (`ModPorterClientWorldHarness`,
`ModPorterDimensionGate`, `ModPorterContentGate`, `LegacyMuseumGate`) into a disposable
copy of the converted project so the production JAR remains unmodified, runs:
  1. JDK 21 Gradle `build` (preserving production JAR + SHA-256 + runtimePayloadSha256)
  2. Dedicated server boot #1 (world create/save + RCON clean stop) & boot #2 (reload + stop)
  3. Silent hidden-desktop client entering `client-world.zip` save, running full live
     registry placement/spawn/6-input interaction checks, dimension visits, and creative
     tab browsing until `minecraft.stop()` exits cleanly
  4. Fail-closed verification via the repository's `scripts/verify_dimension_gate.py`
"""

from __future__ import annotations

import argparse
import base64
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
import zipfile

REPO_ROOT = Path(__file__).resolve().parents[3]
if str(REPO_ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(REPO_ROOT / "scripts"))
from strict_artifacts import runtime_payload

HIDDEN_DESKTOP = (
    REPO_ROOT
    / "backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/scripts/hidden_desktop.ps1"
)
CLIENT_WORLD_ZIP = (
    REPO_ROOT
    / "backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/fixtures/client-world.zip"
)
DIMENSION_POLICY = REPO_ROOT / "src/main/resources/routes/strict-dimensions.json"
DIMENSION_GATE_JAVA = REPO_ROOT / "src/test/resources/benchmark-process/ModPorterDimensionGate.java"
CONTENT_GATE_JAVA = REPO_ROOT / "src/test/resources/benchmark-process/ModPorterContentGate.java"
MUSEUM_GATE_TEMPLATE = REPO_ROOT / "src/test/resources/benchmark-process/LegacyMuseumGate.java.template"
REAL_MOD_BENCHMARK_KT = REPO_ROOT / "src/test/kotlin/com/modporter/integration/RealModBenchmarkTest.kt"
LEGACY_DIMENSION_VISITS_KT = REPO_ROOT / "src/test/kotlin/com/modporter/integration/LegacyDimensionVisits.kt"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def find_jdk(major: int) -> Path:
    candidates = [
        os.environ.get(f"MODPORTER_JAVA_{major}_HOME", ""),
        os.environ.get(f"JAVA_HOME_{major}_X64", ""),
        os.environ.get("JAVA_HOME", ""),
        rf"C:\Program Files\Java\jdk-{major}",
    ]
    for raw in candidates:
        if not raw:
            continue
        p = Path(raw)
        rel = p / "release"
        if not rel.is_file():
            continue
        for line in rel.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.startswith("JAVA_VERSION="):
                ver = line.split("=", 1)[1].strip('"')
                if ver == str(major) or ver.startswith(f"{major}."):
                    return p.resolve()
    raise FileNotFoundError(f"Could not locate JDK {major}")


def base_env(jdk_home: Path, gradle_home: Path | None) -> dict[str, str]:
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    locale_opts = (
        "-Duser.language=en -Duser.country=US "
        "-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
    )
    existing_opts = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if existing_opts:
        missing = [tok for tok in locale_opts.split() if tok not in existing_opts]
        env["JAVA_TOOL_OPTIONS"] = " ".join([existing_opts, *missing]) if missing else existing_opts
    else:
        env["JAVA_TOOL_OPTIONS"] = locale_opts
    if gradle_home is not None:
        env["GRADLE_USER_HOME"] = str(gradle_home)
    return env


def gradle_cmd(project_dir: Path, jdk_home: Path, args: list[str]) -> list[str]:
    java_exe = jdk_home / "bin" / ("java.exe" if os.name == "nt" else "java")
    wrapper_jar = project_dir / "gradle/wrapper/gradle-wrapper.jar"
    return [
        str(java_exe),
        "-Xmx2g",
        "-cp",
        str(wrapper_jar),
        "org.gradle.wrapper.GradleWrapperMain",
        *args,
    ]


def find_prod_jars(project_dir: Path) -> list[Path]:
    libs = project_dir / "build/libs"
    if not libs.is_dir():
        return []
    return [
        p
        for p in sorted(libs.glob("*.jar"))
        if p.is_file()
        and not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-slim.jar"))
    ]


def detect_mod_id(project_dir: Path, explicit: str | None) -> str:
    if explicit and explicit.strip():
        return explicit.strip()
    props = project_dir / "gradle.properties"
    if props.is_file():
        for line in props.read_text(encoding="utf-8", errors="ignore").splitlines():
            m = re.match(r"^\s*mod_id\s*=\s*([a-z0-9_.-]+)\s*$", line)
            if m:
                return m.group(1)
    for rel in (
        "src/main/resources/META-INF/neoforge.mods.toml",
        "src/main/templates/META-INF/neoforge.mods.toml",
    ):
        toml = project_dir / rel
        if toml.is_file():
            m = re.search(r'(?m)^\s*modId\s*=\s*["\']([a-z0-9_.-]+)["\']', toml.read_text(encoding="utf-8", errors="ignore"))
            if m:
                return m.group(1)
    return re.sub(r"[^a-z0-9_]", "_", project_dir.name.lower()).strip("_") or "mod"


def sanitize_pkg(mod_id: str) -> str:
    seg = re.sub(r"[^a-z0-9_]", "_", mod_id.lower()).strip("_") or "mod"
    return f"m{seg}" if seg[0].isdigit() else seg


def extract_kotlin_raw_triple(text: str, marker: str, pkg_value: str | None = None) -> str:
    idx = text.index(marker)
    open_q = text.index('"""', idx) + 3
    close_q = text.index('"""', open_q)
    raw = text[open_q:close_q]
    if pkg_value is not None:
        raw = raw.replace("$harnessPackage", pkg_value)
    lines = raw.splitlines()
    while lines and not lines[0].strip():
        lines.pop(0)
    while lines and not lines[-1].strip():
        lines.pop()
    indents = [len(ln) - len(ln.lstrip(" \t")) for ln in lines if ln.strip()]
    strip_n = min(indents) if indents else 0
    return "\n".join(ln[strip_n:] if len(ln) >= strip_n else ln for ln in lines) + "\n"


def build_client_world_harness(harness_pkg: str) -> str:
    bench_kt = REAL_MOD_BENCHMARK_KT.read_text(encoding="utf-8")
    visits_kt = LEGACY_DIMENSION_VISITS_KT.read_text(encoding="utf-8")
    harness = extract_kotlin_raw_triple(
        bench_kt, "private fun clientWorldHarnessSource(harnessPackage: String): String =", harness_pkg
    )
    adapter = extract_kotlin_raw_triple(visits_kt, "private val adapter =")
    gate_sources = [DIMENSION_GATE_JAVA.read_text(encoding="utf-8"), CONTENT_GATE_JAVA.read_text(encoding="utf-8")]
    imports = []
    seen = set()
    for src in gate_sources:
        for line in src.splitlines():
            if line.startswith("import ") and line not in harness and line not in seen:
                seen.add(line)
                imports.append(line)
    pkg_end = harness.index(";") + 1
    gates_body = "\n".join(src[src.index("abstract class ModPorter") :] for src in gate_sources)
    museum = MUSEUM_GATE_TEMPLATE.read_text(encoding="utf-8")
    return (
        harness[:pkg_end]
        + "\n"
        + "\n".join(imports)
        + harness[pkg_end:]
        + "\n"
        + gates_body
        + "\n"
        + adapter
        + "\n"
        + museum
    )


def stage_client_world_project(src_project: Path, dst_project: Path, mod_id: str, client_run_dir: Path, world_name: str) -> Path:
    if dst_project.exists():
        shutil.rmtree(dst_project)
    ignore = shutil.ignore_patterns("run", "run-client", ".git", "build", ".gradle")
    shutil.copytree(src_project, dst_project, ignore=ignore)

    harness_pkg = f"com.modporter.generated.{sanitize_pkg(mod_id)}.benchmark"
    harness_dir = dst_project / "src/main/java" / Path(*harness_pkg.split("."))
    harness_dir.mkdir(parents=True, exist_ok=True)
    harness_file = harness_dir / "ModPorterClientWorldHarness.java"
    harness_file.write_text(build_client_world_harness(harness_pkg), encoding="utf-8")

    saves_dir = client_run_dir / "saves" / world_name
    if saves_dir.exists():
        shutil.rmtree(saves_dir)
    saves_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(CLIENT_WORLD_ZIP, "r") as zf:
        for info in zf.infolist():
            target = (saves_dir / info.filename).resolve()
            if not target.is_relative_to(saves_dir.resolve()):
                raise ValueError(f"Unsafe world zip entry: {info.filename}")
        zf.extractall(saves_dir)
    if not (saves_dir / "level.dat").is_file():
        raise FileNotFoundError(f"client-world.zip missing level.dat at {saves_dir}")
    return harness_file


def audit_log(
    log_text: str,
    mod_id: str | None,
    *,
    role: str = "server",
    is_game_log: bool = False,
    primary_jar: Path | None = None,
    phase: str | None = None,
    baseline_table: dict | None = None,
    verified_inherited_out: list[dict] | None = None,
) -> list[str]:
    val_dir = str(Path(__file__).resolve().parent)
    if val_dir not in sys.path:
        sys.path.insert(0, val_dir)
    import verify_strict_receipt
    errs, _ = verify_strict_receipt.audit_log_text(
        log_text,
        f"{role}-{'game' if is_game_log else 'console'}.log",
        role=role,
        is_game_log=is_game_log,
        mod_id=mod_id,
        primary_jar=primary_jar,
        phase=phase,
        baseline_table=baseline_table,
        verified_inherited_out=verified_inherited_out,
    )
    return errs


def send_rcon_stop(port: int, password: str) -> bool:
    try:
        def send_pkt(sock: socket.socket, req_id: int, pkt_type: int, payload: str) -> None:
            body = struct.pack("<ii", req_id, pkt_type) + payload.encode("utf-8") + b"\x00\x00"
            sock.sendall(struct.pack("<i", len(body)) + body)

        def recv_pkt(sock: socket.socket) -> tuple[int, int, str]:
            hdr = sock.recv(4)
            if len(hdr) < 4:
                return -1, -1, ""
            length = struct.unpack("<i", hdr)[0]
            data = b""
            while len(data) < length:
                chunk = sock.recv(length - len(data))
                if not chunk:
                    break
                data += chunk
            req_id, pkt_type = struct.unpack("<ii", data[:8])
            return req_id, pkt_type, data[8:-2].decode("utf-8", "replace")

        with socket.create_connection(("127.0.0.1", port), timeout=5.0) as sock:
            sock.settimeout(5.0)
            send_pkt(sock, 1, 3, password)
            rid, _, _ = recv_pkt(sock)
            if rid != 1:
                return False
            send_pkt(sock, 2, 2, "stop")
            recv_pkt(sock)
            return True
    except OSError:
        return False


def run_server_boot(
    project_dir: Path,
    run_dir: Path,
    log_path: Path,
    game_log_copy: Path,
    jdk_home: Path,
    gradle_home: Path,
    port: int,
    mod_id: str | None,
    primary_jar: Path | None = None,
    timeout_s: int = 300,
    offline: bool = False,
    phase: str = "serverBoot1",
    baseline_table: dict | None = None,
) -> dict:
    run_dir.mkdir(parents=True, exist_ok=True)
    (run_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    rcon_port = free_port()
    while rcon_port == port:
        rcon_port = free_port()
    rcon_pw = f"modporter_{os.getpid()}_{rcon_port}"
    props = (
        f"server-port={port}\n"
        "server-ip=127.0.0.1\n"
        "online-mode=false\n"
        "enable-command-block=true\n"
        "spawn-protection=0\n"
        "level-name=strict_world\n"
        "view-distance=4\n"
        "simulation-distance=4\n"
        "max-tick-time=120000\n"
        "enable-rcon=true\n"
        f"rcon.port={rcon_port}\n"
        f"rcon.password={rcon_pw}\n"
        "broadcast-rcon-to-ops=false\n"
    )
    (run_dir / "server.properties").write_text(props, encoding="utf-8")
    init_script = run_dir.parent / "_strict_server_init.gradle"
    init_script.write_text(
        f"""
allprojects {{ p ->
    p.plugins.withId('net.neoforged.moddev') {{
        p.afterEvaluate {{
            p.extensions.configure('neoForge') {{ nf ->
                nf.runs.matching {{ it.name == 'server' }}.configureEach {{ r ->
                    r.gameDirectory.set(new File({json.dumps(str(run_dir))}))
                }}
            }}
        }}
    }}
}}
""".lstrip(),
        encoding="utf-8",
    )
    args = [
        "runServer",
        "--no-daemon",
        "--console=plain",
        "--max-workers=3",
        "-I",
        str(init_script),
        f"-Dorg.gradle.java.home={jdk_home}",
    ]
    if offline:
        args.append("--offline")

    started = time.monotonic()
    lines: list[str] = []
    done_event = threading.Event()
    log_path.parent.mkdir(parents=True, exist_ok=True)
    proc = subprocess.Popen(
        gradle_cmd(project_dir, jdk_home, args),
        cwd=str(project_dir),
        env=base_env(jdk_home, gradle_home),
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
    )

    def reader() -> None:
        assert proc.stdout is not None
        with log_path.open("w", encoding="utf-8") as lf:
            for line in proc.stdout:
                lf.write(line)
                lf.flush()
                lines.append(line)
                if "Done (" in line and "For help, type" in line:
                    done_event.set()

    t = threading.Thread(target=reader, daemon=True)
    t.start()

    deadline = time.monotonic() + timeout_s
    reached_done = False
    while time.monotonic() < deadline:
        if done_event.wait(timeout=0.5):
            reached_done = True
            break
        if proc.poll() is not None:
            break
    if reached_done:
        time.sleep(2.0)
        if not send_rcon_stop(rcon_port, rcon_pw) and proc.stdin is not None:
            try:
                proc.stdin.write("stop\n")
                proc.stdin.flush()
            except OSError:
                pass
    try:
        exit_code = proc.wait(timeout=90)
    except subprocess.TimeoutExpired:
        proc.kill()
        exit_code = -9
    t.join(timeout=10)

    latest_src = run_dir / "logs" / "latest.log"
    if latest_src.is_file():
        game_log_copy.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(latest_src, game_log_copy)

    text = "".join(lines)
    verified_inherited: list[dict] = []
    issues = audit_log(
        text,
        mod_id,
        role="server",
        is_game_log=False,
        primary_jar=primary_jar,
        phase=phase,
        baseline_table=baseline_table,
        verified_inherited_out=verified_inherited,
    )
    if game_log_copy.is_file():
        issues.extend(
            audit_log(
                game_log_copy.read_text(encoding="utf-8-sig", errors="replace"),
                mod_id,
                role="server",
                is_game_log=True,
                primary_jar=primary_jar,
                phase=phase,
                baseline_table=baseline_table,
                verified_inherited_out=verified_inherited,
            )
        )
    else:
        issues.append(f"Missing server game log: {latest_src}")
    if baseline_table:
        val_dir = str(Path(__file__).resolve().parent)
        if val_dir not in sys.path:
            sys.path.insert(0, val_dir)
        import verify_strict_receipt
        verify_strict_receipt._check_phase_parity(phase, verified_inherited, issues)
    level_dat = run_dir / "strict_world" / "level.dat"
    return {
        "passed": bool(reached_done and exit_code == 0 and level_dat.is_file() and game_log_copy.is_file() and not issues),
        "reachedDone": reached_done,
        "exitCode": exit_code,
        "worldSaved": level_dat.is_file(),
        "port": port,
        "durationSec": round(time.monotonic() - started, 2),
        "log": str(log_path),
        "logSha256": sha256(log_path) if log_path.is_file() else None,
        "gameLog": str(game_log_copy) if game_log_copy.is_file() else None,
        "gameLogSha256": sha256(game_log_copy) if game_log_copy.is_file() else None,
        "issues": issues[:20],
        "verifiedInherited": verified_inherited,
    }


def run_client_world(
    staged_project: Path,
    run_dir: Path,
    console_log: Path,
    game_log_copy: Path,
    jdk_home: Path,
    gradle_home: Path,
    mod_id: str,
    world_name: str,
    production_jar: Path,
    dimension_receipt_out: Path,
    timeout_s: int = 420,
    offline: bool = False,
    source_input: Path | None = None,
    baseline_table: dict | None = None,
) -> dict:
    run_dir.mkdir(parents=True, exist_ok=True)
    (run_dir / "options.txt").write_text(
        "version:3955\n"
        "soundCategory_master:0.0\n"
        "soundCategory_music:0.0\n"
        "soundCategory_record:0.0\n"
        "soundCategory_weather:0.0\n"
        "soundCategory_block:0.0\n"
        "soundCategory_hostile:0.0\n"
        "soundCategory_neutral:0.0\n"
        "soundCategory_player:0.0\n"
        "soundCategory_ambient:0.0\n"
        "soundCategory_voice:0.0\n"
        "pauseOnLostFocus:false\n"
        "renderDistance:4\n"
        "simulationDistance:5\n"
        "fullscreen:false\n"
        "onboardAccessibility:false\n"
        "tutorialStep:none\n"
        "narrator:0\n"
        "maxFps:30\n",
        encoding="utf-8",
    )
    if not HIDDEN_DESKTOP.is_file():
        return {"passed": False, "error": f"Missing hidden desktop helper: {HIDDEN_DESKTOP}"}

    policy_b64 = base64.b64encode(DIMENSION_POLICY.read_bytes()).decode("ascii")
    java_exe = jdk_home / "bin" / ("java.exe" if os.name == "nt" else "java")
    wrapper_jar = staged_project / "gradle/wrapper/gradle-wrapper.jar"
    init_script = run_dir.parent / "_strict_client_world_init.gradle"
    init_script.write_text(
        f"""
allprojects {{ p ->
    p.plugins.withId('net.neoforged.moddev') {{
        p.afterEvaluate {{
            p.extensions.configure('neoForge') {{ nf ->
                nf.runs.matching {{ it.name == 'client' }}.configureEach {{ r ->
                    r.gameDirectory.set(new File({json.dumps(str(run_dir))}))
                    r.systemProperty('modporter.benchmark.clientWorld', {json.dumps(world_name)})
                    r.systemProperty('modporter.dimensionPolicy', {json.dumps(policy_b64)})
                    r.systemProperty('modporter.benchmark.modId', {json.dumps(mod_id)})
                    r.systemProperty('modporter.benchmark.clientBrowse.completed', 'false')
                    r.jvmArguments.addAll(['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8'])
                }}
            }}
        }}
    }}
}}
""".lstrip(),
        encoding="utf-8",
    )
    g_args = [
        "-Xmx2g",
        "-cp",
        str(wrapper_jar),
        "org.gradle.wrapper.GradleWrapperMain",
        "runClient",
        "--no-daemon",
        "--console=plain",
        "--max-workers=3",
        "-I",
        str(init_script),
        f"-Dorg.gradle.java.home={jdk_home}",
    ]
    if offline:
        g_args.append("--offline")

    def ps_quote(s: str) -> str:
        return "'" + s.replace("'", "''") + "'"

    arg_array = "@(" + ",".join(ps_quote(a) for a in g_args) + ")"
    desktop_name = f"modporter-hop1-{os.getpid()}-{int(time.time())}"
    ps_script = (
        f"& {ps_quote(str(HIDDEN_DESKTOP))} "
        f"-DesktopName {ps_quote(desktop_name)} "
        f"-Executable {ps_quote(str(java_exe))} "
        f"-ArgumentList {arg_array}"
    )
    ps_cmd = ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", ps_script]
    started = time.monotonic()
    console_log.parent.mkdir(parents=True, exist_ok=True)
    timed_out = False
    with console_log.open("w", encoding="utf-8") as cf:
        proc = subprocess.Popen(
            ps_cmd,
            cwd=str(staged_project),
            env=base_env(jdk_home, gradle_home),
            stdout=cf,
            stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
        )
        try:
            exit_code = proc.wait(timeout=timeout_s)
        except subprocess.TimeoutExpired:
            timed_out = True
            if os.name == "nt":
                subprocess.run(
                    ["taskkill", "/F", "/T", "/PID", str(proc.pid)],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
            else:
                proc.kill()
            exit_code = proc.wait(timeout=30)

    latest_src = run_dir / "logs" / "latest.log"
    if latest_src.is_file():
        shutil.copy2(latest_src, game_log_copy)

    console_text = console_log.read_text(encoding="utf-8", errors="replace") if console_log.is_file() else ""
    verified_inherited: list[dict] = []
    issues = audit_log(
        console_text,
        mod_id,
        role="client",
        is_game_log=False,
        primary_jar=production_jar,
        phase="clientWorld",
        baseline_table=baseline_table,
        verified_inherited_out=verified_inherited,
    )
    if game_log_copy.is_file():
        issues.extend(
            audit_log(
                game_log_copy.read_text(encoding="utf-8-sig", errors="replace"),
                mod_id,
                role="client",
                is_game_log=True,
                primary_jar=production_jar,
                phase="clientWorld",
                baseline_table=baseline_table,
                verified_inherited_out=verified_inherited,
            )
        )
    else:
        issues.append(f"Missing client game log: {latest_src}")
    if baseline_table:
        val_dir = str(Path(__file__).resolve().parent)
        if val_dir not in sys.path:
            sys.path.insert(0, val_dir)
        import verify_strict_receipt
        verify_strict_receipt._check_phase_parity("clientWorld", verified_inherited, issues)
    creative_passed = "[ModPorterBenchmark] Creative tab browse complete" in console_text

    dim_verify_ok = False
    dim_verify_err = ""
    if latest_src.is_file() and game_log_copy.is_file() and not timed_out and exit_code == 0:
        if dimension_receipt_out.exists():
            dimension_receipt_out.unlink()
        v_cmd = [
            sys.executable,
            "-B",
            str(REPO_ROOT / "scripts/verify_dimension_gate.py"),
            "--log",
            str(console_log),
            "--log",
            str(game_log_copy),
            *(["--input", str(source_input.resolve(strict=True))] if source_input is not None else []),
            "--input",
            str(production_jar),
            "--namespace",
            mod_id,
            "--output",
            str(dimension_receipt_out),
        ]
        v_proc = subprocess.run(v_cmd, capture_output=True, text=True)
        dim_verify_ok = v_proc.returncode == 0
        if not dim_verify_ok:
            dim_verify_err = (v_proc.stderr or v_proc.stdout).strip()[:800]

    dim_summary = None
    if dimension_receipt_out.is_file():
        dim_data = json.loads(dimension_receipt_out.read_text(encoding="utf-8"))
        inv = dim_data.get("worldContent", {}).get("inventory", {})
        dim_summary = {
            "path": str(dimension_receipt_out),
            "sha256": sha256(dimension_receipt_out),
            "dimensions": dim_data.get("runtime", {}).get("dimensions", []),
            "blocks": len(inv.get("BLOCK", [])),
            "items": len(inv.get("ITEM", [])),
            "mobs": len(inv.get("MOB", [])),
            "observations": len(dim_data.get("worldContent", {}).get("observations", {})),
        }

    return {
        "passed": bool(not timed_out and exit_code == 0 and creative_passed and dim_verify_ok and not issues),
        "timedOut": timed_out,
        "exitCode": exit_code,
        "durationSec": round(time.monotonic() - started, 2),
        "creativeBrowsePassed": creative_passed,
        "dimensionVerifierPassed": dim_verify_ok,
        "dimensionVerifierError": dim_verify_err or None,
        "dimensionReceipt": dim_summary,
        "consoleLog": str(console_log),
        "consoleLogSha256": sha256(console_log) if console_log.is_file() else None,
        "gameLog": str(game_log_copy) if game_log_copy.is_file() else None,
        "gameLogSha256": sha256(game_log_copy) if game_log_copy.is_file() else None,
        "issues": issues[:20],
        "verifiedInherited": verified_inherited,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--mod-id", default=None)
    parser.add_argument("--producer-jar", type=Path, default=None)
    parser.add_argument("--source-input", type=Path, default=None)
    parser.add_argument("--dependency", action="append", default=[], help="Ordered runtime dependency as modId=jarPath")
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, default=Path(r"D:\.gradle"))
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--skip-client", action="store_true")
    parser.add_argument("--server-timeout", type=int, default=300)
    parser.add_argument("--client-timeout", type=int, default=420)
    parser.add_argument("--baseline-proof", type=Path, default=None)
    parser.add_argument("--keep-staged", action="store_true")
    args = parser.parse_args(argv)
    if not args.skip_client:
        for label, evidence in (("--producer-jar", args.producer_jar), ("--baseline-proof", args.baseline_proof)):
            if evidence is None or not evidence.is_file():
                parser.error(f"Full Strict requires a file for {label}")

    project = args.project.resolve(strict=True)
    mod_id = detect_mod_id(project, args.mod_id)
    jdk21 = find_jdk(21)
    out_root = args.result.resolve().parent
    logs_dir = out_root / "logs"
    artifacts_dir = out_root / "artifacts"
    logs_dir.mkdir(parents=True, exist_ok=True)
    artifacts_dir.mkdir(parents=True, exist_ok=True)

    # 1. Native Gradle build of the unmodified converted project
    build_log = logs_dir / "build.log"
    b_args = ["build", "--no-daemon", "--console=plain", "--max-workers=3", f"-Dorg.gradle.java.home={jdk21}"]
    if args.offline:
        b_args.append("--offline")
    started = time.monotonic()
    with build_log.open("w", encoding="utf-8") as lf:
        b_proc = subprocess.run(
            gradle_cmd(project, jdk21, b_args),
            cwd=str(project),
            env=base_env(jdk21, args.gradle_home),
            stdout=lf,
            stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
        )
    jars = find_prod_jars(project)
    build_ok = b_proc.returncode == 0 and bool(jars) and all(zipfile.is_zipfile(j) for j in jars)
    preserved_jars = []
    for j in jars:
        dst = artifacts_dir / j.name
        shutil.copy2(j, dst)
        preserved_jars.append(
            {
                "name": j.name,
                "path": str(dst),
                "sha256": sha256(dst),
                "runtimePayloadSha256": runtime_payload(dst),
                "bytes": dst.stat().st_size,
            }
        )
    ordered_deps = []
    for raw_dep in args.dependency:
        if "=" not in raw_dep:
            raise ValueError(f"Expected --dependency modId=jarPath, got: {raw_dep!r}")
        dep_id, dep_raw = raw_dep.split("=", 1)
        dep_path = Path(dep_raw).resolve(strict=True)
        ordered_deps.append(
            {
                "modId": dep_id.strip(),
                "path": str(dep_path),
                "sha256": sha256(dep_path),
                "runtimePayloadSha256": runtime_payload(dep_path),
            }
        )

    receipt: dict = {
        "schema": "modporter.hop1-strict.v2",
        "project": str(project),
        "modId": mod_id,
        "javaHome": str(jdk21),
        "scenario": {
            "route": "neoforge-26.1.2-to-neoforge-1.21.1",
            "minecraft": "1.21.1",
            "neoforge": "21.1.230",
            "javaMajor": 21,
        },
        "orderedDependencies": ordered_deps,
        "producerJar": str(args.producer_jar.resolve()) if args.producer_jar else None,
        "producerSha256": sha256(args.producer_jar.resolve()) if args.producer_jar and args.producer_jar.is_file() else None,
        "runtimeWarningPolicy": "verified-upstream-and-vanilla.v2",
        "baselineProof": (
            {"path": str(args.baseline_proof.resolve()), "sha256": sha256(args.baseline_proof.resolve())}
            if args.baseline_proof and args.baseline_proof.is_file()
            else None
        ),
        "build": {
            "passed": build_ok,
            "exitCode": b_proc.returncode,
            "durationSec": round(time.monotonic() - started, 2),
            "log": str(build_log),
            "logSha256": sha256(build_log) if build_log.is_file() else None,
            "jars": preserved_jars,
        },
    }
    if not build_ok:
        receipt["passed"] = False
        args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        return 1

    # 1b. Validate baseline proof before launching runtime phases
    baseline_table: dict = {}
    proof_summary: dict | None = None
    if args.baseline_proof is not None:
        val_dir = str(Path(__file__).resolve().parent)
        if val_dir not in sys.path:
            sys.path.insert(0, val_dir)
        import verify_strict_receipt
        proof_errors: list[str] = []
        proof_summary, baseline_table = verify_strict_receipt.load_and_verify_baseline_proof(
            args.baseline_proof.resolve(),
            {"minecraft": "1.21.1", "loader": "neoforge", "loaderVersion": "21.1.230", "javaMajor": 21},
            [Path(j["path"]) for j in preserved_jars] + [Path(d["path"]) for d in ordered_deps],
            proof_errors,
        )
        if proof_errors:
            receipt["passed"] = False
            receipt["verifierErrors"] = proof_errors
            args.result.parent.mkdir(parents=True, exist_ok=True)
            args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
            for err in proof_errors:
                print(f"BASELINE PROOF FAIL: {err}", file=sys.stderr)
            return 1
        receipt["baselineProof"] = proof_summary

    # 2. Dedicated server boot #1 (world create & save) + boot #2 (world reload)
    run_dir = out_root / "run-server"
    primary_jar = Path(preserved_jars[0]["path"])
    port1 = free_port()
    boot1 = run_server_boot(
        project,
        run_dir,
        logs_dir / "server-boot1.log",
        logs_dir / "server-boot1-latest.log",
        jdk21,
        args.gradle_home,
        port1,
        mod_id,
        primary_jar,
        args.server_timeout,
        args.offline,
        phase="serverBoot1",
        baseline_table=baseline_table,
    )
    receipt["serverBoot1"] = boot1

    if boot1["reachedDone"] and boot1["worldSaved"] and boot1["exitCode"] == 0:
        port2 = free_port()
        boot2 = run_server_boot(
            project,
            run_dir,
            logs_dir / "server-reload.log",
            logs_dir / "server-reload-latest.log",
            jdk21,
            args.gradle_home,
            port2,
            mod_id,
            primary_jar,
            args.server_timeout,
            args.offline,
            phase="serverReload",
            baseline_table=baseline_table,
        )
        receipt["serverReload"] = boot2
    else:
        receipt["serverReload"] = {"passed": False, "skipped": True}

    combined_inherited: list[dict] = list(boot1.get("verifiedInherited", []))
    combined_inherited.extend(receipt["serverReload"].get("verifiedInherited", []))

    # 3. Silent hidden-desktop client-in-world + full registry/interaction/dimension/creative audit
    if not args.skip_client:
        staged_dir = out_root / "client-world-project"
        client_run_dir = out_root / "run-client"
        world_name = "modporter_strict_world"
        primary_jar = Path(preserved_jars[0]["path"])
        try:
            stage_client_world_project(project, staged_dir, mod_id, client_run_dir, world_name)
            client = run_client_world(
                staged_dir,
                client_run_dir,
                logs_dir / "client-world-console.log",
                logs_dir / "client-world-latest.log",
                jdk21,
                args.gradle_home,
                mod_id,
                world_name,
                primary_jar,
                out_root / "dimension-receipt.json",
                args.client_timeout,
                args.offline,
                args.source_input,
                baseline_table=baseline_table,
            )
            receipt["clientWorld"] = client
        finally:
            if not args.keep_staged and staged_dir.exists():
                shutil.rmtree(staged_dir, ignore_errors=True)
        combined_inherited.extend(receipt["clientWorld"].get("verifiedInherited", []))
        receipt["verifiedInherited"] = combined_inherited
        receipt["passed"] = bool(build_ok and boot1["passed"] and receipt["serverReload"]["passed"] and receipt["clientWorld"]["passed"])
    else:
        receipt["clientWorld"] = {"skipped": True}
        receipt["verifiedInherited"] = combined_inherited
        receipt["passed"] = bool(build_ok and boot1["passed"] and receipt["serverReload"]["passed"])

    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    if receipt["passed"] and not args.skip_client:
        val_dir = str(Path(__file__).resolve().parent)
        if val_dir not in sys.path:
            sys.path.insert(0, val_dir)
        import verify_strict_receipt
        ok, errs = verify_strict_receipt.verify_run(
            args.result.resolve().parent,
            expected_mod_id=mod_id,
            expected_producer_jar=args.producer_jar.resolve() if args.producer_jar else None,
            source_input=args.source_input,
            baseline_proof=args.baseline_proof,
        )
        if not ok:
            receipt["passed"] = False
            receipt["verifierErrors"] = errs
            args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
            for err in errs:
                print(f"VERIFY FAIL: {err}", file=sys.stderr)
            return 1
    return 0 if receipt["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
