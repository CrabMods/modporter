"""Unit and negative tests for hardened fabric-26.2-to-fabric-26.1.2 verifier gates.

Covers every defect audited in Items 9, 10, 11, and 12:
- Item 9: controlFabric2612 with exitCode=0, passed=False, status=FAILED NEVER passes the gate.
- Item 10 (line 389): NEVER returns True with 0 server passes, 0 refusals, 0 Xvfb, or failed control.
- Item 10 (line 248): missing/malformed manifest entry raises ManifestValidationError (no silent continue).
- Item 10 (line 266): nonzero exit + errors WITHOUT exact ModPorter refusal tags fails refusal verification.
- Item 10 (lines 259-270/349): full-tree snapshot catches non-Java mutations (mixin JSON, resources, added/deleted files).
- Item 10 (lines 208-237): refusing to derive warning budgets from a FAILED control or unexpected control warns.
- Item 11: missing gradle-wrapper.jar (`Unable to access jarfile`) or invalid JDK (`Java home supplied is invalid`)
  NEVER classifies as `upstreamVerifiedBroken` (always `input_or_env_blocked`).
- Item 12: Xvfb pre-check honestly preserves headless errors/warnings and classifies as `early_precheck_only`.
"""
from __future__ import annotations

from pathlib import Path
import copy
import hashlib
import io
import json
import sys
import tarfile
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verifier_gates as vg


def _clean_vanilla_console(run_dir: str) -> str:
    return "\n".join([
        "WARNING: A restricted method in java.lang.System has been called",
        f"WARNING: java.lang.System::load has been called by com.sun.jna.Native in an unnamed module (file:{run_dir}/libraries/net/java/dev/jna/jna/5.17.0/jna-5.17.0.jar)",
        "WARNING: Use --enable-native-access=ALL-UNNAMED to avoid a warning for callers in this module",
        "WARNING: Restricted methods will be blocked in a future release unless native access is enabled",
        "WARNING: A terminally deprecated method in sun.misc.Unsafe has been called",
        f"WARNING: sun.misc.Unsafe::objectFieldOffset has been called by org.joml.MemUtil$MemUtilUnsafe (file:{run_dir}/libraries/org/joml/joml/1.10.8/joml-1.10.8.jar)",
        "WARNING: Please consider reporting this to the maintainers of class org.joml.MemUtil$MemUtilUnsafe",
        "WARNING: sun.misc.Unsafe::objectFieldOffset will be removed in a future release",
        '[05:08:39] [Server thread/WARN]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!',
        '[05:08:39] [Server thread/WARN]: The server will make no attempt to authenticate usernames. Beware.',
        '[05:08:39] [Server thread/WARN]: While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.',
        '[05:08:39] [Server thread/WARN]: To change this, set "online-mode" to "true" in the server.properties file.',
        '[05:08:45] [Server thread/INFO]: Done (6.000s)! For help, type "help"',
    ])


def _clean_vanilla_game() -> str:
    return "\n".join([
        '[05:08:39] [Server thread/WARN]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!',
        '[05:08:39] [Server thread/WARN]: The server will make no attempt to authenticate usernames. Beware.',
        '[05:08:39] [Server thread/WARN]: While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.',
        '[05:08:39] [Server thread/WARN]: To change this, set "online-mode" to "true" in the server.properties file.',
        '[05:08:45] [Server thread/INFO]: Done (6.000s)! For help, type "help"',
    ])


def _valid_summary() -> dict:
    return {
        "checks": {
            "rules_check": {"passed": True},
            "smoke_cold_gate": {"passed": True},
        },
        "junit": {"tests": 52, "failures": 0, "errors": 0, "skipped": 0},
        "kotlinWarnings": [],
        "controlFabric2612": {
            "status": "PASSED",
            "passed": True,
            "boot1": {"exitCode": 0, "passed": True},
            "boot2": {"exitCode": 0, "passed": True},
        },
        "totals": {
            "serverVerified": 17,
            "portFailures": 0,
            "refusalControlsTotal": 21,
            "refusalControlsPassed": 21,
            "refusalControlsAtomicFullTree": 21,
            "xvfbPrechecksTotal": 4,
            "xvfbPrechecksPassed": 4,
        },
    }


