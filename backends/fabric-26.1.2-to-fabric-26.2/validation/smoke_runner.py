"""Component smoke runner for the fabric-26.1.2-to-fabric-26.2 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import zipfile

ROUTE_ID = "fabric-26.1.2-to-fabric-26.2"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java_home(explicit_home: Path | None, *env_keys: str) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    if explicit_home is not None:
        candidates.append(explicit_home)
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    for home in candidates:
        resolved = home.resolve()
        if (resolved / "bin" / exe).is_file():
            return resolved
    raise FileNotFoundError(f"Could not locate JDK home containing bin/{exe} from {env_keys}")


def _java_exe(home: Path) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    return str(home / "bin" / exe)


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric2612"
    res_dir = src_dir / "src" / "main" / "resources"
    pkg_dir.mkdir(parents=True, exist_ok=True)
    res_dir.mkdir(parents=True, exist_ok=True)
    wrapper_dir = src_dir / "gradle" / "wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src_script = repo_root / fname
        if src_script.is_file():
            shutil.copy2(src_script, src_dir / fname)
    shutil.copy2(repo_root / "gradle" / "wrapper" / "gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n"
        "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "        maven {\n"
        "            name = 'Fabric'\n"
        "            url = 'https://maven.fabricmc.net/'\n"
        "            content {\n"
        "                includeGroupByRegex 'net\\\\.fabricmc.*'\n"
        "                includeGroup 'fabric-loom'\n"
        "                includeGroup 'io.github.llamalad7'\n"
        "                includeGroup 'org.spongepowered'\n"
        "                includeGroup 'org.cadixdev'\n"
        "                includeGroup 'net.minecrell'\n"
        "            }\n"
        "        }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smokefabric2612'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=26.1.2\n"
        "loader_version=0.19.5\n"
        "fabric_version=0.155.5+26.1.2\n"
        "maven_group=com.example.smokefabric2612\n"
        "archives_base_name=smokefabric2612\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.17.21'
}
repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
}
java.sourceCompatibility = JavaVersion.VERSION_25
java.targetCompatibility = JavaVersion.VERSION_25
group = project.maven_group
base { archivesName = project.archives_base_name }
version = project.mod_version
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    implementation "net.fabricmc:fabric-loader:${project.loader_version}"
    implementation "net.fabricmc.fabric-api:fabric-api:${project.fabric_version}"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 25
}
""",
        encoding="utf-8",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric2612",
                "version": "1.0.0",
                "environment": "*",
                "entrypoints": {"main": ["com.example.smokefabric2612.SmokeFabric2612Mod"]},
                "depends": {"fabricloader": ">=0.19.0", "minecraft": "~26.1.2", "java": ">=25", "fabric-api": "*"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric2612Mod.java").write_text(
        """package com.example.smokefabric2612;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;
public class SmokeFabric2612Mod implements ModInitializer {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("smokefabric2612", "ping");
    @Override public void onInitialize() {
        if (ID.getPath().isEmpty()) throw new IllegalStateException("empty");
    }
}
""",
        encoding="utf-8",
    )


def _find_built_jars(project_dir: Path) -> list[Path]:
    libs_dir = project_dir / "build" / "libs"
    if not libs_dir.is_dir():
        return []
    return [
        p
        for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-api.jar"))
        and p.is_file()
    ]


