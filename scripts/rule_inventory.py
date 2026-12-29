"""Read backend declarations for review. Never execute the inspected code."""
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re
import subprocess

from components import require, relative

UNIFIED_V2_SCHEMA = "modporter.unified-rules.v2"
UNIFIED_V2_VERSION = 2
UNIFIED_RULE_KINDS = {
    "TYPE_RENAME",
    "MEMBER_RENAME",
    "CALL_APPEND_LITERAL",
    "CALL_REMOVE_LITERAL",
    "CALL_REWRITE",
    "METADATA_MAPPING",
    "RESOURCE_FORMAT",
    "CUSTOM_AST",
}
UNIFIED_REVERSIBILITIES = {"EXACT", "GUARDED", "PAIRED", "ONE_WAY", "UNKNOWN"}
UNIFIED_CONFIDENCES = {"HIGH", "MEDIUM", "LOW"}
UNIFIED_GUARDS = {
    "RESOLVED_OWNER": "resolved-owner",
    "TARGET_SDK": "target-sdk",
    "TYPE_REFERENCE_ONLY": "type-reference-only",
    "SHARED_ENUM_DOMAIN": "shared-enum-domain",
    "SOURCE_NAMESPACE": "source-namespace",
    "LOADER_API": "loader-api",
    "EXACT_OVERLOAD": "exact-overload",
    "ORDINARY_PARAMETER": "ordinary-parameter",
    "PRESERVE_EVALUATION": "preserve-evaluation",
    "PRESERVE_COMMENTS": "preserve-comments",
    "EXACT_TRAILING_LITERAL": "exact-trailing-literal",
    "NON_NULL_RECEIVER": "non-null-receiver",
    "GENERATED_PROVENANCE": "generated-provenance",
}
UNIFIED_REFUSAL_CODES = {
    "SHADOWED_OWNER",
    "MISSING_TARGET_SDK",
    "AMBIGUOUS_TARGET",
    "NON_LOSSLESS_FEATURE",
    "UNSUPPORTED_LOADER_API",
    "EVALUATION_ORDER_UNSAFE",
    "CONFLICTING_RULE",
    "CORRUPT_TABLE",
}
UNIFIED_SEMANTIC_CODE_KINDS = {
    "TYPE_RENAME",
    "MEMBER_RENAME",
    "CALL_APPEND_LITERAL",
    "CALL_REMOVE_LITERAL",
    "CALL_REWRITE",
    "CUSTOM_AST",
}
UNIFIED_COLLISION_TARGET_KINDS = {
    "TYPE_RENAME",
    "MEMBER_RENAME",
    "CALL_APPEND_LITERAL",
    "CALL_REMOVE_LITERAL",
}
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
COORDINATE_RE = re.compile(r"^[a-z0-9-]+@[A-Za-z0-9._+-]+$")


def _non_blank_str(value):
    return isinstance(value, str) and bool(value.strip())


def symbol_signature_key(ref):
    prefix = f"{ref['namespace']}:" if _non_blank_str(ref.get("namespace")) else ""
    owner = ref["owner"] + (".*" if ref.get("wildcard") else "")
    member = ref.get("member")
    if member is not None:
        params = ",".join(ref.get("parameters", ()))
        return f"{prefix}{owner}#{member}({params})"
    return f"{prefix}{owner}"


def _validate_symbol_ref(ref, rule_id, label):
    fields(ref, {"owner"}, {"member", "parameters", "returnType", "namespace", "wildcard"})
    require(_non_blank_str(ref["owner"]), f"[CORRUPT_TABLE] {rule_id}: {label}.owner must be non-blank")
    for opt in ("member", "returnType", "namespace"):
        if ref.get(opt) is not None:
            require(_non_blank_str(ref[opt]), f"[CORRUPT_TABLE] {rule_id}: {label}.{opt} must be non-blank")
    params = ref.get("parameters", [])
    require(isinstance(params, list) and all(_non_blank_str(p) for p in params),
            f"[CORRUPT_TABLE] {rule_id}: {label}.parameters must be non-blank strings")
    wildcard = ref.get("wildcard", False)
    require(isinstance(wildcard, bool), f"[CORRUPT_TABLE] {rule_id}: {label}.wildcard must be bool")
    if wildcard:
        require(ref.get("member") is None, f"[CORRUPT_TABLE] {rule_id}: {label} wildcard cannot specify member")


