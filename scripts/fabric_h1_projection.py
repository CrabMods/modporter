#!/usr/bin/env python3
"""Developer-owned H1 preview; unlike fabric_port this cannot admit a built handoff."""
import argparse
from pathlib import Path
import subprocess
import sys
from zipfile import BadZipFile

from fabric.qualified_h1 import TARGET, project
from fabric.route import Refused, render_json, require, scan, tree_digest
from fabric_port import publish


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    cli.add_argument("action", choices=("plan", "port"))
    cli.add_argument("--src", type=Path, required=True)
    cli.add_argument("--to", choices=(TARGET,), required=True)
    cli.add_argument("--lock", type=Path, required=True)
    cli.add_argument("--profile", type=Path, required=True)
    cli.add_argument("--trusted-profile-sha256", required=True)
    cli.add_argument("--intent", type=Path)
    cli.add_argument("--trusted-intent-sha256")
    cli.add_argument("--out", type=Path)
    args = cli.parse_args(argv)
    try:
        require((args.action == "port") == (args.out is not None), "only port requires --out")
        require(args.action != "port" or args.intent is not None, "port requires an independently reviewed intent")
        if args.out is not None:
            require(not args.out.exists() and not args.out.is_symlink()
                    and not args.out.resolve().is_relative_to(args.src.resolve(strict=True)),
                    "fresh output outside the source is required")
        tree, result = project(args.src, args.lock, args.profile, args.trusted_profile_sha256,
                               args.intent, args.trusted_intent_sha256)
        if args.action == "port":
            require(tree is not None and tree_digest(scan(args.src)) == result["source_tree_sha256"],
                    "no complete projection or stale source")
            publish(args.out, (args.src.resolve(strict=True),), {".": tree})
        sys.stdout.buffer.write(render_json(result))
        return 0
    except (Refused, OSError, UnicodeError, BadZipFile, subprocess.TimeoutExpired, RecursionError) as err:
        print(f"Fabric H1 projection refused: {err}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
