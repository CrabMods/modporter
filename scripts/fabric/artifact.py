"""Read-only generic admission gate from an independently trusted Fabric H1 build.

This binds existing evidence and exact file bytes. It does not run Gradle, sign
receipts, prove AP/namespace completeness, or decide native/strict acceptance.
"""
from __future__ import annotations

from contextlib import contextmanager
from hashlib import sha256
from pathlib import Path, PurePosixPath
import stat
import os
from zipfile import BadZipFile, ZipFile
import struct

from .route import (BUILD, HASH, MOD_FILE, PACK_METADATA, RECEIPT, client_pack_document, decode, digest,
                    inspect, json_object, metadata_build_policy, owned_locale_files, owned_texture_files,
                    packaged_license, packaged_metadata, pin_lock, properties, render_json, require,
                    reviewed_primary_archive,
                    source_layout, tree_digest)

H1_FROM = "fabric@1.20.1"
H1_TO = "fabric@1.21.1"
H1_TASK = ":remapJar"
CONTRACT = "modporter.fabric-built-handoff.v1"
MAX_JAR = 512 * 1024**2
MAX_LOADED_ENTRY = 4 * 1024**2
MAX_ZIP_INDEX = 8 * 1024**2
MAX_READ_MEMBERS = 32 * 1024**2
MAX_ZIP_ENTRIES = 8192
MAX_EOCD_TAIL = (1 << 16) + 22


def _check_small_index(archive, total_size: int) -> None:
    # Fabric JARs in this pilot are ordinary single-disk ZIPs. Bound the
    # central directory *before* ZipFile parses it (not an extraction).
    length = min(total_size, MAX_EOCD_TAIL)
    archive.seek(total_size - length)
    tail = archive.read(length)
    at = tail.rfind(b"PK\x05\x06")
    require(0 <= at <= len(tail) - 22, "first-hop archive lacks a bounded ZIP index")
    _, disk, cd_disk, disk_n, n, cd_size, cd_off, note = struct.unpack_from(
        "<4s4H2LH", tail, at)
    record_offset = total_size - length + at
    require(at + 22 + note == len(tail) and disk == cd_disk == 0 and disk_n == n and
            0 < n <= MAX_ZIP_ENTRIES and 0 < cd_size <= MAX_ZIP_INDEX and
            cd_off + cd_size == record_offset,
            "first-hop archive outside supported ordinary ZIP size or directory shape")
    # Recount and reject malformed directory sizes before ZipFile allocates
    # objects for each member. No names or bodies are extracted here.
    archive.seek(cd_off)
    remaining = cd_size
    read_entries = 0
    while remaining:
        require(remaining >= 46, "truncated first-hop ZIP directory header")
        central = archive.read(46)
        require(len(central) == 46 and central[:4] == b"PK\x01\x02",
                "invalid first-hop ZIP directory header")
        name, extra, comment, disk_of_entry = struct.unpack_from("<4H", central, 28)
        extra_len = name + extra + comment
        require(name > 0 and disk_of_entry == 0 and 46 + extra_len <= remaining,
                "first-hop archive ZIP entry outside directory")
        archive.seek(extra_len, 1)
        remaining -= 46 + extra_len
        read_entries += 1
        require(read_entries <= n, "first-hop archive ZIP directory count mismatch")
    require(read_entries == n, "first-hop archive ZIP directory count mismatch")
    archive.seek(0)


@contextmanager
def _open_artifact(path: Path, limit: int):
    # One read-only file descriptor for both hashing and ZIP access. A digest
    # does not attest to an operator-untrusted source (see admit_first_build).
    require(stat.S_ISREG(path.lstat().st_mode), f"not a regular handoff file: {path.name}")
    flags = (os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0) |
             getattr(os, "O_NONBLOCK", 0))
    with os.fdopen(os.open(path, flags), "rb") as f:
        before = os.fstat(f.fileno())
        require(stat.S_ISREG(before.st_mode) and 0 < before.st_size <= limit,
                f"invalid handoff size: {path.name}")
        yield f, before.st_size
        after = os.fstat(f.fileno())
        require((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) ==
                (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns),
                f"handoff file changed during read: {path.name}")


def _read_artifact(path: Path, limit: int) -> bytes:
    with _open_artifact(path, limit) as (f, size):
        data = f.read(size + 1)
        require(len(data) == size, f"invalid handoff size: {path.name}")
    return data


def _bounded_hash(f, size: int) -> str:
    state = sha256()
    left = size
    while left:
        chunk = f.read(min(left, 1024 * 1024))
        require(chunk, "first-hop archive became truncated")
        state.update(chunk)
        left -= len(chunk)
    require(not f.read(1), "first-hop archive grew")
    f.seek(0)
    return state.hexdigest()


def route_fingerprint(lock_sha256: str) -> str:
    # Bind to the actually executing source rules and build profile, not caller labels.
    rules = Path(__file__).with_name("route.py").read_bytes()
    entry = Path(__file__).parent.parent.joinpath("fabric_port.py").read_bytes()
    validator = Path(__file__).read_bytes()
    return digest(render_json({"contract": CONTRACT, "from": H1_FROM, "to": H1_TO,
                               "rule_module_sha256": digest(rules),
                               "producer_entry_sha256": digest(entry),
                               "validator_module_sha256": digest(validator),
                               "lock_sha256": lock_sha256, "archive_task": H1_TASK}))