def validate_unified_v2(value):
    """Strictly validate a unified-v2 rule set document. Rejects unknown fields and collisions."""
    fields(value, {"schema", "schemaVersion", "id", "routeId", "from", "to", "packId", "rules"})
    require(value["schema"] == UNIFIED_V2_SCHEMA,
            f"[CORRUPT_TABLE] Expected schema {UNIFIED_V2_SCHEMA}, got {value['schema']!r}")
    require(type(value["schemaVersion"]) is int and value["schemaVersion"] == UNIFIED_V2_VERSION,
            f"[CORRUPT_TABLE] Expected schemaVersion {UNIFIED_V2_VERSION}, got {value['schemaVersion']!r}")
    for key in ("id", "routeId", "packId"):
        require(_non_blank_str(value[key]), f"[CORRUPT_TABLE] Rule set {key} must be non-blank")
    for key in ("from", "to"):
        require(_non_blank_str(value[key]) and COORDINATE_RE.fullmatch(value[key]),
                f"[CORRUPT_TABLE] Invalid PlatformCoordinate for {key}: {value[key]!r}")
    require(value["from"] != value["to"],
            f"[CORRUPT_TABLE] Rule set endpoints must differ: {value['from']} -> {value['to']}")
    rules = value["rules"]
    require(isinstance(rules, list) and len(rules) > 0,
            f"[CORRUPT_TABLE] Rule set {value['id']} must declare at least one rule")

    seen_ids = set()
    source_owners = {}
    target_owners = {}

    for i, rule in enumerate(rules):
        require(isinstance(rule, dict), f"[CORRUPT_TABLE] Rule at /rules/{i} must be a JSON object")
        fields(
            rule,
            {"id", "kind", "reversibility", "source", "guards", "refusalPolicies", "evidence", "description"},
            {"contractId", "priority", "confidence", "additionalSources", "target", "literal",
             "rewriteTemplate", "reverseRuleId", "reverseRefusalReason"},
        )
        rid = rule["id"]
        require(_non_blank_str(rid), f"[CORRUPT_TABLE] Rule at /rules/{i} has blank id")
        require(rid not in seen_ids, f"[CONFLICTING_RULE] Duplicate rule id {rid!r} in {value['id']}")
        seen_ids.add(rid)

        kind = rule["kind"]
        rev = rule["reversibility"]
        require(kind in UNIFIED_RULE_KINDS, f"[CORRUPT_TABLE] {rid}: unknown RuleKind {kind!r}")
        require(rev in UNIFIED_REVERSIBILITIES, f"[CORRUPT_TABLE] {rid}: unknown Reversibility {rev!r}")
        require(_non_blank_str(rule["description"]), f"[CORRUPT_TABLE] {rid}: description must be non-blank")
        if "priority" in rule:
            require(type(rule["priority"]) is int, f"[CORRUPT_TABLE] {rid}: priority must be int")
        if "confidence" in rule:
            require(rule["confidence"] in UNIFIED_CONFIDENCES,
                    f"[CORRUPT_TABLE] {rid}: unknown confidence {rule['confidence']!r}")
        for opt in ("contractId", "reverseRuleId"):
            if rule.get(opt) is not None:
                require(_non_blank_str(rule[opt]), f"[CORRUPT_TABLE] {rid}: {opt} must be non-blank")

        _validate_symbol_ref(rule["source"], rid, "source")
        additional = rule.get("additionalSources", [])
        require(isinstance(additional, list), f"[CORRUPT_TABLE] {rid}: additionalSources must be a list")
        for idx, extra in enumerate(additional):
            _validate_symbol_ref(extra, rid, f"additionalSources[{idx}]")
        target = rule.get("target")
        if target is not None:
            _validate_symbol_ref(target, rid, "target")

        evidence = rule["evidence"]
        require(isinstance(evidence, list) and len(evidence) > 0,
                f"[CORRUPT_TABLE] {rid}: evidence must be non-empty")
        for idx, ev in enumerate(evidence):
            fields(ev, {"kind", "location"}, {"sha256", "note"})
            require(_non_blank_str(ev["kind"]) and _non_blank_str(ev["location"]),
                    f"[CORRUPT_TABLE] {rid}: evidence[{idx}] kind and location must be non-blank")
            if ev.get("sha256") is not None:
                require(isinstance(ev["sha256"], str) and SHA256_RE.fullmatch(ev["sha256"]),
                        f"[CORRUPT_TABLE] {rid}: evidence[{idx}] sha256 must be 64 lowercase hex chars")

        guards = rule["guards"]
        require(isinstance(guards, list) and len(guards) > 0 and len(set(guards)) == len(guards)
                and all(isinstance(g, str) and g in UNIFIED_GUARDS for g in guards),
                f"[CORRUPT_TABLE] {rid}: guards must be non-empty unique GuardType names")
        guard_set = set(guards)
        if kind in UNIFIED_SEMANTIC_CODE_KINDS:
            require({"RESOLVED_OWNER", "TARGET_SDK"} <= guard_set,
                    f"[CORRUPT_TABLE] {rid}: {kind} requires RESOLVED_OWNER and TARGET_SDK guards")

        policies = rule["refusalPolicies"]
        require(isinstance(policies, dict) and len(policies) > 0
                and all(k in UNIFIED_REFUSAL_CODES and _non_blank_str(v) for k, v in policies.items()),
                f"[CORRUPT_TABLE] {rid}: refusalPolicies must map RefusalCode to non-blank strings")
        if kind in UNIFIED_SEMANTIC_CODE_KINDS:
            require({"SHADOWED_OWNER", "MISSING_TARGET_SDK"} <= policies.keys(),
                    f"[CORRUPT_TABLE] {rid}: {kind} requires SHADOWED_OWNER and MISSING_TARGET_SDK refusalPolicies")

        if additional:
            require(rev == "ONE_WAY",
                    f"[AMBIGUOUS_TARGET] {rid}: multi-source rule must declare reversibility ONE_WAY")
        if rev in {"ONE_WAY", "UNKNOWN"}:
            require(_non_blank_str(rule.get("reverseRefusalReason")),
                    f"[CORRUPT_TABLE] {rid}: {rev} rule requires non-blank reverseRefusalReason")
        if rev in {"EXACT", "GUARDED"} and target is not None and target["owner"].startswith(
                ("$C.", "com.modporter.generated.")):
            raise ValueError(f"[NON_LOSSLESS_FEATURE] {rid}: generated target {target['owner']} cannot be {rev}")

        literal = rule.get("literal")
        if literal is not None:
            fields(literal, {"type", "value"})
            require(_non_blank_str(literal["type"]) and isinstance(literal["value"], str),
                    f"[CORRUPT_TABLE] {rid}: invalid literal")

        if kind == "TYPE_RENAME":
            require(target is not None and rule["source"].get("member") is None
                    and all(e.get("member") is None for e in additional)
                    and target.get("member") is None
                    and bool(rule["source"].get("wildcard", False)) == bool(target.get("wildcard", False))
                    and literal is None,
                    f"[CORRUPT_TABLE] {rid}: invalid TYPE_RENAME shape")
            require("AMBIGUOUS_TARGET" in policies,
                    f"[CORRUPT_TABLE] {rid}: TYPE_RENAME requires AMBIGUOUS_TARGET refusal policy")
            if rev in {"EXACT", "GUARDED"}:
                require("TYPE_REFERENCE_ONLY" in guard_set,
                        f"[CORRUPT_TABLE] {rid}: reversible TYPE_RENAME requires TYPE_REFERENCE_ONLY guard")
        elif kind == "MEMBER_RENAME":
            require(target is not None and _non_blank_str(rule["source"].get("member"))
                    and _non_blank_str(target.get("member")) and literal is None,
                    f"[CORRUPT_TABLE] {rid}: invalid MEMBER_RENAME shape")
            require("AMBIGUOUS_TARGET" in policies,
                    f"[CORRUPT_TABLE] {rid}: MEMBER_RENAME requires AMBIGUOUS_TARGET refusal policy")
        elif kind == "CALL_APPEND_LITERAL":
            require(target is not None and _non_blank_str(rule["source"].get("member"))
                    and _non_blank_str(target.get("member")) and literal is not None,
                    f"[CORRUPT_TABLE] {rid}: invalid CALL_APPEND_LITERAL shape")
            src_params = rule["source"].get("parameters", [])
            dst_params = target.get("parameters", [])
            require(dst_params == src_params + [literal["type"]],
                    f"[CORRUPT_TABLE] {rid}: CALL_APPEND_LITERAL target parameters mismatch")
            require({"EXACT_OVERLOAD", "PRESERVE_EVALUATION", "PRESERVE_COMMENTS"} <= guard_set
                    and "EVALUATION_ORDER_UNSAFE" in policies,
                    f"[CORRUPT_TABLE] {rid}: incomplete CALL_APPEND_LITERAL guards or refusalPolicies")
        elif kind == "CALL_REMOVE_LITERAL":
            require(target is not None and _non_blank_str(rule["source"].get("member"))
                    and _non_blank_str(target.get("member")) and literal is not None,
                    f"[CORRUPT_TABLE] {rid}: invalid CALL_REMOVE_LITERAL shape")
            src_params = rule["source"].get("parameters", [])
            dst_params = target.get("parameters", [])
            require(src_params == dst_params + [literal["type"]],
                    f"[CORRUPT_TABLE] {rid}: CALL_REMOVE_LITERAL source parameters mismatch")
            require({"EXACT_OVERLOAD", "EXACT_TRAILING_LITERAL", "PRESERVE_EVALUATION", "PRESERVE_COMMENTS"}
                    <= guard_set and "EVALUATION_ORDER_UNSAFE" in policies,
                    f"[CORRUPT_TABLE] {rid}: incomplete CALL_REMOVE_LITERAL guards or refusalPolicies")
        elif kind == "CALL_REWRITE":
            require(_non_blank_str(rule["source"].get("member")) and _non_blank_str(rule.get("rewriteTemplate"))
                    and "PRESERVE_EVALUATION" in guard_set,
                    f"[CORRUPT_TABLE] {rid}: invalid CALL_REWRITE shape")
        else:
            require(target is not None or _non_blank_str(rule.get("rewriteTemplate")),
                    f"[CORRUPT_TABLE] {rid}: {kind} requires target or rewriteTemplate")

        local_sources = set()
        for src in [rule["source"], *additional]:
            sig = symbol_signature_key(src)
            require(sig not in local_sources, f"[CONFLICTING_RULE] {rid}: duplicate source {sig}")
            local_sources.add(sig)
            skey = (kind, sig)
            require(skey not in source_owners,
                    f"[CONFLICTING_RULE] Competing rules {source_owners.get(skey)} and {rid} on {kind} {sig}")
            source_owners[skey] = rid

        if kind in UNIFIED_COLLISION_TARGET_KINDS and target is not None:
            dsig = symbol_signature_key(target)
            tkey = (kind, dsig)
            require(tkey not in target_owners,
                    f"[AMBIGUOUS_TARGET] Colliding target {dsig} across {target_owners.get(tkey)} and {rid}")
            target_owners[tkey] = rid

    return value


