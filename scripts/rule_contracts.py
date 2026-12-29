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
        self.table_origins = defaultdict(set)
        self.calls = defaultdict(list)
        self.types_by_table = defaultdict(list)
        self.origins_by_table = defaultdict(list)
        self.calls_by_table = defaultdict(list)
        self.members = [] if include_members else None
        self.unified_rules = []
        self.unified_by_contract = defaultdict(list)

    def observe(self, item):
        role, kind, value = item["role"], item["kind"], item["value"]
        table = Path(item["path"]).name if "path" in item else None
        if role == "unified-v2":
            self.unified_rules.append(item)
            if value.get("contractId"):
                self.unified_by_contract[value["contractId"]].append(item)
            if value["kind"] == "TYPE_RENAME" and value.get("target"):
                target = value["target"]["owner"]
                for src in [value["source"], *value.get("additionalSources", ())]:
                    self.types[src["owner"]].append(item)
                    self.origins[target].append(src["owner"])
                    if table is not None:
                        self.types_by_table[table, src["owner"]].append(item)
                        self.origins_by_table[table, target].append(src["owner"])
            if value["kind"] in {"CALL_APPEND_LITERAL", "CALL_REMOVE_LITERAL"}:
                src = value["source"]
                sig = (src["owner"], src["member"], tuple(src.get("parameters", ())))
                self.calls[sig].append(item)
                if table is not None:
                    self.calls_by_table[table, sig].append(item)
            member = member_pair(item)
            if member and self.members is not None:
                self.members.append((member, item))
            return
        pair = type_pair(role, kind, value)
        if pair:
            source, target = pair
            self.types[source].append(item)
            self.origins[target].append(source)
            self.table_origins[target].add(source)
            if table is not None:
                self.types_by_table[table, source].append(item)
                self.origins_by_table[table, target].append(source)
        if role == "api" and kind == "method":
            sig = (value["owner"], value["name"], tuple(value["parameters"]))
            self.calls[sig].append(item)
            if table is not None:
                self.calls_by_table[table, sig].append(item)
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
        table = spec.get("table")
        tables = (table, *spec.get("additionalTables", ()))
        if op == "append-literal":
            signature = (spec["owner"], spec["from"], tuple(spec["parameters"]))
            scoped_calls = self.calls_by_table.get((table, signature), []) if table is not None else []
            matches = scoped_calls or self.calls.get(signature, [])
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
            matches = [row for source in sources for name in tables
                       for row in self.types_by_table.get((name, source), ())]
            origins = [src for name in tables for src in self.origins_by_table.get((name, spec["to"]), ())]
            if not matches and any("path" in row for src in sources for row in self.types.get(src, ())):
                raise ValueError(f"{key}: wrong table")
            require(sorted(origins) == sorted(sources) and len(matches) == len(sources),
                    f"{key}: missing, changed or ambiguous type mapping")
            # API indexes have independent scopes. For adjacent source tables
            # require all origins, without counting composed shadows as inputs.
            if any(row["role"] not in {"api", "unified-v2"} for row in matches):
                require(self.table_origins[spec["to"]] == set(sources),
                        f"{key}: missing, changed or ambiguous type mapping")
            for source in sources:
                rows = self.types.get(source, ())
                primary = [r for r in rows if r["role"] not in {"api", "unified-v2"}
                           and not r["role"].startswith(KOTLIN_MAP)]
                maps = [r for r in rows if r["role"].startswith(KOTLIN_MAP)]
                require(len(primary) <= 1 and len(maps) <= 1 and all(
                    type_pair(r["role"], r["kind"], r["value"])[1] == spec["to"] for r in rows),
                    f"{key}: missing, changed or ambiguous type mapping for {source}")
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
        require({Path(x["path"]).name for x in matches} == set(tables), f"{key}: wrong table")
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
    # The MCP table may also be one of several origins of a one-way merge.
    if spec["route"] == "forge-1.16.5-to-forge-1.18.2" and "class-renames.tsv" in (spec["table"], *extra):
        require("source-namespace" in spec["requires"], f"{key}: MCP mapping requires source-namespace")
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
LOADER_API_PREFIXES = (
    "net.minecraftforge.",
    "net.neoforged.",
    "cpw.mods.fml.",
    "net.fabricmc.",
)


def is_loader_api_owner(owner):
    return isinstance(owner, str) and owner.startswith(LOADER_API_PREFIXES)


def crosses_mcp_srg_boundary(src_ns, dst_ns):
    return bool(src_ns and dst_ns and src_ns != dst_ns and "mcp-srg" in {src_ns, dst_ns})


def _expected_contracts_by_route(specs, relations_by_route, edges):
    expected_types = defaultdict(dict)
    expected_calls = defaultdict(dict)
    for spec in specs:
        fwd, rev = project(spec, edges)
        for target_route, proj in (
            (spec["route"], fwd),
            (spec.get("reverse", {}).get("route"), rev),
        ):
            if not target_route or target_route not in relations_by_route:
                continue
            op = proj["operation"]
            if op in {"rename-type", "merge-types"}:
                srcs = tuple(sorted(proj["match"] if isinstance(proj["match"], list) else [proj["match"]]))
                expected_types[target_route][(srcs, proj["result"])] = (spec, proj)
            elif op in {"append-literal", "remove-proven-literal"}:
                key = (proj["owner"], proj["match"], tuple(proj["parameters"]), proj["result"])
                expected_calls[target_route][key] = (spec, proj)
    return expected_types, expected_calls


