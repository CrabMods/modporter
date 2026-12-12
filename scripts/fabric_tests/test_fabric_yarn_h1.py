"""Fabric Yarn H1 input and non-promotion controls. No game, Gradle, or external network."""
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys
import unittest

import test_fabric_port as base

from fabric.route import BUILD, MOD_FILE, Refused, scan, tree_digest, render_json
from fabric.yarn_h1 import (PROFILE, SOURCE, TARGET, YARN, identity, mapping_inputs,
                            profile_check, signatures, unconditional_clients,
                            add_payload_main, apply_payloads, payload_client, add_debug_accessor,
                            TOOLTIP, FOOD, DEBUG, BUNDLE, approval_map, review_documents)


class YarnRulesTests(unittest.TestCase):
    put = staticmethod(base.FabricPortTests.put)

    def setUp(self):
        base.FabricPortTests.setUp(self)
        self.src = self.src.resolve()
        build = (self.src / BUILD).read_text()
        self.put(self.src, BUILD, build.replace("loom.officialMojangMappings()",
                                              '"net.fabricmc:yarn:' + YARN[SOURCE][0] + ':v2"'))
        props = self.src / "gradle.properties"
        props.write_text(props.read_text().replace("loader_version=0.14.21", "loader_version=0.16.10"))
        self.lock.write_text(self.lock.read_text().replace("0.16.14", "0.18.4"))
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"mixins": ["sample.config.json"]}))
        self.config = {"required": True, "package": "demo.hooks", "injectors": {"defaultRequire": 1},
                       "client": ["MyMixin"]}
        self.set_config()
        self.units = "src/main/java/demo/hooks/MyMixin.java"
        self.put(self.src, self.units, "package demo.hooks; public class MyMixin {}\n")

    def set_config(self, **changes):
        self.put(self.src, "src/main/resources/sample.config.json", json.dumps(self.config | changes))

    def profile(self):
        return {"kind": PROFILE, "schema": 1, "source_tree_sha256": tree_digest(scan(self.src)),
                "sdk_lock_sha256": sha256(self.lock.read_bytes()).hexdigest(),
                "mappings": {SOURCE: {}, TARGET: {}}, "inputs": {}}

    def clients(self):
        tree = scan(self.src)
        facts, layout, units = profile_check(self.profile(), tree, self.lock.read_bytes())
        self.assertEqual(set(units), {self.initializer, self.units})
        return unconditional_clients(tree, layout, facts)

    def test_registered_client_only(self):
        self.assertEqual(self.clients(), ["demo.hooks.MyMixin"])
        for changes in [{"plugin": "demo.Optional"}, {"required": False}, {"injectors": {"defaultRequire": True}},
                        {"client": [], "mixins": ["MyMixin"]}, {"parent": "other.json"}]:
            with self.subTest(**changes):
                self.set_config(**changes)
                self.assertFalse(self.clients())
        self.set_config(mixins=["MyMixin"])
        with self.assertRaisesRegex(Refused, "overlapping"):
            self.clients()

    def test_optional_positioned_callback_is_not_a_mandatory_client(self):
        directive = {"config": "sample.config.json", "environment": "client"}
        key = "?demo.hooks.MyMixin"
        optional = {"package": "demo.hooks", "client": ["MyMixin"], "required": False}

        def optional_clients(env="client", **changes):
            self.put(self.src, MOD_FILE, json.dumps(self.metadata | {
                "mixins": [directive | {"environment": env}]}))
            self.put(self.src, "src/main/resources/sample.config.json", json.dumps(optional | changes))
            tree = scan(self.src)
            facts, layout, _ = profile_check(self.profile(), tree, self.lock.read_bytes())
            return unconditional_clients(tree, layout, facts, include_optional=True)

        self.assertEqual(optional_clients(), [key])
        self.assertFalse(self.clients())
        for geometry in ({"env": "*"}, {"env": "server"}, {"plugin": "demo.Other"},
                         {"required": 0}, {"required": True}, {"client": ["MyMixin", "Other"]},
                         {"refmap": "unknown.json"}, {"mixins": ["More"]}):
            with self.subTest(**geometry):
                self.assertNotIn(key, optional_clients(**geometry))

    def test_positioner_destination_and_types_pinned_in_both_versions(self):
        for target in (True, False):
            members = {row[-2]: row for row in signatures(target)}
            self.assertEqual(members["method_51435"], (
                "net/minecraft/class_332", "m",
                "(Lnet/minecraft/class_327;Ljava/util/List;IILnet/minecraft/class_8000;)V",
                "method_51435", "drawTooltip"))
            self.assertEqual(members["field_41687"], (
                "net/minecraft/class_8001", "f", "Lnet/minecraft/class_8000;", "field_41687", "INSTANCE"))

    def test_unknown_or_stale_profiles(self):
        profile = self.profile()
        for changes in [{"schema": True}, {"kind": "unverified"}, {"acceptAll": True},
                        {"source_tree_sha256": "0"*64}, {"sdk_lock_sha256": "0"*64}]:
            with self.subTest(**changes), self.assertRaises(Refused):
                profile_check(profile | changes, scan(self.src), self.lock.read_bytes())
        self.put(self.src, "untracked/Unexpected.java", "class Unexpected {}")
        with self.assertRaisesRegex(Refused, "unattributed"):
            self.clients()

    def test_exact_mapping_and_loader_ownership(self):
        with self.assertRaisesRegex(Refused, "exact pinned"):
            mapping_inputs(self.profile()["mappings"], self.src, self.root)
        build = self.src / BUILD
        build.write_text(build.read_text().replace(YARN[SOURCE][0], "1.20.1+build.999"))
        with self.assertRaisesRegex(Refused, "Yarn or Loader"):
            self.clients()

    def test_mapping_method_identity_includes_the_nullable_factory(self):
        for target in (True, False):
            rows = signatures(target)
            self.assertEqual([row[-1] for row in rows if row[-2] == "method_43902"],
                             ["tryParse" if target else "of"])
            self.assertEqual({row[-2] for row in rows if row[-1] == "getTooltip"}, {"method_7950"})
        self.assertEqual(len(identity()), 64)


    def test_primary_registration_preserves_author_bytes(self):
        raw = b'{\r\n  "tag":"${literal}",\r\n  "entrypoints": {\r\n    "client":["demo.Example"]}\r\n}'
        updated = add_payload_main(raw, "demo.Receiver")
        self.assertEqual(updated, raw.replace(b'"client"', b'"main": ["demo.Receiver"],\r\n    "client"'))
        for case in (b'{"entrypoints":{"main":[]}}', b'{"entrypoints":{}}',
                     b'{"entrypoints":{"client":[]},"nested":{"entrypoints":{}}}',
                     b'{"entrypoints":{"client":[]},"entrypoints":{}}',
                     b'{"entrypoints":{"client":01}}'):
            with self.subTest(case=case), self.assertRaises(Refused):
                add_payload_main(case, "demo.Receiver")
        with self.assertRaises(Refused):
            add_payload_main(raw, 'demo.Receiver"]')

    def test_requires_common_metadata_and_one_client(self):
        tree = scan(self.src)
        _, layout, _ = profile_check(self.profile(), tree, self.lock.read_bytes())
        metadata = {**self.metadata, "entrypoints": {"client": ["demo.Example"]}, "depends": {"fabric-api": "*"}}
        self.assertEqual(payload_client(metadata, layout, tree), "demo.Example")
        for change in ({"environment": "client"}, {"schemaVersion": True}, {"depends": {}}, {"jars": [{}]},
                       {"languageAdapters": {"alt": "demo.Provider"}}, {"entrypoints": {"client": []}},
                       {"entrypoints": {"client": ["demo.Example"], "main": ["demo.Other"]}},
                       {"entrypoints": {"client": ["demo.Example", "demo.Other"]}},
                       {"entrypoints": {"client": ["demo.Missing"]}},
                       {"entrypoints": {"client": [{"value": "demo.Example"}]}}):
            with self.subTest(change=change):
                self.assertIsNone(payload_client(metadata | change, layout, tree))

    def test_missing_or_complex_wire_never_edits_a_partial_family(self):
        tree = scan(self.src)
        facts, layout, _ = profile_check(self.profile(), tree, self.lock.read_bytes())
        for n in (0, 1, 2):
            evidence = {"payloadCandidates": [{"path": self.units, "line": i} for i in range(n)], "held": []}
            changes, report = apply_payloads(None, tree, layout, facts, evidence, *(None,) * 7)
            self.assertFalse(changes)
            self.assertEqual(report["status"], "HELD" if n else "NOT_APPLICABLE")
            self.assertEqual(len(evidence["held"]), n)


    def test_approvals_are_bound_per_rule(self):
        basis = "f" * 64
        def review(rule):
            return render_json({"schema": 1, "rule": rule, "basis_sha256": basis}).decode()

        parts = [review(r) for r in (TOOLTIP, FOOD, DEBUG)]
        doc = {"kind": BUNDLE, "schema": 1, "basis_sha256": basis, "review_documents_utf8": parts}
        self.assertEqual(approval_map(None, basis), {})
        self.assertEqual(list(approval_map(render_json(doc), basis)), [TOOLTIP, FOOD, DEBUG])
        subset = approval_map(parts[1].encode(), basis)
        self.assertEqual(list(subset), [FOOD])
        self.assertEqual([row["applied"] for row in review_documents(parts, basis, subset)],
                         [False, True, False])
        for rows in ([], parts[:1], parts[::-1], [parts[0], parts[0]], parts + [parts[0]],
                     [parts[0], review("any")], [parts[1], False]):
            with self.subTest(rows=rows), self.assertRaises(Refused):
                approval_map(render_json(doc | {"review_documents_utf8": rows}), basis)
        with self.assertRaises(Refused):
            approval_map(render_json(doc), "a" * 64)
        with self.assertRaises(Refused):
            approval_map(render_json(doc | {"all": True}), basis)
        with self.assertRaises(Refused):
            review_documents(parts[:1], basis, subset)
        with self.assertRaises(Refused):
            review_documents([parts[1] + " "], basis, subset)

    def test_accessor_only_joins_the_mandatory_client_list(self):
        tree = scan(self.src)
        facts, layout, _ = profile_check(self.profile(), tree, self.lock.read_bytes())
        owner, target = "demo.hooks.MyMixin", "demo.hooks.ModPorterRawDebug012345abcdef"
        path, entry = add_debug_accessor(tree, layout, facts, owner, target)
        self.assertEqual(path, "src/main/resources/sample.config.json")
        self.assertEqual(json.loads(entry.contents), self.config | {"client": ["MyMixin", target.split(".")[-1]]})
        self.assertEqual(tree[path].mode, entry.mode)
        for wrong in ("elsewhere.ModPorterRawDebug012345abcdef", "demo.hooks.NotAnAccessor"):
            with self.assertRaises(Refused):
                add_debug_accessor(tree, layout, facts, owner, wrong)
        for changes in [{"required": False}, {"plugin": "demo.plugin"},
                        {"client": ["MyMixin", target.split(".")[-1]]}]:
            with self.subTest(changes=changes), self.assertRaises(Refused):
                self.set_config(**changes)
                add_debug_accessor(scan(self.src), layout, facts, owner, target)

    def test_dispatch_refuses_to_publish_even_with_an_intent_argument(self):
        profile = self.root / "yarn.json"
        profile.write_text(json.dumps(self.profile()))
        pin = sha256(profile.read_bytes()).hexdigest()
        cli = Path(__file__).resolve().parents[1] / "fabric_h1_dispatch.py"
        out = self.root / "output"
        args = [sys.executable, "-B", str(cli), "port", "--src", str(self.src), "--to", TARGET,
                "--profile", str(profile), "--trusted-profile-sha256", pin, "--lock", str(self.lock),
                "--intent", str(profile), "--trusted-intent-sha256", pin, "--out", str(out)]
        proc = subprocess.run(args, text=True, capture_output=True, timeout=12)
        self.assertEqual(proc.returncode, 2, proc.stderr)
        self.assertIn("not a completed source port", proc.stderr)
        self.assertFalse(out.exists())
        self.assertFalse(proc.stdout)
