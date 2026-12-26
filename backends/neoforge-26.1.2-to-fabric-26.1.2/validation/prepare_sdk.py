"""Self-contained, pinned SDK bootstrapper for neoforge-26.1.2-to-fabric-26.1.2.

Downloads only from official public NeoForged Maven, Fabric Maven, Mojang, and Gradle URLs,
verifies pinned checksums, exports the unobfuscated NeoForge 26.1.2.126 SDK (source) and
Fabric 26.1.2 SDK (target) + essential loader/event/API classpath JARs, removes ephemeral
build workspaces to stay lightweight, and writes sdk-lock.json.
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

UA = "ModPorter-NeoToFabric2612-SDK/1.0"
ROUTE_ID = "neoforge-26.1.2-to-fabric-26.1.2"

GRADLE_950_URL = "https://services.gradle.org/distributions/gradle-9.5.0-bin.zip"
GRADLE_950_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
GRADLE_921_URL = "https://services.gradle.org/distributions/gradle-9.2.1-bin.zip"
GRADLE_921_SHA256 = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"

PINNED_FABRIC_MAVEN: list[tuple[str, str, str]] = [
    (
        "fabric-loader-0.19.5.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar",
        "93044e4dd46de5d8136701292f05e868da096d2c9fddb4793e4fdbcc63efc695",
    ),
    (
        "fabric-api-0.155.5+26.1.2.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.155.5+26.1.2/fabric-api-0.155.5+26.1.2.jar",
        "3cc16f548efd65e5adfd3e842f46ae927ee87cd01e702fad890c3975209395bd",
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


def _has_any_entry(jar_path: Path, candidates: tuple[str, ...]) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names = set(zf.namelist())
            return any(entry in names for entry in candidates)
    except zipfile.BadZipFile:
        return False


def _run_wrapper(ws_dir: Path, jdk_home: Path, gradle_home: Path, task: str) -> None:
    java_exe = jdk_home.resolve(strict=True) / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not java_exe.is_file():
        raise FileNotFoundError(f"Missing java executable: {java_exe}")
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_home.resolve())
    env["GRADLE_USER_HOME"] = str(gradle_home.resolve())
    env["PATH"] = f"{jdk_home.resolve() / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    existing_opts = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing_opts:
        env["JAVA_TOOL_OPTIONS"] = f"{existing_opts} -Duser.language=en -Duser.country=US".strip()
    extra: list[str] = []
    jdk21 = next(
        (
            val
            for key in ("MODPORTER_JAVA_21_HOME", "MODPORTER_GATE_JAVA_21_HOME", "JAVA_HOME")
            for val in (os.environ.get(key, "").strip(),)
            if val and Path(val).is_dir()
        ),
        "",
    )
    if jdk21:
        extra.append(f"-Porg.gradle.java.installations.paths={jdk21},{jdk_home.resolve()}")
    subprocess.run(
        [
            str(java_exe),
            "-cp",
            str(ws_dir / "gradle" / "wrapper" / "gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            task,
            "--no-daemon",
            "--max-workers=2",
            "-Dorg.gradle.jvmargs=-Xmx4g",
            *extra,
            "--console=plain",
        ],
        cwd=str(ws_dir),
        env=env,
        check=True,
    )


def _export_fabric_2612(
    ws_dir: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
    out_jar: Path,
) -> Path:
    markers = (
        "net/minecraft/resources/Identifier.class",
        "net/minecraft/client/gui/GuiGraphicsExtractor.class",
    )
    if out_jar.is_file() and _has_entries(out_jar, markers):
        return out_jar
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_950_URL, GRADLE_950_SHA256)
    (ws_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'sdk-export-fabric-2612'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx3G\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        """plugins {
    id 'net.fabricmc.fabric-loom' version '1.17.21'
}
repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
}
java.sourceCompatibility = JavaVersion.VERSION_25
java.targetCompatibility = JavaVersion.VERSION_25
dependencies {
    minecraft "com.mojang:minecraft:26.1.2"
    implementation "net.fabricmc:fabric-loader:0.19.5"
    implementation "net.fabricmc.fabric-api:fabric-api:0.155.5+26.1.2"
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

    print(f"[prepare_sdk] exporting fabric@26.1.2 SDK in {ws_dir}", flush=True)
    _run_wrapper(ws_dir, jdk25_home, gradle_home, "exportClasspathSpec")
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))
    mc_candidate: Path | None = None
    for raw in spec["compileClasspath"]:
        p = Path(raw)
        if not p.is_file() or p.suffix != ".jar":
            continue
        if p.name.startswith(("fabric-api", "fabric-loader")):
            continue
        if _has_entries(p, markers):
            mc_candidate = p
            break
    if mc_candidate is None:
        raise RuntimeError("Could not locate fabric@26.1.2 Minecraft JAR on compileClasspath")
    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mc_candidate, out_jar)
    shutil.rmtree(ws_dir, ignore_errors=True)
    return out_jar


