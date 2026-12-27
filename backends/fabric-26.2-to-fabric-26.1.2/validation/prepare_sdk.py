"""Self-contained, pinned SDK bootstrapper for fabric-26.2-to-fabric-26.1.2.

Downloads only from official public Mojang, Fabric Maven, and Gradle URLs, verifies
every pinned SHA-256 checksum, bootstraps ephemeral Loom workspaces under --sdk-root,
exports unobfuscated Minecraft 26.2 (source) and 26.1.2 (target) SDK JARs, and writes
sdk-lock.json.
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

UA = "ModPorter-Fabric-SDK/1.0"
ROUTE_ID = "fabric-26.2-to-fabric-26.1.2"

GRADLE_994_URL = "https://services.gradle.org/distributions/gradle-9.9.4-bin.zip"
GRADLE_994_SHA256 = "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
GRADLE_950_URL = "https://services.gradle.org/distributions/gradle-9.5.0-bin.zip"
GRADLE_950_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"

PINNED_MAVEN: list[tuple[str, str, str, str]] = [
    (
        "source",
        "fabric-loader-0.20.1.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar",
        "d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad",
    ),
    (
        "source",
        "fabric-api-0.161.2+26.2.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.161.2+26.2/fabric-api-0.161.2+26.2.jar",
        "4bedc5106b3d27aa77f55a2c496249279e8051ce206935a7e30dba2c9bac040f",
    ),
    (
        "target",
        "fabric-loader-0.19.5.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar",
        "93044e4dd46de5d8136701292f05e868da096d2c9fddb4793e4fdbcc63efc695",
    ),
    (
        "target",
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


def _gradle_env(jdk_home: Path, gradle_home: Path) -> dict[str, str]:
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_home.resolve())
    env["GRADLE_USER_HOME"] = str(gradle_home.resolve())
    env["PATH"] = f"{jdk_home.resolve() / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    existing = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing:
        env["JAVA_TOOL_OPTIONS"] = f"{existing} -Duser.language=en -Duser.country=US".strip()
    return env


def _export_loom_mc_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk_home: Path,
    gradle_home: Path,
    dist_url: str,
    dist_sha256: str,
    plugin_id: str,
    plugin_version: str,
    mc_version: str,
    loader_version: str,
    fabric_version: str,
    java_release: int,
    marker_entries: tuple[str, ...],
    out_jar: Path,
) -> Path:
    if out_jar.is_file() and _has_entries(out_jar, marker_entries):
        return out_jar
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, dist_url, dist_sha256)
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
        f"rootProject.name = 'sdk-export-{mc_version}'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx2G\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        f"""plugins {{
    id '{plugin_id}' version '{plugin_version}'
}}

