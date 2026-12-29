"""Self-contained, pinned SDK bootstrapper for fabric-26.2-to-neoforge-26.2.

Downloads only from official public Mojang, Fabric Maven, NeoForged Maven, and Gradle URLs,
verifies pinned SHA-256 checksums, exports unobfuscated Java 25 Fabric 26.2 and NeoForge 26.2
SDK JARs and classpaths, and writes sdk-lock.json.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import urllib.request
import zipfile
import zlib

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


def _canonical_manifest_bytes(raw: bytes) -> bytes:
    """Normalize Fabric Loom's unordered Fabric-Loom-Client-Only-Entries manifest header only."""
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError:
        return raw
    unfolded = text.replace("\r\n", "\n").replace("\r", "\n").replace("\n ", "")
    lines = []
    for line in unfolded.split("\n"):
        if line.startswith("Fabric-Loom-Client-Only-Entries: "):
            tokens = sorted(line.split(": ", 1)[1].split(";"))
            lines.append("Fabric-Loom-Client-Only-Entries: " + ";".join(tokens))
        else:
            lines.append(line)
    return "\n".join(lines).encode("utf-8")


def _directory_sizes(size: int, compressed: int, extra: bytes, name: str, *,
                     is_central: bool = False, local_offset: int = 0, disk_start: int = 0) -> tuple[int, int]:
    """ZIP64 stores sentinel values in size, compressed size, offset, disk order."""
    sentinel = 0xFFFFFFFF
    field = None
    pos = 0
    while pos + 4 <= len(extra):
        tag, length = struct.unpack_from("<HH", extra, pos)
        pos += 4
        if pos + length > len(extra):
            raise ValueError(f"Truncated JAR directory extra field: {name}")
        if tag == 0x0001:
            if field is not None:
                raise ValueError(f"Duplicate JAR directory ZIP64 field: {name}")
            field = extra[pos:pos + length]
        pos += length
    if pos != len(extra):
        raise ValueError(f"Truncated JAR directory extra field: {name}")
    size_bytes = 8 * (size == sentinel)
    expected = size_bytes + 8 * (compressed == sentinel)
    if is_central:
        expected += 8 * (local_offset == sentinel) + 4 * (disk_start == 0xFFFF)
    if expected and (field is None or len(field) < expected):
        raise ValueError(f"Missing JAR directory ZIP64 sizes or location: {name}")
    if field is not None and len(field) != expected:
        raise ValueError(f"Invalid JAR directory ZIP64 field length: {name}")
    if size == sentinel:
        size, = struct.unpack_from("<Q", field)
    if compressed == sentinel:
        compressed, = struct.unpack_from("<Q", field, size_bytes)
    return size, compressed


def _validate_central_sizes(archive: zipfile.ZipFile, label: str) -> None:
    # ZipInfo expands central ZIP64 sizes. Check the raw sentinel layout independently
    # even when a sentinel's required extra field is missing entirely.
    if not any(e.is_dir() for e in archive.infolist()):
        return
    raw = archive.fp
    raw.seek(archive.start_dir)
    for entry in archive.infolist():
        header = raw.read(46)
        if len(header) != 46 or header[:4] != b"PK\x01\x02":
            raise ValueError(f"Invalid JAR central directory: {label}")
        compressed, size, nlen, xlen, clen = struct.unpack_from("<IIHHH", header, 20)
        if entry.is_dir():
            disk_start, local_offset = struct.unpack_from("<H6xI", header, 34)
            sizes = _directory_sizes(size, compressed, entry.extra, f"{entry.filename} in {label}",
                                     is_central=True, local_offset=local_offset, disk_start=disk_start)
            if sizes != (entry.file_size, entry.compress_size):
                raise ValueError(f"Inconsistent JAR central directory: {label}")
        raw.seek(nlen + xlen + clen, io.SEEK_CUR)


