"""Self-contained, pinned SDK bootstrapper for fabric-26.2-to-neoforge-26.2.

Downloads only from official public Mojang, Fabric Maven, NeoForged Maven, and Gradle URLs,
verifies pinned SHA-256 checksums, exports unobfuscated Java 25 Fabric 26.2 and NeoForge 26.2
SDK JARs and classpaths, and writes sdk-lock.json.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import zipfile

UA = "ModPorter-Fabric2Neo262-SDK/1.0"
ROUTE_ID = "fabric-26.2-to-neoforge-26.2"

GRADLE_994_URL = "https://services.gradle.org/distributions/gradle-9.9.4-bin.zip"
GRADLE_994_SHA256 = "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
GRADLE_921_URL = "https://services.gradle.org/distributions/gradle-9.2.1-bin.zip"
GRADLE_921_SHA256 = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"

PINNED_SOURCE_MAVEN: list[tuple[str, str, str]] = [
    (
        "fabric-loader-0.20.1.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar",
        "d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad",
    ),
    (
        "fabric-api-0.161.2+26.2.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.161.2+26.2/fabric-api-0.161.2+26.2.jar",
        "4bedc5106b3d27aa77f55a2c496249279e8051ce206935a7e30dba2c9bac040f",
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


def _copy_wrapper(repo_root: Path, ws_dir: Path, dist_url: str, dist_sha256: str) -> None:
    wrapper_dir = ws_dir / "gradle" / "wrapper"
    wrapper_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("gradlew", "gradlew.bat"):
        src = repo_root / fname
        if src.is_file():
            shutil.copy2(src, ws_dir / fname)
    shutil.copy2(repo_root / "gradle" / "wrapper" / "gradle-wrapper.jar", wrapper_dir / "gradle-wrapper.jar")
    escaped_url = dist_url.replace("://", r"\://")
    (wrapper_dir / "gradle-wrapper.properties").write_text(
        "distributionBase=GRADLE_USER_HOME\n"
        "distributionPath=wrapper/dists\n"
        f"distributionUrl={escaped_url}\n"
        f"distributionSha256Sum={dist_sha256}\n"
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


def _has_class_entries(jar_path: Path) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            return any(
                n.endswith(".class") and not n.endswith("module-info.class") and not n.startswith("META-INF/")
                for n in zf.namelist()
            )
    except zipfile.BadZipFile:
        return False


def _nested_jar_digests(jar_paths: list[Path]) -> set[str]:
    digests: set[str] = set()
    for jar_path in jar_paths:
        try:
            with zipfile.ZipFile(jar_path) as zf:
                for name in zf.namelist():
                    if name.endswith(".jar") and name.startswith(("META-INF/jars/", "META-INF/jarjar/")):
                        digests.add(hashlib.sha256(zf.read(name)).hexdigest())
        except zipfile.BadZipFile:
            continue
    return digests


def _safe_jar_stem(name: str) -> str:
    stem = re.sub(r"[^A-Za-z0-9._-]+", "-", name).strip("-.")
    if not stem.endswith(".jar"):
        stem = stem + ".jar"
    return stem[:80] if len(stem) > 80 else stem


def _collect_classpath_libs(
    cp_jars: list[Path],
    libs_dir: Path,
    excluded_shas: set[str],
) -> list[Path]:
    libs_dir.mkdir(parents=True, exist_ok=True)
    collected: list[Path] = []
    seen_shas = set(excluded_shas)
    for jar in sorted(cp_jars, key=lambda p: p.name):
        if not jar.is_file() or jar.suffix != ".jar" or not _has_class_entries(jar):
            continue
        digest = _sha256(jar)
        if digest in seen_shas:
            continue
        seen_shas.add(digest)
        dest = libs_dir / f"{digest[:12]}-{_safe_jar_stem(jar.name)}"
        if not (dest.is_file() and _sha256(dest) == digest):
            shutil.copy2(jar, dest)
        collected.append(dest)
    return collected


def _run_gradle(ws_dir: Path, jdk_home: Path, gradle_home: Path, task: str) -> None:
    resolved_jdk = jdk_home.resolve(strict=True)
    java_exe = resolved_jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not java_exe.is_file():
        raise FileNotFoundError(f"Missing java executable: {java_exe}")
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


def _export_fabric_262_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
    out_jar: Path,
    libs_dir: Path,
    pinned_source_jars: list[Path],
) -> tuple[Path, list[Path]]:
    markers = ("net/minecraft/resources/Identifier.class", "net/minecraft/world/item/Item.class")
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_994_URL, GRADLE_994_SHA256)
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
        "rootProject.name = 'sdk-export-fabric-262'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx2G\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.20.2'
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
java.sourceCompatibility = JavaVersion.VERSION_25
java.targetCompatibility = JavaVersion.VERSION_25
dependencies {
    minecraft "com.mojang:minecraft:26.2"
    implementation "net.fabricmc:fabric-loader:0.20.1"
    implementation "net.fabricmc.fabric-api:fabric-api:0.161.2+26.2"
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 25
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
    _run_gradle(ws_dir, jdk25_home, gradle_home, "exportClasspathSpec")
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))
    cp_jars = [Path(raw) for raw in spec["compileClasspath"] if Path(raw).is_file() and Path(raw).suffix == ".jar"]
    chosen_main: Path | None = None
    for p in cp_jars:
        if not p.name.startswith(("fabric-api", "fabric-loader")) and _has_entries(p, markers):
            chosen_main = p
            break
    if chosen_main is None:
        raise RuntimeError(f"Could not locate Fabric 26.2 unobfuscated JAR with markers {markers}")
    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(chosen_main, out_jar)
    excluded = {_sha256(out_jar)} | {_sha256(p) for p in pinned_source_jars} | _nested_jar_digests(pinned_source_jars)
    extra_libs = _collect_classpath_libs(cp_jars, libs_dir, excluded)
    return out_jar, extra_libs


def _export_neoforge_262_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
    out_jar: Path,
    jars_dir: Path,
    libs_dir: Path,
) -> tuple[Path, list[Path]]:
    markers = ("net/minecraft/resources/Identifier.class", "net/neoforged/fml/common/Mod.class")
    mc_markers = ("net/minecraft/resources/Identifier.class", "net/minecraft/world/item/Item.class")
    neo_extra_markers = (
        ("neoforge-fml-loader.jar", ("net/neoforged/fml/ModList.class",)),
        ("neoforge-fml-loading.jar", ("net/neoforged/fml/loading/FMLLoader.class",)),
        ("neoforge-distmarker.jar", ("net/neoforged/api/distmarker/Dist.class",)),
        ("neoforge-bus.jar", ("net/neoforged/bus/api/IEventBus.class",)),
        ("neoforge-api.jar", ("net/neoforged/neoforge/common/NeoForge.class",)),
    )
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_921_URL, GRADLE_921_SHA256)
    (ws_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenLocal()\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }\n"
        "        mavenCentral()\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'sdk-export-neoforge-262'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\norg.gradle.daemon=false\n", encoding="utf-8", newline="\n"
    )
    (ws_dir / "build.gradle").write_text(
        """plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '2.0.151'
}
java.toolchain.languageVersion = JavaLanguageVersion.of(25)
neoForge {
    version = '26.2.0.95'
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
    _run_gradle(ws_dir, jdk25_home, gradle_home, "exportClasspathSpec")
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
        raise RuntimeError("Could not locate NeoForge 26.2 unobfuscated JAR on compileClasspath")

    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(chosen_main, out_jar)

    extra_paths: list[Path] = []
    seen_sources: set[Path] = {chosen_main.resolve()}
    for fname, req_entries in neo_extra_markers:
        if _has_entries(chosen_main, req_entries):
            continue
        for p in cp_jars:
            resolved = p.resolve()
            if resolved in seen_sources:
                continue
            if _has_entries(p, req_entries):
                dest = jars_dir / fname
                shutil.copy2(p, dest)
                extra_paths.append(dest)
                seen_sources.add(resolved)
                break
    excluded = {_sha256(out_jar)} | {_sha256(p) for p in extra_paths} | _nested_jar_digests([out_jar, *extra_paths])
    extra_paths.extend(_collect_classpath_libs(cp_jars, libs_dir, excluded))
    return out_jar, extra_paths


def prepare_sdks(sdk_root: Path, repo_root: Path, jdk25_home: Path, gradle_home: Path) -> dict:
    sdk_root = sdk_root.resolve()
    jars_dir = sdk_root / "jars"
    libs_dir = jars_dir / "libs"
    jars_dir.mkdir(parents=True, exist_ok=True)
    gradle_home.mkdir(parents=True, exist_ok=True)

    source_cp: list[dict[str, str]] = []
    pinned_source_jars: list[Path] = []
    for fname, url, sha in PINNED_SOURCE_MAVEN:
        dest = _download_verified(url, jars_dir / fname, sha)
        pinned_source_jars.append(dest)
        source_cp.append({"path": dest.relative_to(sdk_root).as_posix(), "sha256": sha})

    src_mc_jar, src_extra_libs = _export_fabric_262_jar(
        sdk_root / "ws-fabric-262",
        repo_root,
        jdk25_home,
        gradle_home,
        jars_dir / "minecraft-26.2-fabric.jar",
        libs_dir,
        pinned_source_jars,
    )
    for lib in src_extra_libs:
        source_cp.append({"path": lib.relative_to(sdk_root).as_posix(), "sha256": _sha256(lib)})

    dst_mc_jar, dst_extra_jars = _export_neoforge_262_jar(
        sdk_root / "ws-neoforge-262",
        repo_root,
        jdk25_home,
        gradle_home,
        jars_dir / "minecraft-26.2-neoforge.jar",
        jars_dir,
        libs_dir,
    )

    src_sha = _sha256(src_mc_jar)
    dst_sha = _sha256(dst_mc_jar)
    if src_sha == dst_sha:
        raise RuntimeError("Identical source and target Minecraft 26.2 SDK JARs")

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
    parser.add_argument("--jdk-25", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, required=True)
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[3]
    summary = prepare_sdks(args.sdk_root, repo_root, args.jdk_25, args.gradle_home)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
