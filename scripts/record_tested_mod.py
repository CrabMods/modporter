"""Reduce a sealed full route acceptance to a website-safe benchmark record."""

import argparse
from contextlib import contextmanager
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

import verify_dimension_gate as world_gates


ROOT = Path(__file__).resolve().parents[1]
CATALOG = ROOT / "docs/tested-mods.json"
CATALOG_REPO = "CrabMods/modporter"
STRICT_LANES = {"server", "gametest", "client"}
LEDGER_SCHEMA = "modporter.neo2612-route-candidate.v1"
ACCEPTANCE_SCHEMA = "modporter.neo2612-candidate-strict-checkpoint.v1"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return Path(path).read_text(encoding="utf-8-sig")


def digest(value, size=64):
    require(isinstance(value, str) and re.fullmatch(rf"[0-9a-f]{{{size}}}", value), "Invalid evidence digest")
    return value


def bound_json(record, directory):
    path = Path(record["path"]).resolve(strict=True)
    require(path.parent == directory, f"Evidence file is outside its route run: {path.name}")
    raw = path.read_bytes()
    require(hashlib.sha256(raw).hexdigest() == digest(record["sha256"]), f"Evidence changed: {path.name}")
    return json.loads(raw)


def github_repository(url):
    match = re.fullmatch(r"https://github\.com/([\w.-]+)/([\w.-]+)(?:/tree/[\w.-]+)?/?", url or "", re.ASCII)
    if not match:
        match = re.fullmatch(r"(?:git@github\.com:|ssh://git@github\.com/)([\w.-]+)/([\w.-]+)", url or "", re.ASCII)
    if match:
        owner, name = match[1], match[2].removesuffix(".git")
        if owner not in {".", ".."} and name not in {"", ".", ".."}:
            return f"{owner}/{name}"
    return None


def collect(ledger_path):
    ledger_path = ledger_path.resolve(strict=True)
    ledger = json.loads(read(ledger_path))
    require(ledger["schema"] == LEDGER_SCHEMA and ledger["passed"] is True and
            ledger.get("scope", "full") in {"full", "strict"} and ledger.get("libraryGate") is False,
            "A full mod acceptance is required")
    steps = ledger["steps"]
    acceptance_step = steps["acceptance"]
    manifest_step = steps["expected-content-manifest"]
    require(acceptance_step["passed"] is True and manifest_step["passed"] is True, "Unsealed candidate evidence")
    receipt_ref = acceptance_step["result"]["receipt"]
    receipt = bound_json(receipt_ref, ledger_path.parent)
    manifest = bound_json(manifest_step["result"]["manifest"], ledger_path.parent)
    slug = ledger["modId"]
    require(re.fullmatch(r"[a-z][a-z0-9_]{1,63}", slug) and slug == receipt["modId"] == manifest["targetModId"],
            "Acceptance and content manifest must identify the same mod")
    require(receipt["schema"] == ACCEPTANCE_SCHEMA and receipt["passed"] is True and
            set(receipt["lanes"]) == STRICT_LANES and receipt["directData"]["native"] and
            all(lane["passed"] is True and lane["unknownLogFindingCount"] == 0 for lane in receipt["lanes"].values()),
            "Strict presentation requires native data and three passing lanes")
    client = receipt["lanes"]["client"]
    proof = client.get("dimensionVisits", {})
    require(proof.get("passed") is True and proof.get("contract") == world_gates.live_contract()
            and proof.get("runtime", {}).get("schema") == "modporter.dimension-visits.v1"
            and proof.get("worldContent", {}).get("schema") == "modporter.world-content.v1"
            and proof["worldContent"].get("namespace") == slug,
            "Strict presentation requires current dimension, item and creature evidence")
    producer = digest(receipt["producer"]["sha256"])
    require(producer == ledger["producer"]["sha256"], "Acceptance producer differs from the route run")
    provenance = json.loads(read(Path(ledger["moduleRoot"]) / "MODPORTER-PROVENANCE.json"))
    migration = provenance["migration"]
    require(provenance["candidate"]["modId"] == slug and provenance["generator"]["jarSha256"] == producer and
            migration["from"] == "neoforge@1.21.1" and migration["to"] == receipt["target"] == "neoforge@26.1.2",
            "Provenance differs from the accepted migration")
    version = provenance["generator"]["version"]
    require(re.fullmatch(r"[0-9]+(?:\.[0-9]+){2}(?:[-+][a-zA-Z0-9._-]+)?", version), "Invalid producer version")
    source = manifest["source"]
    repository = github_repository(source["repository"])
    direct = provenance.get("inputPort") is None and Path(ledger["inputRoot"]).samefile(ledger["originalSourceRoot"])
    when = datetime.fromisoformat(ledger["finishedAtUtc"])
    require(when.tzinfo is not None, "Acceptance completion must have a timezone")
    return {
        "schema": "modporter.public-benchmark-acceptance.v1",
        "modId": slug, "status": "strict", "from": migration["from"], "to": migration["to"],
        "input": {"kind": "upstream" if direct else "prepared-benchmark",
                  "revision": digest(source["commit"], 40), "repository": repository,
                  "inventorySha256": digest(migration["sourceSdkInventorySha256"])},
        "producerVersion": version, "producerSha256": producer,
        "candidateSha256": digest(receipt["candidate"]["sha256"]), "acceptanceSha256": digest(receipt_ref["sha256"]),
        "lanes": sorted(STRICT_LANES), "recordedAt": when.isoformat(),
    }


