"""Incremental local verification of pinned mod cases. Never executes downloaded descriptors."""
import argparse
import json
import os
from pathlib import Path
import platform
import subprocess
import tempfile

from components import load, relative, require
from strict_artifacts import fingerprint, runtime_payload, sha256


def content(path, payload=False):
    if path.is_symlink() or getattr(path, "is_junction", lambda: False)():
        raise ValueError(f"Linked input: {path}")
    if path.is_file():
        if payload and path.suffix.lower() == ".jar":
            return runtime_payload(path)
        return sha256(path)
    require(path.is_dir(), f"Missing input: {path}")
    return fingerprint([(child.name, content(child, payload)) for child in sorted(path.iterdir())])


def run_case(case, root, cache, *, fresh=False, run=subprocess.run):
    """Require every stage to expose its outputs in a new directory. Never overwrite an old receipt."""
    require(case["route"] in load().smoke and case["id"] and case["environment"], "Unbound case")
    cache = cache.resolve()
    cache.mkdir(parents=True, exist_ok=True)
    outputs, results = {}, {}
    for stage in case["stages"]:
        name, kind = stage["id"], stage["kind"]
        require(name and name not in outputs and kind in {"convert", "build", "native"}, "Invalid stage")
        native = kind == "native"
        require(stage["command"] and stage["inputs"] and stage["verify"], "Incomplete stage")
        if native:
            require(stage["scenario"] and stage["runtime"], "Missing scenario or runtime")
        sources = {}
        for label, ref in stage["inputs"].items():
            if ref.startswith("@"):
                parent, _, filename = ref[1:].partition("/")
                sources[label] = outputs[parent] / relative(filename) if filename else outputs[parent]
            else:
                sources[label] = (root / ref).absolute()
            require(not cache.is_relative_to(sources[label].resolve()), "Cache inside an input")
        def snapshot():
            # Temporary output names never identify a prior stage. Keep the
            # actual name for files loaded by name, including ordered libraries.
            return [(label, stage["inputs"][label] if path.is_dir() else path.name,
                     content(path, native and label in stage.get("payloads", [])))
                    for label, path in sources.items()]
        before = snapshot()
        identity = dict(schema=1, route=case["route"], case=case["id"], environment=case["environment"],
                        host=[platform.system(), platform.machine()], stage=name, kind=kind,
                        inputs=before, command=stage["command"], settings=stage.get("settings"),
                        scenario=stage.get("scenario"), runtime=stage.get("runtime"))
        key = fingerprint(identity)
        record = cache / (key + ".json")
        def execute(argv, folder):
            args = [arg.format_map(dict(sources, out=folder)) for arg in argv]
            return run(args, cwd=root, check=False).returncode == 0
        output = None
        if not fresh and record.is_file():
            try:
                prior = json.loads(record.read_bytes())
                folder = cache / relative(prior["directory"])
                if (prior["key"] == key and folder.resolve().parent == cache
                        and content(folder) == prior["digest"] and execute(stage["verify"], folder)
                        and content(folder) == prior["digest"] and snapshot() == before):
                    output = folder
            except (ValueError, KeyError, OSError, TypeError):
                pass
        reused = output is not None
        if not reused:
            folder = Path(tempfile.mkdtemp(prefix=key[:12] + "-", dir=cache))
            require(execute(stage["command"], folder), f"{name} failed")
            require(any(folder.iterdir()) and execute(stage["verify"], folder), f"{name} verification failed")
            require(snapshot() == before, f"Inputs changed during {name}")
            receipt = dict(key=key, directory=folder.name, digest=content(folder), identity=identity)
            with tempfile.NamedTemporaryFile("w", dir=cache, encoding="utf-8", delete=False) as stream:
                json.dump(receipt, stream, sort_keys=True)
            os.replace(stream.name, record)
            output = folder
        outputs[name] = output
        results[name] = dict(reused=reused, key=key, output=str(output))
    require(results, "Empty case")
    return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="Trusted local case file with explicit commands and pinned inputs")
    parser.add_argument("--cache", required=True, type=Path)
    parser.add_argument("--fresh", action="store_true")
    parser.add_argument("--route", action="append")
    args = parser.parse_args()
    cases = json.loads(args.manifest.read_bytes())
    selected = [c for c in cases if not args.route or c["route"] in args.route]
    require(selected and set(args.route or []) <= {c["route"] for c in selected}, "No cases for selected route")
    if args.route:
        selected.sort(key=lambda c: args.route.index(c["route"]))
    for case in selected:
        outcome = run_case(case, args.manifest.resolve().parent, args.cache, fresh=args.fresh)
        print(json.dumps(dict(route=case["route"], id=case["id"], results=outcome)), flush=True)