repositories {{
    mavenCentral()
    maven {{ name = 'Mojang'; url = 'https://libraries.minecraft.net/' }}
    withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository).configureEach {{ repo ->
        if (repo.url?.host == 'maven.fabricmc.net') {{
            repo.content {{
                includeGroupByRegex 'net\\\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }}
        }}
    }}
}}

java.sourceCompatibility = JavaVersion.VERSION_{java_release}
java.targetCompatibility = JavaVersion.VERSION_{java_release}

dependencies {{
    minecraft "com.mojang:minecraft:{mc_version}"
    implementation "net.fabricmc:fabric-loader:{loader_version}"
    implementation "net.fabricmc.fabric-api:fabric-api:{fabric_version}"
}}

tasks.withType(JavaCompile).configureEach {{
    it.options.encoding = "UTF-8"
    it.options.release = {java_release}
}}

tasks.register('exportClasspathSpec') {{
    dependsOn 'compileJava'
    doLast {{
        def files = project.configurations.compileClasspath.files.collect {{ it.absolutePath }}
        project.file('classpath-spec.json').setText(
            groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson([compileClasspath: files])),
            'UTF-8'
        )
    }}
}}
""",
        encoding="utf-8",
        newline="\n",
    )
    src_pkg = ws_dir / "src" / "main" / "java" / "modporter" / "sdk"
    src_pkg.mkdir(parents=True, exist_ok=True)
    (src_pkg / "Placeholder.java").write_text("package modporter.sdk; class Placeholder {}\n", encoding="utf-8")

    java_exe = jdk_home.resolve(strict=True) / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not java_exe.is_file():
        raise FileNotFoundError(f"Missing java executable: {java_exe}")
    print(f"[prepare_sdk] exporting {mc_version} SDK via {plugin_id}:{plugin_version} in {ws_dir}", flush=True)
    subprocess.run(
        [
            str(java_exe),
            "-cp",
            str(ws_dir / "gradle" / "wrapper" / "gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "exportClasspathSpec",
            "--no-daemon",
            "--max-workers=3",
            "--console=plain",
        ],
        cwd=str(ws_dir),
        env=_gradle_env(jdk_home, gradle_home),
        check=True,
    )
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))
    mc_candidate: Path | None = None
    for raw in spec["compileClasspath"]:
        p = Path(raw)
        if not p.is_file() or p.suffix != ".jar":
            continue
        if p.name.startswith(("fabric-api", "fabric-loader")):
            continue
        if _has_entries(p, marker_entries):
            mc_candidate = p
            break
    if mc_candidate is None:
        raise RuntimeError(f"Could not locate {mc_version} Minecraft JAR with entries {marker_entries} on compileClasspath")
    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mc_candidate, out_jar)
    return out_jar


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

    source_cp: list[dict[str, str]] = []
    target_cp: list[dict[str, str]] = []

    for role, fname, url, sha in PINNED_MAVEN:
        dest = _download_verified(url, jars_dir / fname, sha)
        entry = {"path": dest.relative_to(sdk_root).as_posix(), "sha256": sha}
        (source_cp if role == "source" else target_cp).append(entry)

    src_mc_jar = _export_loom_mc_jar(
        ws_dir=sdk_root / "ws-262",
        repo_root=repo_root,
        jdk_home=jdk25_home,
        gradle_home=gradle_home,
        dist_url=GRADLE_994_URL,
        dist_sha256=GRADLE_994_SHA256,
        plugin_id="net.fabricmc.fabric-loom",
        plugin_version="1.20.2",
        mc_version="26.2",
        loader_version="0.20.1",
        fabric_version="0.161.2+26.2",
        java_release=25,
        marker_entries=(
            "net/minecraft/resources/Identifier.class",
            "net/minecraft/client/gui/Hud.class",
        ),
        out_jar=jars_dir / "minecraft-26.2.jar",
    )
    dst_mc_jar = _export_loom_mc_jar(
        ws_dir=sdk_root / "ws-2612",
        repo_root=repo_root,
        jdk_home=jdk25_home,
        gradle_home=gradle_home,
        dist_url=GRADLE_950_URL,
        dist_sha256=GRADLE_950_SHA256,
        plugin_id="net.fabricmc.fabric-loom",
        plugin_version="1.17.21",
        mc_version="26.1.2",
        loader_version="0.19.5",
        fabric_version="0.155.5+26.1.2",
        java_release=25,
        marker_entries=(
            "net/minecraft/resources/Identifier.class",
            "net/minecraft/client/gui/GuiGraphicsExtractor.class",
        ),
        out_jar=jars_dir / "minecraft-26.1.2.jar",
    )

    src_sha = _sha256(src_mc_jar)
    dst_sha = _sha256(dst_mc_jar)
    if src_sha == dst_sha:
        raise RuntimeError("Identical source and target Minecraft SDK JARs")

    lock_body = {
        "schema": "modporter.sdk-pair.v1",
        "route": ROUTE_ID,
        "source": {"path": src_mc_jar.relative_to(sdk_root).as_posix(), "sha256": src_sha},
        "target": {"path": dst_mc_jar.relative_to(sdk_root).as_posix(), "sha256": dst_sha},
        "sourceClasspath": source_cp,
        "targetClasspath": target_cp,
    }
    lock_path = sdk_root / "sdk-lock-reverse.json"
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
