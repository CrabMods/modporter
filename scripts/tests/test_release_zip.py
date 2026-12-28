"""Regression tests for the release path, not a substitute for running the two real archives."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_zip
import zip_consumer
import component_distribution


class DownloadTests(unittest.TestCase):
    def test_cold_checks_use_the_workflow_harness_and_the_tagged_distribution(self):
        workflow = (ROOT / ".github/workflows/release.yml").read_text()
        for job in ("standalone", "verify-public"):
            start = workflow.index("\n  " + job + ":\n")
            code = workflow[start:].split("      - name: Set up public Java toolchains", 1)[0]
            self.assertIn("ref: ${{ github.sha }}", code)
            self.assertIn("persist-credentials: false", code)
        self.assertIn("ref: refs/tags/${{ inputs.release-tag }}", workflow.split("\n  stage:\n", 1)[0])
        self.assertIn("ref: ${{ needs.candidate.outputs.commit }}", workflow.split("\n  stage:\n", 1)[1])

    def test_bigtrees_verifies_the_exact_file_it_extracts(self):
        from unittest.mock import patch
        import forge1122_standalone as forge
        import standalone_release_inputs as inputs

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            name = inputs.BIGTREES_ARCHIVE
            fixture = root / name
            with zipfile.ZipFile(fixture, "w") as z:
                z.writestr("fixture/build.gradle", "// fixture\n")
            original = fixture.read_bytes()
            pin = (inputs.ARCHIVES[name][0], hashlib.sha256(original).hexdigest())
            args = (root, root, root, root / "components.zip", root, root, {})
            with patch.dict(inputs.ARCHIVES, {name: pin}), patch.object(forge, "prepare_pair"), \
                    patch.object(forge, "fetch_archive") as fetch, \
                    patch.object(forge, "_extract_zip", side_effect=StopIteration) as extract:
                with self.assertRaises(StopIteration):
                    forge.run_forge1122(*args)
                extract.assert_called_once_with(fixture, root / "upstream")
                fetch.assert_not_called()
                extract.reset_mock()
                fixture.write_bytes(original + b"corrupt")
                with self.assertRaisesRegex(RuntimeError, "Missing or invalid pinned archive"):
                    forge.run_forge1122(*args)
                fetch.assert_not_called()
                extract.assert_not_called()
                fixture.unlink()
                fetch.side_effect = lambda directory, archive: (directory / archive).write_bytes(original)
                with self.assertRaises(StopIteration):
                    forge.run_forge1122(*args)
                fetch.assert_called_once_with(root, name)
                extract.assert_called_once_with(fixture, root / "upstream")

    def test_read_only_runners_consume_the_verified_draft_download(self):
        workflow = (ROOT / ".github/workflows/release.yml").read_text()
        stage = workflow.split("\n  stage:\n", 1)[1].split("\n  inputs:\n", 1)[0]
        check = workflow.split("\n  standalone:\n", 1)[1].split("\n  release:\n", 1)[0]
        bundle = "name: verified-draft-${{ github.run_id }}"
        self.assertIn("contents: write", stage)
        self.assertLess(stage.index("scripts/release_zip.py stage"), stage.index(bundle))
        self.assertIn("dist/modporter-*-components.zip\n", stage)
        self.assertIn("dist/modporter-*-components.zip.sha256", stage)
        self.assertIn("contents: read", check)
        self.assertNotIn("contents: write", check)
        self.assertNotIn("GH_TOKEN:", check)
        self.assertNotIn("scripts/release_zip.py draft", check)
        self.assertIn("needs: [candidate, inputs, stage]", check)
        self.assertIn(bundle + "\n          path: dist", check)
        self.assertIn("if: inputs.verify-published == true", check)
        self.assertIn("scripts/release_zip.py public", check)
        self.assertLess(check.index(bundle), check.index("Get-FileHash $zip"))
        self.assertLess(check.index("Get-FileHash $zip"), check.index("--distribution $zip --checksums"))
        self.assertIn("scripts/release_zip.py draft", workflow.split("\n  release:\n", 1)[1])

    def test_draft_and_public_path_both_execute_the_launcher(self):
        workflow = (ROOT / ".github/workflows/release.yml").read_text()
        self.assertNotIn("all.jar", workflow)
        self.assertNotIn("modporter-package-", workflow)
        self.assertNotIn("SHA256SUMS", workflow)
        self.assertIn("needs: [candidate, release, verify-public]", workflow)
        self.assertIn("scripts/release_zip.py promote", workflow)
        self.assertIn("scripts/release_zip.py public", workflow)
        self.assertEqual(2, workflow.count("--distribution $zip --checksums"))
        ci = (ROOT / ".github/workflows/ci.yml").read_text()
        self.assertIn("zip-first-use-", ci)
        self.assertNotIn("all.jar", ci)
        self.assertNotIn("modporter-package-", ci)
        for path in ROOT.glob("backends/*/validation/smoke_runner.py"):
            runner = path.read_text()
            self.assertIn('cli, "port"', runner, str(path))
            self.assertNotIn('"-jar"', runner)
            if path.parts[-3] == 'forge-1.18.2-to-forge-1.19.2':
                self.assertEqual(runner.count('"--sdk-lock"'), 2)
                self.assertIn('if custom:\n        port_cmd.extend(["--offline", "--sdk-lock", str(sdk_lock)])', runner)
            else:
                self.assertNotIn('"--sdk-lock"', runner)
        for name in ["legacy_forge_standalone.py", "forge1122_standalone.py"]:
            runner = (ROOT / "scripts" / name).read_text()
            self.assertIn("zip_consumer.launcher", runner)
            self.assertNotIn('"-jar"', runner)
            self.assertNotIn('"--sdk-lock"', runner)

    def test_download_rejects_wrong_digest_missing_sdk_and_extra_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            archive = root / "modporter-1.2.3-components.zip"
            def write(files):
                lock = dict(format=1, api=1, components={}, version="1.2.3",
                            files={k:hashlib.sha256(v).hexdigest() for k,v in files.items()})
                with zipfile.ZipFile(archive, "w") as z:
                    for name, value in files.items():
                        z.writestr(name, value)
                    z.writestr("components.lock.json", json.dumps(lock))
                digest = zip_consumer.digest(archive)
                Path(str(archive)+".sha256").write_text(digest+"  "+archive.name)
                return digest
            files = {"core/modporter.jar":b"sample", "modporter":b"user", "modporter.cmd":b"user"}
            def check(expected):
                return release_zip.checked(root, archive.name, "1.2.3", expected)
            with self.assertRaisesRegex(ValueError, "launcher"):
                check(write(files))
            files["sdk/scripts/zip_sdk.py"] = b"helper"
            sha = write(files)
            self.assertEqual(check(sha), sha)
            with self.assertRaisesRegex(ValueError, "accepted"):
                check("0"*64)
            with self.assertRaisesRegex(ValueError, "Unsafe"):
                check(write({**files, "../escape":b"x"}))
            with self.assertRaisesRegex(ValueError, "Unsafe"):
                check(write({**files, "core/modporter-1.2.3-all.jar":b"x"}))
            sha = write(files)
            (root / "other.asset").touch()
            with self.assertRaisesRegex(ValueError, "exactly"):
                check(sha)

    def test_zip_sdk_helpers_import_outside_repo(self):
        import components
        import shutil
        import subprocess
        with tempfile.TemporaryDirectory(prefix="consumer ") as directory:
            location = Path(directory) / "sdk"
            for name in component_distribution.sdk_files(components.load(ROOT)):
                item = location / name
                item.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(ROOT / name, item)
            probe = """import importlib.util, pathlib, sys
root = pathlib.Path('sdk').resolve()
sys.path.insert(0, str(root/'scripts'))
import zip_sdk, legacy_forge_standalone, forge1122_standalone
import prepare_forge1165_sdk, prepare_forge1182_sdk, prepare_forge1192_sdk
import prepare_forge1201_sdk, prepare_forge1192_backport_sdk
for file in root.glob('backends/*/validation/*.py'):
    zip_sdk.module(file)
"""
            subprocess.run([sys.executable,"-IB","-c",probe],cwd=directory,check=True)
