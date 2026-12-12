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
        qualified = provider.split("private val projectionPayload = listOf(", 1)[1].split(")", 1)[0]

        def paths(block):
            result = re.findall(r'"([A-Za-z_0-9./-]+\.(?:py|java|java\.template))"', block)
            self.assertTrue(result)
            self.assertEqual(len(result), len(set(result)))
            return set(result)

        core, yarn = paths(baseline), paths(optional)
        self.assertFalse(core & yarn)
        projected = paths(qualified)
        self.assertFalse((core | yarn) & projected)
        rules = paths(provider.split("private val yarnRules = listOf(", 1)[1].split(")", 1)[0])
        self.assertFalse((core | yarn | projected) & rules)
        self.assertEqual(rules, {
            "fabric_h1_dispatch.py", "fabric/yarn_h1.py", "fabric/yarn_layout.py", "fabric_sdk_preflight.py",
            "fabric/yarn/YarnContract.java", "fabric/yarn/YarnPass.java", "fabric/yarn/PayloadPass.java",
            "fabric/yarn/FoodPass.java", "fabric/yarn/DebugPass.java", "fabric/yarn/PositionedPass.java",
            "fabric/yarn/AtlasPass.java", "fabric/yarn/AtlasBounds.java", "fabric/yarn/AtlasCells.java",
            "fabric/yarn/AtlasBridge.java.template",
        })
        export = paths(provider.split("private val yarnExport = listOf(", 1)[1].split(")", 1)[0])
        self.assertFalse((core | yarn | projected | rules) & export)
        self.assertEqual(export, {
            "fabric_yarn_export.py", "fabric_yarn_independent.py", "fabric_independent_h1.py",
            "fabric/independent/IndependentH1.java", "fabric/independent/YarnNamedTable.java",
            "fabric/independent/YarnSelectors.java",
        })
        self.assertEqual(paths(shipped), core | yarn | projected | rules | export)
        self.assertEqual(projected, {
            "fabric_h1_projection.py", "fabric/qualified_h1.py", "fabric/qualified_layout.py",
            "fabric/qualified/StateContract.java", "fabric/qualified/StatePropertyRules.java",
            "fabric/qualified/LegacyIdentityStrategy.java", "fabric/qualified/RecordVariantRule.java",
            "fabric/qualified/ImmutableReferenceView.java.template",
        })
        self.assertTrue(all((scripts / p).is_file() for p in projected))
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
            for item in projected:
                path = work / item
                path.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(scripts / item, path)
            command[-2] = command[-2].replace("fabric_port.py", "fabric_h1_projection.py")
            command[-1] = "--help"
            preview = subprocess.run(command, cwd=work, capture_output=True, text=True, timeout=15)
            self.assertEqual(preview.returncode, 0, preview.stderr)
            self.assertIn("--trusted-intent-sha256", preview.stdout)
            for item in rules | yarn:
                path = work / item
                path.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(scripts / item, path)
            command[-2] = command[-2].replace("fabric_h1_projection.py", "fabric_h1_dispatch.py")
            dispatch = subprocess.run(command, cwd=work, capture_output=True, text=True, timeout=15)
            self.assertEqual(dispatch.returncode, 0, dispatch.stderr)
            self.assertIn("--trusted-profile-sha256", dispatch.stdout)
            for item in export:
                path = work / item
                path.parent.mkdir(exist_ok=True, parents=True)
                shutil.copyfile(scripts / item, path)
            command[-2] = command[-2].replace("fabric_h1_dispatch.py", "fabric_yarn_export.py")
            exported = subprocess.run(command, cwd=work, capture_output=True, text=True, timeout=15)
            self.assertEqual(exported.returncode, 0, exported.stderr)
            self.assertIn("--trusted-receipt-sha256", exported.stdout)
