"""Bootstrap paired Forge 1.20.1 (47.4.0) and Forge 1.19.2 (43.5.0) development SDKs and write sdk-lock.json."""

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

FORGE_1192_VERSION = "43.5.0"
FORGE_1201_VERSION = "47.4.0"
FORGE_1192_MDK_SHA256 = "d569d5f09db2146bbb60f396ef7fc4d1802f1e8b21898bc37f491cec0290060b"
FORGE_1201_MDK_SHA256 = "4e7e1b6fc28b0322c22e14687f141e223f525e57c634d290a44db848fc7d569d"
GRADLE_DIST_URL = r"https\://services.gradle.org/distributions/gradle-8.8-bin.zip"
GRADLE_DIST_SHA256 = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
GRADLE_WRAPPER_HASH_DIR = "dl7vupf4psengwqhwktix4v1"

DEFAULT_WORK_ROOT = Path(os.getenv("MODPORTER_FORGE1192_BACKPORT_ROOT", "build/forge1192-backport"))
DEFAULT_CACHES_DIR = DEFAULT_WORK_ROOT / "dep-cache"
DEFAULT_JDK17 = Path(
    os.getenv("MODPORTER_JAVA_17_HOME")
    or os.getenv("JAVA_HOME_17_X64")
    or os.getenv("MODPORTER_GATE_JAVA_17_HOME")
    or r"C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot"
)

FORGE_1192_MDK_URL = (
    f"https://maven.minecraftforge.net/net/minecraftforge/forge/"
    f"1.19.2-{FORGE_1192_VERSION}/forge-1.19.2-{FORGE_1192_VERSION}-mdk.zip"
)
FORGE_1201_MDK_URL = (
    f"https://maven.minecraftforge.net/net/minecraftforge/forge/"
    f"1.20.1-{FORGE_1201_VERSION}/forge-1.20.1-{FORGE_1201_VERSION}-mdk.zip"
)

EXPORT_LAUNCH_SPEC_TASK = """
tasks.register('exportLaunchSpec') {
    dependsOn 'compileJava', 'prepareRunClient', 'prepareRunServer'
    doLast {
        def compileCp = project.configurations.compileClasspath.files.collect { it.absolutePath }
        def runtimeCp = project.configurations.runtimeClasspath.files.collect { it.absolutePath }
        def clientRun = project.minecraft.runs.findByName('client')
        def serverRun = project.minecraft.runs.findByName('server')
        def gameTestRun = project.minecraft.runs.findByName('gameTestServer')
        def spec = [
            compileClasspath: compileCp,
            runtimeClasspath: runtimeCp,
            clientMainClass: clientRun?.main,
            clientArgs: clientRun?.args,
            clientJvmArgs: clientRun?.jvmArgs,
            clientEnvironment: clientRun?.environment?.collectEntries { k, v -> [(k): String.valueOf(v)] },
            clientProperties: clientRun?.properties?.collectEntries { k, v -> [(k): String.valueOf(v)] },
            serverMainClass: serverRun?.main,
            serverArgs: serverRun?.args,
            serverJvmArgs: serverRun?.jvmArgs,
            serverEnvironment: serverRun?.environment?.collectEntries { k, v -> [(k): String.valueOf(v)] },
            serverProperties: serverRun?.properties?.collectEntries { k, v -> [(k): String.valueOf(v)] },
            gameTestMainClass: gameTestRun?.main,
            gameTestArgs: gameTestRun?.args,
            gameTestJvmArgs: gameTestRun?.jvmArgs,
            gameTestEnvironment: gameTestRun?.environment?.collectEntries { k, v -> [(k): String.valueOf(v)] },
            gameTestProperties: gameTestRun?.properties?.collectEntries { k, v -> [(k): String.valueOf(v)] },
            gradleUserHome: gradle.gradleUserHomeDir.absolutePath,
            buildDir: project.buildDir.absolutePath,
        ]
        project.file('launch-spec.json').setText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(spec)), 'UTF-8')
    }
}
"""


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _ensure_archive(url: str | None, local_candidates: list[Path], dest: Path) -> Path:
    for cand in local_candidates:
        if cand.is_file():
            if cand.resolve() != dest.resolve():
                dest.parent.mkdir(parents=True, exist_ok=True)
                if not dest.is_file():
                    shutil.copy2(cand, dest)
            return dest if dest.is_file() else cand
    if dest.is_file():
        return dest
    if not url:
        raise FileNotFoundError(f"Missing required archive {dest} and no URL configured")
    dest.parent.mkdir(parents=True, exist_ok=True)
    print(f"Downloading {url} -> {dest}")
    req = urllib.request.Request(url, headers={"User-Agent": "ModPorterSDK/1.0"})
    tmp = dest.with_suffix(dest.suffix + ".part")
    with urllib.request.urlopen(req, timeout=120) as resp, tmp.open("wb") as out:
        shutil.copyfileobj(resp, out)
    tmp.replace(dest)
    return dest


