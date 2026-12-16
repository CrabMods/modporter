"""Version-bound, review-only relations. No production dispatch or file rewrites."""
from collections import defaultdict
from pathlib import Path
import json

from components import require
from rule_inventory import fields


def type_pair(role, kind, value):
    if role == "api" and kind in {"candidate", "collision", "constraints", "generated-helper"}:
        return value["from"], value["to"]
    if role == "type-pairs":
        require(len(value) == 2, f"Expected a type pair: {value}")
        return tuple(value)
    if role == "class-names":
        return value["forgeClass"], value["neoForgeClass"]
    if role == "dsl" and value["header"].startswith("type "):
        return value["header"].split(" ", 1)[1], value["body"]


def member_pair(item):
    """Expose declared names, not inferred descriptor or overload equivalence."""
    role, row = item["role"], item["value"]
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

    def observe(self, item):
        role, kind, value = item["role"], item["kind"], item["value"]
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
        if op == "append-literal":
            signature = (spec["owner"], spec["from"], tuple(spec["parameters"]))
            matches = self.calls.get(signature, [])
            require(len(matches) == 1, f"{key}: expected one source signature")
            call = matches[0]["value"]
            require(call.keys() <= {"owner", "name", "parameters", "targetName", "appendArguments",
                                    "targetSource", "targetSourceSha256"}
                    and call["targetName"] == spec["to"]
                    and call["appendArguments"] == [json.dumps(spec["literal"]["value"])],
                    f"{key}: changed call shape or default")
        else:
            sources = spec["from"] if op == "merge-types" else [spec["from"]]
            matches = [row for source in sources for row in self.types.get(source, [])]
            require(sorted(self.origins.get(spec["to"], [])) == sorted(sources)
                    and len(matches) == len(sources)
                    and all(type_pair(x["role"], x["kind"], x["value"])[1] == spec["to"] for x in matches),
                    f"{key}: missing, changed or ambiguous type mapping")
            if op == "rename-type":
                require(matches[0]["kind"] not in {"generated-helper", "constraints", "collision"}
                        and not spec["to"].startswith(("$C.", "com.modporter.generated.")),
                        f"{key}: unsupported type projection")
        require(all(Path(x["path"]).name == spec["table"] for x in matches), f"{key}: wrong table")
        return [{k: row[k] for k in ("path", "location", "sha256")} for row in matches]


COMMON = {"id", "route", "kind", "operation", "table", "from", "to", "requires", "reject"}
GUARDS = {"resolved-owner", "target-sdk", "type-reference-only", "shared-enum-domain",
          "source-namespace", "loader-api", "exact-overload", "ordinary-parameter",
          "preserve-evaluation", "preserve-comments"}
REJECTIONS = {"shadowed-owner", "missing-target", "ambiguous-target", "nonempty-default",
              "side-effect", "method-reference"}


def valid_names(items):
    return isinstance(items, list) and all(isinstance(x, str) and x.strip() for x in items)


def validate(spec, edges):
    key = spec["id"]
    op = spec["operation"]
    require(op in {"rename-type", "append-literal", "merge-types"}, f"{key}: unknown operation")
    fields(spec, COMMON | ({"literal", "parameters", "owner"} if op == "append-literal" else set()),
           {"reverse"} if op != "merge-types" else set())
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
            require(valid_names(spec["from"]) and len(set(spec["from"])) == len(spec["from"]) > 1,
                    f"{key}: expected several distinct types")
        else:
            require("type-reference-only" in spec["requires"], f"{key}: no member inference")
    edge = edges[spec["route"]]
    if "reverse" in spec:
        rev = spec["reverse"]
        fields(rev, {"route", "source", "evidence"})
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
    if not all(proven.get(name) is True for name in projection["requires"]):
        return "REJECT"
    if projection["operation"] == "remove-proven-literal" and trailing_literal != projection["literal"]:
        return "REJECT"
    return "MATCH"
