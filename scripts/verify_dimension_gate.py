"""Mandatory dimension evidence for every full strict client run, independent of loader and route."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import uuid
import zipfile

import verify_world_content as content
import vanilla_sound_evidence as vanilla
import external_client_control

ROOT = Path(__file__).resolve().parents[1]
POLICY = ROOT / "src/main/resources/routes/strict-dimensions.json"
HARNESS = ROOT / "src/test/resources/benchmark-process/ModPorterDimensionGate.java"
VANILLA = {"minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"}
DIMENSION = re.compile(r"data/([a-z0-9_.-]+)/dimension/([a-z0-9_./-]+)\.json")
ID = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
MARKER = re.compile(r"\[ModPorterDimensions\] (BEGIN|CLIENT|SERVER|PASS) (.+)$")
FAILURE = re.compile(r"(?i)(?:[/\s\[](?:WARN(?:ING)?|ERROR|FATAL|SEVERE)(?:\]|:|\s)|"
                     r"Exception in thread|Ticking entity|Encountered an unexpected exception|"
                     r"^Caused by: |^\S+(?:Exception|Error): )")
ANSI = re.compile(r"\x1b\[[0-9;]*m")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def live_contract():
    return {role: hashlib.sha256(path.read_bytes()).hexdigest() for role, path in (
        ("policy", POLICY), ("harness", HARNESS), ("verifier", Path(__file__)),
        ("contentHarness", HARNESS.with_name("ModPorterContentGate.java")),
        ("vanillaVerifier", Path(vanilla.__file__)), ("contentVerifier", Path(content.__file__)))}


def dimension_ids(paths):
    """Use the input and the built artifact. A missing dimension cannot pass as a zero-dimension run."""
    dimensions = set()
    for path in paths:
        root = Path(path).resolve(strict=True)
        if root.is_file():
            with zipfile.ZipFile(root) as jar:
                names = jar.namelist()
        else:
            names = []
            for directory in ("src/main/resources", "src/generated/resources", "build/resources/main"):
                resources = root / directory
                if resources.is_dir():
                    names.extend(f.relative_to(resources).as_posix() for f in resources.glob("data/*/dimension/**/*.json"))
        for name in names:
            match = DIMENSION.fullmatch(name)
            if match:
                dimensions.add(":".join(match.groups()))
    return dimensions - VANILLA


def reviewed_lines(logs, audit, harness):
    """Only exact occurrences attributed by the origin audit can pass inside world probes."""
    verified = {Path(log): set() for log in logs}
    if audit is None:
        if len(logs) == 1 and Path(logs[0]).name.endswith("-runClientWorld.log"):
            log = Path(logs[0])
            sidecar = log.with_name(log.name + ".origins.json")
            if sidecar.is_file():
                evidence = json.loads(sidecar.read_text(encoding="utf-8"))
                require(evidence.pop("policy") == vanilla.POLICY and
                        evidence.pop("sha256") == hashlib.sha256(log.read_bytes()).hexdigest(),
                        "Legacy diagnostic evidence has different log bytes or policy")
                for line, proof in evidence.items():
                    require(line.isdigit() and int(line) > 0 and isinstance(proof, str) and proof.strip(),
                            "Malformed legacy diagnostic evidence")
                    verified[log].add(int(line))
        return verified
    require(len(logs) == 2 and harness is not None and audit.get("passed") is True and
            audit.get("runtimeWarningPolicy") == vanilla.POLICY and audit.get("findingCount") == 0,
            "Missing successful diagnostic origin audit")
    console, game = map(Path, logs)
    for path, digest in ((console, audit["logSha256"]), (game, audit["gameLog"]["sha256"])):
        require(hashlib.sha256(path.read_bytes()).hexdigest() == digest, "Diagnostic origin audit binds different logs")
    vanilla.verify_audit(audit, harness, console.parent)
    external_client_control.verify(audit, console.parent)
    for row in audit["allowedConditions"]:
        proof = row.get("evidence") or {}
        kind = proof.get("kind")
        if kind == "vanilla-empty-sound":
            verified[game if row["log"] == "game" else console].add(row["line"])
        elif kind in {"inherited-1211-resource-defect", "external-dependency-dev-mixin-refmap",
                      "unpopulated-optional-tag-recipe-placement", "inherited-1211-missing-model-texture"}:
            require(proof.get("targetJarSha256") == harness["target"]["jarSha256"] or
                    proof.get("loadedJarOrigin") == "runtimeModJarInventory", "Diagnostic names a different candidate")
            verified[console].add(proof.get("consoleHeaderLine", row["line"]))
            verified[game].update(proof.get("gameLogLines", []))
            if "gameLogHeaderLine" in proof:
                verified[game].add(proof["gameLogHeaderLine"])
    return verified


def parse_log(path, reviewed=()):
    begin = None
    result = None
    events = []
    with Path(path).open(encoding="utf-8-sig", errors="strict") as stream:
        for number, line in enumerate(stream, 1):
            line = ANSI.sub("", line).rstrip()
            marker = MARKER.search(line)
            if marker:
                action, payload = marker.groups()
                if action == "BEGIN":
                    require(begin is None, "Duplicate dimension visit session")
                    begin = json.loads(payload)
                elif action == "PASS":
                    require(begin is not None and result is None, "Unpaired dimension completion")
                    result = json.loads(payload)
                else:
                    require(begin is not None and result is None, "Out-of-session dimension observation")
                    events.append((action, payload))
            if (begin is not None and result is None and FAILURE.search(line)
                    and not content.inherited(number, line, reviewed)):
                raise ValueError(f"Dimension visit logged a warning or error at {path}:{number}: {line[:400]}")
    require(isinstance(begin, list) and isinstance(result, dict), f"No complete native dimension evidence in {path}")
    require(begin == result.get("dimensions"), "Runtime dimension inventory differs from the sealed result")
    return result, events


def verify_visits(result, events, expected):
    policy = json.loads(POLICY.read_text(encoding="utf-8"))
    require(result.get("schema") == policy["schema"] and result.get("origin") == "minecraft:overworld",
            "Wrong dimension contract or origin")
    require(result.get("returned") is True and result.get("spawningRestored") is True,
            "Return to the overworld and restoration of natural spawning are required")
    uuid.UUID(str(result.get("player")))
    dimensions = result.get("dimensions")
    require(isinstance(dimensions, list) and all(isinstance(key, str) and ID.fullmatch(key) for key in dimensions),
            "Malformed dimension inventory")
    require(dimensions == sorted(set(dimensions) - VANILLA), "Duplicate or vanilla dimension in the visit list")
    missing = set(expected) - set(dimensions)
    require(not missing, f"Input or artifact dimensions absent from the running server: {sorted(missing)}")
    visits = result.get("visits")
    require(isinstance(visits, dict) and set(visits) == set(dimensions), "Incomplete dimension visit set")
    confirmed = [value for action, value in events if action == "SERVER"]
    require(confirmed == dimensions, "Server did not confirm every dimension exactly once")
    current = 0
    visible = False
    for action, key in events:
        target = dimensions[current] if current < len(dimensions) else result["origin"]
        require(key == target, "Unexpected client or server dimension transition")
        if action == "CLIENT":
            visible = True
        else:
            require(visible, "Server confirmation lacks a matching loaded client chunk")
            visible = False
            current += 1
    require(visible == bool(dimensions), "Missing client return to the original overworld")
    for key in dimensions:
        visit = visits[key]
        require(isinstance(visit, dict) and visit.get("serverDimension") == visit.get("clientDimension") == key,
                f"Player did not reach {key} on both sides")
        require(visit.get("naturalSpawning") is True and visit.get("entityTickingChunk") is True,
                f"Natural spawning or entity ticking disabled in {key}")
        require(type(visit.get("serverTicks")) is int and visit["serverTicks"] >= policy["minimumServerTicks"]
                and type(visit.get("clientTicks")) is int and visit["clientTicks"] >= 20,
                f"Dimension did not stay active long enough: {key}")
        observed = visit.get("naturalMobs")
        require(isinstance(observed, dict), f"Missing natural mob observations for {key}")
        for entity in policy["naturalMobs"].get(key, []):
            require(entity in observed, f"No natural AI tick evidence for {entity} in {key}")
        for entity, record in observed.items():
            require(ID.fullmatch(entity) and isinstance(record, dict) and record.get("aiEnabled") is True
                    and record.get("spawnReason") in {"NATURAL", "CHUNK_GENERATION"}
                    and type(record.get("ticks")) is int and record["ticks"] >= policy["minimumMobTicks"],
                    f"Invalid natural mob tick evidence for {entity} in {key}")
            uuid.UUID(str(record.get("uuid")))


def verify(logs, inputs, harness=None, manifest=None, namespace=None, audit=None):
    require(bool(logs) and bool(inputs), "Dimension checks require runtime logs and source or artifact inputs")
    reviewed = reviewed_lines(logs, audit, harness)
    expected = dimension_ids(inputs)
    result = None
    for path in logs:
        observed, events = parse_log(path, reviewed[Path(path)])
        verify_visits(observed, events, expected)
        if result is not None:
            require(result == observed, "Console and game dimension receipts disagree")
        result = observed
    if harness is not None:
        require(harness.get("dimensionVisits") == result, "Harness and native dimension log disagree")
    coverage = content.verify(logs, harness, manifest, namespace, reviewed)
    policy = json.loads(POLICY.read_text(encoding="utf-8"))
    for item in coverage["inventory"]["BLOCK"]:
        effect = policy.get("consumedPlacements", {}).get(item)
        observed = coverage["observations"][f"BLOCK/{item}"]
        attachment = policy.get("attachedPlacements", {}).get(item)
        if attachment is not None:
            require(observed["placed"] == item and item != attachment["host"]
                    and observed.get("attachedTo") == attachment["host"]
                    and observed.get("attachmentStateKey") == attachment["stateKey"],
                    f"Missing native attached state for {item}")
        else:
            require("attachedTo" not in observed and "attachmentStateKey" not in observed,
                    f"Unapproved attachment for {item}")
        primer = policy.get("primedPlacements", {}).get(item)
        if primer is not None:
            require(observed.get("primedBy") == primer and observed.get("primedStackSynced") is True
                    and observed["placed"] != primer, f"Missing synchronized first use for {item}")
        else:
            require("primedBy" not in observed and "primedStackSynced" not in observed,
                    f"Unapproved first use for {item}")
        if item in policy.get("sneakPlacements", []):
            require(observed.get("sneakPlacement") is True, f"Missing sneak placement for {item}")
        else:
            require("sneakPlacement" not in observed, f"Unapproved sneak placement for {item}")
        conversion = policy.get("inPlacePlacements", {}).get(item)
        if conversion is not None:
            require(conversion["input"] != conversion["result"] and observed.get("convertedFrom") == conversion["input"]
                    and observed.get("placed") == conversion["result"] and observed.get("conversionInput") == "USE_BLOCK",
                    f"Missing in-place block use for {item}")
        else:
            require("convertedFrom" not in observed and "conversionInput" not in observed,
                    f"Unapproved in-place placement for {item}")
        link = policy.get("linkPlacements", {}).get(item)
        if link is not None:
            require(observed.get("placed") == link["result"] and observed.get("linkedAnchors") == 2,
                    f"Missing native two-point placement for {item}")
        else:
            require("linkedAnchors" not in observed, f"Unapproved link placement for {item}")
        layout = policy.get("blockSupports", {}).get(item)
        if layout is not None:
            require(policy.get("supportLayouts", {}).get(layout) and observed.get("supportLayout") == layout,
                    f"Missing verified placement support for {item}")
        else:
            require("supportLayout" not in observed, f"Unapproved placement support for {item}")
        if effect is not None:
            spawned = observed.get("spawnedUuids")
            require(effect["entity"] in coverage["inventory"]["MOB"] and observed.get("spawnedType") == effect["entity"]
                    and observed.get("ticksResumed") is True and isinstance(spawned, list)
                    and len(spawned) == effect["count"] == len({uuid.UUID(value) for value in spawned}),
                    f"Missing native placement effect for {item}")
        else:
            require("spawnedUuids" not in observed and "spawnedType" not in observed,
                    f"Unapproved placement substitution for {item}")
    for item in coverage["inventory"]["ITEM"]:
        drop_type = policy.get("livingDrops", {}).get(item)
        observed = coverage["observations"][f"ITEM/{item}"]
        if drop_type is not None:
            require(observed.get("dropType") == drop_type and observed.get("dropStackSynced") is True,
                    f"Missing native drop with synchronized item for {item}")
        else:
            require("dropType" not in observed and "dropStackSynced" not in observed, f"Unapproved drop for {item}")
    summons = policy["summonItems"]
    block_summons = set(policy.get("blockUseSummons", []))
    require(block_summons <= set(summons), "Block summons must identify a registered spawning item")
    companions = policy["companionMobs"]
    for creature in coverage["inventory"]["MOB"]:
        if creature in companions:
            owner = companions[creature]
            observed = coverage["observations"][f"MOB/{creature}"]
            require(owner in coverage["inventory"]["MOB"] and observed.get("companion") == owner
                    and observed.get("companionUuid") != observed["uuid"],
                    f"Missing live companion for {creature} from {owner}")
            uuid.UUID(str(observed.get("companionUuid")))
        if creature in summons:
            item = summons[creature]
            require(item in coverage["inventory"]["ITEM"] and
                    coverage["observations"][f"MOB/{creature}"].get("spawnItem") == item,
                    f"Missing native summoning evidence for {creature} from {item}")
        if creature in block_summons:
            sample = coverage["observations"][f"MOB/{creature}"]
            require(sample.get("spawnInput") == "USE_BLOCK" and sample.get("spawnStackSynced") is True,
                    f"Missing block use and synchronized entity stack for {creature}")
    require(coverage["player"] == result["player"], "Player changed between dimension and content checks")
    return {"passed": True, "contract": live_contract(), "expectedDimensions": sorted(expected),
            "runtime": result, "worldContent": coverage}


def verify_sealed_client(run, candidate_hash):
    """Recheck original native logs on both a fresh acceptance and a receipt cache hit."""
    artifacts = run["artifacts"]
    record = artifacts.get("dimensionVisits")
    require(record and record.get("path"), "Client receipt predates mandatory dimension visits")
    report_path = Path(record["path"])
    require(not report_path.is_symlink() and hashlib.sha256(report_path.read_bytes()).hexdigest() == record["sha256"],
            "Dimension receipt changed")
    report = json.loads(report_path.read_text(encoding="utf-8-sig"))
    require(report.get("passed") is True and report.get("contract") == live_contract(),
            "The dimension validation contract changed")
    staging = json.loads(Path(artifacts["stagingReceipt"]["path"]).read_text(encoding="utf-8-sig"))
    candidate = Path(staging["sourceJarPath"])
    require(hashlib.sha256(candidate.read_bytes()).hexdigest() == candidate_hash == staging["targetJarSha256"],
            "Dimension evidence is bound to a different mod artifact")
    logs = [artifacts[key]["path"] for key in ("runtimeLog", "gameLog")]
    harness = json.loads(Path(artifacts["harnessReceipt"]["path"]).read_text(encoding="utf-8-sig"))
    manifest = None
    if "expectedContentManifest" in staging:
        ref = staging["expectedContentManifest"]
        raw = Path(ref["path"]).read_bytes()
        require(hashlib.sha256(raw).hexdigest() == ref["sha256"], "Item registry manifest changed")
        manifest = json.loads(raw.decode("utf-8-sig"))
    log_record = artifacts.get("logAuditReceipt")
    audit = None
    if log_record and log_record.get("path"):
        raw = Path(log_record["path"]).read_bytes()
        require(hashlib.sha256(raw).hexdigest() == log_record["sha256"], "Log audit changed after sealing")
        audit = json.loads(raw.decode("utf-8-sig"))
        if audit.get("runtimeWarningPolicy") != vanilla.POLICY:
            require(not audit.get("allowedConditions"), "Unverified inherited diagnostic policy")
            audit = None
    replay = verify(logs, [candidate], harness, manifest, staging["targetModId"], audit)
    require(replay["runtime"] == report.get("runtime") and replay["worldContent"] == report.get("worldContent")
            and set(replay["expectedDimensions"]) <= set(report["expectedDimensions"]) <= set(report["runtime"]["dimensions"]),
            "Dimension report disagrees with the candidate or runtime")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", action="append", type=Path, required=True)
    parser.add_argument("--input", action="append", type=Path, required=True)
    parser.add_argument("--harness", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--manifest", type=Path)
    parser.add_argument("--namespace")
    parser.add_argument("--audit", type=Path)
    args = parser.parse_args()
    try:
        harness = json.loads(args.harness.read_text(encoding="utf-8-sig")) if args.harness else None
        manifest = json.loads(args.manifest.read_text(encoding="utf-8-sig")) if args.manifest else None
        audit = json.loads(args.audit.read_text(encoding="utf-8-sig")) if args.audit else None
        record = verify(args.log, args.input, harness, manifest, args.namespace, audit)
        if args.output:
            with args.output.open("x", encoding="utf-8", newline="\n") as out:
                json.dump(record, out, sort_keys=True, indent=2)
                out.write("\n")
        print(json.dumps(record, sort_keys=True))
    except (ValueError, OSError, TypeError, KeyError, zipfile.BadZipFile) as error:
        print(f"Dimension visit failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
