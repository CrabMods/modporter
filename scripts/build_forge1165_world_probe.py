"""Build the Forge 1.16.5 background isolation Java agent and paired world probe mod JAR."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

PROBE_ROOT = Path(__file__).resolve().parent / "forge1165_probe"
AGENT_SOURCE = PROBE_ROOT / "agent/com/modporter/probe1165/agent/Forge1165BackgroundIsolationAgent.java"
MOD_SOURCES = [
    PROBE_ROOT / "mod/com/modporter/probe1165/ModporterProbe1165Mod.java",
    PROBE_ROOT / "mod/com/modporter/probe1165/ServerWorldProbe1165.java",
    PROBE_ROOT / "mod/com/modporter/probe1165/ClientWorldProbe1165.java",
]

MODS_TOML = """modLoader="javafml"
loaderVersion="[36,)"
license="MIT"

[[mods]]
modId="modporter_probe1165"
version="1.0.0"
displayName="ModPorter 1.16.5 World Probe"
description='''Paired automated server and hidden client world verification probe.'''
"""

PACK_MCMETA = """{
  "pack": {
    "description": "ModPorter 1.16.5 probe resources",
    "pack_format": 6
  }
}
"""


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def load_sdk_classpath(sdk_json: Path) -> tuple[Path, list[Path]]:
    sdk_dir = sdk_json.parent.resolve(strict=True)
    data = json.loads(sdk_json.read_text(encoding="utf-8"))
    target = (sdk_dir / data["target"]["path"]).resolve(strict=True)
    libs = [(sdk_dir / entry["path"]).resolve(strict=True) for entry in data.get("targetClasspath", [])]
    return target, libs


def build_agent(java_home: Path, asm_jar: Path, output_jar: Path) -> Path:
    javac = java_home / "bin" / ("javac.exe" if os.name == "nt" else "javac")
    src = AGENT_SOURCE
    if not src.is_file():
        src = PROBE_ROOT / "agent/Forge1165BackgroundIsolationAgent.java"
    output_jar.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="probe1165-agent-") as tmp:
        classes_dir = Path(tmp) / "classes"
        classes_dir.mkdir()
        subprocess.run(
            [
                str(javac),
                "-encoding",
                "UTF-8",
                "--release",
                "8",
                "-proc:none",
                "-cp",
                str(asm_jar),
                "-d",
                str(classes_dir),
                str(src),
            ],
            check=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        manifest = (
            "Manifest-Version: 1.0\r\n"
            "Premain-Class: com.modporter.probe1165.agent.Forge1165BackgroundIsolationAgent\r\n"
            "Can-Redefine-Classes: false\r\n"
            "Can-Retransform-Classes: false\r\n\r\n"
        )
        with zipfile.ZipFile(output_jar, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("META-INF/MANIFEST.MF", manifest)
            for cls in sorted(classes_dir.rglob("*.class")):
                zf.write(cls, cls.relative_to(classes_dir).as_posix())
    return output_jar


def build_probe_mod(java_home: Path, sdk_json: Path, output_jar: Path) -> Path:
    javac = java_home / "bin" / ("javac.exe" if os.name == "nt" else "javac")
    target_jar, target_libs = load_sdk_classpath(sdk_json)
    cp = os.pathsep.join(str(p) for p in [target_jar, *target_libs])
    output_jar.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="probe1165-mod-") as tmp:
        classes_dir = Path(tmp) / "classes"
        classes_dir.mkdir()
        subprocess.run(
            [
                str(javac),
                "-encoding",
                "UTF-8",
                "--release",
                "8",
                "-proc:none",
                "-cp",
                cp,
                "-d",
                str(classes_dir),
                *[str(p) for p in MOD_SOURCES],
            ],
            check=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        with zipfile.ZipFile(output_jar, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            zf.writestr("META-INF/mods.toml", MODS_TOML)
            zf.writestr("pack.mcmeta", PACK_MCMETA)
            for cls in sorted(classes_dir.rglob("*.class")):
                zf.write(cls, cls.relative_to(classes_dir).as_posix())
    return output_jar


def build_all(java_home: Path, sdk_json: Path, out_dir: Path) -> dict[str, str]:
    target_jar, target_libs = load_sdk_classpath(sdk_json)
    asm_jars = [p for p in target_libs if p.name.startswith("asm-") and p.name.endswith(".jar")
                and not any(k in p.name for k in ("tree", "commons", "util", "analysis"))]
    if not asm_jars:
        raise FileNotFoundError(f"Could not find core asm jar in {sdk_json} targetClasspath")
    agent_jar = build_agent(java_home, asm_jars[0], out_dir / "forge1165-isolation-agent.jar")
    probe_jar = build_probe_mod(java_home, sdk_json, out_dir / "modporter-probe1165.jar")
    receipt = {
        "sdkJsonSha256": sha256_file(sdk_json),
        "targetSdkSha256": sha256_file(target_jar),
        "agentJar": str(agent_jar),
        "agentSha256": sha256_file(agent_jar),
        "probeJar": str(probe_jar),
        "probeSha256": sha256_file(probe_jar),
    }
    (out_dir / "probe-build.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return receipt


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--sdk-json", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    args = parser.parse_args()
    receipt = build_all(args.java_home.resolve(), args.sdk_json.resolve(), args.out_dir.resolve())
    print(json.dumps(receipt, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
