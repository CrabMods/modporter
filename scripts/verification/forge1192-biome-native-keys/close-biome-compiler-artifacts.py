"""Construct a single-owner, pinned closed compiler classpath for this exact role scope."""
import hashlib
import sys
import zipfile
from pathlib import Path

SIDES = {
    "modern-structure-tag": "36299d272205a755a6ef122a88ad64443f2ec0896e6168d1ad82f2a2624717f1",
    "target-structure-tag": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-entity-type-tag": "f586456bf8723029d237c5b8e40273a4eb6406a4d95f825ad568daf7bfffba0a",
    "target-entity-type-tag": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-map-color-copy": "8fc719d5c0457181cc0d3dd7777f7c930f84426d345c72d46169f616983a9bd8",
    "target-map-color-copy": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-pack-version": "53b85b6509253441978fa0330324b93032d4518a78d3814a000de9c3b3b2da23",
    "target-pack-version": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-criterion": "d8f01327ac28d1f74fa48c2b4531204cf57e7ec69a0d6f93913eaeeb2a9f4758",
    "target-criterion": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-dye": "66b288aff9fc6e9bc77d646f6fea2a8d3856d3882cbd106e93d7343ac8d250bb",
    "target-dye": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-audio": "6071fe0812df83264b62d8c300be4a9b35b9cdedaefeafb1c08dbe75e274b3aa",
    "target-audio": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    "modern-climate": "9bc8d35d6a0c9356dcbdfee14b772f0c5f525980c8429fd4d9e2714438d7a05c",
    "modern": "e295fe415d0a3d265d3c8a3dd79b4a3ab751edb89c958654e735beb7d50f43a0",
    "target": "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
}
OWNERS = {
    "net/minecraft/resources/ResourceKey.class",
    "net/minecraft/resources/ResourceLocation.class",
    "net/minecraft/core/Registry.class",
    "net/minecraft/core/registries/Registries.class",
    "net/minecraft/world/level/biome/Biome.class",
    "net/minecraft/world/level/levelgen/placement/PlacedFeature.class",
    "net/minecraft/world/level/levelgen/carver/ConfiguredWorldCarver.class",
}

def sha(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()

def main():
    side = sys.argv[1]
    named, stock, output = (Path(p).resolve() for p in sys.argv[2:])
    if sha(named) != SIDES[side]:
        raise ValueError("Wrong exact official named SDK for the selected biome role")
    defined = OWNERS if side != "modern-climate" else OWNERS | {
        "net/minecraft/world/level/biome/Biome$BiomeBuilder.class",
        "net/minecraft/world/level/biome/Biome$Precipitation.class",
    }
    if side.endswith(("-audio","-dye","-criterion","-pack-version","-map-color-copy","-entity-type-tag","-structure-tag")):
        defined=defined | {s+".class" for s in (
            "net/minecraftforge/registries/DeferredRegister",
            "net/minecraftforge/registries/RegistryObject",
            "net/minecraftforge/registries/ForgeRegistries",
            "net/minecraftforge/registries/IForgeRegistry",
            "net/minecraft/sounds/SoundEvent",
            "net/minecraft/sounds/Musics",
            "net/minecraft/core/Holder",
        )}
    if side.endswith(("-dye","-criterion","-pack-version","-map-color-copy","-entity-type-tag","-structure-tag")):
        defined=defined | {s+".class" for s in (
            "net/minecraft/world/item/DyeColor",
            "net/minecraft/world/level/material/MapColor",
            "net/minecraft/world/level/material/MaterialColor",
        )}
    if side.endswith(("-criterion","-pack-version","-map-color-copy","-entity-type-tag","-structure-tag")):
        defined=defined | {s+".class" for s in (
            "net/minecraft/advancements/critereon/" + ("ContextAwarePredicate" if side.startswith("modern") else "EntityPredicate$Composite"),
            "net/minecraft/advancements/critereon/EntityPredicate",
            "net/minecraft/advancements/critereon/SerializationContext",
            "net/minecraft/world/level/storage/loot/LootContext",
            "net/minecraft/world/level/storage/loot/predicates/LootItemCondition",
        )}
    if side.endswith(("-pack-version","-map-color-copy","-entity-type-tag","-structure-tag")):
        defined=defined | {s+".class" for s in (
            "net/minecraft/DetectedVersion",
            "net/minecraft/WorldVersion",
            "net/minecraft/server/packs/PackType",
        )}
    if side.endswith(("-map-color-copy","-entity-type-tag","-structure-tag")):
        defined=defined | {s+".class" for s in (
            "net/minecraft/world/level/block/state/BlockBehaviour",
            "net/minecraft/world/level/block/state/BlockBehaviour$Properties",
            "net/minecraft/world/level/material/" + ("MapColor" if side.startswith("modern") else "MaterialColor"),
        )}
    if side.endswith(("-entity-type-tag","-structure-tag")):
        defined=defined | {s+".class" for s in (
            "net/minecraft/world/entity/Entity",
            "net/minecraft/world/entity/EntityType",
            "net/minecraft/tags/TagKey",
        )}
    if side.endswith("-structure-tag"):
        defined=defined | {"net/minecraft/world/level/levelgen/structure/Structure.class"}
    candidates = [named, *sorted((stock / "libraries").rglob("*.jar"))]
    seen = set()
    with output.open("x", encoding="utf8") as report:
        for i, candidate in enumerate(candidates):
            item = candidate.resolve(strict=True)
            if item in seen:
                continue
            with zipfile.ZipFile(item) as archive:
                overlap = defined.intersection(archive.namelist())
            if i and overlap:
                allowed=("-server.jar","-srg.jar","-universal.jar") if side.endswith(("-audio","-dye","-criterion","-pack-version","-map-color-copy","-entity-type-tag","-structure-tag")) else ("-server.jar","-srg.jar")
                if not item.name.endswith(allowed):
                    raise ValueError(f"Competing native owner in {item.name}")
                continue
            seen.add(item)
            print(sha(item), item, sep="\t", file=report)
    if side=="target-pack-version":
        java_bridge=[p for p in seen if p.name=="javabridge-1.2.24.jar"]
        if len(java_bridge)!=1 or sha(java_bridge[0])!="b5f8871a1799b36e27a5f2ad8a4b47db39210031c967b794707b92e9e3f8598e":
            output.unlink()
            raise ValueError("Missing exact Mojang JavaBridge compiler role")
    print(len(seen), sha(output))

if __name__ == "__main__":
    main()