def unified_v2_records(name, value):
    validate_unified_v2(value)
    meta = {k: value[k] for k in ("id", "routeId", "from", "to", "packId")}
    for i, rule in enumerate(value["rules"]):
        kind = rule["kind"]
        target = rule.get("target")
        if kind == "TYPE_RENAME":
            if target and target["owner"].startswith(("$C.", "com.modporter.generated.")):
                inv_kind = "generated-helper"
            elif rule.get("additionalSources"):
                inv_kind = "collision"
            else:
                inv_kind = "candidate"
        elif kind in {"CALL_APPEND_LITERAL", "CALL_REMOVE_LITERAL", "CALL_REWRITE"}:
            inv_kind = "method"
        elif kind == "MEMBER_RENAME":
            inv_kind = "method" if ("parameters" in rule["source"] or rule["source"].get("returnType")) else "field"
        else:
            inv_kind = kind.lower()
        yield f"/rules/{i}", inv_kind, {**rule, "_ruleSet": meta}


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON key {key}")
        result[key] = value
    return result


def read_json(data):
    return json.loads(data, object_pairs_hook=unique)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def fields(obj, required, optional=()):
    require(isinstance(obj, dict) and set(required) <= obj.keys() <= set(required) | set(optional),
            f"Expected {required} with optional {optional}, got {list(obj) if isinstance(obj, dict) else obj!r}")


