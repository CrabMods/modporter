#!/usr/bin/env python3
"""Inspect and check one project-specific UI intent. No export, AP or build."""
import argparse
from pathlib import Path
import subprocess
import sys
from zipfile import BadZipFile

from fabric.route import Refused, render_json
from fabric.yarn_ui import plan


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    cli.add_argument("--src", type=Path, required=True)
    cli.add_argument("--lock", type=Path, required=True)
    cli.add_argument("--profile", type=Path, required=True)
    cli.add_argument("--trusted-profile-sha256", required=True)
    cli.add_argument("--intent", type=Path)
    cli.add_argument("--trusted-intent-sha256")
    args = cli.parse_args(argv)
    try:
        report = plan(args.src, args.lock, args.profile, args.trusted_profile_sha256,
                      args.intent, args.trusted_intent_sha256)
        sys.stdout.buffer.write(render_json(report))
        return 0
    except (Refused, OSError, UnicodeError, BadZipFile, subprocess.SubprocessError) as error:
        print(str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
