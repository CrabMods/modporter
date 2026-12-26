"""Self-contained, pinned SDK bootstrapper for neoforge-1.21.1-to-fabric-1.21.1.

Downloads only from official public Mojang, NeoForge Maven, Fabric Maven, and Gradle URLs,
verifies SHA-256 checksums, exports:
  - Source SDK: Mojang-mapped NeoForge 1.21.1 (ModDevGradle 2.0.140 / Gradle 8.14.4 / JDK 21)
  - Target SDK: Yarn-mapped Fabric 1.21.1 (Loom remap 1.18.2 / Gradle 9.7.0 / JDK 25 -> Java 21)
  - Mapping join inputs: mojang-client-mappings-1.21.1.txt, intermediary-1.21.1-v2.jar, yarn-1.21.1+build.3-v2.jar
and writes sdk-lock.json (schema modporter.sdk-pair.v1).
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

UA = "ModPorter-NeoForgeToFabric-SDK/1.0"
ROUTE_ID = "neoforge-1.21.1-to-fabric-1.21.1"
MOJANG_MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

GRADLE_8144_URL = "https://services.gradle.org/distributions/gradle-8.14.4-bin.zip"
GRADLE_970_URL = "https://services.gradle.org/distributions/gradle-9.7.0-bin.zip"
GRADLE_970_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"

MOJANG_CLIENT_1211_SHA256 = "499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99"
MOJANG_MAPPINGS_1211_SHA256 = "140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec"

NEOFORGE_VERSION = "21.1.230"
MODDEV_VERSION = "2.0.140"

PINNED_FABRIC_MAVEN: list[tuple[str, str, str]] = [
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


def _download_verified(url: str, dest: Path, expected_sha256: str | None) -> Path:
    if dest.is_file() and (expected_sha256 is None or _sha256(dest) == expected_sha256):
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    print(f"[prepare_sdk] downloading {url} -> {dest.name}", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    tmp = dest.with_suffix(dest.suffix + ".part")
    with urllib.request.urlopen(req, timeout=180) as resp, tmp.open("wb") as out:
        shutil.copyfileobj(resp, out)
    got = _sha256(tmp)
    if expected_sha256 is not None and got != expected_sha256:
        tmp.unlink(missing_ok=True)
        raise RuntimeError(f"SHA-256 mismatch for {url}: expected {expected_sha256}, got {got}")
    tmp.replace(dest)
    return dest


def _fetch_json(url: str) -> dict:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _has_entries(jar_path: Path, required: tuple[str, ...]) -> bool:
    try:
        with zipfile.ZipFile(jar_path) as zf:
            names = set(zf.namelist())
            return all(entry in names for entry in required)
    except zipfile.BadZipFile:
        return False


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


def _export_neoforge_sdk(
    ws_dir: Path,
    repo_root: Path,
    jdk21_home: Path,
    gradle_home: Path,
    jars_dir: Path,
) -> tuple[Path, list[Path]]:
    out_mc_jar = jars_dir / "minecraft-1.21.1-neoforge-mojang.jar"
    cp_manifest = jars_dir / "neoforge-classpath.json"
    marker = (
        "net/minecraft/resources/ResourceLocation.class",
        "net/minecraft/world/item/Item.class",
        "net/neoforged/neoforge/registries/DeferredRegister.class",
    )
    if out_mc_jar.is_file() and cp_manifest.is_file() and _has_entries(out_mc_jar, marker):
        extra = [jars_dir / p for p in json.loads(cp_manifest.read_text(encoding="utf-8"))]
        if all(p.is_file() for p in extra):
            return out_mc_jar, extra

    if ws_dir.exists():
        shutil.rmtree(ws_dir)
    ws_dir.mkdir(parents=True, exist_ok=True)
    _copy_wrapper(repo_root, ws_dir, GRADLE_8144_URL, None)
    (ws_dir / "settings.gradle").write_text(
        "pluginManagement {\n"
        "    repositories {\n"
        "        mavenCentral()\n"
        "        gradlePluginPortal()\n"
        "        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }\n"
        "    }\n"
        "}\n"
        "rootProject.name = 'sdk-export-neoforge-1211'\n",
        encoding="utf-8",
        newline="\n",
    )
    (ws_dir / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx2G\n", encoding="utf-8", newline="\n")
    (ws_dir / "build.gradle").write_text(
        f"""plugins {{
    id 'java-library'
    id 'net.neoforged.moddev' version '{MODDEV_VERSION}'
}}

neoForge {{
    version = '{NEOFORGE_VERSION}'
}}

