"""Minimal client evidence for tests exercising the mandatory dimension admission checks."""
import hashlib
import json
from pathlib import Path
import zipfile

import verify_dimension_gate as gate


def log_text(report):
    lines = ["[Server thread/INFO] [ModPorterDimensions] BEGIN " + json.dumps(report["dimensions"])]
    for key in report["dimensions"]:
        lines.extend([f"[Render thread/INFO] [ModPorterDimensions] CLIENT {key}",
                      f"[Server thread/INFO] [ModPorterDimensions] SERVER {key}"])
    if report["dimensions"]:
        lines.append("[Render thread/INFO] [ModPorterDimensions] CLIENT minecraft:overworld")
    lines.append("[Render thread/INFO] [ModPorterDimensions] PASS " + json.dumps(report))
    return "\n".join(lines) + "\n"


def report_for(dimensions=()):
    return dict(schema="modporter.dimension-visits.v1", player="00000000-0000-4000-8000-000000000001",
                origin="minecraft:overworld", dimensions=list(dimensions), returned=True, spawningRestored=True,
                visits={key: dict(serverDimension=key, clientDimension=key, serverTicks=120, clientTicks=30,
                                  naturalSpawning=True, entityTickingChunk=True, naturalMobs={}) for key in dimensions})


def attach(root, jar, artifacts, harness):
    jar = Path(jar)
    if not jar.is_file():
        create_jar(jar)
    jar_sha = hashlib.sha256(jar.read_bytes()).hexdigest()
    harness.setdefault("target", {})["jarSha256"] = jar_sha
    return _attach_client(root, jar, jar_sha, artifacts, harness)


def create_jar(jar):
    with zipfile.ZipFile(jar, "w") as archive:
        archive.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="example"\n')


def _attach_client(root, jar, jar_sha, artifacts, harness):
    report = report_for()
    harness["dimensionVisits"] = report

    def seal(role, content):
        path = Path(artifacts[role]["path"]) if role in artifacts else root / f"{role}.json"
        path.write_text(content, encoding="utf-8")
        artifacts[role] = dict(path=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest(), bytes=path.stat().st_size)
        return path

    seal("stagingReceipt", json.dumps(dict(lane="client", sourceJarPath=str(jar),
                                         targetJarSha256=jar_sha, targetModId="example")))
    inventory = dict(BLOCK=[], ITEM=[], MOB=[])
    harness["worldContent"] = dict(schema="modporter.world-content.v1", namespace="example",
                                   inventory=inventory, observations={}, player=report["player"], restored=True)
    seal("harnessReceipt", json.dumps(harness))
    content = (f"[ModPorterContent] BEGIN example {json.dumps(inventory)}\n"
               f"[ModPorterContent] RESTORED example {report['player']}\n[ModPorterContent] PASS example 0\n")
    logs = [seal(role, log_text(report) + content) for role in ("runtimeLog", "gameLog")]
    proof = gate.verify(logs, [jar], harness)
    seal("dimensionVisits", json.dumps(proof))
    return proof