def _class_name(data: bytes) -> str:
    """Read this_class rather than trusting the archive entry name."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("Entrypoint is not a class file")
    count = struct.unpack_from(">H", data, 8)[0]
    pool: dict[int, bytes | int] = {}
    offset, index = 10, 1
    widths = {3: 4, 4: 4, 5: 8, 6: 8, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
              15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    while index < count:
        tag = data[offset]
        offset += 1
        if tag == 1:
            length = struct.unpack_from(">H", data, offset)[0]
            offset += 2
            pool[index] = data[offset:offset + length]
            offset += length
        elif tag == 7:
            pool[index] = struct.unpack_from(">H", data, offset)[0]
            offset += 2
        else:
            offset += widths[tag]
        index += 2 if tag in (5, 6) else 1
    this_class = struct.unpack_from(">H", data, offset + 2)[0]
    name_index = pool[this_class]
    if not isinstance(name_index, int) or len(data) < offset + 14:
        raise ValueError("Invalid entrypoint class")
    name = pool[name_index]
    if not isinstance(name, bytes):
        raise ValueError("Invalid entrypoint name")
    return name.decode("utf-8")


def _payload_identity(source: Path, ported: Path) -> tuple[str, dict, set[str]]:
    def descriptor(root: Path) -> dict:
        return json.loads((root / "src/main/resources/fabric.mod.json").read_text(encoding="utf-8"))

    original, target = descriptor(source), descriptor(ported)
    props = {}
    prop_file = source / "gradle.properties"
    if prop_file.is_file():
        for line in prop_file.read_text(encoding="utf-8").splitlines():
            key, sep, value = line.partition("=")
            if sep and not key.strip().startswith(("#", "!")):
                props[key.strip()] = value.strip()
    if not original.get("id") or original.get("schemaVersion") != 1 or not original.get("entrypoints"):
        raise ValueError("Missing source Fabric loader identity")
    for key in ("schemaVersion", "id", "version", "entrypoints", "environment"):
        if original.get(key) != target.get(key):
            raise ValueError(f"Changed Fabric identity field {key}")
    version = original["version"]
    if version in ("${version}", "${mod_version}"):
        version = props["mod_version"]
    if not isinstance(version, str) or not version or "$" in version:
        raise ValueError("Unresolved archive version")
    target["version"] = version
    classes = set()
    for entries in original["entrypoints"].values():
        if not isinstance(entries, list):
            raise ValueError("Invalid Fabric entrypoints")
        for entry in entries:
            value = entry if isinstance(entry, str) else entry["value"]
            name = value.split("::", 1)[0]
            if not name or "/" in name or "${" in name or ".." in name:
                raise ValueError("Opaque entrypoint")
            classes.add(name.replace(".", "/"))
    if not classes or not target.get("depends", {}).get("minecraft"):
        raise ValueError("Missing expected class or Minecraft dependency")
    base = props.get("archives_base_name", original["id"])
    return f"{base}-{version}.jar", target, classes


def _verify_payload(jars: list[Path], identity: tuple[str, dict, set[str]]) -> None:
    expected_name, expected, classes = identity
    if len(jars) != 1 or jars[0].name != expected_name:
        raise ValueError("Expected exactly one matching mod archive")
    with zipfile.ZipFile(jars[0]) as archive:
        names = archive.namelist()
        stale = {"mods.toml", "neoforge.mods.toml", "mcmod.info", "quilt.mod.json"}
        if (names.count("fabric.mod.json") != 1 or len(set(names)) != len(names)
                or any(n.replace("\\", "/").lower().split("/")[-1] in stale
                       or (n.lower().endswith("fabric.mod.json") and n != "fabric.mod.json") for n in names)):
            raise ValueError("Missing, stale or duplicate loader descriptor")
        actual = json.loads(archive.read("fabric.mod.json"))
        if actual != expected:
            raise ValueError("Packaged Fabric descriptor differs from the ported project")
        for name in classes:
            path = name + ".class"
            if path not in names or _class_name(archive.read(path)) != name:
                raise ValueError("Missing or mismatched Fabric entrypoint class")
        if archive.testzip() is not None:
            raise ValueError("Corrupt mod archive")


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-21", type=Path, default=None)
    parser.add_argument("--java-25", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")
    jar_path = args.jar.resolve(strict=True)
    producer_sha = _sha256(jar_path)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    cli_java_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME")

    gradle_home = (
        args.gradle_home
        or (Path(os.environ["GRADLE_USER_HOME"]) if os.environ.get("GRADLE_USER_HOME", "").strip() else work / "gradle-user")
    ).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock
    if sdk_lock_raw is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk25_home, gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        subprocess.run(
            [
                _java_exe(jdk25_home),
                "-cp",
                str(input_dir / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "compileJava",
                "--no-daemon",
                "--max-workers=3",
                "--console=plain",
            ],
            cwd=str(input_dir),
            env=_gradle_env(os.environ, jdk25_home, gradle_home),
            check=True,
        )

    subprocess.run(
        [
            _java_exe(cli_java_home), "-jar", str(jar_path), "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@26.1.2", "--to", "fabric@26.2",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
        ],
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError("Port report recorded errors")
    identity = _payload_identity(input_dir, ported_dir)
    if not args.source and identity[1]["depends"]["minecraft"] != "~26.2":
        raise ValueError("Wrong target Minecraft dependency")

    subprocess.run(
        [
            _java_exe(jdk25_home),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "jar",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
        ],
        cwd=str(ported_dir),
        env=_gradle_env(os.environ, jdk25_home, gradle_home),
        check=True,
    )
    built_jars = _find_built_jars(ported_dir)
    _verify_payload(built_jars, identity)

    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(
        json.dumps(
            {
                "passed": True,
                "sdkLock": _sha256(sdk_lock),
                "producer": producer_sha,
                "targetSha256": _sha256(built_jars[0]),
                "reportSha256": _sha256(report_path),
                "report": report_path.relative_to(work).as_posix(),
                "project": ported_dir.relative_to(work).as_posix(),
                "built": [p.relative_to(work).as_posix() for p in built_jars],
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
