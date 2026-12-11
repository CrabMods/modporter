"""Inspect a separately authenticated historical Gradle graph; never runs a build."""
import re

from .artifact import _read_artifact
from .route import HASH, WIN_DEVICE, Refused, digest, json_object, require, tree_digest

PREFIX = b"MODPORTER_FABRIC_WITNESS_V1 "
PROJECT = re.compile(r":[A-Za-z][A-Za-z0-9_-]{0,63}")
ATOM = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
TASK = re.compile(r"[A-Za-z][A-Za-z0-9_]{0,95}")
TASK_TYPE = re.compile(r"[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+", re.ASCII)
PROHIBITED = re.compile(r"test|publis|sign|runclient|runserver|eula", re.I)


def _read(path, cap):
    # Reuse the native receipt reader's bounded regular-file/no-follow checks.
    return _read_artifact(path, cap)


def _keys(obj, names):
    require(isinstance(obj, dict) and set(obj) == set(names.split()), "unknown or missing effective evidence field")


def _owned_paths(paths, project):
    require(isinstance(paths, list) and len(paths) <= 64 and
            all(isinstance(p, str) and len(p) <= 512 and p.startswith(project[1:] + "/") and
                all(ATOM.fullmatch(part) and not part.endswith(".") and
                    not WIN_DEVICE.fullmatch(part.split(".", 1)[0]) for part in p.split("/")) for p in paths),
            "nonportable or foreign effective project path")
    require(len({p.casefold() for p in paths}) == len(paths), "case-alias or duplicate effective path")


def _read_sets(sources, owners):
    require(isinstance(sources, dict) and set(sources) == owners, "wrong effective source set owners")
    for owner, rows in sources.items():
        require(isinstance(rows, list) and 1 <= len(rows) <= 16, "invalid effective source set count")
        names = set()
        for row in rows:
            _keys(row, "name java_roots resource_roots all_source_roots resource_output classes_outputs")
            name = row["name"]
            require(isinstance(name, str) and TASK.fullmatch(name) and name.casefold() not in names
                    and name.casefold() != "test", "invalid or duplicate effective source set")
            names.add(name.casefold())
            for kind in ("java_roots", "resource_roots", "all_source_roots", "classes_outputs"):
                _owned_paths(row[kind], owner)
            if row["resource_output"] is not None:
                _owned_paths([row["resource_output"]], owner)
        require(any(row["name"] == "main" for row in rows), "main source set absent")


def _read_tasks(rows, owners):
    require(isinstance(rows, list) and 5 <= len(rows) <= 64, "invalid effective task count")
    tasks = {}
    identities = set()
    for row in rows:
        _keys(row, "path runtime_type dependencies")
        path, kind, edges = row["path"], row["runtime_type"], row["dependencies"]
        owner, _, name = path.rpartition(":")
        require(owner in owners and TASK.fullmatch(name) and not PROHIBITED.search(name) and path.casefold() not in identities,
                "foreign, duplicate or forbidden effective task")
        identities.add(path.casefold())
        require(isinstance(kind, str) and TASK_TYPE.fullmatch(kind), "invalid runtime task type")
        require(isinstance(edges, list) and len(edges) <= len(rows) and all(isinstance(e, str) for e in edges)
                and len(set(edges)) == len(edges), "invalid effective edge list")
        tasks[path] = row
    require(all(set(row["dependencies"]) <= tasks.keys() for row in rows), "effective edge leaves task graph")
    visiting, closure = set(), {}

    def visit(node):
        require(node not in visiting, "effective graph is cyclic")
        if node not in closure:
            visiting.add(node)
            reach = set(tasks[node]["dependencies"])
            for dependency in tasks[node]["dependencies"]:
                reach.update(visit(dependency))
            visiting.remove(node)
            closure[node] = reach
        return closure[node]

    for node in tasks:
        visit(node)
    return tasks, closure


