#!/usr/bin/env python3
"""Render native differential probes or independently check the two captured byte streams."""
from hashlib import sha256
from pathlib import Path
import sys

root = Path(__file__).resolve().parent


def render(old):
    body = (root / "LoaderEntry.java.in").read_text()
    for token, left, right in [
            ("IMPORT", "", "import com.modporter.runtime.forge1122.stateview.NativeStateViews;"),
            ("ROCK_SLOT", "rock", "ROCK"),
            ("WIRE_SLOT", "tripwire", "TRIPWIRE"),
            ("COMMAND_SLOT", "command_block", "COMMAND_BLOCK"),
            ("return FROM;", "return b.getStateFromMeta(value);", "return NativeStateViews.from(ABI,b,value);"),
            ("return DEFAULT;", "return b.getDefaultState();", "return NativeStateViews.initial(ABI,b);"),
            ("return META;", "return b.getMetaFromState(state);", "return NativeStateViews.meta(ABI,b,state);"),
            ("EXTRA", "", (root / "Controls.java.in").read_text().strip())]:
        if token not in body:
            raise ValueError(token)
        body = body.replace(token, left if old else right)
    return body


def verify(a, b):
    data = a.read_bytes()
    if data != b.read_bytes() or sha256(data).hexdigest() != "a8aa357135b69f806f2e7b14915cf6afe5f8a056c6298aa95410216acc09a7d0":
        raise ValueError("native state observations changed")
    rows = data.decode().splitlines()
    if len(rows) != 288:
        raise ValueError("row count")
    def flag(test):
        return "true" if test else "false"
    for n in range(256):
        m, d = divmod(n, 16)
        tags = (("attached", m & 4), ("disarmed", m & 8), ("east", d & 2), ("north", d & 1),
                ("powered", m & 1), ("south", d & 4), ("suspended", m & 2), ("west", d & 8))
        state = "minecraft:tripwire[" + ",".join(k + "=" + flag(v) for k, v in tags) + "]"
        if rows[n] != "wire/%d/%d=%s/%s/%s" % (m, d, state, flag(n == 0), flag(d == 0)):
            raise ValueError("wire combination: " + str(n))
    for i in range(2):
        if rows[256+i] != "command/%d=minecraft:command_block[triggered=%s]/%s" % (i, flag(i), flag(not i)):
            raise ValueError("command combination")
    for row in rows[258:282]:
        value, packed = row[7:].split("=")
        if packed != "%d/%d" % (int(value) & 15, int(value) & 1):
            raise ValueError("signed codec")
    print("Verified 258 states, 24 signed masks and 6 override observations.")


if __name__ == "__main__":
    mode, *parameters = sys.argv[1:]
    if mode == "verify":
        verify(*(Path(p) for p in parameters))
    elif mode in ("old", "target"):
        with Path(parameters[0]).open("x", encoding="utf-8") as file:
            file.write(render(mode == "old"))
    else:
        raise ValueError(mode)