@contextmanager
def catalog_lock():
    path = ROOT / "build/tested-mods-catalog.lock"
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a+b") as stream:
        stream.seek(0)
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(stream.fileno(), msvcrt.LK_LOCK, 1)
        else:
            import fcntl
            fcntl.flock(stream.fileno(), fcntl.LOCK_EX)
        yield


def write(path, data):
    pending = path.with_name(f".{path.name}.{uuid4().hex}.tmp")
    with pending.open("x", encoding="utf-8", newline="\n") as stream:
        json.dump(data, stream, ensure_ascii=False, indent=2)
        stream.write("\n")
    os.replace(pending, path)


def route_scope(run):
    return run["from"], run["to"], run["input"]["kind"]


def input_and_artifacts(run):
    return run["input"], run["producerSha256"], run["candidateSha256"]


def public_revision(repository, revision):
    # An unauthenticated request must be able to read the exact revision before a new entry can be exposed.
    request = Request(f"https://api.github.com/repos/{repository}/commits/{revision}",
                      headers={"Accept": "application/vnd.github+json", "User-Agent": "ModPorter-benchmark-catalog"})
    try:
        with urlopen(request, timeout=15) as response:
            return json.load(response).get("sha") == revision
    except HTTPError as error:
        if error.code == 404:
            return False
        raise


def incorporate(data, record, add_public_entry=False):
    require(data["schemaVersion"] == 1, "Unsupported website catalog")
    matches = [mod for mod in data["mods"] if mod["slug"] == record["modId"]]
    repository = record["input"]["repository"]
    if not matches and add_public_entry and repository:
        revision = record["input"]["revision"]
        require(public_revision(repository, revision), "The upstream revision is unavailable without authentication")
        owner, name = repository.split("/")
        first_party = owner.casefold() == "crabmods"
        matches = [{"slug": record["modId"], "name": {"en": name, "zh": name},
                    "category": "first-party" if first_party else "unconfirmed", "firstParty": first_party,
                    "author": owner, "commit": revision[:8],
                    "upstreamUrl": f"https://github.com/{repository}/tree/{revision}",
                    "officialVersions": [], "routes": [], "chain": None, "backportTested": False}]
        data["mods"].append(matches[0])
    known = github_repository(matches[0].get("upstreamUrl")) if len(matches) == 1 else None
    if not repository or not known or repository.casefold() != known.casefold():
        return "unlisted"
    row = matches[0]
    runs = row.get("verifiedRuns", [])
    previous = next((run for run in runs if route_scope(run) == route_scope(record)), None)
    if previous and (input_and_artifacts(previous) == input_and_artifacts(record)
                     or datetime.fromisoformat(previous["recordedAt"]) >= datetime.fromisoformat(record["recordedAt"])):
        return "unchanged"
    row["verifiedRuns"] = sorted([run for run in runs if route_scope(run) != route_scope(record)] + [record],
                                key=route_scope)
    data["updatedOn"] = max(data["updatedOn"], record["recordedAt"][:10])
    return "updated"


