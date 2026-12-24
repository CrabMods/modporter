"""Self-contained, pinned SDK bootstrapper for fabric-1.20.1-to-fabric-1.21.1.

Downloads only from official public Mojang, Fabric Maven, and Gradle URLs, verifies
every pinned SHA-256 checksum, bootstraps ephemeral Loom workspaces under --work,
exports Yarn-mapped Minecraft 1.20.1 & 1.21.1 SDK JARs, and writes sdk-lock.json.
Zero dependence on pre-populated local machine paths.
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
ROUTE_ID = "fabric-1.20.1-to-fabric-1.21.1"
MOJANG_MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

GRADLE_8102_URL = "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
GRADLE_8102_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
GRADLE_970_URL = "https://services.gradle.org/distributions/gradle-9.7.0-bin.zip"
GRADLE_970_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"

PINNED_MAVEN: list[tuple[str, str, str, str]] = [
    # (role, local_name, url, sha256)
    (
        "source",
        "fabric-loader-0.16.10.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.16.10/fabric-loader-0.16.10.jar",
        "23557a7d6da3db971a6f9620cb62e7b6e6d1509f5138ebb87529877d2400e568",
    ),
    (
        "source",
        "fabric-api-0.92.6+1.20.1.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.92.6+1.20.1/fabric-api-0.92.6+1.20.1.jar",
        "0ece50476da3692111ab04b75945c5458e70d98cd069eefc044ab3e57977deeb",
    ),
    (
        "source",
        "yarn-1.20.1+build.10-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/yarn/1.20.1+build.10/yarn-1.20.1+build.10-v2.jar",
        "5444b470f35b892862908bb27314c0b5b325369fd60896d8d809e635d5371bea",
    ),
    (
        "source",
        "intermediary-1.20.1-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/intermediary/1.20.1/intermediary-1.20.1-v2.jar",
        "26b60a7dac40e19609cdf095f7124a79ea426d8a84344bc8883c7210f0294799",
    ),
    (
        "target",
        "fabric-loader-0.18.4.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.18.4/fabric-loader-0.18.4.jar",
        "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a",
    ),
    (
        "target",
        "fabric-api-0.116.7+1.21.1.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.116.7+1.21.1/fabric-api-0.116.7+1.21.1.jar",
        "08018cc48c97415a38016a00dbd5a2c7a460ba6b7a051690a8cb3dbb5e8482a4",
    ),
    (
        "target",
        "yarn-1.21.1+build.3-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/yarn/1.21.1+build.3/yarn-1.21.1+build.3-v2.jar",
        "4ec570889585cb958b7d3c9dd94ce4064b16ab797dffec152bc8486c59a4010b",
    ),
    (
        "target",
        "intermediary-1.21.1-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1-v2.jar",
        "e8bd6a4c39e235ee2dc73063558610775c72a2572fa0c6b32915b149074012a6",
    ),
]

PINNED_MOJANG_CLIENTS: list[tuple[str, str, str, str]] = [
    ("source", "1.20.1", "mojang-client-1.20.1.jar", "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f"),
    ("target", "1.21.1", "mojang-client-1.21.1.jar", "499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99"),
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
    yarn_version: str,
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
    (ws_dir / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2G\n",
        encoding="utf-8",
        newline="\n",
    )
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
    mappings "net.fabricmc:yarn:{yarn_version}:v2"
    modImplementation "net.fabricmc:fabric-loader:{loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:{fabric_version}"
}}

tasks.withType(JavaCompile).configureEach {{
    it.options.encoding = "UTF-8"
    it.options.release = {java_release}
}}

tasks.register('exportClasspathSpec') {{
    dependsOn 'compileJava'
    doLast {{
        def files = project.configurations.compileClasspath.files.collect {{ it.absolutePath }}
        project.file('classpath-spec.json').setText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson([compileClasspath: files])), 'UTF-8')
    }}
}}
""",
        encoding="utf-8",
        newline="\n",
    )
    # Minimal placeholder Java file so compileJava materializes Loom's remapped MC jar
    src_pkg = ws_dir / "src" / "main" / "java" / "modporter" / "sdk"
    src_pkg.mkdir(parents=True, exist_ok=True)
    (src_pkg / "Placeholder.java").write_text("package modporter.sdk; class Placeholder {}\n", encoding="utf-8")

    java_exe = jdk_home.resolve(strict=True) / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not java_exe.is_file():
        raise FileNotFoundError(f"Missing java executable: {java_exe}")
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_home.resolve())
    env["GRADLE_USER_HOME"] = str(gradle_home.resolve())
    env["PATH"] = f"{jdk_home.resolve() / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    print(f"[prepare_sdk] exporting {mc_version} Yarn SDK via {plugin_id}:{plugin_version} in {ws_dir}", flush=True)
    subprocess.run(
        [
            str(java_exe),
            "-cp",
            str(ws_dir / "gradle" / "wrapper" / "gradle-wrapper.jar"),
            "org.gradle.wrapper.GradleWrapperMain",
            "exportClasspathSpec",
            "--no-daemon",
            "--console=plain",
        ],
        cwd=str(ws_dir),
        env=env,
        check=True,
    )
    spec = json.loads((ws_dir / "classpath-spec.json").read_text(encoding="utf-8"))
    mc_candidate: Path | None = None
    for raw in spec["compileClasspath"]:
        p = Path(raw)
        if not p.is_file() or p.suffix != ".jar":
            continue
        if p.name.startswith(("fabric-api", "fabric-loader", "yarn-", "intermediary-")):
            continue
        if _has_entries(p, marker_entries):
            mc_candidate = p
            break
    if mc_candidate is None:
        raise RuntimeError(f"Could not locate {mc_version} Yarn Minecraft JAR with entries {marker_entries} on compileClasspath")
    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mc_candidate, out_jar)
    return out_jar


