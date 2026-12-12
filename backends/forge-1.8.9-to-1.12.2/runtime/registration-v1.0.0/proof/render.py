"""Render the independent, closed physical FML registration probes."""
from argparse import ArgumentParser
from pathlib import Path
from hashlib import sha256

ROOT = Path(__file__).resolve().parent
STAGES = ROOT.parents[1] / "biome-v1.0.0/proof"
SERVER = ROOT.parents[1] / "v2.2.0/proof/Delegate.java"
OLD = "cc60038282dd672f53d6c51388ea8b639be9f96bb434191f1fdd45e6bd1d3b25"
CURRENT = "7427a9629e796ca5a77b85910e20e5542822fe15c4363a19bf043fbbbf8f6fe6"


def fill(source, **fields):
    for key, content in fields.items():
        if source.count(key) != 1:
            raise ValueError(key)
        source = source.replace(key, content)
    return source


def render(old):
    body = (ROOT / "Closed.java.in").read_text(encoding="utf-8").rstrip()
    imports = """import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.item.*;
import net.minecraft.util.ResourceLocation;
"""
    if old:
        imports += """import net.minecraftforge.fml.common.registry.GameRegistry;
import net.minecraftforge.fml.common.registry.GameData;"""
        body = fill(body,
                    ROCK_SLOT="rock",
                    KEY_BLOCK="GameData.getBlockRegistry().getNameForObject(b)",
                    KEY_ITEM="GameData.getItemRegistry().getNameForObject(item)",
                    REGISTER="defaultOnly ? GameRegistry.registerBlock(b,raw) : GameRegistry.registerBlock(b,kind,raw)",
                    LOOKUP_ITEM="GameRegistry.findItem(namespace,path)",
                    LOOKUP_BLOCK="GameRegistry.findBlock(namespace,path)",
                    INVALID_OPERATION="GameRegistry.registerBlock(rejected, OwnItem.class, invalid)",
                    ASSOCIATION="Item.getItemFromBlock(b)",
                    COLLISION_CONTROL="",
                    BLOCKS_MAP="GameData.getBlockRegistry()",
                    ITEMS_MAP="GameData.getItemRegistry()")
    else:
        imports += """import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.GameData;
import com.modporter.runtime.forge1122.registration.NativeBlockRegistration;"""
        body += "\n    " + (ROOT / "ClosedDispatch.java.in").read_text(encoding="utf-8").rstrip()
        body = fill(body,
                    ROCK_SLOT="ROCK",
                    KEY_BLOCK="NativeBlockRegistration.name(ABI,b)",
                    KEY_ITEM="ForgeRegistries.ITEMS.getKey(item)",
                    REGISTER="route(b,kind,raw)",
                    LOOKUP_ITEM="ForgeRegistries.ITEMS.getValue(new ResourceLocation(namespace,path))",
                    LOOKUP_BLOCK="ForgeRegistries.BLOCKS.getValue(new ResourceLocation(namespace,path))",
                    INVALID_OPERATION="Discovered.custom(rejected,invalid)",
                    ASSOCIATION="NativeBlockRegistration.item(ABI,b)",
                    COLLISION_CONTROL="collision();",
                    BLOCKS_MAP="ForgeRegistries.BLOCKS",
                    ITEMS_MAP="ForgeRegistries.ITEMS")
    phases = (STAGES / "Phases.java.in").read_text(encoding="utf-8").rstrip()
    required = 'if(FMLLaunchHandler.isDeobfuscatedEnvironment())throw new AssertionError("physical only");'
    entry = fill(phases, ADDITIONS=imports, LATE_REGISTER="", CAPTURE="new byte[0]", OBSERVE="measure(out);",
                 FUNCTIONS=body, EXTRA_CHECK="" if old else required)
    entry = entry.replace('        phase("PREINITIALIZATION");',
                          '        initialise();\n        phase("PREINITIALIZATION");')
    data = entry.replace("BIOME_STAGES:", "FRESH_STAGES:").encode("utf-8")
    if sha256(data).hexdigest() != (OLD if old else CURRENT):
        raise ValueError("unexpected registration consumer")
    return data


def controller():
    # Reproduce the blank lines emitted by the parameterized controller template.
    raw = (STAGES / "Controller.java.in").read_text(encoding="utf-8")
    raw = raw.replace('class Controller {\n\n', 'class Controller {\n    \n')
    raw = raw.replace('LoaderEntry.observed();\n\n', 'LoaderEntry.observed();\n        \n')
    data = raw.encode("utf-8")
    if sha256(data).hexdigest() != "798b88a3317a12701a267ff3970937d0dee7cb2338a5ac36e119e84fd0929b5f":
        raise ValueError("unexpected control mod")
    return data


if __name__ == "__main__":
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("side", choices=("old", "current"))
    cli.add_argument("destination", type=Path)
    args = cli.parse_args()
    entry = render(args.side == "old")
    owner = controller()
    boot = SERVER.read_bytes()
    if sha256(boot).hexdigest() != "ac4f6af7a2e5d3027aabc1640f59574792a28a74b2292e5505375b5287ef786c":
        raise ValueError("wrong server bootstrap")
    args.destination.mkdir(parents=True, exist_ok=False)
    (args.destination / "Delegate.java").write_bytes(boot)
    (args.destination / "LoaderEntry.java").write_bytes(entry)
    (args.destination / "Controller.java").write_bytes(owner)
