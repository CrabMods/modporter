"""Physical client consumer variant. Compile sample.Basic separately, never inline its call."""
from argparse import ArgumentParser
from pathlib import Path
from render import render
from verify import oracle, BEFORE, AFTER, RUNTIME
from hashlib import sha256


def caller(old):
    source = render("old" if old else "client").decode()
    start = source.index("    private static void put(")
    end = source.index("    private static void show(", start)
    source = source[:start] + '''    private static final IllegalStateException thrown = new IllegalStateException("getter");

    private static void put(Block b, String value) { sample.Basic.stage(b, value); }
''' + source[end:]
    getter = "calls++; return key;"
    if source.count(getter) != 1 or "LanguageRegistry" in source or "NativeLabels" in source:
        raise ValueError("unexpected loader template")
    source = source.replace(getter, 'calls++; if ("tile.throws".equals(key)) throw thrown; return key;')
    step = '            show(out,a,"final");'
    if source.count(step) != 1:
        raise ValueError("missing final observation")
    return source.replace(step, step + '''
            Named missing = new Named(null);
            Named throwing = new Named("tile.throws");
            Named alias = new Named("tile.shared");
            put(missing, "from-null-key");
            show(out, missing, "null-key-prior");
            Throwable caught = null;
            try { put(throwing, "never-visible"); }
            catch (IllegalStateException expected) { caught = expected; }
            if (caught != thrown || throwing.calls != 1) throw new AssertionError("getter exception changed");
            show(out, throwing, "throws-prior");
            put(alias, "late-alias");
            show(out, a, "original-prior");
            show(out, alias, "alias-prior");
            language.onResourceManagerReload(resources);
            show(out, missing, "null-key-reloaded");
            show(out, throwing, "throws-reloaded");
            show(out, a, "original-reloaded");
            show(out, alias, "alias-reloaded");''').encode("utf-8")


def expected():
    rows = [
        ("null-key-prior", 1, "null.name"),
        ("throws-prior", 1, "tile.throws.name"),
        ("original-prior", 4, "next"),
        ("alias-prior", 1, "next"),
        ("null-key-reloaded", 1, "from-null-key"),
        ("throws-reloaded", 1, "tile.throws.name"),
        ("original-reloaded", 4, "late-alias"),
        ("alias-reloaded", 1, "late-alias"),
    ]
    return oracle() + "".join(f"{stage}|{count}|{value}|{value}\n" for stage, count, value in rows).encode()


def verify(old, current, raw, runtime):
    if old != expected() or current != old:
        raise ValueError("bound application mismatch")
    if sha256(runtime).hexdigest() != RUNTIME:
        raise ValueError("runtime mismatch")
    marker = f"MODPORTER_LANGUAGE_HANDOFF {BEFORE} -> {AFTER}".encode()
    if raw.count(marker) != 1 or raw.count(b"MODPORTER_LANGUAGE_HANDOFF ") != 1 or raw.count(b"LANGUAGE_PROOF") != 1:
        raise ValueError("invalid client handoff")
    return f"30 observations including getter exception and alias writes: {sha256(old).hexdigest()}"


if __name__ == "__main__":
    cli = ArgumentParser(description=__doc__)
    actions = cli.add_subparsers(dest="mode", required=True)
    write = actions.add_parser("render")
    write.add_argument("side", choices=("old", "client"))
    write.add_argument("file", type=Path)
    read = actions.add_parser("verify")
    for argument in ("old", "current", "raw", "runtime"):
        read.add_argument("--" + argument, type=Path, required=True)
    args = cli.parse_args()
    if args.mode == "render":
        with args.file.open("xb") as writer:
            writer.write(caller(args.side == "old"))
    else:
        print(verify(args.old.read_bytes(), args.current.read_bytes(),
                     args.raw.read_bytes(), args.runtime.read_bytes()))
