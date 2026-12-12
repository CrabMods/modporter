"""Check the two independent caller observations without rerunning either loader."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path
from verify import H, V

DIGEST = "dc339f08f837924d598e833b2e45ae55782ef0745b1cba04c05a3ae9af9d7f0b"


def oracle():
    index = 0
    rows = []
    for x in H:
        for z in H:
            for y in V:
                inside = -30000000 <= min(x, z) and max(x, z) < 30000000 and 0 <= y <= 255
                trace = "ss/CqcCqc" if inside else "aa/CC"
                rows.append(f"generated/{index}/{trace}\n")
                index += 1
    return "".join(rows).encode("ascii")


def main():
    cli = ArgumentParser(description=__doc__)
    for side in ("old", "server"):
        cli.add_argument("--" + side, required=True, type=Path)
    args = cli.parse_args()
    wanted = oracle()
    if sha256(wanted).hexdigest() != DIGEST:
        raise SystemExit("independent caller oracle changed")
    for role, p in vars(args).items():
        if p.read_bytes() != wanted:
            raise SystemExit("incorrect generated virtual read traces: " + role)
        print(role, len(wanted.splitlines()), DIGEST)


if __name__ == "__main__":
    main()