def _seed_gradle_dist(gradle_home: Path, gradle_zip: Path | None) -> None:
    if gradle_zip is None or not gradle_zip.is_file():
        return
    dist_dir = gradle_home / "wrapper" / "dists" / "gradle-8.8-bin" / GRADLE_WRAPPER_HASH_DIR
    dist_dir.mkdir(parents=True, exist_ok=True)
    target_zip = dist_dir / "gradle-8.8-bin.zip"
    if not target_zip.is_file():
        shutil.copy2(gradle_zip, target_zip)
    if _sha256(target_zip) != GRADLE_DIST_SHA256:
        raise ValueError("Unexpected Gradle 8.8 distribution checksum")


def _unpack_mdk(mdk_zip: Path, ws_dir: Path, force_refresh: bool) -> None:
    if force_refresh and ws_dir.exists():
        shutil.rmtree(ws_dir)
    if (ws_dir / "launch-spec.json").is_file() and not force_refresh:
        return
    ws_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(mdk_zip, "r") as zf:
        zf.extractall(ws_dir)

    wrapper_props = ws_dir / "gradle" / "wrapper" / "gradle-wrapper.properties"
    if wrapper_props.is_file():
        wrapper_props.write_text(
            "distributionBase=GRADLE_USER_HOME\n"
            "distributionPath=wrapper/dists\n"
            f"distributionUrl={GRADLE_DIST_URL}\n"
            "networkTimeout=10000\n"
            "zipStoreBase=GRADLE_USER_HOME\n"
            "zipStorePath=wrapper/dists\n"
            f"distributionSha256Sum={GRADLE_DIST_SHA256}\n",
            encoding="utf-8",
            newline="\n",
        )

    build_gradle = ws_dir / "build.gradle"
    text = build_gradle.read_text(encoding="utf-8")
    # Pin ForgeGradle to 6.0.54 rather than floating [6.0,6.2)
    text = text.replace("id 'net.minecraftforge.gradle' version '[6.0,6.2)'", "id 'net.minecraftforge.gradle' version '6.0.54'")
    if "tasks.register('exportLaunchSpec')" not in text:
        text = text.rstrip() + "\n" + EXPORT_LAUNCH_SPEC_TASK.lstrip()
    build_gradle.write_text(text, encoding="utf-8", newline="\n")


def _run_ws_gradle(ws_dir: Path, gradle_home: Path, jdk_home: Path, offline: bool = False) -> Path:
    spec_path = ws_dir / "launch-spec.json"
    if spec_path.is_file():
        return spec_path
    gradle_home.mkdir(parents=True, exist_ok=True)
    java_exe = jdk_home / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not java_exe.is_file():
        raise FileNotFoundError(f"Missing JDK 17 java executable: {java_exe}")
    wrapper_jar = (ws_dir / "gradle" / "wrapper" / "gradle-wrapper.jar").resolve()
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_home)
    env["GRADLE_USER_HOME"] = str(gradle_home)
    env["PATH"] = f"{jdk_home / 'bin'}{os.pathsep}{env.get('PATH', '')}"
    env["JAVA_TOOL_OPTIONS"] = "-Duser.language=en -Duser.country=US"

    cmd = [
        str(java_exe),
        "-cp",
        str(wrapper_jar),
        "org.gradle.wrapper.GradleWrapperMain",
        "compileJava",
        "prepareRunClient",
        "prepareRunServer",
        "genEclipseRuns",
        "exportLaunchSpec",
        "--no-daemon",
        "--max-workers=3",
        "--console=plain",
    ]
    if offline:
        cmd.append("--offline")
    print(f"Running Gradle SDK setup in {ws_dir} ...")
    subprocess.run(cmd, cwd=str(ws_dir), env=env, check=True)
    if not spec_path.is_file():
        raise FileNotFoundError(f"exportLaunchSpec did not create {spec_path}")
    return spec_path


