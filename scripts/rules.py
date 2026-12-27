"""Manage rule inventories and bidirectional review contracts outside the migration runtime."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import subprocess
import sys

import components
from components import require
from rule_contracts import Relations, check_contract_drift, project
from rule_inventory import (FML_OWNERS, KOTLIN_MAP, backend_files, declarations, fields, inventory, read_json,
                            snapshot_files)

ROOT = Path(__file__).resolve().parents[1]
ROLES = {"type-pairs", "class-names", "mapping", "index", "dsl", "api", "text", "unified-v2"}
# Both 1.18 inputs lead to 1.19.2. They retain separate SDKs and rule packs.
MINECRAFT_STEPS = (
    ("1.7.10",), ("1.8.9",), ("1.12.2",), ("1.16.5",), ("1.18.1", "1.18.2"),
    ("1.19.2",), ("1.20.1",), ("1.21.1",), ("26.1.2",),
)
STEP_BY_VERSION = {version: i for i, step in enumerate(MINECRAFT_STEPS) for version in step}
# Existing reporting call. This is a debt baseline, not permission to emit a new fallback.
LEGACY = ("backends/forge-1.20.1-to-neoforge-1.21.1/src/main/kotlin/com/modporter/core/"
          "transforms/text/TextReplacementPass.kt",
          "if (fallback == null) postHurt.second.accept() else postHurt.second.acceptFallback(fallback)")


def indexed(root, folder):
    return {spec["id"]: spec for spec in declarations(root, folder)}


def check_adjacent_versions(edge):
    source, target = edge["from"], edge["to"]
    start = STEP_BY_VERSION.get(source.partition("@")[2])
    end = STEP_BY_VERSION.get(target.partition("@")[2])
    require(start is not None and end is not None and abs(start - end) == 1,
            f"{edge['id']}: expected adjacent Minecraft versions, got {source} -> {target}")


def validate_layout(catalog, live, dev):
    require(live.keys() == catalog.routes.keys(),
            f"Missing or obsolete pipeline inventories: {sorted(live.keys() ^ catalog.routes.keys())}")
    endpoints = set()
    for edge in catalog.routes.values():
        check_adjacent_versions(edge)
        endpoints.add((edge["from"], edge["to"]))
    for key, edge in dev.items():
        fields(edge, {"id", "commit", "from", "to", "status", "packs", "roots", "entry"},
               {"typeObservations"})
        pair = edge["from"], edge["to"]
        require(key not in live and pair not in endpoints and pair[0] != pair[1],
                f"{key}: promote the existing inventory instead of duplicating an edge")
        check_adjacent_versions(edge)
        require(key == "-to-".join(x.replace("@", "-") for x in pair)
                and re.fullmatch("[0-9a-f]{40}", edge["commit"])
                and edge["status"] in {"EXPERIMENTAL", "PLANNED"}, f"Invalid development edge {key}")
        require((edge["entry"] and edge["roots"]) or
                (edge["status"] == "PLANNED" and not edge["roots"] and not edge["packs"]),
                f"{key}: missing or inconsistent entry")
        endpoints.add(pair)


def check_descriptor(spec):
    fields(spec, {"id", "packs", "tables", "directionSpecific"}, {"pendingTypeConflicts"})
    require(isinstance(spec["tables"], dict), f"Invalid tables on {spec['id']}")
    for name, role in spec["tables"].items():
        require(role in ROLES or (role == "fml-owners" and name == FML_OWNERS)
                or (name.endswith(".kt") and name in spec["directionSpecific"]
                    and re.fullmatch(KOTLIN_MAP + r"[A-Za-z_]\w*", role)),
                f"Unknown table role on {spec['id']}")
    for values in (spec["packs"], spec["directionSpecific"]):
        require(isinstance(values, list) and len(set(values)) == len(values)
                and all(isinstance(v, str) and v for v in values), f"Invalid inventory {spec['id']}")


def check_backend(root, catalog, spec, visit=None, *, include_members=False):
    check_descriptor(spec)
    key = spec["id"]
    edge = catalog.routes[key]
    folder = catalog.owners[key]
    require(spec["packs"] == edge["rulePacks"], f"Pack mismatch for {key}")
    providers = [catalog.providers[p] for p in spec["packs"]]
    files = {}
    debt = []
    counts = Counter()
    relations = Relations(include_members)

    def sources():
        for path, data in backend_files(root, folder):
            name = Path(path).name
            files.setdefault(name, []).append(path)
            if name.endswith((".tsv", ".tsv.gz", ".rules")):
                require(name in spec["tables"], f"Classify table {path}")
                role = spec["tables"][name]
                allowed = {"dsl"} if name.endswith(".rules") else {"mapping", "index", "type-pairs"}
                require(role in allowed, f"Wrong adapter for {path}")
            if name.endswith((".kt", ".java", ".ktfrag")):
                source = data.decode("utf-8-sig")
                if name == "Forge1710To189FmlImports.kt" and spec["tables"].get(FML_OWNERS) == "fml-owners":
                    for token in ('private const val oldPrefix = "cpw.mods.fml."',
                                  'private const val newPrefix = "net.minecraftforge.fml."',
                                  f'getResourceAsStream("/routes/legacy/{FML_OWNERS}")',
                                  'newPrefix + old.removePrefix(oldPrefix)'):
                        require(token in source, f"FML owner relocation drift in {path}: {token}")
                for match in re.finditer(r"\b(?:acceptFallback|RuleFallback)\s*\(", source):
                    line = source[source.rfind("\n", 0, match.start()) + 1:].splitlines()[0].strip()
                    require((path, line) == LEGACY and not debt, f"New fallback is forbidden: {path}")
                    debt.append("legacy-enchantment-post-hurt")
            yield path, data

    for item in inventory(sources(), key, spec["tables"]):
        if item["role"] == "unified-v2":
            meta = item["value"]["_ruleSet"]
            require(meta["routeId"] == key and meta["from"] == edge["from"] and meta["to"] == edge["to"]
                    and meta["packId"] in spec["packs"],
                    f"unified-v2 rule set metadata mismatch in {item['path']} for route {key}")
        counts[item["kind"]] += 1
        relations.observe(item)
        if visit:
            visit(item)
    conflicts = relations.conflicting_types()
    require(conflicts == spec.get("pendingTypeConflicts", {}),
            f"{key}: unexpected or stale type conflict declaration, found {conflicts}")
    for provider in providers:
        prefix = folder + "/src/main/"
        stem = provider.replace(".", "/")
        require(any((root / prefix / lang / (stem + "." + ext)).is_file()
                    for lang, ext in (("kotlin", "kt"), ("java", "java"))), f"Missing provider {provider}")
    for name in spec["directionSpecific"]:
        require(len(files.get(name, [])) == 1, f"Missing or ambiguous directional source {key}/{name}")
    if spec["tables"].get(FML_OWNERS) == "fml-owners":
        require("Forge1710To189FmlImports.kt" in spec["directionSpecific"],
                f"{key}: missing FML owner implementation")
    return relations, {"id": key, "status": edge["status"], "from": edge["from"], "to": edge["to"],
                       "providers": providers, "packs": {p: catalog.packs[p]["revision"] for p in spec["packs"]},
                       "files": sum(map(len, files.values())), "entries": dict(sorted(counts.items())),
                       "existingFallback": debt, "pendingTypeConflicts": conflicts, **relations.summary()}


def observation_routes(edge, specs, edges):
    """Compare a pinned sibling's explicit type pair without giving it a projection."""
    observed = set()
    routes = set()
    observations = edge.get("typeObservations", [])
    require(isinstance(observations, list), f"{edge['id']}: invalid type observations")
    for ref in observations:
        fields(ref, {"contract", "source", "entryEvidence", "pairEvidence"})
        cid = ref["contract"]
        require(cid in specs and cid not in observed, f"{edge['id']}: unknown or duplicate observation {cid}")
        observed.add(cid)
        spec = specs[cid]
        live = edges[spec["route"]]
        loader, _, version = live["from"].partition("@")
        other_loader, _, other_version = edge["from"].partition("@")
        require(spec["operation"] == "rename-type" and edge["entry"] and edge["roots"]
                and live["to"] == edge["to"] and loader == other_loader and version != other_version
                and STEP_BY_VERSION[version] == STEP_BY_VERSION[other_version],
                f"{cid}: expected a sibling SDK with the same target")
        src, dst = json.dumps(spec["from"]), json.dumps(spec["to"])
        require(all(isinstance(x, str) and x.strip() for x in ref.values())
                and src in ref["entryEvidence"] and f"{src}, {dst}" in ref["pairEvidence"],
                f"{cid}: snapshot evidence does not name the live pair")
        routes.add(spec["route"])
    return routes


