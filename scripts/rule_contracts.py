"""Version-bound, review-only relations. No production dispatch or file rewrites."""
from collections import defaultdict
from pathlib import Path
import json

from components import require
from rule_inventory import KOTLIN_MAP, UNIFIED_GUARDS, fields, symbol_signature_key


def type_pair(role, kind, value):
    if role == "unified-v2" and value.get("kind") == "TYPE_RENAME" and value.get("target"):
        return value["source"]["owner"], value["target"]["owner"]
    if role == "api" and kind in {"candidate", "collision", "constraints", "generated-helper"}:
        return value["from"], value["to"]
    if role == "type-pairs":
        require(len(value) == 2, f"Expected a type pair: {value}")
        return tuple(value)
    if kind == "type-pairs" and (role == "fml-owners" or role.startswith(KOTLIN_MAP)):
        return tuple(value)
    if role == "class-names":
        return value["forgeClass"], value["neoForgeClass"]
    if role == "dsl" and value["header"].startswith("type "):
        return value["header"].split(" ", 1)[1], value["body"]


def member_pair(item):
    """Expose declared names, not inferred descriptor or overload equivalence."""
    role, row = item["role"], item["value"]
    if role == "unified-v2" and row.get("kind") in {
            "MEMBER_RENAME", "CALL_APPEND_LITERAL", "CALL_REMOVE_LITERAL", "CALL_REWRITE"}:
        src = row["source"]
        dst = row.get("target")
        origin = src["owner"] + "#" + src["member"]
        target = (dst["owner"] + "#" + dst["member"]) if (dst and dst.get("member")) else None
        return origin, target, src.get("parameters")
    if role == "api" and item["kind"] in {"method", "field"}:
        origin = row["owner"] + "#" + row["name"]
        owner = row.get("targetOwner", row.get("targetScope"))
        target = row.get("targetName", row.get("getter"))
        return origin, (owner + "#" if owner else "") + target, row.get("parameters")
    if role != "mapping":
        return
    name = Path(item["path"]).name
    if name == "method-renames.json":
        target = row["neoForgeClass"] + "#" + row["neoForgeMethod"] if row["neoForgeMethod"] else None
        return row["forgeClass"] + "#" + row["forgeMethod"], target, None
    if name in {"field-renames.tsv.gz", "method-renames.tsv.gz"}:
        method = name.startswith("method")
        require(len(row) == (6 if method else 4), f"Invalid member columns in {name}")
        return row[0] + "#" + row[1], row[3 if method else 2], row[4] if method else None
    if name.endswith("-renames.tsv"):
        require(row[0] in ("F", "M") and len(row) == (5 if row[0] == "M" else 4),
                f"Invalid owner or signature columns in {name}")
        return row[1] + "#" + row[2], row[-1], row[3] if row[0] == "M" else None


