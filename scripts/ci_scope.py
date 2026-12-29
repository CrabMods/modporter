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
import zip_consumer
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
    paths = tuple(paths)
    # SDK providers are runtime inputs of the ZIP, even under validation/.
    if any(p.startswith("scripts/prepare_") or p.endswith(("/prepare_sdk.py", "/smoke_runner.py")) for p in paths):
        return False
    # Only files outside the Gradle build and packaged resources can qualify.
    return all(p.startswith(("docs/", "examples/", "skills/", "scripts/tests/", "src/test/"))
               or check_components.validation_owners(p)
               or p in {"README.md", "AGENTS.md", "scripts/update_release_readme.py",
                        ".github/workflows/ci.yml", ".github/workflows/release.yml",
                        "scripts/ci_zip.py", "scripts/release_zip.py", "scripts/release_coverage.py",
                        "scripts/rules.py", "scripts/rule_inventory.py", "scripts/rule_contracts.py",
                        "scripts/export_unified_v2_shadow.py", "scripts/check_protocol.py",
                        "scripts/standalone_release_gate.py", "scripts/release_scope.py",
                        "scripts/check_components.py", "scripts/ci_scope.py", "scripts/case_graph.py"}
               or re.fullmatch(r"(?:backends|shared)/[^/]+/src/test/.+", p)
               for p in paths)


def gh(*args):
    return subprocess.check_output(["gh", *args], timeout=120)


def dispatches(repo, branch):
    return json.loads(gh("api", "--method", "GET", f"repos/{repo}/actions/workflows/ci.yml/runs",
                         "-f", "event=workflow_dispatch", "-f", f"branch={branch}",
                         "-f", "status=success", "-f", "per_page=20"))["workflow_runs"]


def published_tag():
    return gh("release", "list", "--exclude-drafts", "--limit", "1", "--json", "tagName",
              "--jq", ".[0].tagName").decode().strip()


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
    bundle = f"modporter-{version}-components.zip"
    with download("components") as components:
        require(sorted(components.namelist()) == [bundle, bundle + ".sha256"], "Unexpected CI ZIP files")
        archive = components.read(bundle)
        digest = hashlib.sha256(archive).hexdigest()
        require(components.read(bundle + ".sha256").decode("ascii").split() == [digest, bundle],
                "Wrong ZIP checksum")
        zip_consumer.inspect(io.BytesIO(archive), version)
    target = root / "build/distributions" / bundle
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(archive)
    print(f"Reused CI {run_id} for {host}, ZIP {digest}")


def select(host, base_sha, repo, branch, dispatch, checks_only=False):
    head = git("rev-parse", "HEAD")
    if base_sha:
        return git("merge-base", base_sha, head), False
    if dispatch:
        try:
            runs = iter(dispatches(repo, branch))
            prior = successful_ancestor(runs, repo, branch, head)
        except (subprocess.SubprocessError, OSError):
            prior = None
        if prior:
            base = prior["head_sha"]
            if checks_only:
                return base, False
            # Checks-only runs advance the unit test base but have no package.
            # Compare each older producer directly with this checkout.
            candidate = prior
            while candidate:
                paths = subprocess.check_output(
                    ["git", "diff", "--no-renames", "--name-only", "-z",
                     candidate["head_sha"], head]).decode().split("\0")
                if not unchanged_package(filter(None, paths)):
                    break
                try:
                    restore(repo, candidate["id"], host)
                    return base, False
                except FileNotFoundError:
                    candidate = successful_ancestor(runs, repo, branch, head)
                except subprocess.SubprocessError:
                    print("Previous packages unavailable, assembling again", file=sys.stderr)
                    break
            return base, True
    try:
        tag = published_tag()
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
