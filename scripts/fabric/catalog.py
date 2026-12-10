"""User-facing Fabric profiles, isolated from other loaders and their tests."""
from .route import HOPS, JAVA, NATIVE, REMAP


def route_catalog():
    return {
        "schema": 1,
        "kind": "fabric-route-catalog",
        "routes": [
            {
                "id": f"fabric-{source}-to-fabric-{target}",
                "from": f"fabric@{source}",
                "to": f"fabric@{target}",
                "status": "SOURCE_ONLY_EXPERIMENTAL",
                "target_profile": {
                    "javaRelease": JAVA[target],
                    "buildPlugin": NATIVE if target == "26.1.2" else REMAP,
                    "mappingMode": "unobfuscated" if target == "26.1.2" else "mojang-mapped",
                    "versionPins": "caller-supplied exact SDK lock",
                },
                "validation": {"build": "NOT_RUN", "native_runtime": "NOT_RUN", "strict": "NOT_VERIFIED"},
            }
            for source, target in HOPS.items()
        ],
    }
