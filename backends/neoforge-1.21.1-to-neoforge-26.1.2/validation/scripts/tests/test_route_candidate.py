"""The route runner finds the candidate's data run and its required runtime mods, or refuses."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SUPPORT = ROOT / 'scripts' / 'RouteCandidateSupport.ps1'
RUNNER = ROOT / 'scripts' / 'Invoke-RouteCandidate.ps1'
PWSH = shutil.which('pwsh')


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class RouteCandidateSupportTests(unittest.TestCase):
    def call(self, expression, files):
        with tempfile.TemporaryDirectory(prefix='modporter-route-candidate-') as directory:
            root = Path(directory)
            for name, text in files.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding='utf-8')
            command = f". '{SUPPORT}'; {expression.replace('ROOT', str(root))} | ConvertTo-Json -Depth 5 -Compress"
            result = subprocess.run([PWSH, '-NoProfile', '-Command', command], capture_output=True, text=True,
                                    creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            return result

    def test_scoped_route_requires_both_projects_and_retains_build_tasks(self):
        files = {'main/src/main/java/M.java': 'class M {}', 'common/src/main/java/C.java': 'class C {}',
                 'common/build.gradle': '// modporter-shared-compile-inputs-v1'}
        cmd = ("$src = @('ROOT/main/src/main/java/M.java','ROOT/common/src/main/java/C.java'); "
               "@{mainCompileSources=$src} | ConvertTo-Json | Set-Content 'ROOT/.modporter/source-sdk/classpath-current.json'; "
               "Get-RouteBuildScope 'ROOT' 'main' 'common'")
        files['.modporter/source-sdk/classpath-current.json'] = '{}'
        result = self.call(cmd, files)
        self.assertEqual(result.returncode, 0, result.stderr)
        scope = json.loads(result.stdout)
        self.assertEqual(scope['build'], [':common:build', ':main:build', ':main:modporterRouteArchive'])
        self.assertEqual(scope['assemble'], [':common:assemble', ':main:assemble'])
        self.assertEqual(scope['options'], ['--configure-on-demand'])
        self.assertNotEqual(self.call(cmd.replace(",'ROOT/common/src/main/java/C.java'", ''), files).returncode, 0)
        files['common/build.gradle'] = ''
        self.assertNotEqual(self.call(cmd, files).returncode, 0)
        normal = json.loads(self.call("Get-RouteBuildScope 'ROOT' 'main' ''", files).stdout)
        self.assertEqual(normal, dict(build=['build', 'modporterRouteArchive'], assemble=['assemble'], options=[]))

    def test_tree_digest_is_the_receipt_format(self):
        # Runtime registry receipts bind their 1.21.1 input by this digest (Python writes it, the runner checks it).
        import hashlib
        # No newlines: the helper writes text files, which would translate them on Windows.
        files = {'b.txt': 'second', 'a/x.json': '{}', '.hidden/z': 'z', 'A.txt': 'upper'}
        result = self.call("Get-TreeDigest 'ROOT'", files)
        self.assertEqual(result.returncode, 0, result.stderr)
        observed = json.loads(result.stdout)
        rows = []
        for name, text in files.items():
            data = text.encode('utf-8')
            rows.append((name, hashlib.sha256(data).hexdigest(), len(data)))
        rows.sort(key=lambda row: row[0])
        canonical = ''.join(f'{p}\t{h}\t{b}\n' for p, h, b in rows)
        self.assertEqual(observed['digest'], hashlib.sha256(canonical.encode('utf-8')).hexdigest())
        self.assertEqual(observed['fileCount'], 4)

    def data_runs(self, build, name='build.gradle'):
        result = self.call("(Get-DataRuns 'ROOT').runs", {name: build})
        self.assertEqual(result.returncode, 0, result.stderr)
        output = result.stdout.strip()
        return [] if not output else (json.loads(output) if output.startswith('[') else [json.loads(output)])

    def test_data_runs(self):
        groovy = 'neoForge {\n runs {\n  client {\n   client()\n  }\n  data {\n   clientData()\n   programArguments.addAll("--all")\n  }\n }\n}\n'
        self.assertEqual(self.data_runs(groovy), ['data'])
        kts = 'neoForge {\n runs {\n  create("generate") {\n   serverData()\n  }\n }\n}\n'
        self.assertEqual(self.data_runs(kts, 'build.gradle.kts'), ['generate'])
        self.assertEqual(self.data_runs('neoForge {\n runs {\n  server {\n   server()\n  }\n }\n}\n'), [])
        both = groovy.replace('  data {', '  serverGen {\n   serverData()\n  }\n  data {')
        self.assertEqual(sorted(self.data_runs(both)), ['data', 'serverGen'])

    def test_neogradle_data_runs(self):
        # NeoGradle userdev 7.x (Registrate's build): a run takes the run type of its name unless runType names another.
        plugin = "plugins {\n    id 'net.neoforged.gradle.userdev' version '7.1.25'\n}\n"
        runs = ("runs {\n    configureEach {\n        modSource project.sourceSets.main // {\n    }\n"
                "    client {\n        workingDirectory project.file('run')\n    }\n"
                "    clientData {\n        programArguments.addAll '--mod', 'testmod', '--output', file('src/generated/resources/{x}').path\n    }\n}\n")
        self.assertEqual(self.data_runs(plugin + runs), ['clientData'])
        renamed = runs.replace("    client {\n", "    gen {\n        runType 'serverData'\n")
        self.assertEqual(sorted(self.data_runs(plugin + renamed)), ['clientData', 'gen'])
        self.assertEqual(self.data_runs(runs), [])  # not a NeoGradle build: only ModDevGradle runs count
        result = self.call("(Get-DataRuns 'ROOT').runs", {'build.gradle': plugin + runs.replace('    client {', '    client.foo = 1\n    client {')})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('something other than run blocks', result.stderr)

    def required(self, toml, relative='src/main/resources/META-INF/neoforge.mods.toml'):
        result = self.call("@(Get-RequiredRuntimeMods 'ROOT' 'example')", {relative: toml})
        return result, (json.loads(result.stdout) if result.returncode == 0 and result.stdout.strip() else None)

    def test_required_runtime_mods(self):
        toml = '''modLoader="javafml"
[[mods]]
modId="example"
[[dependencies.example]]
modId="neoforge"
type="required"
[[dependencies.example]]
modId="mmlib"
type="required"
[[dependencies.example]]
modId="jei"
type="optional"
[[dependencies.example]]
modId="legacy_lib"
mandatory=true
'''
        result, mods = self.required(toml)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(sorted(mods), ['legacy_lib', 'mmlib'])
        result, mods = self.required(toml, 'src/main/templates/META-INF/neoforge.mods.toml')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(sorted(mods), ['legacy_lib', 'mmlib'])
        result, _ = self.required(toml.replace('modId="jei"\ntype="optional"', 'modId="jei"'))
        self.assertNotEqual(result.returncode, 0)
        result, _ = self.required(toml.replace('modId="mmlib"', 'modId="${dependency}"').replace('modId="${dependency}"\ntype', 'type'))
        self.assertNotEqual(result.returncode, 0)

    def resolve_dependencies(self, root, required, dependency_catalog='', port_catalog='', strict=False):
        prefix = 'Set-StrictMode -Version Latest; ' if strict else ''
        command = (f"{prefix}. '{SUPPORT}'; function Get-Sha256([string]$p) {{ (Get-FileHash -Algorithm SHA256 -LiteralPath $p).Hash.ToLowerInvariant() }}; "
                   f"Resolve-RouteRuntimeDependencies -Python '{sys.executable}' -CatalogScript '{ROOT / 'scripts' / 'port_catalog.py'}' "
                   f"-RequiredMods @({', '.join(repr(m) for m in required) or ''}) -CandidateJar '{root / 'dependent.jar'}' "
                   f"-DependencyCatalog '{dependency_catalog}' -PortCatalog '{port_catalog}' -EvidencePrefix '{root / 'evidence' / 'deps'}' "
                   "| ConvertTo-Json -Depth 8 -Compress")
        (root / 'evidence').mkdir(exist_ok=True)
        result = subprocess.run([PWSH, '-NoProfile', '-Command', command], capture_output=True, text=True,
                                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        return result, (json.loads(result.stdout) if result.returncode == 0 and result.stdout.strip() else None)

    def test_runtime_dependencies_come_from_the_candidate_itself_or_exactly_one_catalog(self):
        import hashlib
        import io
        import zipfile
        sys.path.insert(0, str(ROOT / 'scripts'))
        import port_catalog

        def jar(path, entries):
            buffer = io.BytesIO()
            with zipfile.ZipFile(buffer, 'w') as archive:
                for name, data in entries.items():
                    archive.writestr(name, data)
            path.write_bytes(buffer.getvalue())
            return path

        toml = 'modLoader="javafml"\nloaderVersion="[1,)"\nlicense="MIT"\n[[mods]]\nmodId="{0}"\nversion="1"\n'
        with tempfile.TemporaryDirectory(prefix='modporter-route-deps-') as directory:
            root = Path(directory)
            library = jar(root / 'libmod.jar', {'META-INF/neoforge.mods.toml': toml.format('libmod')})
            nested = io.BytesIO()
            with zipfile.ZipFile(nested, 'w') as archive:
                archive.writestr('META-INF/neoforge.mods.toml', toml.format('bundled'))
            jar(root / 'dependent.jar', {'META-INF/neoforge.mods.toml': toml.format('dependent'),
                                         'META-INF/jarjar/metadata.json': json.dumps({'jars': [{'path': 'META-INF/jarjar/b.jar'}]}),
                                         'META-INF/jarjar/b.jar': nested.getvalue()})
            sha = hashlib.sha256(library.read_bytes()).hexdigest()
            receipt = root / 'gate.json'
            receipt.write_text(json.dumps(dict(schema='modporter.neo2612-candidate-strict-checkpoint.v1', passed=True,
                                               target='neoforge@26.1.2', modId='libmod', candidate=dict(sha256=sha))))
            (root / 'lib.provenance.txt').write_text('Source: https://github.com/example/lib branch dev commit ' + 'a' * 40 + '\n')
            (root / 'deps.json').write_text('[]')
            catalog = root / 'ports-current.json'
            parser_args = publish_arguments(['publish', '--jar', str(library), '--receipt', str(receipt),
                                                  '--coordinate', 'org.crabmods:libmod-port:1.0.0', '--source-module', 'maven.example:libmod',
                                                  '--target-platform', 'neoforge@26.1.2', '--provenance', str(root / 'lib.provenance.txt'),
                                                  '--package-prefix', 'example.', '--pom-dependencies', str(root / 'deps.json'),
                                                  '--transitive', 'true', '--maven-root', str(root / 'maven'), '--catalog', str(catalog)])
            port_catalog.publish(parser_args)
            result, resolved = self.resolve_dependencies(root, ['libmod', 'bundled'], port_catalog=str(catalog))
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(resolved['providedByCandidate'], ['bundled', 'dependent'])
            published = root / 'maven/org/crabmods/libmod-port/1.0.0/libmod-port-1.0.0.jar'
            self.assertEqual(resolved['runtimeDependencies'], [f'file:{published.resolve().as_posix()}#sha256={sha}'])
            self.assertIsNotNone(resolved['portCatalogResolution'])
            legacy = root / 'legacy.json'
            legacy.write_text(json.dumps({'mods': {'libmod': {'coordinate': 'maven.example:libmod:1.0.0'}}}))
            result, _ = self.resolve_dependencies(root, ['libmod'], dependency_catalog=str(legacy), port_catalog=str(catalog))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('pinned by both', result.stderr)
            result, resolved = self.resolve_dependencies(root, ['libmod'], dependency_catalog=str(legacy))
            self.assertEqual(resolved['runtimeDependencies'], ['maven.example:libmod:1.0.0'])
            result, _ = self.resolve_dependencies(root, ['othermod'], port_catalog=str(catalog))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('othermod has no pinned 26.1.2 coordinate or port catalog candidate', result.stderr)
            ext = root / 'ext.json'
            ext.write_text(json.dumps({'mods': {'extmod': {'coordinate': 'maven.example:extmod:2.0.0'}}}))
            result, resolved = self.resolve_dependencies(root, ['extmod'], dependency_catalog=str(ext), port_catalog=str(catalog), strict=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(resolved['runtimeDependencies'], ['maven.example:extmod:2.0.0'])
            result, resolved = self.resolve_dependencies(root, ['libmod'], dependency_catalog=str(ext), port_catalog=str(catalog), strict=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(resolved['runtimeDependencies'], [f'file:{published.resolve().as_posix()}#sha256={sha}'])
            result, resolved = self.resolve_dependencies(root, ['bundled'])
            self.assertEqual((result.returncode, resolved['runtimeDependencies']), (0, []))

    def carried(self, record, generated, files):
        record_json = json.dumps(record).replace("'", "''")
        generated_list = ','.join(f"'{name}'" for name in generated) or "''"
        expression = (f"$record = '{record_json}' | ConvertFrom-Json; "
                      f"$result = Test-CarriedDataOutputs 'ROOT' $record @({generated_list} | Where-Object {{ $_ }}); "
                      "[ordered]@{ root = $result.root; files = $result.files }")
        return self.call(expression, files)

    def test_carried_data_outputs(self):
        import hashlib
        name = 'data/example/recipe/canvas.json'
        text = '{"neoforge:conditions":[]}'
        digest = hashlib.sha256(text.encode('utf-8')).hexdigest()
        record = {'root': 'src/carried/resources', 'files': [{'path': name, 'sha256': digest}]}
        files = {f'src/carried/resources/{name}': text, 'src/generated/resources/data/example/recipe/paper.json': '{}'}
        result = self.carried(record, ['data/example/recipe/paper.json'], files)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout), {'root': 'src/carried/resources', 'files': {name: digest}})
        # Also an output of the 26.1.2 data run, a changed file, an unrecorded file, an escaping root: refused.
        self.assertNotEqual(self.carried(record, [name], files).returncode, 0)
        self.assertNotEqual(self.carried(record, [], {**files, f'src/carried/resources/{name}': '{}'}).returncode, 0)
        self.assertNotEqual(self.carried(record, [], {**files, 'src/carried/resources/data/example/recipe/extra.json': '{}'}).returncode, 0)
        self.assertNotEqual(self.carried({**record, 'root': '../carried'}, [], files).returncode, 0)

    def test_candidate_module_root(self):
        files = {'worldedit-forge/build.gradle.kts': '', 'build.gradle.kts': ''}
        result = self.call("Get-CandidateModuleRoot 'ROOT' ''", files)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('modporter-route-candidate-', json.loads(result.stdout))
        self.assertFalse(json.loads(result.stdout).endswith('worldedit-forge'))
        result = self.call("Get-CandidateModuleRoot 'ROOT' 'worldedit-forge'", files)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(json.loads(result.stdout).endswith('worldedit-forge'))
        # A missing module, a path that leaves the project or is not plain: refused.
        for module in ('worldedit-fabric', '../worldedit-forge', 'worldedit-forge/..', 'C:/x'):
            self.assertNotEqual(self.call(f"Get-CandidateModuleRoot 'ROOT' '{module}'", files).returncode, 0, module)

    def archive(self, record, files, module='worldedit-forge', project=':worldedit-forge'):
        record_json = json.dumps(record).replace("'", "''")
        expression = (f"$export = Join-Path 'ROOT' 'route-archive.json'; "
                      f"[IO.File]::WriteAllText($export, '{record_json}'.Replace('@TOP@', 'ROOT'.Replace('\\', '\\\\'))); "
                      f"Get-CandidateArchive $export (Join-Path 'ROOT' '{module}') '{project}'")
        return self.call(expression, files)

    def test_candidate_archive_is_the_recorded_one_in_the_module_build_libs(self):
        import hashlib
        jar = 'worldedit-forge/build/libs/worldedit-dist.jar'
        files = {jar: 'dist', 'worldedit-forge/build/libs/worldedit.jar': 'plain', 'build/libs/root.jar': 'root'}
        digest = hashlib.sha256(b'dist').hexdigest()
        record = {'schema': 'modporter.route-archive.v1', 'project': ':worldedit-forge', 'projectDir': '@TOP@\\worldedit-forge',
                  'archiveTask': ':worldedit-forge:shadowJar',
                  'archive': {'path': '@TOP@\\worldedit-forge\\build\\libs\\worldedit-dist.jar', 'sha256': digest},
                  'excludedLintTasks': [{'path': ':worldedit-forge:checkstyleMain', 'type': 'org.gradle.api.plugins.quality.Checkstyle'}]}
        result = self.archive(record, files)
        self.assertEqual(result.returncode, 0, result.stderr)
        observed = json.loads(result.stdout)
        self.assertTrue(observed['path'].endswith('worldedit-dist.jar'))
        self.assertEqual(observed['task'], ':worldedit-forge:shadowJar')
        self.assertEqual(observed['excludedLintTasks'], record['excludedLintTasks'])
        # A record without the excluded lint list: refused.
        self.assertNotEqual(self.archive({k: v for k, v in record.items() if k != 'excludedLintTasks'}, files).returncode, 0)
        # Changed bytes, an archive outside the module's build/libs, another project or schema: refused.
        self.assertNotEqual(self.archive({**record, 'archive': {**record['archive'], 'sha256': '0' * 64}}, files).returncode, 0)
        outside = {'path': '@TOP@\\build\\libs\\root.jar', 'sha256': hashlib.sha256(b'root').hexdigest()}
        self.assertNotEqual(self.archive({**record, 'archive': outside}, files).returncode, 0)
        self.assertNotEqual(self.archive({**record, 'project': ':worldedit-core'}, files).returncode, 0)
        self.assertNotEqual(self.archive({**record, 'schema': 'other'}, files).returncode, 0)
        self.assertNotEqual(self.archive({**record, 'projectDir': '@TOP@'}, files).returncode, 0)

    def test_failed_candidate_is_diagnosed_from_one_complete_invocation(self):
        source = RUNNER.read_text(encoding="utf-8-sig")
        section = source.split("$baseArguments = $buildScope.build + $buildScope.options + @(", 1)[1]
        first, retry = section.split("$retryArguments =", 1)
        self.assertIn("'--continue'", first.split("$exit =", 1)[0])
        self.assertEqual(first.count("Invoke-CandidateGradle "), 1)
        self.assertIn("[IO.File]::Copy($buildLog, $probeLog, $false)", first)
        self.assertIn("$failureVerifier $probeLog $inheritedTasksLog @failedTasks", first)
        self.assertIn("modporterInheritedExcludedTasks=", retry)

    def test_runner_refuses_an_existing_evidence_root_and_bad_run_ids(self):
        result = subprocess.run([PWSH, '-NoProfile', '-File', str(RUNNER), '-RunId', 'Bad Id', '-ProjectRoot', '.',
                                 '-OriginalSourceRoot', '.', '-InputRoot', '.', '-Producer', str(RUNNER), '-PristineWorldPath', '.'],
                                capture_output=True, text=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        self.assertNotEqual(result.returncode, 0)


@unittest.skipUnless(sys.platform.startswith('linux') and PWSH, 'Linux PowerShell 7 is required')
class LinuxRouteTests(unittest.TestCase):
    def invoke(self, command):
        return subprocess.run([PWSH, '-NoProfile', '-NonInteractive', '-Command', command],
                              capture_output=True, text=True, timeout=25)

    def test_linux_honors_authored_build_entry_and_preserves_arguments_and_exit(self):
        with tempfile.TemporaryDirectory(prefix='modporter linux route ') as directory:
            project = Path(directory)
            (project / 'mod-build.ps1').write_text(
                'param([string]$Action, [Parameter(ValueFromRemainingArguments)] [string[]]$GradleArguments)\n'
                '[ordered]@{ action = $Action; argv = $GradleArguments } | ConvertTo-Json -Compress\n'
                'exit 37\n', encoding='utf-8')
            command = (f". '{SUPPORT}'; "
                       f"$p = Get-RouteGradleCommand -Root '{project}' -UseBuildEntry "
                       "-Arguments @('build','literal argument; $HOME','--offline'); "
                       "$argsForEntry = $p.arguments; & $p.executable @argsForEntry; exit $LASTEXITCODE")
            result = self.invoke(command)
            self.assertEqual(result.returncode, 37, result.stdout + result.stderr)
            self.assertEqual(json.loads(result.stdout),
                             {'action': 'gradle', 'argv': ['build', 'literal argument; $HOME', '--offline']})

            (project / 'scripts').mkdir()
            (project / 'scripts' / 'run_gradle.py').write_text(
                'import json, sys\nprint(json.dumps(sys.argv[1:]))\nraise SystemExit(42)\n', encoding='utf-8')
            result = self.invoke(command)
            self.assertEqual(result.returncode, 42, result.stdout + result.stderr)
            self.assertEqual(json.loads(result.stdout),
                             ['--project-root', str(project), 'gradle', '--',
                              'build', 'literal argument; $HOME', '--offline'])

    def test_linux_wrapper_without_build_entry_preserves_arguments_and_exit(self):
        with tempfile.TemporaryDirectory(prefix='modporter linux wrapper ') as directory:
            project = Path(directory)
            (project / 'gradlew').write_text("printf '%s\\n' \"$@\"\nexit 41\n", encoding='utf-8')
            command = (f". '{SUPPORT}'; "
                       f"$p = Get-RouteGradleCommand -Root '{project}' -UseBuildEntry "
                       "-Arguments @('build','literal argument','--offline'); "
                       "$argsForEntry = $p.arguments; & $p.executable @argsForEntry; exit $LASTEXITCODE")
            result = self.invoke(command)
            self.assertEqual(result.returncode, 41, result.stdout + result.stderr)
            self.assertEqual(result.stdout.splitlines(), ['build', 'literal argument', '--offline'])

    def test_headless_canonical_build_helper_propagates_offline_to_build_and_probe(self):
        # Load only the production helper AST; do not execute the enclosing route.
        command = (
            "$ErrorActionPreference = 'Stop'; "
            f"$ast = [System.Management.Automation.Language.Parser]::ParseFile('{RUNNER}', [ref]$null, [ref]$null); "
            "$fn = $ast.Find({ param($node) "
            "$node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and "
            "$node.Name -ceq 'Invoke-CandidateGradle' }, $true); "
            "if ($null -eq $fn) { throw 'Headless build helper not found' }; "
            "Invoke-Expression $fn.Extent.Text; "
            "function Get-GradleCommand([string]$Root,[string[]]$Arguments,[switch]$UseBuildEntry) "
            "{ @{ executable = 'fixture'; arguments = $Arguments } }; "
            "function Get-BuildEnvironment { @{} }; "
            "function Invoke-HiddenProcess([string]$Exe,[string[]]$Arguments,[string]$Root,"
            "[string]$Log,[hashtable]$Environment) { ConvertTo-Json -InputObject $Arguments -Compress }; "
            "$ProjectRoot = 'fixture'; $cacheArguments = @('--offline'); "
            "Invoke-CandidateGradle @('build','modporterRouteArchive') 'file'; "
            "Invoke-CandidateGradle @('build','--continue') 'file'; "
            "$cacheArguments = @(); Invoke-CandidateGradle @('build') 'file'"
        )
        result = self.invoke(command)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual([json.loads(line) for line in result.stdout.splitlines()],
                         [['build', 'modporterRouteArchive', '--offline'],
                          ['build', '--continue', '--offline'], ['build']])

    def test_linux_gametest_fixture_copy_includes_empty_directories_and_refuses_links(self):
        helper = ROOT / 'scripts' / 'GameTestDimensions.ps1'
        with tempfile.TemporaryDirectory(prefix='modporter fixture ') as directory:
            root = Path(directory)
            source = root / 'data'
            (source / 'nested' / 'empty').mkdir(parents=True)
            (source / 'nested' / 'with space.nbt').write_bytes(b'\0\xfffixture')
            (source / '.hidden').write_bytes(b'fixture dotfile')
            dest = root / 'installed'
            call = f"$ErrorActionPreference = 'Stop'; . '{helper}'; Copy-GameTestFixtureData '{source}'"
            result = self.invoke(f"{call} '{dest}'")
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertTrue((dest / 'nested' / 'empty').is_dir())
            self.assertEqual((dest / 'nested' / 'with space.nbt').read_bytes(), b'\0\xfffixture')
            self.assertEqual((dest / '.hidden').read_bytes(), b'fixture dotfile')
            result = self.invoke(f"{call} '{dest}'")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('destination already exists', result.stderr)
            (source / 'nested' / 'linked').symlink_to(dest, target_is_directory=True)
            bad = root / 'refused'
            result = self.invoke(f"{call} '{bad}'")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('must not contain links', result.stderr)
            self.assertFalse(bad.exists())


def publish_arguments(argv):
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from test_port_catalog import port_catalog_args
    return port_catalog_args(argv)


if __name__ == '__main__':
    unittest.main()
