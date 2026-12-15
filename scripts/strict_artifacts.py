"""Per-mod evidence reuse. ZIP packaging metadata is not part of a mod's runtime payload."""
import hashlib
import json
from pathlib import Path, PurePosixPath
import zipfile


def sha256(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fingerprint(value):
    raw = json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":"))
    return hashlib.sha256(raw.encode()).hexdigest()


def jar_contents(path):
    """Bind each named entry, including manifests and services, independently of compression and dates."""
    entries = {}
    with zipfile.ZipFile(path) as jar:
        for info in jar.infolist():
            name = info.filename
            if info.is_dir():
                continue
            key = PurePosixPath(name)
            if (name in entries or not name or "\\" in name or key.is_absolute()
                    or ".." in key.parts or str(key) != name or info.flag_bits & 1):
                raise ValueError(f"Ambiguous JAR entry {name!r}")
            with jar.open(info) as stream:
                entries[name] = hashlib.file_digest(stream, "sha256").hexdigest()
    if not entries:
        raise ValueError("Empty JAR")
    return fingerprint(entries)


def runtime_payload(path):
    """Signed archives keep their exact byte identity. Refuse ambiguous entries."""
    with zipfile.ZipFile(path) as archive:
        if any(name.upper().startswith("META-INF/") and
               (name.upper().endswith((".SF", ".RSA", ".DSA", ".EC")) or
                name.upper().startswith("META-INF/SIG-")) for name in archive.namelist()):
            return sha256(path)
    return jar_contents(path)


def runtime_key(route, case, candidate, dependencies, *, environment, scenario):
    """The producer belongs in the conversion record, never in the native cache key."""
    if not route or not case or not environment or not scenario:
        raise ValueError("A route, case, runtime and scenario are required")
    return fingerprint({
        "format": "modporter.native-payload.v1",
        "route": route, "case": case,
        "candidate": runtime_payload(candidate),
        "dependencies": [(Path(p).name, runtime_payload(p)) for p in dependencies],
        "environment": environment, "scenario": scenario,
    })


def verify_reuse(previous_key, current_key, receipt, expected_sha256, read_evidence):
    """Return an independently checked historical result without changing its artifact binding."""
    if not previous_key or previous_key != current_key:
        return None
    if not Path(receipt).is_file() or sha256(receipt) != expected_sha256:
        return None
    result = read_evidence()
    if not result or sha256(receipt) != expected_sha256:
        raise ValueError("Native evidence failed revalidation or changed while being read")
    return result


def item_counts(pair):
    """Count recorded item actions separately from native block placements."""
    client = pair["integrated"]
    content = client["checks"]["worldContent"]
    items = set(content["inventory"]["ITEM"])
    cleared = sorted(key[5:] for key, value in content["observations"].items()
                     if key.startswith("ITEM/") and value.get("selfCleared") is True)
    if not set(cleared) <= items:
        raise ValueError("Unexpected self-clearing item")
    actions = {item: [] for item in items}
    for subject, action, *_ in client["nativeInputs"]:
        if subject.startswith("ITEM/"):
            actions[subject[5:]].append(action)
    required = ["ATTACK_AIR", "ATTACK_BLOCK", "ATTACK_ENTITY", "USE_AIR", "USE_ENTITY", "USE_BLOCK"]
    for item, trace in actions.items():
        if trace != ([] if item in cleared else required):
            raise ValueError(f"Incomplete item trace for {item}")
    return {"items": len(items), "selfClearingItems": cleared,
            "inputs": sum(len(trace) for trace in actions.values())}
