"""Stage custom mod dimensions into a 26.1.2 GameTest flat world preset pack."""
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
            packs = temp / 'gametest-packs'
            jar_expr = '@(' + ', '.join("'" + p.replace("'", "''") + "'" for p in jars) + ')'
            cmd = (
                f"& {{ . '{SCRIPT}'; "
                f"Write-GameTestCustomDimensionsPack -JarPaths {jar_expr} "
                f"-PacksDirectory '{packs}' -FlatPresetFixturePath '{FIXTURE}' | Out-Null }}"
            )
            result = subprocess.run(
                [PWSH, '-NoProfile', '-Command', cmd],
                capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0),
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            pack_root = packs / 'modporter_gametest_dimensions'
            if not pack_root.exists():
                return None, None
            mcmeta = json.loads((pack_root / 'pack.mcmeta').read_text(encoding='utf-8'))
            flat = json.loads((pack_root / 'data/minecraft/worldgen/world_preset/flat.json').read_text(encoding='utf-8'))
            return mcmeta, flat

    def test_stages_custom_dimensions_with_2612_pack_format_and_single_element_arrays(self):
        dim_json = {
            'type': 'examplemod:mirror_world',
            'generator': {
                'type': 'minecraft:noise',
                'biome_source': {'type': 'minecraft:fixed', 'biome': 'minecraft:plains'},
                'single_layer': [{'block': 'minecraft:stone', 'height': 1}],
                'settings': 'minecraft:overworld',
            },
        }
        mcmeta, flat = self._run_stage([{'data/examplemod/dimension/test_dim.json': json.dumps(dim_json)}])
        self.assertIsNotNone(mcmeta)
        self.assertEqual(mcmeta['pack']['min_format'], [101, 1])
        self.assertEqual(mcmeta['pack']['max_format'], [101, 1])
        self.assertNotIn('pack_format', mcmeta['pack'])
        self.assertNotIn('supported_formats', mcmeta['pack'])
        dims = flat['dimensions']
        self.assertIn('minecraft:overworld', dims)
        self.assertIn('minecraft:the_end', dims)
        self.assertIn('minecraft:the_nether', dims)
        self.assertEqual(dims['examplemod:test_dim'], dim_json)
        self.assertEqual(dims['examplemod:test_dim']['generator']['single_layer'], [{'block': 'minecraft:stone', 'height': 1}])

    def test_skips_pack_when_no_custom_dimensions_present(self):
        mcmeta, flat = self._run_stage([{'data/examplemod/recipe/thing.json': '{"type":"minecraft:crafting_shapeless"}'}])
        self.assertIsNone(mcmeta)
        self.assertIsNone(flat)