def expected_source_fields(tree, lock_raw: bytes) -> dict:
    # Only used on replay-validated source by the entry point.
    _, lock_sha = pin_lock(lock_raw)
    return {
        "source_tree_sha256": tree_digest(tree),
        "source_receipt_sha256": digest(tree[RECEIPT].contents),
        "build_script_sha256": digest(tree[BUILD].contents),
        "lock_sha256": lock_sha,
        "route_fingerprint": route_fingerprint(lock_sha),
    }


def _expected_owned_assets(tree, mod_id: str):
    layout = source_layout(decode(tree, BUILD))
    # Only use producer-admitted byte-preserving resource classes. Do not
    # infer source ownership from the JAR or constrain generated assets.
    def projection(eligible):
        return {path[len(root) + 1:]: tree[path].contents
                for root in layout.resources for path in eligible if path.startswith(root + "/")}
    client_pack = client_pack_document(tree, layout, "1.21.1")
    return (projection(owned_locale_files(tree, layout, mod_id)),
            projection(owned_texture_files(tree, layout, mod_id)),
            None if client_pack is None else tree[client_pack[0]].contents)


def _inspect_primary_jar(archive, expected_metadata: dict,
                         expected_locales: dict[str, bytes], expected_textures: dict[str, bytes],
                         expected_pack: bytes | None, expected_license: dict[str, bytes]) -> None:
    label = "first-hop primary Fabric JAR"
    try:
        with ZipFile(archive) as z:
            infos = z.infolist()
            require(0 < len(infos) <= MAX_ZIP_ENTRIES, f"{label}: invalid ZIP entry count")
            members = {}
            for item in infos:
                name = item.filename
                p = PurePosixPath(name)
                mode = item.external_attr >> 16
                require(name not in members and name.rstrip("/") == p.as_posix() and
                        not p.is_absolute() and p.parts and all(n not in (".", "..") for n in p.parts) and "\\" not in name and
                        not any(ord(ch) < 32 for ch in name) and not (
                            mode and stat.S_IFMT(mode) and not (
                                stat.S_ISDIR(mode) if item.is_dir() else stat.S_ISREG(mode)
                            )
                        ),
                        f"{label}: invalid, duplicate or nonregular ZIP entry")
                require(item.orig_filename == name,
                        f"{label}: malformed ZIP entry name")
                members[name] = item
            require(MOD_FILE.split("/")[-1] in members, f"{label}: missing Fabric runtime metadata")
            require("META-INF/mods.toml" not in members and "META-INF/neoforge.mods.toml" not in members,
                    f"{label}: mixed loader metadata")
            remaining = MAX_READ_MEMBERS
            def member(name: str) -> bytes:
                nonlocal remaining
                require(name in members and not members[name].is_dir(), f"{label}: missing {name}")
                require(members[name].file_size <= min(MAX_LOADED_ENTRY, remaining) and
                        not members[name].flag_bits & 1,
                        f"{label}: invalid member size or encryption: {name}")
                remaining -= members[name].file_size
                return z.read(members[name])

            meta = json_object(member("fabric.mod.json"), label)
            require(render_json(meta) == render_json(expected_metadata),
                    f"{label}: metadata does not match replayed source")
            for classes in meta["entrypoints"].values():
                for cls in classes:
                    path = cls.replace(".", "/") + ".class"
                    raw_class = member(path)
                    require(len(raw_class) >= 16 and raw_class[:4] == b"\xca\xfe\xba\xbe" and
                            int.from_bytes(raw_class[6:8], "big") == 65,
                            f"{label}: missing target Java 21 class header in {path}")
            if "icon" in meta:
                icon = meta["icon"]
                require(member(icon).startswith(b"\x89PNG\r\n\x1a\n"),
                        f"{label}: invalid packaged icon")
            if expected_pack is not None:
                aliases = [name for name in members if name.rstrip("/").casefold() == PACK_METADATA]
                require(aliases == [PACK_METADATA], f"{label}: missing or ambiguous root pack.mcmeta")
                require(member(PACK_METADATA) == expected_pack,
                        f"{label}: root pack.mcmeta bytes do not match replayed source")
            # Only the authored namespace's ordinary lang files are certified
            # byte-preserving. Other resources may be legitimately transformed.
            prefix = f"assets/{expected_metadata['id']}/lang/"
            for name, item in members.items():
                if not name.casefold().startswith(prefix):
                    continue
                if name == prefix and item.is_dir():
                    continue  # Gradle may include an explicit directory marker.
                require(name in expected_locales,
                        f"{label}: unexpected or nonportable owned language path: {name}")
            # Unlike the already-reviewed locale namespace, the texture
            # projection does not assert completeness of any JAR subtree.
            # Check aliases only of exact paths the source producer preserved.
            exact_textures = {name.casefold(): name for name in expected_textures}
            for name in members:
                expected_path = exact_textures.get(name.rstrip("/").casefold())
                require(expected_path is None or name == expected_path,
                        f"{label}: nonportable alias of an owned texture path: {name}")
            for name, value in expected_license.items():
                aliases = {path for path in members if path.split("/", 1)[0].casefold() == name.casefold()}
                require(aliases <= {name}, f"{label}: nonportable alias of reviewed root license: {name}")
                require(name in members and not members[name].is_dir(), f"{label}: missing {name}")
                require(members[name].file_size == len(value) and member(name) == value,
                        f"{label}: reviewed root license bytes do not match replayed source: {name}")
            for category, expected in (("language", expected_locales), ("texture", expected_textures)):
                for name, value in sorted(expected.items()):
                    require(name in members and not members[name].is_dir(), f"{label}: missing {name}")
                    require(members[name].file_size == len(value) and member(name) == value,
                            f"{label}: owned {category} bytes do not match replayed source: {name}")
    except (BadZipFile, RuntimeError, NotImplementedError, UnicodeError, RecursionError) as err:
        require(False, f"{label}: invalid or unsupported ZIP: {err}")


