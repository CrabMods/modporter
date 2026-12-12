"""Attribute pre-world resource diagnostics using an independent native client control."""
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import sys
from zipfile import ZipFile

KIND = "external-client-control"
PREFIX = KIND + ":"
EVENT = re.compile(r"^\[[^\]]+\] \[([^]]+)/(WARN|ERROR)\] \[([^]]+)\]: (.+)$")
MODEL_LOGGERS = {"ModelManager", "ClientItemInfoLoader", "ModelDiscovery"}
ID = r"[a-z0-9_.-]+:[a-z0-9_./-]+"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def sha(path):
    require(path.is_file() and not path.is_symlink(), f"Missing or linked control input: {path}")
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inventory(root):
    harness = read(root / "harness.json")
    session = read(root / "runtime-session.json")
    staging = read(root / "staging.json")
    target = harness["target"]
    require(harness["lane"] == "client" and session["sessionId"] == harness["sessionId"]
            and session["passed"] and session["runtimeExitValidated"] and session["harnessValidated"]
            and session["exitCode"] == 0 and session["harnessReceiptSha256"] == sha(root / "harness.json")
            and harness["allScenariosPassed"] and not harness["failedCount"] and not harness["cleanupFailureCount"]
            and harness["worldContent"]["restored"] and harness["serverPlayerStateRestored"]
            and harness["dimensionVisits"]["returned"] and target["originIsExpectedRegularJar"],
            "An incomplete or aborted client cannot prove diagnostic origin")
    mod = target["modId"]
    jar = Path(staging["sourceJarPath"])
    require(staging["targetModId"] == mod and sha(jar) == staging["targetJarSha256"] == target["jarSha256"],
            "Unbound client target")
    loaded = {}
    for entry in target["runtimeModJarInventory"]:
        name = entry["modId"]
        require(name not in loaded, "Duplicate loaded mod identity")
        if name == "exact_jar_validation":
            continue
        path = jar if name == mod else Path(entry["path"])
        require(entry["regularJar"] and sha(path) == entry["sha256"], f"Client input changed: {name}")
        loaded[name] = entry["sha256"]
    require(loaded.pop(mod) == target["jarSha256"] and {"minecraft", "neoforge"} < loaded.keys(),
            "Control requires the loaded target, game, loader and external dependencies")
    with ZipFile(jar) as archive:
        for name in archive.namelist():
            parts = name.split("/")
            require(len(parts) < 3 or parts[0] not in {"assets", "data"} or parts[1] not in loaded,
                    f"Target supplies a dependency resource: {name}")
    return harness, loaded, staging["pristineWorld"]["manifestSha256"]


def eligible(thread, level, logger, message, following, dependencies):
    # No generic exception, ERROR, class-loading or namespace allowlist.
    if level == "ERROR":
        if thread != "resourceLoad":
            return False
        if logger == "ModelManager":
            match = re.fullmatch(r"Failed to load model ([\w.-]+):models/[\w./-]+\.json", message)
            return (match and match[1] in dependencies and
                    re.fullmatch(r"com\.google\.gson\.JsonParseException: Unknown loader: " + ID +
                                 r" \(did you forget to register it\?\) Available loaders: [a-z0-9_:., -]+", following))
        match = re.fullmatch(r"Couldn't parse item model '([\w.-]+):[\w./-]+' from pack 'mod/\1': Unknown element id: " + ID, message)
        return logger == "ClientItemInfoLoader" and match and match[1] in dependencies
    if logger == "mixin" and thread == "main":
        match = re.fullmatch(r"Error loading class: ([\w/$]+) \(java.lang.ClassNotFoundException: ([\w.$]+)\)", message)
        return match and match[1].replace("/", ".") == match[2]
    if logger in MODEL_LOGGERS and thread in {"resourceLoad", "Render thread"}:
        return message.startswith(("Missing model for variant: ", "Missing item model for location ",
                                   "Missing block model: ", "Missing textures in model "))
    return (logger in dependencies and thread == "Render thread" and
            (message.startswith(("Template references nonexistent recipe ", "Invalid icon item stack: "))
             or re.fullmatch(r"Recipe " + ID + r" \(of type " + ID + r"\) not found", message)))