def _split_sdk_and_libs(launch_spec_path: Path, mc_version: str, forge_version: str) -> tuple[Path, list[Path]]:
    spec = json.loads(launch_spec_path.read_text(encoding="utf-8"))
    expected_prefix = f"forge-{mc_version}-{forge_version}_mapped_"
    sdk_jar: Path | None = None
    libs_by_name: dict[str, Path] = {}
    for raw in list(spec.get("compileClasspath", [])) + list(spec.get("runtimeClasspath", [])):
        p = Path(raw)
        if not p.is_file() or p.suffix != ".jar":
            continue
        if p.name.startswith(expected_prefix):
            if sdk_jar is None:
                sdk_jar = p.resolve()
            continue
        libs_by_name.setdefault(p.name, p.resolve())
    if sdk_jar is None:
        raise FileNotFoundError(f"Could not find {expected_prefix}*.jar in {launch_spec_path}")
    return sdk_jar, [libs_by_name[k] for k in libs_by_name]


def _copy_and_pin(src_file: Path, dest_file: Path, lock_base: Path, required_entries: tuple[str, ...] = ()) -> dict[str, str]:
    dest_file.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src_file, dest_file)
    resolved = dest_file.resolve(strict=True)
    with zipfile.ZipFile(resolved) as archive:
        names = set(archive.namelist())
        if not names:
            raise ValueError(f"Empty JAR: {resolved}")
        for marker in required_entries:
            if marker not in names:
                raise ValueError(f"Wrong SDK archive {resolved.name}: missing {marker}")
    return {
        "path": resolved.relative_to(lock_base.resolve()).as_posix(),
        "sha256": _sha256(resolved),
    }


