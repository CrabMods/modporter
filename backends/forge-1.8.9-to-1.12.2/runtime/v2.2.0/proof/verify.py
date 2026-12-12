"""Read two already-captured decoration observations against the independent expected matrix."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path

DIGEST = "6d98348322b18d65c232ff7fe518dcac168266abac9c715f3b886e41b385cb44"
TYPES = ("BIG_SHROOM CACTUS CLAY DEAD_BUSH LILYPAD FLOWERS GRASS LAKE_WATER LAKE_LAVA "
         "PUMPKIN REED SAND SAND_PASS2 SHROOM TREE CUSTOM null").split()


def signed(value):
    return ((value + (1 << 31)) & 0xffffffff) - (1 << 31)


def expected():
    yield "null-type"
    yield "null-position"
    edge = (0, -1, 1, -15, 15, -16, 16, 17, -(1 << 31), (1 << 31) - 1)
    state = 0x31415926
    for i in range(266):
        state = signed(1664525 * state + 1013904223)
        if i < len(edge):
            x, y, z = edge[i], edge[-1 - i], edge[(i + 3) % len(edge)]
        else:
            x, y, z = state, signed((state << 11) | ((state & 0xffffffff) >> 21)), ~state
        for j, kind in enumerate(TYPES):
            deny = kind == "TREE"
            result = "DENY" if deny else ("DEFAULT" if i % 2 else "ALLOW")
            for v in range(3):
                p = (x, y, z) if v < 2 else (16 * (x // 16), 0, 16 * (z // 16))
                index = (i * len(TYPES) + j) * 3 + v
                yield f"{index}:{i}:{j}:{v}:{kind}:{p[0]}/{p[1]}/{p[2]}:{str(deny).lower()}:{result}"
    for i in range(32):
        kind = "TREE" if i % 2 else "GRASS"
        yield f"bus:{i}:{kind}:{(i - 17) * 16}/0/{(16 - i) * 16}:{str(i % 2 == 0).lower()}"


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--old", type=Path, required=True)
    parser.add_argument("--target", type=Path, required=True)
    args = parser.parse_args()
    matrix = "".join(s + "\n" for s in expected()).encode("ascii")
    if sha256(matrix).hexdigest() != DIGEST:
        raise SystemExit("independent oracle changed")
    for role, path in vars(args).items():
        if path.read_bytes() != matrix:
            raise SystemExit(f"incorrect decoration rows or order: {role}")
        print(role, len(matrix.splitlines()), DIGEST)


if __name__ == "__main__":
    main()
