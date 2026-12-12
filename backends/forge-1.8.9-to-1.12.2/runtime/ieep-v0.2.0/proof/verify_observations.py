#!/usr/bin/env python3
"""Read completed probes, never start the game or issue new evidence."""
import argparse
import hashlib
from pathlib import Path

EXPECTED = "d06b9496f4606aef5b2386b6b98af18708c93384e05ba977fb9d4ccf9a7f42d5"
SRG_INPUT = "3a7d3427056d1653c659867b271e4ffe1e19ee0e1a0c38cecd49ac2fbeeb5ffc"
SRG_OUTPUT = "41eb468afcb591bfbd47c47490b04b7e215fa57fff91f80616c0ac3e8f52e375"


def require(condition, error):
    if not condition:
        raise ValueError(error)


def observations(path, target):
    raw = path.read_bytes()
    complete = b"IEEP:SRG-LIFECYCLE" if target else b"IEEP:OLD-LIFECYCLE"
    version = b"14.23.5.2859" if target else b"11.15.1.2318"
    require(complete in raw and version in raw, "incomplete or wrong native fixture")
    require(b"Unable to launch" not in raw, "loader error")
    if target:
        marker = f"MODPORTER_IEEP_DIRECT {SRG_INPUT} -> {SRG_OUTPUT}".encode()
        require(raw.count(marker) == raw.count(b"MODPORTER_IEEP_DIRECT") == 1, "wrong or duplicate hook")
    else:
        require(b"MODPORTER_IEEP_DIRECT" not in raw, "modified original")
    require(raw.count(b"The duplicate identifier") == 9, "wrong duplicate-key policy")
    for verb in (b"save", b"load"):
        require(raw.count(b"Failed to " + verb + b" extended properties for value1.") == 1,
                "unexpected callback exception handling")
    prefix = b"IEEP_ROW:"
    rows = [prefix + line.split(prefix, 1)[1] for line in raw.splitlines() if prefix in line]
    require(len(rows) == 263, "missing or extra observations")
    require(rows[0].startswith(prefix + b"init:"), "missing initialization")
    for i, row in enumerate(rows[1:261]):
        require(row.startswith(f"IEEP_ROW:cycle:{i}:".encode()), "wrong cycle order")
    require(rows[-2].startswith(prefix + b"failure:3:") and rows[-1] == prefix + b"null-receiver",
            "missing failure or null-receiver probe")
    return b"\n".join(rows) + b"\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("production", type=Path)
    args = parser.parse_args()
    old = observations(args.original, False)
    new = observations(args.production, True)
    require(old == new, "native callback traces differ")
    digest = hashlib.sha256(old).hexdigest()
    require(digest == EXPECTED, "unexpected trace even though both sides agree")
    print(f"IEEP_DIRECT_MATCH observations=263 cycles=260 sha256={digest}")


if __name__ == "__main__":
    main()