def _validate_directory(archive: zipfile.ZipFile, entry: zipfile.ZipInfo, end: int, label: str) -> None:
    """ZipExtFile clips output to file_size, so also verify the physical directory record."""
    name = f"{entry.filename} in {label}"
    if entry.file_size != 0 or entry.CRC != 0:
        raise ValueError(f"Non-empty JAR directory: {name}")

    raw = archive.fp
    raw.seek(entry.header_offset)
    header = raw.read(30)
    if len(header) != 30 or header[:4] != b"PK\x03\x04":
        raise ValueError(f"Invalid JAR directory header: {name}")
    flags, method, crc, compressed, size, name_len, extra_len = struct.unpack_from("<HH4xIIIHH", header, 6)
    start = entry.header_offset + 30 + name_len + extra_len
    descriptor = bool(flags & 0x08)
    if method != entry.compress_type or descriptor != bool(entry.flag_bits & 0x08):
        raise ValueError(f"Inconsistent JAR directory header: {name}")
    raw.seek(entry.header_offset + 30 + name_len)
    extra = raw.read(extra_len)
    if len(extra) != extra_len:
        raise ValueError(f"Truncated JAR directory header: {name}")
    size, compressed = _directory_sizes(size, compressed, extra, name)
    # A streaming writer may defer the compressed size (including a ZIP64 zero) to the descriptor.
    if crc or size or (compressed != entry.compress_size and not (descriptor and compressed == 0)):
        raise ValueError(f"Inconsistent JAR directory header: {name}")
    if method == zipfile.ZIP_STORED:
        if descriptor or entry.compress_size or start != end:
            raise ValueError(f"Non-empty JAR directory: {name}")
        return
    remaining = entry.compress_size
    trailer_size = end - start - remaining
    if trailer_size < 0 or (not descriptor and trailer_size != 0):
        raise ValueError(f"Invalid JAR directory data extent: {name}")
    raw.seek(start)
    inflater = zlib.decompressobj(-zlib.MAX_WBITS)
    while remaining:
        # Bound input per call, never truncate the decoded output to the declared size.
        chunk = raw.read(min(4096, remaining))
        if not chunk:
            raise ValueError(f"Truncated JAR directory: {name}")
        remaining -= len(chunk)
        if inflater.decompress(chunk):
            raise ValueError(f"Non-empty JAR directory: {name}")
        if inflater.unused_data or inflater.unconsumed_tail:
            raise ValueError(f"Trailing JAR directory data: {name}")
    if not inflater.eof:
        raise ValueError(f"Incomplete JAR directory stream: {name}")
    if descriptor:
        # The optional signature precedes CRC and the two 32-bit or ZIP64 lengths.
        if trailer_size not in (12, 16, 20, 24):
            raise ValueError(f"Invalid JAR directory descriptor length: {name}")
        trailer = raw.read(trailer_size)
        fields = trailer.removeprefix(b"PK\x07\x08")
        layout = "<III" if trailer_size <= 16 else "<IQQ"
        if (len(trailer) != trailer_size or len(fields) != struct.calcsize(layout)
                or struct.unpack(layout, fields) != (0, entry.compress_size, 0)):
            raise ValueError(f"Invalid JAR directory data descriptor: {name}")