def prepare_sdks(
    work_root: Path,
    caches_dir: Path,
    jdk_home: Path,
    force_refresh: bool = False,
    emit_forward_lock: bool = False,
    gradle_home_override: Path | None = None,
    offline: bool = False,
) -> dict:
    sdk_root = work_root / "sdk"
    dep_cache = work_root / "dep-cache"
    sdk_root.mkdir(parents=True, exist_ok=True)
    dep_cache.mkdir(parents=True, exist_ok=True)

    gradle_zip = None
    for cand in (caches_dir / "gradle-8.8-bin.zip", dep_cache / "gradle-8.8-bin.zip"):
        if cand.is_file():
            gradle_zip = cand
            break

    mdk_1192 = _ensure_archive(
        FORGE_1192_MDK_URL,
        [caches_dir / f"forge-1.19.2-{FORGE_1192_VERSION}-mdk.zip", dep_cache / f"forge-1.19.2-{FORGE_1192_VERSION}-mdk.zip"],
        dep_cache / f"forge-1.19.2-{FORGE_1192_VERSION}-mdk.zip",
    )
    mdk_1201 = _ensure_archive(
        FORGE_1201_MDK_URL,
        [caches_dir / f"forge-1.20.1-{FORGE_1201_VERSION}-mdk.zip", dep_cache / f"forge-1.20.1-{FORGE_1201_VERSION}-mdk.zip"],
        dep_cache / f"forge-1.20.1-{FORGE_1201_VERSION}-mdk.zip",
    )

    for archive, expected in (
        (mdk_1192, FORGE_1192_MDK_SHA256),
        (mdk_1201, FORGE_1201_MDK_SHA256),
        (gradle_zip, GRADLE_DIST_SHA256),
    ):
        if archive and _sha256(archive) != expected:
            raise ValueError(f"Unexpected SHA-256 for {archive.name}")

    ws_1201 = sdk_root / "ws-1201"
    gh_1201 = gradle_home_override.resolve() if gradle_home_override else (sdk_root / "gradle-home-1201")
    _seed_gradle_dist(gh_1201, gradle_zip)
    _unpack_mdk(mdk_1201, ws_1201, force_refresh)
    spec_1201 = _run_ws_gradle(ws_1201, gh_1201, jdk_home, offline=offline)

    ws_1192 = sdk_root / "ws-1192"
    gh_1192 = gradle_home_override.resolve() if gradle_home_override else (sdk_root / "gradle-home-1192")
    _seed_gradle_dist(gh_1192, gradle_zip)
    _unpack_mdk(mdk_1192, ws_1192, force_refresh)
    spec_1192 = _run_ws_gradle(ws_1192, gh_1192, jdk_home, offline=offline)

    src_jar, src_libs = _split_sdk_and_libs(spec_1201, "1.20.1", FORGE_1201_VERSION)
    dst_jar, dst_libs = _split_sdk_and_libs(spec_1192, "1.19.2", FORGE_1192_VERSION)

    bundle_dir = sdk_root / "bundle"
    if bundle_dir.exists():
        shutil.rmtree(bundle_dir)

    lock_base = sdk_root.resolve()
    entry_1201 = _copy_and_pin(
        src_jar,
        bundle_dir / "1201" / src_jar.name,
        lock_base,
        (
            "net/minecraft/client/gui/GuiGraphics.class",
            "net/minecraft/world/level/material/MapColor.class",
        ),
    )
    entry_1192 = _copy_and_pin(
        dst_jar,
        bundle_dir / "1192" / dst_jar.name,
        lock_base,
        (
            "net/minecraft/world/level/material/Material.class",
            "net/minecraft/client/gui/GuiComponent.class",
        ),
    )
    if entry_1201["sha256"] == entry_1192["sha256"]:
        raise RuntimeError("Identical source and target Forge SDK jars")

    cp_1201 = [_copy_and_pin(lib, bundle_dir / "1201-libs" / lib.name, lock_base) for lib in src_libs]
    cp_1192 = [_copy_and_pin(lib, bundle_dir / "1192-libs" / lib.name, lock_base) for lib in dst_libs]

    lock_body = {
        "schema": "modporter.sdk-pair.v1",
        "route": "forge-1.20.1-to-forge-1.19.2",
        "source": entry_1201,
        "target": entry_1192,
        "sourceClasspath": cp_1201,
        "targetClasspath": cp_1192,
    }
    lock_path = sdk_root / "sdk-lock.json"
    lock_path.write_text(json.dumps(lock_body, indent=2) + "\n", encoding="utf-8", newline="\n")

    result = {
        "sdkLock": str(lock_path),
        "ws1201": str(ws_1201),
        "ws1192": str(ws_1192),
        "srcJar1201": src_jar.name,
        "dstJar1192": dst_jar.name,
        "srcLibCount": len(cp_1201),
        "dstLibCount": len(cp_1192),
    }

    if emit_forward_lock:
        fwd_body = {
            "schema": "modporter.sdk-pair.v1",
            "route": "forge-1.19.2-to-forge-1.20.1",
            "source": entry_1192,
            "target": entry_1201,
            "sourceClasspath": cp_1192,
            "targetClasspath": cp_1201,
        }
        fwd_path = sdk_root / "sdk-lock-1192-to-1201.json"
        fwd_path.write_text(json.dumps(fwd_body, indent=2) + "\n", encoding="utf-8", newline="\n")
        result["forwardSdkLock"] = str(fwd_path)

    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work-root", type=Path, default=DEFAULT_WORK_ROOT)
    parser.add_argument("--caches-dir", type=Path, default=DEFAULT_CACHES_DIR)
    parser.add_argument("--jdk-home", type=Path, default=DEFAULT_JDK17)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--emit-forward-lock", action="store_true")
    args = parser.parse_args(argv)
    summary = prepare_sdks(
        args.work_root,
        args.caches_dir,
        args.jdk_home,
        force_refresh=args.force,
        emit_forward_lock=args.emit_forward_lock,
        gradle_home_override=args.gradle_home,
        offline=args.offline,
    )
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