def update_catalog(catalog_path, record, add_public_entry=False):
    with catalog_lock():
        data = json.loads(read(catalog_path))
        result = incorporate(data, record, add_public_entry)
        if result == "updated":
            write(catalog_path, data)
        return result


def git(*arguments, data=None):
    return subprocess.run(["git", "-C", str(ROOT), *arguments], input=data,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True).stdout


def replace_tree_entry(tree, name, object_id):
    entries = git("ls-tree", "-z", tree).split(b"\0")
    filename = name.encode("ascii")
    matches = [idx for idx, entry in enumerate(entries) if entry.partition(b"\t")[2] == filename]
    require(len(matches) == 1, f"Missing catalog tree entry: {name}")
    index = matches[0]
    mode, kind, _ = entries[index].split(b"\t", 1)[0].split()
    entries[index] = b" ".join((mode, kind, object_id)) + b"\t" + filename
    return git("mktree", "-z", data=b"\0".join(entries)).strip()


def publish_catalog(record, add_public_entry=False):
    fetch_origin = github_repository(git("remote", "get-url", "origin").decode().strip())
    push_origin = github_repository(git("remote", "get-url", "--push", "origin").decode().strip())
    require(all(origin and origin.casefold() == CATALOG_REPO.casefold() for origin in (fetch_origin, push_origin)),
            "Website publication requires the CrabMods fetch and push origin")
    main = "refs/remotes/origin/main"
    for _ in range(2):
        git("fetch", "--no-tags", "origin", "refs/heads/main:" + main)
        base = git("rev-parse", main).decode().strip()
        data = json.loads(git("show", base + ":docs/tested-mods.json"))
        result = incorporate(data, record, add_public_entry)
        if result != "updated":
            return result
        source = record["input"]
        require(public_revision(source["repository"], source["revision"]),
                "The accepted source revision is not publicly readable")
        body = (json.dumps(data, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        blob = git("hash-object", "-w", "--stdin", data=body).strip()
        docs = replace_tree_entry(base + ":docs", "tested-mods.json", blob)
        tree = replace_tree_entry(base, "docs", docs)
        commit = git("commit-tree", tree.decode(), "-p", base, "-m", f"Record strict benchmark for {record['modId']}").decode().strip()
        try:
            git("push", "origin", commit + ":refs/heads/main")
            return commit
        except subprocess.CalledProcessError as error:
            if b"non-fast-forward" not in error.stderr and b"fetch first" not in error.stderr:
                raise
    raise ValueError("Main moved twice during website publication")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ledger", type=Path, required=True)
    parser.add_argument("--catalog", type=Path, default=CATALOG)
    parser.add_argument("--add-public-entry", action="store_true")
    parser.add_argument("--publish", action="store_true")
    args = parser.parse_args()
    record = collect(args.ledger)
    output = args.ledger.with_name("website-benchmark-acceptance.json")
    if output.exists():
        require(json.loads(read(output)) == record, "The recorded acceptance differs from the sealed run")
    else:
        with output.open("x", encoding="utf-8", newline="\n") as stream:
            json.dump(record, stream, ensure_ascii=False, indent=2)
            stream.write("\n")
    changed = update_catalog(args.catalog, record, args.add_public_entry)
    published = publish_catalog(record, args.add_public_entry) if args.publish else None
    print(json.dumps({"record": str(output), "catalog": changed, "published": published}))


if __name__ == "__main__":
    main()