def _export_neoforge_2612(
    ws_dir: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
    jars_dir: Path,
) -> tuple[Path, list[Path]]:
    out_mc = jars_dir / "minecraft-26.1.2-neoforge.jar"
    markers = (
        "net/minecraft/resources/Identifier.class",
        "net/minecraft/client/gui/GuiGraphicsExtractor.class",
    )
    existing_cp = sorted(jars_dir.glob("neoforge-cp-*.jar"))
    if out_mc.is_file() and _has_entries(out_mc, markers) and existing_cp:
        return out_mc, existing_cp

    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_921_URL, GRADLE_921_SHA256)
    (ws_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }\n"
        "        gradlePluginPortal()\n"
        "        mavenCentral()\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'sdk-export-neoforge-2612'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx3G\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        """plugins {
    id 'java'
    id 'net.neoforged.moddev' version '2.0.148'
}
java.toolchain.languageVersion = JavaLanguageVersion.of(25)
neoForge {
    version = '26.1.2.126'
}
tasks.withType(JavaCompile).configureEach {
    options.encoding = 'UTF-8'
    options.release = 25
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

    print(f"[prepare_sdk] exporting neoforge@26.1.2 (26.1.2.126) SDK in {ws_dir}", flush=True)
    _run_wrapper(ws_dir, jdk25_home, gradle_home, "exportClasspathSpec")
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))

    mc_candidate: Path | None = None
    cp_candidates: list[Path] = []
    lib_markers = (
        "net/neoforged/neoforge/common/NeoForge.class",
        "net/neoforged/fml/loading/FMLEnvironment.class",
        "net/neoforged/fml/ModList.class",
        "net/neoforged/bus/api/IEventBus.class",
        "org/spongepowered/asm/mixin/Mixin.class",
        "com/mojang/brigadier/CommandDispatcher.class",
    )
    seen_shas: set[str] = set()
    for raw in spec["compileClasspath"]:
        p = Path(raw)
        if not p.is_file() or p.suffix != ".jar":
            continue
        if mc_candidate is None and _has_entries(p, markers):
            mc_candidate = p
            continue
        if _has_any_entry(p, lib_markers):
            sha = _sha256(p)
            if sha not in seen_shas:
                seen_shas.add(sha)
                cp_candidates.append(p)

    if mc_candidate is None:
        raise RuntimeError("Could not locate neoforge@26.1.2 Minecraft JAR on compileClasspath")

    jars_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mc_candidate, out_mc)
    mc_sha = _sha256(out_mc)

    exported_cp: list[Path] = []
    for idx, src in enumerate(cp_candidates):
        if _sha256(src) == mc_sha:
            continue
        safe = src.name
        dest = jars_dir / f"neoforge-cp-{idx:02d}-{safe}"
        shutil.copy2(src, dest)
        exported_cp.append(dest)

    shutil.rmtree(ws_dir, ignore_errors=True)
    return out_mc, exported_cp


def prepare_sdks(
    sdk_root: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
) -> dict:
    sdk_root = sdk_root.resolve()
    jars_dir = sdk_root / "jars"
    jars_dir.mkdir(parents=True, exist_ok=True)
    gradle_home.mkdir(parents=True, exist_ok=True)

    target_cp: list[dict[str, str]] = []
    for fname, url, sha in PINNED_FABRIC_MAVEN:
        dest = _download_verified(url, jars_dir / fname, sha)
        target_cp.append({"path": dest.relative_to(sdk_root).as_posix(), "sha256": sha})

    src_mc, src_cp_jars = _export_neoforge_2612(
        ws_dir=sdk_root / "ws-neoforge-2612",
        repo_root=repo_root,
        jdk25_home=jdk25_home,
        gradle_home=gradle_home,
        jars_dir=jars_dir,
    )
    dst_mc = _export_fabric_2612(
        ws_dir=sdk_root / "ws-fabric-2612",
        repo_root=repo_root,
        jdk25_home=jdk25_home,
        gradle_home=gradle_home,
        out_jar=jars_dir / "minecraft-26.1.2-fabric.jar",
    )

    src_sha = _sha256(src_mc)
    dst_sha = _sha256(dst_mc)
    if src_sha == dst_sha:
        raise RuntimeError("Identical source and target Minecraft SDK JARs")

    source_cp = [
        {"path": p.relative_to(sdk_root).as_posix(), "sha256": _sha256(p)}
        for p in src_cp_jars
    ]

    lock_body = {
        "schema": "modporter.sdk-pair.v1",
        "route": ROUTE_ID,
        "source": {"path": src_mc.relative_to(sdk_root).as_posix(), "sha256": src_sha},
        "target": {"path": dst_mc.relative_to(sdk_root).as_posix(), "sha256": dst_sha},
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
