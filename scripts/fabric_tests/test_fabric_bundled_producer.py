"""The real resource allowlist must be runnable without the scripts checkout."""
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest


class FabricBundledProducerTests(unittest.TestCase):
    def test_bundled_provider_startup(self):
        root = Path(__file__).resolve().parents[2]
        scripts = root / "scripts"
        provider = (root / "src/main/kotlin/com/modporter/backends/fabric/FabricSourceRouteProvider.kt").read_text()
        gradle = (root / "build.gradle.kts").read_text()
        shipped = gradle.split('from("scripts") {', 1)[1].split('into("modporter/fabric-source")', 1)[0]
        baseline = provider.split("private val payload = listOf(", 1)[1].split(")", 1)[0]
        optional = provider.split("private val mappingPayload = listOf(", 1)[1].split(")", 1)[0]

        def paths(block):
            result = re.findall(r'"([A-Za-z_0-9./-]+\.py)"', block)
            self.assertTrue(result)
            self.assertEqual(len(result), len(set(result)))
            return set(result)

        core, yarn = paths(baseline), paths(optional)
        self.assertFalse(core & yarn)
        self.assertEqual(paths(shipped), core | yarn)
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            for item in sorted(core):
                src = (scripts / item).resolve(strict=True)
                self.assertTrue(src.is_relative_to(scripts))
                path = work / item
                path.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(src, path)
            # Equivalent to the bundled provider's isolated launch. Running from
            # the checkout would hide a missing transitive Python resource.
            command = [sys.executable, "-I", "-B", "-c",
                       "import runpy,sys;sys.path.insert(0,'.');runpy.run_path('fabric_port.py',run_name='__main__')",
                       "routes"]
            launched = subprocess.run(command, cwd=work, capture_output=True, text=True, timeout=15)
            self.assertEqual(launched.returncode, 0, launched.stderr)
            self.assertEqual(json.loads(launched.stdout)["kind"], "fabric-route-catalog")
            self.assertFalse((work / "fabric_tests").exists())
