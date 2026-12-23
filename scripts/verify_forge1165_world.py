"""Fail-closed verifier for Forge 1.16.5 paired dedicated-server (initial + reopen) and silent client runs."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import struct
import zlib

from strict_artifacts import runtime_payload
from strict_runtime_diagnostics import forge_findings


def require(cond: bool, message: str) -> None:
    if not cond:
        raise ValueError(message)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def verify_non_uniform_png(png_path: Path) -> dict[str, int]:
    require(png_path.is_file(), f"Missing screenshot PNG: {png_path}")
    data = png_path.read_bytes()
    require(len(data) > 256 and data[:8] == b"\x89PNG\r\n\x1a\n", f"Invalid PNG header: {png_path}")
    pos = 8
    width = 0
    height = 0
    color_type = -1
    idat = bytearray()
    while pos + 8 <= len(data):
        length = struct.unpack(">I", data[pos : pos + 4])[0]
        ctype = data[pos + 4 : pos + 8]
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, _bit_depth, color_type = struct.unpack(">IIBB", chunk[:10])
        elif ctype == b"IDAT":
            idat.extend(chunk)
        elif ctype == b"IEND":
            break
    require(width >= 64 and height >= 64, f"Screenshot dimensions too small: {width}x{height}")
    raw = zlib.decompress(bytes(idat))
    bpp = 4 if color_type == 6 else (3 if color_type == 2 else 0)
    require(bpp > 0, f"Unsupported PNG color type {color_type}")
    stride = width * bpp + 1
    samples = set()
    # Sample scanline pixel variance directly across decompressed IDAT bytes
    step = max(1, height // 16)
    for row in range(0, height, step):
        start = row * stride + 1
        end = start + min(stride - 1, 64 * bpp)
        samples.add(raw[start:end:bpp])
        if len(samples) >= 3:
            break
    require(len(samples) >= 2, f"Rendered screenshot is uniform/blank: {png_path}")
    return {"width": width, "height": height, "sizeBytes": len(data)}


def verify_log_clean(log_path: Path, role_label: str) -> str:
    require(log_path.is_file(), f"Missing log for {role_label}: {log_path}")
    text = log_path.read_text(encoding="utf-8-sig", errors="replace")
    findings = list(forge_findings(text, role_label))
    require(not findings, " | ".join(findings))
    for bad in ("Exception in thread", "Encountered an exception while initializing", "FML has detected a mod loading error", "[FATAL]"):
        require(bad not in text, f"Runtime error marker '{bad}' found in {role_label} log: {log_path}")
    return text


def verify_desktop_isolation(isolation_path: Path) -> None:
    require(isolation_path.is_file(), f"Missing desktop isolation receipt: {isolation_path}")
    iso = json.loads(isolation_path.read_text(encoding="utf-8"))
    require(iso.get("visibleForcedFalse") is True, "GLFW GLFW_VISIBLE=0 was not enforced")
    require(iso.get("fullscreenBlocked") is True, "Fullscreen blocking not enforced")
    require(iso.get("cursorCaptureBlocked") is True, "Cursor capture blocking not enforced")
    require(iso.get("clipboardIsolated") is True, "Clipboard isolation not enforced")
    require(iso.get("audioMuted") is True, "OpenAL mute not enforced")
    require(iso.get("violationCount") == 0, f"Desktop isolation violations reported: {iso.get('violationCount')}")
    require((iso.get("createdWindows") or 0) >= 1, "No GLFW window tracked by isolation agent")


def verify_paired_run(run_dir: Path, candidate_jar: Path | None = None) -> dict[str, object]:
    summary_path = run_dir / "paired-summary.json"
    require(summary_path.is_file(), f"Missing paired-summary.json in {run_dir}")
    summary = json.loads(summary_path.read_text(encoding="utf-8"))

    candidate_payload_sha = None
    if candidate_jar is not None:
        require(candidate_jar.is_file(), f"Missing candidate jar: {candidate_jar}")
        require(summary.get("candidateSha256") == sha256_file(candidate_jar), "Candidate JAR SHA-256 mismatch")
        candidate_payload_sha = runtime_payload(candidate_jar)

    # 1. Server Initial + Reopen verification
    srv_initial_dir = run_dir / "server-initial"
    srv_reopen_dir = run_dir / "server-reopen"
    init_probe = json.loads((srv_initial_dir / "server-probe.json").read_text(encoding="utf-8"))
    reopen_probe = json.loads((srv_reopen_dir / "server-probe.json").read_text(encoding="utf-8"))
    require(init_probe.get("passed") is True and init_probe.get("loaded") is True and init_probe.get("worldLoaded") is True,
            f"Initial server probe failed: {init_probe.get('failures')}")
    require(reopen_probe.get("passed") is True and reopen_probe.get("loaded") is True and reopen_probe.get("worldLoaded") is True,
            f"Reopen server probe failed: {reopen_probe.get('failures')}")
    require((srv_initial_dir / "world/level.dat").is_file() or (srv_reopen_dir / "world/level.dat").is_file(),
            "Missing persisted dedicated server world save level.dat")
    verify_log_clean(srv_initial_dir / "logs/latest.log", "server-initial")
    verify_log_clean(srv_reopen_dir / "logs/latest.log", "server-reopen")

    init_session = json.loads((srv_initial_dir / "session.json").read_text(encoding="utf-8"))
    reopen_session = json.loads((srv_reopen_dir / "session.json").read_text(encoding="utf-8"))
    require(init_session.get("passed") is True and reopen_session.get("passed") is True, "Server Invoke-ModporterRuntimeSession failed")

    # 2. Hidden Client verification
    cli_dir = run_dir / "client"
    cli_probe = json.loads((cli_dir / "client-probe.json").read_text(encoding="utf-8"))
    require(cli_probe.get("passed") is True and cli_probe.get("loaded") is True,
            f"Client probe failed: {cli_probe.get('failures')}")
    require(not cli_probe.get("missingBlockModels"), f"Missing block models: {cli_probe.get('missingBlockModels')}")
    require(not cli_probe.get("missingItemModels"), f"Missing item models: {cli_probe.get('missingItemModels')}")
    require(len(cli_probe.get("inputsDispatched", [])) == 6, "Expected all 6 client input actions dispatched")
    verify_desktop_isolation(cli_dir / "desktop-isolation.json")
    png_info = verify_non_uniform_png(Path(cli_probe["screenshotPath"]))
    verify_log_clean(cli_dir / "logs/latest.log", "client")

    cli_session = json.loads((cli_dir / "session.json").read_text(encoding="utf-8"))
    require(cli_session.get("passed") is True, "Client Invoke-ModporterRuntimeSession failed")

    return {
        "verified": True,
        "targetModId": summary.get("targetModId"),
        "candidateSha256": summary.get("candidateSha256"),
        **({"candidatePayloadSha256": candidate_payload_sha} if candidate_payload_sha is not None else {}),
        "screenshot": png_info,
        "serverInitialBlocks": len(init_probe.get("placedBlocks", [])),
        "serverInitialEntities": init_probe.get("aliveEntitiesCount", 0),
        "serverReopenBlocks": len(reopen_probe.get("placedBlocks", [])),
        "clientInputs": cli_probe.get("inputsDispatched"),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--role", choices=["paired"], required=True)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--candidate-jar", type=Path)
    parser.add_argument("--receipt-out", type=Path)
    args = parser.parse_args()
    result = verify_paired_run(args.run_dir.resolve(), args.candidate_jar.resolve() if args.candidate_jar else None)
    rendered = json.dumps(result, indent=2) + "\n"
    if args.receipt_out is not None:
        out_path = args.receipt_out.resolve()
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(rendered, encoding="utf-8", newline="\n")
    print(rendered, end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
