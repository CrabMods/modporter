"""Yarn independent recipe boundaries. No project, Gradle, network or game needed."""
from copy import deepcopy
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_yarn_independent as recipe
from fabric.route import Entry, Refused, SourceLayout, digest, render_json
from fabric.yarn_h1 import TOOLTIP


class YarnIndependent(unittest.TestCase):
    def test_plan_requires_clean_review_not_a_build_or_admission(self):
        raw = {"profile": b"profile", "sdk": b"lock"}
        name = digest(b"author")
        plan = {
            "kind": "fabric-yarn-h1-source-pass.v1", "from": "fabric@1.20.1", "to": "fabric@1.21.1",
            "status": "INTERMEDIATE_ONLY", "artifact_build": "NOT_RUN", "effective_target_graph": "NOT_VERIFIED",
            "handoff": "NOT_ADMITTED", "linux_candidate": "NOT_RUN", "linux_headless": "NOT_RUN",
            "held_sites": [], "target_javac_errors_without_processors": [], "source_tree_sha256": name,
            "rules_sha256": recipe.identity(), "profile_sha256": digest(raw["profile"]),
            "sdk_lock_sha256": digest(raw["sdk"]), "applied_intent_sha256": None, "review": [],
            "gradle_projection": {
                "status": "DECLARATIONS_PROJECTED", "mixin_ap": {"explicit_legacy_ap": True},
                "primary_task": "remapJar", "task_graph": "NOT_VERIFIED",
                "actual_variants": "NOT_RESOLVED", "archive": "NOT_BUILT",
            },
        }
        self.assertEqual(recipe.require_plan(plan, name, raw), {})
        for key, value in (
                ("held_sites", ["pending"]), ("target_javac_errors_without_processors", ["error"]),
                ("artifact_build", "BUILT"), ("handoff", "ADMITTED"), ("linux_candidate", "PASSED"),
                ("review", [{"applied": False}]), ("sdk_lock_sha256", "0" * 64), ("rules_sha256", "1" * 64),
                ("source_tree_sha256", "2" * 64), ("profile_sha256", "3" * 64), ("from", "fabric@1.21.1"),
                ("gradle_projection", plan["gradle_projection"] | {"mixin_ap": {"explicit_legacy_ap": False}}),
                ("gradle_projection", plan["gradle_projection"] | {"primary_task": "jar"})):
            with self.subTest(key=key, value=value), self.assertRaises(Refused):
                recipe.require_plan(plan | {key: value}, name, raw)
        basis = digest(render_json({k: plan[k] for k in ("profile_sha256", "rules_sha256")}))
        intent = render_json({"rule": TOOLTIP, "schema": 1, "basis_sha256": basis, "call": "one"})
        raw["intent"] = intent
        plan["applied_intent_sha256"] = digest(intent)
        with self.assertRaises(Refused):
            recipe.require_plan(plan, name, raw)
        approved = {TOOLTIP: intent}
        plan["review"] = recipe.review_documents([intent.decode()], basis, approved)
        self.assertEqual(recipe.require_plan(plan, name, raw), approved)
        raw["intent"] = intent.replace(b"one", b"two")
        plan["applied_intent_sha256"] = digest(raw["intent"])
        with self.assertRaises(Refused):
            recipe.require_plan(plan, name, raw)

    def test_both_refmap_views_must_match_independently_resolved_rows(self):
        owners = {"a/Hook", "a/Getter"}
        checks = {"a/Hook": {"tick": "Lx/B;m()V", "tick(I)V": "Lx/B;n(I)V"},
                  "a/Getter": {"flag": "f:Z"}}
        rows = "a/Hook\ttick\tLx/B;m()V\na/Hook\ttick(I)V\tLx/B;n(I)V\na/Getter\tflag\tf:Z\n"
        tiny = b"v1\tnamed\tintermediary\n"
        doc = {"mappings": checks, "data": {"named:intermediary": deepcopy(checks)}}
        raw = render_json(doc)
        self.assertEqual(recipe.validate_selectors(raw, owners, rows, tiny),
                         {"owners": 2, "selectors": 3, "refmap_sha256": digest(raw), "ap_map_sha256": digest(tiny)})
        altered = deepcopy(doc)
        altered["data"]["named:intermediary"]["a/Hook"]["tick"] = "Lx/B;n()V"
        for value in (altered, doc | {"mappings": {}}, doc | {"data": {"official:intermediary": checks}},
                      doc | {"extra": {}}, {"mappings": checks}):
            with self.subTest(value=value), self.assertRaises(Refused):
                recipe.validate_selectors(render_json(value), owners, rows, tiny)
        for invalid in (rows + rows, rows + "incomplete\n", rows.replace("m()", "z()"),
                        rows.split("a/Getter")[0], rows.replace("a/Getter", "b/Getter")):
            with self.subTest(invalid=invalid), self.assertRaises(Refused):
                recipe.validate_selectors(raw, owners, invalid, tiny)
        with self.assertRaises(Refused):
            recipe.validate_selectors(raw, owners, rows, tiny + b"FIELD\tx/B\tZ\tflag\tf\n")
        with self.assertRaises(Refused):
            recipe.validate_selectors(raw, owners | {"other"}, rows, tiny)

    def test_literal_pack_is_preserved_not_inferred_compatible(self):
        pack = {"pack_format": 1, "description": "authored"}
        self.assertEqual(recipe.pack_check(render_json({"pack": pack})), 1)
        for bad in ({"pack": pack, "filter": {}}, {"pack": pack, "overlays": []},
                    {"pack": pack | {"supported_formats": [1, 32]}}, {"pack": pack | {"pack_format": True}},
                    {"pack": pack | {"description": {}}}, {"pack": pack | {"pack_format": 0}}):
            with self.subTest(bad=bad), self.assertRaises(Refused):
                recipe.pack_check(render_json(bad))

    def test_nested_jars_follow_include_not_compile_roles(self):
        with TemporaryDirectory() as temp:
            here = Path(temp).resolve()
            src = here / "src"
            src.mkdir()
            file = here / "api+1.jar"
            file.write_bytes(b"include")
            pin = digest(file.read_bytes())
            gav = "a:api:1"
            other = "a:optional:2"
            role = {"role": "include", "after": gav, "after_sha256": pin}
            provided = {"role": "modCompileOnly", "after": other, "after_sha256": digest(b"provided")}
            pins = {"dependencies": [{"after": {"gav": gav, "file": {"path": str(file), "sha256": pin}}},
                                     {"after": {"gav": other}}]}
            self.assertEqual(recipe.nested(pins, [role, provided], src), {"META-INF/jars/api+1.jar": b"include"})
            self.assertEqual(recipe.nested(pins, [provided], src), {})
            for bad in ([role, role], [role | {"after_sha256": digest(b"other")}], [role | {"after": "x:y:2"}]):
                with self.subTest(bad=bad), self.assertRaises(Refused):
                    recipe.nested(pins, bad, src)
            file.write_bytes(b"changed")
            with self.assertRaises(Refused):
                recipe.nested(pins, [role], src)

    def test_one_owned_class_per_source_across_roots(self):
        layout = SourceLayout(("code", "extra"), (), (), "")
        entry = Entry(b"package a; class A {}\n", 0o644)
        tree = {"code/a/A.java": entry, "extra/a/B.java": Entry(b"package a; class B {}\n", 0o644)}
        with TemporaryDirectory() as temp:
            here = Path(temp).resolve()
            files = recipe.compile_tree(tree | {"logo": entry}, layout, here / "ok")
            self.assertEqual(set(files), {"src/java/a/A.java", "src/java/a/B.java"})
            self.assertEqual((here / "ok/src/java/a/A.java").read_bytes(), entry.contents)
            for path in ("extra/a/A.java", "stray/a/C.java", "extra/java/C.java", "extra/b/java/C.java", "code/a/A$Inner.java"):
                with self.subTest(path=path), self.assertRaises(Refused):
                    recipe.compile_tree(tree | {path: entry}, layout, here / "bad")
            with self.assertRaises(Refused):
                recipe.compile_tree(tree, SourceLayout(("code", "code/a", "extra"), (), (), ""), here / "bad")
            self.assertFalse((here / "bad").exists())

    def test_toolchain_is_closed_and_epoch_is_literal(self):
        profile = {"kind": recipe.KIND, "source_date_epoch": 1704067200,
                   "files": {key: "relative.jar" for key in recipe.TOOLS}}
        with TemporaryDirectory() as temp:
            here = Path(temp).resolve()
            for bad in (profile, profile | {"files": {}}, profile | {"source_date_epoch": True},
                        profile | {"source_date_epoch": 0}, profile | {"additional_compiler_flags": ["--help"]}):
                with self.subTest(bad=bad), self.assertRaises(Refused):
                    recipe.materialize_toolchain(bad, here / "src", here)
            self.assertEqual(list(here.iterdir()), [])

    def test_exact_reuse_rechecks_every_file_and_refuses_promotion(self):
        with TemporaryDirectory() as temp:
            here = Path(temp).resolve()
            dest, src = here / "result", here / "source"
            (dest / "logs").mkdir(parents=True)
            src.mkdir()
            name, archive = "result-independent.jar", b"compiled"
            record = recipe.independent.RECORD
            files = {k: k.encode() for k in recipe.LOGS}
            inputs = {"source": "A", "dependencies": ["B", "C"]}
            key = digest(render_json(inputs))
            data = {"kind": recipe.KIND, "status": recipe.independent.LABEL, **recipe.PROTECTED,
                    "inputs": inputs, "inputs_sha256": key, "logs_sha256": {k: digest(v) for k, v in files.items()},
                    "archive": {"name": name, "bytes": len(archive), "sha256": digest(archive)}}
            files.update({name: archive, record: render_json(data)})
            for path, raw in files.items():
                (dest / path).write_bytes(raw)

            def reuse(pin=digest(files[record]), fingerprint=key):
                return recipe.cached(dest, pin, src, fingerprint, name)

            self.assertEqual(reuse(), data["archive"])
            for path, raw in files.items():
                (dest / path).write_bytes(raw + b"changed")
                with self.subTest(path=path), self.assertRaises(Refused):
                    reuse()
                (dest / path).write_bytes(raw)
            with self.assertRaises(Refused):
                reuse(fingerprint="0" * 64)
            for delta in ({"loom_primary": "PASSED"}, {"handoff": "ADMITTED"}, {"linux_candidate": "PASSED"},
                          {"logs_sha256": {}}, {"inputs": {"source": "B"}}):
                raw = render_json(data | delta)
                (dest / record).write_bytes(raw)
                with self.subTest(delta=delta), self.assertRaises(Refused):
                    reuse(digest(raw))
            (dest / record).write_bytes(files[record])
            (dest / "logs/extra.log").write_bytes(b"extra")
            with self.assertRaises(Refused):
                reuse()


if __name__ == "__main__":
    unittest.main()
