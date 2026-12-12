"""Update the current download and invocation examples after a public release."""

import argparse
from pathlib import Path
import re


TAG = re.compile(r"v(\d+)\.(\d+)\.(\d+)")
DOWNLOAD = re.compile(r"\*\*\[Download (v\d+\.\d+\.\d+)\]\(https://github\.com/CrabMods/modporter/releases/tag/\1\)\*\*")
QUICK_START = "## Quick Start"
DOWNLOAD_HEADING = "### 1. Download & Verify"


def readme_for_release(readme, tag):
    next_version = TAG.fullmatch(tag)
    current = DOWNLOAD.search(readme)
    if next_version is None or current is None:
        raise ValueError("Expected a semantic release tag and a current README download link")
    current_tag = current[1]
    if tuple(map(int, next_version.groups())) <= tuple(map(int, TAG.fullmatch(current_tag).groups())):
        return readme

    quick_start = readme.index(QUICK_START)
    end = readme.index("\n## ", quick_start + len(QUICK_START))
    header = readme[:quick_start]
    examples = readme[quick_start:end]
    old_jar = f"modporter-{current_tag[1:]}-all.jar"
    new_jar = f"modporter-{tag[1:]}-all.jar"
    heading = f"{DOWNLOAD_HEADING} `{current_tag}`"
    release_path = f"/releases/download/{current_tag}/"
    if current.end() > quick_start or heading not in examples or old_jar not in examples or release_path not in examples:
        raise ValueError("Current README download and examples disagree")
    header = DOWNLOAD.sub(lambda match: match[0].replace(current_tag, tag), header, count=1)
    examples = examples.replace(heading, f"{DOWNLOAD_HEADING} `{tag}`")
    examples = examples.replace(release_path, f"/releases/download/{tag}/").replace(old_jar, new_jar)
    return header + examples + readme[end:]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    parser.add_argument("--readme", type=Path, default=Path("README.md"))
    args = parser.parse_args()
    original = args.readme.read_bytes()
    updated = readme_for_release(original.decode("utf-8"), args.tag).encode("utf-8")
    if updated != original:
        args.readme.write_bytes(updated)


if __name__ == "__main__":
    main()
