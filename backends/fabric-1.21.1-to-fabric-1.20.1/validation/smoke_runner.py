"""Component smoke runner for the fabric-1.21.1-to-fabric-1.20.1 route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

ROUTE_ID = "fabric-1.21.1-to-fabric-1.20.1"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric1211"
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
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.7.0-bin.zip\n"
        "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n"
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
        "rootProject.name = 'smokefabric1211'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.21.1\n"
        "yarn_mappings=1.21.1+build.3\n"
        "loader_version=0.18.4\n"
        "fabric_version=0.116.7+1.21.1\n"
        "maven_group=com.example.smokefabric1211\n"
        "archives_base_name=smokefabric1211\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom-remap' version '1.18.2'
}
repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
    withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository).configureEach { repo ->
        if (repo.url?.host == 'maven.fabricmc.net') {
            repo.content {
                includeGroupByRegex 'net\\\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }
        }
    }
}
java.sourceCompatibility = JavaVersion.VERSION_21
java.targetCompatibility = JavaVersion.VERSION_21
group = project.maven_group
base { archivesName = project.archives_base_name }
version = project.mod_version
dependencies {
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:${project.fabric_version}"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 21
}
""",
        encoding="utf-8",
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric1211",
                "version": "1.0.0",
                "environment": "*",
                "entrypoints": {"main": ["com.example.smokefabric1211.SmokeFabric1211Mod"]},
                "depends": {"fabricloader": ">=0.18.4", "minecraft": "~1.21.1", "java": ">=21", "fabric-api": "*"},
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (res_dir / "pack.mcmeta").write_text(
        json.dumps({"pack": {"description": "Smoke", "pack_format": 48, "supported_formats": {"min_inclusive": 34, "max_inclusive": 48}}}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabric1211Mod.java").write_text(
        """package com.example.smokefabric1211;
import net.fabricmc.api.ModInitializer;
import net.minecraft.component.type.FoodComponent;
import net.minecraft.text.PlainTextContent;
import net.minecraft.util.Identifier;
public class SmokeFabric1211Mod implements ModInitializer {
    public static final Identifier ID = Identifier.of("smokefabric1211", "ping");
    public Object emptyContent() { return PlainTextContent.EMPTY; }
    public int foodHunger(FoodComponent food) {
        return food != null && food.canAlwaysEat() ? food.nutrition() : 0;
    }
    @Override public void onInitialize() {
        if (ID.getPath().isEmpty()) throw new IllegalStateException("empty");
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "UnrelatedSymbolsGuard.java").write_text(
        """package com.example.smokefabric1211;

import java.util.Map;
import net.minecraft.util.Identifier;

public class UnrelatedSymbolsGuard {
    static class Identifier {
        static Identifier of(String ns, String p) { return new Identifier(); }
    }

    // Identifier.of("comment", "ignored")
    public Identifier userScoped() {
        return Identifier.of("user", "id");
    }

    public String resolveLabel(Map<String, String> labels) {
        return labels.getOrDefault("key", "PlainTextContent.EMPTY");
    }

    public net.minecraft.util.Identifier realMcId() {
        return net.minecraft.util.Identifier.of("smokefabric1211", "guard");
    }
}
""",
        encoding="utf-8",
    )


def _payload_contract(source: Path) -> dict:
    descriptor = source / "src/main/resources/fabric.mod.json"
    if descriptor.is_symlink() or not descriptor.resolve(strict=True).is_relative_to(source.resolve()):
        raise RuntimeError("Invalid Fabric source descriptor")
    doc = json.loads(descriptor.read_text(encoding="utf-8"))
    mod_id = doc["id"]
    if not isinstance(mod_id, str) or not mod_id or "$" in mod_id:
        raise RuntimeError("Expected a literal Fabric mod identity")
    classes = set()
    entrypoints = doc.get("entrypoints", {})
    for entries in entrypoints.values():
        if not isinstance(entries, list):
            raise RuntimeError("Invalid Fabric entrypoints")
        for entry in entries:
            if isinstance(entry, dict):
                if entry.get("adapter", "default") != "default":
                    raise RuntimeError("Unsupported entrypoint adapter")
                entry = entry["value"]
            name = entry.split("::", 1)[0]
            if not name or any(not part.replace("$", "_").isidentifier() for part in name.split(".")):
                raise RuntimeError("Unresolved Fabric entrypoint")
            classes.add(name.replace(".", "/") + ".class")
    configs = {}
    for definition in doc.get("mixins", []):
        name = definition if isinstance(definition, str) else definition["config"]
        if name.startswith("/") or "\\" in name or ":" in name or ".." in name.split("/"):
            raise RuntimeError("Unsafe mixin path")
        candidates = [source / "src" / scope / "resources" / name for scope in ("main", "client")]
        matches = [f for f in candidates if f.is_file() and f.resolve().is_relative_to(source.resolve())]
        if len(matches) != 1:
            raise RuntimeError("Missing or ambiguous source mixin")
        config = json.loads(matches[0].read_text(encoding="utf-8"))
        configs[name] = {k: config.get(k) for k in ("package", "mixins", "client", "server")}
        for kind in ("mixins", "client", "server"):
            for member in config.get(kind, []):
                classes.add((config["package"] + "." + member).replace(".", "/") + ".class")
    if not classes:
        raise RuntimeError("No source-bound entrypoint or mixin class to verify")
    return dict(id=mod_id, entrypoints=entrypoints, classes=sorted(classes), configs=configs,
                mixins=doc.get("mixins", []), environment=doc.get("environment", "*"))


def _verify_payload(jar: Path, contract: dict) -> None:
    with zipfile.ZipFile(jar) as archive:
        names = archive.namelist()
        if len(set(names)) != len(names) or "fabric.mod.json" not in names or archive.testzip() is not None:
            raise RuntimeError("Missing, duplicate or damaged Fabric payload")
        if {"META-INF/mods.toml", "META-INF/neoforge.mods.toml", "quilt.mod.json"}.intersection(names):
            raise RuntimeError("Unexpected loader descriptor")
        metadata = json.loads(archive.read("fabric.mod.json"))
        for key, default in (("id", None), ("entrypoints", {}), ("mixins", []), ("environment", "*")):
            if metadata.get(key, default) != contract[key]:
                raise RuntimeError(f"Fabric payload changed {key}")
        for path, expected in contract["configs"].items():
            if path not in names:
                raise RuntimeError(f"Missing Fabric mixin config {path}")
            config = json.loads(archive.read(path))
            if any(config.get(k) != v for k, v in expected.items()):
                raise RuntimeError("Fabric mixin payload changed")
        for path in contract["classes"]:
            if path not in names or not archive.read(path).startswith(b"\xca\xfe\xba\xbe"):
                raise RuntimeError(f"Missing or invalid Fabric class {path}")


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


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _verify_guard_preserved(guard_path: Path) -> None:
    text = guard_path.read_text(encoding="utf-8")
    for needle in (
        '// Identifier.of("comment", "ignored")',
        'return Identifier.of("user", "id");',
        'labels.getOrDefault("key", "PlainTextContent.EMPTY")',
        'new net.minecraft.util.Identifier("smokefabric1211", "guard")',
    ):
        if needle not in text:
            raise RuntimeError(f"UnrelatedSymbolsGuard was altered or missing {needle!r}:\n{text}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=None)
    parser.add_argument("--components-zip", type=Path, default=None)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path, default=None)
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--java-21", type=Path, default=None)
    parser.add_argument("--java-25", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")
    if (args.jar is None) == (args.components_zip is None):
        raise RuntimeError("Specify exactly one of --components-zip or --jar")
    producer_artifact = (args.components_zip or args.jar).resolve(strict=True)
    producer_sha = _sha256(producer_artifact)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    jdk17_home = _resolve_java_home(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME")
    jdk21_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["GRADLE_USER_HOME"])
        if os.environ.get("GRADLE_USER_HOME", "").strip()
        else work / "gradle-user"
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FABRIC1211_BACKPORT_SDK_LOCK"])
        if os.environ.get("MODPORTER_FABRIC1211_BACKPORT_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        spec = prepare_sdks(work / "sdk", repo_root, jdk17_home, jdk25_home, gradle_home)
        sdk_lock_raw = Path(spec["sdkLock"])
    sdk_lock = sdk_lock_raw.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if ported_dir.exists():
        raise FileExistsError(ported_dir)

    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)
        src_env = _gradle_env(os.environ, jdk25_home, gradle_home)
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
            env=src_env,
            check=True,
        )

    contract = _payload_contract(input_dir)
    cli_env = os.environ.copy()
    cli_env["JAVA_HOME"] = str(jdk21_home)
    cli_env["PATH"] = f"{jdk21_home / 'bin'}{os.pathsep}{cli_env.get('PATH', '')}"
    if args.components_zip is not None:
        cli_dir = work / "cli-dist"
        if cli_dir.exists():
            shutil.rmtree(cli_dir)
        with zipfile.ZipFile(producer_artifact) as zf:
            zf.extractall(cli_dir)
        launcher = cli_dir / ("modporter.cmd" if os.name == "nt" else "modporter")
        if os.name != "nt":
            launcher.chmod(0o755)
        cli_cmd = [str(launcher)]
    else:
        cli_cmd = [_java_exe(jdk21_home), "-jar", str(producer_artifact)]
    subprocess.run(
        [
            *cli_cmd, "port",
            "--src", str(input_dir), "--out", str(ported_dir),
            "--from", "fabric@1.21.1", "--to", "fabric@1.20.1",
            "--experimental", "--offline", "--sdk-lock", str(sdk_lock),
            "--report", str(report_path),
        ],
        env=cli_env,
        check=True,
    )
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    if not args.source:
        _verify_guard_preserved(
            ported_dir / "src/main/java/com/example/smokefabric1211/UnrelatedSymbolsGuard.java"
        )

    # Target Fabric 1.20.1 (Gradle 8.10.2 + fabric-loom 1.8.13 + Java 17)
    tgt_env = _gradle_env(os.environ, jdk17_home, gradle_home)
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
        env=tgt_env,
        check=True,
    )
    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError("No built JAR produced")
    if len(built_jars) != 1:
        raise RuntimeError("Ambiguous production archive")
    _verify_payload(built_jars[0], contract)
    for b in built_jars:
        if not zipfile.is_zipfile(b):
            raise RuntimeError(f"Invalid JAR: {b}")
    if not args.source:
        with zipfile.ZipFile(built_jars[0]) as zf:
            names = set(zf.namelist())
            for req in (
                "com/example/smokefabric1211/SmokeFabric1211Mod.class",
                "com/example/smokefabric1211/UnrelatedSymbolsGuard.class",
                "com/example/smokefabric1211/UnrelatedSymbolsGuard$Identifier.class",
            ):
                if req not in names:
                    raise RuntimeError(f"Built JAR {built_jars[0]} missing expected class {req}")

    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(
        json.dumps(
            {
                "passed": True,
                "payload": contract,
                "artifactSha256": _sha256(built_jars[0]),
                "fixtureOnlyChecks": "skipped (supplied source)" if args.source else "passed",
                "sdkLock": _sha256(sdk_lock),
                "producer": producer_sha,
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