def _inspect_classpath(cp_jars: list[Path]) -> dict[str, tuple[Path, set[str]]]:
    """Retain the first Gradle occurrence of each archive and prove unique class ownership."""
    ordered: dict[str, tuple[Path, set[str]]] = {}
    owners: dict[str, str] = {}
    inspected: set[str] = set()
    direct_canonical: set[str] = set()
    pending_nested: list[tuple[str, bytes, str]] = []

    def scan_archive(source: Path | io.BytesIO, label: str) -> tuple[str, set[str], list[tuple[str, bytes, str]]]:
        classes: set[str] = set()
        nested_blobs: list[tuple[str, bytes, str]] = []
        entry_hashes: list[tuple[str, str]] = []
        try:
            with zipfile.ZipFile(source) as archive:
                if not archive.infolist():
                    raise ValueError(f"Empty SDK archive: {label}")
                seen_entries: set[str] = set()
                for entry in archive.infolist():
                    if entry.filename in seen_entries:
                        raise ValueError(f"Duplicate JAR entry: {entry.filename} in {label}")
                    seen_entries.add(entry.filename)
                for entry in archive.infolist():
                    name = entry.filename
                    if entry.is_dir() and entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
                        raise ValueError(f"Unsupported JAR directory compression: {name} in {label}")
                    # Read to EOF for CRC verification, even for directories.
                    with archive.open(entry) as stream:
                        if name.endswith(".jar") and name.startswith(("META-INF/jars/", "META-INF/jarjar/")):
                            data = stream.read()
                            entry_sha = hashlib.sha256(data).hexdigest()
                            nested_blobs.append((f"{label}!/{name}", data, entry_sha))
                        elif name == "META-INF/MANIFEST.MF":
                            raw_mf = stream.read()
                            entry_sha = hashlib.sha256(_canonical_manifest_bytes(raw_mf)).hexdigest()
                        else:
                            h = hashlib.sha256()
                            while chunk := stream.read(65536):
                                h.update(chunk)
                            entry_sha = h.hexdigest()
                    entry_hashes.append((name, entry_sha))
                    if (name.endswith(".class") and not name.startswith("META-INF/")
                            and name != "module-info.class"):
                        classes.add(name)
                # Inspect physical records after CRC checks, before publishing any canonical digest.
                _validate_central_sizes(archive, label)
                end = archive.start_dir
                for entry in sorted(archive.infolist(), key=lambda item: item.header_offset, reverse=True):
                    if entry.is_dir():
                        _validate_directory(archive, entry, end, label)
                    end = entry.header_offset
        except (OSError, zipfile.BadZipFile, RuntimeError, EOFError, zlib.error) as exc:
            raise ValueError(f"Unreadable SDK archive: {label}") from exc
        canon = hashlib.sha256()
        for name, entry_sha in sorted(entry_hashes):
            canon.update(f"{name}\0{entry_sha}\n".encode("utf-8"))
        return canon.hexdigest(), classes, nested_blobs

    def register_classes(label: str, classes: set[str]) -> None:
        for name in sorted(classes):
            if name in owners:
                raise ValueError(f"Duplicate SDK class {name}: {owners[name]} and {label}")
            owners[name] = label

    for jar in cp_jars:
        if not jar.is_file() or jar.suffix != ".jar":
            raise ValueError(f"Expected a readable Gradle classpath JAR: {jar}")
        digest = _sha256(jar)
        if digest not in ordered:
            ordered[digest] = (jar, set())
    # Explicit Gradle entries take precedence over embedded JiJ copies with identical content.
    inspected.update(ordered)
    for digest, (jar, classes) in ordered.items():
        canonical, direct_classes, nested_blobs = scan_archive(jar, str(jar))
        direct_canonical.add(canonical)
        register_classes(str(jar), direct_classes)
        classes.update(direct_classes)
        pending_nested.extend(nested_blobs)
    idx = 0
    while idx < len(pending_nested):
        nested_label, data, nested_sha = pending_nested[idx]
        idx += 1
        if nested_sha in inspected:
            continue
        inspected.add(nested_sha)
        canonical, nested_classes, deeper_blobs = scan_archive(io.BytesIO(data), nested_label)
        if canonical in direct_canonical:
            continue
        register_classes(nested_label, nested_classes)
        pending_nested.extend(deeper_blobs)
    return ordered


def _safe_jar_stem(name: str) -> str:
    stem = re.sub(r"[^A-Za-z0-9._-]+", "-", name).strip("-.")
    if not stem.endswith(".jar"):
        stem = stem + ".jar"
    return stem[:-4][:76] + ".jar"


def _collect_classpath_libs(
    cp_jars: list[Path],
    libs_dir: Path,
    out_jar: Path,
    markers: tuple[str, ...],
    pinned: tuple[Path, ...] = (),
) -> tuple[Path, list[Path]]:
    ordered = _inspect_classpath(cp_jars)
    main = [sha for sha, (_, names) in ordered.items() if names.issuperset(markers)]
    if len(main) != 1:
        raise ValueError(f"Expected one Minecraft SDK archive containing {markers}")
    known = {_sha256(p): p for p in pinned}
    if missing := known.keys() - ordered.keys():
        raise ValueError(f"Pinned SDK artifacts absent from Gradle classpath: {[known[h].name for h in missing]}")

    # sdk-pair.v1 separates the main JAR. Carry its zero-based slot in its locked relative path.
    position = list(ordered).index(main[0])
    primary = out_jar.parent / f"gradle-index-{position}" / out_jar.name
    known[main[0]] = primary
    collected: list[Path] = []
    for digest, (jar, _) in ordered.items():
        dest = known.get(digest, libs_dir / f"{digest[:12]}-{_safe_jar_stem(jar.name)}")
        dest.parent.mkdir(parents=True, exist_ok=True)
        if not dest.is_file() or _sha256(dest) != digest:
            shutil.copy2(jar, dest)
            if _sha256(dest) != digest:
                raise ValueError(f"SDK archive changed while copying: {jar}")
        if dest != primary:
            collected.append(dest)
    return primary, collected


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
    return _collect_classpath_libs(
        [Path(raw) for raw in spec["compileClasspath"]], libs_dir, out_jar, markers, tuple(pinned_source_jars),
    )


def _export_neoforge_262_jar(
    ws_dir: Path,
    repo_root: Path,
    jdk25_home: Path,
    gradle_home: Path,
    out_jar: Path,
    libs_dir: Path,
) -> tuple[Path, list[Path]]:
    markers = ("net/minecraft/resources/Identifier.class", "net/minecraft/world/item/Item.class")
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
    return _collect_classpath_libs([Path(raw) for raw in spec["compileClasspath"]], libs_dir, out_jar, markers)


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
