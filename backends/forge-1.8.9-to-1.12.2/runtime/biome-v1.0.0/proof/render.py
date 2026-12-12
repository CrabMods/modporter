#!/usr/bin/env python3
"""Render exact offline 2318, direct 2859 or checked 2859 entrypoints. Verify collected rows separately."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parent
abi = 'forge1122-native-biome-tags/1'
states = ('PREINITIALIZATION', 'INITIALIZATION', 'POSTINITIALIZATION', 'AVAILABLE')
early = 'c73f71cca93fe1f1eb34d205b595fb98af89d134de58b84cb16ad3fd7543cb77'
late = '69d42260f5bb3593fd2df57d918ac39f8b027fb1e9c75645a9ee7dbd4ee83415'
extraInit = 'adb00ccdf17c3b449ce08b3ae6e8666e050849e2dc49932b6f40cd3ba8d0c057'
extraLate = '894941ebbfc5f0a09f6e0dcd4f647a5e889d26d4b5ee1c1a4d74683d09323059'
stockTarget = '44053a0ddab23c624236f73c9eec98ef04498b32de4f23d8415df6dc066fea80'
extraTarget = '5829c4e59ea0a6ebe28da8f8f42621ee8e2e916f7c41dbfec5550a9c600871c1'
oracle = {
    'stock': '81f403b12c711ce736064deed5762861f4f34f3ea58de073724c1ba92045afd9',
    'extra': 'd327263da2c7e9050c1d4819938de97ddad95514356b9169fb96ec1f799865e7',
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read(part):return (root/part).read_text().rstrip()
def observe(left,tokens=None):
 body=read('Observe.java.in')
 controls='HOT COLD SPARSE DENSE WET DRY SAVANNA CONIFEROUS JUNGLE SPOOKY DEAD LUSH NETHER END MUSHROOM MAGICAL OCEAN RIVER WATER MESA FOREST PLAINS MOUNTAIN HILLS SWAMP SANDY SNOWY WASTELAND BEACH DESERT FROZEN'.split()
 assert len(controls)==31,controls
 choices=controls+[s.lower() for s in controls]+[None,'','RARE','VOID','Hot','I','ı','ß','İ','CUSTOM_TEST',' DESERT','FROZEN ']
 if left:
  fields=dict(PARSE='Type.valueOf(raw)',BIOME='BiomeGenBase',LOOKUP='BiomeGenBase.getBiomeGenArray()[i]',MEMBER='BiomeDictionary.isBiomeRegistered(i)',TAG='Type',GET='BiomeDictionary.getTypesForBiome(b)',ID='b.biomeID',NAME='b.biomeName',REPARSE='Type.valueOf(t.name())')
 else:
  fields=tokens
 fields['TAGS']='new String[]{'+','.join(json.dumps(c,ensure_ascii=False) for c in choices)+'}'
 return re.sub(r'\b(?:'+'|'.join(fields)+r')\b',lambda m:fields[m[0]],body)
def entry(parts):
 body=read('Phases.java.in')
 for k,v in parts.items():
  assert body.count(k)==1,k
  body=body.replace(k,v)
 return body
def source(left,v):
 stock=v=='stock'
 return entry(dict(ADDITIONS=('import net.minecraft.world.biome.BiomeGenBase;' if left else 'import net.minecraft.world.biome.Biome;\nimport net.minecraftforge.fml.common.registry.ForgeRegistries;'),LATE_REGISTER='' if stock else ('BiomeDictionary.registerBiomeType(BiomeGenBase.ocean,Type.HOT,Type.SANDY);' if left else 'BiomeDictionary.addTypes(Biome.getBiomeForId(0),Type.HOT,Type.SANDY);'),CAPTURE='com.modporter.capture.forge189.LegacyBiomeIndex.capture()' if left else 'target()',OBSERVE=observe(True) if left else 'out.println("DIRECT");',FUNCTIONS='' if left else read('Direct.java.in'),EXTRA_CHECK='' if left else 'if (FMLLaunchHandler.isDeobfuscatedEnvironment()) throw new AssertionError();'))

def checked(v, tables):
 phases=":".join(map(sha,tables))
 if v=='stock':
  bad='0'*64
  reason='missing deployment directory'
 else:
  bad='9'*64

  reason='snapshot changed'
 guard=read('Guard.java.in').replace('BAD_HASH','"'+':'.join([bad]*4)+'"').replace('BAD_REASON','"'+reason+'"')
 # Do not replace the ABI marker inside a quoted diagnostic.
 guard=guard.replace('(ABI,','("'+abi+'",').replace(', PHASES,',', "'+phases+'",')
 descriptor='("'+abi+'", '
 tokens=dict(PARSE='NativeBiomeTags.parse'+descriptor+'raw)',BIOME='Biome',LOOKUP='Biome.getBiomeForId(i)',MEMBER='(i != 127 && (i < 128 || label.equals("POSTINITIALIZATION") || label.equals("AVAILABLE")))',TAG='LegacyBiomeType',GET='NativeBiomeTags.types'+descriptor+'"'+phases+'", b)',ID='NativeBiomeTags.id'+descriptor+'b)',NAME='NativeBiomeTags.name'+descriptor+'b)',REPARSE='NativeBiomeTags.parse'+descriptor+'t.name())')
 body=source(False,v)
 body=body.replace('import net.minecraft.world.biome.Biome;', 'import net.minecraft.world.biome.Biome;\nimport com.modporter.runtime.forge1122.biome.*;')
 body=body.replace('out.println("DIRECT");',observe(False,tokens)+'\n                verify(label);')
 body=body.replace('    public static void main(', '    '+guard+'\n    public static void main(')
 body=body.replace('        phase("AVAILABLE");','''        Loader fml = Loader.instance();
        if (fml.getModState(fml.getIndexedModList().get("modporter_biome_tags_1122")) != LoaderState.ModState.AVAILABLE)
            throw new AssertionError("missing runtime");
        phase("AVAILABLE");''')
 return body


def files(home, suffix):
    return [(home / (state + suffix)).read_bytes() for state in states]


def verify(variant, old, direct, target):
    expected = [stockTarget] * 4 if variant == 'stock' else [stockTarget] + [extraTarget] * 3
    assert list(map(sha, files(direct, '.tsv'))) == expected
    assert files(target, '.tsv') == files(direct, '.tsv')
    rows = files(old, '.obs')
    assert rows == files(target, '.obs')
    data = b''.join(rows)
    assert len(data.splitlines()) == 1832 and sha(data) == oracle[variant]
    source = [line.split(b'\t') for line in files(old, '.tsv')[-1].splitlines()[1:]]
    native = {line[0]: set(line[3:]) for line in (r.split(b'\t') for r in files(direct, '.tsv')[-1].splitlines()[1:])}
    assert len(source) == 61 and len(native) == 62
    assert sum(set(r[2:]) != native[r[0]] for r in source) == 33
    print(variant, '1832 matching rows; 33 direct membership differences', sha(data))


if __name__ == '__main__':
    if not __debug__:
        sys.exit('Run without -O')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('original', 'direct', 'matched', 'verify'))
    parser.add_argument('variant', choices=('stock', 'extra'))
    for key in ('old', 'direct', 'target'):
        parser.add_argument('--' + key, type=Path)
    args = parser.parse_args()
    variant = args.variant
    if args.operation in ('original', 'direct'):
        sys.stdout.write(source(args.operation == 'original', variant))
    else:
        if not args.old:
            parser.error('supply original run directory via --old')
        tables = files(args.old, '.tsv')
        assert list(map(sha, tables)) == ([early, early, late, late] if variant == 'stock' else
                                           [early, extraInit, extraLate, extraLate])
        if args.operation == 'matched':
            sys.stdout.write(checked(variant, tables))
        else:
            if not args.direct or not args.target:
                parser.error('supply direct and checked run directories via --direct and --target')
            verify(variant, args.old, args.direct, args.target)
