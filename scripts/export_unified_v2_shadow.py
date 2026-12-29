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

    # Collect raw declarative type pairs & append-literal calls from untouched backend tables.
    type_by_source = {}
    append_calls = {}
    source_tables = set()

    # A cross-table merge must include the implementation rows named by
    # its contract. Other Kotlin-only relations stay review-only.
    merge_rows = set()
    for contract in all_contracts:
        if contract["route"] == route_id and contract.get("additionalTables"):
            merge_rows.update((r["path"], r["location"]) for r in relations.bind(contract))

    for item in inventory.inventory(inventory.backend_files(root, folder), route_id, spec["tables"]):
        role = item["role"]
        if role not in DECLARATIVE_ROLES and (item["path"], item["location"]) not in merge_rows:
            continue
        pair = contracts.type_pair(role, item["kind"], item["value"])
        if pair:
            src_owner, dst_owner = pair
            src_owner, dst_owner = src_owner.strip(), dst_owner.strip()
            if src_owner in summary["pendingTypeConflicts"]:
                continue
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

    contract_types, contract_calls = _contract_index_for_route(all_contracts, edges, route_id)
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
        is_parameterized = "<" in dst_owner
        evidence = []
        for _, info in entries:
            for ev in info["evidence"]:
                if ev not in evidence:
                    evidence.append(ev)

        matched_contract = contract_types.get((tuple(sources), dst_owner))
        reversibility = "ONE_WAY" if (is_generated or is_merge or is_constrained or is_parameterized) else "GUARDED"
        if matched_contract and matched_contract[0]["kind"] == "ONE_WAY":
            reversibility = "ONE_WAY"

        guards = ["RESOLVED_OWNER", "TARGET_SDK"]
        if contracts.crosses_mcp_srg_boundary(src_ns, dst_ns):
            guards.append("SOURCE_NAMESPACE")
        if reversibility in {"EXACT", "GUARDED"}:
            guards.append("TYPE_REFERENCE_ONLY")
        if is_generated:
            guards.append("GENERATED_PROVENANCE")
        if any(contracts.is_loader_api_owner(owner) for owner in (*sources, dst_owner)):
            guards.append("LOADER_API")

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
            "source": {"owner": sources[0], "namespace": src_ns},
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
            rule["additionalSources"] = [{"owner": s, "namespace": src_ns} for s in sources[1:]]
        if reversibility == "ONE_WAY":
            if is_merge:
                rule["reverseRefusalReason"] = f"Many-to-one type merge into {dst_owner} has no unambiguous inverse"
            elif is_generated:
                rule["reverseRefusalReason"] = f"Generated compatibility helper {dst_owner} has no native inverse"
            elif is_parameterized:
                rule["reverseRefusalReason"] = f"Parameterized target specialization {dst_owner} is not canonically invertible"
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
            })
        (out_path / "manifest.json").write_bytes(_canonical_json_bytes(manifest))

    return exported


def _symbol_key(ref):
    if ref is None:
        return None
    return (
        ref["owner"],
        ref.get("member"),
        tuple(ref.get("parameters", ())),
        ref.get("returnType"),
        bool(ref.get("wildcard", False)),
    )


def semantic_rule_key(rule):
    sources = tuple(sorted(_symbol_key(s) for s in [rule["source"], *rule.get("additionalSources", ())]))
    target = _symbol_key(rule.get("target"))
    lit = rule.get("literal")
    lit_key = (lit["type"], lit["value"]) if lit else None
    return (rule["kind"], sources, target, lit_key, rule.get("rewriteTemplate"))


def _sync_evidence_shas(root, evidence_list, sha_cache):
    synced = []
    for ev in evidence_list:
        entry = dict(ev)
        ev_file = entry["location"].split("#", 1)[0]
        ev_path = root / ev_file
        if entry.get("sha256") is not None and ev_path.is_file():
            entry["sha256"] = sha_cache.setdefault(ev_file, inventory.digest(ev_path.read_bytes()))
        synced.append(entry)
    return synced