def declarations(root, folder):
    for path in sorted((root / "docs/rules" / folder).glob("*.json")):
        record = read_json(path.read_bytes())
        require(record["id"] == path.stem, f"ID does not match {path.name}")
        yield record


def snapshot_files(root, rev, prefixes):
    """Use Git objects, never checkout an active developer's branch or run its build."""
    require(re.fullmatch("[0-9a-f]{40}", rev), f"Expected pinned commit, got {rev}")
    for prefix in prefixes:
        require(re.fullmatch("[a-zA-Z0-9_./-]+", relative(prefix)), f"Invalid source root {prefix}")

    def git(*args, data=None):
        return subprocess.check_output(["git", "-C", str(root), *args], input=data)

    names = {}
    for line in git("ls-tree", "-rz", rev, "--", *prefixes).split(b"\0"):
        if line:
            meta, name = line.split(b"\t", 1)
            mode, kind, blob = meta.split()
            name = name.decode()
            if kind == b"blob" and mode in (b"100644", b"100755") and name.endswith(
                    (".java", ".kt", ".ktfrag", ".py", ".rules", ".json", ".tsv", ".tsv.gz")):
                names[name] = blob
    batch = git("cat-file", "--batch", data=b"".join(b + b"\n" for b in names.values()))
    pos = 0
    for name, expected in names.items():
        end = batch.index(b"\n", pos)
        blob, kind, size = batch[pos:end].split()
        require(blob == expected and kind == b"blob", f"Unexpected Git object for {name}")
        pos = end + 1
        yield name, batch[pos:pos + int(size)]
        pos += int(size) + 1