class Relations:
    """Many-to-many indexes. Repeated rows are evidence, never last-writer-wins."""

    def __init__(self, include_members=False):
        self.types = defaultdict(list)
        self.origins = defaultdict(list)
        self.calls = defaultdict(list)
        self.members = [] if include_members else None
        self.unified_rules = []
        self.unified_by_contract = defaultdict(list)

    def observe(self, item):
        role, kind, value = item["role"], item["kind"], item["value"]
        if role == "unified-v2":
            self.unified_rules.append(item)
            if value.get("contractId"):
                self.unified_by_contract[value["contractId"]].append(item)
            if value["kind"] == "TYPE_RENAME" and value.get("target"):
                target = value["target"]["owner"]
                for src in [value["source"], *value.get("additionalSources", ())]:
                    self.types[src["owner"]].append(item)
                    self.origins[target].append(src["owner"])
            if value["kind"] in {"CALL_APPEND_LITERAL", "CALL_REMOVE_LITERAL"}:
                src = value["source"]
                self.calls[src["owner"], src["member"], tuple(src.get("parameters", ()))].append(item)
            member = member_pair(item)
            if member and self.members is not None:
                self.members.append((member, item))
            return
        pair = type_pair(role, kind, value)
        if pair:
            source, target = pair
            self.types[source].append(item)
            self.origins[target].append(source)
        if role == "api" and kind == "method":
            self.calls[value["owner"], value["name"], tuple(value["parameters"])].append(item)
        if role in {"mapping", "api"}:
            member = member_pair(item)
            if member and self.members is not None:
                self.members.append((member, item))

    def summary(self):
        return {"typeSources": len(self.types),
                "ambiguousDestinations": sum(len(set(v)) > 1 for v in self.origins.values())}

    def conflicting_types(self):
        conflicts = {}
        for source, rows in self.types.items():
            if len(rows) < 2:
                continue
            targets = [type_pair(r["role"], r["kind"], r["value"])[1] for r in rows]
            if len(set(targets)) > 1:
                by_table = {Path(r["path"]).name: dst for r, dst in zip(rows, targets)}
                require(len(by_table) == len(rows), f"Conflicting rows within a table for {source}")
                conflicts[source] = by_table
        return conflicts

    def candidates(self):
        for source, entries in self.types.items():
            for item in entries:
                target = type_pair(item["role"], item["kind"], item["value"])[1]
                if target.startswith(("$C.", "com.modporter.generated.")):
                    category = "generated-helper"
                elif len(entries) != 1 or len(self.origins[target]) != 1:
                    category = "collision"
                elif item["kind"] == "constraints" or item["role"] in {"class-names", "dsl"}:
                    category = "constraints"
                else:
                    category = "candidate"
                yield {"route": item["route"], "surface": "type", "source": source, "target": target, "reviewOnly": True,
                       "category": category, "origins": self.origins[target],
                       "path": item["path"], "location": item["location"], "sha256": item["sha256"]}
        # Member tables use different namespaces and often omit the destination
        # owner. Keep unproven names searchable, never invent a reverse signature.
        for (source, target, signature), item in self.members or ():
            yield {"route": item["route"], "surface": "member", "source": source, "target": target,
                   "signatureHint": signature, "reviewOnly": True,
                   "category": "constraints" if target else "removed",
                   "path": item["path"], "location": item["location"], "sha256": item["sha256"]}

    def bind(self, spec):
        """A binding must still describe the same table operation at both ends."""
        key = spec["id"]
        op = spec["operation"]
        tables = {spec.get("table"), *spec.get("additionalTables", [])}

        def table_name(row):
            return Path(row["path"]).name if "path" in row else None

        if op == "append-literal":
            signature = (spec["owner"], spec["from"], tuple(spec["parameters"]))
            matches = [row for row in self.calls.get(signature, []) if table_name(row) in tables]
            require(len(matches) == 1, f"{key}: expected one source signature")
            row = matches[0]
            call = row["value"]
            if row["role"] == "unified-v2":
                require(call["kind"] == "CALL_APPEND_LITERAL"
                        and call["target"]["owner"] == spec["owner"]
                        and call["target"]["member"] == spec["to"]
                        and call["literal"] == spec["literal"]
                        and call["target"]["parameters"] == spec["parameters"] + [spec["literal"]["type"]],
                        f"{key}: changed unified-v2 call shape or default")
            else:
                require(call.keys() <= {"owner", "name", "parameters", "targetName", "appendArguments",
                                        "targetSource", "targetSourceSha256"}
                        and call["targetName"] == spec["to"]
                        and call["appendArguments"] == [json.dumps(spec["literal"]["value"])],
                        f"{key}: changed call shape or default")
        else:
            sources = spec["from"] if op == "merge-types" else [spec["from"]]
            # A shadow or an implementation map may corroborate a table. Neither may
            # hide a competing source or target behind a different file name.
            require(set(self.origins.get(spec["to"], ())) == set(sources),
                    f"{key}: missing, changed or ambiguous type mapping")
            matches = []
            for source in sources:
                rows = self.types.get(source, ())
                bound = [row for row in rows if table_name(row) in tables]
                # One declared table can be corroborated by a named Kotlin map
                # and its shadow. Two independent legacy tables are competing owners.
                primary = [r for r in rows if r["role"] != "unified-v2" and not r["role"].startswith(KOTLIN_MAP)]
                maps = [r for r in rows if r["role"].startswith(KOTLIN_MAP)]
                require(len(bound) == 1 and len(primary) <= 1 and len(maps) <= 1 and all(
                    type_pair(r["role"], r["kind"], r["value"])[1] == spec["to"] for r in rows),
                    f"{key}: missing, changed or ambiguous type mapping for {source}")
                matches.extend(bound)
            if op == "rename-type":
                require(matches[0]["kind"] not in {"generated-helper", "constraints", "collision"}
                        and not spec["to"].startswith(("$C.", "com.modporter.generated.")),
                        f"{key}: unsupported type projection")
            for row in matches:
                if row["role"] == "fml-owners":
                    require("loader-api" in spec["requires"], f"{key}: missing FML owner guard")
                if row["role"].startswith(KOTLIN_MAP) and spec["route"].startswith("fabric-"):
                    require("source-namespace" in spec["requires"], f"{key}: missing Fabric namespace guard")
                    require(spec["to"] not in self.types, f"{key}: intermediate Fabric type")
        require({table_name(x) for x in matches} == tables, f"{key}: wrong table")
        return [{k: row[k] for k in ("path", "location", "sha256")} for row in matches]


