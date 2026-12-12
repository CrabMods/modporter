"""Run only Fabric migration tests: python3 -B -m unittest discover -s scripts/fabric_tests."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
from fabric.route import BUILD, MOD_FILE, RECEIPT, SETTINGS, WRAPPER, build_template, scan, settings_template, tree_digest


class FabricPortTests(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.src = self.root / "input"
        self.src.mkdir()
        self.lock = self.root / "fabric-sdk.json"
        self.wrapper_jar = b"synthetic fake fixture; not a runnable wrapper JAR"
        self.lock.write_text(json.dumps({"schema": 1, "targets": {
            "1.21.1": {"loader": "0.16.14", "loom": "1.14.4", "gradle": "8.14.4", "gradle_sha256": "2"*64,
                       "wrapper_jar_sha256": hashlib.sha256(self.wrapper_jar).hexdigest()},
            "26.1.2": {"loader": "0.18.6", "loom": "1.15.5", "gradle": "9.4.0", "gradle_sha256": "3"*64,
                       "wrapper_jar_sha256": hashlib.sha256(self.wrapper_jar).hexdigest()},
        }}))
        self.initializer = "src/main/java/demo/Example.java"
        self.put(self.src, BUILD, build_template("1.20.1"))
        self.put(self.src, SETTINGS, settings_template("fixturemod"))
        self.put(self.src, "gradle.properties", "minecraft_version=1.20.1\nloader_version=0.14.21\nloom_version=1.14.4\nmaven_group=demo\nmod_version=0.1.0\n")
        self.put(self.src, WRAPPER, "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n")
        self.put(self.src, "gradle/wrapper/gradle-wrapper.jar", self.wrapper_jar)
        self.put(self.src, "gradlew", "#!/bin/sh\necho simulated\n")
        self.put(self.src, "gradlew.bat", "@echo simulated\n")
        self.put(self.src, self.initializer, """package demo;