def check_contract_drift(specs, relations_by_route, edges):
    """
    Detect drift between reviewed contracts, legacy rule tables, and unified-v2 rule sets.
    Returns (checked_records, drift_findings). Any non-empty drift_findings blocks checks.
    """
    specs_by_id = {spec["id"]: spec for spec in specs}
    expected_types_by_route, expected_calls_by_route = _expected_contracts_by_route(
        specs, relations_by_route, edges
    )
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
        route_expected_types = expected_types_by_route.get(route, {})
        route_expected_calls = expected_calls_by_route.get(route, {})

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

            # Missing/stale contract link check against reviewed contracts for this route
            cid = rule.get("contractId")
            expected_match = None
            if rule["kind"] == "TYPE_RENAME" and rule.get("target"):
                actual_sources = tuple(sorted(
                    s["owner"] for s in [rule["source"], *rule.get("additionalSources", ())]
                ))
                expected_match = route_expected_types.get((actual_sources, rule["target"]["owner"]))
            elif rule["kind"] in {"CALL_APPEND_LITERAL", "CALL_REMOVE_LITERAL"} and rule.get("target"):
                src = rule["source"]
                call_key = (
                    src["owner"],
                    src["member"],
                    tuple(src.get("parameters", ())),
                    rule["target"]["member"],
                )
                expected_match = route_expected_calls.get(call_key)

            if expected_match is not None:
                exp_spec, _ = expected_match
                if not cid:
                    add_finding(
                        "MISSING_CONTRACT_LINK",
                        route,
                        f"unified-v2 rule {rid} matches reviewed contract {exp_spec['id']} but omits contractId",
                        contract_id=exp_spec["id"],
                        rule_id=rid,
                        path=path,
                    )
                elif cid != exp_spec["id"] and cid in specs_by_id:
                    add_finding(
                        "STALE_CONTRACT_LINK",
                        route,
                        f"unified-v2 rule {rid} links contract {cid!r}, expected {exp_spec['id']!r}",
                        contract_id=cid,
                        rule_id=rid,
                        path=path,
                    )

            # Structural reversibility and baseline guard checks for TYPE_RENAME rules
            if rule["kind"] == "TYPE_RENAME" and rule.get("target"):
                dst_owner = rule["target"]["owner"]
                src_owners = [s["owner"] for s in [rule["source"], *rule.get("additionalSources", ())]]
                is_parameterized = "<" in dst_owner
                is_generated = dst_owner.startswith(("$C.", "com.modporter.generated."))
                is_merge = len(src_owners) > 1
                is_constrained = any(
                    r["kind"] == "constraints"
                    for s_owner in src_owners
                    for r in rel.types.get(s_owner, [])
                    if r["role"] != "unified-v2"
                )
                if (is_parameterized or is_generated or is_merge or is_constrained) and rule["reversibility"] != "ONE_WAY":
                    add_finding(
                        "REVERSIBILITY_DRIFT",
                        route,
                        f"unified-v2 rule {rid} ({src_owners} -> {dst_owner}) must declare ONE_WAY reversibility, got {rule['reversibility']}",
                        contract_id=cid,
                        rule_id=rid,
                        path=path,
                    )

                guard_set = set(rule["guards"])
                all_owners = [*src_owners, dst_owner]
                if any(is_loader_api_owner(owner) for owner in all_owners) and "LOADER_API" not in guard_set:
                    add_finding(
                        "GUARD_WEAKENING_DRIFT",
                        route,
                        f"unified-v2 rule {rid} references loader API symbol without LOADER_API guard",
                        contract_id=cid,
                        rule_id=rid,
                        path=path,
                    )
                src_ns = rule["source"].get("namespace")
                dst_ns = rule["target"].get("namespace")
                if crosses_mcp_srg_boundary(src_ns, dst_ns) and "SOURCE_NAMESPACE" not in guard_set:
                    add_finding(
                        "GUARD_WEAKENING_DRIFT",
                        route,
                        f"unified-v2 rule {rid} crosses {src_ns} -> {dst_ns} without SOURCE_NAMESPACE guard",
                        contract_id=cid,
                        rule_id=rid,
                        path=path,
                    )

            # Contract-to-unified-v2 alignment check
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

    if spec["kind"] == "ONE_WAY" and rule["reversibility"] != "ONE_WAY":
        fail("REVERSIBILITY_DRIFT",
             f"Contract {cid} is ONE_WAY, but unified-v2 rule {rid} claims {rule['reversibility']}")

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
    if "source-namespace" in rule_guards and "source-namespace" not in proj["requires"]:
        fail("GUARD_WEAKENING_DRIFT",
             f"Contract {cid} omits source-namespace required by unified-v2 rule {rid}")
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


def _matches_fabric_pass_chain(rel, rule, first, intermediate):
    """A composed shadow must name both stages of the one-way Yarn/Official merge."""
    if (first["role"] != KOTLIN_MAP + "curatedCoreTypes"
            or first["route"] != "fabric-1.21.1-to-fabric-26.1.2"
            or rule["reversibility"] != "ONE_WAY" or rule.get("contractId")):
        return False
    owners = [s["owner"] for s in [rule["source"], *rule.get("additionalSources", ())]]
    if len(owners) != 2 or set(owners) != {first["value"][0], intermediate}:
        return False
    second = [r for r in rel.types.get(intermediate, ()) if r["role"] != "unified-v2"]
    if len(second) != 1 or second[0]["role"] != KOTLIN_MAP + "pass2FqnMap":
        return False
    cited = {(e["location"].split("#", 1)[0], e.get("sha256")) for e in rule["evidence"]}
    return (second[0]["value"][1] == rule["target"]["owner"]
            and all((row["path"], row["sha256"]) in cited for row in (first, second[0])))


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
                if legacy_target != unified_target and not _matches_fabric_pass_chain(
                        rel, rule, legacy, legacy_target):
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