def _project(tree, facts, raw_binding, raw_log, raw_exit, trusted_sha):
    require(isinstance(trusted_sha, str) and HASH.fullmatch(trusted_sha) and digest(raw_binding) == trusted_sha,
            "exact independently pinned effective binding required")
    b = json_object(raw_binding, "effective review binding")
    _keys(b, "schema kind source_game source_tree_sha256 native_run_binding_sha256 gradle_log_sha256 exit_status_sha256")
    require(type(b["schema"]) is int and b["schema"] == 1
            and b["kind"] == "fabric-historical-effective-graph-review"
            and b["source_game"] == facts["minecraft"]
            and b["source_tree_sha256"] == tree_digest(tree), "binding is for another source tree or game")
    pin = b["native_run_binding_sha256"]
    require(isinstance(pin, str) and HASH.fullmatch(pin) and digest(raw_log) == b["gradle_log_sha256"]
            and digest(raw_exit) == b["exit_status_sha256"] and raw_exit == b"0\n",
            "Gradle log or actual zero exit mismatch")
    ownership = facts.get("gradle_project_ownership", {})
    bridge = ownership.get("convention_graph")
    require(isinstance(bridge, dict), "need declared multi-project source/copy bridge")
    fabric, shared = ownership["fabric_project"], bridge["shared_project"]
    owners = {fabric, shared}
    require(len(owners) == 2 and all(PROJECT.fullmatch(x) for x in owners), "invalid selected project owners")
    marks = []
    for line in raw_log.splitlines():
        if line.startswith(PREFIX):
            require(len(marks) < 2 and len(line) <= 256 * 1024, "excess or oversized effective event")
            marks.append(line[len(PREFIX):])
    require(len(marks) == 2, "need exactly two graph-only events")
    g, f = [json_object(row, "effective Gradle event") for row in marks]
    for row in (g, f):
        _keys(row, "schema binding_sha256 mode event data")
        require(type(row["schema"]) is int and row["schema"] == 1 and row["binding_sha256"] == pin
                and row["mode"] == "GRAPH_ONLY", "foreign or non-graph runner event")
    require(g["event"] == "GRAPH" and f["event"] == "FINISH", "misordered observer events")
    end = f["data"]
    _keys(end, "gradle_succeeded scope_complete produced_tasks reviewed_empty_source acceptance")
    require(end["gradle_succeeded"] is True and end["scope_complete"] is True
            and end["produced_tasks"] == end["reviewed_empty_source"] == []
            and end["acceptance"] == "NOT_ASSERTED", "graph observer failed or claimed physical build")
    data = g["data"]
    _keys(data, "evaluated_projects source_sets tasks archive")
    require(data["evaluated_projects"] == sorted(owners | {":"}), "foreign evaluated project")
    _read_sets(data["source_sets"], owners)
    tasks, reachable = _read_tasks(data["tasks"], owners)
    remap, dev = fabric + ":remapJar", fabric + ":jar"
    js, rs, rss = fabric + ":compileJava", fabric + ":processResources", shared + ":processResources"
    require({remap, dev, js, rs, rss} <= tasks.keys() and
            reachable.get(remap, set()) | {remap} == tasks.keys() and
            tasks[remap]["runtime_type"] in {"net.fabricmc.loom.task.RemapJarTask",
                                           "net.fabricmc.loom.task.RemapJarTask_Decorated"} and
            dev in reachable[remap] and {js, rs} <= reachable[dev] and rss in reachable[rs],
            "required effective archive/source/copy relation not witnessed")
    archive = data["archive"]
    _keys(archive, "task dev_task dev_input primary_output source_namespace target_namespace materialized")
    require(archive["task"] == remap and archive["dev_task"] == dev
            and archive["materialized"] is False and archive["source_namespace"] == "named"
            and archive["target_namespace"] == "intermediary", "wrong effective archive role, namespace or scope")
    paths = [archive["dev_input"], archive["primary_output"]]
    _owned_paths(paths, fabric)
    require(all(p.startswith(fabric[1:] + "/build/") and p.endswith(".jar") for p in paths), "wrong archive owner/path")
    return {"schema": 1, "status": "HISTORICAL_EFFECTIVE_GRAPH_ONLY", "source_game": facts["minecraft"],
            "source_tree_sha256": b["source_tree_sha256"], "binding_sha256": trusted_sha,
            "evaluated_projects": data["evaluated_projects"], "source_sets": data["source_sets"],
            "task_graph": data["tasks"], "archive": archive, "physical_outputs": "NOT_VERIFIED",
            "target_qualification": "NOT_VERIFIED", "source_migration": "NOT_ADMITTED"}


def read_review(tree, facts, binding, log, exit_, trusted_sha):
    try:
        return _project(tree, facts, _read(binding, 16 * 1024), _read(log, 1024 * 1024), _read(exit_, 32), trusted_sha)
    except (ValueError, OSError, TypeError, KeyError, AttributeError, RecursionError) as err:
        raise Refused(f"effective graph review refused: {err}") from err
