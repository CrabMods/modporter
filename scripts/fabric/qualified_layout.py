"""Internal source projection for a bounded H1 Gradle conventions layout.

This produces two build-script edits, not a native qualification, generated
H1 source, or H1 archive. The qualified producer must independently prove
effective target task ownership and all remaining DSL/Java/Mixin semantics.
No Gradle execution and no filesystem access in this module.
"""
from __future__ import annotations

from dataclasses import dataclass
import re

from .route import Entry, Refused, _CONVENTION_TOKENS, _LOCAL_PLUGIN, decode, digest, inspect, shape

_ALIAS = "archivesBaseName"
_ARCHIVES = "project.getExtensions().getByType(org.gradle.api.plugins.BasePluginExtension).getArchivesName()"
_OUTPUT = "getDestinationDirectory().getAsFile().get()"
_SYMBOL = r"[A-Za-z_$][A-Za-z0-9_$]*"
_GSTRING_NAME = re.compile(r'"(?:[A-Za-z0-9_.-]|\$\{' + _SYMBOL + r'(?:\(\))?\})+"')
_SET = re.compile(r"[A-Za-z][A-Za-z0-9_]{0,95}")
_CLOSERS = {")": "(", "]": "[", "}": "{"}
_FLOW = frozenset("if else for do while try catch finally switch synchronized return throw assert".split())
_TAIL = frozenset(".=+-%*&|^!:?<>~,")
_SHADOW = frozenset((
    "getProject", "setProject", "getProperty", "setProperty", "getExtensions", "setExtensions",
    "getArchivesBaseName", "setArchivesBaseName", "getArchivesName", "setArchivesName",
    "getDestinationDirectory", "setDestinationDirectory", "getOutputDir", "setOutputDir",
    "metaClass", "getMetaClass", "propertyMissing", "methodMissing", "invokeMethod",
    "evaluate", "GroovyShell", "ExpandoMetaClass", "delegate", "owner", "thisObject",
    "resolveStrategy", "ext", "extraProperties", "archivesName", "archiveBaseName", "base",
))
_OTHER_BUILD = (".gradle", ".gradle.kts")
_BUILD_SRC = (".groovy", ".gradle", ".gradle.kts", ".kt", ".java")


@dataclass(frozen=True)
class LayoutRefusal(Refused):
    code: str
    detail: str

    def __str__(self):
        return f"{self.code}: {self.detail}"


def _need(condition, code, detail):
    if not condition:
        raise LayoutRefusal(code, detail)


@dataclass(frozen=True)
class Line:
    path: tuple[int, ...]
    offset: int
    atoms: tuple[str, ...]
    spans: tuple[tuple[int, int], ...]


def _tail_project(atoms, i):
    suffix = atoms[i + 1:]
    return ((i == 0 or atoms[i - 1] != ".") and
            ((len(suffix) >= 2 and suffix[0] == "." and
              suffix[1] in {"name", "hasProperty", "storeAlias", "storePass", "keyStore", "file", "properties"})
             or (len(suffix) >= 2 and suffix[0] == "(" and suffix[1][0] in "'\"")))


