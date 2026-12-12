"""Check the three physical captures without loading Forge again."""
import argparse
from hashlib import sha256
from pathlib import Path

RUNTIME = "0ad0ac509d4949b82c2dfd94d49eaf57cbc9197751e5b75e6fd400e199a6ba11"
BEFORE = "17bbc58113ddd95901b0303d257e27fbbd702597faf5138cbc7fbd2a22229673"
AFTER = "3cad47e8c71d7d9c4b5c3f92716c550388164ecacbcf8a6faaa7bf206e719d4f"
REFERENCE = "005729bacc4bf98024230ce2d0667675ac7cc684dc7a3b851ca0bdf3dd431bbd"
CONTROL = "759b38aa28b9c4b2f95458fb4e8fc2b786c644a5472c9e545720491a1a2d8bcf"


def oracle():
    a, b, c = ("tile." + name + ".name" for name in ("shared", "unicode", "absent"))
    other = "雪と桜 = 示例"
    result = []

    def row(phase, calls, translation):
        result.append(f"{phase}|{calls}|{translation}|{translation}\n")

    row("before", 0, a)
    row("deferred", 2, a)
    row("deferred", 1, b)
    row("fallback", 2, "updated")
    row("fallback", 1, other)
    row("unchanged", 0, c)
    row("beforePack", 3, "updated")
    for stage, shared, missing in [
        ("pack", "pack wins", "only in pack"),
        ("translated", "lokal", "only in pack"),
        ("secondary", "next", c),
        ("afterPack", "next", c),
    ]:
        row(stage, 3, shared)
        row(stage, 1, other)
        row(stage, 0, missing)
    result.append("null-value:java.lang.NullPointerException\n")
    result.append("null-owner:java.lang.IllegalArgumentException: Illegal object for naming null\n")
    row("final", 4, "next")
    return "".join(result).encode("utf-8")


def verify(old, client, direct, runtime, raw):
    expected = oracle()
    if sha256(expected).hexdigest() != REFERENCE or len(expected.splitlines()) != 22:
        raise ValueError("changed oracle")
    if sha256(runtime).hexdigest() != RUNTIME:
        raise ValueError("wrong runtime")
    marker = f"MODPORTER_LANGUAGE_HANDOFF {BEFORE} -> {AFTER}".encode()
    if raw.count(marker) != 1 or raw.count(b"MODPORTER_LANGUAGE_HANDOFF ") != 1 or raw.count(b"LANGUAGE_PROOF") != 1:
        raise ValueError("missing, repeated or unexpected 2859 handoff")
    if sha256(direct).hexdigest() != CONTROL or old != expected or client != expected:
        raise ValueError("changed reference, client or control transcript")
    delta = [i for i, (a, b) in enumerate(zip(expected.splitlines(), direct.splitlines())) if a != b]
    if delta != [1, 2, 3, 4, 6, 8, 11, 13, 14, 16, 17, 19, 20, 21]:
        raise ValueError("wrong discriminator")
    return f"22 matched observations; 14 direct-injection differences. SHA-256 {REFERENCE}"


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    for name in ("old", "client", "direct", "runtime", "raw"):
        cli.add_argument("--" + name, type=Path, required=True)
    print(verify(**{name: path.read_bytes() for name, path in vars(cli.parse_args()).items()}))


if __name__ == "__main__":
    main()
