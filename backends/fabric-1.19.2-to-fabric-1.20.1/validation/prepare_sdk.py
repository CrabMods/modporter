"""Self-contained, pinned SDK bootstrapper for fabric-1.19.2-to-fabric-1.20.1.

Downloads only from official public Mojang, Fabric Maven, and Gradle URLs, verifies
every pinned SHA-256 checksum, bootstraps ephemeral Loom workspaces under --sdk-root,
exports Yarn-mapped Minecraft 1.19.2 & 1.20.1 SDK JARs, and writes sdk-lock.json.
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
ROUTE_ID = "fabric-1.19.2-to-fabric-1.20.1"
MOJANG_MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

GRADLE_8102_URL = "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
GRADLE_8102_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"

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
        "fabric-api-0.77.0+1.19.2.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.77.0+1.19.2/fabric-api-0.77.0+1.19.2.jar",
        "0fc62744a38f629fe0840893713e6a111ed1263719f93e499c990688811824ec",
    ),
    (
        "source",
        "yarn-1.19.2+build.28-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/yarn/1.19.2+build.28/yarn-1.19.2+build.28-v2.jar",
        "116df44bc49704d9e0ac8f4e99eb0f7ae5550c6041ff7f2915461e776283301f",
    ),
    (
        "source",
        "intermediary-1.19.2-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/intermediary/1.19.2/intermediary-1.19.2-v2.jar",
        "0f5dc71d6d24ec0f573953d005a66b0b2e02a85cc0302231e95c5e1a681f2767",
    ),
    (
        "target",
        "fabric-loader-0.16.10.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.16.10/fabric-loader-0.16.10.jar",
        "23557a7d6da3db971a6f9620cb62e7b6e6d1509f5138ebb87529877d2400e568",
    ),
    (
        "target",
        "fabric-api-0.92.6+1.20.1.jar",
        "https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.92.6+1.20.1/fabric-api-0.92.6+1.20.1.jar",
        "0ece50476da3692111ab04b75945c5458e70d98cd069eefc044ab3e57977deeb",
    ),
    (
        "target",
        "yarn-1.20.1+build.10-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/yarn/1.20.1+build.10/yarn-1.20.1+build.10-v2.jar",
        "5444b470f35b892862908bb27314c0b5b325369fd60896d8d809e635d5371bea",
    ),
    (
        "target",
        "intermediary-1.20.1-v2.jar",
        "https://maven.fabricmc.net/net/fabricmc/intermediary/1.20.1/intermediary-1.20.1-v2.jar",
        "26b60a7dac40e19609cdf095f7124a79ea426d8a84344bc8883c7210f0294799",
    ),
]

PINNED_COMPAT_TARGET: list[tuple[str, str, str]] = [
    # Optional 1.20.1 third-party compat JARs (metadata + SHA-256 only; never committed)
    (
        "modmenu-7.2.0.jar",
        "https://maven.terraformersmc.com/releases/com/terraformersmc/modmenu/7.2.0/modmenu-7.2.0.jar",
        "b5f1575aceb36a501df3271bbe989841125a53169ad3d817fd2a430630cf90b0",
    ),
    (
        "cloth-config-fabric-11.1.136.jar",
        "https://maven.shedaniel.me/me/shedaniel/cloth/cloth-config-fabric/11.1.136/cloth-config-fabric-11.1.136.jar",
        "844f49c339c8f3144e167ab21b7d0059f0d571054e26285a0749348da25c49fa",
    ),
    (
        "RoughlyEnoughItems-fabric-12.1.740.jar",
        "https://maven.shedaniel.me/me/shedaniel/RoughlyEnoughItems-fabric/12.1.740/RoughlyEnoughItems-fabric-12.1.740.jar",
        "4b3243272036450fdbfa228e421aada94f2e97a48c90c44c399516ab4c2d9401",
    ),
    (
        "architectury-fabric-9.2.14.jar",
        "https://maven.architectury.dev/dev/architectury/architectury-fabric/9.2.14/architectury-fabric-9.2.14.jar",
        "51df74fd4c4f8dbd8742fc76139d30c2b96e0c4181521d5d8e3b33a30ac93581",
    ),
    (
        "fabric-permissions-api-0.3.1.jar",
        "https://repo1.maven.org/maven2/me/lucko/fabric-permissions-api/0.3.1/fabric-permissions-api-0.3.1.jar",
        "1894f9db7ea6d70f95f6b088b92a8037e87df376e8774ee2b048ddcc0f967226",
    ),
    (
        "reach-entity-attributes-2.4.0.jar",
        "https://maven.jamieswhiteshirt.com/libs-release/com/jamieswhiteshirt/reach-entity-attributes/2.4.0/reach-entity-attributes-2.4.0.jar",
        "d16ea037da90cb788e34ca192d10e412b9b52be7508934728b591a7ef83d6303",
    ),
    (
        "sgui-1.2.2+1.20.jar",
        "https://maven.nucleoid.xyz/eu/pb4/sgui/1.2.2+1.20/sgui-1.2.2+1.20.jar",
        "5a9d333c2ec0dc668356e69695718778401a54f02f397c32c0fc6506287c5e99",
    ),
    (
        "player-data-api-0.2.2+1.19.3.jar",
        "https://maven.nucleoid.xyz/eu/pb4/player-data-api/0.2.2+1.19.3/player-data-api-0.2.2+1.19.3.jar",
        "43b9662179501b4904a71770a3f64141d469a67544a94e4bb4ece5ce94cfa738",
    ),
    (
        "server-translations-api-2.0.0+1.20.jar",
        "https://maven.nucleoid.xyz/xyz/nucleoid/server-translations-api/2.0.0+1.20/server-translations-api-2.0.0+1.20.jar",
        "a2eca4a7b3bcc489d37389bc8eb7a035ddbaf7bde43328a6af5c0df346d4d416",
    ),
    (
        "placeholder-api-2.1.4+1.20.1.jar",
        "https://maven.nucleoid.xyz/eu/pb4/placeholder-api/2.1.4+1.20.1/placeholder-api-2.1.4+1.20.1.jar",
        "c9d5786d379cf574fb0607dcb8d93cddf2cde2d6e49e714a6597acbe34646708",
    ),
    (
        "hologram-api-0.2.4+1.20.jar",
        "https://maven.nucleoid.xyz/eu/pb4/hologram-api/0.2.4+1.20/hologram-api-0.2.4+1.20.jar",
        "059d649f467c2247a23465f063f59529b297b8b5d7d0306fd9252b057c37c60f",
    ),
    (
        "trinkets-3.7.2.jar",
        "https://maven.terraformersmc.com/releases/dev/emi/trinkets/3.7.2/trinkets-3.7.2.jar",
        "209147743c5e75d8fa22e91d65099de977bb735d35c09470c3bf5025d537c4ba",
    ),
]

PINNED_MOJANG_CLIENTS: list[tuple[str, str, str, str]] = [
    ("source", "1.19.2", "mojang-client-1.19.2.jar", "e1ac65de9b471b6916cc457fdcff00c1bafac17027aa79100c4df893b3d956db"),
    ("target", "1.20.1", "mojang-client-1.20.1.jar", "56b71336d2b4fdffd197f56595b0da93e32a946f78f382a299b8f4b92758bb0f"),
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


def _has_entries(jar_path: Path, required: tuple[str, ...]) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names = set(zf.namelist())
            return all(entry in names for entry in required)
    except zipfile.BadZipFile:
        return False


def _export_loom_mc_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk_home: Path,
    gradle_home: Path,
    mc_version: str,
    yarn_version: str,
    loader_version: str,
    fabric_version: str,
    marker_entries: tuple[str, ...],
    out_jar: Path,
) -> Path:
    if out_jar.is_file() and _has_entries(out_jar, marker_entries):
        return out_jar
    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_8102_URL, GRADLE_8102_SHA256)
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
    id 'fabric-loom' version '1.8.13'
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

java.sourceCompatibility = JavaVersion.VERSION_17
java.targetCompatibility = JavaVersion.VERSION_17

dependencies {{
    minecraft "com.mojang:minecraft:{mc_version}"
    mappings "net.fabricmc:yarn:{yarn_version}:v2"
    modImplementation "net.fabricmc:fabric-loader:{loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:{fabric_version}"
}}

tasks.withType(JavaCompile).configureEach {{
    it.options.encoding = "UTF-8"
    it.options.release = 17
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
    existing_jto = env.get("JAVA_TOOL_OPTIONS", "").strip()
    if "-Duser.language=" not in existing_jto:
        env["JAVA_TOOL_OPTIONS"] = f"{existing_jto} -Duser.language=en -Duser.country=US".strip()
    print(f"[prepare_sdk] exporting {mc_version} Yarn SDK via fabric-loom:1.8.13 in {ws_dir}", flush=True)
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


def prepare_sdks(
    sdk_root: Path,
    repo_root: Path,
    jdk17_home: Path,
    gradle_home: Path,
    include_compat: bool = False,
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
        ws_dir=sdk_root / "ws-1192",
        repo_root=repo_root,
        jdk_home=jdk17_home,
        gradle_home=gradle_home,
        mc_version="1.19.2",
        yarn_version="1.19.2+build.28",
        loader_version="0.16.10",
        fabric_version="0.77.0+1.19.2",
        marker_entries=(
            "net/minecraft/util/Identifier.class",
            "net/minecraft/block/Material.class",
            "net/minecraft/util/registry/Registry.class",
        ),
        out_jar=jars_dir / "minecraft-1.19.2-yarn.jar",
    )
    dst_mc_jar = _export_loom_mc_jar(
        ws_dir=sdk_root / "ws-1201",
        repo_root=repo_root,
        jdk_home=jdk17_home,
        gradle_home=gradle_home,
        mc_version="1.20.1",
        yarn_version="1.20.1+build.10",
        loader_version="0.16.10",
        fabric_version="0.92.6+1.20.1",
        marker_entries=(
            "net/minecraft/util/Identifier.class",
            "net/minecraft/block/MapColor.class",
            "net/minecraft/registry/Registries.class",
        ),
        out_jar=jars_dir / "minecraft-1.20.1-yarn.jar",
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

    result = {
        "sdkLock": str(lock_path),
        "sourceSha256": src_sha,
        "targetSha256": dst_sha,
        "sourceClasspathCount": len(source_cp),
        "targetClasspathCount": len(target_cp),
    }

    if include_compat:
        compat_dir = sdk_root / "jars-compat"
        compat_cp = list(target_cp)
        for fname, url, sha in PINNED_COMPAT_TARGET:
            dest = _download_verified(url, compat_dir / fname, sha)
            compat_cp.append({"path": dest.relative_to(sdk_root).as_posix(), "sha256": sha})
        compat_lock_body = dict(lock_body)
        compat_lock_body["targetClasspath"] = compat_cp
        compat_lock_path = sdk_root / "sdk-lock-compat.json"
        compat_lock_path.write_text(json.dumps(compat_lock_body, indent=2) + "\n", encoding="utf-8", newline="\n")
        result["sdkLockCompat"] = str(compat_lock_path)
        result["compatTargetClasspathCount"] = len(compat_cp)

    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-root", type=Path, required=True)
    parser.add_argument("--jdk-17", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, required=True)
    parser.add_argument("--include-compat", action="store_true", help="Also download pinned optional 1.20.1 compat JARs and write sdk-lock-compat.json")
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[3]
    summary = prepare_sdks(args.sdk_root, repo_root, args.jdk_17, args.gradle_home, include_compat=args.include_compat)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
