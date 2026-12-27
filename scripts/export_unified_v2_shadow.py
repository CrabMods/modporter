"""Deterministically export read-only modporter.unified-rules.v2 shadow rule sets from registered tables."""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import sys

import components
from components import require
import rule_contracts as contracts
import rule_inventory as inventory
import rules

ROOT = Path(__file__).resolve().parents[1]
CONTRACT_GUARD_TO_UNIFIED = {wire: enum_name for enum_name, wire in inventory.UNIFIED_GUARDS.items()}
DECLARATIVE_ROLES = {"dsl", "type-pairs", "class-names", "api"}
NON_SLUG_RE = re.compile(r"[^a-z0-9]+")


def _slug(text):
    return NON_SLUG_RE.sub("-", text.lower()).strip("-") or "rule"


def _canonical_json_bytes(obj):
    return (json.dumps(obj, indent=2, sort_keys=True, ensure_ascii=False) + "\n").encode("utf-8")


def _namespace_for_profile(profile):
    return profile.get("mappingMode") or "default"


def _contract_index_for_route(specs, edges, route_id):
    """Map (kind, sorted_sources_tuple, target_key) -> (contract_spec, projection)."""
    by_type = {}
    by_call = {}
    for spec in specs:
        fwd, rev = contracts.project(spec, edges)
        if spec["route"] == route_id:
            proj = fwd
        elif spec.get("reverse", {}).get("route") == route_id:
            proj = rev
        else:
            continue
        op = proj["operation"]
        if op in {"rename-type", "merge-types"}:
            srcs = tuple(sorted(proj["match"] if isinstance(proj["match"], list) else [proj["match"]]))
            by_type[(srcs, proj["result"])] = (spec, proj)
        elif op in {"append-literal", "remove-proven-literal"}:
            key = (proj["owner"], proj["match"], tuple(proj["parameters"]), proj["result"])
            by_call[key] = (spec, proj)
    return by_type, by_call


def _apply_contract_guards_and_refusals(guards, policies, proj):
    for wire in proj["requires"]:
        enum_name = CONTRACT_GUARD_TO_UNIFIED.get(wire)
        if enum_name and enum_name not in guards:
            guards.append(enum_name)
    for rej in proj["reject"]:
        needed = contracts.CONTRACT_REJECT_TO_UNIFIED.get(rej, set())
        if needed and not (policies.keys() & needed):
            code = sorted(needed)[0]
            policies[code] = f"Refuse on contract rejection condition '{rej}'"


