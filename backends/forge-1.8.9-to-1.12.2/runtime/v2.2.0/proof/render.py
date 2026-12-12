"""Render exact pre-init-owned native fixtures. No Forge execution occurs here."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path

HERE = Path(__file__).resolve().parent
helper = 'com.modporter.runtime.forge1122.legacy.nativeevents.NativeDecorationSlots'
abi = '"forge1122-native-decoration-slots/2"'
xtype = helper + '.type(' + abi + ', evt)'
xpos = helper + '.origin(' + abi + ', evt)'


def script(side, gen=False):
    left = side == 'old'
    src = (HERE/'LoaderEntry.java.in').read_text(encoding='utf-8')
    setup = ''
    if not left:
        setup = '''
        if (FMLLaunchHandler.isDeobfuscatedEnvironment()) throw new AssertionError("not installed");
        FMLServerHandler.instance().beginServerLoading(null);
        Loader loader = Loader.instance();
        if (!net.minecraftforge.common.ForgeModContainer.disableVersionCheck) throw new AssertionError("offline");
        String[] modules = {"modporter_legacy_runtime_1122", "modporter_provider_slot_1122"};
        for (String id: modules) {
            if (loader.getModState(loader.getIndexedModList().get(id)) != LoaderState.ModState.PREINITIALIZED)
                throw new AssertionError("preinit " + id);
        }
        FMLServerHandler.instance().finishServerLoading();
        if (!loader.isInState(LoaderState.AVAILABLE)) throw new AssertionError("loader");
        for (String id: modules) {
            if (loader.getModState(loader.getIndexedModList().get(id)) != LoaderState.ModState.AVAILABLE)
                throw new AssertionError("available " + id);
            out.println("DECORATION_LOADED:" + id + ":" + loader.getIndexedModList().get(id).getVersion());
        }
        try { HELPER.require("wrong"); throw new AssertionError("bad token"); }
        catch (LinkageError expected) {
            if (!expected.getMessage().startsWith("MODPORTER_ABI_MISMATCH")) throw expected;
            out.println("DECORATION_BAD_TOKEN_HELD");
        }'''.replace('HELPER',helper)
    src = src.replace('SETUP', setup).replace('MAPPED_POS','net.minecraft.util.BlockPos' if left else 'net.minecraft.util.math.BlockPos')
    src = src.replace('EXTRA_IMPORTS','' if left else '''import net.minecraftforge.fml.server.FMLServerHandler;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraft.util.math.ChunkPos;''')
    src = src.replace('TYPE_READ','evt.type' if left else xtype).replace('POS_READ','evt.pos' if left else xpos)
    src = src.replace('CHUNK_EVENT','new Decorate(null, RNG, start, kind)' if left else 'new Decorate(null, RNG, new ChunkPos(x>>4,z>>4), raw, kind)')
    src = src.replace('TERRAIN_CHUNK','TerrainGen.decorate(null,RNG,start,kind)' if left else 'TerrainGen.decorate(null,RNG,new ChunkPos(x>>4,z>>4),kind)')
    src = src.replace('NAIVE','' if left else '''if ((evt.getType() != found) | (evt.getPos() != actual)) mismatch++;
                        if (traps != (variant == 1 ? 2 : 0)) throw new AssertionError("missing getter controls");
                        if (variant == 2 && !coordinates(actual).equals(coordinates(evt.getPlacementPos()))) chunkChanged++;''')
    src = src.replace('LISTENER_INIT','sample.Listener listener = new sample.Listener();' if gen else 'Listener listener = new Listener();')
    src = src.replace('LISTENER','' if gen else '''public static final class Listener {
        @SubscribeEvent public boolean decorate(Decorate evt) {
            if (type(evt) == EventType.TREE) { evt.setResult(Result.DENY); return true; }
            return false;
        }
        public String snapshot(DecorateBiomeEvent evt) { return coordinates(origin(evt)); }
    }''')
    return src


def prepare(side, gen):
    src = script(side, gen)
    left = side == 'old'
    if left:
        src = src.replace('import net.minecraft.init.Bootstrap;', '''import net.minecraftforge.fml.server.FMLServerHandler;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraft.init.Bootstrap;''')
        src = src.replace('Bootstrap.register();','''Bootstrap.register();
        FMLServerHandler.instance().beginServerLoading(null);
        Loader loader = Loader.instance();
        if (!net.minecraftforge.common.ForgeModContainer.disableVersionCheck) throw new AssertionError("offline");
        if (loader.getModState(loader.getIndexedModList().get("decorationroute")) != LoaderState.ModState.PREINITIALIZED)
            throw new AssertionError("old listener preinit");
        FMLServerHandler.instance().finishServerLoading();
        if (!loader.isInState(LoaderState.AVAILABLE)) throw new AssertionError("old loader");''')
    typ = 'sample.Listener' if gen else 'Listener'
    src = src.replace(typ+' listener = new '+typ+'();','''if (loader.getModState(loader.getIndexedModList().get("decorationroute")) != LoaderState.ModState.AVAILABLE ||
            observer == null || listener == null || started != 1) throw new AssertionError("listener not owned");
        out.println("DECORATION_OWNER:decorationroute:AVAILABLE");''')
    src = src.replace('''            Observer observer = new Observer();
            MinecraftForge.TERRAIN_GEN_BUS.register(observer);
            MinecraftForge.TERRAIN_GEN_BUS.register(listener);
''','')
    src = src.replace('    public static void main(','''    private static int started;
    private static Observer observer;
    private static KIND listener;
    public static void registerDuringPreInit() {
        if (!"decorationroute".equals(Loader.instance().activeModContainer().getModId()) || started++ != 0)
            throw new AssertionError("incorrect loading context");
        observer = new Observer();
        listener = new KIND();
        MinecraftForge.TERRAIN_GEN_BUS.register(observer);
        MinecraftForge.TERRAIN_GEN_BUS.register(listener);
    }
    public static void main('''.replace('KIND',typ))
    return src


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    roles = {
        ("old", False): "8faee240c88de93bebba1b11199bfad59a04db46bb9020c15aa3469e7060b69b",
        ("SERVER", False): "8b2b1fa146dbf8fbe81a6476bf6b28df81e8e4a9344d9aa308a03870c45eb949",
        ("old", True): "e2ece798a8f9c6fe32c1ed9e21e10444446c4742146a2ecd35cb16f17c822d38",
        ("SERVER", True): "a6ac2fdf6a99f8f208c8b561f7d58a07d0e4a24c547b62e69438fc71b8eff218",
    }
    args.directory.mkdir(exist_ok=False)
    for (side, generated), expected in roles.items():
        content = prepare(side, generated).encode("utf-8")
        if sha256(content).hexdigest() != expected:
            raise SystemExit("unexpected native fixture bytes")
        dest = args.directory/(side+("-generated" if generated else "-runtime"))
        dest.mkdir()
        (dest/"LoaderEntry.java").write_bytes(content)
        print(dest.name,expected)
