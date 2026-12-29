"""Component smoke runner for neoforge@1.21.1 -> forge@1.20.1 (matches standalone_release_gate.py)."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROUTE_ID = "neoforge-1.21.1-to-forge-1.20.1"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_jdk(major: str, *env_keys: str) -> Path:
    candidates: list[str] = []
    for k in env_keys:
        v = os.environ.get(k, "").strip()
        if v:
            candidates.append(v)
    for raw in candidates:
        home = Path(raw)
        rel = home / "release"
        if not rel.is_file() or not (home / "bin" / ("java.exe" if os.name == "nt" else "java")).is_file():
            continue
        for line in rel.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.startswith("JAVA_VERSION="):
                ver = line.split("=", 1)[1].strip('"').removeprefix("1.").split(".", 1)[0]
                if ver == major:
                    return home.resolve()
    raise FileNotFoundError(f"Could not locate JDK {major} from env keys {env_keys}")


def _with_locale_tool_options(env: dict[str, str]) -> None:
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    extra = "-Duser.language=en -Duser.country=US"
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} {extra}".strip()


def write_fixture(root: Path, repo_root: Path) -> None:
    root.mkdir(parents=True, exist_ok=True)
    wrapper_dir = root / "gradle/wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src = repo_root / fname
        if src.is_file():
            shutil.copy2(src, root / fname)
    shutil.copy2(repo_root / "gradle/wrapper/gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
    )
    (root / "gradle.properties").write_text(
        "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=smoke1211\nmod_name=Smoke1211\nmod_version=1.0.0\nmod_group_id=com.example.smoke1211\n",
        encoding="utf-8",
    )
    (root / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        gradlePluginPortal()\n"
        "        maven { url = 'https://maven.neoforged.net/releases' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'smoke1211'\n",
        encoding="utf-8",
    )
    (root / "build.gradle").write_text(
        """plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '2.0.140'
}
java.toolchain.languageVersion = JavaLanguageVersion.of(21)
neoForge {
    version = project.neo_version
    mods {
        smoke1211 { sourceSet sourceSets.main }
    }
}
""",
        encoding="utf-8",
    )
    meta = root / "src/main/resources/META-INF/neoforge.mods.toml"
    meta.parent.mkdir(parents=True, exist_ok=True)
    meta.write_text(
        """modLoader="javafml"
loaderVersion="[4,)"
license="MIT"
[[mods]]
modId="smoke1211"
version="1.0.0"
displayName="Smoke1211"
[[dependencies.smoke1211]]
modId="neoforge"
type="required"
versionRange="[21.1,)"
ordering="NONE"
side="BOTH"
[[dependencies.smoke1211]]
modId="minecraft"
type="required"
versionRange="[1.21.1]"
ordering="NONE"
side="BOTH"
""",
        encoding="utf-8",
    )
    (root / "src/main/resources/pack.mcmeta").write_text('{"pack":{"description":"smoke","pack_format":34}}\n', encoding="utf-8")
    recipe = root / "src/main/resources/data/smoke1211/recipe/test.json"
    recipe.parent.mkdir(parents=True, exist_ok=True)
    recipe.write_text(
        '{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"id":"minecraft:torch","count":1}}\n',
        encoding="utf-8",
    )
    src = root / "src/main/java/com/example/smoke1211/SmokeMod.java"
    src.parent.mkdir(parents=True, exist_ok=True)
    src.write_text(
        """package com.example.smoke1211;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