COMMON = {"id", "route", "kind", "operation", "table", "from", "to", "requires", "reject"}
GUARDS = {"resolved-owner", "target-sdk", "type-reference-only", "shared-enum-domain",
          "source-namespace", "loader-api", "exact-overload", "ordinary-parameter",
          "preserve-evaluation", "preserve-comments"}
REJECTIONS = {"shadowed-owner", "missing-target", "ambiguous-target", "nonempty-default",
              "side-effect", "method-reference"}


def valid_names(items):
    return (isinstance(items, list) and all(isinstance(x, str) and x.strip() for x in items)
            and len(set(items)) == len(items))


def validate(spec, edges):
    key = spec["id"]
    op = spec["operation"]
    require(op in {"rename-type", "append-literal", "merge-types"}, f"{key}: unknown operation")
    fields(spec, COMMON | ({"literal", "parameters", "owner"} if op == "append-literal" else set()),
           {"reverse"} if op != "merge-types" else {"additionalTables"})
    require(spec["route"] in edges, f"{key}: unknown contract route")
    extra = spec.get("additionalTables", [])
    require(valid_names(extra) and ("additionalTables" not in spec or extra)
            and valid_names([spec["table"], *extra]),
            f"{key}: invalid contract tables")
    require(spec["kind"] == ("ONE_WAY" if op == "merge-types" else "GUARDED"),
            f"{key}: unsupported reversibility")
    require(valid_names(spec["requires"]) and {"target-sdk", "resolved-owner"} <= set(spec["requires"]) <= GUARDS,
            f"{key}: missing or unsupported guard")
    require(valid_names(spec["reject"]) and {"missing-target", "shadowed-owner"} <= set(spec["reject"]) <= REJECTIONS,
            f"{key}: incomplete rejection policy")
    if op == "append-literal":
        require(spec["literal"] == {"type": "java.lang.String", "value": ""}
                and spec["parameters"] == ["java.lang.String"]
                and {"ordinary-parameter", "exact-overload", "preserve-evaluation", "preserve-comments"}
                <= set(spec["requires"])
                and {"nonempty-default", "side-effect", "method-reference"} <= set(spec["reject"]),
                f"{key}: unsafe literal projection")
    else:
        require("ambiguous-target" in spec["reject"], f"{key}: missing collision policy")
        if op == "merge-types":
            require(valid_names(spec["from"]) and len(spec["from"]) > 1 and valid_names([spec["to"]]),
                    f"{key}: expected several distinct types")
        else:
            require("type-reference-only" in spec["requires"], f"{key}: no member inference")
            require(valid_names([spec["from"], spec["to"]]), f"{key}: expected distinct types")
    edge = edges[spec["route"]]
    if "reverse" in spec:
        rev = spec["reverse"]
        fields(rev, {"route", "source", "evidence"}, {"table"} if op == "rename-type" else set())
        require(rev["route"] in edges, f"{key}: unknown reverse route")
        require(valid_names([rev["source"]]) and ("table" not in rev or valid_names([rev["table"]])),
                f"{key}: invalid reverse source")
        other = edges[rev["route"]]
        require((edge["from"], edge["to"]) == (other["to"], other["from"]),
                f"{key}: reverse endpoints differ")
        require(valid_names(rev["evidence"]) and rev["evidence"], f"{key}: missing reverse evidence")


