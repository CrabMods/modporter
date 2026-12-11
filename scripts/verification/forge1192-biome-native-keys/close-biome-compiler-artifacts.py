"""Construct a single-owner, pinned closed compiler classpath for this exact role scope."""
import hashlib
import sys
import zipfile
from pathlib import Path

SIDES = {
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
                if not item.name.endswith(("-server.jar", "-srg.jar")):
                    raise ValueError(f"Competing native owner in {item.name}")
                continue
            seen.add(item)
            print(sha(item), item, sep="\t", file=report)
    print(len(seen), sha(output))

if __name__ == "__main__":
    main()
