import json
from pathlib import Path
import re
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_scope as rs


class VerificationSurfacesTest(unittest.TestCase):
    def test_release_files_and_all_verification_documents(self):
        rs.check_verification_docs(ROOT)
        self.assertEqual(len(rs.HISTORICAL_MOUSE_LIMITS), 2)
        for path, (index, expected) in rs.HISTORICAL_MOUSE_LIMITS.items():
            with self.subTest(path=path):
                text = (ROOT / path).read_text(encoding="utf-8")
                self.assertEqual(json.loads(text)["limits"][index], expected)
                rs.check_verification_document(path, text)

    def test_only_the_original_root_limit_is_allowed(self):
        for path, (index, expected) in rs.HISTORICAL_MOUSE_LIMITS.items():
            text = (ROOT / path).read_text(encoding="utf-8")
            limits = ["tested"] * index + [expected]
            for name, file, candidate, label in (
                ("appended", path, text.replace(expected, expected + " manual migration"), "manual migration"),
                ("replaced", path, text.replace(expected, "manual intervention"), "manual intervention"),
                ("extra text", path, text.replace(expected, expected + " extra"), "manual"),
                ("other file", "docs/verification-other.json", text, "manual"),
                ("wrong index", path, json.dumps({"limits": ["tested", *limits]}), "manual"),
                ("nested", path, json.dumps({"nested": {"limits": limits}}), "manual"),
                ("another field", path, json.dumps({"limits": limits, "other": expected}), "manual"),
                ("another limit", path, json.dumps({"limits": [*limits, expected]}), "manual"),
                ("instruction", path, json.dumps({"limits": limits, "steps": ["Perform MANUAL migration"]}),
                 "manual migration"),
                ("escaped", path, r'{"steps":["Perform \u006danual migration"]}', "manual migration"),
                ("key", path, json.dumps({"limits": limits, "manual": True}), "manual"),
            ):
                with self.subTest(path=path, case=name):
                    with self.assertRaisesRegex(ValueError, re.escape(file) + " contains .*" + label):
                        rs.check_verification_document(file, candidate)

    def test_forbidden_patterns_match_the_root_test(self):
        source = (ROOT / "src/test/kotlin/com/modporter/mapping/MappingCompletenessTest.kt").read_text(
            encoding="utf-8")
        patterns = source.split("private val forbiddenSurfacePatterns = listOf(", 1)[1].split("\n    )", 1)[0]
        self.assertEqual(dict(re.findall(r'"([^"]+)" to Regex\("""(.*?)""", RegexOption.IGNORE_CASE\)', patterns)),
                         rs.FORBIDDEN_SURFACE_PATTERNS)
        for label in rs.FORBIDDEN_SURFACE_PATTERNS:
            with self.subTest(label=label), self.assertRaisesRegex(ValueError, label):
                rs.check_verification_document("docs/verification-new.json", json.dumps({"note": label.upper()}))

    def test_preflight_blocks_scope_generation_and_final_verification(self):
        with patch.object(rs, "check_verification_docs", side_effect=ValueError("bad document")):
            with self.assertRaisesRegex(ValueError, "bad document"):
                rs.release_scope("v0.5.22", "HEAD")
            with patch.object(rs, "git", return_value="HEAD"), patch.object(sys, "argv", ["release_scope.py"]):
                with self.assertRaisesRegex(ValueError, "bad document"):
                    rs.main()
