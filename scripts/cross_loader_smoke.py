"""Exercise the public ZIP from a fresh component workspace."""
import os
from pathlib import Path
import subprocess

import zip_consumer
import zip_sdk


def cold_launcher(archive, producer, route, work, source):
    launcher = zip_consumer.extract(archive, work / "distribution", producer)
    start, end = (x.replace("-", "@", 1) for x in route.split("-to-"))
    endpoints = ["--from", start, "--to", end]
    mode = ("yarn" if route in zip_sdk.CROSS_LOADER_FORGE_ROUTES
            else zip_sdk.source_mappings(route, ["port", "--src", str(source)]))
    for options in zip_sdk.cold_options(route):
        cold = subprocess.run([launcher, "sdk", *endpoints, "--offline", *options], cwd=work,
                              capture_output=True, text=True, timeout=120)
        if cold.returncode == 0 or "No prepared SDK" not in cold.stderr:
            raise ValueError(f"Expected cold SDK cache for {route} {options}")
    return launcher, endpoints, mode


def offline_lock(launcher, endpoints, route, work, mode):
    cache = Path(os.environ["MODPORTER_SDK_CACHE"]).resolve()
    key = zip_consumer.digest(launcher.parent / "components.lock.json")[:16]
    expected = cache / f"{route}-{key}-{mode}" / "sdk.json"
    warm = subprocess.run([launcher, "sdk", *endpoints, "--offline", "--mappings", mode],
                          cwd=work, check=True, capture_output=True, text=True, timeout=120)
    lock = Path(warm.stdout.strip()).resolve(strict=True)
    if lock != expected:
        raise ValueError("Wrong offline SDK cache entry")
    zip_sdk.validate(lock, route, mode)
    return lock
