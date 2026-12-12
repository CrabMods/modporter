"""Validate retained Forge observations against an independent virtual dispatch model."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path

DIGEST = "5bed9dc2f59b9be7d752d205b7f68c9af39c3388e1cbc42cb66d25b8ce1a49f9"
H = (-(1 << 31), -30000001, -30000000, -29999999, -1, 0, 1, 29999999, 30000000, 30000001, (1 << 31) - 1)
V = (-(1 << 31), -1, 0, 1, 127, 254, 255, 256, 257, (1 << 31) - 1)


def samples():
    for x in H:
        for z in H:
            for y in V:
                for mode in (0, -1, -2):
                    yield x, y, z, mode, False
    for trap in range(1, 13):
        yield 7, 31, -10, trap, False
    yield 1, 1, 1, 0, True
    yield 1, 1, 1, 0, False


def observe(role, x, y, z, mode, chunk_failure, modern=False):
    trace = []
    ordinal = 0

    def read(axis, value):
        nonlocal ordinal
        ordinal += 1
        trace.append(axis)
        if mode == ordinal:
            raise InterruptedError
        if mode == -1 and ordinal == 3:
            return 30000000
        if mode == -2 and ordinal == 6:
            return 256
        return value

    def base():
        if modern:
            if role != 0:
                return "a"
        else:
            for axis, value in (("X", x), ("Z", z)):
                if read(axis, value) < -30000000:
                    return "a"
            for axis, value in (("X", x), ("Z", z)):
                if read(axis, value) >= 30000000:
                    return "a"
        if read("Y", y) < 0 or read("Y", y) >= 256:
            return "a"
        trace.extend("qc")
        if chunk_failure:
            raise InterruptedError
        return "s"

    if role in (2, 3):
        return "s:v"
    try:
        if role == 4:
            trace.append("d")
            trace.append(base())
        result = base()
    except InterruptedError:
        result = "#"
    return result + ":" + "".join(trace)


def oracle():
    index = differences = values = 0
    lines = ["!:"]
    for role, null in enumerate(("!:", "!:", "n:v", "n:v", "!:d")):
        lines.append(null)
        for args in samples():
            expected = observe(role, *args)
            direct = observe(role, *args, modern=True)
            differences += direct != expected
            values += direct[0] != expected[0]
            lines.append("/".join(map(str, (index, *args[:4], expected))))
            index += 1
    if (index, differences, values) != (18220, 10932, 2477):
        raise ValueError((index, differences, values))
    return ("\n".join(lines) + "\n").encode("ascii")


def main():
    parser = ArgumentParser(description=__doc__)
    for side in ("old", "server"):
        parser.add_argument("--" + side, type=Path, required=True)
    args = parser.parse_args()
    reference = oracle()
    if sha256(reference).hexdigest() != DIGEST:
        raise SystemExit("independent oracle changed")
    for role, path in vars(args).items():
        if reference != path.read_bytes():
            raise SystemExit("wrong " + role + " row count, value, virtual dispatch or getter order")
        print(role, len(reference.splitlines()), DIGEST)


if __name__ == "__main__":
    main()
