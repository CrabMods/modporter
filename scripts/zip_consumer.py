"""Read, validate and launch the same component ZIP a user downloads."""
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import stat
import zipfile


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def digest(path):
    with Path(path).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def unique(pairs):
    value = dict(pairs)
    require(len(value) == len(pairs), "Duplicate JSON key in distribution")
    return value


def inspect(path, version=None, expected=None):
    if expected is not None:
        require(digest(path) == expected, "Distribution ZIP SHA-256 mismatch")
    with zipfile.ZipFile(path) as z:
        lock = json.loads(z.read("components.lock.json"), object_pairs_hook=unique)
        require(lock["api"] == lock["format"] == 1, "Unsupported component lock")
        require(version is None or lock["version"] == version, "Component version mismatch")
        files = lock["files"]
        names = z.namelist()
        require(len(set(k.casefold() for k in names)) == len(names)
                and sorted(names) == sorted([*files, "components.lock.json"]), "ZIP contents differ from lock")
        require({"modporter", "modporter.cmd", "core/modporter.jar", "sdk/scripts/zip_sdk.py"}
                <= set(files), "Missing SDK launcher or core")
        for key, expected_hash in files.items():
            p = PurePosixPath(key)
            require(not p.is_absolute() and p.as_posix() == key and ".." not in p.parts
                    and "\\" not in key and ":" not in key and not key.endswith("-all.jar")
                    and not stat.S_ISLNK(z.getinfo(key).external_attr >> 16), f"Unsafe distribution entry {key}")
            require(sha(z.read(key)) == expected_hash, f"Changed ZIP entry {key}")
        owned = {}
        for name, item in lock["components"].items():
            backend = item["jar"]
            require(backend.startswith("components/") and backend in files, f"Missing component {name}")
            for route in item["routes"]:
                require(route not in owned, f"Duplicate route {route}")
                owned[route] = backend
        require(set(owned.values()) == {n for n in files if n.startswith("components/")}, "Unbound components")
        return lock


def routes(path):
    with zipfile.ZipFile(path) as z:
        tables = []
        for name in z.namelist():
            if name.startswith("core/") and name.endswith(".jar"):
                with zipfile.ZipFile(io.BytesIO(z.read(name))) as part:
                    if "routes/migrations.json" in part.namelist():
                        tables.append(json.loads(part.read("routes/migrations.json")))
        require(len(tables) == 1, "Missing or ambiguous route catalog")
        return tables[0]


def extract(path, directory, expected, version=None):
    lock = inspect(path, version, expected)
    out = Path(directory).resolve()
    out.mkdir(parents=True, exist_ok=False)
    with zipfile.ZipFile(path) as z:
        for entry in z.infolist():
            dst = (out / entry.filename).resolve()
            require(dst.is_relative_to(out), "ZIP entry escaped extraction root")
            z.extract(entry, out)
    (out / "modporter").chmod(0o755)
    for key, checksum in lock["files"].items():
        require(digest(out / key) == checksum, f"Extracted file mismatch: {key}")
    return launcher(out)


def launcher(root):
    return Path(root) / ("modporter.cmd" if os.name == "nt" else "modporter")


def backend(root, route):
    lock = json.loads((Path(root) / "components.lock.json").read_bytes())
    entry, = [c for c in lock["components"].values() if route in c["routes"]]
    return Path(root) / entry["jar"]


def classpath(root):
    return os.pathsep.join(str(Path(root) / d / "*") for d in ("core", "lib", "components"))


def prepared_lock(archive, route, *, prefetch=False):
    """The Forge backport fixture compiles its source before porting, so it prefetches via the public CLI."""
    import subprocess
    root = archive.parent / "cli"
    cache = Path(os.environ["MODPORTER_SDK_CACHE"]).resolve()
    key = digest(root / "components.lock.json")[:16]
    lock = cache / (route + "-" + key) / "sdk.json"
    require(not lock.exists(), f"Expected a cold SDK cache for {route}")
    if prefetch:
        start, end = (x.replace("-", "@", 1) for x in route.split("-to-"))
        subprocess.run([launcher(root), "sdk", "--from", start, "--to", end], check=True)
        require(lock.is_file(), "Public SDK preparation did not produce the expected route cache")
    return lock
