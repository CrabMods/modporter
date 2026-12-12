"""Check the closed registration family without launching a loader."""
from hashlib import sha256
from pathlib import Path
import argparse

DOMAIN = "lookupfixture"
PHASES = ("PREINITIALIZATION", "INITIALIZATION", "POSTINITIALIZATION", "AVAILABLE")
RUNTIME = "c9cb857a3349ab3759ab35788c7fbc8f746252a3ba94f2e90cdab66d9ab18981"


def oracle():
    bounds = "-2147483648|-1|0|5|2147483647"
    zero = "0|0|0|0|0"
    values = {
        "tile.default": (False, zero),
        "no_item": None,
        "plain": (False, zero),
        "anvil": (True, "0|-4|0|20|-4"),
        "lily": (False, bounds),
        "cloth": (True, bounds),
        "piston": (False, "7|7|7|7|7"),
        "snow": (True, bounds),
        "custom": (True, "0|15|0|5|15"),
        "tile.MixedCase": None,
        "alt:foreign": (False, zero),
    }
    result = []
    for phase in PHASES:
        result.extend([phase, "CLOSED|rejected|false|false|false", "CLOSED|no_item|true|false|false",
                       "ERROR|" + "java.lang.IllegalArgumentException: Attempted to register a block with no name: fresh|" * 2,
                       "OWNER|1|true"])
        for raw, shape in values.items():
            key = raw if ":" in raw else DOMAIN + ":" + raw
            result.append(f"BLOCK|{raw}|{key}|true|{key if shape is not None else '-'}")
            if shape is None:
                result.append(f"MAP|{raw}|null")
            else:
                flag, metadata = shape
                result.append(f"MAP|{raw}|{key}|true|true")
                result.append(f"VALUE|{raw}|{str(flag).lower()}|0|{metadata}")
    return ("\n".join(result) + "\n").encode("utf-8")

REFERENCE = "22e4778ddea482c680728e4670b0a477abf1c5eca19f9ca72872ee96b891709d"


def verify(old, bridge, raw, runtime):
    if sha256(runtime).hexdigest() != RUNTIME:
        raise ValueError("unexpected bridge")
    expected = oracle()
    if len(expected.splitlines()) != 144 or sha256(expected).hexdigest() != REFERENCE:
        raise ValueError("oracle changed")
    if old != expected or bridge != old:
        raise ValueError("registration behavior mismatch")
    if raw.count(b"FOLD_COLLISION_HELD") != 1 or raw.count(b"FRESH_STAGES:4") != 1:
        raise ValueError("missing collision control or lifecycle stage")
    return "144 records; 11 pre-init writes observed at 4 phases; collision held before mutation; " + REFERENCE


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for name in ("old", "bridge", "raw", "runtime"):
        cli.add_argument("--" + name, type=Path, required=True)
    print(verify(**{name: path.read_bytes() for name, path in vars(cli.parse_args()).items()}))