def _has_entries(jar_path: Path, required: tuple[str, ...]) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names = set(zf.namelist())
            return all(entry in names for entry in required)
    except zipfile.BadZipFile:
        return False


def prepare_sdks(
    sdk_root: Path,
    repo_root: Path,
    jdk17_home: Path,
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

    manifest = _fetch_json(MOJANG_MANIFEST_URL)
    for role, mc_ver, fname, sha in PINNED_MOJANG_CLIENTS:
        ver_entry = next((v for v in manifest["versions"] if v["id"] == mc_ver), None)
        if ver_entry is None:
            raise RuntimeError(f"Minecraft {mc_ver} missing from Mojang manifest")
        vmeta = _fetch_json(ver_entry["url"])
        client_url = vmeta["downloads"]["client"]["url"]
        dest = _download_verified(client_url, jars_dir / fname, sha)
        entry = {"path": dest.relative_to(sdk_root).as_posix(), "sha256": sha}
        (source_cp if role == "source" else target_cp).append(entry)

    src_mc_jar = _export_loom_mc_jar(
        ws_dir=sdk_root / "ws-1201",
        repo_root=repo_root,
        jdk_home=jdk17_home,
        gradle_home=gradle_home,
        dist_url=GRADLE_8102_URL,
        dist_sha256=GRADLE_8102_SHA256,
        plugin_id="fabric-loom",
        plugin_version="1.8.13",
        mc_version="1.20.1",
        yarn_version="1.20.1+build.10",
        loader_version="0.16.10",
        fabric_version="0.92.6+1.20.1",
        java_release=17,
        marker_entries=(
            "net/minecraft/util/Identifier.class",
            "net/minecraft/item/FoodComponent.class",
            "net/minecraft/client/item/TooltipContext.class",
        ),
        out_jar=jars_dir / "minecraft-1.20.1-yarn.jar",
    )
    dst_mc_jar = _export_loom_mc_jar(
        ws_dir=sdk_root / "ws-1211",
        repo_root=repo_root,
        jdk_home=jdk25_home,
        gradle_home=gradle_home,
        dist_url=GRADLE_970_URL,
        dist_sha256=GRADLE_970_SHA256,
        plugin_id="net.fabricmc.fabric-loom-remap",
        plugin_version="1.18.2",
        mc_version="1.21.1",
        yarn_version="1.21.1+build.3",
        loader_version="0.18.4",
        fabric_version="0.116.7+1.21.1",
        java_release=21,
        marker_entries=(
            "net/minecraft/util/Identifier.class",
            "net/minecraft/component/type/FoodComponent.class",
            "net/minecraft/item/tooltip/TooltipType.class",
        ),
        out_jar=jars_dir / "minecraft-1.21.1-yarn.jar",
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
    parser.add_argument("--jdk-17", type=Path, required=True)
    parser.add_argument("--jdk-25", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, required=True)
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[3]
    summary = prepare_sdks(args.sdk_root, repo_root, args.jdk_17, args.jdk_25, args.gradle_home)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
