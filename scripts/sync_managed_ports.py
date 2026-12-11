"""Package prebuilt port commits and promote them from the ModPorter release workflow."""

import argparse
import hashlib
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


REPOSITORY = "CrabMods/modporter"
VERSIONS = ("1.21.1", "26.1.2")
TARGETS = {
    "constructionwand": ("construction-wand-modporter-port", "bc64f11a7d799e921995821878a031bcfde4e22a", ("",)),
    "sakura": ("sakura-modporter-port", "0201301e5aa371d7f0816b1d786ca89e99936912", ("",)),
    "worldedit": ("worldedit-modporter-port", "b04ab0e267285e51bcc064a25cf429f10f9b4aba",
                  ("worldedit-forge", "worldedit-core", "worldedit-libs")),
}
COMMIT = re.compile(r"[0-9a-f]{40}")
SHA256 = re.compile(r"[0-9a-f]{64}")
TAG = re.compile(r"v\d+\.\d+\.\d+")


def command(*args, data=None, env=None):
    return subprocess.run(args, input=data, env=env, stdout=subprocess.PIPE, check=True).stdout


def git(*args, data=None):
    return command("git", *args, data=data)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def remote_url(target):
    return f"https://github.com/CrabMods/{TARGETS[target][0]}.git"


def check_plan(plan):
    require(set(plan) == set(TARGETS), "Expected exactly the three managed repositories")
    for target, item in plan.items():
        require(item["url"] == remote_url(target), f"Unexpected remote for {target}")
        require(set(item["branches"]) == set(VERSIONS), f"Unexpected branch set for {target}")
        for row in item["branches"].values():
            require(COMMIT.fullmatch(row["base"]) and COMMIT.fullmatch(row["head"]) and row["base"] != row["head"],
                    f"Missing base or generated commit for {target}")
            require(SHA256.fullmatch(row["buildLogSha256"]), f"Missing branch build evidence for {target}")


def pack(args):
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    require(plan["tag"] == args.tag and plan["producerSha256"] == args.producer_sha256,
            "Port build plan belongs to another release")
    check_plan(plan["targets"])
    manifest = {"schema": 1, "tag": args.tag, "commit": args.commit,
                "producerSha256": args.producer_sha256, "targets": plan["targets"], "packs": {}}
    require(not args.bundle.exists(), "A managed port bundle already exists at this path")
    with tempfile.NamedTemporaryFile(prefix="port-commits-", suffix=".partial", dir=args.bundle.parent,
                                     delete=False) as handle, ZipFile(handle, "w", compression=ZIP_DEFLATED) as archive:
        for target, item in plan["targets"].items():
            rows = item["branches"]
            for version, row in rows.items():
                log = args.plan.parent / f"{target}-{version}-build.log"
                evidence = log.read_bytes()
                require(digest(evidence) == row["buildLogSha256"] and b"BUILD SUCCESSFUL" in evidence,
                        f"Branch build evidence changed for {target} {version}")
                check_commit(target, version, row, manifest)
            revisions = [row["head"] for row in rows.values()] + [f"^{row['base']}" for row in rows.values()]
            encoded = ("\n".join(revisions) + "\n").encode("ascii")
            packed = git("pack-objects", "--revs", "--thin", "--stdout", data=encoded)
            manifest["packs"][target] = digest(packed)
            archive.writestr(f"{target}.pack", packed)
        archive.writestr("manifest.json", json.dumps(manifest, sort_keys=True) + "\n")
    Path(handle.name).replace(args.bundle)
    print(digest(args.bundle.read_bytes()))


def check_commit(target, version, row, manifest):
    base, head = row["base"], row["head"]
    require(git("rev-list", "--parents", "-n1", head).decode().split() == [head, base],
            f"{target} {version} must directly descend from its verified base")
    _, upstream, modules = TARGETS[target]
    prefixes = tuple(f"{module + '/' if module else ''}src/{directory}/"
                     for module in modules for directory in ("main", "generated"))
    files = git("diff", "--name-only", "--no-renames", "-z", base, head).decode().strip("\0").split("\0")
    require(all(name in ("README.md", "MODPORTER-SYNC.json") or name.startswith(prefixes) for name in files),
            f"Unexpected files changed in {target} {version}")
    recorded = json.loads(git("show", f"{head}:MODPORTER-SYNC.json"))
    require(recorded["modporterRelease"] == manifest["tag"] and
            recorded["producerSha256"] == manifest["producerSha256"] and recorded["target"] == f"neoforge@{version}" and
            recorded["upstreamCommit"] == upstream and recorded["previousBranchHead"] == base and
            SHA256.fullmatch(recorded["validationReceiptSha256"]) and SHA256.fullmatch(recorded["sourcePayloadSha256"]),
            f"Commit provenance differs for {target} {version}")


