"""Compare a legacy client with a dependency-only run and independently pinned source logs."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import re


TIME = re.compile(r"^\[\d{2}:\d{2}:\d{2}\]\s+")
ERROR = re.compile(r"/(?:ERROR|FATAL|SEVERE)\]")
SERVER = re.compile(r"^\[Server thread/ERROR\] \[([^\]]+)\]: (.+)$")
MODEL = "[Client thread/ERROR]: Exception loading model for variant "


def require(ok, why):
    if not ok:
        raise ValueError(why)


def sha(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def normalized(line, root):
    line = TIME.sub("", line).replace(str(root.resolve()), "<runtime>")
    if line.startswith(MODEL) and " for blockstates [" in line:
        prefix, raw = line.split(" for blockstates ", 1)
        states = json.loads(raw)
        require(isinstance(states, list) and all(isinstance(s, str) for s in states), "Invalid model states")
        line = prefix + " for blockstates " + json.dumps(sorted(states))
    return line


def records(log, root):
    data = log.read_text(encoding="utf-8-sig", errors="strict")
    require(not re.search(r"Exception in thread|/(FATAL|SEVERE)\]|MODPORTER189_CLIENT_FAIL", data),
            "Runtime failure cannot be inherited")
    return Counter(normalized(line, root) for line in data.splitlines() if ERROR.search(line))


def compare(actual, baseline, source, fresh, reopened, failures, server_base=None):
    # Keep occurrence multiplicity. Source diagnostics are matched only if observed with
    # identical level, logger and message in BOTH target dedicated-server phases as well.
    shared = source & fresh & reopened
    inherited = Counter()
    for line, count in shared.items():
        matched = SERVER.fullmatch(line)
        if matched:
            inherited["[Client thread/ERROR]: " + matched.group(2)] += count
    extra = actual - baseline
    unexpected = extra - inherited
    require(not unexpected, "Unverified client errors: " + str(list(unexpected)[:3])[:700])
    server_base = server_base or Counter()
    require(not (fresh - server_base - shared) and not (reopened - server_base - shared),
            "Unverified dedicated-server errors")
    require(all(line.startswith(MODEL) for line in failures) and not (Counter(failures) - (baseline & actual)),
            "Non-model failure or unmatched model error")
    return {"reproducedInDependency": sum((actual & baseline).values()),
            "reproducedInSource": sum(extra.values()), "sourceMessages": dict(shared)}


def verify(runtime, candidate, control, original, servers, expected, failures):
    """All expected checksums come from the runner, never from the log under test."""
    def pin(file, key):
        require(sha(file) == expected[key], "Wrong control digest: " + key)

    original_log = original / "server.log"
    pin(original_log, "originalLog")
    result = json.loads((original / "result.json").read_bytes())
    require(result["exit"] == 0 and result["started"] and result["saved"] and
            result["console"] == expected["originalLog"] and result["sources"] == expected["originalJars"],
            "Incomplete source trial")
    require({p.name: sha(p) for p in (original / "mods").rglob("*.jar")} == expected["originalJars"],
            "Wrong original mod inventory")
    target = sha(candidate)
    reference = expected["dependency"]
    control_log = control / "logs/latest.log"
    pin(control_log, "dependencyLog")
    client = json.loads((control.parent / "result.json").read_bytes())[control.name]
    require(all(client[key] is True for key in ("processPassed", "loaded", "nativeInventory", "worldReady", "saved"))
            and client["artifactSha256"] == reference and
            sorted(sha(f) for f in (control / "mods").rglob("*.jar")) == sorted([reference, expected["controlProbe"]]),
            "Incomplete dependency-only client control")
    require(target != reference and reference in {sha(f) for f in (runtime / "mods").rglob("*.jar")},
            "Different dependency in candidate")
    require(all(target in {sha(f) for f in (side / "mods").rglob("*.jar")} for side in [runtime, servers]),
            "Different server/client product")
    require(reference in {sha(f) for f in (servers / "mods").rglob("*.jar")}, "Different server dependency")
    baseline = records(control_log, control)
    client_log = runtime / "logs/latest.log"
    actual = records(client_log, runtime)
    phases = [servers / ("windows-" + phase + ".log") for phase in ("fresh", "reopen")]
    for file in phases:
        pin(file, file.name)
        data = file.read_text(encoding="utf8")
        require("Done (" in data and "Saving chunks for level" in data and "Stopping server" in data,
                "Unfinished dedicated server")
    # FML's dedicated log contains a logger field omitted in the ordinary client log.
    server_base = Counter()
    signature = "[main/ERROR]: FML appears to be missing any signature data. This is not a good thing"
    if baseline[signature] == 1:
        server_base[signature.replace("]:", "] [FML]:")] = 1
    audit = compare(actual, baseline, records(original_log, original),
                    *(records(f, servers) for f in phases), [normalized(line, runtime) for line in failures], server_base)
    return dict(audit, controls=expected, client=sha(client_log), candidate=target)
