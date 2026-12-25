"""Self-contained, pinned SDK bootstrapper for fabric-1.21.1-to-neoforge-1.21.1.

Downloads only from official public Mojang, Fabric Maven, NeoForged Maven, and Gradle URLs,
verifies SHA-256 checksums, exports Yarn-mapped Fabric 1.21.1 and Mojang-mapped NeoForge 1.21.1
SDK JARs (plus pinned Intermediary/Yarn/Mojang mapping files), and writes sdk-lock.json.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import zipfile

UA = "ModPorter-Fabric2Neo-SDK/1.0"
ROUTE_ID = "fabric-1.21.1-to-neoforge-1.21.1"
MOJANG_MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

GRADLE_970_URL = "https://services.gradle.org/distributions/gradle-9.7.0-bin.zip"
GRADLE_970_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
GRADLE_8144_URL = "https://services.gradle.org/distributions/gradle-8.14.4-bin.zip"
GRADLE_8144_SHA256 = "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d"

MOJANG_MAPPINGS_1211_SHA256 = "140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec"

PINNED_SOURCE_MAVEN: list[tuple[str, str, str]] = [
    (
        "fabric-loader-0.18.4.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.18.4/fabric-loader-0.18.4.jar",
        "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a",
    ),
    (
        "fabric-api-0.116.7+1.21.1.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.116.7+1.21.1/fabric-api-0.116.7+1.21.1.jar",
        "08018cc48c97415a38016a00dbd5a2c7a460ba6b7a051690a8cb3dbb5e8482a4",
    ),
    (
        "yarn-1.21.1+build.3-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/yarn/1.21.1+build.3/yarn-1.21.1+build.3-v2.jar",
        "4ec570889585cb958b7d3c9dd94ce4064b16ab797dffec152bc8486c59a4010b",
    ),
    (
        "intermediary-1.21.1-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1-v2.jar",
        "e8bd6a4c39e235ee2dc73063558610775c72a2572fa0c6b32915b149074012a6",
    ),
]


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _download_verified(url: str, dest: Path, expected_sha256: str) -> Path:
    if dest.is_file() and _sha256(dest) == expected_sha256:
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    print(f"[prepare_sdk] downloading {url} -> {dest.name}", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    tmp = dest.with_suffix(dest.suffix + ".part")
    with urllib.request.urlopen(req, timeout=180) as resp, tmp.open("wb") as out:
        shutil.copyfileobj(resp, out)
    got = _sha256(tmp)
    if got != expected_sha256:
        tmp.unlink(missing_ok=True)
        raise RuntimeError(f"SHA-256 mismatch for {url}: expected {expected_sha256}, got {got}")
    tmp.replace(dest)
    return dest


def _fetch_json(url: str) -> dict:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _copy_wrapper(repo_root: Path, ws_dir: Path, dist_url: str, dist_sha256: str | None) -> None:
    wrapper_dir = ws_dir / "gradle" / "wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src = repo_root / fname
        if src.is_file():
            shutil.copy2(src, ws_dir / fname)
    shutil.copy2(repo_root / "gradle" / "wrapper" / "gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    escaped_url = dist_url.replace("://", r"\://")
    sha_line = f"distributionSha256Sum={dist_sha256}\n" if dist_sha256 else ""
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        f"distributionUrl={escaped_url}\n"
        f"{sha_line}"
        "networkTimeout=60000\n"
        "zipStoreBase=GRADLE_USER_HOME\n"
        "zipStorePath=wrapper/dists\n",
        encoding="utf-8",
        newline="\n",
    )


def _has_entries(jar_path: Path, required: tuple[str, ...]) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names = set(zf.namelist())
            return all(entry in names for entry in required)
    except zipfile.BadZipFile:
        return False


def _export_fabric_1211_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk21_home: Path,
    gradle_home: Path,
    out_jar: Path,
) -> Path:
    markers = ("net/minecraft/util/Identifier.class", "net/minecraft/client/gui/DrawContext.class")
    if out_jar.is_file() and _has_entries(out_jar, markers):
        return out_jar
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_970_URL, GRADLE_970_SHA256)
    (ws_dir / "settings.gradle").write_text(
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
        "rootProject.name = 'sdk-export-fabric-1211'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx2G\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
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
dependencies {
    minecraft "com.mojang:minecraft:1.21.1"
    mappings "net.fabricmc:yarn:1.21.1+build.3:v2"
    modImplementation "net.fabricmc:fabric-loader:0.18.4"
    modImplementation "net.fabricmc.fabric-api:fabric-api:0.116.7+1.21.1"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 21
}
tasks.register('exportClasspathSpec') {
    dependsOn 'compileJava'
    doLast {
        def files = project.configurations.compileClasspath.files.collect { it.absolutePath }
        project.file('classpath-spec.json').setText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson([compileClasspath: files])), 'UTF-8')
    }
}
""",
        encoding="utf-8",
        newline="\n",
    )
    src_pkg = ws_dir / "src" / "main" / "java" / "modporter" / "sdk"
    src_pkg.mkdir(parents=True, exist_ok=True)
    (src_pkg / "Placeholder.java").write_text("package modporter.sdk; class Placeholder {}\n", encoding="utf-8")
    _run_gradle(ws_dir, jdk21_home, gradle_home, "exportClasspathSpec")
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))
    for raw in spec["compileClasspath"]:
        p = Path(raw)
        if p.is_file() and p.suffix == ".jar" and not p.name.startswith(("fabric-api", "fabric-loader", "yarn-", "intermediary-")):
            if _has_entries(p, markers):
                out_jar.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(p, out_jar)
                return out_jar
    raise RuntimeError(f"Could not locate Fabric 1.21.1 Yarn JAR with markers {markers}")


