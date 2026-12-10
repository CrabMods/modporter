"""Generated dependency candidates are published only with a passed gate for their exact JAR, and dependents resolve them."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / 'scripts' / 'port_catalog.py'
sys.path.insert(0, str(ROOT / 'scripts'))
import port_catalog  # noqa: E402

REVISION = 'b7818f6' + '0' * 33
MOD_TOML = 'modLoader="javafml"\nloaderVersion="[1,)"\nlicense="MIT"\n[[mods]]\nmodId="{mod}"\nversion="1.0.0"\n'
REQUIRE_TOML = MOD_TOML + '[[dependencies.{mod}]]\nmodId="{dependency}"\ntype="required"\nversionRange="[1,)"\nordering="NONE"\nside="BOTH"\n'


def jar_bytes(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w') as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buffer.getvalue()


class PortCatalogTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix='modporter-port-catalog-')
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.maven = self.root / 'ports-maven'
        self.catalog = self.root / 'ports-current.json'

    def write(self, name, data):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data if isinstance(data, bytes) else data.encode('utf-8'))
        return path

    def mod_jar(self, name, mod, extra=None):
        entries = {'META-INF/neoforge.mods.toml': MOD_TOML.format(mod=mod), f'{mod}/Main.class': name}
        entries.update(extra or {})
        return self.write(f'build/{name}.jar', jar_bytes(entries))

    def receipt(self, name, jar, schema='modporter.neo2612-candidate-strict-checkpoint.v1', mod='libmod', **changes):
        sha = hashlib.sha256(Path(jar).read_bytes()).hexdigest()
        document = dict(schema=schema, passed=True, target='neoforge@26.1.2')
        if schema == 'modporter.neo2612-candidate-strict-checkpoint.v1':
            document.update(modId=mod, candidate=dict(path=str(jar), sha256=sha))
        else:
            document.update(library=dict(path=str(jar), sha256=sha))
        document.update(changes)
        return self.write(f'evidence/{name}.json', json.dumps(document))

    def provenance(self, name='lib.provenance.txt', text=None):
        return self.write(name, text if text is not None else
                          f'Lib input.\nSource: https://github.com/example/lib branch 1.21 commit {REVISION} (git archive).\n')

    def publish(self, jar, receipt, coordinate='org.crabmods:libmod-modporter-port:1.0.0', module='maven.example:libmod',
                dependencies=(), provenance=None, transitive='true', supersede=False, prefixes=('example.lib.',), cli=False):
        deps = self.write(f'deps-{coordinate.replace(":", "_")}.json', json.dumps(list(dependencies)))
        argv = ['publish', '--jar', str(jar), '--receipt', str(receipt), '--coordinate', coordinate, '--source-module', module,
                '--target-platform', 'neoforge@26.1.2', '--pom-dependencies', str(deps), '--transitive', transitive,
                '--maven-root', str(self.maven), '--catalog', str(self.catalog)]
        for path in (provenance or [self.provenance()]):
            argv += ['--provenance', str(path)]
        for prefix in prefixes:
            argv += ['--package-prefix', prefix]
        if supersede:
            argv.append('--supersede')
        if cli:
            import contextlib
            output = self.root / f'publish-output-{len(list(self.root.glob("publish-output-*.json")))}.json'
            with contextlib.redirect_stdout(io.StringIO()):
                code = port_catalog.main(argv + ['--output', str(output)])
            return code, json.loads(output.read_text(encoding='utf-8'))
        return port_catalog.publish(port_catalog_args(argv))

    def refused(self, message, *args, **kwargs):
        with self.assertRaises(port_catalog.Refusal) as caught:
            self.publish(*args, **kwargs)
        self.assertIn(message, str(caught.exception))

    def test_publish_writes_maven_layout_pom_receipt_and_exact_catalog_entry(self):
        jar = self.mod_jar('libmod', 'libmod')
        receipt = self.receipt('libmod', jar)
        result = self.publish(jar, receipt, dependencies=[dict(coordinate='org.example:util:2.0.1', scope='compile')])
        version_dir = self.maven / 'org/crabmods/libmod-modporter-port/1.0.0'
        for name in ('libmod-modporter-port-1.0.0.jar', 'libmod-modporter-port-1.0.0.pom',
                     'libmod-modporter-port-1.0.0-modporter-receipt.json', 'libmod-modporter-port-1.0.0.jar.sha1',
                     'libmod-modporter-port-1.0.0.jar.sha256', 'libmod-modporter-port-1.0.0.pom.sha256'):
            self.assertTrue((version_dir / name).is_file(), name)
        self.assertEqual((version_dir / 'libmod-modporter-port-1.0.0.jar').read_bytes(), jar.read_bytes())
        self.assertTrue((version_dir.parent / 'maven-metadata.xml').is_file())
        pom = (version_dir / 'libmod-modporter-port-1.0.0.pom').read_text(encoding='utf-8')
        for fragment in ('<groupId>org.crabmods</groupId>', '<organization><name>CrabMods</name>',
                         '<scm><url>https://github.com/example/lib</url><tag>' + REVISION + '</tag></scm>',
                         '<name>MIT</name>', '<artifactId>util</artifactId>', '<scope>compile</scope>'):
            self.assertIn(fragment, pom)
        catalog = json.loads(self.catalog.read_text(encoding='utf-8'))
        entry = catalog['candidates'][0]
        self.assertEqual(list(entry), list(port_catalog.ENTRY_KEYS))
        self.assertEqual(entry['repository'], 'ports-maven')
        self.assertEqual(entry['validationReceipt'],
                         'ports-maven/org/crabmods/libmod-modporter-port/1.0.0/libmod-modporter-port-1.0.0-modporter-receipt.json')
        self.assertEqual(entry['sourceRevision'], REVISION)
        self.assertEqual(entry['license'], 'MIT')  # from the JAR's mods.toml: the provenance names none
        self.assertEqual(result['gate']['schema'], 'modporter.neo2612-candidate-strict-checkpoint.v1')
        before = self.catalog.read_bytes()
        again = self.publish(jar, receipt, dependencies=[dict(coordinate='org.example:util:2.0.1', scope='compile')])
        self.assertEqual(again['written'], [])
        self.assertEqual(self.catalog.read_bytes(), before)

    def test_publish_command_reports_the_published_entry_or_the_refusal(self):
        jar = self.mod_jar('libmod', 'libmod')
        receipt = self.receipt('libmod', jar)
        code, result = self.publish(jar, receipt, cli=True)
        self.assertEqual(code, 0)
        self.assertEqual(result['published']['coordinate'], 'org.crabmods:libmod-modporter-port:1.0.0')
        self.assertEqual(result['gate']['schema'], 'modporter.neo2612-candidate-strict-checkpoint.v1')
        code, again = self.publish(jar, receipt, cli=True)
        self.assertEqual((code, again['written']), (0, []))
        code, refused = self.publish(jar, self.receipt('failed', jar, passed=False), cli=True)
        self.assertEqual(code, 2)
        self.assertTrue(refused['refused'])
        self.assertIn('did not pass', refused['reason'])

    def test_receipts_must_pass_exactly_this_jar_on_this_platform(self):
        jar = self.mod_jar('libmod', 'libmod')
        other = self.mod_jar('other', 'libmod', {'extra.txt': 'x'})
        self.refused('not the published JAR', jar, self.receipt('other', other))
        self.refused('did not pass', jar, self.receipt('failed', jar, passed=False))
        self.refused('not an artifact-specific gate receipt', jar, self.receipt('raw', jar, schema='modporter.something.v1'))
        self.refused('not neoforge@26.1.2', jar, self.receipt('platform', jar, target='neoforge@1.21.1'))
        self.refused('which the JAR does not declare', jar, self.receipt('mod', jar, mod='othermod'))

    def test_attribution_and_coordinates_are_refused_unless_exact(self):
        jar = self.mod_jar('libmod', 'libmod')
        receipt = self.receipt('libmod', jar)
        self.refused('publisher coordinate', jar, receipt, coordinate='com.example:libmod:1.0.0')
        abbreviated = self.provenance('short.provenance.txt', 'Source: https://github.com/example/lib branch 1.21 commit b7818f6\n')
        self.refused('abbreviated', jar, receipt, provenance=[abbreviated])
        conflict = self.write('conflict.provenance.json', json.dumps(dict(repository='https://github.com/example/other.git',
                                                                           commit=REVISION)))
        self.refused('provenance conflict', jar, receipt, provenance=[self.provenance(), conflict])
        library = self.write('build/library.jar', jar_bytes({'example/lib/Api.class': b'api'}))
        self.refused('no license', library, self.receipt('library', library, schema='modporter.neo2612-library-gate.v1'))
        self.refused('exact group:artifact:version', jar, receipt,
                     dependencies=[dict(coordinate='org.example:util:2.+', scope='compile')])
        self.refused('scope', jar, receipt, dependencies=[dict(coordinate='org.example:util:2.0', scope='provided')])

    def test_duplicates_hash_mismatches_and_supersession(self):
        jar = self.mod_jar('libmod', 'libmod')
        self.publish(jar, self.receipt('libmod', jar))
        rebuilt = self.mod_jar('rebuilt', 'libmod', {'rebuilt.txt': 'y'})
        rebuilt_receipt = self.receipt('rebuilt', rebuilt)
        self.refused('already published with JAR', rebuilt, rebuilt_receipt)
        self.refused('--supersede', rebuilt, rebuilt_receipt, coordinate='org.crabmods:libmod-modporter-port:1.0.1')
        result = self.publish(rebuilt, rebuilt_receipt, coordinate='org.crabmods:libmod-modporter-port:1.0.1', supersede=True)
        self.assertEqual(result['superseded'], ['org.crabmods:libmod-modporter-port:1.0.0'])
        catalog = json.loads(self.catalog.read_text(encoding='utf-8'))
        self.assertEqual([e['coordinate'] for e in catalog['candidates']], ['org.crabmods:libmod-modporter-port:1.0.1'])
        self.assertTrue((self.maven / 'org/crabmods/libmod-modporter-port/1.0.0/libmod-modporter-port-1.0.0.jar').is_file())
        metadata = (self.maven / 'org/crabmods/libmod-modporter-port/maven-metadata.xml').read_text(encoding='utf-8')
        self.assertIn('<version>1.0.0</version>', metadata)
        self.assertIn('<latest>1.0.1</latest>', metadata)
        foreign = self.mod_jar('foreign', 'foreignmod')
        target = self.maven / 'org/crabmods/foreign-port/1.0.0/foreign-port-1.0.0.jar'
        target.parent.mkdir(parents=True)
        target.write_bytes(b'not the candidate')
        self.refused('different bytes', foreign, self.receipt('foreign', foreign, mod='foreignmod'),
                     coordinate='org.crabmods:foreign-port:1.0.0', module='maven.example:foreign')
        dependency_on_upstream = self.mod_jar('dependent', 'dependent')
        self.refused('upstream module with a port candidate', dependency_on_upstream, self.receipt('dependent', dependency_on_upstream, mod='dependent'),
                     coordinate='org.crabmods:dependent-port:1.0.0', module='maven.example:dependent',
                     dependencies=[dict(coordinate='maven.example:libmod:1.3.16', scope='runtime')])

    def test_library_gate_receipts_publish_with_provenance_license(self):
        library = self.write('build/library.jar', jar_bytes({'example/lib/Api.class': b'api'}))
        provenance = self.provenance('lib.provenance.txt', f'Source: https://github.com/example/lib.git branch dev commit {REVISION}\n'
                                                           'License: MPL-2.0\n')
        result = self.publish(library, self.receipt('library', library, schema='modporter.neo2612-library-gate.v1'),
                              coordinate='org.crabmods:lib-modporter-port:1.4.8', module='com.example:lib', provenance=[provenance],
                              transitive='false')
        self.assertEqual(result['published']['license'], 'MPL-2.0')
        self.assertEqual(result['published']['upstreamUrl'], 'https://github.com/example/lib')
        self.assertFalse(result['published']['transitive'])
        # A gate that ran the library with declared dependencies fixes its POM dependencies.
        rebuilt = self.write('build/library2.jar', jar_bytes({'example/lib/Api.class': b'api2'}))
        gated = [dict(coordinate='net.neoforged:testframework:26.1.2.126', scope='runtime')]
        receipt = self.receipt('library2', rebuilt, schema='modporter.neo2612-library-gate.v1', dependencies=gated)
        self.refused('differ from the ones the gate ran with', rebuilt, receipt, coordinate='org.crabmods:lib-modporter-port:1.4.9',
                     module='com.example:lib', provenance=[provenance], supersede=True)
        published = self.publish(rebuilt, receipt, coordinate='org.crabmods:lib-modporter-port:1.4.9', module='com.example:lib',
                                 provenance=[provenance], dependencies=gated, supersede=True)
        self.assertEqual(published['pom']['dependencies'], gated)

    def test_resolve_dependents_through_own_mods_catalog_and_pom(self):
        base_jar = self.mod_jar('basemod', 'basemod')
        self.publish(base_jar, self.receipt('basemod', base_jar, mod='basemod'), coordinate='org.crabmods:basemod-port:2.0.0',
                     module='maven.example:basemod')
        lib_jar = self.mod_jar('libmod', 'libmod')
        self.publish(lib_jar, self.receipt('libmod', lib_jar),
                     dependencies=[dict(coordinate='org.crabmods:basemod-port:2.0.0', scope='compile'),
                                   dict(coordinate='org.example:util:2.0.1', scope='runtime')])
        nested = jar_bytes({'META-INF/neoforge.mods.toml': MOD_TOML.format(mod='bundled')})
        dependent = self.write('build/dependent.jar', jar_bytes({
            'META-INF/neoforge.mods.toml': REQUIRE_TOML.format(mod='dependent', dependency='libmod'),
            'META-INF/jarjar/metadata.json': json.dumps({'jars': [{'path': 'META-INF/jarjar/bundled.jar'}]}),
            'META-INF/jarjar/bundled.jar': nested}))
        result = port_catalog.resolve(self.catalog, 'neoforge@26.1.2', dependent, ['libmod', 'bundled'])
        self.assertTrue(result['resolved'])
        self.assertEqual(result['providedByCandidate'], ['bundled', 'dependent'])
        self.assertEqual([s['coordinate'] for s in result['selected']],
                         ['org.crabmods:libmod-modporter-port:1.0.0', 'org.crabmods:basemod-port:2.0.0'])
        self.assertTrue(result['runtimeDependencies'][0].startswith('file:') and
                        result['runtimeDependencies'][0].endswith('#sha256=' + hashlib.sha256(lib_jar.read_bytes()).hexdigest()))
        self.assertEqual(result['runtimeDependencies'][2], 'org.example:util:2.0.1')
        self.assertEqual(port_catalog.resolve(self.catalog, 'neoforge@26.1.2', dependent, ['missing'])['unresolved'],
                         [dict(modId='missing', providers=[])])
        published = self.maven / 'org/crabmods/basemod-port/2.0.0/basemod-port-2.0.0.jar'
        published.write_bytes(b'tampered')
        with self.assertRaisesRegex(port_catalog.Refusal, 'JAR hash mismatch'):
            port_catalog.resolve(self.catalog, 'neoforge@26.1.2', dependent, ['libmod'])

    def test_resolve_command_line_refuses_ambiguous_providers(self):
        first = self.mod_jar('first', 'shared')
        second = self.mod_jar('second', 'shared', {'second.txt': 'z'})
        self.publish(first, self.receipt('first', first, mod='shared'), coordinate='org.crabmods:first:1.0.0', module='a.b:first')
        self.publish(second, self.receipt('second', second, mod='shared'), coordinate='org.crabmods:second:1.0.0', module='a.b:second')
        dependent = self.write('build/dependent.jar', jar_bytes({
            'META-INF/neoforge.mods.toml': REQUIRE_TOML.format(mod='dependent', dependency='shared')}))
        output = self.root / 'resolution.json'
        completed = subprocess.run([sys.executable, '-B', '-I', str(SCRIPT), 'resolve', '--catalog', str(self.catalog),
                                    '--target-platform', 'neoforge@26.1.2', '--candidate-jar', str(dependent),
                                    '--require', 'shared', '--output', str(output)],
                                   capture_output=True, text=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        self.assertEqual(completed.returncode, 2, completed.stderr)
        self.assertEqual(json.loads(output.read_text(encoding='utf-8'))['unresolved'][0]['providers'],
                         ['org.crabmods:first:1.0.0', 'org.crabmods:second:1.0.0'])


def port_catalog_args(argv):
    import argparse
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest='command')
    p = commands.add_parser('publish')
    for name in ('jar', 'receipt', 'coordinate', 'source-module', 'target-platform', 'pom-dependencies', 'transitive',
                 'maven-root', 'catalog'):
        p.add_argument('--' + name, required=True)
    p.add_argument('--provenance', action='append')
    p.add_argument('--package-prefix', action='append')
    p.add_argument('--supersede', action='store_true')
    return parser.parse_args(argv)


if __name__ == '__main__':
    unittest.main()
