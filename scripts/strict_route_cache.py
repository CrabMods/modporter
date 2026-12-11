"""Check or retain an exact 26.1.2 strict receipt for the route runner."""

import argparse
import json
from pathlib import Path

from strict_case_cache import LANES, digest, fingerprint, lookup, read, remember


def effective_scope(scope):
    profile = scope["profile"]
    if (scope["mode"] == "native" and profile.get("gate") in LANES
            and "runtimeClasspaths" in scope and isinstance(profile.get("offline"), bool)):
        # Offline selects the Gradle resolution mode. The resolved runtime bytes,
        # effective config and platform are already part of every native lane fingerprint.
        return {**scope, "profile": {key: value for key, value in profile.items() if key != "offline"}}
    return scope


def lookup_receipt(current, cache):
    result = lookup(current, cache / (digest(current) + ".json"))
    profile = current["profile"]
    if (result is not None or current["mode"] != "native" or profile.get("gate") not in LANES
            or "runtimeClasspaths" not in current or "offline" in profile):
        return result
    # Retain access to receipts sealed before the resolution flag was normalized.
    for offline in (False, True):
        historical = {**current, "profile": {**profile, "offline": offline}}
        result = lookup(historical, cache / (digest(historical) + ".json"))
        if result is not None:
            return result
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scope", type=Path)
    parser.add_argument("cache", type=Path)
    parser.add_argument("snapshot", type=Path)
    operation = parser.add_mutually_exclusive_group()
    operation.add_argument("--receipt", type=Path)
    operation.add_argument("--recheck", action="store_true")
    args = parser.parse_args()
    try:
        scope = read(args.scope)
        if args.receipt is not None or args.recheck:
            current = read(args.snapshot)
            # Earlier invocations can finish sealing their original immutable snapshot.
            if "offline" not in current["profile"]:
                scope = effective_scope(scope)
            if args.receipt is not None:
                result = remember(scope, args.receipt, args.cache / (digest(current) + ".json"), current)
            else:
                result = lookup_receipt(current, args.cache)
                if result is not None and fingerprint(scope) != current:
                    raise ValueError("The strict scope changed while waiting to reuse it")
        else:
            current = fingerprint(effective_scope(scope))
            with args.snapshot.open("x", encoding="utf-8") as stream:
                json.dump(current, stream, sort_keys=True)
            result = None
        print(json.dumps(result))
    except (AssertionError, OSError, ValueError, KeyError, TypeError) as error:
        print(json.dumps({"unavailable": str(error)}))


if __name__ == "__main__":
    main()
