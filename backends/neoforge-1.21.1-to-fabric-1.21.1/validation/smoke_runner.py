"""Component smoke runner for the neoforge-1.21.1-to-fabric-1.21.1 route."""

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

ROUTE_ID = "neoforge-1.21.1-to-fabric-1.21.1"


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
    return str(home / "bin" / ("java.exe" if os.name == "nt" else "java"))


def _with_en_us_locale(base_env: dict[str, str]) -> dict[str, str]:
    env = dict(base_env)
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    parts = existing.split() if existing else []
    for flag in ("-Duser.language=en", "-Duser.country=US"):
        if flag not in parts:
            parts.append(flag)
    env["JAVA_TOOL_OPTIONS"] = " ".join(parts)
    return env


def _gradle_env(base_env: dict[str, str], jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = _with_en_us_locale(base_env)
    env["JAVA_HOME"] = str(jdk_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    return env


def _write_smoke_fixture(src_dir: Path, repo_root: Path) -> None:
    if src_dir.exists():
        raise FileExistsError(src_dir)
    pkg = src_dir / "src/main/java/com/example/smokeneo2fabric"
    meta = src_dir / "src/main/resources/META-INF"
    pkg.mkdir(parents=True, exist_ok=True)
    meta.mkdir(parents=True, exist_ok=True)

    wrapper_dir = src_dir / "gradle/wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src_script = repo_root / fname
        if src_script.is_file():
            shutil.copy2(src_script, src_dir / fname)
    shutil.copy2(repo_root / "gradle/wrapper/gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (src_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smokeneo2fabric'\n",
        encoding="utf-8",
    )
    (src_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n"
        "mod_id=smokeneo2fabric\n"
        "mod_version=1.0.0\n"
        "mod_group_id=com.example.smokeneo2fabric\n"
        "neo_version=21.1.230\n"
        "minecraft_version=1.21.1\n",
        encoding="utf-8",
    )
    (src_dir / "build.gradle").write_text(
        """plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '2.0.140'
}
neoForge {
    version = project.neo_version
}
java.toolchain.languageVersion = JavaLanguageVersion.of(21)
""",
        encoding="utf-8",
    )
    (meta / "neoforge.mods.toml").write_text(
        'modLoader="javafml"\n'
        'loaderVersion="[4,)"\n'
        'license="MIT"\n\n'
        '[[mods]]\n'
        'modId="smokeneo2fabric"\n'
        'version="${mod_version}"\n'
        'displayName="Smoke Neo2Fabric"\n'
        'authors="ModPorter"\n'
        'description="Synthetic smoke mod"\n',
        encoding="utf-8",
    )
    (pkg / "SmokeNeoMod.java").write_text(
        """package com.example.smokeneo2fabric;

import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod("smokeneo2fabric")
public class SmokeNeoMod {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("smokeneo2fabric");
    public static final DeferredItem<Item> TEST_GEM = ITEMS.register("test_gem", () -> new Item(new Item.Properties()));

    public SmokeNeoMod(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
        ModList.get().isLoaded("minecraft");
    }
}
""",
        encoding="utf-8",
    )


def _find_built_jars(project_dir: Path) -> list[Path]:
    libs_dir = project_dir / "build/libs"
    if not libs_dir.is_dir():
        return []
    return [
        p
        for p in sorted(libs_dir.glob("*.jar"))
        if not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar", "-api.jar"))
        and p.is_file()
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    producer_group = parser.add_mutually_exclusive_group(required=True)
    producer_group.add_argument("--jar", type=Path, default=None)
    producer_group.add_argument("--components-zip", type=Path, default=None)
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

    producer_path = (args.components_zip or args.jar).resolve(strict=True)
    producer_sha = _sha256(producer_path)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    repo_root = Path(__file__).resolve().parents[3]

    jdk21 = _resolve_java_home(args.java_21, "MODPORTER_GATE_JAVA_21_HOME", "MODPORTER_JAVA_21_HOME", "JAVA_HOME")
    jdk25 = _resolve_java_home(args.java_25, "MODPORTER_GATE_JAVA_25_HOME", "MODPORTER_JAVA_25_HOME")
    gradle_home = (args.gradle_home or Path(os.environ.get("GRADLE_USER_HOME", str(work / "gradle-user")))).resolve()
    gradle_home.mkdir(parents=True, exist_ok=True)

    sdk_lock = args.sdk_lock
    if sdk_lock is None:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        from prepare_sdk import prepare_sdks

        sdk_lock = Path(prepare_sdks(work / "sdk", repo_root, jdk21, jdk25, gradle_home)["sdkLock"])
    sdk_lock = sdk_lock.resolve(strict=True)

    input_dir = args.source.resolve(strict=True) if args.source else work / "input-smoke"
    ported_dir = work / "ported"
    report_path = work / "report.md"
    if not args.source:
        _write_smoke_fixture(input_dir, repo_root)

    port_env = _with_en_us_locale(dict(os.environ))
    port_env["JAVA_HOME"] = str(jdk21)
    port_env["PATH"] = f"{jdk21 / 'bin'}{os.pathsep}{port_env.get('PATH', '')}"
    if args.components_zip is not None:
        cli_dir = work / "components-cli"
        if cli_dir.exists():
            shutil.rmtree(cli_dir)
        cli_dir.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(producer_path) as zf:
            zf.extractall(cli_dir)
        launcher = cli_dir / ("modporter.cmd" if os.name == "nt" else "modporter")
        if os.name != "nt":
            launcher.chmod(0o755)
        cli_cmd = [str(launcher)]
    else:
        cli_cmd = [_java_exe(jdk21), "-jar", str(producer_path)]

    subprocess.run(
        cli_cmd
        + [
            "port",
            "--src",
            str(input_dir),
            "--out",
            str(ported_dir),
            "--from",
            "neoforge@1.21.1",
            "--to",
            "fabric@1.21.1",
            "--experimental",
            "--offline",
            "--sdk-lock",
            str(sdk_lock),
            "--report",
            str(report_path),
        ],
        env=port_env,
        check=True,
    )

    tgt_env = _gradle_env(os.environ, jdk25, gradle_home)
    subprocess.run(
        [
            _java_exe(jdk25),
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
    if not built_jars or not zipfile.is_zipfile(built_jars[0]):
        raise RuntimeError(f"No valid built Fabric JAR in {ported_dir / 'build/libs'}")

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