def table_data(name, data):
    """One known historical separator is missing. Pin the input; never guess at other syntax."""
    if name == "text-replacements.json" and digest(data) == "34b74cfa47ccdc896bc76cb8684bbf29f156aef7f195080421fe10578b8d7b6b":
        old = b'"DeferredRegister.create(Registries.BIOME,"\n'
        require(data.count(old) == 1, "Legacy reader parity check failed")
        data = data.replace(old, old[:-1] + b",\n")
    return read_json(data)


def json_records(name, value):
    # Keep all origins, including many-to-one targets and unrecognized metadata.
    if name == "api-types.json":
        for key in ("types", "methods", "fields"):
            require(isinstance(value.get(key), list), f"Missing {key} in {name}")
        counts = Counter(row["to"] for row in value["types"])
        for i, row in enumerate(value["types"]):
            if row["to"].startswith("com.modporter.generated."):
                kind = "generated-helper"
            elif counts[row["to"]] > 1:
                kind = "collision"
            elif (row.keys() - {"from", "to", "targetSource", "targetSourceSha256", "verifiedInBothSdks"}) or (
                    "verifiedInBothSdks" in row and row["verifiedInBothSdks"] != "true"):
                kind = "constraints"
            else:
                kind = "candidate"
            yield f"/types/{i}", kind, row
        for key in ("methods", "fields"):
            for i, row in enumerate(value[key]):
                yield f"/{key}/{i}", key[:-1], row
        return
    if not isinstance(value, dict):
        value = {"": value}
    for key, items in value.items():
        prefix = "/" + key.replace("~", "~0").replace("/", "~1") if key else ""
        if isinstance(items, list):
            for i, item in enumerate(items):
                yield f"{prefix}/{i}", "record", item
        else:
            yield prefix, "record", items


FML_OWNERS = "fml-public-owners-1710-to-189.txt"
KOTLIN_MAP = "kotlin-type-map:"
KOTLIN_FQN = r"[A-Za-z_]\w*(?:(?:[.]|\\\$)[A-Za-z_]\w*)+"
KOTLIN_MAP_END = re.compile(r"\s*(?:;\s*)?(?:\Z|})")
KOTLIN_DECLARATION = re.compile(r"(?:val|var|fun|class|interface|object|typealias)\b")
KOTLIN_MODIFIER = re.compile(
    r"(?:private|public|internal|protected|const|override|lateinit|open|final|abstract|"
    r"inline|suspend|operator|infix|tailrec|external|data|sealed|enum|annotation|inner|companion)\s+"
)
KOTLIN_ANNOTATION = re.compile(r"@(?:\w+:\s*)?\w+(?:\.\w+)*\s*")


