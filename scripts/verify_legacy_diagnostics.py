"""Compare a legacy client with a dependency-only run and independently pinned source logs."""
from collections import Counter
import hashlib
import os
import zipfile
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


def environment(runtime, target):
    request = json.loads((runtime / "request.json").read_bytes())
    args = request["arguments"]
    require(args.count("-cp") == args.count("--assetsDir") == args.count("--gameDir") == 1 and
            Path(args[args.index("--gameDir") + 1]).resolve() == runtime.resolve() and
            "-Dmodporter.probe.sha256=" + target in args, "Invalid client launch binding")
    classpath = args[args.index("-cp") + 1].split(os.pathsep)
    assets = Path(args[args.index("--assetsDir") + 1])
    asset_id = args[args.index("--assetIndex") + 1]
    require(asset_id == "1.8", "Wrong game asset index")
    mods = [sha(path) for path in (runtime / "mods").rglob("*.jar")]
    require(mods.count(target) == 1, "Wrong target inventory")
    mods.remove(target)
    probe, = [value.partition("=")[2] for value in args if value.startswith("-Dmodporter.probe.target=")]
    normalized_args = [arg.replace(str(runtime.resolve()), "<runtime>") for arg in args
                       if not arg.startswith(("-Dmodporter.probe.target=", "-Dmodporter.probe.sha256="))]
    index = assets / "indexes" / (asset_id + ".json")
    return probe, {"java": sha(Path(request["java"])), "classpath": [sha(Path(p)) for p in classpath],
                   "assets": sha(index), "mods": sorted(mods),
                   "launch": hashlib.sha256(json.dumps(normalized_args).encode()).hexdigest()}


def world_errors(runtime, target, digest, zero):
    messages = []
    loaded = []
    for file in (runtime / "windows-client.log", runtime / "logs/latest.log"):
        data = file.read_text(encoding="utf-8-sig", errors="strict")
        require("MODPORTER189_CLIENT_TARGET_OK " + target + " " + digest in data, "Wrong loaded target")
        begin = "[ModPorterContent] BEGIN " + target.lower() + " "
        require(data.count(begin) == 1 and "MODPORTER189_INTEGRATED_SERVER_STOPPED " + target.lower() in data,
                "Missing world control or clean shutdown")
        inventory = json.loads(data.split(begin)[1].splitlines()[0])
        require(set(inventory) == {"BLOCK", "ITEM", "MOB"} and all(isinstance(v, list) for v in inventory.values())
                and (not any(inventory.values())) == zero, "Control must be a separate empty mod")
        count = sum(len(v) for v in inventory.values())
        require(re.search(r"\[ModPorterContent\] PASS " + re.escape(target.lower()) + " " + str(count) + "$", data, re.M),
                "Missing completed native inventory")
        joins = re.findall(r"Client attempting to join with (\d+) mods : (.+)", data)
        require(len(joins) == 1, "Missing loaded dependency list")
        mods = joins[0][1].strip().split(",")
        require(len(set(mods)) == len(mods) == int(joins[0][0]), "Ambiguous loaded dependency list")
        retained = sorted(m for m in mods if not m.startswith(target + "@"))
        require(len(retained) == len(mods) - 1, "Missing actual loaded target")
        loaded.append(retained)
        before = data.split("[ModPorterDimensions] BEGIN ", 1)[0]
        events = Counter(normalized(line, runtime) for line in before.splitlines() if ERROR.search(line))
        require(events == records(file, runtime), "Later errors cannot be attributed to a pre-world control")
        messages.append(events)
    require(messages[0] == messages[1] and loaded[0] == loaded[1], "Console and game log disagree")
    return messages[0], loaded[0]


def eligible(line, domains):
    if line == "[main/ERROR]: FML appears to be missing any signature data. This is not a good thing":
        return True
    if not line.startswith("[Client thread/ERROR]: "):
        return False
    message = line.split("]: ", 1)[1].strip()
    if re.fullmatch(r"[=+-]{15,}|textures/[a-zA-Z0-9_./-]+\.png", message):
        return True
    if message == "The following texture errors were found.":
        return True
    for pattern in (
            r"Exception loading model for variant ([\w.|-]+):[^ ]+ for (?:blockstates \[.+\]|item .+)",
            r"Model definition for location ([\w.|-]+):[^ ]+ not found",
            r"Suppressed additional \d+ model loading errors for domain ([\w.|-]+)",
            r"DOMAIN ([\w.|-]+)",
            r"domain ([\w.|-]+) (?:has \d+ locations:|is missing \d+ textures?)",
            r"mod ([\w.|-]+) resources at <runtime>[/\\]mods[/\\][^/\\]+\.jar",
            r"The missing resources for domain ([\w.|-]+) are:",
            r"No other errors exist for domain ([\w.|-]+)"):
        match = re.fullmatch(pattern, message)
        if match and match[1].lower() in domains:
            return True
    return False