def events(path, dependencies, targets):
    lines = path.read_text(encoding="utf-8-sig").splitlines()
    result = defaultdict(list)
    for index, line in enumerate(lines):
        if "[ModPorterDimensions] BEGIN " in line or "[ModPorterContent] BEGIN " in line:
            break
        match = EVENT.fullmatch(line)
        if not match:
            continue
        thread, level, owner, message = match.groups()
        logger = owner.rstrip("/")
        if logger.startswith(("net.minecraft.client.resources.model.", "minecraft/")):
            logger = re.split(r"[./]", logger)[-1]
        following = lines[index + 1] if index + 1 < len(lines) else ""
        if not eligible(thread, level, logger, message, following, dependencies):
            continue
        cause = following if level == "ERROR" and logger == "ModelManager" else ""
        if any(name in message or name in cause for name in targets):
            continue
        if message.startswith("Missing textures in model ") and message.endswith(":"):
            for i in range(index + 1, len(lines)):
                texture = lines[i].strip()
                if not lines[i].startswith(" ") or not re.fullmatch(ID, texture):
                    break
                if not any(name in texture for name in targets):
                    result[thread, level, logger, message + " " + texture, cause].append(i + 1)
        else:
            result[thread, level, logger, message, cause].append(index + 1)
    else:
        raise ValueError("Missing native client world boundary")
    return result


def derive(root, control):
    control = control.resolve(strict=True)
    receipt = control / "validation-run.json"
    ledger = read(receipt)
    require(ledger["lane"] == "client" and ledger["noItemRegistrations"] and ledger["harnessSource"]["unchanged"]
            and all(code == 0 for key, code in ledger["exitResults"].items() if key != "strictLogAudit"),
            "Control requires a clean zero-item fixture apart from its log audit")
    for role, name in (("runtimeLog", "runtime.log"), ("gameLog", "game-latest.log"),
                       ("harnessReceipt", "harness.json"), ("runtimeSessionReceipt", "runtime-session.json"),
                       ("stagingReceipt", "staging.json"), ("harnessSourceManifest", "harness-source-manifest.json")):
        artifact = ledger["artifacts"][role]
        require(Path(artifact["path"]).samefile(control / name) and sha(control / name) == artifact["sha256"],
                f"Control artifact mismatch: {role}")
    live, loaded, fixture = inventory(root)
    other, reference, baseline = inventory(control)
    targets = (live["target"]["modId"], other["target"]["modId"])
    require(targets[0] != targets[1] and live["sessionId"] != other["sessionId"]
            and live["target"]["jarSha256"] != other["target"]["jarSha256"]
            and not set(targets).intersection(loaded) and other["noItemRegistrations"]
            and other["observedRegisteredItemCount"] == 0 and not any(other["worldContent"]["inventory"].values())
            and loaded == reference and fixture == baseline, "Client control does not isolate the target")
    # The console logger abbreviates class names. Compare the executable, resources and
    # all resolved JARs in addition to the identities actually loaded by the game.
    snapshots = [read(folder / "strict-cache-fingerprint.json") for folder in (root, control)]
    def environment(snapshot):
        jars = [pair for pair in snapshot["runtimeClasspaths"]["runValidationClient"]["files"]
                if pair[0].endswith(".jar")]
        return (snapshot["target"], snapshot["files"]["java"], snapshot["files"]["javaModules"],
                snapshot["assets"], snapshot["runtimeDependencies"], jars)
    require(environment(snapshots[0]) == environment(snapshots[1]), "Different client runtime inputs")
    dependencies = set(loaded) - {"minecraft", "neoforge"}
    logs = [events(folder / name, dependencies, targets)
            for folder in (root, control) for name in ("runtime.log", "game-latest.log")]
    rows = []
    for key, occurrences in logs[0].items():
        if any(len(mapping.get(key, ())) != len(occurrences) for mapping in logs[1:]):
            continue
        for index, line in enumerate(occurrences):
            rows.append(dict(line=line, conditionId=PREFIX + key[2], evidence=dict(
                kind=KIND, targetJarSha256=live["target"]["jarSha256"], gameLogLines=[logs[1][key][index]],
                controlLine=logs[2][key][index], controlGameLine=logs[3][key][index],
                diagnosticSha256=hashlib.sha256(json.dumps(key).encode()).hexdigest())))
    return dict(record=dict(path=str(receipt), sha256=sha(receipt),
                            baselineInputs=sha(control / "strict-cache-fingerprint.json"),
                            candidateInputs=sha(root / "strict-cache-fingerprint.json"),
                            verifier=sha(Path(__file__))), matches=rows)


def verify(audit, root):
    rows = [row for row in audit.get("allowedConditions", []) if row.get("conditionId", "").startswith(PREFIX)
            or (row.get("evidence") or {}).get("kind") == KIND]
    control = audit.get("clientDependencyControl")
    if not control and not rows:
        return
    require(control and rows, "Missing independent control evidence")
    proof = derive(root, Path(control["path"]).parent)
    expected = {row["line"]: row for row in proof["matches"]}
    require(proof["record"] == control and len(rows) == len({r["line"] for r in rows})
            and all(expected.get(row["line"]) == row for row in rows), "Client control readback differs")


if __name__ == "__main__":
    print(json.dumps(derive(Path(sys.argv[1]), Path(sys.argv[2]))))