def project(spec, edges):
    """Produce two inspection records, not instructions to edit a user's project."""
    validate(spec, edges)
    edge = edges[spec["route"]]
    result = []
    for backward in (False, True):
        left, right = ("to", "from") if backward else ("from", "to")
        op = spec["operation"]
        checks = list(spec["requires"])
        if op == "append-literal" and not backward:
            checks.remove("ordinary-parameter")  # Existing reverse recognizer only.
        if backward and op == "merge-types":
            op = "reject-ambiguous"
        elif backward and op == "append-literal":
            op = "remove-proven-literal"
            checks.append("exact-trailing-literal")
        row = {"contract": spec["id"], "reviewOnly": True,
               "from": edge[left], "to": edge[right], "match": spec[left],
               "operation": op, "requires": checks, "reject": spec["reject"]}
        if op != "reject-ambiguous":
            row["result"] = spec[right]
        if "literal" in spec:
            args = spec["parameters"] + [spec["literal"]["type"]]
            row.update(owner=spec["owner"], literal=spec["literal"],
                       parameters=args if backward else spec["parameters"])
        result.append(row)
    return result


def classify(projection, owner_matches, proven, *, trailing_literal=None):
    """Three possible review outcomes. None represents unknown, never an unrelated symbol."""
    if owner_matches is False:
        return "UNRELATED"
    if owner_matches is not True or projection["operation"] not in {
            "rename-type", "append-literal", "remove-proven-literal", "merge-types"}:
        return "REJECT"
    if any(proven.get(reason) is True for reason in projection["reject"]):
        return "REJECT"
    if not all(proven.get(name) is True for name in projection["requires"]):
        return "REJECT"
    if projection["operation"] == "remove-proven-literal" and trailing_literal != projection["literal"]:
        return "REJECT"
    return "MATCH"


CONTRACT_REJECT_TO_UNIFIED = {
    "shadowed-owner": {"SHADOWED_OWNER"},
    "missing-target": {"MISSING_TARGET_SDK"},
    "ambiguous-target": {"AMBIGUOUS_TARGET"},
    "nonempty-default": {"NON_LOSSLESS_FEATURE", "EVALUATION_ORDER_UNSAFE"},
    "side-effect": {"EVALUATION_ORDER_UNSAFE"},
    "method-reference": {"EVALUATION_ORDER_UNSAFE", "NON_LOSSLESS_FEATURE"},
}


