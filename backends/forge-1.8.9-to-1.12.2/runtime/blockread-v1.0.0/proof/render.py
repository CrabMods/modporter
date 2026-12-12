"""Materialize paired loader entry sources. Does not launch Forge or contact a repository."""
from argparse import ArgumentParser
from pathlib import Path
import re

root = Path(__file__).resolve().parent
entry = root / "LoaderEntry.java.in"
extras = root / "TargetControls.java.in"
readhelper = "com.modporter.runtime.forge1122.blockread.NativeBlockRead"
readABI = '"forge1122-native-world-read/1"'
calls='''Capture capture = new Capture();
            READER consumer = new READER(capture);
            int generatedRows = 0;
            for (int x: edges) for (int z: edges) for (int y: vertical) {
                CARRIER input = new CARRIER(x,y,z);
                LOG.setLength(0);
                char a = kind(consumer.state(input));
                char b = kind(consumer.other(capture,input));
                boolean valid = x >= -30000000 && x < 30000000 && z >= -30000000 && z < 30000000 && y >= 0 && y < 256;
                if (a != b || a != (valid ? 's' : 'a') || capture.nativeHeights != 0 ||
                    !LOG.toString().equals(valid ? "CqcCqc" : "CC"))
                    throw new AssertionError("generated projection or virtual slot");
                sink.println("generated/" + (generatedRows++) + "/" + a + b + "/" + LOG);
            }
            if (generatedRows != 1210 || capture.calls != 2420) throw new AssertionError("generated coverage");
            out.println("BLOCK_GENERATED:" + capture.calls);'''
capture='''private static final class Capture extends Base {
        int calls;
        Capture() { super(true); }
        @Override public IBlockState getBlockState(BlockPos pos) {
            if (pos == input) throw new AssertionError("position not fresh");
            input = pos;
            calls++;
            LOG.append('C');
            return super.getBlockState(pos);
        }
    }
    '''


def render(left,generated=None):
    s=entry.read_text().replace('BLOCKPOS','BlockPos' if left else 'math.BlockPos')
    s=s.replace('STONE_SLOT','stone' if left else 'STONE').replace('AIR_SLOT','air' if left else 'AIR')
    s=s.replace('ABSTRACT_METHOD','@Override protected int getRenderDistanceChunks() { throw new AssertionError("distance"); }' if left else '@Override protected boolean isChunkLoaded(int x, int z, boolean empty) { throw new AssertionError("loading"); }')
    s=s.replace('HEIGHT_METHOD','' if left else '@Override public boolean isOutsideBuildHeight(BlockPos pos) { nativeHeights++; return hostile || super.isOutsideBuildHeight(pos); }')
    s=s.replace('READ_EXPRESSION','w.getBlockState(pos)' if left else readhelper+'.read('+readABI+',w,pos)')
    s=s.replace('EXTRA_METHODS','' if left else extras.read_text().replace('REQUEST',readhelper))
    s=s.replace('GENERATED_CALLS',generated or '').replace('CONTROL_CHECKS','' if left else 'control(out);')
    s=s.replace('MODULE_CHECK','' if left else '''if (FMLLaunchHandler.isDeobfuscatedEnvironment()) throw new AssertionError("not installed");
        for (String id : new String[]{"modporter_blockread_1122","modporter_legacy_runtime_1122","modporter_provider_slot_1122"}) {
            Loader fml = Loader.instance();
            if (fml.getModState(fml.getIndexedModList().get(id)) != LoaderState.ModState.AVAILABLE)
                throw new AssertionError("not available: " + id);
            out.println("BLOCK_MODULE:" + id + ":" + fml.getIndexedModList().get(id).getVersion());
        }''')
    return s


def main():
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("--out", type=Path, required=True)
    cli.add_argument("--reader")
    cli.add_argument("--carrier")
    args = cli.parse_args()
    generated = None
    if args.reader is not None or args.carrier is not None:
        for name in (args.reader, args.carrier):
            if not name or not re.fullmatch(r"[A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)+", name):
                cli.error("Supply both qualified Java names for a generated caller run")
        generated = calls.replace("CARRIER", args.carrier).replace("READER", args.reader)
    args.out.mkdir(parents=True, exist_ok=False)
    for side in ("old", "SERVER"):
        body = render(side == "old", generated)
        if generated:
            body = body.replace("public static void main(", capture + "public static void main(")
            body = (body[:body.index("            sink.println(outcome(null,")] + "            " +
                    body[body.index("Capture capture = new Capture();"):])
            body = body.replace("        control(out);", "").replace(
                "        Base[] worlds = {new Base(false),new Base(true),new Extension(),new Descendant(),new Twice()};", "")
            body = body.replace(
                '        out.println("BLOCK_MATRIX:" + rows + ":direct=" + directMismatches + ":value=" + valueMismatches);', "")
        folder = args.out / side
        folder.mkdir()
        (folder / "LoaderEntry.java").write_bytes(body.encode("utf-8"))


if __name__ == "__main__":
    main()
