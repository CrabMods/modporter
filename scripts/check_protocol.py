"""Option 1. Audit the pipeline boundary without prescribing a backend rule engine."""
from collections import Counter
import json
from pathlib import Path
import re
import sys

from components import Catalog, require
from rule_inventory import fields, read_json, validate_unified_v2
from rules import LEGACY, check_descriptor

ROOT = Path(__file__).resolve().parents[1]
TIERS = ("LEGACY", "SHADOW_ONLY", "LIVE_UNIFIED")
SHARED_COMPONENTS = {"GradleDslParser", "UnifiedRulePassAdapter"}
FORMATS = (".java", ".json", ".kt", ".ktfrag", ".rules", ".tsv", ".tsv.gz")
SCHEMA = "modporter.protocol-baseline.v1"
SOURCE = {".kt", ".ktfrag", ".java"}
# Keep offsets so that resource and registration literals can be checked in the original.
LEXEME = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/')
FALLBACK = re.compile(r'\b(?:acceptFallback|RuleFallback)\s*(?:\(|\{)|::\s*(?:acceptFallback|RuleFallback)\b')
DECLARATION = re.compile(r'^(?:(?:internal|abstract|private|public|open|final|data|sealed)\s+)*'
                         r'(?:class|object)\s+(\w+)', re.M)
PASS = re.compile(r'\boverride\s+fun\s+apply\s*\(\s*\w+\s*:\s*Path\b|\bPassResult\s+apply\s*\('
                  r'|(?:\:\s*|\bimplements\s+)(?:\w+\.)*(?:Pass|ProjectScopedPass|OutcomeGatePass|PlannedChangesAwarePass)\s*[{,]')
REGISTRATION = re.compile(r'\boverride\s+(?:val|var)\s+registeredRuleIds\b|\bgetRegisteredRuleIds\s*\(\s*\)\s*\{')
PARSER = re.compile(r'\bGradleDslParser\s*\.\s*parse\s*\(')
SCANNER = re.compile(r'\b(?:Regex|toRegex|Pattern\s*\.\s*compile)\s*\(|\b(?:scan|tokenize|lex|parse)\w*Gradle\w*\s*\(')
HOST = re.compile(r'(?i)(?:\b[a-z]:[\\/]|\\\\[^\\]+\\|/(?:home|Users|var/lib|tmp|mnt|opt|private|root)/)')
BAD_INPUT = (ValueError, TypeError, KeyError, OSError, UnicodeError, AttributeError)


def read(path):
    return read_json(path.read_bytes())


def mask(text):
    def blank(match):
        token = match[0]
        marker = " " if token.startswith("/") else "@"
        return marker + re.sub(r"[^\n]", " ", token[1:])
    return LEXEME.sub(blank, text)


def literal_registrations(sources):
    """Collect only direct literal declarations. Runtime checks cover calculated ID sets."""
    for text, code in sources.values():
        for decl in re.finditer(r'\boverride\s+val\s+registeredRuleIds\b[^=\n]*=\s*setOf\s*\(', code):
            end = code.find(")", decl.end())
            for token in LEXEME.finditer(text, decl.end(), end):
                if token[0].startswith('"') and "$" not in token[0]:
                    yield token[0][1:-1]


def unregistered_passes(code):
    """Check each top-level class separately, including multiple passes sharing one file."""
    declarations = list(DECLARATION.finditer(code))
    boundaries = [d.start() for d in declarations] + [len(code)]
    for index, decl in enumerate(declarations):
        scope = code[decl.start():boundaries[index + 1]]
        if PASS.search(scope) and (not REGISTRATION.search(scope) or re.search(
                r'\bregisteredRuleIds\b[^=\n]*=\s*(?:emptySet\s*(?:<[^>]+>)?\s*\(|setOf\s*\(\s*\))', scope)):
            yield decl[1]
    if PASS.search(code[:boundaries[0]]) and not REGISTRATION.search(code[:boundaries[0]]):
        yield "anonymous"


def safe(value):
    if isinstance(value, str):
        return not HOST.search(value)
    if isinstance(value, list):
        return all(map(safe, value))
    if isinstance(value, dict):
        return all(safe(k) and safe(v) for k, v in value.items())
    return True


def baseline(root):
    doc = read(root / "docs/rules/protocol-baseline.json")
    fields(doc, {"schema", "routes"})
    require(doc["schema"] == SCHEMA and isinstance(doc["routes"], dict) and safe(doc), "invalid baseline")
    for item in doc["routes"].values():
        fields(item, {"informational", "adopted", "missingRegistrations", "fallbacks"})
        info = item["informational"]
        fields(info, {"tier", "formats"})
        require(info["tier"] in TIERS and isinstance(info["formats"], list)
                and set(info["formats"]) <= set(FORMATS), "invalid internal format inventory")
        for key in ("adopted", "missingRegistrations", "fallbacks"):
            values = item[key]
            require(isinstance(values, list) and all(isinstance(v, str) and v for v in values)
                    and values == sorted(set(values)), "invalid exception list")
        require(set(item["fallbacks"]) <= {"legacy-enchantment-post-hurt"}, "unknown fallback")
        require(set(item["adopted"]) <= SHARED_COMPONENTS, "unknown shared component")
        require(info["tier"] != "LIVE_UNIFIED" or "UnifiedRulePassAdapter" in item["adopted"],
                "live adoption must be protected")
    return doc["routes"]


