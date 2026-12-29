"""Select release checks from the previous published source and validate both smoke receipts."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
try:
    from . import components, zip_consumer, zip_sdk
except ImportError:
    import components, zip_consumer, zip_sdk

ROUTES = "src/main/resources/routes/migrations.json"
PACKS = "src/main/resources/rules/packs.json"
PROFILES = "src/main/resources/platforms/profiles.json"
PROVIDERS = "src/main/resources/rules/com.modporter.rules.RulePackProvider"
MODERN = ("forge@1.20.1", "neoforge@1.21.1")
NEXT = ("neoforge@1.21.1", "neoforge@26.1.2")
LEGACY = ("forge@1.7.10", "forge@1.8.9")
FORGE1165 = ("forge@1.12.2", "forge@1.16.5")
FORGE1201 = ("forge@1.19.2", "forge@1.20.1")
FORGE1182 = ("forge@1.16.5", "forge@1.18.2")
FORGE1192 = ("forge@1.18.2", "forge@1.19.2")
FORGE_BACKPORT = ("forge@1.20.1", "forge@1.19.2")
NEO1211_BACKPORT = ("neoforge@1.21.1", "forge@1.20.1")
NEOFORGE_BACKPORT = ("neoforge@26.1.2", "neoforge@1.21.1")
FABRIC_TO_NEO1211 = ("fabric@1.21.1", "neoforge@1.21.1")
FABRIC262 = ("fabric@26.1.2", "fabric@26.2")
FABRIC1182 = ("fabric@1.18.2", "fabric@1.19.2")
FABRIC1192 = ("fabric@1.19.2", "fabric@1.20.1")
NEOFORGE_262_TO_2612 = ("neoforge@26.2", "neoforge@26.1.2")
FORGE1122 = ("forge@1.8.9", "forge@1.12.2")


def check(value, why):
    if not value:
        raise ValueError(why)


def git(*args):
    return subprocess.check_output(["git", *args]).decode("utf-8").strip()


def key(edge):
    return edge["from"], edge["to"]


def version_only(before, after):
    """A root version bump changes archive names, not migration semantics."""
    version = re.compile(r'^version = "[0-9]+[.][0-9]+[.][0-9]+"$', re.MULTILINE)
    return (before != after and len(version.findall(before)) == len(version.findall(after)) == 1
            and version.sub("", before) == version.sub("", after))


def note_only_changes(previous, catalog):
    """Identify unchanged components whose only edits are user-facing route notes."""
    def without_notes(spec):
        rows = [{k: v for k, v in row.items() if k != "note"} for row in spec["routes"]]
        return json.dumps(dict(spec, routes=rows), sort_keys=True)

    paths, routes = set(), set()
    if previous and catalog:
        for module, (folder, spec) in catalog.modules.items():
            old_folder, old = previous.modules.get(module, (None, None))
            if folder == old_folder and old != spec and without_notes(old) == without_notes(spec):
                paths.add(folder + "/component.json")
                routes.update(row["id"] for row in spec["routes"])
    return paths, routes


def select(base, head, reviewed=None, *, catalog=None, previous=None):
    """Unknown shared production changes invalidate all active routes."""
    for commit in (base, head):
        check(re.fullmatch(r"[0-9a-f]{40}", commit), "Require an exact commit")
    def data(rev, name, field="id"):
        source = catalog if rev == head else previous
        values = source.registry()[name] if source else json.loads(git("show", f"{rev}:{name}"))
        rows = {r[field]: r for r in values}
        check(len(rows) == len(values), f"Duplicate {field} in {name}")
        return rows
    edges = data(head, ROUTES)
    live = {name: row for name, row in edges.items() if row["status"] != "PLANNED"}
    prior = data(base, ROUTES)
    packs, old_packs = data(head, PACKS), data(base, PACKS)
    profiles, old_profiles = data(head, PROFILES, "platform"), data(base, PROFILES, "platform")
    paths = set(git("diff", "--no-renames", "--name-only", base, head, "--",
                    "backends", "src/main", "build.gradle.kts", "settings.gradle.kts",
                    "gradle", "gradle.properties", "buildSrc", "config", "engine", "shared", "scripts/components.py").splitlines())
    note_paths, note_routes = note_only_changes(previous, catalog)
    selected = {name for name, edge in live.items()
                if (edge != prior.get(name) and name not in note_routes)
                or any(packs[p] != old_packs.get(p) for p in edge["rulePacks"])
                or any(profiles[p] != old_profiles.get(p) for p in key(edge))}
    shared = paths - {ROUTES, PACKS, PROFILES} - note_paths
    for path in sorted(shared):
        if path == "build.gradle.kts" and version_only(
                git("show", f"{base}:{path}"), git("show", f"{head}:{path}")):
            continue
        if path.startswith(("backends/", "shared/")):
            bits = path.split("/")
            owners = catalog.routes_for(path) if catalog else set()
            if previous:
                owners |= previous.routes_for(path)
            packaged = any(c and path in c.assets.values() for c in (catalog, previous))
            if not packaged and ("/src/test/" in path or "/validation/" in path or
                                 (path.endswith(".md") and "/src/main/" not in path)):
                continue
            if owners:
                selected.update(owners & live.keys())
                continue
            if not catalog and bits[1] in edges:
                if bits[1] in live:
                    selected.add(bits[1])
                continue
        note = (reviewed or {}).get(path)
        if note:
            check(note.get("reason") and note.get("blob") == git("rev-parse", f"{head}:{path}"),
                  f"Stale shared-file review for {path}")
            check(set(note["routes"]) <= set(live), f"Unknown reviewed route for {path}")
            selected.update(note["routes"])
        else:
            selected.update(live)
    return [list(key(edge)) for name, edge in live.items() if name in selected]


def smoke_routes(catalog, affected, paths):
    """Keep distribution checks independent of the native Strict suite selection."""
    shared = ("scripts/zip_sdk.py", "scripts/zip_consumer.py", "scripts/prepare_",
              "scripts/legacy_forge_", "scripts/forge1122_standalone.py",
              "scripts/component_distribution.py", "scripts/standalone_release_inputs.py",
              "scripts/standalone_release_gate.py", "gradle/wrapper/")
    selected = {r for r, edge in catalog.routes.items() if list(key(edge)) in affected}
    for path in paths:
        if path.startswith(shared) or path.endswith("/prepare_sdk.py"):
            selected = set(catalog.smoke)
            break
        if path.endswith("/component.json"):
            selected.update(catalog.routes_for(path) & catalog.smoke.keys())
        if path.endswith("/validation/smoke_runner.py"):
            # Some runners also supply SDK code in the distributed ZIP.
            from component_distribution import sdk_files
            if path in sdk_files(catalog):
                selected = set(catalog.smoke)
                break
            selected.update(catalog.routes_for(path) & catalog.smoke.keys())
    ids = [r for r in catalog.routes if r in selected]
    return [list(key(catalog.routes[r])) for r in catalog.closure(ids)]


def release_scope(base_tag, head):
    check(re.fullmatch(r"v\d+\.\d+\.\d+", base_tag), "Invalid baseline tag")
    base = git("rev-parse", f"refs/tags/{base_tag}^{{commit}}")
    notes = Path("docs/releases/impact.json")
    review = json.loads(notes.read_bytes()) if notes.is_file() else {}
    reviewed = review.get("files", {}) if review.get("baseCommit") == base else {}
    catalog = components.at(git, head)
    affected = select(base, head, reviewed, catalog=catalog, previous=components.at(git, base))
    if catalog:
        paths = git("diff", "--no-renames", "--name-only", base, head).splitlines()
        smoke = smoke_routes(catalog, affected, paths)
        return {"base": base, "head": head, "affected": affected, "smoke": smoke}
    # The NeoForge smoke consumes the generated 1.21.1 source from the preceding hop.
    smoke = list(affected)
    if list(NEXT) in smoke and list(MODERN) not in smoke:
        smoke.insert(0, list(MODERN))
    return {"base": base, "head": head, "affected": affected, "smoke": smoke}


def verify_receipt(proof, scope, digest):
    check(proof["schema"] == "modporter-standalone-release-v1" and proof["verified"] is True
          and proof["candidateSha256"] == digest and proof.get("scope") == scope,
          "Wrong package or scope")
    expected = {tuple(pair) for pair in scope["smoke"]}
    actual = proof["routes"]
    check(len(actual) == len(expected) and {key(row) for row in actual} == expected,
          "Missing, duplicate or unrelated standalone receipt")
    if MODERN in expected:
        check(proof["legacyForgeSdk"] == "net.minecraftforge:forge:1.20.1-47.1.33", "Wrong SDK")
    for row in actual:
        pair = key(row)
        if pair not in {MODERN, NEXT, LEGACY, FORGE1122}:
            root = Path(__file__).resolve().parents[1]
            check(pair in components.load(root).custom_runners(root) and row["producer"] == digest,
                  "Unrecognized route or wrong component producer")
        def sha(value):
            return isinstance(value, str) and re.fullmatch("[0-9a-f]{64}", value)
        check(sha(row["reportSha256"]) and row["built"]
              and all(sha(p["sha256"]) and p["name"].endswith(".jar") for p in row["built"]),
              "Invalid build or migration proof")
        if pair in {LEGACY, FORGE1122}:
            check(row["producer"] == digest and len(row["built"]) == 1 and
                  all(sha(row[k]) for k in ("sourceSDK", "targetSDK", "sdkLock")), "Unbound SDK")
            if pair == LEGACY:
                check(row["inputs"] == hashlib.sha256(Path("scripts/legacy_forge_inputs.json").read_bytes()).hexdigest(),
                      "Changed legacy input list")
            else:
                from standalone_release_inputs import ARCHIVES, BIGTREES_ARCHIVE
                check(row["fixtureSha256"] == ARCHIVES[BIGTREES_ARCHIVE][1], "Wrong migration fixture")


def verify_zip_receipt(proof, scope, digest):
    check(proof.get("distribution") == "components.zip", "Expected an extracted component ZIP receipt")
    expected = sorted((a + "-to-" + b).replace("@", "-") for a, b in scope["smoke"]
                      if (a + "-to-" + b).replace("@", "-") in zip_sdk.JDKS)
    check(sorted(proof.get("sdkRoutes", [])) == expected, "Missing cold SDK or offline reuse check")
    verify_receipt(proof, scope, digest)


def verify_world_suite(suite, producer, endpoints, release):
    """Check public hashes and measured totals before publishing an affected Forge package."""
    def digest(value):
        return isinstance(value, str) and re.fullmatch("[a-f0-9]{64}", value)
    check(suite["schema"] == "modporter.forge-world-suite.v1" and key(suite) == endpoints
          and suite["release"] == release and suite["status"] == "strict"
          and suite["producerSha256"] == producer and digest(producer),
          "The current package is not bound to its Strict suite")
    cases = suite["cases"]
    check(cases and len({row["inventorySha256"] for row in cases}) == len(cases),
          "Empty suite or duplicate inputs")
    for row in cases:
        check(all(digest(row[k]) for k in ("inventorySha256", "windowsJar", "testedJar", "jarContents",
                                          "worldReceiptSha256", "reportSha256", "sdkLockSha256", "runtimeKey")),
              "Missing conversion or native evidence digest")
        check(row["windowsNative"] is True and row["windowsDedicated"] is True
              and row["verification"] in ("fresh", "reused")
              and row["jarContents"] == row["testedJarContents"]
              and (row["verification"] == "reused" or row["windowsJar"] == row["testedJar"]),
              "Mismatched native check")
        exempt = row["selfClearingItems"]
        check(len(set(exempt)) == len(exempt) <= row["items"]
              and row["inputs"] == (row["items"] - len(exempt)) * 6
              and 0 <= row["blocks"] <= row["registeredBlocks"]
              and row["creatures"] >= 0, "Observed coverage does not match the inventory")
    for total, field in (("blocks", "blocks"), ("registeredBlocks", "registeredBlocks"),
                         ("otherItems", "items"), ("inputs", "inputs"), ("creatures", "creatures")):
        check(suite["totals"][total] == sum(row[field] for row in cases), "Incorrect suite total")
    for mode in ("fresh", "reused"):
        check(suite["totals"][mode] == sum(row["verification"] == mode for row in cases), "Incorrect run count")


def verify_paired_suite(suite, producer, release):
    """Check the conversion, deployed payloads, client run and reopened server for each case."""
    check(suite.get("schema") == "modporter.forge-paired-suite.v1" and key(suite) == FORGE1182
          and suite["release"] == release and suite["status"] == "strict"
          and suite["routeStatus"] == "EXPERIMENTAL" and re.fullmatch("[a-f0-9]{64}", producer)
          and suite["producerSha256"] == producer, "Unbound paired-world result")
    rows = suite["cases"]
    check(len(rows) == len({row["id"] for row in rows}) == len({row["inventorySha256"] for row in rows})
          == 10, "Incomplete 1.18.2 suite")
    for row in rows:
        check(all(re.fullmatch("[a-f0-9]{64}", row[k]) for k in
                  ("inventorySha256", "sdkLockSha256", "reportSha256", "generatedTreeSha256",
                   "jarSha256", "userdevSha256", "testedJar", "testedUserdev", "catalogSha256",
                   "runtimeKey", "nativeEvidenceSha256",
                   "serverInitialSha256", "clientSha256", "serverReopenSha256", "screenshotSha256")),
              "Missing paired-world evidence")
        check(row["loaded"] is True and row["clientJoined"] is True and row["serverReopened"] is True
              and row["clientModelCheck"] is True and row["isolated"] is True
              and row["verification"] in {"fresh", "reused"}
              and (row["verification"] == "reused" or
                   (row["jarSha256"] == row["testedJar"] and row["userdevSha256"] == row["testedUserdev"]))
              and row["builtPayload"] == row["testedPayload"]
              and row["builtUserdevPayload"] == row["testedUserdevPayload"]
              and all(re.fullmatch("[a-f0-9]{64}", row[k]) for k in ("builtPayload", "builtUserdevPayload"))
              and row["blocks"] == row["reopenedBlocks"] == row["checkedBlocks"]
              and row["items"] == row["checkedItems"] and row["creatures"] == row["checkedEntities"]
              and row["inputs"] == 6 * row["items"]
              and all(row[k] >= 0 for k in ("blocks", "items", "creatures")),
              "Mismatched client or server results")
    for field in ("blocks", "items", "creatures", "inputs"):
        check(suite["totals"][field] == sum(row[field] for row in rows), "Incorrect paired-world total")
    for mode in ("fresh", "reused"):
        check(suite["totals"][mode] == sum(row["verification"] == mode for row in rows), "Incorrect run count")


def verify_forge1165_suite(suite, producer, release):
    """Validate the bounded Windows probes separately from a full gameplay or log-clean claim."""
    check(suite["schema"] == "modporter.forge1165-observations.v1" and key(suite) == FORGE1165
          and suite["release"] == release and suite["routeStatus"] == "EXPERIMENTAL"
          and suite["status"] == "observations-with-limitations"
          and suite["producerSha256"] == producer and re.fullmatch("[0-9a-f]{64}", producer),
          "Unbound Forge 1.16.5 observations")
    rows = suite["cases"]
    check(suite["environment"]["os"] == "Windows" and suite["environment"]["forge"] == "36.2.42"
          and suite["environment"]["java"] == 8, "Wrong Forge environment")
    roster = {"abyssalcraft", "betweenlands", "chocolatequestrepoured", "concrete", "davincisvessels",
              "familiarfauna", "geckolib", "lookingglass", "movingworld", "openblocks", "openmodslib", "warpdrive"}
    check(roster <= {row["id"] for row in rows} and len(rows) == len({row["id"] for row in rows})
          == len({row["inventorySha256"] for row in rows}), "Incomplete or repeated Forge 1.16.5 cases")
    for row in rows:
        expected_version = "1.12.1" if row["id"] == "concrete" else "1.12.2"
        check(row["sourceMinecraft"] == expected_version and row["limitations"]
              and row["upstreamUrl"].endswith("/tree/" + row["source"]),
              "Wrong Forge source pin or missing limitations")
        hashes = [row[k] for k in ("inventorySha256", "sdkLockSha256", "catalogSha256", "reportSha256",
                                    "generatedTreeSha256", "buildKey", "conversionKey", "runtimeKey",
                                    "jarSha256", "testedJar", "testedPayload", "builtPayload",
                                    "nativeEvidenceSha256", "serverInitialSha256", "serverReopenSha256",
                                    "clientSha256", "screenshotSha256")]
        check(all(re.fullmatch("[0-9a-f]{64}", h) for h in hashes + row["dependencyPayloads"])
              and re.fullmatch("[0-9a-f]{40}", row["source"])
              and row["verification"] in {"fresh", "reused"}
              and row["builtPayload"] == row["testedPayload"]
              and (row["verification"] == "reused" or row["jarSha256"] == row["testedJar"])
              and row["blocks"] == row["reopenedBlocks"]
              and row["registeredBlocks"] == row["blocks"] + row["selfCleared"]
              and all(row[k] >= 0 for k in ("blocks", "selfCleared", "registeredItems", "livingEntities"))
              and row["clientInputs"] == ["forward", "jump", "sneak", "inventory", "attack", "use"]
              and all(row["logLines"][level] >= 0 for level in ("WARN", "ERROR")),
              f"Invalid Forge 1.16.5 observation for {row['id']}")
    for k in ("blocks", "registeredBlocks", "selfCleared", "registeredItems", "livingEntities"):
        check(suite["totals"][k] == sum(row[k] for row in rows), f"Incorrect {k}")
    for mode in ("fresh", "reused"):
        check(suite["totals"][mode] == sum(row["verification"] == mode for row in rows), "Incorrect run count")


def verify_forge1165_publication(suite, producer, release):
    """Keep unmodified sources, explicitly prepared sources and isolated fixtures distinct."""
    verify_forge1165_suite(suite, producer, release)
    check(not suite.get("excluded") and not suite.get("unresolved"),
          "Outstanding Forge 1.16.5 build or runtime failures prevent publishing this candidate")

    def digest(value):
        return isinstance(value, str) and re.fullmatch("[0-9a-f]{64}", value)

    def probes(row):
        check(row.get("producerSha256", producer) == producer and row["testedPayload"] == row["builtPayload"] and
              row["blocks"] == row["reopenedBlocks"] and row["verification"] in ("fresh", "reused"),
              "Unverified Forge runtime binding")
        check(all(digest(row[k]) for k in ("inventorySha256", "conversionKey", "generatedTreeSha256",
              "reportSha256", "buildKey", "jarSha256", "testedJar", "testedPayload", "runtimeKey",
              "nativeEvidenceSha256", "serverInitialSha256", "serverReopenSha256", "clientSha256", "screenshotSha256")),
              "Incomplete Forge runtime evidence")
        check(row["clientInputs"] == ["forward", "jump", "sneak", "inventory", "attack", "use"],
              "Missing Forge client action")
        check(all(row["diagnostics"].get(k) == 0 for k in
                  ("recipe", "texture", "metadata", "loot", "lifecycle", "blockEntity", "fatal")),
              "An audited Forge diagnostic remains")

    ordinary = {row["id"]: row for row in suite["cases"]}
    for row in ordinary.values():
        probes(row)
    check("mystcraft-prepared" not in ordinary and "dimension-smoke" not in ordinary,
          "Prepared or synthetic input counted as unchanged")
    prepared = suite["preparedInputs"]
    check(len(prepared) == 1 and prepared[0]["id"] == "mystcraft-prepared",
          "Missing separately prepared source")
    row = prepared[0]
    probes(row)
    check(row["inputKind"] == "prepared-source" and digest(row["patchSha256"]) and
          row["dependencyPayloads"] == [ordinary["lookingglass"]["testedPayload"]] and
          all(row[k] == "passed" for k in ("buildStatus", "serverInitial", "serverReopen", "client")) and
          all(row["populatedChunks"][phase] > 0 for phase in ("serverInitial", "serverReopen")) and
          len(row["referenceCommits"]) > 0 and all(re.fullmatch("[0-9a-f]{40}", s) for s in row["referenceCommits"]),
          "Prepared world or dependency evidence is incomplete")
    check(any(r["id"] == "mystcraft" and r["source"] == row["source"] and
              r.get("producerSha256") == producer and digest(r.get("buildLogSha256")) and
              digest(r.get("inventorySha256")) and r["inventorySha256"] != row["inventorySha256"] and
              r["conversionKey"] != row["conversionKey"] for r in suite["priorFailures"]),
          "Missing original-source failure record for this producer")
    isolation = suite["dimensionIsolation"]
    probes(isolation)
    check(isolation["id"] == "dimension-smoke" and isolation["dimensions"] == [37, 38] and
          isolation["created"] and isolation["reopened"] and isolation["overworldUnchanged"] and
          len(isolation["regionSha256"]) == len(set(isolation["regionSha256"])) == 2 and
          all(digest(h) for h in isolation["regionSha256"]),
          "Incomplete world save isolation evidence")
    for name, deps in {"movingworld": ["concrete"], "davincisvessels": ["movingworld", "concrete"],
                       "openblocks": ["openmodslib"], "chocolatequestrepoured": ["geckolib"]}.items():
        check(ordinary[name]["dependencyPayloads"] == [ordinary[dep]["testedPayload"] for dep in deps],
              f"Wrong runtime prerequisites for {name}")


def verify_forge1201_publication(suite, producer, tag):
    check(suite["schema"] == "modporter.forge1201-observations.v1" and key(suite) == FORGE1201
          and suite["tag"] == tag and suite["producerSha256"] == producer, "Wrong Forge 1.20.1 candidate")
    check(isinstance(suite.get("producerRun"), int) and suite["producerRun"] > 0
          and all(re.fullmatch("[0-9a-f]{64}", suite[k]) for k in ("sdkLockSha256", "catalogSha256")),
          "Missing Forge producer or conversion inputs")
    rows = suite["cases"]
    check(len(rows) == len({r["id"] for r in rows}) >= 16, "Missing or duplicate Forge 1.20.1 cases")
    for r in rows:
        hashes = [r[k] for k in ("projectDigest", "reportSha256", "jarSha256", "testedJar",
                  "builtPayload", "testedPayload", "testedProducer", "runtimeKey", "serverInitialSha256",
                  "serverReopenSha256", "clientSha256", "screenshotSha256", "userdevPayload")]
        check(len(r["logSha256"]) == 3 and r["nativeCheck"] in ("replayed", "prior")
              and all(re.fullmatch("[0-9a-f]{64}", h) for h in
                      hashes + r["dependencyPayloads"] + r["logSha256"] + [r["manifestSha256"]])
              and re.fullmatch("[0-9a-f]{40}", r["source"]) and r["builtPayload"] == r["testedPayload"]
              and r["verification"] in ("fresh", "reused")
              and (r["verification"] == "reused" or (r["testedProducer"] == producer and r["jarSha256"] == r["testedJar"]))
              and r["blocks"] == r["reopenedBlocks"] and r["clientJoined"] is True
              and r["loadedOnClient"] is True and r["passed"] is True and not r["blockingErrors"]
              and all(type(r[k]) is int and r[k] >= 0 for k in ("blocks", "items", "entities", "blockEntities")),
              f"Unverified Forge 1.20.1 run for {r['id']}")
    check(suite["totals"]["rerunForRelease"] == sum(r["nativeCheck"] == "replayed" for r in rows),
          "Incorrect release rerun count")
    for field in ("blocks", "items", "entities", "blockEntities"):
        check(suite["totals"][field] == sum(r[field] for r in rows), f"Incorrect {field}")
    for mode in ("fresh", "reused"):
        check(suite["totals"][mode] == sum(r["verification"] == mode for r in rows), "Incorrect run count")


def verify_forge_backport_publication(suite, forward, producer, tag):
    """Bind the reverse route to the actual forward outputs and paired runtime records."""
    def digest(value):
        return isinstance(value, str) and re.fullmatch("[0-9a-f]{64}", value) and value != "0" * 64

    check(suite["schema"] == "modporter.forge1192-backport-observations.v1"
          and key(suite) == FORGE_BACKPORT and suite["routeStatus"] == "EXPERIMENTAL"
          and suite["tag"] == tag and suite["producerSha256"] == producer and digest(producer)
          and suite["policy"] == "verified-upstream-and-vanilla.v2"
          and digest(suite["sdkLockSha256"]) and digest(suite["componentsZipSha256"])
          and re.fullmatch("[0-9a-f]{40}", suite["producerCommit"])
          and type(suite["producerRun"]) is int and suite["producerRun"] > 0,
          "Wrong backport producer or release")
    if forward["tag"] == tag:
        check(all(suite[k] == forward[k] for k in ("producerRun", "producerCommit",
                                                  "componentsZipSha256", "policy")),
              "Backport and forward reports disagree")
        verify_forge1201_publication(forward, producer, tag)
    else:
        check(suite.get("previousHopTag") == forward["tag"] and forward["policy"] == suite["policy"],
              "Wrong retained forward suite")
        verify_forge1201_publication(forward, forward["producerSha256"], forward["tag"])
    parents = {r["id"]: r for r in forward["cases"]}
    expected = {("native", "constructionwand"), ("native", "hotbath"),
                ("prereq", "mysterious_mountain_lib"), ("roundtrip", "constructionwand")}
    expected.update(("chain", name) for name in ("astikor-carts", "fog-looks-good-now",
                                                "lowtechcrafting", "telepads"))
    cases = {(r["kind"], r["id"]): r for r in suite["cases"]}
    check(set(cases) == expected and len(cases) == len(suite["cases"]), "Missing or duplicate backport case")
    path = Path(__file__).resolve().parents[1] / "src/test/resources/benchmarks/forge1192-backport-strict-inputs.json"
    pins = json.loads(path.read_bytes())
    sources = {c["id"]: c.get("tree") or c.get("commit") or c["inputSha256"] for c in pins["cases"]}
    for (kind, name), row in cases.items():
        if kind == "chain":
            check(row["source"] == parents[name]["projectDigest"], "Different forward input")
        elif kind == "roundtrip":
            check(row["source"] == cases["native", name]["projectDigest"], "Different backport input")
        elif kind == "native":
            check(row["source"] == sources[name], "Changed original revision")
        else:
            check(re.fullmatch("[0-9a-f]{40}", row["source"]), "Missing library revision")
        check(row["sdkLockSha256"] == (forward if kind == "roundtrip" else suite)["sdkLockSha256"],
              "SDK does not match conversion direction")
        check(row["passed"] is True and row["clientJoined"] is True and row["loadedOnClient"] is True
              and not row["blockingErrors"] and row["blocks"] == row["reopenedBlocks"]
              and row["builtPayload"] == row["testedPayload"]
              and row["verification"] in ("fresh", "reused")
              and all(digest(row[k]) for k in ("reportSha256", "manifestSha256", "runtimeKey",
                                                "projectDigest", "jarSha256", "testedJar", "testedProducer",
                                                "userdevPayload", "testedPayload", "screenshotSha256"))
              and all(digest(h) for h in row["dependencyPayloads"]), f"Incomplete backport evidence for {name}")
    rejected = suite["refusals"]
    check(len(rejected) == len(sources) - 2
          and {r["id"] for r in rejected} == set(sources) - {"constructionwand", "hotbath"},
          "Missing refusal records")
    for r in rejected:
        check(sources[r["id"]] == r["source"] and digest(r["reportSha256"])
              and (r["status"] == "refused_out_of_scope_source_version" if r["id"] == "worldedit"
                   else r["status"] == "refused_target_lacks_semantics" and r["errors"] > 0),
              "Invalid refusal record")
    seen = set()
    for row in list(parents.values()) + list(cases.values()):
        logs = row["rawLogSha256"]
        phases = ["serverInitial", "client", "serverReopen"]
        if row["clientReopenVerified"]:
            phases.append("clientReopen")
            check(digest(row["clientReopenSha256"]), "Missing second client receipt")
        check(set(logs) == {phase + suffix for phase in phases for suffix in ("Log", "GameLog")}
              and all(digest(x) for x in logs.values()) and len(set(logs.values())) == len(logs)
              and seen.isdisjoint(logs.values()), "Incomplete or duplicated paired logs")
        seen.update(logs.values())
    for name in ("dungeons-mobs", "rsgauges", "engineers-decor", "lowtechcrafting",
                 "black-hole-storage", "rpg-gods", "backpacked"):
        row = parents[name]
        check(row["datapackReloadVerified"] is True and row["clientReopenVerified"] is True
              and digest(row["contractSha256"]), f"Missing reload or restart for {name}")


def verify_neo1211_backport_publication(suite, producer, tag, forward=None):
    """Bind NeoForge 1.21.1 -> Forge 1.20.1 release observations to producer bytes, paired logs, and explicit refusals."""
    def digest(value):
        return isinstance(value, str) and bool(re.fullmatch("[0-9a-f]{64}", value)) and value != "0" * 64

    def source_pin(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", value)) and value != "0" * len(value)

    check(suite.get("schema") == "modporter.neo1211-backport-observations.v1"
          and key(suite) == NEO1211_BACKPORT and suite.get("routeStatus") == "EXPERIMENTAL"
          and suite.get("tag") == tag and re.fullmatch(r"v\d+\.\d+\.\d+", tag)
          and suite.get("producerSha256") == producer and digest(producer)
          and suite.get("policy") in {"verified-upstream-and-vanilla.v2", "verified-upstream-and-vanilla.v4"}
          and suite.get("host") == "Windows"
          and digest(suite.get("componentsZipSha256"))
          and isinstance(suite.get("producerCommit"), str) and bool(re.fullmatch("[0-9a-f]{40}", suite["producerCommit"]))
          and type(suite.get("producerRun")) is int and suite["producerRun"] > 0,
          "Wrong NeoForge 1.21.1 -> Forge 1.20.1 backport producer, host, policy, or release")

    forward_cases = {}
    if forward is not None:
        if forward.get("tag") == tag and "producerSha256" in forward:
            check(forward["producerSha256"] == producer, "Forward and backport producerSha256 disagree")
        for frow in forward.get("cases") or []:
            if "id" in frow and "projectDigest" in frow:
                forward_cases[frow["id"]] = frow

    raw_cases = suite.get("cases") or []
    check(len(raw_cases) > 0, "Empty NeoForge 1.21.1 -> Forge 1.20.1 observation suite")
    cases = {}
    for row in raw_cases:
        kind = row.get("kind")
        name = row.get("id")
        check(kind in {"native", "chain", "roundtrip", "prereq"} and isinstance(name, str) and bool(name),
              f"Invalid case kind or id: {kind!r}/{name!r}")
        check((kind, name) not in cases, f"Duplicate NeoForge 1.21.1 backport case: {kind}/{name}")
        cases[(kind, name)] = row

    seen_logs = set()
    for (kind, name), row in cases.items():
        check(source_pin(row.get("source")), f"Missing or invalid source pin for {kind}/{name}")
        if kind == "chain" and name in forward_cases:
            check(row["source"] == forward_cases[name]["projectDigest"],
                  f"Chained backport input differs from forward projectDigest for {name}")
        elif kind == "roundtrip":
            parent = cases.get(("native", name)) or cases.get(("chain", name))
            check(parent is not None and row["source"] == parent["projectDigest"],
                  f"Round-trip case {name} is not bound to its preceding hop projectDigest")
        check(row.get("passed") is True and row.get("clientJoined") is True and row.get("loadedOnClient") is True
              and not row.get("blockingErrors")
              and row.get("blocks") == row.get("reopenedBlocks")
              and all(type(row.get(k)) is int and row[k] >= 0 for k in ("blocks", "reopenedBlocks", "items", "entities", "blockEntities"))
              and row.get("builtPayload") == row.get("testedPayload")
              and row.get("verification") in ("fresh", "reused")
              and (row["verification"] == "reused" or (row.get("testedProducer") == producer and row.get("jarSha256") == row.get("testedJar")))
              and all(digest(row.get(k)) for k in (
                  "reportSha256", "manifestSha256", "runtimeKey", "projectDigest",
                  "jarSha256", "testedJar", "testedProducer", "userdevPayload",
                  "testedPayload", "serverInitialSha256", "serverReopenSha256",
                  "clientSha256", "screenshotSha256",
              ))
              and isinstance(row.get("dependencyPayloads"), list)
              and all(digest(h) for h in row["dependencyPayloads"]),
              f"Incomplete NeoForge 1.21.1 backport evidence for {kind}/{name}")
        logs = row.get("rawLogSha256")
        check(isinstance(logs, dict), f"Missing rawLogSha256 for {kind}/{name}")
        phases = ["serverInitial", "client", "serverReopen"]
        if row.get("clientReopenVerified"):
            phases.append("clientReopen")
            check(digest(row.get("clientReopenSha256")), f"Missing second client receipt for {kind}/{name}")
        expected_log_keys = {phase + suffix for phase in phases for suffix in ("Log", "GameLog")}
        check(set(logs) == expected_log_keys and all(digest(v) for v in logs.values())
              and len(set(logs.values())) == len(logs) and seen_logs.isdisjoint(logs.values()),
              f"Incomplete or replayed paired logs for {kind}/{name}")
        seen_logs.update(logs.values())
        if row.get("datapackReloadVerified"):
            check(digest(row.get("contractSha256")), f"Missing datapack reload contractSha256 for {kind}/{name}")

    refusals = suite.get("refusals") or []
    check(len(refusals) > 0, "Expected explicit refusal records in NeoForge 1.21.1 backport suite")
    refusal_ids = set()
    valid_refusal_statuses = {
        "refused_target_lacks_semantics",
        "refused_unmapped_dependency",
        "refused_unsupported_build_dsl",
        "refused_out_of_scope_source_version",
    }
    for r in refusals:
        rid = r.get("id")
        check(isinstance(rid, str) and bool(rid) and rid not in refusal_ids, f"Invalid or duplicate refusal id: {rid!r}")
        refusal_ids.add(rid)
        check(source_pin(r.get("source")) and digest(r.get("reportSha256"))
              and r.get("status") in valid_refusal_statuses
              and type(r.get("errors")) is int and r["errors"] > 0,
              f"Invalid refusal record for {rid}")


def verify_neoforge_262_to_2612_publication(suite, producer, tag):
    """Fail-closed release gate for the NeoForge 26.2 -> 26.1.2 reverse backport route."""
    def digest(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{64}", value)) and value != "0" * 64

    def commit_sha(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{40}", value)) and value != "0" * 40

    def source_pin(value):
        return commit_sha(value) or digest(value)

    def no_machine_paths(value):
        raw = json.dumps(value, ensure_ascii=False)
        return not re.search(r"(?:[A-Za-z]:(?:\\\\|/)|/[Uu]sers/|/[Hh]ome/|/var/lib/mp-lane-)", raw)

    check(isinstance(suite, dict)
          and suite.get("schema") == "modporter.neoforge-262-to-2612-observations.v1"
          and key(suite) == NEOFORGE_262_TO_2612
          and suite.get("routeStatus") == "EXPERIMENTAL"
          and isinstance(tag, str) and bool(re.fullmatch(r"v\d+\.\d+\.\d+", tag))
          and suite.get("tag") == tag
          and digest(producer) and suite.get("producerSha256") == producer
          and suite.get("policy") in ("verified-upstream-and-vanilla.v2", "verified-upstream-and-vanilla.v4")
          and suite.get("payloadAlgorithm") == "modporter.strict_artifacts.runtime_payload.v1"
          and suite.get("host") == "Windows"
          and digest(suite.get("componentsZipSha256"))
          and digest(suite.get("sdkLockSha256"))
          and commit_sha(suite.get("producerCommit"))
          and type(suite.get("producerRun")) is int and suite["producerRun"] > 0
          and no_machine_paths(suite),
          "Wrong NeoForge 26.2 -> 26.1.2 producer, schema, policy, payloadAlgorithm, host, or release metadata")

    bp = suite.get("baselineProof")
    check(isinstance(bp, dict)
          and bp.get("schema") == "modporter.baseline-control-proof.v1"
          and bp.get("origin") == "vanilla-sdk"
          and digest(bp.get("sha256"))
          and bp.get("minecraft") == "26.1.2"
          and bp.get("loader") == "neoforge"
          and bp.get("loaderVersion") == "26.1.2.126"
          and type(bp.get("javaMajor")) is int and bp.get("javaMajor") == 25,
          "Missing or invalid NeoForge 26.1.2 baseline control proof")

    raw_cases = suite.get("cases")
    check(isinstance(raw_cases, list) and len(raw_cases) > 0,
          "Empty NeoForge 26.2 -> 26.1.2 observation suite")
    seen_ids = set()
    seen_sources = set()
    seen_reports = set()
    seen_project_digests = set()
    seen_jars = set()
    seen_payloads = set()
    seen_runtime_keys = set()
    seen_receipts = set()
    seen_logs = set()
    required_log_keys = {
        "serverBoot1Log",
        "serverBoot1GameLog",
        "serverBoot2Log",
        "serverBoot2GameLog",
        "clientLog",
        "clientGameLog",
    }
    for row in raw_cases:
        check(isinstance(row, dict), "Invalid observation case entry")
        cid = row.get("id")
        src = row.get("source")
        rep = row.get("reportSha256")
        proj = row.get("projectDigest")
        jar_h = row.get("jarSha256")
        pay_h = row.get("builtPayload")
        rk = row.get("runtimeKey")
        receipts = (
            row.get("serverBoot1Sha256"),
            row.get("serverBoot2Sha256"),
            row.get("clientSha256"),
        )
        check(isinstance(cid, str) and bool(cid) and cid not in seen_ids,
              f"Invalid or duplicate case id: {cid!r}")
        check(source_pin(src) and src not in seen_sources,
              f"Invalid or duplicate case source for {cid}")
        check(digest(rep) and rep not in seen_reports,
              f"Invalid or duplicate reportSha256 for {cid}")
        check(digest(proj) and proj not in seen_project_digests,
              f"Invalid or duplicate projectDigest for {cid}")
        check(digest(jar_h) and jar_h not in seen_jars,
              f"Invalid or duplicate jarSha256 for {cid}")
        check(digest(pay_h) and pay_h not in seen_payloads,
              f"Invalid or duplicate builtPayload for {cid}")
        check(digest(rk) and rk not in seen_runtime_keys,
              f"Invalid or duplicate runtimeKey for {cid}")
        check(all(digest(v) for v in receipts)
              and len(set(receipts)) == 3
              and seen_receipts.isdisjoint(receipts),
              f"Invalid, identical, or replayed phase receipt digests for {cid}")
        seen_ids.add(cid)
        seen_sources.add(src)
        seen_reports.add(rep)
        seen_project_digests.add(proj)
        seen_jars.add(jar_h)
        seen_payloads.add(pay_h)
        seen_runtime_keys.add(rk)
        seen_receipts.update(receipts)
        check(row.get("passed") is True
              and row.get("clientStrictVerified") is True
              and row.get("serverBoot1Passed") is True
              and row.get("serverBoot2Passed") is True
              and isinstance(row.get("blockingErrors"), list) and not row["blockingErrors"]
              and row.get("atomicZeroDiskDiff") is True
              and row.get("verification") == "fresh"
              and row.get("testedProducer") == producer
              and jar_h == row.get("testedJar")
              and pay_h == row.get("testedPayload")
              and isinstance(row.get("dependencyPayloads"), list)
              and all(digest(h) for h in row["dependencyPayloads"])
              and len(set(row["dependencyPayloads"])) == len(row["dependencyPayloads"]),
              f"Incomplete or mismatched evidence for {cid}")
        logs = row.get("rawLogSha256")
        check(isinstance(logs, dict)
              and set(logs) == required_log_keys
              and all(digest(v) for v in logs.values())
              and len(set(logs.values())) == len(logs)
              and seen_logs.isdisjoint(logs.values()),
              f"Incomplete or replayed raw logs for {cid}")
        seen_logs.update(logs.values())

    refusals = suite.get("refusals")
    check(isinstance(refusals, list) and len(refusals) > 0,
          "Expected explicit atomic refusal records for NeoForge 26.2 -> 26.1.2")
    for r in refusals:
        check(isinstance(r, dict), "Invalid refusal record")
        rid = r.get("id")
        rsrc = r.get("source")
        rrep = r.get("reportSha256")
        check(isinstance(rid, str) and bool(rid) and rid not in seen_ids,
              f"Invalid or duplicate refusal id (or overlaps passing case): {rid!r}")
        check(source_pin(rsrc) and rsrc not in seen_sources,
              f"Invalid or duplicate refusal source (or overlaps passing case) for {rid}")
        check(digest(rrep) and rrep not in seen_reports,
              f"Invalid or duplicate refusal reportSha256 (or overlaps passing case) for {rid}")
        check(type(r.get("portExit")) is int and r["portExit"] == 1
              and type(r.get("errors")) is int and r["errors"] > 0
              and r.get("atomicZeroDiskDiff") is True,
              f"Invalid refusal record for {rid}")
        seen_ids.add(rid)
        seen_sources.add(rsrc)
        seen_reports.add(rrep)


def verify_fabric_to_neoforge_1211_publication(suite, producer, tag):
    verify_fabric_observations(suite, producer, tag, FABRIC_TO_NEO1211,
                               "modporter.fabric-to-neoforge-1211-observations.v1", "21.1.230", 21)


def fabric262_plan(tag):
    # Reviewed pins live separately from producer observations and survive later releases.
    directory = Path(__file__).resolve().parents[1] / "backends/fabric-26.1.2-to-fabric-26.2/validation"
    path = directory / f"acceptance-inputs-{tag}.json"
    check(path.is_file(), f"Missing reviewed Fabric 26.2 input pins for {tag}")
    return path.read_bytes().replace(b"\r\n", b"\n")


def verify_fabric262_publication(suite, producer, tag):
    verify_fabric_observations(suite, producer, tag, FABRIC262,
                               "modporter.fabric262-observations.v1", "0.20.1", 25)
    check(suite["componentsZipSha256"] == producer, "Fabric 26.2 requires the accepted ZIP")
    raw = fabric262_plan(tag)
    plan = json.loads(raw, object_pairs_hook=zip_consumer.unique)
    check(isinstance(plan, dict) and plan.get("schema") == "modporter.fabric262-inputs.v1"
          and plan.get("tag") == tag and plan.get("route") == "fabric-26.1.2-to-fabric-26.2"
          and suite.get("sourcePlanSha256") == hashlib.sha256(raw).hexdigest(),
          "Wrong Fabric 26.2 source plan")
    check(type(plan.get("producerRun")) is int and plan["producerRun"] == suite["producerRun"]
          and plan.get("producerCommit") == suite["producerCommit"] != "0" * 40
          and plan.get("producerSha256") == producer,
          "Fabric 26.2 producer does not match the reviewed CI run, commit and ZIP")
    cases, refusals = suite["cases"], suite["refusals"]
    sources = {r["id"]: r["source"] for r in cases}
    controls = {r["id"]: r["source"] for r in refusals}
    check(sources == plan.get("cases") and controls == plan.get("refusals")
          and sources.keys().isdisjoint(controls)
          and {"servux", "zmor", "lifesteal", "cheesebridge", "betterloadingscreen"} <= sources.keys()
          and "vmp-fabric" in controls, "Missing, overlapping or unpinned Fabric 26.2 input")

    def digest(value):
        return isinstance(value, str) and bool(re.fullmatch("[a-f0-9]{64}", value)) and value != "0" * 64

    rows = cases + refusals
    for row in rows:
        check(re.fullmatch("[a-z0-9_-]+", row["id"]) and row["source"].strip("0")
              and row.get("testedProducer") == producer and row.get("sdkLockSha256") == suite["sdkLockSha256"]
              and digest(row.get("portLogSha256")), "Unbound Fabric 26.2 invocation")
    for row in refusals:
        check(type(row["portExit"]) is int and digest(row.get("beforeTreeSha256"))
              and row["beforeTreeSha256"] == row.get("afterTreeSha256"),
              "Missing paired full-tree refusal digests")
    receipt_fields = ("serverBoot1Sha256", "serverBoot2Sha256", "clientSha256",
                      "gameTestsSha256", "worldReceiptSha256", "diagnosticsSha256")
    seen_receipts = set()
    for row in cases:
        check(row["dependencyPayloads"] and row.get("gameTestsPassed") is True
              and row.get("worldContentRestored") is True and row.get("diagnosticsPassed") is True
              and all(digest(row.get(k)) for k in receipt_fields),
              "Incomplete native Fabric 26.2 evidence")
        receipts = {row[k] for k in receipt_fields}
        check(len(receipts) == len(receipt_fields) and seen_receipts.isdisjoint(receipts),
              f"Replayed Fabric 26.2 phase receipt for {row['id']}")
        seen_receipts.update(receipts)
    for group, fields in ((rows, ("source", "reportSha256", "portLogSha256")),
                          (refusals, ("beforeTreeSha256",)),
                          (cases, ("jarSha256", "runtimeKey", "projectDigest", "builtPayload"))):
        for field in fields:
            check(len({r[field] for r in group}) == len(group), f"Replayed Fabric 26.2 {field}")


def verify_fabric1182_publication(suite, producer, tag):
    verify_fabric_zip_publication(suite, producer, tag, FABRIC1182, "fabric1182", {
        "grind-enchantments": "55ab540b0e6cfa950a452331e95a47db059c137a",
        "custom-portal-api": "d8eb986528d59d58a599eb61df996d6fede0496c",
        "bee-fix": "ed83b68a50121dc96038470f622d31a4a1fb5b6e",
        "player-pressure-plates": "61260f4bead6adfa8d07b358d5428054ad17cd3a",
    }, {"konkrete", "appleskin", "natures-compass", "simplechat", "dark-matter",
        "synth-range-negative", "synth-malformed-gradle-dsl"})


def verify_fabric1192_publication(suite, producer, tag):
    verify_fabric_zip_publication(suite, producer, tag, FABRIC1192, "fabric1192", {
        "flint-tools": "44fcbac0cbd6a711db45957e6b81d12f24a7fb43",
        "cactusnerf": "c6374839b6ee8615e479bd16881f05d97c099445",
    }, {"negative-declaration", "skyblock-creator"})


def verify_fabric_zip_publication(suite, producer, tag, pair, name, pinned, controls):
    verify_fabric_observations(suite, producer, tag, pair,
                               f"modporter.{name}-observations.v1", "0.16.10", 17)
    check(suite["componentsZipSha256"] == producer, "Fabric observations require the accepted ZIP")
    sources = {row["id"]: row["source"] for row in suite["cases"]}
    check(pinned.items() <= sources.items(), f"Missing pinned inputs for {pair[0]}")
    refusals = {row["id"] for row in suite["refusals"]}
    check(controls <= refusals and refusals.isdisjoint(sources),
          "Missing or overlapping Fabric refusal controls")
    rows = suite["cases"] + suite["refusals"]
    for field in ("source", "reportSha256"):
        check(len({r[field] for r in rows}) == len(rows), "Replayed Fabric input or report")
    for field in ("jarSha256", "runtimeKey", "projectDigest", "builtPayload"):
        check(len({r[field] for r in suite["cases"]}) == len(sources), "Replayed Fabric case evidence")
    check(all(row["dependencyPayloads"] for row in suite["cases"]), "Missing Fabric runtime dependencies")


def verify_fabric_observations(suite, producer, tag, pair, schema, loader_version, java_major):
    """Check native Fabric inputs, the target platform control and each runtime stream."""
    loader, minecraft = pair[1].split("@")
    def digest(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{64}", value)) and value != "0" * 64

    def commit_sha(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{40}", value))

    def no_machine_paths(value):
        raw = json.dumps(value, ensure_ascii=False)
        return not re.search(r"(?:[A-Za-z]:\\\\|/[Uu]sers/|/[Hh]ome/|/var/lib/mp-lane-)", raw)

    check(isinstance(suite, dict)
          and suite.get("schema") == schema
          and key(suite) == pair
          and suite.get("routeStatus") == "EXPERIMENTAL"
          and isinstance(tag, str) and bool(re.fullmatch(r"v\d+\.\d+\.\d+", tag))
          and suite.get("tag") == tag
          and digest(producer) and suite.get("producerSha256") == producer
          and (suite.get("policy") == "verified-upstream-and-vanilla.v2"
               or pair == FABRIC262 and suite.get("policy") == "verified-upstream-and-vanilla.v4")
          and suite.get("host") == "Windows"
          and digest(suite.get("componentsZipSha256"))
          and digest(suite.get("sdkLockSha256"))
          and commit_sha(suite.get("producerCommit"))
          and type(suite.get("producerRun")) is int and suite["producerRun"] > 0
          and no_machine_paths(suite),
          f"Wrong producer, schema, policy, host or release metadata for {pair}")

    bp = suite.get("baselineProof")
    check(isinstance(bp, dict)
          and bp.get("schema") == "modporter.baseline-control-proof.v1"
          and bp.get("origin") == "vanilla-sdk"
          and digest(bp.get("sha256"))
          and bp.get("minecraft") == minecraft
          and bp.get("loader") == loader
          and bp.get("loaderVersion") == loader_version
          and bp.get("javaMajor") == java_major,
          f"Missing or invalid baseline control proof for {pair[1]}")

    raw_cases = suite.get("cases")
    check(isinstance(raw_cases, list) and len(raw_cases) > 0,
          f"Empty observation suite for {pair}")
    seen_ids = set()
    seen_logs = set()
    required_log_keys = {
        "serverBoot1Log",
        "serverBoot1GameLog",
        "serverBoot2Log",
        "serverBoot2GameLog",
        "clientLog",
        "clientGameLog",
    }
    for row in raw_cases:
        check(isinstance(row, dict), "Invalid observation case entry")
        cid = row.get("id")
        check(isinstance(cid, str) and bool(cid) and cid not in seen_ids,
              f"Invalid or duplicate case id: {cid!r}")
        seen_ids.add(cid)
        check((commit_sha(row.get("source")) or digest(row.get("source")))
              and row.get("passed") is True
              and row.get("clientStrictVerified") is True
              and row.get("serverBoot1Passed") is True
              and row.get("serverBoot2Passed") is True
              and isinstance(row.get("blockingErrors"), list) and not row["blockingErrors"]
              and row.get("atomicZeroDiskDiff") is True
              and row.get("verification") == "fresh"
              and row.get("testedProducer") == producer
              and row.get("jarSha256") == row.get("testedJar")
              and row.get("builtPayload") == row.get("testedPayload")
              and all(digest(row.get(k)) for k in (
                  "reportSha256", "projectDigest", "jarSha256", "testedJar",
                  "builtPayload", "testedPayload", "testedProducer", "runtimeKey",
                  "serverBoot1Sha256", "serverBoot2Sha256", "clientSha256",
              ))
              and isinstance(row.get("dependencyPayloads"), list)
              and all(digest(h) for h in row["dependencyPayloads"]),
              f"Incomplete or mismatched evidence for {cid}")
        logs = row.get("rawLogSha256")
        check(isinstance(logs, dict)
              and set(logs) == required_log_keys
              and all(digest(v) for v in logs.values())
              and len(set(logs.values())) == len(logs)
              and seen_logs.isdisjoint(logs.values()),
              f"Incomplete or replayed raw logs for {cid}")
        seen_logs.update(logs.values())

    refusals = suite.get("refusals")
    check(isinstance(refusals, list) and len(refusals) > 0,
          f"Expected explicit atomic refusal records for {pair}")
    seen_refusals = set()
    for r in refusals:
        check(isinstance(r, dict), "Invalid refusal record")
        rid = r.get("id")
        check(isinstance(rid, str) and bool(rid) and rid not in seen_refusals,
              f"Invalid or duplicate refusal id: {rid!r}")
        seen_refusals.add(rid)
        check((commit_sha(r.get("source")) or digest(r.get("source")))
              and digest(r.get("reportSha256"))
              and r.get("portExit") == 1
              and type(r.get("errors")) is int and r["errors"] > 0
              and r.get("atomicZeroDiskDiff") is True,
              f"Invalid refusal record for {rid}")


def verify_neo2612_backport_publication(suite, producer, tag):
    """Fail-closed release gate for the NeoForge 26.1.2 -> 1.21.1 backport route."""
    def digest(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{64}", value)) and value != "0" * 64

    def commit_sha(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{40}", value))

    def no_machine_paths(value):
        raw = json.dumps(value, ensure_ascii=False)
        return not re.search(r"(?:[A-Za-z]:\\\\|/[Uu]sers/|/[Hh]ome/|/var/lib/mp-lane-)", raw)

    check(isinstance(suite, dict)
          and suite.get("schema") == "modporter.neo2612-backport-observations.v1"
          and key(suite) == NEOFORGE_BACKPORT
          and suite.get("routeStatus") == "EXPERIMENTAL"
          and isinstance(tag, str) and bool(re.fullmatch(r"v\d+\.\d+\.\d+", tag))
          and suite.get("tag") == tag
          and digest(producer) and suite.get("producerSha256") == producer
          and suite.get("policy") == "verified-upstream-and-vanilla.v2"
          and suite.get("roundtripPolicy") == "verified-upstream-and-vanilla.v4"
          and digest(suite.get("componentsZipSha256"))
          and commit_sha(suite.get("producerCommit"))
          and type(suite.get("producerRun")) is int and suite["producerRun"] > 0
          and no_machine_paths(suite),
          "Wrong NeoForge 26.1.2 backport producer, schema, policy or release metadata")

    bp = suite.get("baselineProof")
    check(isinstance(bp, dict)
          and bp.get("schema") == "modporter.baseline-control-proof.v1"
          and bp.get("origin") == "vanilla-sdk"
          and digest(bp.get("sha256"))
          and bp.get("minecraft") == "1.21.1"
          and bp.get("loader") == "neoforge"
          and bp.get("loaderVersion") == "21.1.230"
          and bp.get("javaMajor") == 21,
          "Missing or invalid NeoForge 1.21.1 baseline control proof")

    raw_cases = suite.get("cases")
    check(isinstance(raw_cases, list), "Missing NeoForge backport cases")
    expected_cases = {
        ("native", "cow_tools"),
        ("chain", "player_presence_logger"),
        ("roundtrip", "cow_tools"),
    }
    cases = {(r.get("kind"), r.get("id")): r for r in raw_cases if isinstance(r, dict)}
    check(set(cases) == expected_cases and len(cases) == len(raw_cases),
          "Missing, unexpected or duplicate NeoForge 26.1.2 backport case")

    base_1211_logs = {
        "buildLog",
        "serverBoot1Log",
        "serverBoot1GameLog",
        "serverReloadLog",
        "serverReloadGameLog",
        "clientWorldLog",
        "clientWorldGameLog",
    }
    optional_gt_logs = {"gameTestLog", "gameTestGameLog"}
    required_2612_logs = {
        "serverInitialLog",
        "serverInitialGameLog",
        "serverReopenLog",
        "serverReopenGameLog",
        "gameTestLog",
        "gameTestGameLog",
        "clientLog",
        "clientGameLog",
    }

    seen_logs = set()
    for (kind, name), row in cases.items():
        if kind == "native":
            check(commit_sha(row.get("source")), f"Missing upstream commit pin for native case {name}")
        elif kind == "chain":
            check(digest(row.get("source"))
                  and commit_sha(row.get("upstreamSource"))
                  and digest(row.get("previousHopReportSha256")),
                  f"Unbound chained source provenance for {name}")
        else:
            check(row.get("source") == cases[("native", name)]["projectDigest"],
                  f"Round-trip {name} input is not bound to its native backport output")

        check(row.get("passed") is True
              and isinstance(row.get("blockingErrors"), list) and not row["blockingErrors"]
              and row.get("verification") in ("fresh", "reused")
              and all(digest(row.get(k)) for k in (
                  "reportSha256", "projectDigest", "jarSha256", "testedJar",
                  "builtPayload", "testedPayload", "testedProducer", "runtimeKey",
              ))
              and row["builtPayload"] == row["testedPayload"]
              and (row["verification"] == "reused"
                   or (row["testedProducer"] == producer and row["jarSha256"] == row["testedJar"]))
              and isinstance(row.get("dependencyPayloads"), list)
              and all(digest(h) for h in row["dependencyPayloads"]),
              f"Incomplete or mismatched NeoForge backport payload evidence for {kind}/{name}")

        logs = row.get("rawLogSha256")
        check(isinstance(logs, dict), f"Missing rawLogSha256 map for {kind}/{name}")
        if kind in ("native", "chain"):
            check(row.get("targetPlatform") == "neoforge@1.21.1"
                  and row.get("runtimeWarningPolicy") == "verified-upstream-and-vanilla.v2"
                  and row.get("serverBoot1Passed") is True
                  and row.get("serverReloadPassed") is True
                  and type(row.get("serverBoot1Port")) is int and row["serverBoot1Port"] > 0
                  and type(row.get("serverReloadPort")) is int and row["serverReloadPort"] > 0
                  and row["serverBoot1Port"] != row["serverReloadPort"]
                  and row.get("creativeBrowsePassed") is True
                  and row.get("dimensionVerifierPassed") is True
                  and all(digest(row.get(k)) for k in (
                      "strictReceiptSha256", "verifierAuditV2Sha256", "dimensionReceiptSha256",
                  )),
                  f"Incomplete NeoForge 1.21.1 Strict evidence for {kind}/{name}")
            check(set(logs) in (base_1211_logs, base_1211_logs | optional_gt_logs),
                  f"Incomplete paired 1.21.1 console/game log set for {kind}/{name}")
        else:
            check(row.get("targetPlatform") == "neoforge@26.1.2"
                  and row.get("runtimeWarningPolicy") == "verified-upstream-and-vanilla.v4"
                  and row.get("serverInitialPassed") is True
                  and row.get("serverReopenPassed") is True
                  and row.get("gameTestPassed") is True
                  and row.get("clientStrictVerified") is True
                  and all(digest(row.get(k)) for k in (
                      "serverInitialSha256", "serverReopenSha256", "gameTestSha256",
                      "clientSha256", "acceptanceSha256",
                  )),
                  f"Incomplete NeoForge 26.1.2 round-trip Strict evidence for {name}")
            check(set(logs) == required_2612_logs,
                  f"Incomplete paired 26.1.2 console/game log set for {name}")

        check(all(digest(v) for v in logs.values())
              and len(set(logs.values())) == len(logs)
              and seen_logs.isdisjoint(logs.values()),
              f"Invalid or replayed raw logs in {kind}/{name}")
        seen_logs.update(logs.values())

    refusals = suite.get("refusals")
    check(isinstance(refusals, list) and len(refusals) == len({r.get("id") for r in refusals if isinstance(r, dict)})
          and {"constructionwand", "extragolems"} <= {r.get("id") for r in refusals if isinstance(r, dict)},
          "Missing or duplicate NeoForge 26.1.2 backport refusal records")
    for refusal in refusals:
        check(isinstance(refusal, dict)
              and refusal.get("status") == "refused_target_lacks_semantics"
              and refusal.get("portExit") == 1
              and type(refusal.get("errors")) is int and refusal["errors"] > 0
              and digest(refusal.get("reportSha256"))
              and (commit_sha(refusal.get("source")) or digest(refusal.get("source"))),
              f"Invalid NeoForge backport refusal record for {refusal.get('id') if isinstance(refusal, dict) else refusal!r}")
        if refusal["id"] == "constructionwand":
            apis = set(refusal.get("refusedApis") or [])
            check(refusal["errors"] >= 3
                  and {"net.minecraft.world.item.ToolMaterial",
                       "net.neoforged.neoforge.data.event.GatherDataEvent.Client"} <= apis,
                  "Incomplete refusal API proof for constructionwand")

    reg = suite.get("routeBRegression")
    check(isinstance(reg, dict)
          and isinstance(reg.get("baselineTag"), str) and bool(re.fullmatch(r"v\d+\.\d+\.\d+", reg["baselineTag"]))
          and digest(reg.get("baselineProducerSha256")) and reg["baselineProducerSha256"] != producer
          and reg.get("byteIdenticalNonCowTools") is True
          and type(reg.get("verifiedModsCount")) is int and reg["verifiedModsCount"] >= 4
          and reg.get("elevenModStaticScanInterferenceCount") == 0,
          "Missing or failing Route B non-regression proof")




def verify_forge1192_paired_suite(suite, producer, release=None):
    """Validate the 13+1 Forge 1.18.2->1.19.2 paired Strict suite against the actual producer JAR."""
    def sha(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[a-f0-9]{64}", value))
    def no_machine_paths(value):
        raw = json.dumps(value, ensure_ascii=False)
        return not re.search(r"(?:[A-Za-z]:\\\\|/[Uu]sers/|/[Hh]ome/|modporter-1182-to-1192-w" + r"ork)", raw)
    log_sha_keys = (
        "serverInitialLogSha256", "serverInitialGameLogSha256",
        "serverReopenLogSha256", "serverReopenGameLogSha256",
        "clientLogSha256", "clientLatestLogSha256",
    )
    policy = "verified-upstream-and-vanilla.v2"
    check(suite.get("schema") == "modporter.forge-paired-suite.v1" and key(suite) == FORGE1192
          and suite.get("route") == "forge-1.18.2-to-forge-1.19.2"
          and suite.get("status") == "strict" and suite.get("routeStatus") == "EXPERIMENTAL"
          and suite.get("diagnosticPolicy") == policy
          and suite.get("gameTestsPresent") == 0
          and sha(producer) and suite.get("producerSha256") == producer
          and isinstance(suite.get("producerCommit"), str) and bool(re.fullmatch(r"[a-f0-9]{40}", suite["producerCommit"])),
          "Unbound Forge 1.18.2->1.19.2 paired-world suite")
    if release is not None:
        check(suite.get("release") == release, "Mismatched Forge 1.18.2->1.19.2 suite release")
    vc = suite.get("vanillaControl")
    check(isinstance(vc, dict) and sha(vc.get("manifestSha256"))
          and all(sha(vc.get(k)) for k in log_sha_keys)
          and len({vc[k] for k in log_sha_keys}) == 6
          and no_machine_paths(vc),
          "Missing or invalid vanillaControl baseline in Forge 1.18.2->1.19.2 suite")
    rows = suite["cases"]
    check(len(rows) == len({row["id"] for row in rows}) == len({row["inventorySha256"] for row in rows}) == 13,
          "Expected exactly 13 native-verified Forge 1.18.2->1.19.2 cases")
    role_counts = {"prescribed": 0, "prerequisite": 0, "holdout": 0}
    required_hashes = (
        "inventorySha256", "sdkLockSha256", "reportSha256", "generatedTreeSha256",
        "jarSha256", "userdevSha256", "builtPayload", "testedPayload",
        "builtUserdevPayload", "testedUserdevPayload", "testedJar", "testedUserdev",
        "testedProducerSha256", "runtimeKey", "nativeEvidenceSha256",
        "serverInitialSha256", "clientSha256", "serverReopenSha256",
        "isolationSha256", "screenshotSha256",
        *log_sha_keys,
    )
    for row in rows:
        check(all(sha(row.get(k)) for k in required_hashes), f"Missing hash in case {row.get('id')}")
        check(len({row[k] for k in log_sha_keys}) == 6,
              f"Duplicate log SHA-256 detected across the 6 raw logs in case {row.get('id')}")
        check(row.get("catalogSha256") is None or sha(row.get("catalogSha256")),
              f"Invalid catalogSha256 in case {row.get('id')}")
        role = row.get("role")
        check(role in role_counts, f"Invalid role {role!r} in case {row.get('id')}")
        role_counts[role] += 1
        pre = row.get("verifiedPreExistingDiagnostics")
        check(isinstance(pre, list) and no_machine_paths(pre),
              f"Invalid verifiedPreExistingDiagnostics in case {row.get('id')}")
        pre_sum = 0
        for entry in pre:
            check(isinstance(entry, dict)
                  and entry.get("category") in {"vanilla", "upstream", "dependency"}
                  and isinstance(entry.get("conditionId"), str) and bool(entry["conditionId"])
                  and isinstance(entry.get("rule"), str) and bool(entry["rule"])
                  and type(entry.get("count")) is int and entry["count"] > 0 and entry["count"] % 2 == 0
                  and isinstance(entry.get("evidence"), dict) and bool(entry["evidence"]),
                  f"Invalid pre-existing diagnostic entry in case {row.get('id')}")
            pre_sum += entry["count"]
        check(row["loaded"] is True and row["clientJoined"] is True and row["serverReopened"] is True
              and row["isolated"] is True and row["verification"] in {"fresh", "reused"}
              and (row["verification"] == "reused" or
                   (row["jarSha256"] == row["testedJar"]
                    and row["userdevSha256"] == row["testedUserdev"]
                    and row["testedProducerSha256"] == producer))
              and row["builtPayload"] == row["testedPayload"]
              and row["builtUserdevPayload"] == row["testedUserdevPayload"]
              and isinstance(row.get("dependencyPayloads"), list)
              and all(sha(d) for d in row["dependencyPayloads"])
              and row["blocks"] == row["reopenedBlocks"] == row["checkedBlocks"]
              and row["items"] == row["checkedItems"] and row["creatures"] == row["checkedEntities"]
              and row["inputs"] == 6 * row["items"]
              and row["screenshotDistinctPixels"] >= 4
              and row.get("diagnosticPolicy") == policy
              and row.get("strictPassed") is True
              and row.get("blockingDiagnosticCount") == 0
              and row.get("unverifiedDiagnosticCount") == 0
              and row.get("errorDiagnosticCount") == 0
              and row.get("fatalDiagnosticCount") == 0
              and row.get("severeDiagnosticCount") == 0
              and type(row.get("verifiedPreExistingDiagnosticCount")) is int
              and row["verifiedPreExistingDiagnosticCount"] == pre_sum
              and all(row[k] >= 0 for k in ("blocks", "blockEntities", "items", "creatures", "dimensions")),
              f"Mismatched client/server/diagnostic results in case {row.get('id')}")
    check(role_counts["prescribed"] == 10 and role_counts["prerequisite"] == 1 and role_counts["holdout"] == 2,
          f"Unexpected Forge 1.18.2->1.19.2 role counts: {role_counts}")

    libs = suite.get("libraryPrerequisites") or []
    check(len(libs) == 1, "Expected exactly 1 Forge 1.18.2->1.19.2 libraryPrerequisite (13+1)")
    case_by_id = {row["id"]: row for row in rows}
    for lib in libs:
        check(lib.get("id") and lib["id"] not in case_by_id and lib.get("role") == "prerequisite-library",
              f"Invalid libraryPrerequisite {lib.get('id')}")
        check(all(sha(lib.get(k)) for k in (
            "inventorySha256", "sdkLockSha256", "catalogSha256", "reportSha256",
            "generatedTreeSha256", "jarSha256", "userdevSha256",
            "builtPayload", "builtUserdevPayload", "runtimeMappedPayload",
        )), f"Missing hash in libraryPrerequisite {lib.get('id')}")
        host = case_by_id.get(lib.get("loadedInCase"))
        check(host is not None and lib["runtimeMappedPayload"] in host["dependencyPayloads"],
              f"libraryPrerequisite {lib.get('id')} payload not bound in host case {lib.get('loadedInCase')}")

    totals = suite["totals"]
    for field in ("blocks", "blockEntities", "items", "creatures", "dimensions", "inputs"):
        check(totals[field] == sum(row[field] for row in rows), f"Incorrect Forge 1.18.2->1.19.2 total: {field}")
    for mode in ("fresh", "reused"):
        check(totals[mode] == sum(row["verification"] == mode for row in rows), f"Incorrect run count: {mode}")
    check(totals.get("strictPassed") == 13 and totals.get("strictBlocked") == 0
          and totals.get("blockingDiagnostics") == 0 and totals.get("unverifiedDiagnostics") == 0
          and totals.get("verifiedPreExistingDiagnostics") == sum(row["verifiedPreExistingDiagnosticCount"] for row in rows),
          "Incorrect Forge 1.18.2->1.19.2 diagnostic totals")
    check(totals["prescribed"] == 10 and totals["prerequisites"] == 2 and totals["holdouts"] == 2
          and totals["totalMods"] == len(rows) + len(libs) == 14,
          "Incorrect Forge 1.18.2->1.19.2 mod totals (expected 13+1=14)")


def verify_forge1192_package_binding(suite_path, components_zip):
    """Bind the 13+1 suite to the exact public component ZIP."""
    zip_consumer.inspect(components_zip)
    digest = zip_consumer.digest(components_zip)
    active = {key(e) for e in zip_consumer.routes(components_zip) if e["status"] != "PLANNED"}
    check(FORGE1192 in active, "The ZIP does not expose forge@1.18.2 -> forge@1.19.2")
    suite = json.loads(Path(suite_path).read_bytes())
    verify_forge1192_paired_suite(suite, digest)
    return digest


FABRIC_PLANS = {
    ("fabric@1.20.1", "fabric@1.21.1"): "h1-acceptance-plan.json",
    ("fabric@1.21.1", "fabric@26.1.2"): "h2-acceptance-plan.json",
}


def verify_fabric_publication(report, producer, tag, affected):
    """Check the public projection of the local raw-log replay against the pinned plans."""
    def digest(value):
        return isinstance(value, str) and bool(re.fullmatch(r"[0-9a-f]{64}", value)) and value != "0" * 64

    check(report.get("schema") == "modporter.fabric-verification.v1" and report.get("tag") == tag
          and digest(producer) and report.get("producerSha256") == producer
          and report.get("policy") == "verified-upstream-and-vanilla.v2"
          and re.fullmatch(r"[0-9a-f]{40}", report.get("producerCommit", ""))
          and type(report.get("producerRun")) is int and report["producerRun"] > 0
          and digest(report.get("componentsZipSha256")), "Wrong Fabric candidate or policy")
    routes = report["routes"]
    check(affected and len(routes) == len(affected) and {key(r) for r in routes} == affected,
          "Unexpected or missing Fabric step")
    root = Path(__file__).resolve().parents[1]
    previous = {}
    for row in routes:
        pair = key(row)
        name = "-to-".join(p.replace("@", "-") for p in pair)
        path = root / "backends" / name / "validation" / FABRIC_PLANS[pair]
        raw = path.read_bytes().replace(b"\r\n", b"\n")
        plan = json.loads(raw)
        check(row["route"] == name == plan["route"] and plan["schema"] == "modporter.fabric-acceptance-plan.v2"
              and hashlib.sha256(raw).hexdigest() == row["sourcePlanSha256"] and digest(row["sdkLockSha256"]),
              f"Wrong Fabric plan or SDK for {name}")
        check(row["cases"] and [c["caseId"] for c in row["cases"]] == [c["caseId"] for c in plan["cases"]],
              "Different Fabric sample inventory")
        for case, pinned in zip(row["cases"], plan["cases"]):
            check(all(case[k] == pinned[k] for k in ("inputKind", "targetModId", "sourceInventorySha256"))
                  and case["portedInventorySha256"] == pinned["expectedPortedInventorySha256"]
                  and case["conversionReportSha256"] == pinned["expectedConversionReportSha256"]
                  and case["builtJarPayload"] == pinned["expectedBuiltJarPayload"] and digest(case["builtJarSha256"])
                  and case["strictPassed"] is True and case["verification"] in {"fresh", "reused"},
                  "Fabric source, conversion or payload differs")
            hop = case["previousHop"]
            if pinned["previousHop"]:
                expected = pinned["previousHop"]
                check(hop and hop["route"] == expected["route"]
                      and hop["producerSha256"] == producer
                      and hop["portedInventorySha256"] == case["sourceInventorySha256"] == expected["expectedPortedInventorySha256"]
                      and hop["conversionReportSha256"] == expected["expectedConversionReportSha256"]
                      and hop["builtJarSha256"] == expected["expectedBuiltJarSha256"]
                      and hop["builtJarPayload"] == expected["expectedBuiltJarPayload"], "Unbound previous Fabric hop")
                if any(x["route"] == hop["route"] for x in routes):
                    prior = previous.get((hop["route"], case["targetModId"]))
                    check(prior and all(prior[k] == hop[k] for k in (
                        "portedInventorySha256", "conversionReportSha256", "builtJarSha256", "builtJarPayload")),
                          "Fabric chain differs from the first step")
            else:
                check(hop is None and case["inputRevision"] == pinned["expectedSourceProvenance"]["commit"],
                      "Fabric native input revision differs")
            previous[(name, case["targetModId"])] = case
            lanes = case["lanes"]
            check(lanes and [l["lane"] for l in lanes] == [l["lane"] for l in pinned["requiredLanes"]]
                  and len(lanes) == case["strictPassedLanes"] == case["totalRequiredLanes"],
                  "Fabric lane mismatch")
            logs = set()
            for lane, spec in zip(lanes, pinned["requiredLanes"]):
                check(lane["kind"] == spec["kind"]
                      and lane["testedArtifactProducer"] in pinned["allowedTestedProducerSha256s"]
                      and lane["verification"] in {"fresh", "reused"}
                      and all(digest(lane[k]) for k in ("receiptSha256", "runtimeKey", "consoleLogSha256", "gameLogSha256"))
                      and all(type(lane[k]) is int and lane[k] >= 0 for k in ("allowedNoiseCount", "verifiedPreexistingCount")),
                      "Incomplete Fabric evidence")
                # The two appenders may have identical layouts within a single run.
                # A different scenario must not replay either log from that run.
                current = {lane["consoleLogSha256"], lane["gameLogSha256"]}
                check(logs.isdisjoint(current), "Fabric log reused across scenarios")
                logs.update(current)
                if spec["requireDimensionReceipt"]:
                    check(digest(lane.get("dimensionReceiptSha256"))
                          and lane.get("worldContentNamespace") == case["targetModId"]
                          and lane.get("worldContentRestored") is True, "Missing Fabric world evidence")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline")
    parser.add_argument("--scope")
    parser.add_argument("--tag")
    parser.add_argument("--components-zip", type=Path)
    parser.add_argument("--receipts", type=Path)
    parser.add_argument("--ci-run", type=int)
    parser.add_argument("--verify-forge1192-suite", type=Path)
    args = parser.parse_args()
    if args.verify_forge1192_suite:
        check(args.components_zip is not None, "--components-zip is required with --verify-forge1192-suite")
        digest = verify_forge1192_package_binding(args.verify_forge1192_suite, args.components_zip)
        print(json.dumps({"verified": True, "route": "forge-1.18.2-to-forge-1.19.2", "producerSha256": digest, "cases": 13, "libraryPrerequisites": 1}))
        return
    head = git("rev-parse", "HEAD")
    if args.baseline:
        print(json.dumps(release_scope(args.baseline, head), separators=(",", ":")))
        return
    scope = json.loads(args.scope)
    check(scope["head"] == head, "Receipt scope does not match the tag")
    check(args.components_zip is not None, "Release verification requires a component ZIP")
    digest = zip_consumer.digest(args.components_zip)
    zip_consumer.inspect(args.components_zip, args.tag.removeprefix("v"))
    active = {key(e) for e in zip_consumer.routes(args.components_zip) if e["status"] != "PLANNED"}
    check({tuple(p) for p in scope["affected"]} <= {tuple(p) for p in scope["smoke"]} <= active,
          "Missing changed route")
    if list(FORGE1122) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        suite = json.loads(Path(f"docs/strict-{args.tag[1:]}.json").read_bytes())
        verify_world_suite(suite, digest, FORGE1122, args.tag)
    if list(FORGE1165) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        suite = json.loads(Path(f"docs/verification-{args.tag[1:]}-forge1165.json").read_bytes())
        verify_forge1165_publication(suite, digest, args.tag)
    if list(FORGE1201) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        suite = json.loads(Path(f"docs/verification-{args.tag[1:]}-forge1201.json").read_bytes())
        verify_forge1201_publication(suite, digest, args.tag)
    if list(FORGE_BACKPORT) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        backport = json.loads(Path(f"docs/verification-{args.tag[1:]}-forge1192-backport.json").read_bytes())
        forward_tag = args.tag if list(FORGE1201) in scope["affected"] else backport["previousHopTag"]
        check(re.fullmatch(r"v\d+\.\d+\.\d+", forward_tag), "Invalid forward evidence tag")
        forward = json.loads(Path(f"docs/verification-{forward_tag[1:]}-forge1201.json").read_bytes())
        verify_forge_backport_publication(backport, forward, digest, args.tag)
    if list(NEO1211_BACKPORT) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        neo_backport = json.loads(Path(f"docs/verification-{args.tag[1:]}-neo1211-backport.json").read_bytes())
        verify_neo1211_backport_publication(neo_backport, digest, args.tag)
    if list(NEOFORGE_BACKPORT) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        backport = json.loads(Path(f"docs/verification-{args.tag[1:]}-neo2612-backport.json").read_bytes())
        verify_neo2612_backport_publication(backport, digest, args.tag)
    fabric262_producer = None
    for pair, suffix, verify in (
        (FABRIC262, "fabric262", verify_fabric262_publication),
        (FABRIC1182, "fabric1182", verify_fabric1182_publication),
        (FABRIC1192, "fabric1192", verify_fabric1192_publication),
    ):
        if list(pair) in scope["affected"]:
            check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
            suite = json.loads(Path(f"docs/verification-{args.tag[1:]}-{suffix}.json").read_bytes(),
                               object_pairs_hook=zip_consumer.unique)
            verify(suite, digest, args.tag)
            if pair == FABRIC262:
                fabric262_producer = (suite["producerRun"], suite["producerCommit"])
    if list(FABRIC_TO_NEO1211) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        f2n = json.loads(Path(f"docs/verification-{args.tag[1:]}-fabric-to-neoforge-1211.json").read_bytes())
        verify_fabric_to_neoforge_1211_publication(f2n, digest, args.tag)
    if list(NEOFORGE_262_TO_2612) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        nf262 = json.loads(Path(f"docs/verification-{args.tag[1:]}-neoforge-262-to-2612.json").read_bytes())
        check(nf262["componentsZipSha256"] == digest, "NeoForge receipt belongs to a different ZIP")
        verify_neoforge_262_to_2612_publication(nf262, digest, args.tag)
    if list(FORGE1182) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        suite = json.loads(Path(f"docs/strict-{args.tag[1:]}-forge1182.json").read_bytes())
        verify_paired_suite(suite, digest, args.tag)
    if list(FORGE1192) in scope["affected"]:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        suite = json.loads(Path(f"docs/strict-{args.tag[1:]}-forge1192.json").read_bytes())
        verify_forge1192_paired_suite(suite, digest, args.tag)
    fabric = {tuple(pair) for pair in scope["affected"]} & FABRIC_PLANS.keys()
    if fabric:
        check(args.tag and re.fullmatch(r"v\d+\.\d+\.\d+", args.tag), "Missing version tag")
        report = json.loads(Path(f"docs/verification-{args.tag[1:]}-fabric.json").read_bytes())
        verify_fabric_publication(report, digest, args.tag, fabric)
    if args.ci_run is not None:
        from ci_zip import accept
        check(accept(args.ci_run, digest, producer=fabric262_producer) == scope,
              "Release baseline or CI scope changed after staging")
    else:
        check(args.receipts is not None, "Missing verification receipts")
        for host in ("ubuntu", "windows"):
            proof = json.loads((args.receipts / f"{host}.json").read_bytes(), object_pairs_hook=zip_consumer.unique)
            verify_zip_receipt(proof, scope, digest)


if __name__ == "__main__":
    main()
