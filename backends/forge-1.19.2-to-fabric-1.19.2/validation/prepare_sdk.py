"""Prepare the pinned JDK 17 pair for forge-1.19.2-to-fabric-1.19.2."""
from pathlib import Path
import sys

ROUTE = "forge-1.19.2-to-fabric-1.19.2"


def prepare_sdks(output, root, *, gradle_home, jdk17_home, mappings="yarn"):
    sys.path.insert(0, str(Path(root) / "scripts"))
    try:
        from cross_loader_sdk import prepare
    finally:
        sys.path.pop(0)
    return prepare(ROUTE, output, root, gradle_home=gradle_home, jdk17_home=jdk17_home, mappings=mappings)
