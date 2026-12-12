"""Read the independent expected provider matrix, without launching Forge again."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path

EXPECTED = "84bbc51e43986b136f4f767c3d9a30fa2ee34e3e8676df906d820492ff52da2f"


def signed(number):
    return ((number + (1 << 31)) & 0xffffffff) - (1 << 31)


def oracle():
    lines = ["N:null:0:0\n"]
    edges = (0, -1, 1, 42, 256, -(1 << 31), (1 << 31) - 1, 0x7fff0000)
    state = 0x12fe1323
    for step in range(2056):
        state = signed(state * 1664525 + 1013904223)
        value = edges[step] if step < len(edges) else state
        rotated = signed(((value << 9) | ((value & 0xffffffff) >> 23)) ^ 795)
        responses = (
            (value, 0),
            (rotated, 1),
            (signed(rotated - 1), 2),
            (value, 0),
            ("exception" if value < 0 else value, 1),
        )
        for index, (answer, calls) in enumerate(responses):
            lines.append(f"{step * 5 + index}:{value}:{index}:{answer}:{calls}:0\n")
    return "".join(lines).encode("ascii")


def main():
    parser = ArgumentParser(description=__doc__)
    for side in ("old", "server", "client"):
        parser.add_argument("--" + side, type=Path, required=True)
    args = parser.parse_args()
    reference = oracle()
    if sha256(reference).hexdigest() != EXPECTED:
        raise SystemExit("bad independent oracle")
    for role, path in vars(args).items():
        data = path.read_bytes()
        if reference != data:
            raise SystemExit(f"wrong {role} rows, values, invocation counters or order")
        print(role, len(data.splitlines()), sha256(data).hexdigest())


if __name__ == "__main__":
    main()
