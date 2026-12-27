"""Component smoke runner for the fabric-1.19.2-to-fabric-1.18.2 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE_ID = "fabric-1.19.2-to-fabric-1.18.2"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric1192"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
        newline="\n",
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
        "rootProject.name = 'smokefabric1192'\n",
        encoding="utf-8",
        newline="\n",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.19.2\n"
        "yarn_mappings=1.19.2+build.28\n"
        "loader_version=0.16.10\n"
        "fabric_version=0.77.0+1.19.2\n"
        "maven_group=com.example.smokefabric1192\n"
        "archives_base_name=smokefabric1192\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
        newline="\n",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'fabric-loom' version '1.8.13'
}

repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
}

sourceCompatibility = JavaVersion.VERSION_17
targetCompatibility = JavaVersion.VERSION_17
group = project.maven_group
archivesBaseName = project.archives_base_name
version = project.mod_version

dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:${project.fabric_version}"
}

tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 17
}
""",
        encoding="utf-8",
        newline="\n",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric1192",
                "version": "1.0.0",
                "name": "Smoke Fabric 1.19.2",
                "environment": "*",
                "entrypoints": {
                    "main": ["com.example.smokefabric1192.SmokeFabric1192Mod"]
                },
                "depends": {
                    "fabricloader": ">=0.16.10",
                    "minecraft": "~1.19.2",
                    "fabric-api": "*",
                },
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
        newline="\n",
    )
    (pkg_dir / "SmokeFabric1192Mod.java").write_text(
        """package com.example.smokefabric1192;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.command.CommandManager;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.dimension.DimensionType;

public class SmokeFabric1192Mod implements ModInitializer {
    public static final Identifier ID = new Identifier("smokefabric1192", "item");

    public Text greeting() {
        Text literal = Text.literal("hello");
        Text translated = Text.translatable("item.smokefabric1192.item");
        Text blank = Text.empty();
        Random rng = Random.create(42L);
        return rng.nextBoolean() ? literal.copyContentOnly() : (blank.getString().isEmpty() ? translated : blank);
    }

    public int dimensionSpan(DimensionType type) {
        return type.height() + type.minY();
    }

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            if (environment.dedicated) {
                dispatcher.register(CommandManager.literal("smoke1192ping").executes(ctx -> {
                    ctx.getSource().sendFeedback(greeting(), false);
                    return 1;
                }));
            }
        });
    }
}
""",
        encoding="utf-8",
        newline="\n",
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


def _read_descriptor(root: Path) -> dict:
    path = root / "src/main/resources/fabric.mod.json"
    if not path.is_file():
        raise ValueError("Missing source Fabric descriptor")
    descriptor = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(descriptor, dict) or descriptor.get("schemaVersion") != 1:
        raise ValueError("Expected a Fabric schema 1 descriptor")
    return descriptor


def _archive_contract(source: Path, ported: Path) -> tuple[str, dict, set[str]]:
    original = _read_descriptor(source)
    target = _read_descriptor(ported)
    for key in ("id", "version", "entrypoints"):
        if not original.get(key) or original[key] != target.get(key):
            raise ValueError(f"Missing or changed Fabric {key}")
    props = {}
    properties = source / "gradle.properties"
    if properties.is_file():
        for line in properties.read_text(encoding="utf-8").splitlines():
            key, sep, value = line.partition("=")
            if sep:
                props[key.strip()] = value.strip()
    version = original["version"]
    if version in ("${version}", "${mod_version}"):
        version = props.get("mod_version") or props.get("version")
    base = props.get("archives_base_name") or props.get("archivesBaseName")
    if not base or not version or any("$" in value for value in (version, base)):
        raise ValueError("Unproved archive name or version")
    target["version"] = version
    expected = original.get("depends", {}).get("minecraft")
    if isinstance(expected, list) and len(expected) == 1:
        expected = expected[0]
    if expected in ("1.19.2", "=1.19.2", "~1.19.2"):
        expected = expected.removesuffix("1.19.2") + "1.18.2"
    if not expected or target.get("depends", {}).get("minecraft") != expected:
        raise ValueError("Missing or stale Minecraft dependency")
    classes = set()
    entries = original["entrypoints"]
    if not isinstance(entries, dict) or not any(entries.get(key) for key in ("main", "client", "server")):
        raise ValueError("No runtime entrypoint")
    for group in entries.values():
        if not isinstance(group, list):
            raise ValueError("Invalid entrypoint group")
        for entry in group:
            value = entry.get("value") if isinstance(entry, dict) else entry
            if not isinstance(value, str) or not re.fullmatch(r"[\w$]+(?:\.[\w$]+)*(?:::[\w$]+)?", value):
                raise ValueError("Unproved entrypoint class")
            classes.add(value.split("::")[0].replace(".", "/") + ".class")
    return f"{base}-{version}.jar", target, classes


def _class_identity(data: bytes) -> bytes:
    """Read this_class, not an arbitrary string or reference to the expected class."""
    offset = 0

    def take(size: int) -> bytes:
        nonlocal offset
        offset += size
        if offset > len(data):
            raise ValueError("Truncated classfile")
        return data[offset - size:offset]

    def u2() -> int:
        return int.from_bytes(take(2), "big")

    if take(4) != b"\xca\xfe\xba\xbe":
        raise ValueError("Invalid entrypoint classfile")
    u2()  # minor
    if not 45 <= u2() <= 61:
        raise ValueError("Entrypoint requires a different Java release")
    count = u2()
    strings, classes = {}, {}
    sizes = {3: 4, 4: 4, 5: 8, 6: 8, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
             15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    index = 1
    while index < count:
        tag = take(1)[0]
        if tag == 1:
            strings[index] = take(u2())
        elif tag == 7:
            classes[index] = u2()
        elif tag in sizes:
            take(sizes[tag])
        else:
            raise ValueError("Invalid classfile constant")
        index += 2 if tag in (5, 6) else 1
    u2()  # access flags
    name_index = classes.get(u2())
    take(10)  # at least superclass and four table counts
    if name_index not in strings:
        raise ValueError("Invalid entrypoint identity")
    return strings[name_index]


def _verify_archive(built: Path, contract: tuple[str, dict, set[str]]) -> None:
    filename, descriptor, classes = contract
    if built.name != filename:
        raise ValueError("Unexpected production archive identity")
    with zipfile.ZipFile(built) as jar:
        names = jar.namelist()
        if len(names) != len(set(names)) or "fabric.mod.json" not in names or jar.testzip() is not None:
            raise ValueError("Missing, duplicate or corrupt archive members")
        stale = {"mods.toml", "neoforge.mods.toml", "quilt.mod.json", "mcmod.info", "fabric.mod.json"}
        if any(name != "fabric.mod.json" and name.replace("\\", "/").split("/")[-1].lower() in stale for name in names):
            raise ValueError("Unexpected secondary loader descriptor")
        actual = json.loads(jar.read("fabric.mod.json"))
        if not isinstance(actual, dict) or any(actual.get(key) != descriptor[key] for key in
                                              ("schemaVersion", "id", "version", "entrypoints", "depends")):
            raise ValueError("Packaged Fabric metadata does not match the migration")
        for name in classes:
            if name not in names:
                raise ValueError("Missing entrypoint class")
            if _class_identity(jar.read(name)) != name.removesuffix(".class").encode():
                raise ValueError("Invalid or misnamed entrypoint class")


def _cli_env(base_env: dict[str, str]) -> dict[str, str]:
    env = base_env.copy()
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = _cli_env(base_env)
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    return env


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--java-21", type=Path, default=None)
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

    jdk17_home = _resolve_java_home(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME")
    jdk21_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    gradle_home = (args.gradle_home or Path(os.environ.get("GRADLE_USER_HOME", str(work / "gradle-user")))).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock
    if sdk_lock_raw is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk17_home, gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        env17 = _gradle_env(os.environ, jdk17_home, gradle_home)
        subprocess.run(
            [
                _java_exe(jdk17_home),
                "-cp",
                str(input_dir / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "compileJava",
                "--no-daemon",
                "--max-workers=3",
                "--console=plain",
            ],
            cwd=str(input_dir),
            env=env17,
            check=True,
        )

    subprocess.run(
        [
            _java_exe(jdk21_home),
            "-jar",
            str(jar_path),
            "port",
            "--src",
            str(input_dir),
            "--out",
            str(ported_dir),
            "--from",
            "fabric@1.19.2",
            "--to",
            "fabric@1.18.2",
            "--experimental",
            "--offline",
            "--sdk-lock",
            str(sdk_lock),
            "--report",
            str(report_path),
        ],
        env=_cli_env(os.environ),
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError("Port report recorded errors or skipped inputs")

    contract = _archive_contract(input_dir, ported_dir)
    env17 = _gradle_env(os.environ, jdk17_home, gradle_home)
    subprocess.run(
        [
            _java_exe(jdk17_home),
            "-cp",
            str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "remapJar",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
        ],
        cwd=str(ported_dir),
        env=env17,
        check=True,
    )

    built_jars = _find_built_jars(ported_dir)
    if len(built_jars) != 1:
        raise RuntimeError("Expected exactly one production archive")
    _verify_archive(built_jars[0], contract)

    result_payload = {
        "passed": True,
        "sdkLock": _sha256(sdk_lock),
        "producer": producer_sha,
        "report": report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
        "archiveSha256": _sha256(built_jars[0]),
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_payload, indent=2) + "\n", encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
