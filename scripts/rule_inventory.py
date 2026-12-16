"""Read backend declarations for review. Never execute the inspected code."""
from collections import Counter
import gzip
import hashlib
import json
from pathlib import Path
import re
import subprocess

from components import require, relative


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
            elif row.keys() - {"from", "to", "targetSource", "targetSourceSha256"}:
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


def records(path, data, role):
    """Keep typed rule bodies, ordered rows and raw locations. Index files are not rules."""
    name = Path(path).name
    if name.endswith(".gz"):
        data = gzip.decompress(data)
        name = name[:-3]
    if name.endswith(".json"):
        yield from json_records(name, table_data(name, data))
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
