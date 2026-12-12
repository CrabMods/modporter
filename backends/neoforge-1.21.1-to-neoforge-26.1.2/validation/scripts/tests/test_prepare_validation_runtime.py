"""Preserve the native dimension registry and validate the GameTest inventory."""
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[2]
PWSH = shutil.which('pwsh')
FIXTURE = ROOT / 'fixtures/vanilla-flat-world-preset.json'
SCRIPT = ROOT / 'scripts/GameTestDimensions.ps1'


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class GameTestDimensionsStagingTests(unittest.TestCase):
    def test_fixture_matches_minecraft_flat_preset_when_present(self):
        fixture = json.loads(FIXTURE.read_text(encoding='utf-8'))
        artifacts = sorted((ROOT / 'build/moddev/artifacts').glob('minecraft-patched-*.jar'))
        artifacts = [p for p in artifacts if not p.name.endswith('-sources.jar') and not p.name.endswith('-merged.jar')]
        if not artifacts:
            self.skipTest('minecraft-patched artifact jar not staged')
        with zipfile.ZipFile(artifacts[0], 'r') as archive:
            vanilla = json.loads(archive.read('data/minecraft/worldgen/world_preset/flat.json').decode('utf-8'))
        self.assertEqual(fixture, vanilla)

    def _run_stage(self, jar_entries_list):
        with tempfile.TemporaryDirectory(prefix='modporter-gametest-dims-') as directory:
            temp = Path(directory)
            jars = []
            for idx, entries in enumerate(jar_entries_list):
                jar_path = temp / f'mod-{idx}.jar'
                with zipfile.ZipFile(jar_path, 'w') as archive:
                    for rel, text in entries.items():
                        archive.writestr(rel, text)
                jars.append(str(jar_path))
            inventory = temp / 'gametest-dimensions.json'
            jar_expr = '@(' + ', '.join("'" + p.replace("'", "''") + "'" for p in jars) + ')'
            cmd = (
                f"& {{ . '{SCRIPT}'; "
                f"Write-GameTestDimensionInventory -JarPaths {jar_expr} "
                f"-RuntimeDirectory '{temp}' | Out-Null }}"
            )
            result = subprocess.run(
                [PWSH, '-NoProfile', '-Command', cmd],
                capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0),
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertFalse((temp / "gametest-packs/modporter_gametest_dimensions").exists())
            return json.loads(inventory.read_text(encoding="utf-8"))

    def test_records_both_conditional_and_unconditional_stems_without_early_decoding(self):
        dim_json = {
            'type': 'examplemod:mirror_world',
            'generator': {
                'type': 'minecraft:noise',
                'biome_source': {'type': 'minecraft:fixed', 'biome': 'minecraft:plains'},
                'single_layer': [{'block': 'minecraft:stone', 'height': 1}],
                'settings': 'minecraft:overworld',
            },
        }
        conditional = {"neoforge:conditions": [{"type": "examplemod:module_enabled"}],
                       "type": "examplemod:conditional", "generator": {"type": "examplemod:custom"}}
        dims = self._run_stage([{'data/examplemod/dimension/test_dim.json': json.dumps(dim_json)},
                                {'data/other/dimension/special.json': json.dumps(conditional)}])
        self.assertEqual(dims, {"examplemod:test_dim": dim_json, "other:special": conditional})

    def test_empty_inventory_excludes_vanilla_dimensions_and_recipes(self):
        self.assertEqual(self._run_stage([{"data/examplemod/recipe/thing.json": "{}",
                                           "data/minecraft/dimension/overworld.json": "{}"}]), {})
