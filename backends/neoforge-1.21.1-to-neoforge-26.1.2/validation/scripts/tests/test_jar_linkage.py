"""JarLinkage resolves every class, field and method a JAR links against an exact classpath, or reports it."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
TOOL = ROOT / 'scripts' / 'JarLinkage.java'


def jdk25():
    candidates = [os.environ.get('MODPORTER_JDK25', ''), r'S:\modporter-2612\toolchains\jdk-25.0.5+8',
                  os.environ.get('JAVA_HOME', '')]
    for home in candidates:
        if home and (Path(home) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')).is_file():
            result = subprocess.run([str(Path(home) / 'bin' / 'java'), '-version'], capture_output=True, text=True)
            if 'version "25' in result.stderr:
                return Path(home)
    return None


JDK = jdk25()
API = {
    'api/Base.java': 'package api; public class Base { public static int FIELD; public void present() {} }',
    'api/Iface.java': 'package api; public interface Iface { default void dflt() {} }',
}
BROKEN_API = {
    'api/Base.java': 'package api; public class Base { public void other() {} }',
    'api/Iface.java': 'package api; public interface Iface { default void dflt() {} }',
}
LIBRARY = {
    'lib/Uses.java': '''package lib;
import java.lang.invoke.MethodHandle;
public class Uses extends api.Base implements api.Iface {
    public api.Base expose() { return this; }
    public int use(MethodHandle handle, int[] values) throws Throwable {
        present();
        dflt();
        int copy = values.clone().length;
        String text = (String) handle.invokeExact("x");
        return api.Base.FIELD + text.length() + copy + dep.Dep.VALUE;
    }
}''',
}
DEP = {'dep/Dep.java': 'package dep; public class Dep { public static int VALUE = 1; }'}


@unittest.skipUnless(JDK, 'JDK 25 is required (MODPORTER_JDK25 or JAVA_HOME)')
class JarLinkageTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='modporter-linkage-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def compile_jar(self, name, sources, classpath=(), extra=None):
        source_dir = self.root / f'{name}-src'
        classes = self.root / f'{name}-classes'
        for relative, text in sources.items():
            path = source_dir / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding='utf-8')
        classes.mkdir()
        command = [str(JDK / 'bin' / 'javac'), '-d', str(classes)]
        if classpath:
            command += ['-cp', os.pathsep.join(str(p) for p in classpath)]
        command += [str(p) for p in source_dir.rglob('*.java')]
        result = subprocess.run(command, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        jar = self.root / f'{name}.jar'
        with zipfile.ZipFile(jar, 'w') as archive:
            for file in classes.rglob('*.class'):
                archive.write(file, file.relative_to(classes).as_posix())
            for entry, data in (extra or {}).items():
                archive.writestr(entry, data)
        return jar

    def link(self, jar, classpath, name):
        listing = self.root / f'{name}.classpath.txt'
        listing.write_text('\n'.join(str(p) for p in classpath) + '\n', encoding='utf-8')
        output = self.root / f'{name}.json'
        result = subprocess.run([str(JDK / 'bin' / 'java'), str(TOOL), '--jar', str(jar), '--classpath-file', str(listing),
                                 '--output', str(output)], capture_output=True, text=True)
        self.assertIn(result.returncode, (0, 2), result.stderr)
        return result.returncode, json.loads(output.read_text(encoding='utf-8'))

    def test_linkage_against_the_exact_classpath(self):
        api = self.compile_jar('api', API)
        dep = self.compile_jar('dep', DEP)
        library = self.compile_jar('library', LIBRARY, [api, dep], {'META-INF/jarjar/dep.jar': dep.read_bytes()})
        code, report = self.link(library, [api], 'good')
        self.assertEqual((code, report['passed'], report['unresolved']), (0, True, []))
        self.assertEqual(report['classesChecked'], 1)
        self.assertGreater(report['methodReferences'], 3)
        self.assertEqual([entry['role'] for entry in report['classpath']], ['jar', 'jar-in-jar', 'classpath'])
        self.assertEqual(report['publicTypes'], 1)

        broken = self.compile_jar('broken', BROKEN_API)
        code, report = self.link(library, [broken], 'broken')
        self.assertEqual((code, report['passed']), (2, False))
        failures = {(entry['kind'], entry['owner'], entry['name']) for entry in report['unresolved']}
        self.assertIn(('method', 'lib/Uses', 'present'), failures)  # resolved against Uses, its superclass lacks it
        self.assertIn(('field', 'api/Base', 'FIELD'), failures)

        code, report = self.link(library, [], 'missing')
        self.assertEqual(code, 2)
        self.assertIn('api/Base', report['missingClasses'])


if __name__ == '__main__':
    unittest.main()
