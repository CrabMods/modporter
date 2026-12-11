"""Check or retain an exact 26.1.2 strict receipt for the route runner."""

import argparse
import json
from pathlib import Path

from strict_case_cache import digest, fingerprint, lookup, read, remember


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
        if args.receipt is not None:
            current = read(args.snapshot)
            result = remember(scope, args.receipt, args.cache / (digest(current) + ".json"), current)
        elif args.recheck:
            current = read(args.snapshot)
            result = lookup(current, args.cache / (digest(current) + ".json"))
            if result is not None and fingerprint(scope) != current:
                raise ValueError("The strict scope changed while waiting to reuse it")
        else:
            current = fingerprint(scope)
            with args.snapshot.open("x", encoding="utf-8") as stream:
                json.dump(current, stream, sort_keys=True)
            result = None
        print(json.dumps(result))
    except (AssertionError, OSError, ValueError, KeyError, TypeError) as error:
        print(json.dumps({"unavailable": str(error)}))


if __name__ == "__main__":
    main()
