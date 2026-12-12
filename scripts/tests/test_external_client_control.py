"""Synthetic control comparisons never count as a native acceptance run."""
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import external_client_control as control


class ClientControlTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.warning = "[12:00:01] [resourceLoad/WARN] [minecraft/ModelManager]: Missing item model for location dep:item"
        self.boundary = '[ModPorterDimensions] BEGIN []'

    def events(self, *lines):
        file = self.root / "log"
        file.write_text("\n".join(lines), encoding="utf-8")
        return control.events(file, {"dep"}, ("candidate", "empty"))

    def test_pre_world_scope_counts_occurrences_and_protects_targets(self):
        events = self.events(self.warning, self.warning, self.warning.replace("dep:", "candidate:"),
                             self.warning.replace("dep:", "empty:"), self.boundary, self.warning)
        self.assertEqual(list(events.values()), [[1, 2]])
        with self.assertRaisesRegex(ValueError, "boundary"):
            self.events(self.warning)
        self.assertFalse(self.events(self.warning.replace("WARN", "ERROR"), self.boundary))
        self.assertFalse(self.events(self.warning.replace("ModelManager", "Other"), self.boundary))

    def test_errors_need_resource_specific_diagnostics(self):
        model = "[00:00:00] [resourceLoad/ERROR] [minecraft/ModelManager]: Failed to load model dep:models/block/chest.json"
        cause = ("com.google.gson.JsonParseException: Unknown loader: partner:box "
                 "(did you forget to register it?) Available loaders: neoforge:obj")
        self.assertTrue(self.events(model, cause, self.boundary))
        self.assertFalse(self.events(model, "java.lang.RuntimeException: fatal", self.boundary))
        self.assertFalse(self.events(model.replace("dep:", "unknown:"), cause, self.boundary))
        self.assertFalse(self.events(model.replace("resourceLoad", "Server thread"), cause, self.boundary))

    def test_multi_line_texture_is_a_distinct_observation_per_texture(self):
        header = self.warning.split(": Missing")[0] + ": Missing textures in model dep:block/file:"
        events = self.events(header, "    other:block/map", "    other:block/side", self.boundary)
        self.assertEqual(list(events.values()), [[2], [3]])

    def test_receipt_rederives_matches_and_refuses_duplicates_and_stale_evidence(self):
        row = dict(line=2, conditionId=control.PREFIX + "ModelManager", evidence=dict(kind=control.KIND))
        record = dict(path=str(self.root / "validation-run.json"), sha256="0" * 64)
        proof = dict(record=record, matches=[row])
        audit = dict(allowedConditions=[row], clientDependencyControl=record)
        with patch.object(control, "derive", return_value=proof):
            control.verify(audit, self.root)
            for bad in [dict(allowedConditions=[row]), dict(audit, allowedConditions=[row, row]),
                        dict(audit, allowedConditions=[dict(row, line=5)]),
                        dict(audit, clientDependencyControl=dict(record, sha256="1" * 64))]:
                with self.assertRaises(ValueError):
                    control.verify(bad, self.root)