class VerifierGatesTest(unittest.TestCase):
    def test_item9_exit0_passed_false_control_never_passes_gate(self) -> None:
        summary = _valid_summary()
        # Exact M9 defect shape: exitCode=0 on both boots, yet control passed=False, status=FAILED
        summary["controlFabric2612"] = {
            "status": "FAILED",
            "passed": False,
            "boot1": {"exitCode": 0, "passed": False},
            "boot2": {"exitCode": 0, "passed": False},
        }
        ok, reasons = vg.evaluate_final_gate(summary)
        self.assertFalse(ok)
        self.assertTrue(any("control_failed" in r for r in reasons), reasons)

    def test_item10_gate_rejects_zero_server_zero_refusals_zero_xvfb(self) -> None:
        ok, reasons = vg.evaluate_final_gate(_valid_summary())
        self.assertTrue(ok, reasons)

        for field, expected_frag in (
            ("serverVerified", "server_verified_below_min"),
            ("refusalControlsTotal", "refusals_below_min"),
            ("xvfbPrechecksTotal", "xvfb_below_min"),
        ):
            s = _valid_summary()
            s["totals"][field] = 0
            if field == "refusalControlsTotal":
                s["totals"]["refusalControlsPassed"] = 0
                s["totals"]["refusalControlsAtomicFullTree"] = 0
            if field == "xvfbPrechecksTotal":
                s["totals"]["xvfbPrechecksPassed"] = 0
            ok_case, reasons_case = vg.evaluate_final_gate(s)
            self.assertFalse(ok_case, f"Expected failure for {field}=0")
            self.assertTrue(any(expected_frag in r for r in reasons_case), reasons_case)

    def test_item10_manifest_validation_fails_loudly_on_missing_or_invalid(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "mod-a").mkdir()
            valid = vg.validate_manifest_entries([{"label": "mod-a"}], root)
            self.assertEqual(len(valid), 1)

            with self.assertRaises(vg.ManifestValidationError):
                vg.validate_manifest_entries([{"label": "mod-a"}, {"label": "missing-mod"}], root)
            with self.assertRaises(vg.ManifestValidationError):
                vg.validate_manifest_entries([], root)
            with self.assertRaises(vg.ManifestValidationError):
                vg.validate_manifest_entries([{"label": ""}], root)
            with self.assertRaises(vg.ManifestValidationError):
                vg.validate_manifest_entries([{"label": "mod-a"}, {"label": "mod-a"}], root)

    def test_item10_refusal_requires_exact_structured_tags_and_full_tree_zero_write(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            proj = Path(td) / "proj"
            (proj / "src" / "main" / "resources").mkdir(parents=True)
            (proj / "src" / "main" / "resources" / "mod.mixins.json").write_text('{"package":"a"}', encoding="utf-8")
            (proj / "settings.gradle").write_text("rootProject.name='demo'\n", encoding="utf-8")

            before = vg.snapshot_directory_tree(proj)
            after_same = vg.snapshot_directory_tree(proj)
            same_diff = vg.compare_tree_snapshots(before, after_same)
            self.assertTrue(same_diff["identical"])

            # 1. Valid structured ModPorter refusal + full-tree zero write -> PASS
            good_pr = {
                "portExit": 1,
                "errors": 1,
                "refusals": [
                    "- <project>/src/main/java/A.java:10 [fabric-26.2-to-fabric-26.1.2.validate.no-262-only-apis] [MISSING_TARGET_SDK] Missing API."
                ],
            }
            good_res = vg.verify_refusal_record(good_pr, same_diff)
            self.assertTrue(good_res["refusalPassed"], good_res)

            for diff in ({"identical": True}, dict(same_diff, identical="true"),
                         dict(same_diff, modified=["build.gradle"]), dict(same_diff, fileCountBefore=0)):
                self.assertFalse(vg.verify_refusal_record(good_pr, diff)["refusalPassed"])
            for invalid in (dict(good_pr, portExit=None), dict(good_pr, portExit="1"),
                            dict(good_pr, fullTreeZeroWrite=False)):
                self.assertFalse(vg.verify_refusal_record(invalid, same_diff)["refusalPassed"])

            # 2. Nonzero exit + errors WITHOUT structured refusal tags (e.g. JVM crash / generic exception) -> FAIL
            crash_pr = {
                "portExit": 1,
                "errors": 1,
                "refusals": ["Exception in thread main java.lang.NullPointerException"],
            }
            crash_res = vg.verify_refusal_record(crash_pr, same_diff)
            self.assertFalse(crash_res["refusalPassed"])
            self.assertFalse(crash_res["hasExactRefusalTags"])

            # 3. Unknown category tag -> FAIL
            bad_cat_pr = {
                "portExit": 1,
                "errors": 1,
                "refusals": [
                    "- <project>/src/main/java/A.java:10 [fabric-26.2-to-fabric-26.1.2.api.foo] [UNKNOWN_TAG] oops"
                ],
            }
            self.assertFalse(vg.verify_refusal_record(bad_cat_pr, same_diff)["refusalPassed"])

            # 4. Non-Java file mutation (mixin JSON) caught by full-tree snapshot -> FAIL
            (proj / "src" / "main" / "resources" / "mod.mixins.json").write_text('{"package":"mutated"}', encoding="utf-8")
            mut_diff = vg.compare_tree_snapshots(before, vg.snapshot_directory_tree(proj))
            self.assertFalse(mut_diff["identical"])
            self.assertIn("src/main/resources/mod.mixins.json", mut_diff["modified"])
            self.assertFalse(vg.verify_refusal_record(good_pr, mut_diff)["refusalPassed"])

            # 5. Added stray file caught by full-tree snapshot -> FAIL
            (proj / "src" / "main" / "resources" / "mod.mixins.json").write_text('{"package":"a"}', encoding="utf-8")
            (proj / "stray.tmp").write_text("leaked", encoding="utf-8")
            add_diff = vg.compare_tree_snapshots(before, vg.snapshot_directory_tree(proj))
            self.assertFalse(add_diff["identical"])
            self.assertIn("stray.tmp", add_diff["added"])
            self.assertFalse(vg.verify_refusal_record(good_pr, add_diff)["refusalPassed"])

            # 6. Explicit project_root parity matching for arbitrary output paths (non-nat-ported)
            raw_rep = (
                "**Total changes**: 0\n**Total errors**: 1\n"
                "- /tmp/custom-work/refusal-case/out/src/main/java/A.java:10 "
                "[fabric-26.2-to-fabric-26.1.2.validate.no-262-only-apis] [MISSING_TARGET_SDK] Missing API.\n"
            )
            parity_res = vg.verify_refusal_record(
                good_pr, same_diff, report_text=raw_rep, project_root="/tmp/custom-work/refusal-case/out"
            )
            self.assertTrue(parity_res["refusalPassed"], parity_res)

    def test_item10_refuses_to_derive_budgets_from_failed_or_unexpected_control(self) -> None:
        run_dir = "/tmp/fake-run"
        clean_raw = {
            "label": "control-fabric-26.1.2",
            "boot1": {"exitCode": 0, "timedOut": False, "modLoaded": True, "_consoleText": _clean_vanilla_console(run_dir), "_gameText": _clean_vanilla_game(), "_runDir": run_dir},
            "boot2": {"exitCode": 0, "timedOut": False, "modLoaded": True, "_consoleText": _clean_vanilla_console(run_dir), "_gameText": _clean_vanilla_game(), "_runDir": run_dir},
        }
        ctrl_ok, budgets_ok = vg.audit_vanilla_control_and_extract_budgets(clean_raw)
        self.assertTrue(ctrl_ok["passed"], ctrl_ok)
        self.assertEqual(ctrl_ok["status"], "PASSED")
        self.assertEqual(len(budgets_ok), 16)  # 8 JDK 25 stderr warnings x 2 boots

        # Failed control with unexpected structured WARN must NOT produce budgets
        bad_raw = {
            "label": "control-fabric-26.1.2",
            "boot1": {
                "exitCode": 0, "timedOut": False, "modLoaded": True,
                "_consoleText": _clean_vanilla_console(run_dir) + "\n[05:08:40] [Server thread/WARN]: Unexpected broken datapack",
                "_gameText": _clean_vanilla_game(),
                "_runDir": run_dir,
            },
            "boot2": {"exitCode": 0, "timedOut": False, "modLoaded": True, "_consoleText": _clean_vanilla_console(run_dir), "_gameText": _clean_vanilla_game(), "_runDir": run_dir},
        }
        ctrl_bad, budgets_bad = vg.audit_vanilla_control_and_extract_budgets(bad_raw)
        self.assertFalse(ctrl_bad["passed"])
        self.assertEqual(ctrl_bad["status"], "FAILED")
        self.assertEqual(budgets_bad, {})

        # Direct call to derive_budgets_from_verified_control on a FAILED control raises ControlGateError
        with self.assertRaises(vg.ControlGateError):
            vg.derive_budgets_from_verified_control(
                {"status": "FAILED", "passed": False, "boot1": {"exitCode": 0, "passed": False}, "boot2": {"exitCode": 0, "passed": False}},
                {("console", "boot1"): _clean_vanilla_console(run_dir)},
            )

    def test_item11_missing_wrapper_and_invalid_jdk_never_classify_as_upstream_broken(self) -> None:
        wrapper_log = "Error: Unable to access jarfile /work/mod/gradle/wrapper/gradle-wrapper.jar\n"
        r1 = vg.classify_build_failure(wrapper_log, wrapper_log, ctrl_build_passed=False)
        self.assertEqual(r1["classification"], "input_or_env_blocked")
        self.assertEqual(r1["blockReason"], "missing_gradle_wrapper_jar")
        self.assertFalse(r1["reachedCompilation"])

        jdk_log = "Value '/usr/lib/jvm/java-25-openjdk' given for org.gradle.java.home Gradle property is invalid (Java home supplied is invalid)\n"
        r2 = vg.classify_build_failure(jdk_log, jdk_log, ctrl_build_passed=False)
        self.assertEqual(r2["classification"], "input_or_env_blocked")
        self.assertEqual(r2["blockReason"], "invalid_java_home")
        self.assertFalse(r2["reachedCompilation"])

        # Genuine upstream compilation error DOES classify as upstreamVerifiedBroken
        javac_log = "> Task :compileJava FAILED\nFoo.java:12: error: cannot find symbol\n"
        r3 = vg.classify_build_failure(javac_log, javac_log, ctrl_build_passed=False)
        self.assertEqual(r3["classification"], "upstreamVerifiedBroken")
        self.assertTrue(r3["reachedCompilation"])

        # Upstream passes, port fails -> port_build_failed
        r4 = vg.classify_build_failure(javac_log, "BUILD SUCCESSFUL", ctrl_build_passed=True)
        self.assertEqual(r4["classification"], "port_build_failed")

    def test_item12_xvfb_dual_channel_non_canonical_client_diags_no_whitelist(self) -> None:
        vanilla_console = "\n".join([
            "WARNING: A restricted method in java.lang.System has been called",
            "[09:00:12] [main/INFO] (FabricLoader) Loading 50 mods:",
            "\t- fabric-api 0.155.5+26.1.2",
            "[09:00:21] [Download-1/ERROR] (Minecraft) Failed to fetch user properties",
            "[09:00:23] [Render thread/ERROR] (Minecraft) Error while loading the narrator",
            "[09:00:27] [Render thread/ERROR] (Minecraft) Error starting SoundSystem. Turning off sounds & music",
            "[09:00:28] [Render thread/INFO] (Minecraft) Created: 1024x1024x0 minecraft:textures/atlas/blocks.png-atlas",
        ])
        vanilla_game = "\n".join([
            "[09:00:12] [main/INFO] (FabricLoader) Loading 50 mods:",
            "\t- fabric-api 0.155.5+26.1.2",
            "[09:00:21] [Download-1/ERROR] (Minecraft) Failed to fetch user properties",
            "[09:00:23] [Render thread/ERROR] (Minecraft) Error while loading the narrator",
            "[09:00:27] [Render thread/ERROR] (Minecraft) Error starting SoundSystem. Turning off sounds & music",
            "[09:00:28] [Render thread/INFO] (Minecraft) Created: 1024x1024x0 minecraft:textures/atlas/blocks.png-atlas",
        ])
        ctrl_rep, budgets = vg.audit_vanilla_xvfb_control(vanilla_console, vanilla_game, expected_mod_id="fabric-api")
        self.assertTrue(ctrl_rep["passed"], ctrl_rep)
        self.assertEqual(ctrl_rep["verificationTier"], "early_precheck_only")
        self.assertEqual(ctrl_rep["parserMode"], "dual-channel-non-canonical-no-whitelist")

        # 1. Zero-whitelist check: WITHOUT matched vanilla control budgets, headless errors MUST FAIL!
        no_budget = vg.audit_xvfb_client_log(
            vanilla_console.replace("fabric-api 0.155.5+26.1.2", "fabric-tab 2.2.0"),
            vanilla_game.replace("fabric-api 0.155.5+26.1.2", "fabric-tab 2.2.0"),
            expected_mod_id="fabric-tab",
            vanilla_client_budgets={},
        )
        self.assertFalse(no_budget["passedPrecheck"])
        self.assertTrue(no_budget["blockingErrors"], no_budget)
        self.assertTrue(no_budget["blockingWarns"], no_budget)

        # 2. Matched fresh vanilla control budgets -> PASSES (Download-2 normalizes to Download-N)
        mod_console = vanilla_console.replace("fabric-api 0.155.5+26.1.2", "fabric-tab 2.2.0").replace("Download-1", "Download-2")
        mod_game = vanilla_game.replace("fabric-api 0.155.5+26.1.2", "fabric-tab 2.2.0").replace("Download-1", "Download-2")
        matched = vg.audit_xvfb_client_log(
            mod_console, mod_game, expected_mod_id="fabric-tab", vanilla_client_budgets=budgets
        )
        self.assertEqual(matched["verificationTier"], "early_precheck_only")
        self.assertTrue(matched["passedPrecheck"], matched)
        self.assertEqual(len(matched["blockingErrors"]), 0)
        self.assertEqual(len(matched["blockingWarns"]), 0)
        self.assertGreaterEqual(len(matched["exemptByVanillaControl"]), 7)

        # 3. Non-canonical console-only diagnostics MUST be caught (proves dual-channel + non-canonical parsing!)
        for bad_line, expect_bucket in (
            ("[ERROR] missing client shader", "blockingErrors"),
            ("[Render thread/warn] missing texture sprite", "blockingWarns"),
            ("2026-12-27T09:00:25Z main ERROR broken atlas", "blockingErrors"),
            ("java.lang.IllegalStateException: client crash", "blockingErrors"),
            ("SLF4J(W): stray logger binding", "blockingWarns"),
            ("[Render thread/CRIT] unknown severity level", "blockingErrors"),
        ):
            bad_res = vg.audit_xvfb_client_log(
                mod_console + "\n" + bad_line,
                mod_game,
                expected_mod_id="fabric-tab",
                vanilla_client_budgets=budgets,
            )
            self.assertFalse(bad_res["passedPrecheck"], f"Expected failure for {bad_line!r}")
            self.assertTrue(bad_res[expect_bucket], f"Expected {expect_bucket} for {bad_line!r}: {bad_res}")

        # 4. Budget overflow (extra unmatched headless error occurrence) MUST fail closed
        overflow = vg.audit_xvfb_client_log(
            mod_console,
            mod_game + "\n[09:00:29] [Download-3/ERROR] (Minecraft) Failed to fetch user properties",
            expected_mod_id="fabric-tab",
            vanilla_client_budgets=budgets,
        )
        self.assertFalse(overflow["passedPrecheck"])
        self.assertTrue(any("exceeded-control-budget" in e for e in overflow["blockingErrors"]), overflow)

    def _make_offline_bundle_and_summary(self, td: Path):
        prod_sha = "a" * 64
        def make_jar_bytes(mod_id: str, extra: str) -> tuple[bytes, str]:
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as zf:
                zf.writestr("fabric.mod.json", json.dumps({"schemaVersion": 1, "id": mod_id, "version": "1.0"}))
                zf.writestr("marker.txt", extra)
            raw = buf.getvalue()
            return raw, hashlib.sha256(raw).hexdigest()

        j1_bytes, j1_sha = make_jar_bytes("mod_one", "one")
        j2_bytes, j2_sha = make_jar_bytes("mod_two", "two")

        tick_refusals = [
            "- <project>/src/main/java/TickA.java:10 [fabric-26.2-to-fabric-26.1.2.mixin.target-verification] [MISSING_TARGET_SDK] r1",
            "- <project>/src/main/java/TickA.java:11 [fabric-26.2-to-fabric-26.1.2.mixin.target-verification] [MISSING_TARGET_SDK] r2",
            "- <project>/src/main/java/TickA.java:12 [fabric-26.2-to-fabric-26.1.2.mixin.target-verification] [MISSING_TARGET_SDK] r3",
            "- <project>/src/main/java/TickA.java:13 [fabric-26.2-to-fabric-26.1.2.mixin.target-verification] [MISSING_TARGET_SDK] r4",
        ]
        bes_refusals = [
            "- <project>/build.gradle:24 [fabric-26.2-to-fabric-26.1.2.build.transitive-262-dependency] [MISSING_TARGET_SDK] dep 26.2",
        ]

        bundle_path = td / "bundle.tar.gz"
        with tarfile.open(bundle_path, "w:gz") as tf:
            def add_bytes(arc: str, data: bytes) -> None:
                ti = tarfile.TarInfo(arc)
                ti.size = len(data)
                tf.addfile(ti, io.BytesIO(data))

            add_bytes("jars/m11-mod-one-1.0.jar", j1_bytes)
            add_bytes("jars/m11-mod-two-1.0.jar", j2_bytes)
            add_bytes("reports/nat-m10-one.report.md", b"**Total changes**: 3\n**Total errors**: 0\n")
            add_bytes("reports/nat-m10-two.report.md", b"**Total changes**: 5\n**Total errors**: 0\n")
            add_bytes(
                "reports/nat-m10-tick.report.md",
                ("**Total changes**: 2\n**Total errors**: 4\n" + "\n".join(tick_refusals) + "\n").encode("utf-8"),
            )
            add_bytes(
                "reports/nat-m10-bes.report.md",
                ("**Total changes**: 1\n**Total errors**: 1\n" + "\n".join(bes_refusals) + "\n").encode("utf-8"),
            )

        pinned_manifest = {
            "m10-one": "1" * 40,
            "m10-two": "2" * 40,
            "m10-tick": "3" * 40,
            "m10-bes": "4" * 40,
            "m10-blocked-a": "5" * 40,
            "m10-blocked-b": "6" * 40,
        }
        pinned_xvfb = ["nat-m10-one", "nat-m10-two"]
        pinned_ref_exp = {
            "m10-tick": {
                "errors": 4,
                "rules": ["fabric-26.2-to-fabric-26.1.2.mixin.target-verification"],
                "categories": ["MISSING_TARGET_SDK"],
            },
            "m10-bes": {
                "errors": 1,
                "rules": ["fabric-26.2-to-fabric-26.1.2.build.transitive-262-dependency"],
                "categories": ["MISSING_TARGET_SDK"],
            },
        }
        tree = {"build.gradle": ("file", "a" * 64)}
        summary = {
            "producerJarSha256": prod_sha,
            "checks": {"rules_check": {"passed": True}, "smoke_cold_gate": {"passed": True}},
            "junit": {"tests": 52, "failures": 0, "errors": 0, "skipped": 0},
            "kotlinWarnings": [],
            "controlFabric2612": {
                "status": "PASSED",
                "passed": True,
                "boot1": {"exitCode": 0, "passed": True},
                "boot2": {"exitCode": 0, "passed": True},
            },
            "serverVerified": [
                {
                    "label": "m10-one", "sourceCommit": "1" * 40, "producerJarSha256": prod_sha,
                    "changes": 3, "errors": 0, "modId": "mod_one",
                    "builtJarName": "mod-one-1.0.jar", "builtJarSha256": j1_sha,
                    "serverVerify": {
                        "passed": True, "expectedModId": "mod_one",
                        "modLoadedBoot1": True, "modLoadedBoot2": True,
                        "stagedMods": [{"name": "mod-one-1.0.jar", "sha256": j1_sha}],
                    },
                },
                {
                    "label": "m10-two", "sourceCommit": "2" * 40, "producerJarSha256": prod_sha,
                    "changes": 5, "errors": 0, "modId": "mod_two",
                    "builtJarName": "mod-two-1.0.jar", "builtJarSha256": j2_sha,
                    "serverVerify": {
                        "passed": True, "expectedModId": "mod_two",
                        "modLoadedBoot1": True, "modLoadedBoot2": True,
                        "stagedMods": [{"name": "mod-two-1.0.jar", "sha256": j2_sha}],
                    },
                },
            ],
            "refusalControls": [
                {
                    "label": "m10-tick", "sourceCommit": "3" * 40, "portExit": 1, "errors": 4,
                    "refusals": tick_refusals, "fullTreeZeroWrite": True,
                    "treeDiff": vg.compare_tree_snapshots(tree, tree),
                },
                {
                    "label": "m10-bes", "sourceCommit": "4" * 40, "portExit": 1, "errors": 1,
                    "refusals": bes_refusals, "fullTreeZeroWrite": True,
                    "treeDiff": vg.compare_tree_snapshots(tree, tree),
                },
            ],
            "inputOrEnvBlocked": [
                {"label": "m10-blocked-a", "sourceCommit": "5" * 40, "classification": "input_or_env_blocked"},
                {"label": "m10-blocked-b", "sourceCommit": "6" * 40, "classification": "input_or_env_blocked"},
            ],
            "upstreamVerifiedBroken": [],
            "portFailures": [],
            "upstreamControlUnbuildable": [],
            "xvfbClientPrechecks": [
                {"label": "nat-m10-one", "modId": "mod_one", "verificationTier": "early_precheck_only", "passedPrecheck": True},
                {"label": "nat-m10-two", "modId": "mod_two", "verificationTier": "early_precheck_only", "passedPrecheck": True},
            ],
            "totals": {
                "manifestEntries": 6,
                "serverVerified": 2,
                "portFailures": 0,
                "inputOrEnvBlocked": 2,
                "upstreamVerifiedBroken": 0,
                "refusalControlsTotal": 2,
                "refusalControlsPassed": 2,
                "refusalControlsAtomicFullTree": 2,
                "xvfbPrechecksTotal": 2,
                "xvfbPrechecksPassed": 2,
            },
        }
        return summary, pinned_manifest, pinned_xvfb, pinned_ref_exp, bundle_path

    def test_supplemental_offline_counterexamples_all_fail_loudly(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            base, manifest, xvfb_targets, ref_exp, bundle = self._make_offline_bundle_and_summary(Path(td))

            # Clean baseline passes offline audit
            ok, errs = vg.audit_summary_and_bundle_offline(
                base, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertTrue(ok, errs)

            # 1. Deleted entry counterexample (dropping both blocked entries & changing manifestEntries 6 -> 4)
            s_del = copy.deepcopy(base)
            s_del["inputOrEnvBlocked"] = []
            s_del["totals"]["inputOrEnvBlocked"] = 0
            s_del["totals"]["manifestEntries"] = 4
            ok_del, errs_del = vg.audit_summary_and_bundle_offline(
                s_del, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_del)
            self.assertTrue(any("dropped_manifest_entries" in e for e in errs_del), errs_del)

            # 2. Added entry counterexample
            s_add = copy.deepcopy(base)
            s_add["inputOrEnvBlocked"].append({"label": "m10-extra", "sourceCommit": "7" * 40})
            s_add["totals"]["inputOrEnvBlocked"] = 3
            s_add["totals"]["manifestEntries"] = 7
            ok_add, errs_add = vg.audit_summary_and_bundle_offline(
                s_add, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_add)
            self.assertTrue(any("unexpected_added_entries" in e for e in errs_add), errs_add)

            # 3. Overcount / duplicate bucket overlap counterexample
            s_over = copy.deepcopy(base)
            s_over["totals"]["serverVerified"] = 3
            ok_over, errs_over = vg.audit_summary_and_bundle_offline(
                s_over, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_over)
            self.assertTrue(any("totals_mismatch:serverVerified" in e for e in errs_over), errs_over)

            s_dup = copy.deepcopy(base)
            s_dup["inputOrEnvBlocked"].append({"label": "m10-one", "sourceCommit": "1" * 40})
            ok_dup, errs_dup = vg.audit_summary_and_bundle_offline(
                s_dup, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_dup)
            self.assertTrue(any("duplicate_or_overlapping_entry:m10-one" in e for e in errs_dup), errs_dup)

            # 4. Mismatched report counterexample (summary claims changes=999 vs bundle report changes=3)
            s_rep = copy.deepcopy(base)
            s_rep["serverVerified"][0]["changes"] = 999
            ok_rep, errs_rep = vg.audit_summary_and_bundle_offline(
                s_rep, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_rep)
            self.assertTrue(any("pass_report_changes_mismatch:m10-one" in e for e in errs_rep), errs_rep)

            # 5. Swapped sourceCommit counterexample (overwriting 1st positive's sourceCommit with 2nd's)
            s_sha = copy.deepcopy(base)
            s_sha["serverVerified"][0]["sourceCommit"] = s_sha["serverVerified"][1]["sourceCommit"]
            ok_sha, errs_sha = vg.audit_summary_and_bundle_offline(
                s_sha, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_sha)
            self.assertTrue(any("source_commit_mismatch:m10-one" in e for e in errs_sha), errs_sha)
            self.assertTrue(any("duplicate_source_commit" in e for e in errs_sha), errs_sha)

            # 6. Swapped payload JAR counterexample (overwriting 1st positive's builtJarSha256 with 2nd's)
            s_jar = copy.deepcopy(base)
            s_jar["serverVerified"][0]["builtJarSha256"] = s_jar["serverVerified"][1]["builtJarSha256"]
            ok_jar, errs_jar = vg.audit_summary_and_bundle_offline(
                s_jar, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_jar)
            self.assertTrue(any("duplicate_built_jar_sha" in e for e in errs_jar), errs_jar)
            self.assertTrue(any("bundle_jar_sha_mismatch:m10-one" in e for e in errs_jar), errs_jar)

            # An archive or a summary flag cannot replace the CLI tree comparison.
            missing_diff = copy.deepcopy(base)
            del missing_diff["refusalControls"][0]["treeDiff"]
            ok, errors = vg.audit_summary_and_bundle_offline(
                missing_diff, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok)
            self.assertTrue(any("refusal_verification_failed:m10-tick" in e for e in errors), errors)

            # 7a. Cross-case refusal reason/count swap: replacing m10-tick's 4 refusals with m10-bes's 1 refusal (keeping errors=4)
            s_ref_swap = copy.deepcopy(base)
            s_ref_swap["refusalControls"][0]["refusals"] = list(s_ref_swap["refusalControls"][1]["refusals"])
            direct_ver = vg.verify_refusal_record(s_ref_swap["refusalControls"][0], {"identical": True})
            self.assertFalse(direct_ver["refusalPassed"], direct_ver)
            self.assertTrue(any("refusal_count_mismatch" in m for m in direct_ver["mismatches"]), direct_ver)

            ok_rswap, errs_rswap = vg.audit_summary_and_bundle_offline(
                s_ref_swap, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_rswap)
            self.assertTrue(any("refusal_verification_failed:m10-tick" in e for e in errs_rswap), errs_rswap)

            # 7b. Cross-case refusal swap where project file path doesn't exist in target project
            wrong_path_ver = vg.verify_refusal_record(
                {
                    "portExit": 1, "errors": 1,
                    "refusals": ["- <project>/src/main/java/OtherMod.java:5 [fabric-26.2-to-fabric-26.1.2.api.foo] [MISSING_TARGET_SDK] x"],
                },
                {"identical": True},
                project_files=["src/main/java/ThisMod.java", "build.gradle"],
            )
            self.assertFalse(wrong_path_ver["refusalPassed"])
            self.assertTrue(any("refusal_path_not_in_project" in m for m in wrong_path_ver["mismatches"]), wrong_path_ver)

            # 8. Pinned Xvfb target drop/mismatch
            s_xvfb = copy.deepcopy(base)
            s_xvfb["xvfbClientPrechecks"] = [s_xvfb["xvfbClientPrechecks"][0]]
            s_xvfb["totals"]["xvfbPrechecksTotal"] = 1
            s_xvfb["totals"]["xvfbPrechecksPassed"] = 1
            ok_x, errs_x = vg.audit_summary_and_bundle_offline(
                s_xvfb, pinned_manifest=manifest, pinned_xvfb_targets=xvfb_targets,
                pinned_refusal_expectations=ref_exp, bundle_tar_path=bundle,
                min_server_verified=2, min_refusals=2,
            )
            self.assertFalse(ok_x)
            self.assertTrue(any("xvfb_targets_mismatch" in e for e in errs_x), errs_x)


if __name__ == "__main__":
    unittest.main()