def scan(root, main):
    sources, missing, scanners, fallbacks, errors = {}, [], [], [], []
    formats = set()
    shared = False
    for path in sorted(main.rglob("*")):
        if not path.is_file():
            continue
        if path.name.endswith(FORMATS):
            formats.add(".tsv.gz" if path.name.endswith(".tsv.gz") else path.suffix)
        if path.suffix not in SOURCE:
            continue
        text = path.read_text(encoding="utf-8-sig")
        code = mask(text)
        sources[path] = (text, code)
        rel = path.relative_to(main).as_posix()
        for match in FALLBACK.finditer(code):
            line = text[text.rfind("\n", 0, match.start()) + 1:].splitlines()[0].strip()
            if not fallbacks and (path.relative_to(root).as_posix(), line) == LEGACY:
                fallbacks.append("legacy-enchantment-post-hurt")
            else:
                errors.append(f"unauthorized fallback in {rel} at line {text.count(chr(10), 0, match.start()) + 1}")
        missing.extend(f"{rel}#{name}" for name in unregistered_passes(code))
        shared |= bool(PARSER.search(code))
        if (re.search(r'Gradle|Build(?:System)?Pass', path.stem, re.I)
                or re.search(r'(?:build|settings)\.gradle|\b(?:scan|tokenize|parse)\w*Gradle', text)):
            if SCANNER.search(code):
                scanners.append(rel)
    gradle = "BESPOKE" if scanners else "SHARED" if shared else "UNVERIFIED"
    return sources, sorted(missing), sorted(scanners), shared, gradle, fallbacks, errors, sorted(formats)


def binding(provider, resource):
    """Require the documented direct provider binding. A loader import or a shadow test is insufficient."""
    text, code = provider
    create = re.search(r'\b(?:override\s+fun|List<Pass>)\s+create\s*\(', code)
    if not create:
        return False
    # Only inspect the provider factory, not a second method in the same file.
    end = re.search(r'\bfun\s+\w+\s*\(|\bclass\s+\w+', code[create.end():])
    limit = create.end() + end.start() if end else len(code)
    body = code[create.end():limit]
    for call in re.finditer(r'\b(?:val|var|UnifiedRuleSet)\s+(\w+)\s*=\s*UnifiedRuleLoader\s*\.\s*loadResource\s*\(', body):
        literal = text[create.end() + call.end():limit].lstrip()
        if not literal.startswith((f'"/{resource}"', f'"{resource}"')):
            continue
        if re.search(r'\breturn\s+listOf(?:<Pass>)?\s*\([^;{}]*?\bUnifiedRulePassAdapter\s*\([^;{}]*?\bruleSet\s*=\s*' +
                     re.escape(call[1]) + r'\s*[,)]', body[call.end():]):
            return True
    return False