java.toolchain.languageVersion = JavaLanguageVersion.of(21)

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

    java_exe = jdk21_home.resolve(strict=True) / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = os.environ.copy()
    existing_opts = env.get("JAVA_TOOL_OPTIONS", "").strip()
    opt_parts = existing_opts.split() if existing_opts else []
    for flag in ("-Duser.language=en", "-Duser.country=US"):
        if flag not in opt_parts:
            opt_parts.append(flag)
    env["JAVA_TOOL_OPTIONS"] = " ".join(opt_parts)
    env["JAVA_HOME"] = str(jdk21_home.resolve())
    env["GRADLE_USER_HOME"] = str(gradle_home.resolve())
    env["PATH"] = f"{jdk21_home.resolve() / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    print(f"[prepare_sdk] exporting NeoForge {NEOFORGE_VERSION} Mojang SDK in {ws_dir}", flush=True)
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
    extra_names: list[str] = []
    extra_paths: list[Path] = []
    seen_names: set[str] = set()
    for raw in spec["compileClasspath"]:
        p = Path(raw)
        if not p.is_file() or p.suffix != ".jar":
            continue
        if mc_candidate is None and _has_entries(p, marker):
            mc_candidate = p
            shutil.copy2(p, out_mc_jar)
            continue
        # Preserve NeoForge, FML, EventBus, and MC runtime library JARs needed by JavaParser/Javassist
        lname = p.name.lower()
        if any(tok in lname for tok in ("neoforge", "fml", "eventbus", "bus-", "modlauncher", "accesstransformer", "mixin", "brigadier", "datafixerupper", "authlib", "netty", "gson", "guava", "slf4j")):
            target = jars_dir / "neoforge-deps" / p.name
            if p.name in seen_names:
                continue
            seen_names.add(p.name)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(p, target)
            extra_names.append(target.relative_to(jars_dir).as_posix())
            extra_paths.append(target)
    if mc_candidate is None:
        # ModDevGradle sometimes splits Minecraft and NeoForge universal JARs; merge check
        raise RuntimeError(f"Could not locate NeoForge 1.21.1 combined Mojang JAR with {marker} on compileClasspath")
    cp_manifest.write_text(json.dumps(extra_names, indent=2) + "\n", encoding="utf-8", newline="\n")
    return out_mc_jar, extra_paths


def _export_fabric_sdk(
    ws_dir: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
    out_jar: Path,
) -> Path:
    marker = (
        "net/minecraft/util/Identifier.class",
        "net/minecraft/component/type/FoodComponent.class",
        "net/minecraft/item/tooltip/TooltipType.class",
    )
    if out_jar.is_file() and _has_entries(out_jar, marker):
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

    java_exe = jdk25_home.resolve(strict=True) / "bin" / ("java.exe" if os.name == "nt" else "java")
    env = os.environ.copy()
    existing_opts = env.get("JAVA_TOOL_OPTIONS", "").strip()
    opt_parts = existing_opts.split() if existing_opts else []
    for flag in ("-Duser.language=en", "-Duser.country=US"):
        if flag not in opt_parts:
            opt_parts.append(flag)
    env["JAVA_TOOL_OPTIONS"] = " ".join(opt_parts)
    env["JAVA_HOME"] = str(jdk25_home.resolve())
    env["GRADLE_USER_HOME"] = str(gradle_home.resolve())
    env["PATH"] = f"{jdk25_home.resolve() / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    print(f"[prepare_sdk] exporting Fabric 1.21.1 Yarn SDK in {ws_dir}", flush=True)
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
        if _has_entries(p, marker):
            mc_candidate = p
            break
    if mc_candidate is None:
        raise RuntimeError(f"Could not locate Fabric 1.21.1 Yarn JAR with {marker}")
    out_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mc_candidate, out_jar)
    return out_jar


def prepare_sdks(
    sdk_root: Path,
    repo_root: Path,
    jdk21_home: Path,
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

    manifest = _fetch_json(MOJANG_MANIFEST_URL)
    ver_entry = next((v for v in manifest["versions"] if v["id"] == "1.21.1"), None)
    if ver_entry is None:
        raise RuntimeError("Minecraft 1.21.1 missing from Mojang manifest")
    vmeta = _fetch_json(ver_entry["url"])
    client_url = vmeta["downloads"]["client"]["url"]
    mappings_url = vmeta["downloads"]["client_mappings"]["url"]

    client_jar = _download_verified(client_url, jars_dir / "mojang-client-1.21.1.jar", MOJANG_CLIENT_1211_SHA256)
    target_cp.append({"path": client_jar.relative_to(sdk_root).as_posix(), "sha256": MOJANG_CLIENT_1211_SHA256})

    # Stored directly alongside jars/ so NeoForgeToFabricSdkContext discovers it from the lock dir
    _download_verified(mappings_url, jars_dir / "mojang-client-mappings-1.21.1.txt", MOJANG_MAPPINGS_1211_SHA256)

    src_mc_jar, src_deps = _export_neoforge_sdk(sdk_root / "ws-neoforge-1211", repo_root, jdk21_home, gradle_home, jars_dir)
    dst_mc_jar = _export_fabric_sdk(sdk_root / "ws-fabric-1211", repo_root, jdk25_home, gradle_home, jars_dir / "minecraft-1.21.1-yarn.jar")

    source_cp = [{"path": p.relative_to(sdk_root).as_posix(), "sha256": _sha256(p)} for p in src_deps]
    src_sha = _sha256(src_mc_jar)
    dst_sha = _sha256(dst_mc_jar)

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
    parser.add_argument("--jdk-25", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, required=True)
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[3]
    summary = prepare_sdks(args.sdk_root, repo_root, args.jdk_21, args.jdk_25, args.gradle_home)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