def export_route(root, catalog, live_specs, dev_specs, all_contracts, route_id, *, verify_drift=True):
    """Extract a deterministic unified-v2 shadow rule set for one registered route."""
    require(route_id in live_specs, f"Unknown registered route: {route_id}")
    spec = live_specs[route_id]
    edge = catalog.routes[route_id]
    edges = {**catalog.routes, **dev_specs}
    src_ns = _namespace_for_profile(catalog.profiles[edge["from"]])
    dst_ns = _namespace_for_profile(catalog.profiles[edge["to"]])

    relations, summary = rules.check_backend(root, catalog, spec)
    folder = catalog.owners[route_id]
    pending = summary["pendingTypeConflicts"]
    contract_types, contract_calls = _contract_index_for_route(all_contracts, edges, route_id)
    reviewed_pairs = {(src, dst) for sources, dst in contract_types for src in sources}

    # Collect raw declarative type pairs & append-literal calls from untouched backend tables.
    type_by_source = {}
    append_calls = {}
    source_tables = set()

    for item in inventory.inventory(inventory.backend_files(root, folder), route_id, spec["tables"]):
        role = item["role"]
        source_map = role.startswith(inventory.KOTLIN_MAP) or role == "fml-owners"
        if role not in DECLARATIVE_ROLES and not source_map:
            continue
        pair = contracts.type_pair(role, item["kind"], item["value"])
        if pair:
            # Preserve diagnosed conflicts in the report, never export either answer.
            # Source maps may also contain aliases and intermediate pass outputs.
            if pair[0] in pending or (source_map and pair not in reviewed_pairs):
                continue
            src_owner, dst_owner = pair
            src_owner, dst_owner = src_owner.strip(), dst_owner.strip()
            if not src_owner or not dst_owner:
                continue
            source_tables.add(Path(item["path"]).name)
            ev = {
                "kind": "table-row",
                "location": f"{item['path']}#{item['location']}",
                "sha256": item["sha256"],
            }
            existing = type_by_source.get(src_owner)
            if existing is None:
                type_by_source[src_owner] = {
                    "target": dst_owner,
                    "namespace": ("mojang-mapped" if role == inventory.KOTLIN_MAP + "pass2FqnMap"
                                  or Path(item["path"]).name == "official-1165-to-1182-classes.tsv" else src_ns),
                    "constrained": item["kind"] == "constraints",
                    "evidence": [ev],
                }
            else:
                require(existing["target"] == dst_owner,
                        f"{route_id}: conflicting targets for {src_owner}: {existing['target']} vs {dst_owner}")
                existing["constrained"] = existing["constrained"] or (item["kind"] == "constraints")
                if ev not in existing["evidence"]:
                    existing["evidence"].append(ev)
        elif role == "api" and item["kind"] == "method":
            row = item["value"]
            appended = row.get("appendArguments")
            if (isinstance(appended, list) and len(appended) == 1
                    and row.keys() <= {"owner", "name", "parameters", "targetName", "appendArguments",
                                       "targetSource", "targetSourceSha256"}):
                try:
                    lit_val = json.loads(appended[0])
                except json.JSONDecodeError:
                    continue
                if isinstance(lit_val, str):
                    sig = (row["owner"], row["name"], tuple(row["parameters"]))
                    require(sig not in append_calls, f"{route_id}: duplicate append-literal signature {sig}")
                    source_tables.add(Path(item["path"]).name)
                    append_calls[sig] = {
                        "targetName": row["targetName"],
                        "literal": {"type": "java.lang.String", "value": lit_val},
                        "evidence": [{
                            "kind": "table-row",
                            "location": f"{item['path']}#{item['location']}",
                            "sha256": item["sha256"],
                        }],
                    }

    if not type_by_source and not append_calls:
        return None

    by_target = defaultdict(list)
    for src_owner, info in sorted(type_by_source.items()):
        by_target[info["target"]].append((src_owner, info))

    exported_rules = []
    used_ids = set()

    def unique_rule_id(prefix, raw_name):
        base = f"{route_id}.{prefix}.{_slug(raw_name)}"
        candidate = base
        counter = 2
        while candidate in used_ids:
            candidate = f"{base}-{counter}"
            counter += 1
        used_ids.add(candidate)
        return candidate

    for dst_owner in sorted(by_target):
        entries = sorted(by_target[dst_owner], key=lambda pair: pair[0])
        sources = [src for src, _ in entries]
        is_generated = dst_owner.startswith(("$C.", "com.modporter.generated."))
        is_merge = len(sources) > 1
        is_constrained = any(info["constrained"] for _, info in entries)
        evidence = []
        for _, info in entries:
            for ev in info["evidence"]:
                if ev not in evidence:
                    evidence.append(ev)

        matched_contract = contract_types.get((tuple(sources), dst_owner))
        reversibility = "ONE_WAY" if (is_generated or is_merge or is_constrained) else "GUARDED"
        if matched_contract and matched_contract[0]["kind"] == "ONE_WAY":
            reversibility = "ONE_WAY"

        guards = ["RESOLVED_OWNER", "TARGET_SDK"]
        if reversibility in {"EXACT", "GUARDED"}:
            guards.append("TYPE_REFERENCE_ONLY")
        if is_generated:
            guards.append("GENERATED_PROVENANCE")

        policies = {
            "SHADOWED_OWNER": f"Local or conflicting declaration shadows source type for {dst_owner}",
            "MISSING_TARGET_SDK": f"Target SDK does not declare {dst_owner}",
            "AMBIGUOUS_TARGET": f"Multiple source types target {dst_owner}",
        }

        rule = {
            "id": unique_rule_id("type", f"{sources[0]}-to-{dst_owner}"),
            "kind": "TYPE_RENAME",
            "reversibility": reversibility,
            "priority": 0,
            "confidence": "HIGH",
            "source": {"owner": sources[0], "namespace": entries[0][1]["namespace"]},
            "target": {"owner": dst_owner, "namespace": dst_ns},
            "guards": guards,
            "refusalPolicies": policies,
            "evidence": evidence,
            "description": (
                f"Merge {', '.join(sources)} to {dst_owner}"
                if is_merge else f"Rename type {sources[0]} to {dst_owner}"
            ),
        }
        if is_merge:
            rule["additionalSources"] = [{"owner": s, "namespace": info["namespace"]} for s, info in entries[1:]]
        if reversibility == "ONE_WAY":
            if is_merge:
                rule["reverseRefusalReason"] = f"Many-to-one type merge into {dst_owner} has no unambiguous inverse"
            elif is_generated:
                rule["reverseRefusalReason"] = f"Generated compatibility helper {dst_owner} has no native inverse"
            else:
                rule["reverseRefusalReason"] = f"Constrained legacy type mapping to {dst_owner} requires directional review"

        if matched_contract:
            c_spec, c_proj = matched_contract
            rule["contractId"] = c_spec["id"]
            _apply_contract_guards_and_refusals(rule["guards"], rule["refusalPolicies"], c_proj)

        exported_rules.append(rule)

    for (owner, name, params), info in sorted(append_calls.items()):
        lit = info["literal"]
        dst_name = info["targetName"]
        guards = [
            "RESOLVED_OWNER",
            "TARGET_SDK",
            "EXACT_OVERLOAD",
            "PRESERVE_EVALUATION",
            "PRESERVE_COMMENTS",
        ]
        policies = {
            "SHADOWED_OWNER": f"Receiver owner {owner} is shadowed or unresolved",
            "MISSING_TARGET_SDK": f"Target SDK missing {owner}#{dst_name}",
            "EVALUATION_ORDER_UNSAFE": "Argument evaluation order or comments cannot be preserved",
            "NON_LOSSLESS_FEATURE": "Unsupported overload or non-matching trailing default",
        }
        rule = {
            "id": unique_rule_id("call", f"{owner}-{name}-to-{dst_name}"),
            "kind": "CALL_APPEND_LITERAL",
            "reversibility": "GUARDED",
            "priority": 10,
            "confidence": "HIGH",
            "source": {
                "owner": owner,
                "member": name,
                "parameters": list(params),
                "namespace": src_ns,
            },
            "target": {
                "owner": owner,
                "member": dst_name,
                "parameters": [*params, lit["type"]],
                "namespace": dst_ns,
            },
            "literal": lit,
            "guards": guards,
            "refusalPolicies": policies,
            "evidence": info["evidence"],
            "description": f"Migrate {owner}#{name} to {owner}#{dst_name} appending {json.dumps(lit['value'])}",
        }
        matched_call = contract_calls.get((owner, name, params, dst_name))
        if matched_call:
            c_spec, c_proj = matched_call
            rule["contractId"] = c_spec["id"]
            _apply_contract_guards_and_refusals(rule["guards"], rule["refusalPolicies"], c_proj)
        exported_rules.append(rule)

    exported_rules.sort(key=lambda r: (r["priority"], r["id"]))
    doc = {
        "schema": inventory.UNIFIED_V2_SCHEMA,
        "schemaVersion": inventory.UNIFIED_V2_VERSION,
        "id": f"{route_id}.shadow-v2",
        "routeId": route_id,
        "from": edge["from"],
        "to": edge["to"],
        "packId": spec["packs"][0],
        "rules": exported_rules,
    }
    inventory.validate_unified_v2(doc)
    raw = _canonical_json_bytes(doc)
    digest = hashlib.sha256(raw).hexdigest()

    if verify_drift:
        expected = {c["id"] for c in all_contracts if c["route"] == route_id
                    or (c.get("reverse", {}).get("route") == route_id and "table" in c["reverse"])}
        linked = {r["contractId"] for r in exported_rules if "contractId" in r}
        require(expected <= linked, f"Unlinked shadow contracts on {route_id}: {sorted(expected - linked)}")
        filename = f"{route_id}.unified-v2.json"
        for item in inventory.inventory([(f"shadow/{filename}", raw)], route_id, {filename: "unified-v2"}):
            relations.observe(item)
        route_contracts = [
            c for c in all_contracts
            if c["route"] == route_id or c.get("reverse", {}).get("route") == route_id
        ]
        _, findings = contracts.check_contract_drift(route_contracts, {route_id: relations}, edges)
        require(not findings,
                f"Shadow export drift on {route_id}: " + "; ".join(f"[{f['code']}] {f['reason']}" for f in findings))

    return {
        "routeId": route_id,
        "document": doc,
        "bytes": raw,
        "sha256": digest,
        "ruleCount": len(exported_rules),
        "contractLinkedCount": sum(1 for r in exported_rules if r.get("contractId")),
        "sourceTables": sorted(source_tables),
        "pendingTypeConflicts": pending,
    }


