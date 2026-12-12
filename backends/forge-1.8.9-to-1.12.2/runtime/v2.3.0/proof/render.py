"""Emit only test sources and a deliberately invalid control, never game classes."""
from argparse import ArgumentParser
from copy import copy
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
PRIOR = HERE.parents[1] / "v2.2.0" / "proof"
RUNTIME = "faaf4c0e2cb6778c0fac828f992bd276dc1f1af9a71ff1fc4894c56ae347f58e"
MISSING = "ef8cdf0c1bb6036c7eab92f3018bce3df452714ec7cd561a470b4dce87301260"
HELPER = "com.modporter.runtime.forge1122.legacy.nativeevents.LegacyStackCount"
ABI = '"forge1122-native-stack-count/2"'


def sources(label):
    sdk = label != "old"
    client = label == "client"
    delegate = (PRIOR / "Delegate.java").read_text(encoding="utf-8")
    if client:
        delegate = delegate.replace("FMLServerTweaker", "FMLTweaker").replace(
            "net.minecraft.server.MinecraftServer", "net.minecraft.client.main.Main"
        ).replace("server loader not selected", "client loader not selected")
    yield "Delegate.java", delegate
    loader = (HERE / "LoaderEntry.java.in").read_text(encoding="utf-8")
    setup = (HERE / "server.begin").read_text(encoding="utf-8") if label == "server" else ""
    yield "LoaderEntry.java", loader.replace("PROBE_SIDE", "CLIENT" if client else "SERVER").replace("PREPARE", setup)

    def read(var):
        return f"{HELPER}.read({ABI}, {var})" if sdk else var + ".stackSize"

    check = """try {
            HELPER.require("foreign");
            throw new AssertionError();
        } catch (LinkageError deliberate) {
            if (!deliberate.getMessage().contains("MODPORTER_ABI_MISMATCH")) throw deliberate;
            out.println("COUNT_ABI:rejected");
        }""".replace("HELPER", HELPER)
    fixture = (HERE / "Probe.java.in").read_text(encoding="utf-8")
    for tag, value in {
        "BEFORE": check if sdk else "",
        "DYE_KEY": "DYE" if sdk else "dye",
        "COAL_KEY": "COAL" if sdk else "coal",
        "RAW_READ": read("stack"),
        "DIRECT_READ": "stack.getCount()" if sdk else "stack.stackSize",
        "ANIMATE": "left.setAnimationsToGo(17);" if sdk else "left.animationsToGo = 17;",
        "LEFT_ANIM": "left.getAnimationsToGo()" if sdk else "left.animationsToGo",
        "EACH_ANIM": "each.getAnimationsToGo()" if sdk else "each.animationsToGo",
        "LEFT": read("left"),
        "EACH": read("each"),
    }.items():
        if tag not in fixture:
            raise ValueError("missing probe site: " + tag)
        fixture = fixture.replace(tag, value)
    yield "Probe.java", fixture


def negative(artifact):
    if sha256(artifact).hexdigest() != RUNTIME:
        raise ValueError("Expected the exact 2.3.0 build, not a caller-selected runtime")
    cfg = "META-INF/modporter_slots_at.cfg"
    slot = b"public net.minecraft.item.ItemStack field_77994_a\n"
    buffer = BytesIO()
    with ZipFile(BytesIO(artifact)) as jar, ZipFile(buffer, "w") as control:
        for record in jar.infolist():
            data = jar.read(record)
            if record.filename == cfg:
                if data.count(slot) != 1 or not data.endswith(slot):
                    raise ValueError("Missing or duplicate signed count slot")
                data = data[:-len(slot)]
            control.writestr(copy(record), data)
    result = buffer.getvalue()
    if sha256(result).hexdigest() != MISSING:
        raise ValueError("Unexpected negative control bytes")
    return result


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    variant = negative(args.runtime.read_bytes())
    base = args.output
    base.mkdir()
    for label in ("old", "server", "client"):
        dest = base / label
        dest.mkdir()
        for name, source in sources(label):
            (dest / name).write_bytes(source.encode("utf-8"))
    (base / "without-count-at").mkdir()
    (base / "without-count-at" / "forge1122-legacy-runtime-2.3.0.jar").write_bytes(variant)


if __name__ == "__main__":
    main()
