import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from sanitize_junit_evidence import sanitize_junit_evidence


class SanitizeJUnitEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.raw = Path(temp.name) / "raw"
        self.raw.mkdir()
        self.output = self.raw.with_name("sanitized")

    def test_all_outputs_round_trip_without_modifying_originals(self):
        stage = "/home/worker/build & test"
        first = self.raw / "TEST-example.xml"
        second = self.raw / "nested" / first.name
        second.parent.mkdir()
        first.write_text('''<testsuite hostname="private" tests="1" failures="1">
            <testcase name="example"><failure message="file: /home/worker/build &amp; test/a &amp; b">
            <![CDATA[at /tmp/junit123456/test and /usr/lib/jvm/java-21/bin/java]]></failure>
            /home/worker/log</testcase></testsuite>''', encoding="utf-8")
        second.write_text(r'''<testsuite><system-out>JDK C:\Program Files\Java\jdk-17\bin
            C:\Users\worker\AppData\Local\Temp\junit-99\test</system-out>
            <property value="D:/build/stage/tmp/case/a"/></testsuite>''', encoding="utf-8")
        originals = {p: p.read_bytes() for p in (first, second)}
        with patch.object(ET, "parse", wraps=ET.parse) as parse:
            manifest = sanitize_junit_evidence(
                self.raw, self.output, STAGE_ROOT=[stage, r"D:\build\stage"],
                JUNIT_TMP=[r"D:\build\stage\tmp\case"])
            for path, original in originals.items():
                self.assertEqual(path.read_bytes(), original)
                parse.assert_any_call(self.output / path.relative_to(self.raw))
        self.assertEqual(manifest["verifiedXml"], 2)
        self.assertEqual(len(manifest["files"]), 2)
        self.assertEqual(json.loads((self.output / "manifest.json").read_text(encoding="utf-8")), manifest)
        self.assertNotIn("worker", json.dumps(manifest))
        self.assertIn({"sourceSha256": hashlib.sha256(stage.encode()).hexdigest(),
                       "replacement": "[STAGE_ROOT]", "count": 1}, manifest["mappings"])
        suite = ET.parse(self.output / first.name).getroot()
        self.assertEqual(suite.attrib, {"hostname": "[HOST]", "tests": "1", "failures": "1"})
        failure = suite.find("testcase/failure")
        self.assertEqual(failure.get("message"), "file: [STAGE_ROOT]/a & b")
        self.assertIn("at [JUNIT_TMP]/test and [JDK_HOME]/bin/java", failure.text)
        self.assertEqual(failure.tail.strip(), "[HOST_ROOT]/log")
        suite = ET.parse(self.output / "nested" / second.name).getroot()
        self.assertIn(r"[JDK_HOME]\bin", suite.findtext("system-out"))
        self.assertIn(r"[JUNIT_TMP]\test", suite.findtext("system-out"))
        self.assertEqual(suite.find("property").get("value"), "[JUNIT_TMP]/a")

    def test_attribute_never_receives_raw_angle_bracket_placeholder(self):
        path = self.raw / "TEST-attr.xml"
        suite = ET.Element("testsuite", message='"/work/stage/x" & <STAGE_ROOT>/y')
        ET.ElementTree(suite).write(path, encoding="utf-8")
        sanitize_junit_evidence(self.raw, self.output, STAGE_ROOT=["/work/stage"])
        target = self.output / path.name
        self.assertNotIn(b"<STAGE_ROOT>", target.read_bytes())
        self.assertEqual(ET.parse(target).getroot().get("message"), '"[STAGE_ROOT]/x" & [STAGE_ROOT]/y')

    def test_configured_prefixes_in_angle_brackets_attributes_text_and_tails(self):
        path = self.raw / "TEST-stage.xml"
        stage = "/mnt/private-stage"
        message = ("expected: </mnt/private-stage> expected: &lt;/mnt/private-stage&gt; "
                   "'/mnt/private-stage' \"/mnt/private-stage\" [/mnt/private-stage]:"
                   "/mnt/private-stage: /mnt/private-stage< /mnt/private-stage/tmp/case")
        suite = ET.Element("testsuite")
        failure = ET.SubElement(suite, "failure", message=message)
        failure.text = failure.tail = message
        ET.ElementTree(suite).write(path, encoding="utf-8")
        original = path.read_bytes()
        self.assertIn(b"expected: &lt;/mnt/private-stage&gt;", original)
        sanitize_junit_evidence(self.raw, self.output, STAGE_ROOT=[stage], JUNIT_TMP=[stage + "/tmp"])
        target = self.output / path.name
        self.assertEqual(path.read_bytes(), original)
        self.assertNotIn(stage.encode(), target.read_bytes())
        expected = message.replace(stage + "/tmp", "[JUNIT_TMP]").replace(stage, "[STAGE_ROOT]")
        failure = ET.parse(target).getroot().find("failure")
        self.assertEqual(failure.get("message"), expected)
        self.assertEqual(failure.text, expected)
        self.assertEqual(failure.tail, expected)

    def test_residual_configured_paths_block_success_even_when_entity_encoded(self):
        (self.raw / "suite.xml").write_bytes(b"<testsuite/>")
        for index, leaked in enumerate((
            b'<testsuite xmlns:p="/mnt/private-stage"><p:test/></testsuite>',
            b'<testsuite message="&#47;mnt/private-stage"/>',
            b'<testsuite>&#47;mnt/private-stage</testsuite>',
            b'<testsuite><test/>&#47;mnt/private-stage</testsuite>',
        )):
            output = self.output.with_name(f"out-{index}")
            with self.subTest(leaked=leaked), patch.object(ET, "tostring", return_value=leaked):
                with self.assertRaisesRegex(ValueError, "Configured path"):
                    sanitize_junit_evidence(self.raw, output, STAGE_ROOT=["/mnt/private-stage"])
                self.assertFalse((output / "manifest.json").exists())
                self.assertFalse((output / "suite.xml").exists())

    def test_already_corrupt_attribute_is_rejected_without_a_success_manifest(self):
        path = self.raw / "TEST-broken.xml"
        original = b'<testsuite message="<STAGE_ROOT>/test"/>'
        path.write_bytes(original)
        with self.assertRaisesRegex(ValueError, "Malformed raw JUnit XML: TEST-broken.xml"):
            sanitize_junit_evidence(self.raw, self.output)
        self.assertFalse((self.output / "manifest.json").exists())
        self.assertEqual(path.read_bytes(), original)

    def test_no_overwrite_and_no_empty_success(self):
        with self.assertRaisesRegex(ValueError, "No raw"):
            sanitize_junit_evidence(self.raw, self.output)
        (self.raw / "suite.xml").write_bytes(b"<testsuite/>")
        for output in (self.raw, self.raw / "copies", self.raw.parent):
            with self.assertRaisesRegex(ValueError, "separate"):
                sanitize_junit_evidence(self.raw, output)
        self.output.mkdir()
        with self.assertRaises(FileExistsError):
            sanitize_junit_evidence(self.raw, self.output)