def export_all(root=ROOT, *, route_filter=None, out_dir=None, verify_drift=True):
    catalog = components.load(root)
    live = rules.indexed(root, "pipelines")
    dev = rules.indexed(root, "development")
    all_contracts = list(inventory.declarations(root, "contracts"))
    if verify_drift:
        # Ensure live repo itself has 0 drift before/alongside shadow exports.
        rules.review(root, action="drift")

    target_routes = [route_filter] if route_filter else sorted(live.keys())
    exported = []
    for route_id in target_routes:
        res = export_route(root, catalog, live, dev, all_contracts, route_id, verify_drift=verify_drift)
        if res is not None:
            exported.append(res)

    if out_dir is not None:
        out_path = Path(out_dir)
        out_path.mkdir(parents=True, exist_ok=True)
        manifest = {
            "schema": "modporter.unified-rules-shadow-manifest.v2",
            "routes": [],
        }
        for entry in exported:
            filename = f"{entry['routeId']}.unified-v2.json"
            (out_path / filename).write_bytes(entry["bytes"])
            manifest["routes"].append({
                "routeId": entry["routeId"],
                "file": filename,
                "sha256": entry["sha256"],
                "ruleCount": entry["ruleCount"],
                "contractLinkedCount": entry["contractLinkedCount"],
                "sourceTables": entry["sourceTables"],
                "pendingTypeConflicts": entry["pendingTypeConflicts"],
            })
        (out_path / "manifest.json").write_bytes(_canonical_json_bytes(manifest))

    return exported


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", help="Export a single registered route ID")
    parser.add_argument("--out-dir", type=Path, help="Optional directory to write deterministic *.unified-v2.json files")
    parser.add_argument("--no-verify-drift", action="store_true", help="Skip drift check (not recommended)")
    args = parser.parse_args(argv)
    exported = export_all(
        ROOT,
        route_filter=args.route,
        out_dir=args.out_dir,
        verify_drift=not args.no_verify_drift,
    )
    for entry in exported:
        print(json.dumps({
            "routeId": entry["routeId"],
            "ruleCount": entry["ruleCount"],
            "contractLinkedCount": entry["contractLinkedCount"],
            "sha256": entry["sha256"],
            "sourceTables": entry["sourceTables"],
            "pendingTypeConflicts": entry["pendingTypeConflicts"],
        }, sort_keys=True, separators=(",", ":")))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, TypeError, OSError) as exc:
        sys.exit(f"Shadow unified-v2 export failed: {exc}")
