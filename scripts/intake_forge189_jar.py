#!/usr/bin/env python3
"""Convert a compiled Forge 1.8.9 universal mod JAR into a reproducible Gradle source project.

Pipeline:
1. Extract MCP stable field, method, and parameter CSVs into tab-separated lookup files.
2. Remap SRG member names in the input JAR's bytecode via RemapSrgJar (ASM ClassRemapper).
3. Decompile the remapped bytecode to pure Java 8 sources with Vineflower against external SDK JARs.
4. Preserve all non-class resources (excluding JAR signatures) under src/main/resources/.
5. Parse META-INF/MANIFEST.MF (FMLCorePlugin, FMLAT, ModSide, etc.) and mcmod.info into build.gradle.
6. Record SHA-256 digests and intake counts in intake.json.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

_JAVA_HOME = os.getenv("MODPORTER_JAVA_21_HOME") or os.getenv("JAVA_HOME_21_X64") or os.getenv("JAVA_HOME")
DEFAULT_JAVA = (Path(_JAVA_HOME) / "bin" / ("java.exe" if os.name == "nt" else "java")
                if _JAVA_HOME else Path(shutil.which("java") or "java"))
MANIFEST_ATTR_ALLOWLIST = (
    "FMLCorePlugin",
    "FMLCorePluginContainsFMLMod",
    "FMLAT",
    "ModSide",
    "TweakClass",
    "TweakOrder",
    "ForceLoadAsMod",
)
SIGNATURE_SUFFIXES = (".sf", ".rsa", ".dsa", ".ec")


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def parse_manifest(raw: bytes) -> dict[str, str]:
    """Parse main section headers from a JAR MANIFEST.MF, unfolding RFC-822 continuations."""
    text = raw.decode("utf-8", errors="replace").replace("\r\n", "\n").replace("\r", "\n")
    unfolded: list[str] = []
    for line in text.split("\n"):
        if line == "":
            # End of main attributes section
            break
        if line.startswith(" ") and unfolded:
            unfolded[-1] += line[1:]
        else:
            unfolded.append(line)
    attrs: dict[str, str] = {}
    for entry in unfolded:
        if ":" not in entry:
            continue
        key, val = entry.split(":", 1)
        key = key.strip()
        val = val.strip()
        if key:
            attrs[key] = val
    return attrs


def parse_mcmod_info(raw: bytes) -> tuple[str | None, str | None]:
    """Extract (modid, version) from mcmod.info JSON with fallback for legacy malformed files."""
    text = raw.decode("utf-8", errors="replace")
    try:
        cleaned = re.sub(r",(\s*[}\]])", r"\1", text)
        parsed = json.loads(cleaned, strict=False)
        entry = None
        if isinstance(parsed, list) and parsed:
            entry = parsed[0]
        elif isinstance(parsed, dict):
            mod_list = parsed.get("modList")
            if isinstance(mod_list, list) and mod_list:
                entry = mod_list[0]
            else:
                entry = parsed
        if isinstance(entry, dict):
            modid = entry.get("modid")
            version = entry.get("version")
            return (
                str(modid).strip() if isinstance(modid, str) and modid.strip() else None,
                str(version).strip() if isinstance(version, str) and version.strip() else None,
            )
    except Exception:
        pass

    modid_match = re.search(r'"modid"\s*:\s*"([^"]+)"', text)
    version_match = re.search(r'"version"\s*:\s*"([^"]+)"', text)
    return (
        modid_match.group(1).strip() if modid_match else None,
        version_match.group(1).strip() if version_match else None,
    )


def export_mcp_tsvs(mcp_zip: Path, work_dir: Path) -> tuple[Path, Path, Path]:
    """Parse fields.csv, methods.csv, and params.csv from mcp_stable ZIP into clean TSV files."""
    specs = (
        ("fields.csv", "searge", "name", work_dir / "fields.tsv"),
        ("methods.csv", "searge", "name", work_dir / "methods.tsv"),
        ("params.csv", "param", "name", work_dir / "params.tsv"),
    )
    outputs: list[Path] = []
    with ZipFile(mcp_zip) as zf:
        for csv_name, key_col, val_col, out_path in specs:
            if csv_name not in zf.namelist():
                out_path.write_text("", encoding="utf-8")
                outputs.append(out_path)
                continue
            raw_text = zf.read(csv_name).decode("utf-8", errors="replace")
            reader = csv.DictReader(io.StringIO(raw_text))
            lines: list[str] = []
            seen: set[str] = set()
            for row in reader:
                key = (row.get(key_col) or "").strip()
                val = (row.get(val_col) or "").strip()
                if key and val and key not in seen:
                    seen.add(key)
                    lines.append(f"{key}\t{val}\n")
            out_path.write_text("".join(lines), encoding="utf-8")
            outputs.append(out_path)
    return outputs[0], outputs[1], outputs[2]


def expand_external_libs(paths: list[Path]) -> list[Path]:
    """Expand files and directories into an ordered deduplicated list of JAR paths."""
    resolved: list[Path] = []
    seen: set[Path] = set()
    for item in paths:
        real = item.resolve()
        if not real.exists():
            raise FileNotFoundError(f"External library path does not exist: {item}")
        if real.is_dir():
            for child in sorted(real.iterdir(), key=lambda p: p.name.lower()):
                if child.is_file() and child.suffix.lower() == ".jar":
                    c_real = child.resolve()
                    if c_real not in seen:
                        seen.add(c_real)
                        resolved.append(c_real)
        elif real not in seen:
            seen.add(real)
            resolved.append(real)
    return resolved


def clean_java_env() -> dict[str, str]:
    env = os.environ.copy()
    for var in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"):
        env.pop(var, None)
    return env


def _groovy_sq(value: str) -> str:
    return value.replace("\\", "\\\\").replace("'", "\\'")


def build_gradle_text(modid: str, version: str, manifest_attrs: dict[str, str]) -> str:
    safe_version = version.strip() if version and "${" not in version else "1.0.0"
    if not safe_version:
        safe_version = "1.0.0"
    safe_base = re.sub(r"[^a-z0-9_-]+", "-", (modid or "mod").lower()).strip("-") or "mod"

    lines = [
        "buildscript {",
        "    repositories {",
        "        jcenter()",
        "        maven {",
        '            name = "forge"',
        '            url = "https://files.minecraftforge.net/maven"',
        "        }",
        "    }",
        "    dependencies {",
        "        classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT'",
        "    }",
        "}",
        "apply plugin: 'net.minecraftforge.gradle.forge'",
        "",
        f"version = '{_groovy_sq(safe_version)}'",
        "group = 'com.modporter.intake'",
        f"archivesBaseName = '{_groovy_sq(safe_base)}'",
        "",
        'sourceCompatibility = targetCompatibility = "1.8"',
        "",
        "minecraft {",
        '    version = "1.8.9-11.15.1.2318-1.8.9"',
        '    runDir = "run"',
        '    mappings = "stable_22"',
        "}",
    ]
    preserved = [(k, manifest_attrs[k]) for k in MANIFEST_ATTR_ALLOWLIST if k in manifest_attrs]
    if preserved:
        attr_entries = ", ".join(f"'{_groovy_sq(k)}': '{_groovy_sq(v)}'" for k, v in preserved)
        lines.extend([
            "",
            "jar {",
            "    manifest {",
            f"        attributes({attr_entries})",
            "    }",
            "}",
        ])
    lines.append("")
    return "\n".join(lines)


def _is_skipped_resource(entry_name: str) -> bool:
    norm = entry_name.replace("\\", "/")
    lower = norm.lower()
    if lower == "meta-inf/manifest.mf":
        return True
    if lower.startswith("meta-inf/") and any(lower.endswith(sfx) for sfx in SIGNATURE_SUFFIXES):
        return True
    return False


def _is_enum_class(class_bytes: bytes) -> bool:
    if len(class_bytes) < 10 or class_bytes[:4] != b"\xca\xfe\xba\xbe":
        return False
    offset = 8
    cp_count = struct.unpack_from(">H", class_bytes, offset)[0]
    offset += 2
    idx = 1
    while idx < cp_count:
        if offset >= len(class_bytes):
            return False
        tag = class_bytes[offset]
        offset += 1
        if tag == 1:
            if offset + 2 > len(class_bytes):
                return False
            length = struct.unpack_from(">H", class_bytes, offset)[0]
            offset += 2 + length
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            offset += 4
        elif tag in (5, 6):
            offset += 8
            idx += 1
        elif tag in (7, 8, 16, 19, 20):
            offset += 2
        elif tag == 15:
            offset += 3
        else:
            return False
        idx += 1
    if offset + 2 > len(class_bytes):
        return False
    access_flags = struct.unpack_from(">H", class_bytes, offset)[0]
    return (access_flags & 0x4000) != 0


def _collect_external_enum_entries(
    ordinal_owners: list[str],
    external_libs: list[Path],
) -> tuple[list[str], dict[str, bytes]]:
    if not ordinal_owners or not external_libs:
        return [], {}
    wanted = set(ordinal_owners)
    staged_enums: list[str] = []
    staged_entries: dict[str, bytes] = {}
    for lib in external_libs:
        if not wanted:
            break
        if not lib.is_file() or lib.suffix.lower() != ".jar":
            continue
        with ZipFile(lib) as lib_zf:
            all_names = lib_zf.namelist()
            for owner in sorted(wanted):
                cls_entry = f"{owner}.class"
                if cls_entry not in all_names:
                    continue
                raw = lib_zf.read(cls_entry)
                if not _is_enum_class(raw):
                    continue
                wanted.remove(owner)
                staged_enums.append(owner)
                staged_entries.setdefault(cls_entry, raw)
                inner_prefix = f"{owner}$"
                for name in all_names:
                    if name.startswith(inner_prefix) and name.endswith(".class"):
                        staged_entries.setdefault(name, lib_zf.read(name))
    return staged_enums, staged_entries


def intake_jar(
    jar_path: Path,
    out_dir: Path,
    mcp_zip: Path,
    vineflower: Path,
    asm_jars: list[Path],
    javaparser_jars: list[Path],
    external_libs: list[Path],
    java_exe: Path,
) -> dict:
    jar_path = jar_path.resolve()
    out_dir = out_dir.resolve()
    mcp_zip = mcp_zip.resolve()
    vineflower = vineflower.resolve()
    asm_jars = [p.resolve() for p in asm_jars]
    javaparser_jars = [p.resolve() for p in javaparser_jars]
    expanded_libs = expand_external_libs(external_libs)
    java_exe = java_exe.resolve()
    javac_exe = java_exe.with_name("javac.exe" if os.name == "nt" else "javac")

    for req in [jar_path, mcp_zip, vineflower, java_exe, javac_exe, *asm_jars, *javaparser_jars]:
        if not req.is_file():
            raise FileNotFoundError(f"Required input/tool file missing: {req}")

    if out_dir.exists() and any(out_dir.iterdir()):
        raise FileExistsError(f"Output directory already exists and is non-empty: {out_dir}")
    out_dir.mkdir(parents=True, exist_ok=True)

    java_out = out_dir / "src" / "main" / "java"
    res_out = out_dir / "src" / "main" / "resources"
    java_out.mkdir(parents=True, exist_ok=True)
    res_out.mkdir(parents=True, exist_ok=True)

    remap_src = Path(__file__).resolve().with_name("RemapSrgJar.java")
    if not remap_src.is_file():
        raise FileNotFoundError(f"Missing helper source: {remap_src}")
    normalize_src = Path(__file__).resolve().with_name("NormalizeDecompiledJava.java")
    if javaparser_jars and not normalize_src.is_file():
        raise FileNotFoundError(f"Missing helper source: {normalize_src}")

    env = clean_java_env()
    with tempfile.TemporaryDirectory(prefix="intake_f189_") as tmp:
        tmp_path = Path(tmp)
        classes_dir = tmp_path / "remap_classes"
        classes_dir.mkdir(parents=True, exist_ok=True)

        asm_cp = os.pathsep.join(str(p) for p in asm_jars)
        subprocess.run(
            [str(javac_exe), "-cp", asm_cp, "-d", str(classes_dir), str(remap_src)],
            check=True,
            env=env,
        )

        fields_tsv, methods_tsv, params_tsv = export_mcp_tsvs(mcp_zip, tmp_path)
        remapped_jar = tmp_path / "remapped.jar"
        ordinal_owners_file = tmp_path / "ordinal_owners.txt"
        remap_proc = subprocess.run(
            [
                str(java_exe),
                "-cp",
                f"{classes_dir}{os.pathsep}{asm_cp}",
                "RemapSrgJar",
                str(jar_path),
                str(remapped_jar),
                str(fields_tsv),
                str(methods_tsv),
                str(params_tsv),
                str(ordinal_owners_file),
            ],
            check=True,
            capture_output=True,
            text=True,
            env=env,
        )
        remap_stats = {}
        for token in remap_proc.stdout.strip().split():
            if "=" in token:
                k, v = token.split("=", 1)
                try:
                    remap_stats[k] = int(v)
                except ValueError:
                    pass

        ordinal_owners = (
            [line.strip() for line in ordinal_owners_file.read_text(encoding="utf-8").splitlines() if line.strip()]
            if ordinal_owners_file.is_file()
            else []
        )
        staged_enums, staged_enum_entries = _collect_external_enum_entries(ordinal_owners, expanded_libs)
        vf_input_jar = remapped_jar
        vf_target_dir = java_out
        mod_java_rels: set[str] = set()
        if staged_enum_entries:
            vf_input_jar = tmp_path / "decompile_input.jar"
            vf_target_dir = tmp_path / "vf_out"
            vf_target_dir.mkdir(parents=True, exist_ok=True)
            with ZipFile(remapped_jar) as src_zf, ZipFile(vf_input_jar, "w") as dst_zf:
                for info in src_zf.infolist():
                    if info.is_dir():
                        continue
                    name = info.filename.replace("\\", "/")
                    if name.endswith(".class") and "$" not in name:
                        mod_java_rels.add(name[:-6] + ".java")
                    dst_info = ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                    dst_zf.writestr(dst_info, src_zf.read(info))
                for entry_name, raw in staged_enum_entries.items():
                    if entry_name not in src_zf.namelist():
                        dst_info = ZipInfo(entry_name, date_time=(1980, 1, 1, 0, 0, 0))
                        dst_zf.writestr(dst_info, raw)

        vf_cmd = [
            str(java_exe),
            "-jar",
            str(vineflower),
            "--folder",
            "--skip-extra-files=true",
            "--pattern-matching=false",
            "--decompile-switch-expressions=false",
            "--decompile-generics=true",
            "--decompile-enums=true",
            "--decompile-inner=true",
            "--remove-synthetic=true",
            "--remove-bridge=true",
            "--override-annotation=true",
            "--use-lvt-names=true",
            "--use-method-parameters=true",
            "--log-level=warn",
            *[f"-e={lib}" for lib in expanded_libs],
            str(vf_input_jar),
            str(vf_target_dir),
        ]
        subprocess.run(vf_cmd, check=True, env=env)
        if staged_enum_entries:
            for src_file in vf_target_dir.rglob("*.java"):
                rel_posix = src_file.relative_to(vf_target_dir).as_posix()
                if rel_posix in mod_java_rels:
                    dest_file = java_out / rel_posix
                    dest_file.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copyfile(src_file, dest_file)
        remapped_sha256 = sha256_file(remapped_jar)

        normalize_stats = {}
        if javaparser_jars:
            norm_classes_dir = tmp_path / "normalize_classes"
            norm_classes_dir.mkdir(parents=True, exist_ok=True)
            jp_cp = os.pathsep.join(str(p) for p in javaparser_jars)
            subprocess.run(
                [str(javac_exe), "-cp", jp_cp, "-d", str(norm_classes_dir), str(normalize_src)],
                check=True,
                env=env,
            )
            norm_proc = subprocess.run(
                [
                    str(java_exe),
                    "-cp",
                    f"{norm_classes_dir}{os.pathsep}{jp_cp}",
                    "NormalizeDecompiledJava",
                    str(java_out),
                    *[str(lib) for lib in expanded_libs],
                ],
                check=True,
                capture_output=True,
                text=True,
                env=env,
            )
            for token in norm_proc.stdout.strip().split():
                if "=" in token:
                    k, v = token.split("=", 1)
                    try:
                        normalize_stats[k] = int(v)
                    except ValueError:
                        pass

    java_files = list(java_out.rglob("*.java"))
    if not java_files:
        raise RuntimeError(f"Vineflower produced zero .java files from {jar_path}")

    manifest_attrs: dict[str, str] = {}
    modid: str | None = None
    version: str | None = None
    resource_count = 0
    seen_res: set[str] = set()

    with ZipFile(jar_path) as zf:
        for info in zf.infolist():
            if info.is_dir():
                continue
            rel = info.filename.replace("\\", "/")
            if rel.endswith(".class"):
                continue
            if rel.lower() == "meta-inf/manifest.mf":
                manifest_attrs = parse_manifest(zf.read(info))
                continue
            if _is_skipped_resource(rel):
                continue
            dest = (res_out / rel).resolve()
            if not dest.is_relative_to(res_out):
                raise ValueError(f"Unsafe ZIP entry path: {rel}")
            if rel in seen_res:
                continue
            seen_res.add(rel)
            raw_res = zf.read(info)
            if rel.lower() == "mcmod.info":
                modid, version = parse_mcmod_info(raw_res)
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(raw_res)
            resource_count += 1

    fallback_modid = re.sub(r"[^a-zA-Z0-9_-]+", "_", jar_path.stem).strip("_") or "mod"
    resolved_modid = modid or fallback_modid
    resolved_version = version or "1.0.0"

    gradle_text = build_gradle_text(resolved_modid, resolved_version, manifest_attrs)
    (out_dir / "build.gradle").write_text(gradle_text, encoding="utf-8", newline="\n")

    receipt = {
        "schema": "modporter.forge189-jar-intake.v1",
        "modid": resolved_modid,
        "version": resolved_version,
        "inputJar": {
            "path": str(jar_path),
            "size": jar_path.stat().st_size,
            "sha256": sha256_file(jar_path),
        },
        "remappedJarSha256": remapped_sha256,
        "mcpZip": {
            "path": str(mcp_zip),
            "sha256": sha256_file(mcp_zip),
        },
        "vineflower": {
            "path": str(vineflower),
            "sha256": sha256_file(vineflower),
        },
        "externalLibs": [
            {"path": str(lib), "sha256": sha256_file(lib)} for lib in expanded_libs
        ],
        "remapStats": remap_stats,
        "stagedExternalEnums": sorted(staged_enums),
        "normalizeStats": normalize_stats,
        "decompiledJavaCount": len(java_files),
        "resourceCount": resource_count,
        "manifestAttributes": {k: v for k, v in manifest_attrs.items() if k in MANIFEST_ATTR_ALLOWLIST},
    }
    (out_dir / "intake.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8", newline="\n")
    return receipt


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True, help="Compiled Forge 1.8.9 universal JAR")
    parser.add_argument("--out", type=Path, required=True, help="Output source project directory")
    parser.add_argument("--mcp-zip", type=Path, required=True, help="Path to mcp_stable-22-1.8.9.zip")
    parser.add_argument("--vineflower", type=Path, required=True, help="Path to vineflower-1.10.1.jar")
    parser.add_argument("--asm-jar", type=Path, action="append", required=True, help="ASM 9 JAR path (repeatable)")
    parser.add_argument(
        "--javaparser-jar",
        type=Path,
        action="append",
        default=[],
        help="Optional JavaParser/SymbolSolver JAR path for post-decompile normalization (repeatable)",
    )
    parser.add_argument(
        "--external-lib",
        type=Path,
        action="append",
        default=[],
        help="External JAR file or directory of JARs for Vineflower type resolution (repeatable)",
    )
    parser.add_argument("--java", type=Path, default=DEFAULT_JAVA, help="Java 21 executable path")
    args = parser.parse_args()

    receipt = intake_jar(
        jar_path=args.jar,
        out_dir=args.out,
        mcp_zip=args.mcp_zip,
        vineflower=args.vineflower,
        asm_jars=args.asm_jar,
        javaparser_jars=args.javaparser_jar,
        external_libs=args.external_lib,
        java_exe=args.java,
    )
    print(
        f"Intook {receipt['modid']} ({receipt['version']}): "
        f"{receipt['decompiledJavaCount']} java files, {receipt['resourceCount']} resources -> {args.out}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