def check_snapshot(root, edge, bindings, visit=None):
    route, rev = edge["id"], edge["commit"]
    require(re.fullmatch("[0-9a-f]{40}", rev), f"Expected pinned commit, got {rev}")
    raw = subprocess.check_output(["git", "-C", str(root), "show", rev + ":" + components.ROUTES])
    rows = [r for r in read_json(raw) if r["id"] == route]
    require(len(rows) == 1 and all(rows[0][k] == edge[k] for k in ("from", "to", "status"))
            and rows[0]["rulePacks"] == edge["packs"], f"Snapshot drift: {route}")
    if not edge["roots"]:
        require(not bindings and not edge.get("typeObservations"), f"{route}: no reverse provider")
        return 0
    sources = dict(snapshot_files(root, rev, edge["roots"]))
    entries = [data for p, data in sources.items() if Path(p).name == edge["entry"]]
    require(len(entries) == 1, f"Missing or ambiguous entry for {route}")
    for ref in edge.get("typeObservations", []):
        hits = [data for path, data in sources.items() if Path(path).name == ref["source"]]
        require(entries[0].count(ref["entryEvidence"].encode()) == 1 and len(hits) == 1
                and hits[0].count(ref["pairEvidence"].encode()) == 1,
                f"{route}: unverified snapshot observation {ref['contract']}")
    for binding in bindings:
        hits = [data for path, data in sources.items() if Path(path).name == binding["source"]]
        require(binding["route"] == route and len(hits) == 1 and binding["evidence"]
                and all(hits[0].count(s.encode()) == 1 for s in binding["evidence"]),
                f"Unverified reverse reference {binding['source']}")
    for item in inventory(sources.items(), route, {}, rev):
        if visit:
            visit(item)
    return len(sources)


