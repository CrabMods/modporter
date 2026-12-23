"""Pin, verify, and reproducibly bootstrap Forge 1.18.2 and Forge 1.19.2 development SDKs for --sdk-lock."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import zipfile

ROUTE_ID = "forge-1.18.2-to-forge-1.19.2"
SCHEMA_ID = "modporter.sdk-pair.v1"
FORGE_GRADLE_VERSION = "6.0.54"
FORGE_GRADLE_SHA256 = "1d54a97a225ed5180300e8070a1c818597d98ec45a11fedecb425254b7982da2"
FORGE_MAVEN_URL = "https://maven.minecraftforge.net/"
GRADLE_DIST_BASE_URL = "https://services.gradle.org/distributions"
SOURCE_MARKERS = (
    "net/minecraft/network/chat/TextComponent.class",
    "net/minecraftforge/event/RegistryEvent.class",
)
TARGET_MARKERS = (
    "net/minecraft/util/RandomSource.class",
    "net/minecraftforge/registries/RegisterEvent.class",
)
PINNED_SDK_INPUTS = {
    "1.18.2": {
        "platform": "forge@1.18.2",
        "forgeVersion": "1.18.2-40.3.0",
        "mappingChannel": "official",
        "mappingVersion": "1.18.2",
        "userdevUrl": "https://maven.minecraftforge.net/net/minecraftforge/forge/1.18.2-40.3.0/forge-1.18.2-40.3.0-userdev.jar",
        "userdevSha256": "6bb791a22476810fd4d7e63dafa4ec0c41a916a62f35b727498bee68c33c3aec",
        "clientUrl": "https://piston-data.mojang.com/v1/objects/2e9a3e3107cca00d6bc9c97bf7d149cae163ef21/client.jar",
        "clientSha256": "1d09e3639644b6b2254499469d0765cc005a286d19f3fa595b0ed8fb07971ec7",
    },
    "1.19.2": {
        "platform": "forge@1.19.2",
        "forgeVersion": "1.19.2-43.5.0",
        "mappingChannel": "official",
        "mappingVersion": "1.19.2",
        "userdevUrl": "https://maven.minecraftforge.net/net/minecraftforge/forge/1.19.2-43.5.0/forge-1.19.2-43.5.0-userdev.jar",
        "userdevSha256": "89b19584bab2300a7097bfada757802433ae963b8cbe5b9fa4776ba7cf648c40",
        "clientUrl": "https://piston-data.mojang.com/v1/objects/055b30d860ead928cba3849ba920c88b6950b654/client.jar",
        "clientSha256": "e1ac65de9b471b6916cc457fdcff00c1bafac17027aa79100c4df893b3d956db",
    },
}
_HEX64_RE = re.compile(r"^[0-9a-f]{64}$")


def sha256_file(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def java_major(home: Path) -> str | None:
    release_file = home / "release"
    if not release_file.is_file():
        return None
    try:
        lines = release_file.read_text(encoding="utf-8").splitlines()
    except OSError:
        return None
    for line in lines:
        if line.startswith("JAVA_VERSION="):
            raw = line.split("=", 1)[1].strip().strip('"')
            if not raw:
                return None
            return raw.removeprefix("1.").split(".", 1)[0]
    return None


def _matches_java_version(home: Path, required_major: int | None, min_major: int | None) -> tuple[bool, str | None]:
    major = java_major(home)
    if required_major is None and min_major is None:
        return True, major
    if major is None or not major.isdigit():
        return False, major
    major_num = int(major)
    if required_major is not None and major_num != required_major:
        return False, major
    if min_major is not None and major_num < min_major:
        return False, major
    return True, major


def resolve_java(
    explicit_home: Path | None,
    *env_keys: str,
    required_major: int | None = None,
    min_major: int | None = None,
    repo_root: Path | None = None,
) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    if explicit_home is not None:
        home = explicit_home.resolve(strict=True)
        bin_java = (home / "bin" / exe).resolve(strict=True)
        ok, major = _matches_java_version(home, required_major, min_major)
        if not ok:
            if required_major is not None:
                raise ValueError(f"Expected Java {required_major} at {home}, found {major!r}")
            raise ValueError(f"Expected Java >= {min_major} at {home}, found {major!r}")
        return bin_java

    candidates: list[Path] = []
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    if required_major == 17 and repo_root is not None:
        local_jdk = repo_root / ".modporter" / "jdk17"
        if local_jdk.is_dir():
            candidates.append(local_jdk)

    checked: list[str] = []
    for candidate in candidates:
        if not candidate.is_dir():
            continue
        home = candidate.resolve()
        bin_java = home / "bin" / exe
        if not bin_java.is_file():
            continue
        ok, major = _matches_java_version(home, required_major, min_major)
        if ok:
            return bin_java.resolve()
        checked.append(f"{home} (Java {major!r})")

    requirement = (
        f"Java {required_major}" if required_major is not None
        else (f"Java >= {min_major}" if min_major is not None else "Java")
    )
    detail = f"; rejected {', '.join(checked)}" if checked else ""
    raise FileNotFoundError(f"Could not locate {requirement} executable from env keys {env_keys}{detail}")


def merge_java_tool_options(existing: str | None) -> str:
    tokens = (existing or "").strip()
    additions: list[str] = []
    if "-Duser.language=" not in tokens:
        additions.append("-Duser.language=en")
    if "-Duser.country=" not in tokens:
        additions.append("-Duser.country=US")
    if not additions:
        return tokens
    if not tokens:
        return " ".join(additions)
    return f"{tokens} {' '.join(additions)}"


def _validate_jar_entry(path: Path, required_entries: tuple[str, ...] = ()) -> None:
    if path.suffix != ".jar":
        raise ValueError(f"JAR must have .jar suffix: {path}")
    with zipfile.ZipFile(path) as archive:
        names = set(archive.namelist())
        if not names:
            raise ValueError(f"Empty library: {path.name}")
        for marker in required_entries:
            if marker not in names:
                raise ValueError(f"Wrong development SDK: {path.name} (missing {marker})")


def _safe_relative_jar_path(raw: object, base: Path) -> tuple[str, Path]:
    if not isinstance(raw, str) or not raw:
        raise ValueError(f"Invalid SDK lock JAR path: {raw!r}")
    if "\\" in raw or ":" in raw:
        raise ValueError(f"Unsafe SDK lock JAR path: {raw!r}")
    posix = PurePosixPath(raw)
    if posix.is_absolute() or ".." in posix.parts:
        raise ValueError(f"SDK lock JAR path escapes lock directory: {raw!r}")
    resolved = (base / posix).resolve(strict=True)
    if not resolved.is_relative_to(base):
        raise ValueError(f"SDK lock JAR path escapes lock directory: {raw!r}")
    if resolved.suffix != ".jar":
        raise ValueError(f"SDK lock entry is not a JAR: {raw!r}")
    return posix.as_posix(), resolved


def pin_sdk(output, source, target, source_classpath, target_classpath):
    base = output.parent.resolve(strict=True)

    def pin(jar, required_entries=()):
        path = jar.resolve(strict=True)
        if not path.is_relative_to(base) or path.suffix != ".jar":
            raise ValueError(f"JAR must be inside the SDK lock directory: {jar}")
        _validate_jar_entry(path, required_entries)
        digest = sha256_file(path)
        return {"path": path.relative_to(base).as_posix(), "sha256": digest}

    old = pin(source, SOURCE_MARKERS)
    new = pin(target, TARGET_MARKERS)
    if old["sha256"] == new["sha256"]:
        raise ValueError("Identical SDKs")

    def libraries(paths):
        items = [pin(path) for path in paths]
        if len({entry["path"] for entry in [old, new, *items]}) != len(items) + 2:
            raise ValueError("Duplicate SDK or classpath entry")
        return items

    body = {
        "schema": SCHEMA_ID,
        "route": ROUTE_ID,
        "source": old,
        "target": new,
        "sourceClasspath": libraries(source_classpath),
        "targetClasspath": libraries(target_classpath),
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("w", encoding="utf-8", newline="\n") as stream:
        json.dump(body, stream, indent=2)
        stream.write("\n")
    return body


def verify_sdk_lock(lock_path: Path) -> dict:
    resolved_lock = lock_path.resolve(strict=True)
    base = resolved_lock.parent
    body = json.loads(resolved_lock.read_text(encoding="utf-8"))
    if not isinstance(body, dict):
        raise ValueError(f"SDK lock must be a JSON object: {resolved_lock}")
    if body.get("schema") != SCHEMA_ID:
        raise ValueError(f"Unexpected SDK lock schema: {body.get('schema')!r}")
    if body.get("route") != ROUTE_ID:
        raise ValueError(f"Unexpected SDK lock route: {body.get('route')!r}")

    for list_key in ("sourceClasspath", "targetClasspath"):
        if not isinstance(body.get(list_key), list):
            raise ValueError(f"SDK lock field {list_key!r} must be a list")

    seen_paths: set[str] = set()

    def check_entry(entry: object, label: str, required_markers: tuple[str, ...] = ()) -> str:
        if not isinstance(entry, dict):
            raise ValueError(f"SDK lock entry {label!r} must be an object")
        rel_str, jar_path = _safe_relative_jar_path(entry.get("path"), base)
        expected_sha = entry.get("sha256")
        if not isinstance(expected_sha, str) or not _HEX64_RE.fullmatch(expected_sha):
            raise ValueError(f"Invalid SHA-256 for {label} ({rel_str}): {expected_sha!r}")
        if rel_str in seen_paths:
            raise ValueError(f"Duplicate SDK or classpath entry: {rel_str}")
        seen_paths.add(rel_str)
        actual_sha = sha256_file(jar_path)
        if actual_sha != expected_sha:
            raise ValueError(
                f"SHA-256 mismatch for {label} ({rel_str}): expected {expected_sha}, got {actual_sha}"
            )
        _validate_jar_entry(jar_path, required_markers)
        return actual_sha

    src_sha = check_entry(body.get("source"), "source", SOURCE_MARKERS)
    dst_sha = check_entry(body.get("target"), "target", TARGET_MARKERS)
    if src_sha == dst_sha:
        raise ValueError("Identical source and target SDK SHA-256")

    for idx, entry in enumerate(body["sourceClasspath"]):
        check_entry(entry, f"sourceClasspath[{idx}]")
    for idx, entry in enumerate(body["targetClasspath"]):
        check_entry(entry, f"targetClasspath[{idx}]")
    return body


def _load_component_pins(repository: Path) -> dict:
    spec_path = repository / "backends" / ROUTE_ID / "component.json"
    spec = json.loads(spec_path.read_text(encoding="utf-8"))
    profiles = {p["platform"]: p for p in spec["profiles"]}
    src_profile = profiles["forge@1.18.2"]
    dst_profile = profiles["forge@1.19.2"]

    gradle_version = src_profile["gradleVersion"]
    gradle_sha = src_profile["gradleDistributionSha256"]
    if dst_profile["gradleVersion"] != gradle_version:
        raise ValueError("Mismatched gradleVersion across forge@1.18.2 and forge@1.19.2 profiles")
    if dst_profile["gradleDistributionSha256"] != gradle_sha:
        raise ValueError("Mismatched gradleDistributionSha256 across forge@1.18.2 and forge@1.19.2 profiles")
    if not _HEX64_RE.fullmatch(gradle_sha):
        raise ValueError(f"Invalid gradleDistributionSha256: {gradle_sha!r}")

    expected_src_loader = PINNED_SDK_INPUTS["1.18.2"]["forgeVersion"].split("-", 1)[1]
    expected_dst_loader = PINNED_SDK_INPUTS["1.19.2"]["forgeVersion"].split("-", 1)[1]
    if src_profile["loaderVersion"] != expected_src_loader:
        raise ValueError(
            f"component.json forge@1.18.2 loaderVersion {src_profile['loaderVersion']!r} != {expected_src_loader!r}"
        )
    if dst_profile["loaderVersion"] != expected_dst_loader:
        raise ValueError(
            f"component.json forge@1.19.2 loaderVersion {dst_profile['loaderVersion']!r} != {expected_dst_loader!r}"
        )

    return {
        "gradleVersion": gradle_version,
        "gradleDistributionSha256": gradle_sha,
        "fromForge": PINNED_SDK_INPUTS["1.18.2"]["forgeVersion"],
        "toForge": PINNED_SDK_INPUTS["1.19.2"]["forgeVersion"],
    }


def _verify_bootstrap_artifacts(
    gradle_home: Path,
    buildscript_classpath: list[Path],
    mc_version: str,
) -> dict:
    pin = PINNED_SDK_INPUTS[mc_version]
    fg_name = f"ForgeGradle-{FORGE_GRADLE_VERSION}.jar"
    fg_matches = [p.resolve(strict=True) for p in buildscript_classpath if p.name == fg_name]
    if len(fg_matches) != 1:
        raise RuntimeError(f"Expected unique {fg_name} in buildscript classpath, found {len(fg_matches)}")
    fg_actual = sha256_file(fg_matches[0])
    if fg_actual != FORGE_GRADLE_SHA256:
        raise RuntimeError(f"{fg_name} SHA-256 mismatch: expected {FORGE_GRADLE_SHA256}, got {fg_actual}")

    forge_ver = pin["forgeVersion"]
    userdev_path = (
        gradle_home
        / "caches"
        / "forge_gradle"
        / "maven_downloader"
        / "net"
        / "minecraftforge"
        / "forge"
        / forge_ver
        / f"forge-{forge_ver}-userdev.jar"
    )
    if not userdev_path.is_file():
        raise RuntimeError(f"Missing pinned Forge userdev artifact: {userdev_path}")
    userdev_actual = sha256_file(userdev_path)
    if userdev_actual != pin["userdevSha256"]:
        raise RuntimeError(
            f"forge-{forge_ver}-userdev.jar SHA-256 mismatch: expected {pin['userdevSha256']}, got {userdev_actual}"
        )

    client_path = (
        gradle_home
        / "caches"
        / "forge_gradle"
        / "minecraft_repo"
        / "versions"
        / mc_version
        / "client.jar"
    )
    if not client_path.is_file():
        raise RuntimeError(f"Missing pinned Minecraft client artifact: {client_path}")
    client_actual = sha256_file(client_path)
    if client_actual != pin["clientSha256"]:
        raise RuntimeError(
            f"Minecraft {mc_version} client.jar SHA-256 mismatch: expected {pin['clientSha256']}, got {client_actual}"
        )

    return {
        "forgeGradle": fg_actual,
        "userdev": userdev_actual,
        "client": client_actual,
    }


def bootstrap_sdks(
    work: Path,
    output_lock: Path,
    repository: Path,
    java17: Path,
    gradle_home: Path,
) -> Path:
    """Resolve and verify pinned Forge 1.18.2 and 1.19.2 named SDKs into output_lock."""
    output_lock = output_lock.resolve()
    if output_lock.exists():
        raise FileExistsError(output_lock)
    work = work.resolve()
    gradle_home = gradle_home.resolve()
    repository = repository.resolve(strict=True)
    java17 = java17.resolve(strict=True)
    pins = _load_component_pins(repository)

    wrapper_jar = (repository / "gradle" / "wrapper" / "gradle-wrapper.jar").resolve(strict=True)
    wrapper_sha = sha256_file(wrapper_jar)
    distribution = f"gradle-{pins['gradleVersion']}-bin.zip"
    distribution_url = f"{GRADLE_DIST_BASE_URL}/{distribution}".replace(":", r"\:")

    work.mkdir(parents=True, exist_ok=True)
    gradle_home.mkdir(parents=True, exist_ok=True)
    output_lock.parent.mkdir(parents=True, exist_ok=True)

    env = os.environ.copy()
    env["JAVA_HOME"] = str(java17.parent.parent)
    env["PATH"] = f"{java17.parent}{os.pathsep}{env.get('PATH', '')}"
    env["GRADLE_USER_HOME"] = str(gradle_home)
    env["JAVA_TOOL_OPTIONS"] = merge_java_tool_options(env.get("JAVA_TOOL_OPTIONS"))

    def prepare(label: str, mc_version: str) -> tuple[Path, list[Path]]:
        pin = PINNED_SDK_INPUTS[mc_version]
        forge_ver = pin["forgeVersion"]
        mapping_channel = pin["mappingChannel"]
        mapping_version = pin["mappingVersion"]
        folder = work / label
        folder.mkdir(parents=True, exist_ok=False)
        wrapper_dir = folder / "gradle" / "wrapper"
        wrapper_dir.mkdir(parents=True)
        dest_wrapper = wrapper_dir / "gradle-wrapper.jar"
        shutil.copyfile(wrapper_jar, dest_wrapper)
        if sha256_file(dest_wrapper) != wrapper_sha:
            raise RuntimeError("Copied gradle-wrapper.jar SHA-256 mismatch")
        (wrapper_dir / "gradle-wrapper.properties").write_text(
            "distributionBase=GRADLE_USER_HOME\n"
            "distributionPath=wrapper/dists\n"
            f"distributionUrl={distribution_url}\n"
            f"distributionSha256Sum={pins['gradleDistributionSha256']}\n"
            "zipStoreBase=GRADLE_USER_HOME\n"
            "zipStorePath=wrapper/dists\n",
            encoding="utf-8",
        )
        (folder / "settings.gradle").write_text("rootProject.name = 'sdk'\n", encoding="utf-8")
        (folder / "build.gradle").write_text(
            f"""buildscript {{
    repositories {{
        maven {{ url = '{FORGE_MAVEN_URL}' }}
        mavenCentral()
    }}
    dependencies {{ classpath 'net.minecraftforge.gradle:ForgeGradle:{FORGE_GRADLE_VERSION}' }}
}}
apply plugin: 'net.minecraftforge.gradle'
java.toolchain.languageVersion = JavaLanguageVersion.of(17)
minecraft {{ mappings channel: '{mapping_channel}', version: '{mapping_version}' }}
dependencies {{ minecraft 'net.minecraftforge:forge:{forge_ver}' }}
tasks.register('writeClasspath') {{
    doLast {{
        def payload = [
            compileClasspath: configurations.compileClasspath.files.collect {{ it.absolutePath }},
            buildscriptClasspath: buildscript.configurations.classpath.files.collect {{ it.absolutePath }},
        ]
        file('classpath.json').setText(groovy.json.JsonOutput.toJson(payload), 'UTF-8')
    }}
}}
""",
            encoding="utf-8",
        )
        subprocess.run(
            [
                str(java17),
                "-cp",
                str(dest_wrapper),
                "org.gradle.wrapper.GradleWrapperMain",
                "writeClasspath",
                "--no-daemon",
                "--max-workers=3",
                "--console=plain",
                "-Dorg.gradle.jvmargs=-Xmx3g",
            ],
            cwd=str(folder),
            env=env,
            check=True,
            timeout=960,
        )
        payload = json.loads((folder / "classpath.json").read_bytes())
        compile_files = [Path(p).resolve(strict=True) for p in payload["compileClasspath"]]
        buildscript_files = [Path(p).resolve(strict=True) for p in payload["buildscriptClasspath"]]
        _verify_bootstrap_artifacts(gradle_home, buildscript_files, mc_version)

        expected_named = f"forge-{forge_ver}_mapped_{mapping_channel}_{mapping_version}.jar"
        named_matches = [p for p in compile_files if p.name == expected_named]
        if len(named_matches) != 1:
            raise RuntimeError(f"Expected unique named SDK JAR {expected_named}, found {len(named_matches)}")
        named = named_matches[0]

        stage_dir = output_lock.parent / label
        stage_dir.mkdir(parents=True, exist_ok=False)

        def stage(src_path: Path, index: int) -> Path:
            dest = stage_dir / f"{index:03d}-{src_path.name}"
            shutil.copyfile(src_path, dest)
            if sha256_file(src_path) != sha256_file(dest):
                raise RuntimeError(f"Changed classpath file during staging: {src_path.name}")
            return dest

        staged_named = stage(named, 0)
        staged_cp = [
            stage(path, index)
            for index, path in enumerate(compile_files, 1)
            if path != named and path.suffix == ".jar"
        ]
        return staged_named, staged_cp

    src_named, src_cp = prepare("from", "1.18.2")
    dst_named, dst_cp = prepare("to", "1.19.2")
    pin_sdk(output_lock, src_named, dst_named, src_cp, dst_cp)
    verify_sdk_lock(output_lock)
    return output_lock


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify", type=Path, default=None, help="Verify an existing SDK lock JSON")
    parser.add_argument("--bootstrap", action="store_true", help="Resolve and pin Forge 1.18.2 and 1.19.2 SDKs")
    parser.add_argument("--work", type=Path, default=None, help="Temporary workspace for --bootstrap")
    parser.add_argument("--java-17", type=Path, default=None, help="JDK 17 home for --bootstrap")
    parser.add_argument("--gradle-home", type=Path, default=None, help="Isolated GRADLE_USER_HOME for --bootstrap")
    parser.add_argument("--repo", type=Path, default=None, help="Repository root containing component.json and wrapper")
    parser.add_argument("--source", type=Path, default=None)
    parser.add_argument("--target", type=Path, default=None)
    parser.add_argument("--output", type=Path, default=None)
    parser.add_argument("--source-classpath", type=Path, action="append", default=[])
    parser.add_argument("--target-classpath", type=Path, action="append", default=[])
    args = parser.parse_args(argv)

    if args.verify is not None:
        if args.bootstrap or args.source is not None or args.target is not None:
            parser.error("--verify cannot be combined with --bootstrap, --source, or --target")
        verify_sdk_lock(args.verify)
        print("Verified", args.verify)
        return 0

    if args.bootstrap:
        if args.work is None or args.output is None:
            parser.error("--bootstrap requires --work and --output")
        if args.source is not None or args.target is not None:
            parser.error("--bootstrap cannot be combined with --source or --target")
        repo_root = (args.repo or Path(__file__).resolve().parents[1]).resolve(strict=True)
        java17 = resolve_java(
            args.java_17,
            "MODPORTER_JAVA_17_HOME",
            "MODPORTER_GATE_JAVA_17_HOME",
            "JAVA_HOME_17_X64",
            "JAVA_HOME",
            required_major=17,
            repo_root=repo_root,
        )
        if args.gradle_home is not None:
            gradle_home = args.gradle_home.resolve()
        elif os.environ.get("GRADLE_USER_HOME", "").strip():
            gradle_home = Path(os.environ["GRADLE_USER_HOME"]).resolve()
        else:
            gradle_home = (args.work / "gradle-home").resolve()
        bootstrap_sdks(args.work, args.output, repo_root, java17, gradle_home)
        print("Bootstrapped and verified", args.output)
        return 0

    if args.source is None or args.target is None or args.output is None:
        parser.error("--source, --target, and --output are required when not using --verify or --bootstrap")
    pin_sdk(args.output, args.source, args.target, args.source_classpath, args.target_classpath)
    verify_sdk_lock(args.output)
    print("Pinned", args.output)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