def _lex(text, name, inspect_bindings=True):
    # Reject unsupported Groovy lexemes prior to interpreting their contents.
    _need(len(text) <= 128 * 1024 and not any(s in text for s in
          (chr(39) * 3, chr(34) * 3, "/*", r"\u", "$/")),
          "unsupported-groovy", name)
    result, stack, offset, continuation = [], [], 0, False
    for raw in text.splitlines(keepends=True):
        toks = [m for m in _CONVENTION_TOKENS.finditer(raw)
                if m.lastgroup not in {"space", "comment"}]
        atoms = tuple(m.group() for m in toks)
        if atoms:
            _need(not set(atoms).intersection({"/", "\\", "'", '"'}),
                  "unsupported-groovy", name)
            in_scope = all(op == "{" for op, _ in stack)
            if in_scope and not continuation:
                _need(atoms[0] not in _FLOW or atoms[-1] == "{" or
                      atoms[0] in {"return", "throw", "assert"} and bool(stack),
                      "unsupported-groovy", f"{name}: unbraced control flow")
            code = {m.group() for m in toks if m.lastgroup == "identifier"}
            if inspect_bindings:
                _need(not code.intersection(_SHADOW | {"org"}) and
                      not any(not _tail_project(atoms, i) for i, t in enumerate(atoms) if t == "project"),
                      "shadowed-binding", name)
                for m in toks:
                    tok = m.group()
                    if m.lastgroup == "literal" and tok.startswith('"') and "\x24{" in tok:
                        # Embedded expressions can alter delegate/target even when
                        # an ordinary token scan cannot see them. Reject those uses.
                        visible = re.sub(r"\$\{System\.getProperty\('[A-Za-z0-9._]+'\)\}", "", tok)
                        names = set(re.findall(_SYMBOL, visible))
                        _need(not names.intersection(_SHADOW | {"org", "project"}),
                              "shadowed-binding", name)
            if in_scope and not continuation:
                _need(atoms[0] not in _TAIL, "unsupported-groovy",
                      f"{name}: leading operator or alternate binding")
                result.append(Line(tuple(at for _, at in stack), offset, atoms,
                                   tuple((offset + m.start(), offset + m.end()) for m in toks)))
            for atom in atoms:
                if atom in _CLOSERS.values():
                    stack.append((atom, offset))
                elif atom in _CLOSERS:
                    _need(bool(stack) and stack.pop()[0] == _CLOSERS[atom],
                          "unsupported-groovy", f"{name}: unbalanced delimiters")
            continuation = atoms[-1] in _TAIL
        offset += len(raw)
    _need(not stack and not continuation, "unsupported-groovy", f"{name}: incomplete script")
    return tuple(result)


def _once(rows, predicate, code, detail):
    selected = [row for row in rows if predicate(row)]
    _need(len(selected) == 1, code, detail)
    return selected[0]


def _section(rows, signature, code, detail, path=()):
    head = _once(rows, lambda l: l.path == path and l.atoms == tuple(shape(signature)), code, detail)
    body = tuple(row for row in rows if row.path == path + (head.offset,) and row.atoms != ("}",))
    return head, body


def _matches(row, choices):
    return any(row.atoms == tuple(shape(choice)) for choice in choices)


def _other_coordinates(source, owner, selected):
    for path, entry in source.items():
        lower = path.casefold()
        # Never infer a graph across an unreviewed dynamic customization file.
        if path in selected:
            continue
        if lower == "custom.gradle" or lower.endswith("/custom.gradle"):
            raise LayoutRefusal("extra-build-logic", path)
        if lower.startswith("buildsrc/") and (lower.endswith(_BUILD_SRC) or
                                                 "/meta-inf/gradle-plugins/" in lower):
            bootstrap = owner["convention_bootstrap"]
            if path == bootstrap:
                continue
            # Allow a literal precompiled parent (same inherited Java binding
            # used by both selected projects), but no third executable helper.
            parent = owner.get("parent_convention")
            _need(path == parent, "extra-build-logic", path)
        if lower.endswith(_OTHER_BUILD):
            script = decode(source, path)
            _need(not any(x in script for x in (_ALIAS, "outputDir", "getOutputDir", "setOutputDir",
                                                 "getArchivesBaseName", "setArchivesBaseName")),
                  "foreign-legacy-binding", path)


def _apply(text, edits):
    point = len(text)
    for start, end, replacement in sorted(edits, reverse=True):
        _need(0 <= start < end <= point, "edit-overlap", "source span is not uniquely owned")
        text = text[:start] + replacement + text[end:]
        point = start
    return text.encode("utf-8")


