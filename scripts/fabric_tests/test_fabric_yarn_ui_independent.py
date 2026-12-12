"""UI H1 independent verification: all inputs synthetic, no game/Gradle needed."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_yarn_ui_independent as recipe
from fabric.route import BUILD, Entry, Refused, digest, render_json


class YarnUiIndependent(unittest.TestCase):
    def test_exact_intent_cannot_be_a_draft_or_a_promoted_plan(self):
        raw = {"intent": b"reviewed", "sdk": b"lock", "profile": b"profile"}
        name = digest(b"source")
        report = {
            "kind": "fabric-yarn-ui-pass.v1", "from": recipe.SOURCE, "to": recipe.TARGET,
            "source_tree_sha256": name, "rules_sha256": recipe.identity(), "review_sha256": digest(raw["intent"]),
            "review_document_utf8": "reviewed", "profile_sha256": digest(raw["profile"]),
            "sdk_lock_sha256": digest(raw["sdk"]), "intent_accepted": True,
            "target_javac_errors_without_processors": [], "status": "INTERMEDIATE_ONLY",
            "handoff": "NOT_ADMITTED", "artifact_build": "NOT_RUN", "client_visual": "NOT_RUN",
            "linux_headless": "NOT_RUN", "linux_candidate": "NOT_RUN", "effective_target_graph": "NOT_VERIFIED"
        }
        recipe.require_plan(report, name, raw)
        for field, value in (("intent_accepted", 1), ("review_document_utf8", "changed"), ("profile_sha256", name),
                             ("status", "REVIEW_REQUIRED"), ("handoff", "ADMITTED"), ("client_visual", "PASSED"),
                             ("target_javac_errors_without_processors", ["missing"]), ("rules_sha256", name)):
            with self.subTest(field=field), self.assertRaises(Refused):
                recipe.require_plan(report | {field: value}, name, raw)
        for key in raw:
            with self.subTest(key=key), self.assertRaises(Refused):
                recipe.require_plan(report, name, raw | {key: b"different"})

    def test_exact_tag_and_nonrelease_recipe_bound_to_intent(self):
        raw = {"intent": b"review"}
        modules = {k: "/tmp/" + k + ".jar" for k in recipe.PINS}
        package = {"kind": recipe.PACKAGE, "scope": "PRIVATE_INDEPENDENT_CLIENT_CHECK",
                   "current_tag": "v3.2.1", "ui_intent_sha256": digest(raw["intent"]),
                   "modules": modules, "client_intermediary": "/path/client.jar"}
        meta = {"id": "test_client", "version": "$version"}
        src = {recipe.METADATA: Entry(render_json(meta), 0o644)}
        with patch.object(recipe, "contract", return_value=(meta, None, None, None, None)):
            self.assertEqual(recipe.reviewed_version(package, src, raw), ("test_client", "3.2.1+mc1.21.1.independent"))
            for delta in ({"current_tag": "v1.2.3-beta"}, {"current_tag": "../1.2.3"}, {"current_tag": "v02.3.4"},
                          {"publish": True}, {"scope": "RELEASE"}, {"ui_intent_sha256": "0"*64},
                          {"modules": modules | {"extra": "/other"}}, {"modules": {}}):
                with self.subTest(delta=delta), self.assertRaises(Refused):
                    recipe.reviewed_version(package | delta, src, raw)
            meta["id"] = "../malformed"
            with self.assertRaises(Refused):
                recipe.reviewed_version(package, src, raw)

    def test_declared_include_roles_not_name_only(self):
        block = [
            "dependencies {", 'minecraft "com.mojang:minecraft:$project.minecraft_version"',
            'mappings "net.fabricmc:yarn:$project.yarn_mappings:v2"',
            'mod "fabric-loader", "net.fabricmc:fabric-loader:$project.loader_version"',
            'compileOnly "org.quiltmc:quilt-loader:$project.quilt_loader_version"',
            *['includeMod "fabric-api", fabricApi.module("' + k + '", project.fabric_version)' for k in recipe.PINS],
            "}",
        ]
        def check(lines):
            recipe.reviewed_modules({BUILD: Entry(("\r\n".join(lines)+"\r\n").encode(), 0o644)})
        check(block)
        for change in (block[1:], block[:-1], block[:4] + block[5:], block[:5] + block[6:],
                       block[:5] + [block[5].replace("includeMod", "mod")] + block[6:],
                       block + [block[5]], ["/*", *block, "*/"], block[:-1] + [block[-2], "}"]):
            with self.subTest(change=change), self.assertRaises(Refused):
                check(change)

    def test_authored_parent_override_is_not_an_ordinary_dependency(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp).resolve()
            src = folder / "src"
            src.mkdir()
            recipe.require_nonlocal(src)
            for key in ("fabric-api", "fabric-loader"):
                flag = folder / ("." + key + "-local")
                flag.touch()
                with self.assertRaises(Refused):
                    recipe.require_nonlocal(src)
                flag.unlink()
                flag.symlink_to(folder / "missing")
                with self.assertRaises(Refused):
                    recipe.require_nonlocal(src)
                flag.unlink()

    def test_refmap_and_tiny_checked_against_independent_rows(self):
        checks = {"p/Client": {"update": "Lnet/minecraft/class_1;method_1()V"}, "p/Field": {"get": "field_1:I"}}
        views = {"mappings": checks, "data": {"named:intermediary": checks}}
        raw = render_json(views)
        fields = "FIELD\tp/Client\tJ\tclock\tfield_2\n"
        selectors = "p/Client\tupdate\tLnet/minecraft/class_1;method_1()V\np/Field\tget\tfield_1:I\n"
        rows = fields + selectors
        tiny = ("v1\tnamed\tintermediary\n" + fields).encode()
        def check(doc=raw, owners=set(checks), evidence=rows, ap=tiny):
            return recipe.validate_selectors(doc, owners, evidence, ap)
        self.assertEqual(check()["selectors"], 2)
        self.assertEqual(check()["shadows"], 1)
        for delta in ({"doc": render_json(views | {"mappings": {}})}, {"doc": raw.replace(b"method_1", b"method_2")},
                      {"owners": {"p/Client"}}, {"owners": set(checks) | {"p/More"}}, {"evidence": selectors},
                      {"evidence": rows + fields}, {"evidence": rows + selectors}, {"evidence": rows.replace("J", "I")},
                      {"evidence": rows.replace("clock", "field_2")}, {"ap": tiny.replace(b"field_2", b"field_9")},
                      {"ap": tiny + fields.encode()}, {"ap": b"v1\tnamed\tintermediary\n"}):
            with self.subTest(delta=delta), self.assertRaises(Refused):
                check(**delta)

    def test_namespace_and_actual_access_effect_are_both_pinned(self):
        spec = "accessWidener\tv2\tintermediary\n"
        raw = b"overlay"
        hashes = {"Owner.class": digest(raw)}
        changed = {"Owner.class": Entry(raw, 0o644)}
        proof = {"namespace": "intermediary", "declarations": spec, "spec_sha256": digest(spec.encode()), "targets": hashes}
        with patch.object(recipe, "ACCESS_INTERMEDIARY", digest(spec.encode())), \
                patch.object(recipe, "OVERLAY_INTERMEDIARY", hashes):
            self.assertEqual(recipe.check_access(proof, changed), spec.encode())
            for delta in ({"namespace": "named"}, {"declarations": spec+"extra"}, {"targets": {}}, {"spec_sha256": ""}):
                with self.subTest(delta=delta), self.assertRaises(Refused):
                    recipe.check_access(proof | delta, changed)
            with self.assertRaises(Refused):
                recipe.check_access(proof, {"Owner.class": Entry(b"incorrect", 0o644)})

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
            for delta in ({"client_visual": "PASSED"}, {"quilt_launch": "PASSED"}, {"author_tasks": "RUN"},
                          {"loom_primary": "PASSED"}, {"handoff": "ADMITTED"}, {"linux_candidate": "PASSED"},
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
