"""RelocatedClassCheck accepts an archive class only when it is its input class with the declared relocations applied."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_jar_linkage import JDK  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
TOOL = ROOT / 'scripts' / 'RelocatedClassCheck.java'
THING = 'package {package}; public class Thing {{ public static final String ID = "{package}.Thing"; public int size() {{ return 1; }} }}'
USES = '''package app;
import java.util.function.Supplier;
public class Uses {{
    private final {package}.Thing thing = new {package}.Thing();
    public Object use(Object value) {{
        Supplier<{package}.Thing> supplier = {package}.Thing::new;
        String name = "{package}.Thing";
        if (value instanceof {package}.Thing other) {{
            return other.size() + supplier.get().size() + name.length() + {constant};
        }}
        return {package}.Thing.class;
    }}
}}'''


@unittest.skipUnless(JDK, 'JDK 25 is required (MODPORTER_JDK25 or JAVA_HOME)')
class RelocatedClassCheckTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='modporter-relocated-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def jar(self, name, package, constant=1):
        """app/Uses.class compiled against <package>.Thing, in a JAR."""
        source = self.root / f'{name}-src'
        classes = self.root / f'{name}-classes'
        files = {f'{package.replace(".", "/")}/Thing.java': THING.format(package=package),
                 'app/Uses.java': USES.format(package=package, constant=constant)}
        for relative, text in files.items():
            path = source / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding='utf-8')
        subprocess.run([str(JDK / 'bin' / 'javac'), '-d', str(classes)] + [str(source / f) for f in files],
                       check=True, capture_output=True)
        jar = self.root / f'{name}.jar'
        with zipfile.ZipFile(jar, 'w') as archive:
            archive.write(classes / 'app' / 'Uses.class', 'app/Uses.class')
        return jar

    def check(self, archive, source, relocations=(('org.example.lib', 'shaded.lib'),)):
        work = self.root / 'work.tsv'
        output = self.root / 'report.json'
        lines = [f'R\t{pattern}\t{shaded}' for pattern, shaded in relocations]
        lines.append(f'C\t{archive}\tapp/Uses.class\t{source}\tapp/Uses.class')
        work.write_text('\n'.join(lines) + '\n', encoding='utf-8')
        if output.exists():
            output.unlink()
        result = subprocess.run([str(JDK / 'bin' / 'java'), str(TOOL), '--work', str(work), '--output', str(output)],
                                capture_output=True, text=True)
        return result.returncode, json.loads(output.read_text(encoding='utf-8')) if output.exists() else result.stderr

    def test_relocated_class_is_equivalent(self):
        exit_code, report = self.check(self.jar('archive', 'shaded.lib'), self.jar('input', 'org.example.lib'))
        self.assertEqual(exit_code, 0, report)
        self.assertEqual((report['checked'], report['failed'], report['passed']), (1, 0, True))
        # Its own input, unrelocated, is equivalent too.
        input_jar = self.root / 'input.jar'
        self.assertEqual(self.check(input_jar, input_jar)[0], 0)

    def test_other_differences_are_refused(self):
        source = self.jar('input', 'org.example.lib')
        for name, package, constant in (('changed', 'shaded.lib', 2), ('elsewhere', 'other.lib', 1)):
            exit_code, report = self.check(self.jar(name, package, constant), source)
            self.assertEqual(exit_code, 2, name)
            self.assertFalse(report['entries'][0]['equivalent'], name)
            self.assertIn('line', report['entries'][0]['difference'], name)
        # An undeclared relocation is a difference.
        exit_code, _ = self.check(self.jar('archive', 'shaded.lib'), source, relocations=())
        self.assertEqual(exit_code, 2)

    def test_input_naming_the_shaded_prefix_is_refused(self):
        shaded = self.jar('archive', 'shaded.lib')
        exit_code, report = self.check(shaded, shaded)
        self.assertEqual(exit_code, 2)
        self.assertIn('already names the shaded prefix', report['entries'][0]['difference'])


if __name__ == '__main__':
    unittest.main()
