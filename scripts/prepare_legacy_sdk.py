"""Pin the two Forge development SDKs and ordered dependency lists for a portable CLI invocation."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile


ROUTES = {
    "forge-1.7.10-to-forge-1.8.9": (
        {"net/minecraft/world/World.class", "cpw/mods/fml/common/Mod.class"},
        {"net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class"},
    ),
    "forge-1.8.9-to-forge-1.7.10": (
        {"net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class", "net/minecraft/util/BlockPos.class"},
        {"net/minecraft/world/World.class", "cpw/mods/fml/common/Mod.class"},
    ),
    "forge-1.8.9-to-forge-1.12.2": (
        {"net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class", "net/minecraft/util/BlockPos.class"},
        {"net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class", "net/minecraft/util/math/BlockPos.class"},
    ),
    "forge-1.12.2-to-forge-1.16.5": (
        {"net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class"},
        {"net/minecraft/world/World.class", "net/minecraftforge/fml/common/Mod.class"},
    ),
}


def pin_sdk(output, source, target, source_classpath, target_classpath, route="forge-1.7.10-to-forge-1.8.9"):
    if route not in ROUTES:
        raise ValueError(f"Unsupported route: {route}")
    source_markers, target_markers = ROUTES[route]
    base = output.parent.resolve(strict=True)

    def pin(jar, markers=None):
        path = jar.resolve(strict=True)
        if not path.is_relative_to(base) or path.suffix != ".jar":
            raise ValueError(f"JAR must be inside the SDK lock directory: {jar}")
        with zipfile.ZipFile(path) as archive:
            names = set(archive.namelist())
            if markers and not markers.issubset(names):
                missing = ", ".join(sorted(markers - names))
                raise ValueError(f"Wrong development SDK: {path.name} (missing {missing})")
            if not names:
                raise ValueError(f"Empty library: {path.name}")
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        return {"path": path.relative_to(base).as_posix(), "sha256": digest}

    old = pin(source, source_markers)
    new = pin(target, target_markers)
    if old["sha256"] == new["sha256"]:
        raise ValueError("Identical SDKs")

    def libraries(paths):
        items = [pin(path) for path in paths]
        if len({entry["path"] for entry in [old, new, *items]}) != len(items) + 2:
            raise ValueError("Duplicate SDK or classpath entry")
        return items

    body = {"schema": "modporter.sdk-pair.v1", "route": route,
            "source": old, "target": new,
            "sourceClasspath": libraries(source_classpath), "targetClasspath": libraries(target_classpath)}
    with output.open("w", encoding="utf-8", newline="\n") as stream:
        json.dump(body, stream, indent=2)
        stream.write("\n")
    return body


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", default="forge-1.7.10-to-forge-1.8.9", choices=sorted(ROUTES))
    for key in ("source", "target", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    for key in ("source-classpath", "target-classpath"):
        parser.add_argument("--" + key, type=Path, action="append", default=[])
    args = parser.parse_args()
    pin_sdk(args.output, args.source, args.target, args.source_classpath, args.target_classpath, route=args.route)
    print("Pinned", args.output)
