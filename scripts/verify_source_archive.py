"""Verify every Git blob of a plan-pinned source archive before deriving a runtime baseline."""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
from zipfile import ZipFile


def require(valid, message):
    if not valid:
        raise ValueError(message)


def object_id(kind, data):
    return hashlib.sha1(kind + b" " + str(len(data)).encode() + b"\0" + data).digest()


def tree_id(entries):
    # Git sorts a directory as if its name ended with '/'.
    payload = bytearray()
    for name, item in sorted(entries.items(), key=lambda kv: (kv[0] + ("/" if isinstance(kv[1], dict) else "")).encode()):
        mode, digest = (b"40000", tree_id(item)) if isinstance(item, dict) else item
        payload += mode + b" " + name.encode() + b"\0" + digest
    return object_id(b"tree", bytes(payload))


def plain(path):
    info = path.lstat()
    require(not path.is_symlink() and not getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT,
            f"Not a plain path: {path}")
    return info


def archive_inventory(archive, source, ancestry=()):
    """Rebuild each Git tree, including mode 160000 links to exact submodule commits."""
    require(stat.S_ISREG(plain(archive).st_mode), "Missing plain archive")
    require(re.fullmatch(r"[0-9a-f]{40}", source["commit"]) and re.fullmatch(r"[0-9a-f]{40}", source["tree"]),
            "Expected pinned commit and tree")
    require(source["commit"] not in ancestry, "Cyclic submodule pin")
    raw = archive.read_bytes()
    digest = hashlib.sha256(raw).hexdigest()
    require(digest == source.get("archiveSha256"), "Unexpected archive SHA-256")
    listing = {}
    normalized = []
    tree = {}
    seen = set()
    with ZipFile(io.BytesIO(raw)) as z:
        require(z.comment == source["commit"].encode(), "Archive commit mismatch")
        for entry in z.infolist():
            name = entry.filename.rstrip("/")
            parts = name.split("/")
            require(parts[0].endswith("-" + source["commit"]) and
                    all(p and p.casefold() not in {".", "..", ".git"} and "\\" not in p and ":" not in p for p in parts),
                    f"Invalid source member {name!r}")
            require(name.casefold() not in seen, f"Duplicate path: {name}")
            seen.add(name.casefold())
            if entry.is_dir():
                continue
            flags = entry.external_attr >> 16
            require(len(parts) > 1 and stat.S_IFMT(flags) in (0, stat.S_IFREG), f"Unsupported member: {name}")
            rel = "/".join(parts[1:])
            original = z.read(entry)
            data = original
            # GitHub exports eol=crlf working-tree files. Normalize only the
            # explicitly declared suffixes; the full tree hash must still match.
            if rel.endswith((".gradle", ".bat")) and b"\r\n" in data:
                data = data.replace(b"\r\n", b"\n")
                normalized.append(rel)
            obj = object_id(b"blob", data)
            node = tree
            for component in parts[1:-1]:
                node = node.setdefault(component, {})
                require(isinstance(node, dict), f"Conflicting file and directory: {name}")
            require(parts[-1] not in node, f"Duplicate entry: {name}")
            node[parts[-1]] = (b"100755" if flags & 0o111 else b"100644", obj)
            listing[rel] = dict(blob=obj.hex(), sha256=hashlib.sha256(data).hexdigest(),
                                exportedSha256=hashlib.sha256(original).hexdigest(), bytes=len(data))
    modules = {}
    for module in source.get("submodules", []):
        rel = module["path"]
        parts = rel.split("/")
        require(all(re.fullmatch(r"[a-zA-Z0-9._-]+", p) and p.casefold() not in {".", "..", ".git"}
                    for p in parts), f"Invalid submodule path: {rel}")
        name = module["archiveFile"]
        require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]*\.zip", name), f"Invalid submodule archive name: {name}")
        node = tree
        for component in parts[:-1]:
            node = node.setdefault(component, {})
            require(isinstance(node, dict), f"Submodule overlaps a file: {rel}")
        require(parts[-1].casefold() not in {key.casefold() for key in node},
                f"Submodule overlaps a source entry: {rel}")
        child = archive_inventory(archive.with_name(name), module, (*ancestry, source["commit"]))
        node[parts[-1]] = (b"160000", bytes.fromhex(child["commit"]))
        for path, record in child.pop("files").items():
            listing[rel + "/" + path] = record
        normalized.extend(rel + "/" + path for path in child["normalized"])
        modules[rel] = child
    observed = tree_id(tree).hex()
    require(observed == source["tree"], f"Archive Git tree differs: {observed}")
    require(listing, "Empty source archive")
    return dict(path=str(archive.resolve()), sha256=digest, bytes=len(raw), commit=source["commit"], tree=observed,
                fileCount=len(listing), normalized=sorted(normalized), files=listing, submodules=modules)


def verify(root, archive, source):
    """Only the audited, pinned archives are authoritative. No network or Git writes."""
    root, archive = Path(root), Path(archive)
    require(stat.S_ISDIR(plain(root).st_mode), "Missing plain source root")
    require(not (root / ".git").exists(), "Use checkout verification for a Git source")
    inventory = archive_inventory(archive, source)
    listing = inventory["files"]
    found = set()
    def abort(error):
        raise error

    for parent, dirs, files in os.walk(root, onerror=abort):
        for leaf in dirs:
            require(leaf.casefold() != ".git", "Use checkout verification for a nested Git source")
            require(stat.S_ISDIR(plain(Path(parent, leaf)).st_mode), "Non-directory in source")
        for leaf in files:
            path = Path(parent, leaf)
            rel = path.relative_to(root).as_posix()
            require(stat.S_ISREG(plain(path).st_mode) and rel in listing, f"Extra file: {rel}")
            require(hashlib.sha256(path.read_bytes()).hexdigest() == listing[rel]["exportedSha256"],
                    f"Source differs from the archive: {rel}")
            found.add(rel)
    require(found == set(listing), f"Missing archive members: {sorted(set(listing) - found)[:5]}")
    return dict(schema="modporter.archive-source.v1", repository=source["repository"],
                module=source.get("module", ""), sharedModule=source.get("commonModule", ""), **inventory)


def pinned(root, archive, mod_id):
    plan = json.loads((Path(__file__).resolve().parents[1] / "docs" / "strict-batch2.json").read_bytes())
    matches = [r["source"] for r in plan["dependencyPorts"] if r["id"] == mod_id and r.get("source")]
    require(len(matches) == 1 and matches[0].get("archiveSha256"), "No pinned source archive for this dependency")
    return verify(root, archive, matches[0])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("archive", type=Path)
    parser.add_argument("mod_id")
    args = parser.parse_args()
    print(json.dumps(pinned(args.root, args.archive, args.mod_id), separators=(",", ":")))