def _kotlin_map_ends(suffix):
    # Even a semicolon may precede a custom getter. Require EOF, a closing
    # brace or a new declaration, looking past modifiers and annotations.
    if KOTLIN_MAP_END.match(suffix):
        return True
    separator = re.match(r"(?:\s*;|[ \t]*\n)\s*", suffix)
    if not separator:
        return False
    rest = suffix[separator.end():]
    while True:
        if modifier := KOTLIN_MODIFIER.match(rest):
            rest = rest[modifier.end():]
            continue
        annotation = KOTLIN_ANNOTATION.match(rest)
        if not annotation:
            return bool(KOTLIN_DECLARATION.match(rest))
        rest = rest[annotation.end():]
        if rest.startswith("("):
            # Comments and non-FQN literals have already been masked.
            depth = 0
            for i, ch in enumerate(rest):
                depth += (ch == "(") - (ch == ")")
                if depth == 0:
                    rest = rest[i + 1:].lstrip()
                    break
            else:
                return False


def _kotlin_map_code(path, text):
    """Keep code and simple FQN literals, preserving line numbers for evidence."""
    literal = re.compile(rf'"{KOTLIN_FQN}"')
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    code = []
    stack = []
    i = 0
    while i < len(text):
        state = stack[-1] if stack else None
        ch = text[i]
        width = 1
        if state == "/*":
            if text.startswith("/*", i):
                stack.append("/*")
                width = 2
            elif text.startswith("*/", i):
                stack.pop()
                width = 2
        elif state in ('"', '"""', "'", "`"):
            if text.startswith(state, i):
                stack.pop()
                width = len(state)
                if state == '"""':
                    while text.startswith('"', i + width):
                        width += 1
            elif state in ('"', "'") and ch == "\\":
                width = 2
            elif state in ('"', '"""') and text.startswith("${", i):
                # Nested strings in a template expression cannot close its outer string.
                stack.append("{")
                width = 2
            elif ch == "\n" and state != '"""':
                raise ValueError(f"Unterminated Kotlin literal in {path}")
        elif text.startswith("//", i):
            end = text.find("\n", i)
            i = len(text) if end == -1 else end
            continue
        elif text.startswith("/*", i):
            stack.append("/*")
            width = 2
            code.append(" ")
        elif ch in ('"', "'", "`"):
            match = literal.match(text, i) if not stack and ch == '"' else None
            if match:
                code.append(match.group())
                i = match.end()
                continue
            delimiter = '"""' if text.startswith('"""', i) else ch
            stack.append(delimiter)
            width = len(delimiter)
            if not state:
                code.append("?")  # An unsupported literal must not vanish from a map row.
        elif state == "{":
            if ch == "{":
                stack.append("{")
            elif ch == "}":
                stack.pop()
        elif ch != "\n":
            code.append(ch)
        if ch == "\n":
            code.append(ch)
        i += width
    require(not stack, f"Unterminated Kotlin comment or literal in {path}")
    return "".join(code)


def kotlin_type_pairs(path, text, variable):
    """Read only the named, literal FQN map. Never interpret Kotlin expressions."""
    code = _kotlin_map_code(path, text)
    lines = code.split("\n")
    declarations = re.findall(r"\b(?:val|var)\s+" + re.escape(variable) + r"\b", code)
    start = re.compile(r"\s*(?:private )?val " + re.escape(variable) + r" = (?:mapOf|linkedMapOf)\(")
    starts = [i for i, line in enumerate(lines) if start.fullmatch(line.rstrip())]
    require(len(declarations) == len(starts) == 1, f"Missing or ambiguous type map {path}/{variable}")
    pair = re.compile(rf'\s*"({KOTLIN_FQN})" to "({KOTLIN_FQN})",\s*')
    seen = set()
    rows = []
    for i in range(starts[0] + 1, len(lines)):
        line = lines[i].strip()
        if not line:
            continue
        if line.startswith(")"):
            require(seen, f"Empty type map {path}/{variable}")
            suffix = "\n".join(lines[i:]).lstrip()[1:]
            require(_kotlin_map_ends(suffix), f"Computed type map {path}/{variable} at line {i + 1}")
            yield from rows
            return
        match = pair.fullmatch(lines[i])
        require(match, f"Unsupported type map row at {path}:{i + 1}")
        src, dst = (v.replace("\\$", "$") for v in match.groups())
        require(src not in seen, f"Duplicate type map key {src} at {path}:{i + 1}")
        seen.add(src)
        rows.append((str(i + 1), "type-pairs", [src, dst]))
    raise ValueError(f"Unterminated type map {path}/{variable}")


