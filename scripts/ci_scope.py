"""Plan work on the checked-out ref and reuse verified same-branch CI packages."""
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

import check_components
from components import require
from release_scope import git


def successful_ancestor(runs, repo, branch, head):
    for run in runs:
        sha = run.get("head_sha", "")
        if (run.get("path") != ".github/workflows/ci.yml" or run.get("event") != "workflow_dispatch"
                or run.get("head_branch") != branch or run.get("conclusion") != "success"
                or (run.get("head_repository") or {}).get("full_name") != repo
                or not re.fullmatch("[0-9a-f]{40}", sha)):
            continue
        if subprocess.run(["git", "merge-base", "--is-ancestor", sha, head]).returncode == 0:
            return run
    return None


def unchanged_package(paths):
    # Only files outside the Gradle build and packaged resources can qualify.
    return all(p.startswith(("docs/", "examples/", "skills/", "scripts/tests/", "src/test/"))
               or check_components.validation_owners(p)
               or p in {"README.md", "AGENTS.md", "scripts/update_release_readme.py",
                        "scripts/rules.py", "scripts/rule_inventory.py", "scripts/rule_contracts.py",
                        "scripts/export_unified_v2_shadow.py", "scripts/check_protocol.py",
                        "scripts/standalone_release_gate.py", "scripts/release_scope.py",
                        "scripts/check_components.py", "scripts/ci_scope.py", "scripts/case_graph.py"}
               or re.fullmatch(r"(?:backends|shared)/[^/]+/src/test/.+", p)
               for p in paths)


def gh(*args):
    return subprocess.check_output(["gh", *args], timeout=120)


def restore(repo, run_id, host, root=Path(".")):
    """Verify both artifact envelopes and their embedded producer binding before reuse."""
    api = "repos/" + repo + "/actions/"
    artifacts = json.loads(gh("api", api + f"runs/{run_id}/artifacts"))["artifacts"]
    def download(kind):
        match = [a for a in artifacts if a["name"] == f"modporter-{kind}-{host}" and not a["expired"]]
        if len(match) != 1:
            raise FileNotFoundError("No unique unexpired package")
        art = match[0]
        data = gh("api", api + f"artifacts/{art['id']}/zip")
        require(art["digest"] == "sha256:" + hashlib.sha256(data).hexdigest(), "CI artifact digest mismatch")
        return zipfile.ZipFile(io.BytesIO(data))
    version, = re.findall(r'^version = "(\d+\.\d+\.\d+)"$', (root / "build.gradle.kts").read_text("utf8"), re.M)
    jar, bundle = f"modporter-{version}-all.jar", f"modporter-{version}-components.zip"
    with download("package") as package, download("components") as components:
        require(sorted(package.namelist()) == ["SHA256SUMS", jar] and components.namelist() == [bundle],
                "Unexpected CI package files")
        binary, archive = package.read(jar), components.read(bundle)
        digest = hashlib.sha256(binary).hexdigest()
        require(package.read("SHA256SUMS").decode("ascii").split() == [digest, jar], "Wrong JAR checksum")
        with zipfile.ZipFile(io.BytesIO(archive)) as z:
            lock = json.loads(z.read("components.lock.json"))
            require(lock["version"] == version and lock["producerSha256"] == digest, "Wrong component producer")
    for target, content in [(root / "build/libs" / jar, binary), (root / "build/distributions" / bundle, archive)]:
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
    print(f"Reused CI {run_id} for {host}, producer {digest}")


def select(host, base_sha, repo, branch, dispatch, checks_only=False):
    head = git("rev-parse", "HEAD")
    if base_sha:
        return git("merge-base", base_sha, head), False
    if dispatch:
        try:
            runs = json.loads(gh("api", "--method", "GET", f"repos/{repo}/actions/workflows/ci.yml/runs",
                                 "-f", "event=workflow_dispatch", "-f", f"branch={branch}",
                                 "-f", "status=success", "-f", "per_page=20"))["workflow_runs"]
            prior = successful_ancestor(runs, repo, branch, head)
        except (subprocess.SubprocessError, OSError):
            prior = None
        if prior:
            base = prior["head_sha"]
            if checks_only:
                return base, False
            paths = subprocess.check_output(
                ["git", "diff", "--no-renames", "--name-only", "-z", base, head]).decode().split("\0")
            if unchanged_package(filter(None, paths)):
                try:
                    restore(repo, prior["id"], host)
                    return base, False
                except (FileNotFoundError, subprocess.SubprocessError):
                    print("Previous packages unavailable, assembling again", file=sys.stderr)
            return base, True
    try:
        tag = gh("release", "list", "--exclude-drafts", "--limit", "1", "--json", "tagName",
                 "--jq", ".[0].tagName").decode().strip()
        if re.fullmatch(r"v\d+\.\d+\.\d+", tag):
            base = git("rev-parse", f"refs/tags/{tag}^{{commit}}")
            if subprocess.run(["git", "merge-base", "--is-ancestor", base, head]).returncode == 0:
                return base, not checks_only
    except (subprocess.SubprocessError, OSError):
        pass
    return "all", not checks_only


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", choices=["ubuntu", "windows"], required=True)
    args = parser.parse_args()
    base, package = select(args.host, os.getenv("BASE_SHA"), os.environ["GITHUB_REPOSITORY"],
                           os.environ["GITHUB_REF_NAME"], os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch"
                           and os.environ["GITHUB_REF_TYPE"] == "branch",
                           os.getenv("CHECKS_ONLY") == "true")
    plan = check_components.compute(base, "HEAD")
    print(f"Using {base}, assemble={package}, routes={plan['routes']}")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf8") as stream:
        print("base=" + base, file=stream)
        print("scans=" + json.dumps(plan["scans"]), file=stream)
        print("package=" + str(package).lower(), file=stream)
        print("gradle=" + str(package or bool(plan["tasks"])).lower(), file=stream)
