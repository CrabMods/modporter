#!/usr/bin/env python3
"""Dispatch the H1 profile without changing the existing qualified producer identity."""
import argparse
from pathlib import Path
import subprocess
import sys
from zipfile import BadZipFile

from fabric.qualified_h1 import MAX_PROFILE, PROFILE, TARGET, checked_bytes
from fabric.route import Refused, json_object, render_json, require
from fabric.yarn_h1 import PROFILE as YARN_PROFILE, plan
from fabric_h1_projection import main as qualified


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
        raw = checked_bytes(args.profile, args.trusted_profile_sha256, args.src.resolve(strict=True), MAX_PROFILE)
        kind = json_object(raw, "Fabric H1 inputs").get("kind")
        if kind == PROFILE:
            return qualified(argv)
        require(kind == YARN_PROFILE, "unexpected Fabric H1 input profile")
        require(args.action == "plan" and args.out is None,
                "Yarn Java subpass is not a completed source port: use --dry-run")
        result = plan(args.src, args.lock, args.profile, args.trusted_profile_sha256,
                      args.intent, args.trusted_intent_sha256)
        sys.stdout.buffer.write(render_json(result))
        return 0
    except (Refused, OSError, UnicodeError, BadZipFile, subprocess.TimeoutExpired, RecursionError) as err:
        print(f"Fabric H1 projection refused: {err}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