def check_contract_drift(specs, relations_by_route, edges):
    """
    Detect drift between reviewed contracts, legacy rule tables, and unified-v2 rule sets.
    Returns (checked_records, drift_findings). Any non-empty drift_findings blocks checks.
    """
    specs_by_id = {spec["id"]: spec for spec in specs}
    require(len(specs_by_id) == len(specs), "Duplicate contract ID")
    checked = []
    findings = []

    def add_finding(code, route, reason, *, contract_id=None, rule_id=None, path=None):
        findings.append({
            "status": "DRIFT",
            "code": code,
            "route": route,
            "contractId": contract_id,
            "ruleId": rule_id,
            "path": path,
            "reason": reason,
        })

    # 1. Contract-to-live-table alignment check
    for spec in specs:
        route = spec["route"]
        rel = relations_by_route.get(route)
        if rel is None:
            continue
        try:
            sources = rel.bind(spec)
        except ValueError as exc:
            add_finding("CONTRACT_TABLE_DRIFT", route, str(exc), contract_id=spec["id"])
        else:
            checked.append({
                "status": "OK",
                "surface": "contract-to-table",
                "route": route,
                "contractId": spec["id"],
                "table": spec["table"],
                "sources": sources,
            })

    # 2. Unified-v2 rule alignment, cross-table consistency, and reverse projection checks
    for route, rel in sorted(relations_by_route.items()):
        if not rel.unified_rules:
            continue
        edge = edges[route]
        reverse_targets_by_set = defaultdict(lambda: defaultdict(list))
        for cid, refs in rel.unified_by_contract.items():
            if len(refs) > 1:
                add_finding("DUPLICATE_CONTRACT_REFERENCE", route,
                            f"Multiple unified-v2 rules reference {cid} on {route}", contract_id=cid)

        for item in rel.unified_rules:
            rule = item["value"]
            rid = rule["id"]
            meta = rule.get("_ruleSet", {})
            path = item["path"]

            if (meta.get("routeId") != route or meta.get("from") != edge["from"]
                    or meta.get("to") != edge["to"]):
                add_finding("ENDPOINT_DRIFT", route,
                            f"unified-v2 rule set endpoints {meta} do not match route {route} ({edge['from']} -> {edge['to']})",
                            rule_id=rid, path=path)

            # Reverse projection collision check for invertible rules within the same rule set
            if rule["reversibility"] in {"EXACT", "GUARDED"} and rule.get("target"):
                inv_kind = ("CALL_REMOVE_LITERAL" if rule["kind"] == "CALL_APPEND_LITERAL"
                            else "CALL_APPEND_LITERAL" if rule["kind"] == "CALL_REMOVE_LITERAL"
                            else rule["kind"])
                reverse_targets_by_set[meta.get("id", path)][(inv_kind, symbol_signature_key(rule["target"]))].append(rid)

            # Contract-to-unified-v2 alignment check
            cid = rule.get("contractId")
            if cid:
                spec = specs_by_id.get(cid)
                if spec is None:
                    add_finding("UNKNOWN_CONTRACT_REFERENCE", route,
                                f"unified-v2 rule {rid} references unknown contract {cid!r}",
                                contract_id=cid, rule_id=rid, path=path)
                else:
                    fwd, rev = project(spec, edges)
                    if route == spec["route"]:
                        proj = fwd
                    elif spec.get("reverse", {}).get("route") == route:
                        proj = rev
                    else:
                        proj = None
                        add_finding("ROUTE_CONTRACT_MISMATCH", route,
                                    f"unified-v2 rule {rid} on route {route} does not match contract {cid} ({spec['route']})",
                                    contract_id=cid, rule_id=rid, path=path)
                    if proj is not None:
                        _check_unified_against_projection(rule, spec, proj, route, path, add_finding, checked)

            # Cross-table drift check against legacy tables on the same route
            _check_cross_table_drift(rel, item, route, add_finding)

        for set_id, target_map in reverse_targets_by_set.items():
            for (inv_kind, inv_sig), owners in target_map.items():
                if len(owners) > 1:
                    add_finding("REVERSE_PROJECTION_COLLISION", route,
                                f"unified-v2 set {set_id}: invertible rules {owners} collide on inverse {inv_kind} {inv_sig}",
                                rule_id=",".join(owners))

    return checked, findings