def records(path, data, role):
    """Keep typed rule bodies, ordered rows and raw locations. Index files are not rules."""
    name = Path(path).name
    if name.endswith(".gz"):
        data = gzip.decompress(data)
        name = name[:-3]
    if role == "fml-owners":
        require(name == FML_OWNERS, f"Wrong FML owner inventory: {path}")
        for i, line in enumerate(data.decode("utf-8-sig").splitlines(), 1):
            if not line.strip() or line.startswith("#"):
                continue
            require(re.fullmatch(r"[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*(?:\.\*)?", line),
                    f"Invalid FML owner at {path}:{i}")
            if line.endswith(".*"):
                yield str(i), "package", line
            else:
                yield str(i), "type-pairs", ["cpw.mods.fml." + line, "net.minecraftforge.fml." + line]
    elif name.endswith(".json"):
        parsed = table_data(name, data)
        if role == "unified-v2":
            yield from unified_v2_records(name, parsed)
        else:
            yield from json_records(name, parsed)
    elif name.endswith(".tsv"):
        for i, line in enumerate(data.decode("utf-8-sig").splitlines(), 1):
            if line.strip() and not line.startswith("#"):
                row = line.split("\t")
                require(len(row) >= 2 and row[0], f"Invalid TSV at {path}:{i}")
                yield str(i), role, row
    elif name.endswith(".rules"):
        lines = data.decode("utf-8-sig").splitlines()
        starts = [i for i, line in enumerate(lines) if line.startswith("== ")]
        require(starts and all(not line.strip() or line.startswith("#") for line in lines[:starts[0]]),
                f"Unrecognized DSL preamble in {path}")
        for start, end in zip(starts, starts[1:] + [len(lines)]):
            body = [line for line in lines[start + 1:end] if not line.startswith("#")]
            require(lines[start][3:].strip(), f"Empty rule header at {path}:{start + 1}")
            yield str(start + 1), "dsl", {"header": lines[start][3:], "body": "\n".join(body).strip()}
    elif name.endswith((".kt", ".java", ".ktfrag", ".py")):
        text = data.decode("utf-8-sig")
        if role.startswith(KOTLIN_MAP):
            yield from kotlin_type_pairs(path, text, role[len(KOTLIN_MAP):])
        # A source location is a search aid, not proof a method is called or reversible.
        yield "file", "code", name
        for i, line in enumerate(text.splitlines(), 1):
            if re.search(r'\b(?:fun|def|class|object|interface|record|enum)\s+[\w$]+'
                         r'|\b(?:private|public|static|protected)\s+.*\('
                         r'|\b(?:\w*RULE_ID|ruleId|registeredRuleIds)\b|[.]acceptFallback\s*\(', line):
                yield str(i), "symbol", line.strip()[:320]
            # Visitors frequently name the API only inside an AST comparison or
            # edit template. Preserve such tokens separately from declarations.
            literals = re.findall(r'"([a-zA-Z_$][\w$.#-]*)"', line)
            if literals:
                yield str(i), "literal", literals
    else:
        yield "file", "asset", name


def backend_files(root, folder):
    base = root / folder / "src/main"
    require(base.is_dir(), f"Missing source root {base}")
    for file in sorted(base.rglob("*"), key=lambda f: f.as_posix()):
        require(not file.is_symlink(), f"Unexpected symlink {file}")
        if file.is_file():
            yield file.relative_to(root).as_posix(), file.read_bytes()


def inventory(files, route, tables, snapshot="working-tree"):
    seen = set()
    for path, data in files:
        name = Path(path).name
        role = tables.get(name, "unclassified")
        if name in tables:
            require(name not in seen, f"Ambiguous input {name}")
            seen.add(name)
        sha = digest(data)
        for location, kind, value in records(path, data, role):
            yield {"route": route, "snapshot": snapshot, "path": path, "sha256": sha,
                   "location": location, "role": role, "kind": kind, "value": value}
    require(set(tables) == seen, f"Missing tables on {route}: {sorted(tables.keys() - seen)}")