def verify_localizations(product, source, empty, foreign):
    # A language extension may ship human-readable pages for a dependency. It can only
    # be held constant across trials by mirroring the exact upstream pages in the empty
    # control. No JSON, models, block states, textures or other foreign assets qualify.
    pages = {path for path in empty.namelist() if path.startswith(("assets/", "data/")) and not path.endswith("/")}
    require(pages == set(foreign) and len(pages) == len(foreign), "Unequal control resources")
    inventory = {}
    for path in foreign:
        require(re.fullmatch(r"assets/[\w.-]+/localizations/[a-z]{2}_[A-Z]{2}/[\w.+ -]+\.txt", path),
                "Candidate supplies dependency resources: " + path)
        data = product.read(path)
        require(b"\0" not in data and data == empty.read(path)
                and data.replace(b"\r\n", b"\n") == source.read(path).replace(b"\r\n", b"\n"),
                "Changed localization page: " + path)
        data.decode("utf-8")
        inventory[path] = hashlib.sha256(data).hexdigest()
    return inventory


def verify_world_control(runtime, candidate, control, expected):
    target = sha(candidate)
    zero = expected["controlTarget"]
    mod, actual = environment(runtime, target)
    other, baseline = environment(control, zero)
    require(mod != other and target != zero and actual == baseline, "Different control environment or target")
    require(expected["controlProbe"] in actual["mods"] and expected["dependency"] in actual["mods"],
            "Unverified world probe or dependency")
    require(sha(control / "windows-client.log") == expected["controlConsole"], "Changed control console")
    results, dependencies = world_errors(runtime, mod, target, False)
    inherited, compare_deps = world_errors(control, other, zero, True)
    require(dependencies == compare_deps, "Different loaded mod identifiers or versions")
    domains = {item.partition("@")[0].lower() for item in dependencies}
    resources = domains | {name.replace("|", "") for name in domains}
    for line in inherited:
        require(eligible(line, resources), "Unrecognized dependency control diagnostic: " + line[:150])
        require(results[line] == inherited[line], "Inexact dependency diagnostic count")
    matched = {}
    with zipfile.ZipFile(candidate) as archive:
        foreign = [path for path in archive.namelist() if not path.endswith("/") and
                   path.partition("/")[0] in {"assets", "data"} and path.split("/")[1].lower() in resources]
        if foreign:
            reference = Path(expected.get("referenceProduct", ""))
            require(reference.is_file() and sha(reference) == expected["originalJars"].get(reference.name),
                    "Unbound original localization resources")
            fixture, = [p for p in (control / "mods").rglob("*.jar") if sha(p) == zero]
            with zipfile.ZipFile(reference) as source, zipfile.ZipFile(fixture) as empty:
                matched = verify_localizations(archive, source, empty, foreign)
    return dict(environment=actual, loaded=dependencies, zeroItemTarget=zero, matchedLocalizations=matched,
                clientConsole=sha(runtime / "windows-client.log"))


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
            and client["artifactSha256"] == expected.get("controlTarget", reference), "Incomplete client control")
    if "controlTarget" in expected:
        world = verify_world_control(runtime, candidate, control, expected)
    else:
        require(sorted(sha(f) for f in (control / "mods").rglob("*.jar")) == sorted([reference, expected["controlProbe"]]),
                "Wrong dependency-only client inventory")
        world = None
    require(target != reference and reference in {sha(f) for f in (runtime / "mods").rglob("*.jar")},
            "Different dependency in candidate")
    require(all(target in {sha(f) for f in (side / "mods").rglob("*.jar")} for side in [runtime, servers]),
            "Different server/client product")
    require(reference in {sha(f) for f in (servers / "mods").rglob("*.jar")}, "Different server dependency")
    baseline = records(control_log, control)
    client_log = runtime / "logs/latest.log"
    actual = records(client_log, runtime)
    from strict_runtime_diagnostics import forge_findings
    phases = [servers / ("windows-" + phase + ".log") for phase in ("fresh", "reopen")]
    for file in phases:
        pin(file, file.name)
        data = file.read_text(encoding="utf8")
        findings = list(forge_findings(data, file.name))
        require(not findings, " | ".join(findings[:5]))
        require("Done (" in data and "Saving chunks for level" in data and "Stopping server" in data,
                "Unfinished dedicated server")
    # FML's dedicated log contains a logger field omitted in the ordinary client log.
    server_base = Counter()
    signature = "[main/ERROR]: FML appears to be missing any signature data. This is not a good thing"
    if baseline[signature] == 1:
        server_base[signature.replace("]:", "] [FML]:")] = 1
    audit = compare(actual, baseline, records(original_log, original),
                    *(records(f, servers) for f in phases), [normalized(line, runtime) for line in failures], server_base)
    return dict(audit, controls=expected, client=sha(client_log), candidate=target, worldControl=world)
