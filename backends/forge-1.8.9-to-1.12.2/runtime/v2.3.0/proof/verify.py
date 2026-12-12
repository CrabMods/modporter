"""Independently verify the actual signed-count observations; never relaunch a game."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path

OLD = "937ad3f7f0437793c43322091c2c38183d22c9fe565c4c83d8546c3fb6bc44c2"
TARGET = "368a5d9a0a5903d6f746a87e759c3090a3b96aaa05d1be47190665bcf23ab06b"


def expected(target):
    if target:
        yield "COUNT_ABI:rejected"
    values = (-(1 << 31), -65, -2, -1, 0, 1, 2, 63, 64, 65, 127, 128, 255, 256, 65536, (1 << 31) - 1)
    damages = (0, 1, 32767, 65535, 65536, -1)
    differing = 0
    for i in range(192):
        count, damage = values[i % len(values)], damages[i // len(values) % len(damages)]
        if target and (count < 0 or (count > 0 and damage > 65535)):
            yield f"COUNT_DIRECT:{i}:{count}:0"
            differing += 1
        yield f"COUNT_RAW:{i}:{damage}:{count}"
    yield "COUNT_NULL:1"
    yield "COUNT_SPLIT:5:3:17:" + ("17" if target else "0")
    yield f"COUNT_TOTAL:192:{differing}"


def check(lane, home):
    original = lane == "old"
    missing = lane.endswith("_missing")
    side = "CLIENT" if lane.startswith("client") else "SERVER"
    log = (home / "logs" / ("fml-server-latest.log" if original else "debug.log")).read_bytes()
    result = home / "proof.out"
    if (home / "world").exists() or (home / "eula.txt").exists():
        raise SystemExit("Expected an isolated loader-only run")
    if not original:
        from render import MISSING, RUNTIME
        artifact = home / "mods" / "forge1122-legacy-runtime-2.3.0.jar"
        if sorted((home / "mods").glob("*.jar")) != [artifact]:
            raise SystemExit("Unexpected installed mod set")
        if sha256(artifact.read_bytes()).hexdigest() != (MISSING if missing else RUNTIME):
            raise SystemExit("Wrong runtime: " + lane)
        line = "Loaded %d rules from AccessTransformer mod jar file" % (13 if missing else 14)
        if log.count(line.encode()) != 1:
            raise SystemExit("Wrong AT discovery: " + lane)
        if missing:
            if result.exists() or b"COUNT_AVAILABLE:" in log or b"COUNT_VERIFIED:" in log:
                raise SystemExit("Missing access must fail before the result")
            for marker in (b"IllegalAccessError:", b"ItemStack.field_77994_a", b"LegacyStackCount.link("):
                if marker not in log:
                    raise SystemExit("Not the specific field failure: " + lane)
            print(lane, "direct field held before observation")
            return
        if side == "SERVER" and b"COUNT_AVAILABLE:modporter_legacy_runtime_1122:2.3.0:Available" not in log:
            raise SystemExit("Missing real server mod lifecycle")
    if ("COUNT_VERIFIED:" + side).encode() not in log:
        raise SystemExit("Missing side marker: " + lane)
    canonical = "".join(row + "\n" for row in expected(not original)).encode("ascii")
    digest = sha256(canonical).hexdigest()
    if digest != (OLD if original else TARGET):
        raise SystemExit("Changed independent oracle")
    if result.read_bytes() != canonical:
        raise SystemExit("Missing or reordered observation: " + lane)
    print(lane, "192 signed counts", digest)


def main():
    parser = ArgumentParser(description=__doc__)
    for key in ("old", "server", "client", "server-missing", "client-missing"):
        parser.add_argument("--" + key, required=True, type=Path)
    homes = vars(parser.parse_args())
    if len({p.resolve(strict=True) for p in homes.values()}) != len(homes):
        raise SystemExit("Use five distinct physical homes")
    for label, path in homes.items():
        check(label, path)


if __name__ == "__main__":
    main()