@Mod("smoke1211")
public class SmokeMod {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("smoke1211", "test");
    public SmokeMod(IEventBus bus) {
        NeoForge.EVENT_BUS.addListener(this::onStart);
    }
    private void onStart(ServerStartingEvent event) {}
}
""",
        encoding="utf-8",
    )


def _find_built_jars(project_dir: Path) -> list[Path]:
    libs = project_dir / "build/libs"
    if not libs.is_dir():
        return []
    return [
        p
        for p in sorted(libs.glob("*.jar"))
        if p.is_file() and not p.name.endswith(("-sources.jar", "-javadoc.jar", "-dev.jar"))
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--distribution", type=Path, required=True)
    parser.add_argument("--route", default=ROUTE_ID)
    parser.add_argument("--work", type=Path, default=None)
    parser.add_argument("--result", type=Path, default=None)
    parser.add_argument("--source", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    args = parser.parse_args(argv)
    sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
    import zip_consumer
    distribution = args.distribution.resolve(strict=True)
    cli_root = distribution.parent / "cli"
    cli = str(zip_consumer.launcher(cli_root))
    component = zip_consumer.backend(cli_root, args.route)

    if args.route != ROUTE_ID:
        raise RuntimeError(f"Unsupported route {args.route!r}; expected {ROUTE_ID!r}")

    repo_root = Path(__file__).resolve().parents[3]
    producer_sha = _sha256(distribution)
    jdk21 = _resolve_jdk("21", "MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME_21_X64", "JAVA_HOME")
    jdk17 = _resolve_jdk("17", "MODPORTER_JAVA_17_HOME", "MODPORTER_GATE_JAVA_17_HOME", "JAVA_HOME_17_X64")
    exe = "java.exe" if os.name == "nt" else "java"

    cleanup = False
    if args.work is None:
        work = Path(tempfile.mkdtemp(prefix="mp-hop2-smoke-"))
        cleanup = True
    else:
        work = args.work.resolve()
        work.mkdir(parents=True, exist_ok=True)

    try:
        src = args.source.resolve(strict=True) if args.source is not None else work / "src"
        out = work / "out"
        rep = work / "report.md"
        if args.source is None:
            write_fixture(src, repo_root)
        if out.exists():
            raise FileExistsError(out)

        env21 = os.environ.copy()
        env21["JAVA_HOME"] = str(jdk21)
        _with_locale_tool_options(env21)
        res = subprocess.run(
            [
                cli, "port",
                "--src",
                str(src),
                "--out",
                str(out),
                "--from",
                "neoforge@1.21.1",
                "--to",
                "forge@1.20.1",
                "--experimental",
                "--report",
                str(rep),
            ],
            env=env21,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=1800,
        )
        if res.returncode != 0:
            print(res.stdout)
            print(res.stderr, file=sys.stderr)
            return res.returncode

        report_text = rep.read_text(encoding="utf-8")
        if not all(f"**Total {m}**: 0" in report_text for m in ("errors", "skipped")):
            raise RuntimeError(f"Port report recorded errors in {rep}")

        assert (out / "src/main/resources/META-INF/mods.toml").is_file()
        assert not (out / "src/main/resources/META-INF/neoforge.mods.toml").exists()
        assert (out / "src/main/resources/data/smoke1211/recipes/test.json").is_file()
        assert '"item": "minecraft:torch"' in (out / "src/main/resources/data/smoke1211/recipes/test.json").read_text(encoding="utf-8")
        assert '"pack_format": 15' in (out / "src/main/resources/pack.mcmeta").read_text(encoding="utf-8")
        java_out = (out / "src/main/java/com/example/smoke1211/SmokeMod.java").read_text(encoding="utf-8")
        assert "MinecraftForge.EVENT_BUS" in java_out
        assert "new ResourceLocation(" in java_out

        rule_scope_script = repo_root / "scripts" / "verify_neo1211_backport_rule_scope.py"
        if rule_scope_script.is_file():
            subprocess.run(
                [
                    sys.executable,
                    "-B",
                    str(rule_scope_script),
                    "--repo",
                    str(repo_root),
                    "--jar",
                    str(component),
                    "--upstream",
                    str(src),
                    "--converted",
                    str(out),
                ],
                check=True,
                timeout=300,
            )

        # Build the converted Forge 1.20.1 fixture on JDK 17 to satisfy standalone_release_gate.py.
        env17 = os.environ.copy()
        env17["JAVA_HOME"] = str(jdk17)
        env17["PATH"] = f"{jdk17 / 'bin'}{os.pathsep}{env17.get('PATH', '')}"
        _with_locale_tool_options(env17)
        offline_args: list[str] = []
        if args.gradle_home is not None:
            env17["GRADLE_USER_HOME"] = str(args.gradle_home.resolve(strict=True))
            offline_args.append("--offline")
        elif os.getenv("MODPORTER_SMOKE_OFFLINE") == "1":
            offline_args.append("--offline")
        subprocess.run(
            [
                str(jdk17 / "bin" / exe),
                "-Xmx2g",
                "-cp",
                str(out / "gradle/wrapper/gradle-wrapper.jar"),
                "org.gradle.wrapper.GradleWrapperMain",
                "jar",
                "--no-daemon",
                *offline_args,
                "--max-workers=3",
                "--console=plain",
            ],
            cwd=str(out),
            env=env17,
            check=True,
            timeout=1800,
        )
        built_jars = _find_built_jars(out)
        if not built_jars:
            raise RuntimeError(f"No built JAR in {out / 'build' / 'libs'}")
        for b in built_jars:
            if not zipfile.is_zipfile(b):
                raise RuntimeError(f"Invalid JAR: {b}")

        receipt = {
            "smoke": ROUTE_ID,
            "passed": True,
            "producer": producer_sha,
            "report": rep.relative_to(work).as_posix(),
            "project": out.relative_to(work).as_posix(),
            "built": [p.relative_to(work).as_posix() for p in built_jars],
        }
        if args.result is not None:
            args.result.parent.mkdir(parents=True, exist_ok=True)
            args.result.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(receipt))
        return 0
    finally:
        if cleanup and work.exists():
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