def admit_first_build(tree, lock_raw: bytes, jar_path: Path,
                      receipt_path: Path, trusted_receipt_sha256: str) -> dict:
    """Admit evidence only if the caller has supplied an independently trusted receipt pin.

    The trust in the pin is an operator boundary. Merely hashing a local JSON
    file does not attest that a trusted builder made it.
    """
    require(HASH.fullmatch(trusted_receipt_sha256), "invalid trusted first-hop build receipt SHA-256")
    original = _read_artifact(receipt_path, 1024**2)
    require(digest(original) == trusted_receipt_sha256,
            "first-hop build receipt does not match the supplied trusted pin")
    receipt = json_object(original, "first-hop build receipt")
    expected = expected_source_fields(tree, lock_raw)
    facts = inspect(tree)
    require(receipt.keys() == {
        "schema", "kind", "from", "to", "mod", "archive", "build", *expected
    } and type(receipt["schema"]) is int and receipt["schema"] == 1 and
            receipt["kind"] == CONTRACT and receipt["from"] == H1_FROM and
            receipt["to"] == H1_TO and receipt["mod"] == facts["mod"],
            "wrong first-hop build receipt route or schema")
    for key, value in expected.items():
        require(receipt[key] == value, f"first-hop build evidence disagrees on {key}")
    build = receipt["build"]
    require(isinstance(build, dict) and set(build) == {"exit_code", "archive_task", "log_sha256"} and
            type(build["exit_code"]) is int and build["exit_code"] == 0 and
            build["archive_task"] == H1_TASK and isinstance(build["log_sha256"], str) and
            HASH.fullmatch(build["log_sha256"]),
            "trusted receipt does not attest a successful :remapJar")
    archive = receipt["archive"]
    require(isinstance(archive, dict) and set(archive) == {"name", "sha256", "bytes"} and
            isinstance(archive["name"], str) and isinstance(archive["sha256"], str) and
            HASH.fullmatch(archive["sha256"]) and type(archive["bytes"]) is int and
            0 < archive["bytes"] <= MAX_JAR and archive["name"] == jar_path.name,
            "first-hop archive descriptor mismatch")
    layout = source_layout(decode(tree, BUILD))
    build_shape = metadata_build_policy(layout, facts["minecraft"])
    props = properties(tree)
    canonical_archive = reviewed_primary_archive(props, build_shape)
    if canonical_archive is not None:
        # The exact SDK-bound basename is stronger than a classifier suffix
        # heuristic (the author's version may itself end in "-api").
        require(archive["name"] == canonical_archive,
                "first-hop primary JAR name disagrees with the reviewed Gradle archive identity")
    else:
        require(jar_path.suffix == ".jar" and
                not jar_path.stem.lower().endswith(("-sources", "-dev", "-api", "-api-dev", "-javadoc", "-test", "-tests")),
                "first-hop archive is not the primary JAR")
    with _open_artifact(jar_path, MAX_JAR) as (f, size):
        require(size == archive["bytes"] and _bounded_hash(f, size) == archive["sha256"],
                "first-hop archive bytes do not match the trusted receipt")
        _check_small_index(f, size)
        metadata_path = facts["metadata"]
        raw_metadata = tree[metadata_path].contents
        expected_metadata = packaged_metadata(json_object(raw_metadata, metadata_path), raw_metadata,
                                              metadata_path, props, build_shape)
        _inspect_primary_jar(f, expected_metadata,
                             *_expected_owned_assets(tree, facts["mod"]),
                             packaged_license(tree, layout, props, build_shape))
    return {"kind": CONTRACT, "receipt_sha256": trusted_receipt_sha256,
            "jar_sha256": archive["sha256"], "jar_bytes": archive["bytes"],
            "first_hop_source_tree_sha256": expected["source_tree_sha256"],
            "route_fingerprint": expected["route_fingerprint"],
            "provenance": "EXTERNALLY_PINNED", "archive_check": "STRUCTURE_ONLY"}