import net.fabricmc.api.ModInitializer;
public final class Example implements ModInitializer {
    @Override
    public void onInitialize() {}
}
""")
        self.metadata = {"schemaVersion": 1, "id": "fixturemod", "version": "0.1.0", "environment": "*",
                         "depends": {"minecraft": "1.20.1", "fabricloader": ">=0.14.21", "java": ">=17"},
                         "entrypoints": {"main": ["demo.Example"]}}
        self.put(self.src, MOD_FILE, json.dumps(self.metadata))

    @staticmethod
    def put(root, rel, data):
        f = root / rel
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_bytes(data.encode() if isinstance(data, str) else data)
        return f

    def cli(self, command, src=None, out=None, target=None, original=None, *, handoff=()):
        args = [sys.executable, "-B", str(SCRIPTS / "fabric_port.py"), command, "--src", str(src or self.src)]
        if out is not None:
            args += ["--out", str(out)]
        if command in ("plan", "port", "chain"):
            args += ["--lock", str(self.lock)]
        if target is not None:
            args += ["--to", target]
        if original is not None:
            args += ["--original", str(original)]
        return subprocess.run(args + list(handoff), text=True, capture_output=True, timeout=10)

    def test_exact_intermediate_tree_receipt_produces_second_artifact(self):
        out = self.root / "two-outputs"
        result = self.cli("chain", out=out)
        self.assertEqual(0, result.returncode, result.stderr)
        stage1, stage2 = (out / name for name in ("fabric-1.21.1", "fabric-26.1.2"))
        one, two = map(lambda p: json.loads((p / RECEIPT).read_bytes()), (stage1, stage2))
        self.assertEqual(one["target_tree_sha256"], two["source_tree_sha256"])
        self.assertEqual(hashlib.sha256((stage1 / RECEIPT).read_bytes()).hexdigest(), two["previous_receipt_sha256"])
        self.assertEqual("NOT_VERIFIED", two["strict"])
        self.assertEqual("NOT_RUN", two["native_runtime"])
        self.assertIn("mappings loom.officialMojangMappings()", (stage1 / BUILD).read_text())
        self.assertIn("modImplementation", (stage1 / BUILD).read_text())
        self.assertIn("net.fabricmc.fabric-loom'", (stage2 / BUILD).read_text())
        self.assertNotIn("officialMojangMappings", (stage2 / BUILD).read_text())
        self.assertNotIn("modImplementation", (stage2 / BUILD).read_text())
        self.assertEqual(">=25", json.loads((stage2 / MOD_FILE).read_bytes())["depends"]["java"])
        self.assertIn("distributionSha256Sum=" + "3"*64, (stage2 / WRAPPER).read_text())
        self.assertEqual((stage2 / self.initializer).read_bytes(), (self.src / self.initializer).read_bytes())
        self.assertEqual(self.metadata, json.loads((self.src / MOD_FILE).read_bytes()))
        self.assertFalse((self.src / RECEIPT).exists())

    def test_original_1_21_oracle_requires_the_prior_output_and_mutation_refuses(self):
        mid = self.root / "middle"
        result = self.cli("port", out=mid, target="1.21.1")
        self.assertEqual(0, result.returncode, result.stderr)
        end = self.root / "end"
        (mid / RECEIPT).unlink()
        missing = self.cli("port", mid, end, "26.1.2")
        self.assertEqual(2, missing.returncode, missing.stderr)
        self.assertIn("actual first-hop", missing.stderr)
        self.assertFalse(end.exists())
        original = self.root / "original-mid"
        result = self.cli("port", out=original, target="1.21.1")
        self.assertEqual(0, result.returncode, result.stderr)
        (original / self.initializer).write_text((original / self.initializer).read_text() + "// content mutation")
        changed = self.cli("port", original, end, "26.1.2")
        self.assertEqual(2, changed.returncode)
        self.assertIn("artifact bytes or file modes changed", changed.stderr)
        self.assertFalse(end.exists())

    def test_refuses_forge_and_unknown_mixin_without_creating_output(self):
        original = (self.src / MOD_FILE).read_bytes()
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"mixins": ["test.mixins.json"]}))
        out = self.root / "output"
        result = self.cli("chain", out=out)
        self.assertEqual(2, result.returncode)
        self.assertIn("Mixin targets/refmaps", result.stderr)
        self.assertFalse(out.exists())
        self.put(self.src, MOD_FILE, original)
        self.put(self.src, BUILD, "plugins { id 'net.neoforged.moddev' }")
        result = self.cli("chain", out=out)
        self.assertEqual(2, result.returncode)
        self.assertIn("recognized Fabric Loom", result.stderr)
        self.assertFalse(out.exists())

    def test_separate_replay_requires_original_and_detects_self_authored_receipt(self):
        mid = self.root / "middle-output"
        out = self.root / "end-output"
        first = self.cli("port", out=mid, target="1.21.1")
        self.assertEqual(0, first.returncode, first.stderr)
        without = self.cli("port", mid, out, "26.1.2")
        self.assertEqual(2, without.returncode)
        self.assertIn("--original", without.stderr)
        self.assertFalse(out.exists())
        second = self.cli("port", mid, out, "26.1.2", self.src)
        self.assertEqual(0, second.returncode, second.stderr)

        # A locally edited receipt is not authentication even if tree digest still matches.
        f = mid / RECEIPT
        f.write_text(f.read_text().replace("NOT_VERIFIED", "STRICT_PASS"))
        refusal = self.cli("port", mid, self.root / "false-pass", "26.1.2", self.src)
        self.assertEqual(2, refusal.returncode)
        self.assertIn("does not match replay", refusal.stderr)
        self.assertFalse((self.root / "false-pass").exists())

    def test_inspection_is_nonapproval_and_icons_require_packaged_resource_root(self):
        icon = "assets/fixturemod/img.png"
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"icon": icon}))
        root_icon = self.put(self.src, icon, b"not in shipping resources")
        info = self.cli("inspect")
        self.assertEqual(0, info.returncode, info.stderr)
        status = json.loads(info.stdout)
        self.assertNotIn("enabled_hop", status)
        self.assertEqual("INSPECT_ONLY", status["static_scan"])
        out = self.root / "output"
        reject = self.cli("chain", out=out)
        self.assertEqual(2, reject.returncode)
        self.assertIn("missing from packaged resources", reject.stderr)
        root_icon.unlink()
        self.put(self.src, "src/main/resources/" + icon, b"example icon")
        accepted = self.cli("chain", out=out)
        self.assertEqual(0, accepted.returncode, accepted.stderr)
        self.assertTrue((out / "fabric-26.1.2/src/main/resources" / icon).exists())

    def test_bad_unicode_scalar_is_graceful_refusal(self):
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"description": "\ud800"}))
        result = self.cli("chain", out=self.root / "out")
        self.assertEqual(2, result.returncode)
        self.assertIn("invalid Unicode scalar", result.stderr)
        self.assertNotIn("Traceback", result.stderr)

    def test_replay_refuses_valid_looking_rehashed_tree_after_source_tampering(self):
        mid, out = self.root / "middle", self.root / "out"
        result = self.cli("port", out=mid, target="1.21.1")
        self.assertEqual(0, result.returncode, result.stderr)
        self.put(mid, self.initializer, (mid / self.initializer).read_text() + "// modified after first hop")
        receipt = json.loads((mid / RECEIPT).read_bytes())
        receipt["target_tree_sha256"] = tree_digest(scan(mid))
        self.put(mid, RECEIPT, json.dumps(receipt))
        false = self.cli("port", mid, out, "26.1.2", self.src)
        self.assertEqual(2, false.returncode)
        self.assertIn("does not match replay", false.stderr)
        self.assertFalse(out.exists())

    def server_fixture(self, group, mod_id, environment, keep_main):
        server_path = f"src/main/java/{group}/ServerStart.java"
        self.put(self.src, server_path, f"""package {group};
