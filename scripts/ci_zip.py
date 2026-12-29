"""Run cold ZIP checks once and bind the original CI evidence to a release."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

import ci_scope
import components
import release_scope as scope
import release_zip
from standalone_release_inputs import FIXTURE_REVISION
from zip_consumer import digest, require, unique

HOSTS = {"ubuntu": "Linux", "windows": "Windows"}
JDKS = ("8", "17", "21", "25")
SCHEMA = "modporter-ci-zip-v1"


def published_scope(head, *, publishing=False):
    try:
        tag = ci_scope.published_tag()
        if re.fullmatch(r"v\d+\.\d+\.\d+", tag):
            base = scope.git("rev-parse", f"refs/tags/{tag}^{{commit}}")
            if scope.git("merge-base", base, head) == base:
                return scope.release_scope(tag, head)
    except (subprocess.SubprocessError, OSError):
        if publishing:
            raise
    require(not publishing, "No published ancestor for this release")
    print("No reliable published baseline. Checking every active route.")
    catalog = components.load()
    active = [list(scope.key(catalog.routes[r])) for r in catalog.smoke]
    return dict(base=None, head=head, affected=active, smoke=scope.smoke_routes(catalog, active, []))


def verifier(head):
    # Hash Git blobs, independent of checkout line endings. The distribution
    # itself is bound separately by its raw SHA-256.
    tree = subprocess.check_output(["git", "ls-tree", "-r", "-z", head, "--",
                                    ".github/workflows/ci.yml", "scripts", "backends", "gradle"])
    entries = []
    for row in tree.split(b"\0"):
        if not row:
            continue
        path = row.split(b"\t", 1)[1]
        if path.startswith(b"backends/") and not (b"/validation/" in path or path.endswith(b"/component.json")):
            continue
        if path.startswith(b"scripts/tests/") or path.endswith(b".md"):
            continue
        entries.append(row)
    return hashlib.sha256(b"\0".join(entries)).hexdigest()


def environment():
    return dict(os=os.environ["RUNNER_OS"], arch=os.environ["RUNNER_ARCH"],
                image=os.environ["ImageOS"], version=os.environ["ImageVersion"],
                python=sys.version, java={n: digest(Path(os.environ[f"JAVA_HOME_{n}_X64"]) / "release")
                                         for n in JDKS})


def verify(record, host, plan, sha, current=None):
    require(record["schema"] == SCHEMA and record["host"] == host,
            "Wrong CI ZIP host or schema. Run package CI on the exact release commit.")
    tested = record["testedHead"]
    require(re.fullmatch("[a-f0-9]{40}", tested) and type(record["testedRun"]) is int
            and record["testedRun"] > 0, "Missing original CI identity")
    require(record["verifier"] == verifier(plan["head"]) == verifier(tested), "ZIP verifier changed")
    env = record["environment"]
    require(env["os"] == HOSTS[host] and env["arch"] == "X64" and env["image"] and env["version"]
            and env["python"].startswith("3.12.") and set(env["java"]) == set(JDKS)
            and all(re.fullmatch("[a-f0-9]{64}", v) for v in env["java"].values()),
            "Incomplete runner identity")
    require(current is None or current == env, "Runner image or toolchain changed")
    proof = record["proof"]
    require(proof["fixtureRevision"] == FIXTURE_REVISION and proof["publicCentralMirror"] is True,
            "Unexpected fixture or dependency settings")
    # Keep the original scope intact. Only the candidate commit may differ.
    scope.verify_zip_receipt(proof, dict(plan, head=tested), sha)


def api(path):
    return ci_scope.gh("api", "repos/" + os.environ["GITHUB_REPOSITORY"] + "/actions/" + path)


def successful(run, head, branch):
    repo = os.environ["GITHUB_REPOSITORY"]
    require(branch and run["status"] == "completed" and run["repository"]["full_name"] == repo
            and ci_scope.successful_ancestor([run], repo, branch, head),
            "Expected a successful same-repository branch CI dispatch on this ancestry")


def download(run, host):
    listing = json.loads(api(f"runs/{run['id']}/artifacts?per_page=100"))["artifacts"]
    matches = [a for a in listing if a["name"] == f"zip-first-use-{host}" and not a["expired"]]
    if not matches:
        raise FileNotFoundError("Missing or expired ZIP evidence. Run package CI on the tagged commit.")
    require(len(matches) == 1, "Ambiguous ZIP evidence")
    art = matches[0]
    source = art["workflow_run"]
    require(source["id"] == run["id"] and source["head_sha"] == run["head_sha"]
            and source["head_branch"] == run["head_branch"]
            and source["repository_id"] == source["head_repository_id"] == run["repository"]["id"],
            "ZIP evidence came from another run")
    data = api(f"artifacts/{art['id']}/zip")
    require(art["digest"] == "sha256:" + hashlib.sha256(data).hexdigest(), "CI ZIP receipt digest mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        name = host + ".json"
        require(archive.namelist() == [name], "Unexpected CI receipt contents")
        return archive.read(name)


def evidence(run, host, plan, sha, current=None):
    raw = download(run, host)
    record = json.loads(raw, object_pairs_hook=unique)
    verify(record, host, plan, sha, current)
    original = record["testedRun"]
    if original != run["id"]:
        source = json.loads(api(f"runs/{original}"))
        successful(source, run["head_sha"], run["head_branch"])
        require(source["id"] == original and source["head_sha"] == record["testedHead"]
                and download(source, host) == raw, "Reused proof differs from the original CI artifact")
    else:
        require(run["head_sha"] == record["testedHead"], "Wrong original test commit")
    print(f"{host} ZIP {sha} verified by CI {original} at {record['testedHead']} "
          f"({len(plan['smoke'])} routes), carried by CI {run['id']}")
    return raw


def reusable(host, plan, sha, current):
    if os.environ["GITHUB_REF_TYPE"] != "branch" or not plan["base"]:
        return None
    branch = os.environ["GITHUB_REF_NAME"]
    try:
        runs = ci_scope.dispatches(os.environ["GITHUB_REPOSITORY"], branch)
        for run in runs:
            try:
                successful(run, plan["head"], branch)
                return evidence(run, host, plan, sha, current)
            except FileNotFoundError:  # A checks-only dispatch has no receipt.
                continue
            except (ValueError, KeyError, TypeError, zipfile.BadZipFile) as exc:
                print(f"Cannot reuse CI {run['id']}: {exc}. Running a fresh check.")
                break
    except (subprocess.SubprocessError, OSError) as exc:
        print(f"CI evidence unavailable: {exc}. Running a fresh check.")
    return None


def accept(run_id, sha, *, producer=None):
    require(run_id > 0 and re.fullmatch("[0-9a-f]{64}", sha), "Missing accepted CI run or ZIP digest")
    head = scope.git("rev-parse", "HEAD")
    tag = os.environ["MODPORTER_RELEASE_TAG"]
    require(re.fullmatch(r"v\d+\.\d+\.\d+", tag)
            and scope.git("rev-parse", f"refs/tags/{tag}^{{commit}}") == head, "Release tag moved")
    run = json.loads(api(f"runs/{run_id}"))
    require(run["id"] == run_id and run["head_sha"] == head, "Accepted CI must match the exact tag")
    successful(run, head, run["head_branch"])
    plan = published_scope(head, publishing=True)
    if producer is not None:
        producer_id, commit = producer
        candidate = json.loads(api(f"runs/{producer_id}"))
        require(candidate["id"] == producer_id and candidate["head_sha"] == commit,
                "Wrong Strict producer run or commit")
        successful(candidate, head, run["head_branch"])
        # Strict may predate the report commit. Bind its Windows package independently
        # of the final run's cold checks, which may have been refreshed since then.
        evidence(candidate, "windows", dict(plan, head=commit), sha)
    for host in HOSTS:
        evidence(run, host, plan, sha)
    return plan


def output(**values):
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf8") as stream:
        for key, value in values.items():
            print(f"{key}={value}", file=stream)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("plan", "record", "accept"))
    parser.add_argument("--host", choices=HOSTS)
    args = parser.parse_args()
    if args.action == "accept":
        plan = accept(int(os.environ["ACCEPTED_RUN"]), os.environ["ACCEPTED_SHA256"])
        print("Release scope", json.dumps(plan))
        output(commit=plan["head"], scope=json.dumps(plan, separators=(",", ":")))
        return
    host = args.host
    require(host in HOSTS, "Missing CI host")
    head = scope.git("rev-parse", "HEAD")
    require(head == os.environ["GITHUB_SHA"], "Unexpected checkout")
    version, = re.findall(r'^version = "(\d+\.\d+\.\d+)"$', Path("build.gradle.kts").read_text("utf8"), re.M)
    sha = release_zip.checked(Path("dist"), f"modporter-{version}-components.zip", version, None)
    temp = Path(os.environ["RUNNER_TEMP"])
    receipt = temp / "zip-proof" / (host + ".json")
    current = environment()
    if args.action == "plan":
        plan = published_scope(head)
        print("ZIP scope", json.dumps(plan))
        raw = reusable(host, plan, sha, current)
        output(scope=json.dumps(plan, separators=(",", ":")), reused=json.dumps(raw is not None),
               archives=json.dumps(list(scope.MODERN) in plan["smoke"]))
        if raw is None:
            return
    else:
        plan = json.loads(os.environ["MODPORTER_RELEASE_SCOPE"])
        require(plan["head"] == head, "Stale smoke plan")
        proof = json.loads((temp / "zip-cold.json").read_bytes(), object_pairs_hook=unique)
        record = dict(schema=SCHEMA, testedRun=int(os.environ["GITHUB_RUN_ID"]), testedHead=head,
                      host=host, environment=current, verifier=verifier(head), proof=proof)
        verify(record, host, plan, sha, current)
        raw = json.dumps(record, indent=2).encode()
    receipt.parent.mkdir(parents=True, exist_ok=True)
    with receipt.open("xb") as stream:
        stream.write(raw)


if __name__ == "__main__":
    main()