def _export_neoforge_1211_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk21_home: Path,
    gradle_home: Path,
    out_jar: Path,
    jars_dir: Path,
) -> tuple[Path, list[Path]]:
    markers = ("net/minecraft/resources/ResourceLocation.class", "net/neoforged/fml/common/Mod.class")
    mc_markers = ("net/minecraft/resources/ResourceLocation.class", "net/minecraft/client/gui/GuiGraphics.class")
    neo_extra_markers = (
        ("neoforge-fml-loader.jar", ("net/neoforged/fml/ModList.class",)),
        ("neoforge-bus.jar", ("net/neoforged/bus/api/IEventBus.class",)),
        ("neoforge-api.jar", ("net/neoforged/neoforge/common/NeoForge.class",)),
    )
    if out_jar.is_file() and (_has_entries(out_jar, markers) or _has_entries(out_jar, mc_markers)):
        existing_extras = [jars_dir / fname for fname, _ in neo_extra_markers if (jars_dir / fname).is_file()]
        return out_jar, existing_extras
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_8144_URL, GRADLE_8144_SHA256)
    (ws_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenLocal()\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }\n"
        "        mavenCentral()\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'sdk-export-neoforge-1211'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx2G\norg.gradle.daemon=false\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        """plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '2.0.140'
}
java.toolchain.languageVersion = JavaLanguageVersion.of(21)
neoForge {
    version = '21.1.230'
}
repositories {
    mavenCentral()
}
tasks.register('exportClasspathSpec') {
    dependsOn 'compileJava'
    doLast {
        def files = project.configurations.compileClasspath.files.collect { it.absolutePath }
        project.file('classpath-spec.json').setText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson([compileClasspath: files])), 'UTF-8')
    }
}
""",
        encoding="utf-8",
        newline="\n",
    )
    src_pkg = ws_dir / "src" / "main" / "java" / "modporter" / "sdk"
    src_pkg.mkdir(parents=True, exist_ok=True)
    (src_pkg / "Placeholder.java").write_text("package modporter.sdk; class Placeholder {}\n", encoding="utf-8")
    _run_gradle(ws_dir, jdk21_home, gradle_home, "exportClasspathSpec")
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))
    cp_jars = [Path(raw) for raw in spec["compileClasspath"] if Path(raw).is_file() and Path(raw).suffix == ".jar"]

    chosen_main: Path | None = None
    for p in cp_jars:
        if _has_entries(p, markers):
            chosen_main = p
            break
    if chosen_main is None:
        for p in cp_jars:
            if _has_entries(p, mc_markers):
                chosen_main = p
                break
    if chosen_main is None:
        raise RuntimeError("Could not locate NeoForge 1.21.1 Mojang-mapped JAR on compileClasspath")

    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(chosen_main, out_jar)

    extra_paths: list[Path] = []
    for fname, req_entries in neo_extra_markers:
        if _has_entries(chosen_main, req_entries):
            continue
        for p in cp_jars:
            if p != chosen_main and _has_entries(p, req_entries):
                dest = jars_dir / fname
                shutil.copy2(p, dest)
                extra_paths.append(dest)
                break
    return out_jar, extra_paths


def _run_gradle(ws_dir: Path, jdk_home: Path, gradle_home: Path, task: str) -> None:
    resolved_jdk = jdk_home.resolve(strict=True)
    java_exe = resolved_jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = os.environ.copy()
    env["JAVA_HOME"] = str(resolved_jdk)
    env["GRADLE_USER_HOME"] = str(gradle_home.resolve())
    env["PATH"] = f"{resolved_jdk / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    existing_jto = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing_jto:
        env["JAVA_TOOL_OPTIONS"] = f"{existing_jto} -Duser.language=en -Duser.country=US".strip()
    print(f"[prepare_sdk] running {task} in {ws_dir}", flush=True)
    subprocess.run(
        [
            str(java_exe),
            "-cp",
            str(ws_dir / "gradle" / "wrapper" / "gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            task,
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
            f"-Porg.gradle.java.installations.paths={resolved_jdk}",
        ],
        cwd=str(ws_dir),
        env=env,
        check=True,
    )


def prepare_sdks(sdk_root: Path, repo_root: Path, jdk21_home: Path, gradle_home: Path, jdk25_home: Path | None = None) -> dict:
    sdk_root = sdk_root.resolve()
    jars_dir = sdk_root / "jars"
    jars_dir.mkdir(parents=True, exist_ok=True)
    gradle_home.mkdir(parents=True, exist_ok=True)

    source_cp: list[dict[str, str]] = []
    for fname, url, sha in PINNED_SOURCE_MAVEN:
        dest = _download_verified(url, jars_dir / fname, sha)
        source_cp.append({"path": dest.relative_to(sdk_root).as_posix(), "sha256": sha})

    manifest = _fetch_json(MOJANG_MANIFEST_URL)
    ver_1211 = next((v for v in manifest["versions"] if v["id"] == "1.21.1"), None)
    if ver_1211 is None:
        raise RuntimeError("Minecraft 1.21.1 missing from Mojang manifest")
    vmeta_1211 = _fetch_json(ver_1211["url"])
    mappings_url = vmeta_1211["downloads"]["client_mappings"]["url"]
    _download_verified(mappings_url, jars_dir / "mojang-client-mappings-1.21.1.txt", MOJANG_MAPPINGS_1211_SHA256)

    loom_jdk = jdk25_home if (jdk25_home and jdk25_home.is_dir()) else jdk21_home
    src_mc_jar = _export_fabric_1211_jar(sdk_root / "ws-fabric-1211", repo_root, loom_jdk, gradle_home, jars_dir / "minecraft-1.21.1-yarn.jar")
    dst_mc_jar, dst_extra_jars = _export_neoforge_1211_jar(
        sdk_root / "ws-neoforge-1211", repo_root, jdk21_home, gradle_home, jars_dir / "minecraft-1.21.1-neoforge.jar", jars_dir
    )

    src_sha = _sha256(src_mc_jar)
    dst_sha = _sha256(dst_mc_jar)
    target_cp = [{"path": p.relative_to(sdk_root).as_posix(), "sha256": _sha256(p)} for p in dst_extra_jars]
    lock_body = {
        "schema": "modporter.sdk-pair.v1",
        "route": ROUTE_ID,
        "source": {"path": src_mc_jar.relative_to(sdk_root).as_posix(), "sha256": src_sha},
        "target": {"path": dst_mc_jar.relative_to(sdk_root).as_posix(), "sha256": dst_sha},
        "sourceClasspath": source_cp,
        "targetClasspath": target_cp,
    }
    lock_path = sdk_root / "sdk-lock.json"
    lock_path.write_text(json.dumps(lock_body, indent=2) + "\n", encoding="utf-8", newline="\n")
    return {
        "sdkLock": str(lock_path),
        "sourceSha256": src_sha,
        "targetSha256": dst_sha,
        "sourceClasspathCount": len(source_cp),
        "targetClasspathCount": len(target_cp),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-root", type=Path, required=True)
    parser.add_argument("--jdk-21", type=Path, required=True)
    parser.add_argument("--jdk-25", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, required=True)
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[3]
    summary = prepare_sdks(args.sdk_root, repo_root, args.jdk_21, args.gradle_home, args.jdk_25)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
