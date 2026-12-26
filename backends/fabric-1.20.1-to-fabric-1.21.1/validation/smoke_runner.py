"""Component smoke runner for the fabric-1.20.1-to-fabric-1.21.1 route."""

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

ROUTE_ID = "fabric-1.20.1-to-fabric-1.21.1"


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
    pkg_dir = src_dir / "src" / "main" / "java" / "com" / "example" / "smokefabric1201"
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
        "rootProject.name = 'smokefabric1201'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "minecraft_version=1.20.1\n"
        "yarn_mappings=1.20.1+build.10\n"
        "loader_version=0.16.10\n"
        "fabric_version=0.92.6+1.20.1\n"
        "maven_group=com.example.smokefabric1201\n"
        "archives_base_name=smokefabric1201\n"
        "mod_version=1.0.0\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'fabric-loom' version '1.8.13'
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
    )
    (res_dir / "fabric.mod.json").write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "id": "smokefabric1201",
                "version": "1.0.0",
                "name": "Smoke Fabric 1.20.1",
                "environment": "*",
                "entrypoints": {
                    "main": ["com.example.smokefabric1201.SmokeFabricMod"]
                },
                "depends": {
                    "fabricloader": ">=0.16.10",
                    "fabric-api": "*",
                },
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (pkg_dir / "SmokeFabricMod.java").write_text(
        """package com.example.smokefabric1201;

import net.fabricmc.api.ModInitializer;
import net.minecraft.util.Identifier;

public class SmokeFabricMod implements ModInitializer {
    public static final Identifier CHANNEL = new Identifier("smokefabric1201", "ping");

    @Override
    public void onInitialize() {
        if (CHANNEL.getPath().isEmpty()) {
            throw new IllegalStateException("empty path");
        }
    }
}
""",
        encoding="utf-8",
    )
    (pkg_dir / "UnrelatedSymbolsGuard.java").write_text(
        """package com.example.smokefabric1201;

import java.util.Map;
import net.minecraft.util.Identifier;

public class UnrelatedSymbolsGuard {
    public static final Identifier ID = new Identifier("smokefabric1201", "guard");

    // getText()
    public String getWorld() {
        return "getWorld(";
    }

    public String resolveLabel(Map<String, String> labels) {
        return labels.getOrDefault("key", "getText()");
    }
}
""",
        encoding="utf-8",
    )
    controls_dir = src_dir / "src" / "main" / "java" / "controls"
    controls_dir.mkdir(parents=True, exist_ok=True)
    (controls_dir / "QualifiedIdentifierControl.java").write_text(
        """package controls;

public class QualifiedIdentifierControl {
    // new net.minecraft.util.Identifier("comment:ignored")
    public net.minecraft.util.Identifier createQualified() {
        return new net.minecraft.util.Identifier("abc:xyz");
    }

    public net.minecraft.util.Identifier createQualifiedPair() {
        return new net.minecraft.util.Identifier("abc", "xyz");
    }

    public String literalGuard() {
        return "new net.minecraft.util.Identifier(\\"abc:xyz\\")";
    }

    public Object emptyTextContent() {
        return net.minecraft.text.TextContent.EMPTY;
    }

    public boolean checkTooltipContext(net.minecraft.client.item.TooltipContext ctx) {
        return ctx.isAdvanced();
    }

    public net.minecraft.client.item.TooltipData passTooltipData(net.minecraft.client.item.TooltipData data) {
        return data;
    }
}
""",
        encoding="utf-8",
    )
    (controls_dir / "ShadowedIdentifierControl.java").write_text(
        """package controls;

import net.minecraft.client.item.TooltipContext;
import net.minecraft.item.FoodComponent;
import net.minecraft.util.Identifier;

public class ShadowedIdentifierControl {
    // new Identifier("comment:ignored")
    static class Identifier {
        final String raw;

        Identifier(String s) {
            this.raw = s;
        }
    }

    static class TooltipContext {
        boolean isAdvanced() {
            return true;
        }
    }

    static class FoodComponent {
        boolean isAlwaysEdible() {
            return true;
        }

        int getHunger() {
            return 4;
        }
    }

    public Identifier newUserIdentifier() {
        return new Identifier("abc:xyz");
    }

    public boolean useShadowedTooltipContext(TooltipContext ctx) {
        return ctx.isAdvanced();
    }

    public int useShadowedFood(FoodComponent fc) {
        return fc.isAlwaysEdible() ? fc.getHunger() : 0;
    }

    public net.minecraft.util.Identifier newRealMcIdentifier() {
        return new net.minecraft.util.Identifier("abc:xyz");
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


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = base_env.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    # Preserve JAVA_TOOL_OPTIONS (e.g. -Duser.home=... from standalone_release_gate.py)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _verify_guard_preserved(guard_path: Path) -> None:
    text = guard_path.read_text(encoding="utf-8")
    for needle in (
        'Identifier.of("smokefabric1201", "guard")',
        "// getText()",
        "public String getWorld()",
        'return "getWorld(";',
        'labels.getOrDefault("key", "getText()")',
    ):
        if needle not in text:
            raise RuntimeError(f"UnrelatedSymbolsGuard was altered or missing {needle!r}:\n{text}")


def _verify_controls_preserved(ported_dir: Path) -> None:
    qualified_path = ported_dir / "src/main/java/controls/QualifiedIdentifierControl.java"
    qtext = qualified_path.read_text(encoding="utf-8")
    for needle in (
        '// new net.minecraft.util.Identifier("comment:ignored")',
        'return net.minecraft.util.Identifier.of("abc:xyz");',
        'return net.minecraft.util.Identifier.of("abc", "xyz");',
        'return "new net.minecraft.util.Identifier(\\"abc:xyz\\")";',
        "return net.minecraft.text.PlainTextContent.EMPTY;",
        "net.minecraft.item.tooltip.TooltipType ctx",
        "net.minecraft.item.tooltip.TooltipData passTooltipData(net.minecraft.item.tooltip.TooltipData data)",
    ):
        if needle not in qtext:
            raise RuntimeError(f"QualifiedIdentifierControl missing {needle!r}:\n{qtext}")

    shadowed_path = ported_dir / "src/main/java/controls/ShadowedIdentifierControl.java"
    stext = shadowed_path.read_text(encoding="utf-8")
    for needle in (
        '// new Identifier("comment:ignored")',
        "static class Identifier {",
        "static class TooltipContext {",
        "static class FoodComponent {",
        'return new Identifier("abc:xyz");',
        "return fc.isAlwaysEdible() ? fc.getHunger() : 0;",
        'return net.minecraft.util.Identifier.of("abc:xyz");',
    ):
        if needle not in stext:
            raise RuntimeError(f"ShadowedIdentifierControl missing {needle!r}:\n{stext}")
    if 'Identifier.of("abc:xyz")' in stext.replace('net.minecraft.util.Identifier.of("abc:xyz")', ""):
        raise RuntimeError(f"ShadowedIdentifierControl corrupted user Identifier call:\n{stext}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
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

    jar_path = args.jar.resolve(strict=True)
    producer_sha = _sha256(jar_path)

    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    jdk17_home = _resolve_java_home(args.java_17, "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME")
    jdk21_home = _resolve_java_home(args.java_21, "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
    jdk25_home = _resolve_java_home(args.java_25, "MODPORTER_JAVA_25_HOME", "MODPORTER_GATE_JAVA_25_HOME")

    gradle_home_raw = args.gradle_home or (
        Path(os.environ["MODPORTER_FABRIC1211_GRADLE_HOME"])
        if os.environ.get("MODPORTER_FABRIC1211_GRADLE_HOME", "").strip()
        else (
            Path(os.environ["GRADLE_USER_HOME"])
            if os.environ.get("GRADLE_USER_HOME", "").strip()
            else work / "gradle-user"
        )
    )
    gradle_home = gradle_home_raw.resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock_raw = args.sdk_lock or (
        Path(os.environ["MODPORTER_FABRIC1211_SDK_LOCK"])
        if os.environ.get("MODPORTER_FABRIC1211_SDK_LOCK", "").strip()
        else None
    )
    if sdk_lock_raw is None:
        # Clean-environment cold-start: bootstrap pinned public SDKs directly under --work/sdk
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
        # Verify source fixture compiles cleanly before porting
        src_env = _gradle_env(os.environ, jdk17_home, gradle_home)
        subprocess.run(
            [
                _java_exe(jdk17_home),
                "-cp",
                str(input_dir / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "compileJava",
                "--no-daemon",
                "--console=plain",
            ],
            cwd=str(input_dir),
            env=src_env,
            check=True,
        )

    port_cmd = [
        _java_exe(jdk21_home),
        "-jar",
        str(jar_path),
        "port",
        "--src",
        str(input_dir),
        "--out",
        str(ported_dir),
        "--from",
        "fabric@1.20.1",
        "--to",
        "fabric@1.21.1",
        "--experimental",
        "--offline",
        "--sdk-lock",
        str(sdk_lock),
        "--report",
        str(report_path),
    ]
    port_env = _gradle_env(os.environ, jdk21_home, gradle_home)
    subprocess.run(port_cmd, env=port_env, check=True)
    report_text = report_path.read_text(encoding="utf-8")
    if not all(f"**Total {metric}**: 0" in report_text for metric in ("errors", "skipped")):
        raise RuntimeError(f"Port report recorded errors in {report_path}")

    if not args.source:
        _verify_guard_preserved(
            ported_dir / "src/main/java/com/example/smokefabric1201/UnrelatedSymbolsGuard.java"
        )
        _verify_controls_preserved(ported_dir)

    # Loom 1.18.2 + Gradle 9.7.0 requires JDK 25 host JVM targeting Java 21 bytecode (options.release = 21)
    tgt_env = _gradle_env(os.environ, jdk25_home, gradle_home)
    build_cmd = [
        _java_exe(jdk25_home),
        "-cp",
        str(ported_dir / "gradle/wrapper/gradle-wrapper.jar"),
        "org.gradle.wrapper.GradleWrapperMain",
        "remapJar",
        "--no-daemon",
        "--console=plain",
    ]
    subprocess.run(build_cmd, cwd=str(ported_dir), env=tgt_env, check=True)

    built_jars = _find_built_jars(ported_dir)
    if not built_jars:
        raise RuntimeError(f"No built production JAR produced in {ported_dir / 'build' / 'libs'}")
    for built in built_jars:
        if not zipfile.is_zipfile(built):
            raise RuntimeError(f"Built artifact is not a valid ZIP archive: {built}")
    if not args.source:
        with zipfile.ZipFile(built_jars[0]) as zf:
            names = set(zf.namelist())
            for req in (
                "com/example/smokefabric1201/SmokeFabricMod.class",
                "com/example/smokefabric1201/UnrelatedSymbolsGuard.class",
                "controls/QualifiedIdentifierControl.class",
                "controls/ShadowedIdentifierControl.class",
                "controls/ShadowedIdentifierControl$Identifier.class",
            ):
                if req not in names:
                    raise RuntimeError(f"Built JAR {built_jars[0]} missing expected class {req}")

    result_payload = {
        "passed": True,
        "sdkLock": _sha256(sdk_lock),
        "producer": producer_sha,
        "report": report_path.relative_to(work).as_posix(),
        "project": ported_dir.relative_to(work).as_posix(),
        "built": [p.relative_to(work).as_posix() for p in built_jars],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result_payload, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
