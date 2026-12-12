#!/usr/bin/env python3
"""Render receipt-bound Java drivers only; these sources are never packaged in the runtime."""
from hashlib import sha256
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
STOCK = "71cbc9b73fc37b2a28e1fd74476a8b45646793c26c60a55fa236a87af97f55e3"
CUSTOM = "3b0315d4429daaf5b0f55dbc3435b07c67f5814b652d7d26bebcfcc73d9aedca"
CASE = "072d108a2ca2f53b75f31105eb8a403a5227bff657a7863574246a3389776142"
ALIAS = "7b37b1f95d6aa4567a94dd5bb45a3b987c3400baa2780bec7e756fa0e7c2f6eb"
LATE = dict(stock=STOCK, custom=CUSTOM, permuted=CUSTOM, case=CASE, alias=ALIAS)
PHASES = ("PREINITIALIZATION", "INITIALIZATION", "POSTINITIALIZATION", "AVAILABLE")


def digest(blob):
    return sha256(blob).hexdigest()


def template(name):
    return (HERE / (name + ".java.in")).read_text(encoding="utf-8")


def render(variant, side):
    late = LATE[variant]
    if side not in ("original", "stages", "target"):
        raise ValueError(side)
    old = side != "target"
    if side == "original":
        entry = template("Original")
    elif side == "stages":
        entry = template("Stages")
    else:
        entry = template("Target").replace("PHASE_PAIR", STOCK + ":" + late).replace("NO_CAPTURE", "")
    imports = field = register = ""
    if variant != "stock":
        imports, field, register = declarations(old, "custom" if old and variant == "permuted" else variant)
    controller = template("Controller").replace("ADDITIONS", imports).replace("EXTRA", field).replace("REGISTRATION", register)
    if side != "original":
        controller = controller.rstrip()[:-1] + template("Hooks")
    return {"LoaderEntry.java": entry, "Controller.java": controller}


def verify(variant, original, stages, target):
    def read(directory, name):
        return (directory / name).read_bytes()
    first = read(stages, PHASES[0] + ".tsv")
    late = read(original, "blocks.tsv")
    if (digest(first), digest(late)) != (STOCK, LATE[variant]):
        raise ValueError("wrong observations")
    if any(read(stages, name + ".tsv") != late for name in PHASES[1:]):
        raise ValueError("unstable later registry")
    sections = [(stages, name + ".obs", 42) for name in PHASES] + [(original, "lookup.obs", 4817)]
    combined = b""
    for folder, name, count in sections:
        source = read(folder, name)
        if source != read(target, name) or len(source.splitlines()) != count:
            raise ValueError("different trace: " + name)
        combined += source
    print(variant, len(combined.splitlines()), digest(combined))


def declarations(left,variant):
 assert variant in ['custom','permuted','case','alias']
 declarations='''import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
'''
 if left: declarations+='import net.minecraftforge.fml.common.registry.GameRegistry;\n'
 else: declarations+='''import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
'''
 declarations+='@SuppressWarnings("deprecation")'
 order=['order_a','order_b']
 if not left and variant=='permuted': order.reverse()
 if variant=='case':order.append('UserBlock' if left else 'userblock')
 field='''private static final class TestBlock extends Block {
        TestBlock() { super(Material.MATERIAL); }
    }
    '''.replace('MATERIAL','rock' if left else 'ROCK')
 if left:
  reg='\n        '.join('GameRegistry.registerBlock(new TestBlock(),"'+part+'");' for part in order)
  if variant=='alias':
   declarations=declarations.replace('@SuppressWarnings','import net.minecraft.util.ResourceLocation;\nimport net.minecraftforge.fml.common.registry.GameData;\n@SuppressWarnings')
   reg+='''
        java.util.Map<ResourceLocation,ResourceLocation> old = new java.util.HashMap<>();
        old.put(new ResourceLocation("lookupfixture","virtual_alias"),new ResourceLocation("lookupfixture","order_a"));
        old.put(new ResourceLocation("lookupfixture","Alias"),new ResourceLocation("lookupfixture","virtual_alias"));
        GameData.getBlockRegistry().loadAliases(old);'''
  return declarations,field,reg
 events='''public Controller() { MinecraftForge.EVENT_BUS.register(this); }
    @SubscribeEvent public void register(RegistryEvent.Register<Block> event) {
        for (String name : new String[]{ORDER}) {
            TestBlock value = new TestBlock();
            value.setRegistryName("lookupfixture",name);
            event.getRegistry().register(value);
        }
    }'''.replace('ORDER',','.join('"'+part+'"' for part in order))
 return declarations,field+events,''

if __name__ == "__main__":
    mode, variant, *paths = sys.argv[1:]
    if mode == "verify":
        verify(variant, *(Path(x) for x in paths))
    else:
        [root] = paths
        folder = Path(root)
        folder.mkdir()
        for name, content in render(variant, mode).items():
            raw = content.encode("utf-8")
            (folder / name).write_bytes(raw)
            print(digest(raw), name)