def _check_unified_against_projection(rule, spec, proj, route, path, add_finding, checked):
    rid = rule["id"]
    cid = spec["id"]
    op = proj["operation"]
    before_errors = []

    def fail(code, reason):
        before_errors.append(code)
        add_finding(code, route, reason, contract_id=cid, rule_id=rid, path=path)

    if op == "reject-ambiguous":
        fail("FORBIDDEN_REVERSE_INVERSION",
             f"ONE_WAY merge contract {cid} forbids inverse unified-v2 rule {rid}")
        return

    if rule["reversibility"] != spec["kind"]:
        fail("REVERSIBILITY_DRIFT",
             f"Contract {cid} is {spec['kind']}, but unified-v2 rule {rid} claims {rule['reversibility']}")

    expected_kind = {
        "rename-type": "TYPE_RENAME",
        "merge-types": "TYPE_RENAME",
        "append-literal": "CALL_APPEND_LITERAL",
        "remove-proven-literal": "CALL_REMOVE_LITERAL",
    }[op]
    if rule["kind"] != expected_kind:
        fail("RULE_KIND_DRIFT", f"Contract {cid} ({op}) expects {expected_kind}, got {rule['kind']}")

    if op in {"rename-type", "merge-types"}:
        expected_sources = sorted(proj["match"] if isinstance(proj["match"], list) else [proj["match"]])
        actual_sources = sorted(s["owner"] for s in [rule["source"], *rule.get("additionalSources", ())])
        actual_target = rule["target"]["owner"] if rule.get("target") else None
        if actual_sources != expected_sources or actual_target != proj["result"]:
            fail("SYMBOL_DRIFT",
                 f"Contract {cid} maps {expected_sources} -> {proj['result']}, unified-v2 rule {rid} maps {actual_sources} -> {actual_target}")
    else:
        src = rule["source"]
        dst = rule.get("target") or {}
        if (src["owner"] != proj["owner"] or src.get("member") != proj["match"]
                or src.get("parameters", []) != proj["parameters"]
                or dst.get("owner") != proj["owner"] or dst.get("member") != proj["result"]):
            fail("SYMBOL_DRIFT", f"Call signature mismatch between contract {cid} and unified-v2 rule {rid}")
        if rule.get("literal") != proj["literal"]:
            fail("LITERAL_DRIFT",
                 f"Literal mismatch on {cid}: contract has {proj['literal']}, unified-v2 rule {rid} has {rule.get('literal')}")

    rule_guards = {UNIFIED_GUARDS[g] for g in rule["guards"]}
    missing_guards = sorted(set(proj["requires"]) - rule_guards)
    if missing_guards:
        fail("GUARD_WEAKENING_DRIFT",
             f"unified-v2 rule {rid} weakens contract {cid} by omitting guards {missing_guards}")

    rule_refusals = set(rule["refusalPolicies"].keys())
    for rej in proj["reject"]:
        needed = CONTRACT_REJECT_TO_UNIFIED.get(rej, set())
        if needed and not (rule_refusals & needed):
            fail("REFUSAL_POLICY_DRIFT",
                 f"unified-v2 rule {rid} omits refusal policy covering contract rejection {rej!r} (expected one of {sorted(needed)})")

    if not before_errors:
        checked.append({
            "status": "OK",
            "surface": "contract-to-unified-v2",
            "route": route,
            "contractId": cid,
            "ruleId": rid,
            "path": path,
        })


def _check_cross_table_drift(rel, unified_item, route, add_finding):
    rule = unified_item["value"]
    rid = rule["id"]
    path = unified_item["path"]
    if rule["kind"] == "TYPE_RENAME" and rule.get("target"):
        unified_target = rule["target"]["owner"]
        for src in [rule["source"], *rule.get("additionalSources", ())]:
            legacy_rows = [r for r in rel.types.get(src["owner"], []) if r["role"] != "unified-v2"]
            for legacy in legacy_rows:
                _, legacy_target = type_pair(legacy["role"], legacy["kind"], legacy["value"])
                if legacy_target != unified_target:
                    add_finding(
                        "CROSS_TABLE_DRIFT",
                        route,
                        f"Type {src['owner']} maps to {unified_target} in unified-v2 ({rid}) but {legacy_target} in {legacy['path']}:{legacy['location']}",
                        contract_id=rule.get("contractId"),
                        rule_id=rid,
                        path=path,
                    )
    elif rule["kind"] == "CALL_APPEND_LITERAL" and rule.get("target") and rule.get("literal"):
        src = rule["source"]
        sig = (src["owner"], src["member"], tuple(src.get("parameters", ())))
        legacy_calls = [r for r in rel.calls.get(sig, []) if r["role"] != "unified-v2"]
        expected_append = [json.dumps(rule["literal"]["value"])]
        for legacy in legacy_calls:
            call = legacy["value"]
            if (call.get("targetName") != rule["target"]["member"]
                    or call.get("appendArguments") != expected_append):
                add_finding(
                    "CROSS_TABLE_DRIFT",
                    route,
                    f"Call {sig} maps to {rule['target']['member']}{expected_append} in unified-v2 ({rid}) "
                    f"but {call.get('targetName')}{call.get('appendArguments')} in {legacy['path']}:{legacy['location']}",
                    contract_id=rule.get("contractId"),
                    rule_id=rid,
                    path=path,
                )