def _reconcile_rule_pair(committed, exported, root, sha_cache):
    """Non-destructively reconcile one table-backed committed rule with its canonical exported rule."""
    merged = json.loads(json.dumps(committed))

    # Preserve stricter reversibility (never weaken ONE_WAY -> GUARDED).
    if committed["reversibility"] == "ONE_WAY" or exported["reversibility"] == "ONE_WAY":
        merged["reversibility"] = "ONE_WAY"
        if not merged.get("reverseRefusalReason"):
            merged["reverseRefusalReason"] = exported.get(
                "reverseRefusalReason",
                f"Non-invertible rule {merged['id']} has no unambiguous reverse mapping",
            )
    else:
        merged["reversibility"] = exported["reversibility"]

    # Synchronize contract link against live reviewed contracts.
    if exported.get("contractId"):
        merged["contractId"] = exported["contractId"]
    else:
        merged.pop("contractId", None)

    # Preserve committed guards and union any missing exported/contract/baseline guards.
    merged_guards = []
    # A reviewed merge can explicitly constrain its forward type references.
    # A weaker reversible export cannot add that guard to a one-way specialization.
    guarded_merge = (exported["reversibility"] == "ONE_WAY" and exported.get("additionalSources")
                     and exported.get("contractId") and "TYPE_REFERENCE_ONLY" in exported["guards"])
    for g in [*committed["guards"], *exported["guards"]]:
        if merged["reversibility"] == "ONE_WAY" and g == "TYPE_REFERENCE_ONLY" and not guarded_merge:
            continue
        if g not in merged_guards:
            merged_guards.append(g)
    merged["guards"] = merged_guards

    # Preserve committed refusal policy messages and add any missing required refusal codes.
    merged_policies = dict(committed["refusalPolicies"])
    for code, reason in exported["refusalPolicies"].items():
        if code not in merged_policies:
            merged_policies[code] = reason
    merged["refusalPolicies"] = merged_policies

    # Synchronize evidence list with exact on-disk SHA-256 digests while keeping non-table citations.
    merged_evidence = []
    seen_locs = set()
    for ev in exported["evidence"]:
        entry = dict(ev)
        seen_locs.add(entry["location"])
        merged_evidence.append(entry)
    for ev in _sync_evidence_shas(root, committed["evidence"], sha_cache):
        if ev["location"] not in seen_locs:
            seen_locs.add(ev["location"])
            merged_evidence.append(ev)
    merged["evidence"] = merged_evidence
    return merged


def reconcile_committed_route(root, catalog, live_specs, dev_specs, all_contracts, route_id, *, write=False):
    """Reconcile committed docs/rules/unified/<route>.unified-v2.json without dropping curated semantics."""
    unified_path = root / "docs" / "rules" / "unified" / f"{route_id}.unified-v2.json"
    require(unified_path.is_file(), f"Missing committed unified-v2 file: {unified_path}")
    committed_doc = inventory.read_json(unified_path.read_bytes())
    inventory.validate_unified_v2(committed_doc)
    exported = export_route(root, catalog, live_specs, dev_specs, all_contracts, route_id, verify_drift=False)

    sha_cache = {}
    exported_by_key = {}
    if exported is not None:
        for exp_rule in exported["document"]["rules"]:
            key = semantic_rule_key(exp_rule)
            require(key not in exported_by_key, f"{route_id}: duplicate exported semantic key {key}")
            exported_by_key[key] = exp_rule

    seen_keys = set()
    reconciled_rules = []
    used_ids = set()
    links_before = sum(1 for r in committed_doc["rules"] if r.get("contractId"))
    reconciled_matches = 0
    preserved_curated = 0

    for com_rule in committed_doc["rules"]:
        key = semantic_rule_key(com_rule)
        require(key not in seen_keys, f"{route_id}: duplicate committed semantic key {key}")
        seen_keys.add(key)
        exp_rule = exported_by_key.get(key)
        if exp_rule is not None:
            merged = _reconcile_rule_pair(com_rule, exp_rule, root, sha_cache)
            reconciled_matches += 1
        else:
            merged = json.loads(json.dumps(com_rule))
            merged["evidence"] = _sync_evidence_shas(root, merged["evidence"], sha_cache)
            if merged["kind"] == "TYPE_RENAME" and merged.get("target"):
                owners = [s["owner"] for s in [merged["source"], *merged.get("additionalSources", ())]] + [
                    merged["target"]["owner"]
                ]
                if any(contracts.is_loader_api_owner(o) for o in owners) and "LOADER_API" not in merged["guards"]:
                    merged["guards"].append("LOADER_API")
                src_ns = merged["source"].get("namespace")
                dst_ns = merged["target"].get("namespace")
                if contracts.crosses_mcp_srg_boundary(src_ns, dst_ns) and "SOURCE_NAMESPACE" not in merged["guards"]:
                    merged["guards"].append("SOURCE_NAMESPACE")
            preserved_curated += 1
        used_ids.add(merged["id"])
        reconciled_rules.append(merged)

    appended_new = 0
    if exported is not None:
        for exp_rule in exported["document"]["rules"]:
            key = semantic_rule_key(exp_rule)
            if key not in seen_keys:
                new_rule = json.loads(json.dumps(exp_rule))
                base_id = new_rule["id"]
                candidate = base_id
                counter = 2
                while candidate in used_ids:
                    candidate = f"{base_id}-{counter}"
                    counter += 1
                new_rule["id"] = candidate
                used_ids.add(candidate)
                reconciled_rules.append(new_rule)
                appended_new += 1

    reconciled_rules.sort(key=lambda r: (r.get("priority", 0), r["id"]))
    reconciled_doc = {**committed_doc, "rules": reconciled_rules}
    inventory.validate_unified_v2(reconciled_doc)
    raw = _canonical_json_bytes(reconciled_doc)

    # Verify zero drift against untouched backend tables and all reviewed contracts on this route.
    relations, _ = rules.check_backend(root, catalog, live_specs[route_id])
    rel_path = f"docs/rules/unified/{unified_path.name}"
    for item in inventory.inventory([(rel_path, raw)], route_id, {unified_path.name: "unified-v2"}):
        relations.observe(item)
    edges = {**catalog.routes, **dev_specs}
    route_contracts = [
        c for c in all_contracts
        if c["route"] == route_id or c.get("reverse", {}).get("route") == route_id
    ]
    _, findings = contracts.check_contract_drift(route_contracts, {route_id: relations}, edges)
    require(not findings,
            f"Reconciled unified-v2 drift on {route_id}: " + "; ".join(f"[{f['code']}] {f['reason']}" for f in findings))

    if write:
        unified_path.write_bytes(raw)

    links_after = sum(1 for r in reconciled_rules if r.get("contractId"))
    return {
        "routeId": route_id,
        "ruleCount": len(reconciled_rules),
        "reconciledTableRules": reconciled_matches,
        "preservedCuratedRules": preserved_curated,
        "appendedNewRules": appended_new,
        "contractLinksBefore": links_before,
        "contractLinksAfter": links_after,
        "contractLinksAdded": links_after - links_before,
        "sha256": hashlib.sha256(raw).hexdigest(),
        "written": write,
    }