def audit_route(root, catalog, key, floor, seen):
    edge = catalog.routes[key]
    main = root / catalog.owners[key] / "src/main"
    spec = read(root / "docs/rules/pipelines" / (key + ".json"))
    check_descriptor(spec)
    require(safe(spec) and spec["id"] == key and spec["packs"] == edge["rulePacks"] and spec["packs"],
            "registration mismatch")
    sources, missing, scanners, shared, gradle, fallbacks, errors, formats = scan(root, main)
    names = Counter(path.name for path in sources)
    if any(names[name] != 1 for name in spec["directionSpecific"]):
        errors.append("missing or ambiguous directional implementation")
    providers = {}
    for pack in spec["packs"]:
        stem = catalog.providers[pack].replace(".", "/")
        files = [main / lang / (stem + ext) for lang, ext in (("kotlin", ".kt"), ("java", ".java"))]
        found = [sources[p] for p in files if p in sources]
        require(len(found) == 1, "missing provider")
        providers[pack] = found[0]

    doc = root / "docs/rules/unified" / (key + ".unified-v2.json")
    documents = [doc] if doc.is_file() else []
    resources = main / "resources"
    live = sorted(resources.rglob("*.unified-v2.json"))
    declared = {name for name, role in spec["tables"].items() if role == "unified-v2"}
    if declared != {path.name for path in live}:
        errors.append("unified resource inventory mismatch")
    documents.extend(live)
    ids, custom, wired = set(), set(), set()
    for path in documents:
        data = read(path)
        if not safe(data):
            errors.append("host path in rule data")
            continue
        try:
            validate_unified_v2(data)
        except BAD_INPUT as exc:
            category = "duplicate rule ID" if "Duplicate rule id" in str(exc) else "invalid unified-v2 rules"
            errors.append(category)
            continue
        pack = data["packId"]
        require(pack in providers and data["routeId"] == key and
                all(data[k] == edge[k] for k in ("from", "to")), "wrong v2 metadata")
        if path != doc:
            rel = path.relative_to(resources).as_posix()
            if spec["tables"].get(path.name) != "unified-v2" or not binding(providers[pack], rel):
                errors.append("unbound live resource")
            elif pack in wired:
                errors.append("multiple live resources for pack")
            else:
                wired.add(pack)
        for rule in data["rules"]:
            rid = rule["id"]
            if rid in seen or rid in ids:
                errors.append("duplicate rule ID across tables")
            ids.add(rid)
            if rule["kind"] == "CUSTOM_AST":
                custom.add(rid)
    literals = list(literal_registrations(sources))
    if any(not value.strip() for value in literals):
        errors.append("blank rule ID in pass registration")
    if len(literals) != len(set(literals)) or set(literals) & (seen | ids):
        errors.append("duplicate rule ID in pass registration")
    seen.update(ids)
    seen.update(literals)
    tier = "LIVE_UNIFIED" if wired == set(providers) else "SHADOW_ONLY" if documents else "LEGACY"
    # Compare explicit commitments, never the relative ordering of internal formats.
    new_route = floor is None
    existing = floor or {}
    adopted = set(existing.get("adopted", []))
    if "UnifiedRulePassAdapter" in adopted and tier != "LIVE_UNIFIED":
        errors.append("adopted UnifiedRulePassAdapter missing from production")
    if "GradleDslParser" in adopted and gradle != "SHARED":
        errors.append("adopted GradleDslParser regressed")
    if set(missing) - set(existing.get("missingRegistrations", [])):
        errors.append("missing registeredRuleIds")
    if set(fallbacks) - set(existing.get("fallbacks", [])):
        errors.append("fallback debt increased")
    required = sorted(set(errors))
    day_one = ["new route requires shared GradleDslParser"] if new_route and gradle != "SHARED" else []
    return dict(id=key, tier=tier, registered=True, rules=len(ids), newRoute=new_route,
                required_black_box=required, new_route_required=day_one, adopted=sorted(adopted),
                informational=dict(formats=formats, baseline=existing.get("informational")),
                literalRegistrations=len(literals),
                gradle=gradle, parserUsed=shared, scannerCandidates=scanners,
                missingRegistrations=missing, fallbacks=fallbacks, customAst=len(custom),
                errors=required + day_one)


def audit(root=ROOT):
    rows, errors, seen = [], [], set()
    try:
        floors = baseline(root)
        manifests = {p.parent.relative_to(root).as_posix(): read(p)
                     for p in root.glob("backends/*/component.json")}
        require(manifests and safe(manifests), "invalid components")
        catalog = Catalog(manifests)
        keys = set(catalog.routes)
        require(all(re.fullmatch(r'[a-z0-9.-]+', k) for k in keys), "invalid route ID")
        if set(floors) - keys:
            errors.append("baseline contains removed routes")
        if {p.stem for p in (root / "docs/rules/pipelines").glob("*.json")} != keys:
            errors.append("component/pipeline inventory mismatch")
        if any(p.name.removesuffix(".unified-v2.json") not in keys
               for p in (root / "docs/rules/unified").glob("*.unified-v2.json")):
            errors.append("orphan unified shadow table")
        if any(p.parent.relative_to(root).as_posix() not in manifests for p in root.glob("backends/*/src")):
            errors.append("backend source without component registration")
        for key in sorted(keys):
            try:
                row = audit_route(root, catalog, key, floors.get(key), seen)
                require(safe(row), "unsafe diagnostic")
            except BAD_INPUT as exc:
                # Never echo untrusted JSON, host paths or exceptions in the scorecard.
                failure = ["invalid registration or rule data: " + type(exc).__name__]
                row = dict(id=key, registered=False, required_black_box=failure, new_route_required=[], errors=failure)
            rows.append(row)
    except BAD_INPUT as exc:
        errors.append("invalid baseline or catalog: " + type(exc).__name__)
    return dict(schema="modporter.protocol-scorecard.v1", policy="black-box-io",
                ok=not errors and all(not r["errors"] for r in rows),
                required_black_box=dict(failedRoutes=sum(bool(r["required_black_box"]) for r in rows),
                                        catalogErrors=len(errors)),
                new_route_required=dict(routes=sum(bool(r.get("newRoute")) for r in rows),
                                        failedRoutes=sum(bool(r["new_route_required"]) for r in rows)),
                backends=len(rows), rules=sum(r.get("rules", 0) for r in rows),
                tiers={t: sum(r.get("tier") == t for r in rows) for t in TIERS},
                errors=errors, routes=rows)


def main(root=ROOT):
    report = audit(root)
    print(json.dumps(report, sort_keys=True, separators=(",", ":")))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
