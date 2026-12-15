import sys
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from subprocess import CompletedProcess

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from case_graph import run_case


class IncrementalCases(unittest.TestCase):
    def test_changed_converter_identical_result_and_lane_revalidation(self):
        def stage(name, kind, inputs):
            return dict(id=name, kind=kind, inputs=inputs, command=[name, "{out}"], verify=["read", "{out}"],
                        scenario="game", runtime="pinned")
        stages = [stage("port", "convert", {"tool":"tool", "source":"src"}),
                  stage("jar", "build", {"tree":"@port/files"}),
                  stage("game", "native", {"mod":"@jar/files", "fixture":"world"}),
                  stage("client", "native", {"mod":"@jar/files"})]
        case = dict(route="forge-1.8.9-to-forge-1.12.2", id="fixture", environment="locked", stages=stages)
        calls = []
        def execute(args, **kwargs):
            cmd, output = args
            artifact = Path(output) / "files"
            if cmd == "read":
                return CompletedProcess(args, 0 if artifact.read_text() == "same" else 1)
            calls.append(cmd)
            artifact.write_text("same")
            return CompletedProcess(args, 0)
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            for f in ("tool", "src", "world"):
                (root / f).write_text("1")
            def check(expected):
                calls.clear()
                result = run_case(case, root, root / "cache", run=execute)
                self.assertEqual(calls, expected)
                return result
            check(["port", "jar", "game", "client"])
            check([])
            (root / "tool").write_text("2")
            check(["port"])
            (root / "world").write_text("2")
            report = check(["game"])
            (Path(report["client"]["output"]) / "files").write_text("edited")
            check(["client"])
            stages[-1]["scenario"] = "updated"
            check(["client"])
