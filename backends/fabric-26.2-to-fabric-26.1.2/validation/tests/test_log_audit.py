"""Unit tests for strict structured server log auditing (verified-upstream-and-vanilla.v3)."""
from __future__ import annotations

from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import log_audit as la


CLEAN_VANILLA_BOOT = """\
[12:00:00] [main/INFO]: Loading Minecraft 26.1.2 with Fabric Loader 0.19.5
[12:00:01] [Server thread/INFO]: Starting minecraft server version 26.1.2
[12:00:02] [Server thread/WARN]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!
[12:00:02] [Server thread/WARN]: The server will make no attempt to authenticate usernames. Beware.
[12:00:02] [Server thread/WARN]: While this makes the game possible to play without internet access, it also opens up the ability for hackers to connect with any username they choose.
[12:00:02] [Server thread/WARN]: To change this, set "online-mode" to "true" in the server.properties file.
[12:00:05] [Server thread/INFO]: Done (2.123s)! For help, type "help"
"""


class StrictLogAuditTest(unittest.TestCase):
    def test_clean_vanilla_offline_server_passes(self) -> None:
        res = la.audit_server_log(
            CLEAN_VANILLA_BOOT,
            run_dir="/tmp/run-demo",
            log_kind="console",
            phase="boot1",
        )
        self.assertTrue(res["doneSeen"])
        self.assertEqual(res["fatals"], [])
        self.assertEqual(res["errors"], [])
        self.assertEqual(res["blockingWarns"], [])
        self.assertEqual(len(res["exemptWarns"]), 4)

    def test_potion_cauldron_boot1_error_allowed_once_and_blocked_on_boot2(self) -> None:
        budgets = la.budgets_from_entries([
            la.BudgetEntry(
                log_kind="console",
                phase="boot1",
                level="ERROR",
                thread="Server thread",
                logger="",
                message="Potion cauldron config not found! Creating a default one...",
                max_count=1,
            ),
            la.BudgetEntry(
                log_kind="game",
                phase="boot1",
                level="ERROR",
                thread="Server thread",
                logger="",
                message="Potion cauldron config not found! Creating a default one...",
                max_count=1,
            ),
        ])
        boot_with_one_err = (
            "[12:00:01] [Server thread/ERROR]: Potion cauldron config not found! Creating a default one...\n"
            + CLEAN_VANILLA_BOOT
        )
        # Positive: boot1 console & game each allow exactly 1 occurrence
        r1c = la.audit_server_log(boot_with_one_err, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=budgets)
        r1g = la.audit_server_log(boot_with_one_err, "/tmp/r", log_kind="game", phase="boot1", allowed_budgets=budgets)
        self.assertEqual(r1c["errors"], [])
        self.assertEqual(len(r1c["exemptErrors"]), 1)
        self.assertEqual(r1g["errors"], [])
        self.assertEqual(len(r1g["exemptErrors"]), 1)

        # Negative: boot2 has maxCount=0 for this first-boot-only error -> MUST BLOCK!
        r2c = la.audit_server_log(boot_with_one_err, "/tmp/r", log_kind="console", phase="boot2", allowed_budgets=budgets)
        r2g = la.audit_server_log(boot_with_one_err, "/tmp/r", log_kind="game", phase="boot2", allowed_budgets=budgets)
        self.assertEqual(len(r2c["errors"]), 1)
        self.assertIn("unapproved-error", r2c["errors"][0])
        self.assertEqual(len(r2g["errors"]), 1)

    def test_duplicate_allowed_error_exceeding_max_count_blocks(self) -> None:
        budgets = la.budgets_from_entries([
            la.BudgetEntry(
                log_kind="console",
                phase="boot1",
                level="ERROR",
                thread="Server thread",
                logger="",
                message="Potion cauldron config not found! Creating a default one...",
                max_count=1,
            ),
        ])
        boot_with_dup = (
            "[12:00:01] [Server thread/ERROR]: Potion cauldron config not found! Creating a default one...\n"
            "[12:00:02] [Server thread/ERROR]: Potion cauldron config not found! Creating a default one...\n"
            + CLEAN_VANILLA_BOOT
        )
        res = la.audit_server_log(boot_with_dup, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=budgets)
        self.assertEqual(len(res["exemptErrors"]), 1)
        self.assertEqual(len(res["errors"]), 1)
        self.assertIn("exceeded-budget 2/1", res["errors"][0])

    def test_thread_and_logger_and_log_kind_mismatch_blocks(self) -> None:
        budgets = la.budgets_from_entries([
            la.BudgetEntry(
                log_kind="console",
                phase="boot1",
                level="ERROR",
                thread="Server thread",
                logger="",
                message="Potion cauldron config not found! Creating a default one...",
                max_count=1,
            ),
        ])
        # Switched thread ("main" instead of "Server thread")
        wrong_thread = (
            "[12:00:01] [main/ERROR]: Potion cauldron config not found! Creating a default one...\n"
            + CLEAN_VANILLA_BOOT
        )
        r_thread = la.audit_server_log(wrong_thread, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=budgets)
        self.assertEqual(len(r_thread["errors"]), 1)

        # Injected logger ([Fake/])
        wrong_logger = (
            "[12:00:01] [Server thread/ERROR] [Fake/]: Potion cauldron config not found! Creating a default one...\n"
            + CLEAN_VANILLA_BOOT
        )
        r_logger = la.audit_server_log(wrong_logger, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=budgets)
        self.assertEqual(len(r_logger["errors"]), 1)

        # Wrong log_kind ("game" when budget was only for "console")
        same_msg = (
            "[12:00:01] [Server thread/ERROR]: Potion cauldron config not found! Creating a default one...\n"
            + CLEAN_VANILLA_BOOT
        )
        r_kind = la.audit_server_log(same_msg, "/tmp/r", log_kind="game", phase="boot1", allowed_budgets=budgets)
        self.assertEqual(len(r_kind["errors"]), 1)

    def test_bare_unstructured_error_missing_model_blocks(self) -> None:
        log = "ERROR missing model\n" + CLEAN_VANILLA_BOOT
        res = la.audit_server_log(log, "/tmp/r", log_kind="console", phase="boot1")
        self.assertEqual(len(res["errors"]), 1)
        self.assertIn("unstructured-error", res["errors"][0])
        self.assertIn("ERROR missing model", res["errors"][0])

    def test_severe_lines_always_block(self) -> None:
        for line in (
            "[main/SEVERE]: missing texture",
            "[12:00:01] [main/SEVERE]: missing texture",
            "SEVERE: missing texture",
        ):
            res = la.audit_server_log(line + "\n" + CLEAN_VANILLA_BOOT, "/tmp/r", log_kind="console", phase="boot1")
            self.assertTrue(
                bool(res["errors"]) or bool(res["fatals"]),
                f"Expected blocking error/fatal for {line!r}, got {res}",
            )

    def test_spoofed_prefix_with_appended_offline_notice_blocks(self) -> None:
        cases = [
            "[main/WARN] [Fake/]: missing model **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
            "[12:00:01] [main/WARN] [Fake/]: missing model **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
            "[12:00:01] [Server thread/WARN]: missing model **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
            "[12:00:01] [Server thread/WARN] [Fake/]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
            "[12:00:01] [main/WARN]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
        ]
        for spoof in cases:
            res = la.audit_server_log(spoof + "\n" + CLEAN_VANILLA_BOOT, "/tmp/r", log_kind="console", phase="boot1")
            self.assertEqual(
                len(res["blockingWarns"]),
                1,
                f"Spoofed offline-mode line bypassed audit: {spoof!r} -> {res}",
            )

    def test_duplicate_offline_notice_blocks(self) -> None:
        dup = (
            "[12:00:02] [Server thread/WARN]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!\n"
            + CLEAN_VANILLA_BOOT
        )
        res = la.audit_server_log(dup, "/tmp/r", log_kind="console", phase="boot1")
        self.assertEqual(len(res["blockingWarns"]), 1)
        self.assertIn("env-offline-mode-duplicate", res["blockingWarns"][0])

    def test_extract_upstream_control_budgets_preserves_exact_phase_and_counts(self) -> None:
        ctrl_b1 = (
            "[02:00:01] [main/WARN]: getTransmitDir(): Created schematic transmit directory '/var/lib/mp-lane-07/run-ctrl/schematics'\n"
            "[02:00:01] [main/WARN]: i18nOptionManager#buildLanguageOptions(servux): Detected [3] available options.\n"
            + CLEAN_VANILLA_BOOT
        )
        ctrl_b2 = (
            "[02:00:30] [main/WARN]: i18nOptionManager#buildLanguageOptions(servux): Detected [3] available options.\n"
            + CLEAN_VANILLA_BOOT
        )
        budgets = la.extract_upstream_control_budgets(
            {
                ("console", "boot1"): ctrl_b1,
                ("game", "boot1"): ctrl_b1,
                ("console", "boot2"): ctrl_b2,
                ("game", "boot2"): ctrl_b2,
            },
            run_dir="/var/lib/mp-lane-07/run-ctrl",
            home_dir="/var/lib/mp-lane-07",
        )
        # Target matching boot1 and boot2 passes cleanly with scrubbed paths
        t_b1 = ctrl_b1.replace("/var/lib/mp-lane-07/run-ctrl", "/var/lib/mp-lane-07/run-target")
        t_b2 = ctrl_b2
        r1 = la.audit_server_log(
            t_b1, "/var/lib/mp-lane-07/run-target", log_kind="console", phase="boot1",
            allowed_budgets=budgets, home_dir="/var/lib/mp-lane-07",
        )
        r2 = la.audit_server_log(
            t_b2, "/var/lib/mp-lane-07/run-target", log_kind="console", phase="boot2",
            allowed_budgets=budgets, home_dir="/var/lib/mp-lane-07",
        )
        self.assertEqual(r1["blockingWarns"], [])
        self.assertEqual(r2["blockingWarns"], [])
        self.assertNotIn("/var/lib/mp-lane-07", str(r1))

        # If target erroneously emits boot1's create-dir warn again on boot2 -> MUST BLOCK!
        r2_leak = la.audit_server_log(
            t_b1, "/var/lib/mp-lane-07/run-target", log_kind="console", phase="boot2",
            allowed_budgets=budgets, home_dir="/var/lib/mp-lane-07",
        )
        self.assertEqual(len(r2_leak["blockingWarns"]), 1)

    def test_vanilla_baseline_unstructured_jvm_warning_exact_count_and_rejection(self) -> None:
        jdk_warn = "WARNING: A restricted method in java.lang.System has been called"
        vanilla_console = jdk_warn + "\n" + CLEAN_VANILLA_BOOT
        baseline = la.extract_upstream_control_budgets(
            {("console", "boot1"): vanilla_console, ("game", "boot1"): CLEAN_VANILLA_BOOT},
            include_unstructured_warns=True,
        )
        # Positive: exact baseline JVM warning once on console passes
        ok = la.audit_server_log(vanilla_console, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=baseline)
        self.assertEqual(ok["blockingWarns"], [])
        self.assertEqual(len(ok["exemptWarns"]), 5)  # 4 offline + 1 baseline JVM warning

        # Negative 1: duplicate JVM warning (2/1) blocks
        dup = la.audit_server_log(jdk_warn + "\n" + vanilla_console, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=baseline)
        self.assertEqual(len(dup["blockingWarns"]), 1)
        self.assertIn("unstructured-warn-exceeded 2/1", dup["blockingWarns"][0])

        # Negative 2: JVM warning in game log (budget=0 on game) blocks
        wrong_kind = la.audit_server_log(vanilla_console, "/tmp/r", log_kind="game", phase="boot1", allowed_budgets=baseline)
        self.assertEqual(len(wrong_kind["blockingWarns"]), 1)

        # Negative 3: arbitrary unapproved bare WARNING blocks
        arbitrary = la.audit_server_log("WARNING: custom mod failure\n" + CLEAN_VANILLA_BOOT, "/tmp/r", log_kind="console", phase="boot1", allowed_budgets=baseline)
        self.assertEqual(len(arbitrary["blockingWarns"]), 1)

    def test_colonless_level_only_timestamped_and_lowercase_severity_prefixes_block(self) -> None:
        # Exact ChatGPT counterexamples + lowercase/colon-less/level-only variants
        error_or_fatal_cases = [
            "[12:00:01] [ERROR] missing texture",
            "[12:00:02] [main/FATAL] missing model",
            "[12:00:03] [main/ERROR] missing model",
            "[12:00:04] [main/SEVERE] missing texture",
            "[ERROR] missing texture",
            "[main/error]: missing texture",
            "[12:00:05] [main/error] missing texture",
            "error missing model",
            "error: missing model",
            "[12:00:06] error missing model",
            "12:00:07 ERROR missing model",
            "2026-12-26T04:00:00Z main ERROR missing model",
            "2026-12-26T04:00:00Z main FATAL missing model",
            "fatal: unrecoverable crash",
            "severe missing texture",
            "[12:00:07] [main/CRIT]: critical failure",
        ]
        for line in error_or_fatal_cases:
            res = la.audit_server_log(line + "\n" + CLEAN_VANILLA_BOOT, "/tmp/r", log_kind="game", phase="boot1")
            self.assertTrue(
                bool(res["errors"]) or bool(res["fatals"]),
                f"Expected blocking error/fatal for {line!r}, got {res}",
            )

        warn_cases = [
            "[12:00:01] [WARN] missing translation",
            "[12:00:02] [main/WARN] missing translation",
            "[warn] missing translation",
            "warn: missing translation",
            "[12:00:03] warn missing translation",
            "12:00:07 WARN missing model",
            "2026-12-26T04:00:00Z main WARN missing model",
        ]
        for line in warn_cases:
            res = la.audit_server_log(line + "\n" + CLEAN_VANILLA_BOOT, "/tmp/r", log_kind="game", phase="boot1")
            self.assertEqual(
                len(res["blockingWarns"]),
                1,
                f"Expected blocking warn for {line!r}, got {res}",
            )

    def test_structured_info_message_body_mentioning_severity_words_still_passes(self) -> None:
        benign_info_lines = [
            "[12:00:01] [main/INFO]: Loaded mod error-handler with WARN threshold 0 and FATAL=false",
            "[12:00:02] [Server thread/INFO] (ExampleMod): Registered [ERROR] debug command and SEVERE weather biome",
            "[12:00:03] [main/DEBUG]: error=0 warn=0 fatal=0",
            "2026-12-26T04:00:00Z main INFO Loaded mod with WARN threshold 0 and ERROR=0",
            "2026-12-26T04:00:00Z [main/INFO]: Loaded mod with WARN threshold 0",
        ]
        log = "\n".join(benign_info_lines) + "\n" + CLEAN_VANILLA_BOOT
        res = la.audit_server_log(log, "/tmp/r", log_kind="game", phase="boot1")
        self.assertTrue(res["doneSeen"])
        self.assertEqual(res["fatals"], [])
        self.assertEqual(res["errors"], [])
        self.assertEqual(res["blockingWarns"], [])


if __name__ == "__main__":
    unittest.main()