def check_public_release(args):
    read_token = os.environ.get("MODPORTER_RELEASE_READ_TOKEN")
    read_env = dict(os.environ, GH_TOKEN=read_token) if read_token else None
    metadata = json.loads(command("gh", "release", "view", args.tag, "--repo", REPOSITORY,
                                  "--json", "tagName,isDraft,assets", env=read_env))
    require(metadata["tagName"] == args.tag and not metadata["isDraft"], "Release is not public")
    jar_name = f"modporter-{args.tag[1:]}-all.jar"
    asset = next((entry for entry in metadata["assets"] if entry["name"] == jar_name), None)
    require(asset and asset["digest"] == f"sha256:{args.producer_sha256}", "Published producer digest differs")
    tag = f"refs/tags/{args.tag}"
    remote = f"https://github.com/{REPOSITORY}.git"
    refs = {ref: oid for oid, ref in (line.split() for line in git("ls-remote", remote, tag, tag + "^{}").decode().splitlines())}
    require(refs.get(tag + "^{}", refs.get(tag)) == args.commit, "Published release commit differs")


def heads(url):
    refs = [f"refs/heads/{version}" for version in VERSIONS]
    actual = git("ls-remote", "--exit-code", "--refs", url, *refs).decode().splitlines()
    result = {ref.removeprefix("refs/heads/"): oid for oid, ref in (line.split() for line in actual)}
    require(set(result) == set(VERSIONS), "Managed remote branch set is incomplete")
    return result


def sync(args):
    blob = args.bundle.read_bytes()
    require(digest(blob) == args.bundle_sha256, "Managed port bundle digest differs")
    with ZipFile(args.bundle) as archive:
        expected = ["manifest.json"] + [f"{target}.pack" for target in TARGETS]
        require(sorted(archive.namelist()) == sorted(expected), "Managed port bundle has unexpected entries")
        manifest = json.loads(archive.read("manifest.json"))
        require(manifest["schema"] == 1 and manifest["tag"] == args.tag and manifest["commit"] == args.commit
                and manifest["producerSha256"] == args.producer_sha256, "Managed ports belong to another release")
        check_plan(manifest["targets"])
        payloads = {target: archive.read(f"{target}.pack") for target in TARGETS}
        require(all(digest(value) == manifest["packs"][target] for target, value in payloads.items()), "Git pack digest differs")
    check_public_release(args)
    transactions = []
    for target, row in manifest["targets"].items():
        url = remote_url(target)
        branches = row["branches"]
        desired = {version: entry["head"] for version, entry in branches.items()}
        base = {version: entry["base"] for version, entry in branches.items()}
        observed = heads(url)
        require(observed in (base, desired), f"Remote branches changed for {url}")
        git("fetch", "--no-tags", "--no-write-fetch-head", url, *(f"refs/heads/{version}" for version in VERSIONS))
        git("index-pack", "--fix-thin", "--stdin", data=payloads[target])
        for version, entry in branches.items():
            check_commit(target, version, entry, manifest)
        transactions.append((target, url, base, desired))
    for target, url, base, desired in transactions:
        if args.push:
            observed = heads(url)
            require(observed in (base, desired), f"Remote branches changed after validation for {url}")
            if observed == base:
                git("push", "--atomic", url, *(f"{oid}:refs/heads/{version}" for version, oid in desired.items()))
            require(heads(url) == desired, f"GitHub readback differs for {url}")
        print(f"{target} {'published' if args.push else 'verified'} {desired}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subcommands = parser.add_subparsers(dest="command", required=True)
    for instruction in ("pack", "sync"):
        cmd = subcommands.add_parser(instruction)
        cmd.add_argument("--tag", required=True)
        cmd.add_argument("--commit", required=True)
        cmd.add_argument("--producer-sha256", required=True)
        cmd.add_argument("--bundle", type=Path, required=True)
        if instruction == "pack":
            cmd.add_argument("--plan", type=Path, required=True)
        else:
            cmd.add_argument("--bundle-sha256", required=True)
            cmd.add_argument("--push", action="store_true")
    args = parser.parse_args()
    if not (TAG.fullmatch(args.tag) and COMMIT.fullmatch(args.commit) and SHA256.fullmatch(args.producer_sha256)):
        parser.error("Expected an exact release tag, commit and producer digest")
    if args.command == "pack":
        pack(args)
    else:
        sync(args)


if __name__ == "__main__":
    main()