def project_qualified_layout(tree, target, lock):
    """Return an atomic pair of edits and bounded layout facts or a coded refusal."""
    _need(target == "1.21.1" and isinstance(lock, dict) and
          lock.get("gradle") == "9.2.1" and lock.get("loom") == "1.14.4",
          "unsupported-sdk", "requires the checked H1 Gradle 9.2.1 / Loom 1.14.4 profile")
    try:
        source = inspect(tree)
    except Refused as e:
        raise LayoutRefusal("undiscovered-ownership", str(e)) from e
    module = source.get("gradle_project_ownership")
    bridge = (module or {}).get("convention_graph")
    _need(source["minecraft"] == "1.20.1" and isinstance(bridge, dict) and
          bridge["status"] == "DECLARED_CONVENTION_EDGES_ONLY" and not bridge["problems"],
          "undiscovered-ownership", "unique bounded qualified source/copy declaration required")
    child, convention, shared = module["build_script"], bridge["convention_script"], bridge["shared_project"]
    common = shared[1:] + "/build.gradle"
    _need(len({child, convention, common}) == 3 and common in tree,
          "undiscovered-ownership", "separate script, loader, and shared compile owners required")
    writer_text, child_text = (decode(tree, path) for path in (convention, child))
    writer, reader = _lex(writer_text, convention), _lex(child_text, child)
    common_rows = _lex(decode(tree, common), common, inspect_bindings=False)
    _need(not any({"apply", "buildscript", "includeBuild"}.intersection(l.atoms)
                  for l in writer + common_rows), "extra-build-logic",
          "selected convention/compiled shared project applies additional build code")
    applied = [l for l in reader if {"apply", "buildscript", "includeBuild"}.intersection(l.atoms)]
    if applied:
        # The authored optional branch is inert for a frozen input without
        # custom.gradle. Anything else remains a separately reviewed owner.
        custom = _once(reader, lambda l: not l.path and _matches(l, (
            "def customGradle = project.file('custom.gradle');",
            'def customGradle = project.file("custom.gradle");')),
            "extra-build-logic", "unbounded loader build script application")
        head, body = _section(reader, "if (customGradle.exists()) {", "extra-build-logic",
                              "unbounded loader build script application")
        _need(len(applied) == 1 and body == tuple(applied) and
              _matches(body[0], ("apply from: customGradle;",)) and custom.offset < head.offset,
              "extra-build-logic", "unbounded loader build script application")

    _, parent_decl = _section(writer, "plugins {", "extra-build-logic", convention)
    _need(len(parent_decl) == 1, "extra-build-logic", "expected one scoped shared Java convention")
    parent_id = parent_decl[0].atoms
    _need(len(parent_id) == 2 and parent_id[0] == "id" and
          re.fullmatch(r"""(['"])[A-Za-z][A-Za-z0-9_.-]*\1""", parent_id[1]) and
          _LOCAL_PLUGIN.fullmatch(parent_id[1][1:-1]),
          "extra-build-logic", "an executable inherited convention needs a literal local owner")
    conventional_parent = f"buildSrc/src/main/groovy/{parent_id[1][1:-1]}.gradle"
    _, shared_plugins = _section(common_rows, "plugins {", "extra-build-logic", common)
    _need(conventional_parent in tree and sum(l.atoms == parent_id for l in shared_plugins) == 1,
          "extra-build-logic", "the inherited convention is not shared by both projects")
    parent_rows = _lex(decode(tree, conventional_parent), conventional_parent)
    _, java_plugins = _section(parent_rows, "plugins {", "extra-build-logic", conventional_parent)
    plugin_roles = [l.atoms[1][1:-1] if len(l.atoms) == 2 and l.atoms[0] == "id" and
                    re.fullmatch(r"""(['"])(java|idea)\1""", l.atoms[1]) else None for l in java_plugins]
    _need(plugin_roles in (["java"], ["java", "idea"]) and
          not any({"apply", "buildscript", "includeBuild"}.intersection(l.atoms) for l in parent_rows),
          "extra-build-logic", "the inherited convention does not declare a bounded Java plugin")
    _other_coordinates(tree, {**bridge, "parent_convention": conventional_parent}, {child, convention})
    stem = 'archivesBaseName = "placeholder"'
    suffix = tuple(shape("+ project.name.toLowerCase()"))
    w = _once(writer, lambda l: not l.path and l.atoms[:2] == tuple(shape(stem))[:2] and
              len(l.atoms) >= 3 and _GSTRING_NAME.fullmatch(l.atoms[2]) and l.atoms[3:] in ((), suffix),
              "archive-binding", "expected one unconditional top-level archive name assignment")
    child_jar, _ = _section(reader, "jar {", "archive-binding", "expected one loader archive block")
    refmap, rb = _section(reader, 'filesMatching("*.mixin.json") {', "archive-binding",
                          "expected one loader-owned refmap expansion", (child_jar.offset,))
    _need(len(rb) == 1 and rb[0].atoms == tuple(shape('expand "refmap_target": "\x24{archivesBaseName}-"'))
          and writer_text.count(_ALIAS) == 1 and child_text.count(_ALIAS) == 1,
          "archive-binding", "additional or incomplete archive name aliases")
    _need(not any(l.atoms[0] in {"filesMatching", "filesNotMatching", "eachFile"} and
                 l.path == (child_jar.offset,) and l is not refmap for l in reader), "archive-binding", "additional archive filter may shadow the refmap input")
    r = rb[0]
    candidates = [l for l in writer if not l.path and l.atoms == ("jar", "{")]
    copied = []
    for h in candidates:
        direct = [l for l in writer if l.path == (h.offset,) and l.atoms != ("}",)]
        if len(direct) == 1:
            copied.extend(direct)
    choices = (repr(shared), '"' + shared + '"')
    prefixes = tuple(tuple(shape(f"from project({p}).sourceSets.")) for p in choices)
    tail = tuple(shape(".java.outputDir"))
    copy = _once(copied, lambda l: any(l.atoms[:len(p)] == p and len(l.atoms) == len(p) + 1 + len(tail)
                   and _SET.fullmatch(l.atoms[len(p)]) and l.atoms[-len(tail):] == tail for p in prefixes),
                 "class-destination", "unique shared source-set class directory archive copy required")
    source_set = copy.atoms[len(prefixes[0])]
    _, dependencies = _section(writer, "dependencies {", "class-destination", "expected one dependency block")
    runtime = _once(dependencies, lambda l: _matches(l, (
        f"runtimeOnly files(project({p}).sourceSets.{source_set}.java.outputDir)" for p in choices)),
        "class-destination", "runtime FileCollection must bind the same declared Java destination")
    _need(len(re.findall(r"\boutputDir\b", writer_text)) == 2 and
          all(t not in child_text for t in ("outputDir", "getOutputDir", "setOutputDir")),
          "class-destination", "extra destination use requires review")
    _, compile_body = _section(writer, "tasks.withType(JavaCompile) {", "compile-owner", convention)
    compile_task = "compile" + source_set[0].upper() + source_set[1:] + "Java"
    _once(compile_body, lambda l: _matches(l, (f"dependsOn project({p}).{compile_task}" for p in choices)),
          "compile-owner", "exact explicit shared Java producer edge required")
    common_sets, _ = _section(common_rows, "sourceSets {", "compile-owner", common)
    _, java_rows = _section(common_rows, source_set + " {", "compile-owner",
                            "shared Java source set is not declared exactly once at its owner", (common_sets.offset,))
    _once(java_rows, lambda l: l.atoms in (("java",), ("java", "{")),
          "compile-owner", "class destination must belong to that source set's direct Java declaration")

    w_a, w_b = w.spans[0][0], w.spans[-1][1]
    w_rhs = writer_text[w.spans[2][0]:w_b]
    rb_a, rb_b = r.spans[-1]
    # Replace only token-bound AST-subset spans, never every textual occurrence.
    edits = {convention: [(w_a, w_b, _ARCHIVES + ".set(" + w_rhs + ")"),
                          (*copy.spans[-1], _OUTPUT), (*runtime.spans[-2], _OUTPUT)],
             child: [(rb_a + 3, rb_b - 3, _ARCHIVES + ".get()")]}
    original = {convention: writer_text, child: child_text}
    projected = {p: Entry(_apply(original[p], plan), tree[p].mode) for p, plan in edits.items()}
    _need(all(_ALIAS.encode() not in item.contents and b"outputDir" not in item.contents
              for item in projected.values()), "edit-overlap", "legacy token survived an owned edit")
    owner = module["fabric_project"]
    return projected, {
        "preimages": {path: digest(tree[path].contents) for path in sorted(projected)},
        "projected_files": {path: digest(projected[path].contents) for path in sorted(projected)},
        "shared_source_owner": shared,
        "source_set": source_set,
        "explicit_compile_task": shared + ":" + compile_task,
        "development_archive_task": owner + ":jar",
        "primary_archive_task": owner + ":remapJar",
        "source_migration": "NOT_ADMITTED",
        "target_build": "NOT_RUN",
    }