import net.fabricmc.api.DedicatedServerModInitializer;
public final class ServerStart implements DedicatedServerModInitializer {{
    @Override
    public void onInitializeServer() {{}}
}}
""")
        self.put(self.src, SETTINGS, settings_template(mod_id))
        if not keep_main and (self.src / self.initializer).exists():
            (self.src / self.initializer).unlink()
        entries = ({"main": ["demo.Example"]} if keep_main else {}) | {"server": [f"{group}.ServerStart"]}
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {
            "id": mod_id, "environment": environment, "entrypoints": entries}))
        return server_path, entries

    def test_route_catalog_and_plan_do_not_write_source_or_target(self):
        run = subprocess.run([sys.executable, "-B", str(SCRIPTS / "fabric_port.py"), "routes"],
                             text=True, capture_output=True, timeout=10)
        self.assertEqual(run.returncode, 0, run.stderr)
        rows = json.loads(run.stdout)["routes"]
        self.assertEqual([r["target_profile"]["javaRelease"] for r in rows], [21, 25])
        self.assertEqual([r["status"] for r in rows], ["SOURCE_ONLY_EXPERIMENTAL"] * 2)
        plan = self.cli("plan", target="1.21.1")
        self.assertEqual(plan.returncode, 0, plan.stderr)
        report = json.loads(plan.stdout)
        self.assertFalse(report["output_written"])
        output = self.root / "written"
        port = self.cli("port", out=output, target="1.21.1")
        self.assertEqual(port.returncode, 0, port.stderr)
        self.assertEqual(report["target_tree_sha256"], json.loads(port.stdout)["target_tree_sha256"])
        self.assertFalse((self.src / RECEIPT).exists())

    def test_two_unrelated_named_inputs_keep_authored_server_entrypoint_bytes(self):
        for group, mod_id, server_env, keep_main in (
            ("nautilus", "lunar-test", "server", True),
            ("quartz", "forest_water", "*", False),
        ):
            with self.subTest(mod_id=mod_id):
                p, entries = self.server_fixture(group, mod_id, server_env, keep_main)
                out = self.root / mod_id
                result = self.cli("chain", out=out)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(json.loads(result.stdout)["artifact_build"], "NOT_RUN")
                for folder in ("fabric-1.21.1", "fabric-26.1.2"):
                    stage = out / folder
                    doc = json.loads((stage / MOD_FILE).read_bytes())
                    self.assertEqual(doc["entrypoints"], entries)
                    self.assertEqual(doc["environment"], server_env)
                    self.assertEqual((stage / p).read_bytes(), (self.src / p).read_bytes())
                (self.src / p).unlink()

    def test_server_body_and_duplicate_initializer_fail_closed(self):
        path, ep = self.server_fixture("generic", "boring_mod", "*", True)
        f = self.src / path
        before = f.read_text()
        out = self.root / "block"
        f.write_text(before.replace("onInitializeServer() {}", "onInitializeServer() { java.lang.System.nanoTime(); }"))
        result = self.cli("chain", out=out)
        self.assertEqual(result.returncode, 2)
        self.assertIn("SDK-backed Java/API migration", result.stderr)
        self.assertFalse(out.exists())
        f.write_text(before)
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {
            "id": "boring_mod", "entrypoints": ep | {"server": ["demo.Example"]}}))
        result = self.cli("chain", out=out)
        self.assertEqual(result.returncode, 2)
        self.assertIn("one Java owner cannot stand for several initializer kinds", result.stderr)
        self.assertFalse(out.exists())

    def test_non_client_owner_is_not_reclassified_as_server(self):
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"environment": "client",
            "entrypoints": {"client": ["demo.Example"]}}))
        out = self.root / "wrong-lane"
        plan = self.cli("plan", target="1.21.1")
        self.assertEqual(plan.returncode, 2)
        self.assertIn("client: initializer requires SDK-backed Java/API migration", plan.stderr)
        blocked = self.cli("port", out=out, target="1.21.1")
        self.assertEqual(blocked.returncode, 2)
        self.assertFalse(out.exists())

    def test_production_run_has_no_candidate_fixture_dependency(self):
        cmd = [sys.executable, "-B", str(SCRIPTS / "fabric_port.py"), "--help"]
        result = subprocess.run(cmd, text=True, capture_output=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("{routes,handoff-binding,inspect,plan,port,chain}", result.stdout)
        for module in (SCRIPTS / "fabric",):
            self.assertEqual({p.name for p in module.glob("*.py")}, {
                "__init__.py", "artifact.py", "catalog.py", "effective.py", "route.py",
                "qualified_layout.py", "qualified_h1.py", "yarn_h1.py", "yarn_layout.py", "yarn_list.py", "yarn_ui.py",
            })
        self.assertNotIn("fabric_review_fixtures", (SCRIPTS / "fabric_port.py").read_text())
        for p in (SCRIPTS / "fabric_h1_dispatch.py", SCRIPTS / "fabric/yarn_h1.py", SCRIPTS / "fabric/yarn_layout.py",
                  SCRIPTS / "fabric/yarn_list.py", SCRIPTS / "fabric_yarn_list.py",
                  SCRIPTS / "fabric/yarn_ui.py", SCRIPTS / "fabric_yarn_ui.py",
                  *(SCRIPTS / "fabric/yarn/ui").rglob("*.java.template"),
                  *(SCRIPTS / "fabric/yarn").glob("*.java")):
            self.assertNotIn("fabric_review_fixtures", p.read_text())

        # Run the real entry point with the fixture tree physically impossible to import.
        production = self.root / "producer-only"
        shutil.copytree(SCRIPTS / "fabric", production / "fabric")
        shutil.copyfile(SCRIPTS / "fabric_port.py", production / "fabric_port.py")
        output = self.root / "without-fixtures"
        producer = [sys.executable, "-B", str(production / "fabric_port.py")]
        port = subprocess.run(producer + ["chain", "--src", str(self.src), "--out", str(output),
                              "--lock", str(self.lock)], capture_output=True, text=True, timeout=10)
        self.assertEqual(port.returncode, 0, port.stderr)
        self.assertEqual(json.loads(port.stdout)["artifact_build"], "NOT_RUN")
        forbidden = subprocess.run(producer + ["fixture-review"], capture_output=True, text=True, timeout=10)
        self.assertEqual(forbidden.returncode, 2)
        self.assertIn("invalid choice", forbidden.stderr)

    def test_rejects_repeated_or_escaped_wrapper_build_override(self):
        for extra in ("distributionUrl=https://services.gradle.org/distributions/gradle-8.14.4-bin.zip",
                      "distribution\\u0055rl=custom-value"):
            self.put(self.src, WRAPPER, "distributionUrl=https://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"+extra)
            reject = self.cli("chain", out=self.root / "not-written")
            self.assertEqual(2, reject.returncode)
            self.assertIn("wrapper property", reject.stderr)
            self.assertFalse((self.root / "not-written").exists())

    def test_sdk_lock_change_or_output_collision_does_not_overwrite(self):
        mid = self.root / "actual-mid"
        result = self.cli("port", out=mid, target="1.21.1")
        self.assertEqual(0, result.returncode, result.stderr)
        self.lock.write_text(self.lock.read_text() + "\n")
        refuse = self.cli("port", mid, self.root / "changed", "26.1.2")
        self.assertEqual(2, refuse.returncode)
        self.assertIn("SDK lock differs", refuse.stderr)
        before = (mid / RECEIPT).read_bytes()
        refuse = self.cli("port", out=mid, target="1.21.1")
        self.assertEqual(2, refuse.returncode)
        self.assertIn("already exists", refuse.stderr)
        self.assertEqual(before, (mid / RECEIPT).read_bytes())

    def test_rejects_unknown_initializer_and_manifest_duplicates(self):
        out = self.root / "output"
        java = (self.src / self.initializer).read_text().replace("onInitialize() {}", "onInitialize() { new MigratingObject(); }")
        self.put(self.src, self.initializer, java)
        result = self.cli("chain", out=out)
        self.assertEqual(2, result.returncode)
        self.assertIn("SDK-backed Java/API migration", result.stderr)
        self.put(self.src, MOD_FILE, '{"schemaVersion":1,"id":"fixturemod","id":"conflicting"}')
        result = self.cli("inspect")
        self.assertEqual(2, result.returncode)
        self.assertIn("duplicate JSON key", result.stderr)
        self.assertFalse(out.exists())

    def test_link_and_in_tree_output_are_refused(self):
        in_tree = self.src / "inside"
        result = self.cli("chain", out=in_tree)
        self.assertEqual(2, result.returncode)
        self.assertIn("outside the input tree", result.stderr)
        self.assertFalse(in_tree.exists())
        if not hasattr(Path, "symlink_to"):
            self.skipTest("symlinks unavailable")
        (self.src / "link").symlink_to(self.lock)
        result = self.cli("inspect")
        self.assertEqual(2, result.returncode)
        self.assertIn("nonregular file", result.stderr)


if __name__ == "__main__":
    unittest.main()