def reconcile_all_committed(root=ROOT, *, route_filter=None, write=False):
    catalog = components.load(root)
    live = rules.indexed(root, "pipelines")
    dev = rules.indexed(root, "development")
    all_contracts = list(inventory.declarations(root, "contracts"))
    unified_dir = root / "docs" / "rules" / "unified"
    committed_routes = sorted(
        p.name[:-len(".unified-v2.json")]
        for p in unified_dir.glob("*.unified-v2.json")
    )
    if route_filter:
        require(route_filter in committed_routes, f"No committed unified-v2 file for route {route_filter}")
        committed_routes = [route_filter]
    return [
        reconcile_committed_route(root, catalog, live, dev, all_contracts, rid, write=write)
        for rid in committed_routes
    ]


def audit_committed_vs_exported(root=ROOT, *, route_filter=None):
    """Fail-closed audit comparing every committed docs/rules/unified/*.unified-v2.json against live tables/contracts."""
    catalog = components.load(root)
    live = rules.indexed(root, "pipelines")
    dev = rules.indexed(root, "development")
    edges = {**catalog.routes, **dev}
    all_contracts = list(inventory.declarations(root, "contracts"))
    unified_dir = root / "docs" / "rules" / "unified"
    committed_routes = sorted(
        p.name[:-len(".unified-v2.json")]
        for p in unified_dir.glob("*.unified-v2.json")
    )
    if route_filter:
        require(route_filter in committed_routes, f"No committed unified-v2 file for route {route_filter}")
        committed_routes = [route_filter]

    findings = []
    sha_cache = {}

    def record(code, route_id, reason, *, rule_id=None, contract_id=None):
        findings.append({
            "code": code,
            "route": route_id,
            "ruleId": rule_id,
            "contractId": contract_id,
            "reason": reason,
        })

    for route_id in committed_routes:
        path = unified_dir / f"{route_id}.unified-v2.json"
        raw = path.read_bytes()
        doc = inventory.read_json(raw)
        inventory.validate_unified_v2(doc)

        # 1. Evidence file & digest integrity
        for rule in doc["rules"]:
            for ev in rule["evidence"]:
                ev_file = ev["location"].split("#", 1)[0]
                ev_path = root / ev_file
                if not ev_path.is_file():
                    record("MISSING_EVIDENCE_FILE", route_id,
                           f"Evidence file {ev_file} does not exist", rule_id=rule["id"])
                elif ev.get("sha256") is not None:
                    actual_sha = sha_cache.setdefault(ev_file, inventory.digest(ev_path.read_bytes()))
                    if ev["sha256"] != actual_sha:
                        record("EVIDENCE_SHA_MISMATCH", route_id,
                               f"Evidence sha256 mismatch on {ev_file}: {ev['sha256']} != {actual_sha}",
                               rule_id=rule["id"])

        # 2. Contract & cross-table drift check against live backend
        relations, _ = rules.check_backend(root, catalog, live[route_id])
        rel_path = f"docs/rules/unified/{path.name}"
        for item in inventory.inventory([(rel_path, raw)], route_id, {path.name: "unified-v2"}):
            relations.observe(item)
        route_contracts = [
            c for c in all_contracts
            if c["route"] == route_id or c.get("reverse", {}).get("route") == route_id
        ]
        _, drift = contracts.check_contract_drift(route_contracts, {route_id: relations}, edges)
        for item in drift:
            record(item["code"], route_id, item["reason"],
                   rule_id=item.get("ruleId"), contract_id=item.get("contractId"))

        # 3. Direct reconciliation diff against deterministic shadow exporter
        exported = export_route(root, catalog, live, dev, all_contracts, route_id, verify_drift=False)
        if exported is None:
            continue
        committed_by_key = {}
        for rule in doc["rules"]:
            key = semantic_rule_key(rule)
            if key in committed_by_key:
                record("DUPLICATE_SEMANTIC_RULE", route_id,
                       f"Duplicate semantic rule {key} ({committed_by_key[key]['id']} vs {rule['id']})",
                       rule_id=rule["id"])
            else:
                committed_by_key[key] = rule

        for exp_rule in exported["document"]["rules"]:
            key = semantic_rule_key(exp_rule)
            com_rule = committed_by_key.get(key)
            if com_rule is None:
                record("MISSING_EXPORTED_RULE", route_id,
                       f"Committed snapshot omits table-backed rule {exp_rule['id']}",
                       rule_id=exp_rule["id"], contract_id=exp_rule.get("contractId"))
                continue
            rid = com_rule["id"]
            if exp_rule.get("contractId") and not com_rule.get("contractId"):
                record("MISSING_CONTRACT_LINK", route_id,
                       f"Rule {rid} omits reviewed contract {exp_rule['contractId']}",
                       rule_id=rid, contract_id=exp_rule["contractId"])
            elif com_rule.get("contractId") != exp_rule.get("contractId"):
                record("STALE_CONTRACT_LINK", route_id,
                       f"Rule {rid} links {com_rule.get('contractId')!r}, expected {exp_rule.get('contractId')!r}",
                       rule_id=rid, contract_id=com_rule.get("contractId"))
            if com_rule["reversibility"] != exp_rule["reversibility"]:
                record("REVERSIBILITY_MISMATCH", route_id,
                       f"Rule {rid} reversibility {com_rule['reversibility']} != exported {exp_rule['reversibility']}",
                       rule_id=rid, contract_id=com_rule.get("contractId"))
            missing_guards = sorted(set(exp_rule["guards"]) - set(com_rule["guards"]))
            if missing_guards:
                record("GUARD_REGRESSION", route_id,
                       f"Rule {rid} omits guards {missing_guards}",
                       rule_id=rid, contract_id=com_rule.get("contractId"))
            missing_policies = sorted(set(exp_rule["refusalPolicies"]) - set(com_rule["refusalPolicies"]))
            if missing_policies:
                record("REFUSAL_POLICY_REGRESSION", route_id,
                       f"Rule {rid} omits refusal policies {missing_policies}",
                       rule_id=rid, contract_id=com_rule.get("contractId"))

    return findings


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--route", help="Export, reconcile, or audit a single registered route ID")
    parser.add_argument("--out-dir", type=Path, help="Optional directory to write deterministic *.unified-v2.json files")
    parser.add_argument("--no-verify-drift", action="store_true", help="Skip drift check (not recommended)")
    parser.add_argument("--reconcile-committed", action="store_true",
                        help="Non-destructively reconcile committed docs/rules/unified/*.unified-v2.json in place")
    parser.add_argument("--audit-committed", action="store_true",
                        help="Fail-closed audit of committed docs/rules/unified/*.unified-v2.json against live tables/contracts")
    args = parser.parse_args(argv)
    if args.reconcile_committed:
        results = reconcile_all_committed(ROOT, route_filter=args.route, write=True)
        for row in results:
            print(json.dumps(row, sort_keys=True, separators=(",", ":")))
        return
    if args.audit_committed:
        findings = audit_committed_vs_exported(ROOT, route_filter=args.route)
        for row in findings:
            print(json.dumps(row, sort_keys=True, separators=(",", ":")))
        require(not findings, f"Committed unified-v2 audit failed with {len(findings)} finding(s)")
        print(json.dumps({"status": "OK", "findings": 0}, sort_keys=True, separators=(",", ":")))
        return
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
        }, sort_keys=True, separators=(",", ":")))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, TypeError, OSError) as exc:
        sys.exit(f"Shadow unified-v2 export failed: {exc}")