def check_contract_owners(specs, live, edges):
    ids = set()
    owners = set()
    for spec in specs:
        require(spec["id"] not in ids, f"Duplicate contract ID {spec['id']}")
        ids.add(spec["id"])
        require(spec["route"] in live, f"Unregistered forward route {spec['id']}")
        directions = project(spec, edges)
        require({spec["table"], *spec.get("additionalTables", [])} <= live[spec["route"]]["tables"].keys(),
                f"{spec['id']}: unregistered contract table")
        rev = spec.get("reverse", {})
        if "table" in rev:
            require(rev["route"] in live and rev["table"] in live[rev["route"]]["tables"],
                    f"{spec['id']}: unknown live reverse table")
        for row in directions:
            matches = row["match"] if isinstance(row["match"], list) else [row["match"]]
            for match in matches:
                signature = (row["from"], row["to"], row.get("owner"), match, tuple(row.get("parameters", [])))
                require(signature not in owners, f"Competing contract for {signature}")
                owners.add(signature)


def review(root, *, snapshots=False, route=None, emit=None, action="check"):
    catalog = components.load(root)
    live, dev = indexed(root, "pipelines"), indexed(root, "development")
    validate_layout(catalog, live, dev)
    intake = indexed(root, "intake")
    for key, pending in intake.items():
        require(key not in live and key not in dev, f"Remove the superseded intake record for {key}")
        check_descriptor(pending)
    edges = {**catalog.routes, **dev}
    require(not route or route in edges, f"Unknown route {route}")
    specs = list(declarations(root, "contracts"))
    check_contract_owners(specs, live, edges)
    by_id = {s["id"]: s for s in specs}
    siblings = {key: observation_routes(edge, by_id, edges) for key, edge in dev.items()}
    reverse_refs = {}
    for contract in specs:
        rev = contract.get("reverse")
        if rev and route in (None, contract["route"], rev["route"]):
            reverse_refs.setdefault(rev["route"], []).append(contract)
    results = []
    relations_by_route = {}
    for key, spec in live.items():
        binding = [c for c in specs if c["route"] == key]
        if (route and route != key and key not in reverse_refs and key not in siblings.get(route, ())
                and not any(c.get("reverse", {}).get("route") == route for c in binding)):
            continue
        selected = not route or route == key
        relations, summary = check_backend(root, catalog, spec, emit if selected and action == "index" else None,
                                           include_members=action == "candidates" and selected)
        if selected:
            relations_by_route[key] = relations
        require(binding or spec["directionSpecific"], f"{key}: no reviewed contract or directional decision")
        if key in reverse_refs:
            sources = list(backend_files(root, catalog.owners[key]))
            for contract in reverse_refs[key]:
                rev = contract["reverse"]
                hits = [data for path, data in sources if Path(path).name == rev["source"]]
                require(len(hits) == 1 and all(s.encode() in hits[0] for s in rev["evidence"]),
                        f"Unverified live reverse reference {rev['source']} for {contract['id']}")
                if "table" in rev:
                    relations.bind({**contract, "route": key, "table": rev["table"],
                                    "from": contract["to"], "to": contract["from"]})
        if action == "candidates" and selected:
            for candidate in relations.candidates():
                emit(candidate)
        for contract in binding:
            origin = relations.bind(contract)
            if action == "contracts" and (selected or contract.get("reverse", {}).get("route") == route):
                for row in project(contract, edges):
                    if selected or row["from"] == edges[route]["from"]:
                        emit({**row, "sources": origin, "reverseReference": contract.get("reverse")})
        summary["contracts"] = [c["id"] for c in binding]
        if selected:
            results.append(summary)
    for key, edge in dev.items():
        selected = not route or route == key
        if not selected and not (snapshots and (key in reverse_refs or route in siblings[key])):
            continue
        refs = [c["reverse"] for c in reverse_refs.get(key, ())]
        row = {"id": key, "development": True, "status": edge["status"], "commit": edge["commit"]}
        if snapshots:
            row["files"] = check_snapshot(root, edge, refs, emit if selected and action == "index" else None)
        if not selected:
            continue
        if not snapshots and action == "index" and route:
            raise ValueError("Development source indexing requires --snapshots")
        if action == "candidates" and route:
            raise ValueError("Type candidate extraction requires a registered backend")
        results.append(row)
    if action in {"check", "drift"} and relations_by_route:
        checked_drift, drift_findings = check_contract_drift(specs, relations_by_route, edges)
        if action == "drift" and emit:
            for row in checked_drift:
                emit(row)
            for row in drift_findings:
                emit(row)
        require(not drift_findings,
                "Contract-to-rule-table drift detected: " + "; ".join(
                    f"[{f['code']}] {f['route']}: {f['reason']}" for f in drift_findings))
    if action == "list" and not route:
        results.extend({"id": key, "intakeOnly": True, "packs": spec["packs"]} for key, spec in intake.items())
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "list", "index", "contracts", "candidates", "intake", "drift"))
    parser.add_argument("--route", help="Exact route id")
    parser.add_argument("--find", help="Case-insensitive substring in the emitted record")
    parser.add_argument("--snapshots", action="store_true", help="Also inspect pinned local Git objects")
    parser.add_argument("--checkout", type=Path, help="Read a pending component without activating it")
    args = parser.parse_args()

    def emit(row):
        line = json.dumps(row, sort_keys=True, ensure_ascii=False, separators=(",", ":"))
        if not args.find or args.find.casefold() in line.casefold():
            print(line)

    if args.action == "intake":
        require(args.checkout and args.route, "Supply --checkout and --route for intake")
        root = args.checkout.resolve()
        catalog = components.load(root)
        spec = indexed(ROOT, "intake")[args.route]
        check_adjacent_versions(catalog.routes[args.route])
        _, summary = check_backend(root, catalog, spec)
        emit({**summary, "intakeOnly": True})
        return
    require(not args.checkout, "--checkout only applies to intake")
    require(not args.find or args.action != "check", "Checks cannot be filtered by text")
    result = review(ROOT, route=args.route, snapshots=args.snapshots, emit=emit, action=args.action)
    if args.action == "list":
        for row in result:
            emit(row)
    if args.action == "check":
        print(json.dumps({"registered": sum("providers" in x for x in result),
                          "development": sum("development" in x for x in result),
                          "contracts": sum(len(x.get("contracts", [])) for x in result),
                          "pendingTypeConflicts": sum(len(x.get("pendingTypeConflicts", {})) for x in result),
                          "snapshotSourcesChecked": args.snapshots,
                          "existingFallback": [v for x in result for v in x.get("existingFallback", [])]}))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, TypeError, OSError, subprocess.CalledProcessError) as exc:
        sys.exit(f"Rule inventory check failed: {exc}")
