"""Pin the Forge 1.18.2 (JDK 17 Mojang) and Forge 1.16.5 (JDK 8 MCP/SRG) development SDKs for --sdk-lock."""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import zipfile


def pin_sdk(
    output: Path,
    source: Path,
    target: Path,
    source_classpath: list[Path],
    target_classpath: list[Path],
) -> dict:
    base = output.parent.resolve(strict=True)

    def pin(jar: Path, required_entries: tuple[str, ...] = ()) -> dict[str, str]:
        path = jar.resolve(strict=True)
        if not path.is_relative_to(base) or path.suffix != ".jar":
            raise ValueError(f"JAR must be inside the SDK lock directory: {jar}")
        with zipfile.ZipFile(path) as archive:
            names = set(archive.namelist())
            for marker in required_entries:
                if marker not in names:
                    raise ValueError(f"Wrong development SDK: {path.name} (missing {marker})")
            if not names:
                raise ValueError(f"Empty library: {path.name}")
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        return {"path": path.relative_to(base).as_posix(), "sha256": digest}

    # Source is Forge 1.18.2 (Mojang-mapped: net.minecraft.world.level.Level)
    old = pin(source, ("net/minecraft/world/level/Level.class", "net/minecraftforge/common/MinecraftForge.class"))
    # Target is Forge 1.16.5 (MCP/SRG-mapped: net.minecraft.world.World)
    new = pin(target, ("net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class"))
    if old["sha256"] == new["sha256"]:
        raise ValueError("Identical SDKs")

    def libraries(paths: list[Path]) -> list[dict[str, str]]:
        items = [pin(path) for path in paths]
        if len({entry["path"] for entry in [old, new, *items]}) != len(items) + 2:
            raise ValueError("Duplicate SDK or classpath entry")
        return items

    body = {
        "schema": "modporter.sdk-pair.v1",
        "route": "forge-1.18.2-to-forge-1.16.5",
        "source": old,
        "target": new,
        "sourceClasspath": libraries(source_classpath),
        "targetClasspath": libraries(target_classpath),
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("w", encoding="utf-8", newline="\n") as stream:
        json.dump(body, stream, indent=2)
        stream.write("\n")
    return body


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("source", "target", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    for key in ("source-classpath", "target-classpath"):
        parser.add_argument("--" + key, type=Path, action="append", default=[])
    args = parser.parse_args()
    pin_sdk(args.output, args.source, args.target, args.source_classpath, args.target_classpath)
    print("Pinned", args.output)
