"""Build the Forge 1.20.1 isolation -javaagent and universal world-probe mod."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

DEFAULT_WORK_ROOT = Path(os.getenv("MODPORTER_FORGE1201_ROOT", "build/forge1201"))
DEFAULT_JDK17 = Path(
    os.getenv("MODPORTER_JAVA_17_HOME")
    or os.getenv("JAVA_HOME_17_X64")
    or os.getenv("MODPORTER_GATE_JAVA_17_HOME") or os.getenv("JAVA_HOME", "")
)
DEFAULT_SDK_WS = DEFAULT_WORK_ROOT / "sdk" / "ws-1201"
DEFAULT_OUT = DEFAULT_WORK_ROOT / "sdk" / "probe-1201"


def _tool(jdk_home: Path, name: str) -> str:
    exe = f"{name}.exe" if os.name == "nt" else name
    candidate = jdk_home / "bin" / exe
    if candidate.is_file():
        return str(candidate)
    found = shutil.which(name)
    if found:
        return found
    raise FileNotFoundError(f"Could not find JDK 17 tool {name} under {jdk_home}")


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _create_jar(jar_path: Path, root_dir: Path, manifest_lines: list[str] | None = None) -> None:
    jar_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        if manifest_lines:
            manifest_text = "\r\n".join(manifest_lines) + "\r\n\r\n"
            zf.writestr("META-INF/MANIFEST.MF", manifest_text.encode("utf-8"))
        for file_path in sorted(root_dir.rglob("*")):
            if not file_path.is_file():
                continue
            rel = file_path.relative_to(root_dir).as_posix()
            if manifest_lines and rel == "META-INF/MANIFEST.MF":
                continue
            zf.write(file_path, rel)


def build_probe(sdk_ws: Path, output_dir: Path, jdk_home: Path) -> dict:
    launch_spec_path = sdk_ws / "launch-spec.json"
    if not launch_spec_path.is_file():
        raise FileNotFoundError(f"Missing Forge 1.20.1 launch-spec.json at {launch_spec_path}")
    spec = json.loads(launch_spec_path.read_text(encoding="utf-8"))
    compile_cp = [p for p in spec["compileClasspath"] if Path(p).exists()]
    runtime_cp = [p for p in spec["runtimeClasspath"] if Path(p).exists()]
    asm_cp = [p for p in runtime_cp if "asm-" in Path(p).name]
    if not asm_cp:
        raise RuntimeError("No ASM jars found in launch-spec.json runtimeClasspath")

    javac = _tool(jdk_home, "javac")
    repo_root = Path(__file__).resolve().parent.parent
    probe_src = repo_root / "scripts" / "forge1201_probe"

    output_dir.mkdir(parents=True, exist_ok=True)
    agent_classes = output_dir / "agent-classes"
    mod_classes = output_dir / "probe-classes"
    for d in (agent_classes, mod_classes):
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True, exist_ok=True)

    # 1. Compile agent JAR
    agent_sources = sorted(str(p) for p in (probe_src / "agent").rglob("*.java"))
    subprocess.run(
        [
            javac,
            "--release",
            "17",
            "-encoding",
            "UTF-8",
            "-cp",
            os.pathsep.join(asm_cp),
            "-d",
            str(agent_classes),
            *agent_sources,
        ],
        check=True,
    )
    agent_jar = output_dir / "probe-agent.jar"
    _create_jar(
        agent_jar,
        agent_classes,
        manifest_lines=[
            "Manifest-Version: 1.0",
            "Premain-Class: com.modporter.probe1201.agent.Forge1201BackgroundIsolationAgent",
            "Can-Redefine-Classes: false",
            "Can-Retransform-Classes: false",
        ],
    )

    # 2. Compile probe mod + copy resources
    mod_sources = sorted(str(p) for p in (probe_src / "mod").rglob("*.java"))
    subprocess.run(
        [
            javac,
            "--release",
            "17",
            "-encoding",
            "UTF-8",
            "-cp",
            os.pathsep.join(compile_cp),
            "-d",
            str(mod_classes),
            *mod_sources,
        ],
        check=True,
    )
    for res_rel in (Path("META-INF/mods.toml"), Path("pack.mcmeta")):
        src_file = probe_src / "mod" / res_rel
        dst_file = mod_classes / res_rel
        dst_file.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src_file, dst_file)

    probe_jar = output_dir / "probe-mod.jar"
    _create_jar(
        probe_jar,
        mod_classes,
        manifest_lines=[
            "Manifest-Version: 1.0",
            "Specification-Title: modporterprobe",
            "Specification-Version: 1",
            "Implementation-Title: modporterprobe",
            "Implementation-Version: 1.0.0",
        ],
    )

    manifest = {
        "sdkWorkspace": str(sdk_ws),
        "jdkHome": str(jdk_home),
        "agentJar": str(agent_jar),
        "agentJarSha256": _sha256(agent_jar),
        "probeJar": str(probe_jar),
        "probeJarSha256": _sha256(probe_jar),
        "probeClasses": str(mod_classes),
    }
    (output_dir / "probe-manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    return manifest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build Forge 1.20.1 isolation agent and world probe mod.")
    parser.add_argument("--sdk-ws", type=Path, default=DEFAULT_SDK_WS)
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--jdk-home", type=Path, default=DEFAULT_JDK17)
    args = parser.parse_args(argv)
    manifest = build_probe(args.sdk_ws, args.output_dir, args.jdk_home)
    print(json.dumps(manifest, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
