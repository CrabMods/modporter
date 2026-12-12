"""route-archive.init.gradle disables exactly the source-format lint tasks, by type, and records them; nothing else."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_jar_linkage import JDK  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
INIT = ROOT / 'scripts' / 'route-archive.init.gradle'


def gradle9():
    """A local Gradle 9 distribution (MODPORTER_GRADLE9, else the newest in the Gradle user home's wrapper dists)."""
    explicit = os.environ.get('MODPORTER_GRADLE9', '')
    if explicit and Path(explicit).is_file():
        return Path(explicit)
    dists = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'wrapper' / 'dists'
    launcher = 'gradle.bat' if os.name == 'nt' else 'gradle'
    found = sorted(dists.glob(f'gradle-9.*-bin/*/gradle-9.*/bin/{launcher}')) if dists.is_dir() else []
    return found[-1] if found else None


GRADLE = gradle9()
BUILD = '''plugins {
    id 'java'
    id 'checkstyle'
    id 'pmd'
}
// A verification task that is not lint, under a lint-like name: it must run.
def notLint = tasks.register('checkstyleLookalike') {
    def marker = layout.buildDirectory.file('not-lint.txt')
    outputs.file(marker)
    doLast { marker.get().asFile.text = 'ran' }
}
tasks.named('check') { dependsOn(notLint) }
version = '1.2.3'
tasks.named('jar') { task ->
    task.manifest.attributes('Implementation-Version': task.archiveVersion,
                             'Deferred-Value': providers.provider { 'resolved-value' })
}
'''


@unittest.skipUnless(JDK and GRADLE, 'JDK 25 and a local Gradle 9 distribution are required')
class RouteArchiveInitTests(unittest.TestCase):
    def test_failure_probe_matches_real_junit_and_rejects_changed_failure(self):
        sys.path.insert(0, str(ROOT.parents[2] / 'scripts'))
        from verify_inherited_build import compare
        dists = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'wrapper' / 'dists'
        if not os.environ.get('MODPORTER_JAVA21_HOME'):
            self.skipTest('The upstream Gradle 8 fixture requires MODPORTER_JAVA21_HOME')
        junit = next(dists.glob('gradle-8.*-bin/*/gradle-8.*/lib/junit-4*.jar'), None)
        if not junit or not (junit.parent / 'hamcrest-core-1.3.jar').is_file():
            self.skipTest('Needs the local Gradle 8 JUnit 4 and Hamcrest fixtures')
        with tempfile.TemporaryDirectory(prefix='modporter-test-evidence-') as directory:
            project = Path(directory)
            test = project / 'src/test/java/ExampleTest.java'
            test.parent.mkdir(parents=True)
            (project / 'settings.gradle').write_text("rootProject.name = 'evidence'\n", encoding='utf-8')
            (project / 'build.gradle').write_text(
                "plugins { id 'java' }\ndependencies { testImplementation files(" +
                f"'{junit.as_posix()}', '{(junit.parent / 'hamcrest-core-1.3.jar').as_posix()}') }}\n",
                encoding='utf-8')
            logs = []
            for name, message in [('input', 'original'), ('candidate', 'original'), ('changed', 'regression')]:
                test.write_text('public class ExampleTest { @org.junit.Test public void fails() { ' +
                                f'org.junit.Assert.fail("{message}"); }} }}', encoding='utf-8')
                upstream = name == 'input'
                launcher = junit.parent.parent / 'bin' / GRADLE.name if upstream else GRADLE
                args = ['test'] if upstream else [
                    'build', 'modporterRouteArchive', '--init-script', str(INIT),
                    '--project-prop', 'modporterArchiveProject=:',
                    '--project-prop', f'modporterArchiveExport={(project / "archive.json").as_posix()}']
                result = subprocess.run(
                    [str(launcher), *args, '--continue', '--init-script', str(INIT.with_name('strict-failures.init.gradle')),
                     '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                    cwd=project, env=dict(os.environ, JAVA_HOME=os.environ['MODPORTER_JAVA21_HOME']
                                         if upstream else str(JDK), TEMP=directory, TMP=directory),
                    capture_output=True, text=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
                log = result.stdout + result.stderr
                self.assertNotEqual(result.returncode, 0, log[-2500:])
                self.assertIn('MODPORTER_TEST_RESULT ', log, log[-2500:])
                logs.append(project / (name + '.log'))
                logs[-1].write_text(log, encoding='utf-8')
            compare(logs[1], logs[0], [':test'])
            with self.assertRaisesRegex(ValueError, 'changed failure'):
                compare(logs[2], logs[0], [':test'])

    def test_lint_tasks_are_disabled_and_recorded_by_type(self):
        with tempfile.TemporaryDirectory(prefix='modporter-route-archive-') as directory:
            project = Path(directory) / 'lintprobe'
            (project / 'src/main/java/probe').mkdir(parents=True)
            (project / 'settings.gradle').write_text("rootProject.name = 'lintprobe'\n", encoding='utf-8')
            (project / 'build.gradle').write_text(BUILD, encoding='utf-8')
            # Formatted against no rule set: Checkstyle and PMD would need configurations that do not exist.
            (project / 'src/main/java/probe/Probe.java').write_text('package probe; public class Probe {}\n', encoding='utf-8')
            record = Path(directory) / 'route-archive.json'
            environment = dict(os.environ, JAVA_HOME=str(JDK), TEMP=directory, TMP=directory)
            result = subprocess.run(
                [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertEqual(result.returncode, 0, result.stdout[-4000:] + result.stderr[-4000:])
            exported = json.loads(record.read_text(encoding='utf-8'))
            excluded = exported['excludedLintTasks']
            self.assertEqual(excluded, [
                {'path': ':checkstyleMain', 'type': 'org.gradle.api.plugins.quality.Checkstyle'},
                {'path': ':checkstyleTest', 'type': 'org.gradle.api.plugins.quality.Checkstyle'},
                {'path': ':pmdMain', 'type': 'org.gradle.api.plugins.quality.Pmd'},
                {'path': ':pmdTest', 'type': 'org.gradle.api.plugins.quality.Pmd'},
            ])
            for task in excluded:
                self.assertIn(f"> Task {task['path']} SKIPPED", result.stdout)
            # Compile, jar, test and the non-lint verification task keep running.
            self.assertIn('> Task :compileJava', result.stdout)
            self.assertIn('> Task :jar', result.stdout)
            self.assertIn('> Task :test', result.stdout)
            self.assertEqual((project / 'build/not-lint.txt').read_text(encoding='utf-8'), 'ran')
            self.assertEqual(exported['manifest']['Implementation-Version'], '1.2.3')
            self.assertEqual(exported['manifest']['Deferred-Value'], 'resolved-value')
            with zipfile.ZipFile(exported['archive']['path']) as archive:
                manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8')
            observed = dict(line.split(': ', 1) for line in manifest.splitlines() if ': ' in line)
            self.assertEqual(exported['manifest'], observed)

    def test_main_resource_excludes_and_excluded_generated_resources_are_recorded(self):
        with tempfile.TemporaryDirectory(prefix='modporter-route-archive-excludes-') as directory:
            project = Path(directory) / 'excludeprobe'
            (project / 'src/main/java/probe').mkdir(parents=True)
            (project / 'src/generated/resources/.cache').mkdir(parents=True)
            (project / 'src/generated/resources/data/example/.wiki').mkdir(parents=True)
            (project / 'src/generated/resources/data/example/recipe').mkdir(parents=True)
            (project / 'settings.gradle').write_text("rootProject.name = 'excludeprobe'\n", encoding='utf-8')
            build = BUILD + '''
sourceSets.main {
    resources {
        srcDir("src/generated/resources")
        exclude(".cache/")
        exclude("data/example/.wiki")
    }
}
'''
            (project / 'build.gradle').write_text(build, encoding='utf-8')
            (project / 'src/main/java/probe/Probe.java').write_text('package probe; public class Probe {}\n', encoding='utf-8')
            (project / 'src/generated/resources/.cache/hash.txt').write_text('cached\n', encoding='utf-8')
            (project / 'src/generated/resources/data/example/.wiki/info.json').write_text('{"wiki":true}\n', encoding='utf-8')
            (project / 'src/generated/resources/data/example/recipe/a.json').write_text('{"recipe":true}\n', encoding='utf-8')
            record = Path(directory) / 'route-archive.json'
            environment = dict(os.environ, JAVA_HOME=str(JDK), TEMP=directory, TMP=directory)
            result = subprocess.run(
                [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertEqual(result.returncode, 0, result.stdout[-4000:] + result.stderr[-4000:])
            exported = json.loads(record.read_text(encoding='utf-8'))
            self.assertEqual(exported['resourceExcludes'], ['.cache/', 'data/example/.wiki'])
            self.assertEqual(exported['excludedGeneratedResources'], ['data/example/.wiki/info.json'])
            with zipfile.ZipFile(exported['archive']['path']) as archive:
                names = set(archive.namelist())
            self.assertIn('data/example/recipe/a.json', names)
            self.assertNotIn('data/example/.wiki/info.json', names)

    def test_inherited_excluded_tasks_disable_custom_checks_and_refuse_core_or_lint_tasks(self):
        with tempfile.TemporaryDirectory(prefix='modporter-route-archive-inherited-') as directory:
            project = Path(directory) / 'inheritedprobe'
            (project / 'src/main/java/probe').mkdir(parents=True)
            (project / 'settings.gradle').write_text("rootProject.name = 'inheritedprobe'\n", encoding='utf-8')
            build = BUILD + '''
def customCheck = tasks.register('customCheck') {
    doLast { throw new GradleException('inherited 1.21.1 failure') }
}
tasks.named('check') { dependsOn(customCheck) }
'''
            (project / 'build.gradle').write_text(build, encoding='utf-8')
            (project / 'src/main/java/probe/Probe.java').write_text('package probe; public class Probe {}\n', encoding='utf-8')
            record = Path(directory) / 'route-archive.json'
            environment = dict(os.environ, JAVA_HOME=str(JDK), TEMP=directory, TMP=directory)
            ok = subprocess.run(
                [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--project-prop', 'modporterInheritedExcludedTasks=:customCheck',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertEqual(ok.returncode, 0, ok.stdout[-4000:] + ok.stderr[-4000:])
            exported = json.loads(record.read_text(encoding='utf-8'))
            self.assertEqual([t['path'] for t in exported['inheritedExcludedTasks']], [':customCheck'])
            self.assertIn('> Task :customCheck SKIPPED', ok.stdout)
            for forbidden in (':compileTestJava', ':compileJava', ':jar', ':checkstyleMain'):
                bad = subprocess.run(
                    [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                     '--project-prop', 'modporterArchiveProject=:',
                     '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                     '--project-prop', f'modporterInheritedExcludedTasks={forbidden}',
                     '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                    cwd=project, env=environment, capture_output=True, text=True,
                    creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
                self.assertNotEqual(bad.returncode, 0, forbidden)

            test_ok = subprocess.run(
                [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--project-prop', 'modporterInheritedExcludedTasks=:customCheck,:test',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertEqual(test_ok.returncode, 0, test_ok.stdout[-4000:] + test_ok.stderr[-4000:])
            exported_with_test = json.loads(record.read_text(encoding='utf-8'))
            self.assertEqual([t['path'] for t in exported_with_test['inheritedExcludedTasks']], [':customCheck', ':test'])
            self.assertIn('> Task :test SKIPPED', test_ok.stdout)

    def test_multiproject_gradle9_archive_closure_uses_resolved_task_graph(self):
        with tempfile.TemporaryDirectory(prefix='modporter-route-archive-multi-') as directory:
            project = Path(directory) / 'multiproj'
            (project / 'core/src/main/java/corepkg').mkdir(parents=True)
            (project / 'mod/src/main/java/modpkg').mkdir(parents=True)
            (project / 'settings.gradle').write_text("rootProject.name = 'multiproj'\ninclude 'core', 'mod'\n", encoding='utf-8')
            (project / 'core/build.gradle').write_text('''plugins {
    id 'java-library'
}
def corePrep = tasks.register('corePrep') {
    doLast {}
}
tasks.named('compileJava') { dependsOn(corePrep) }
''', encoding='utf-8')
            (project / 'core/src/main/java/corepkg/CoreApi.java').write_text('package corepkg; public class CoreApi {}\n', encoding='utf-8')
            (project / 'mod/build.gradle').write_text('''plugins {
    id 'java'
}
dependencies {
    implementation project(':core')
}
def customModCheck = tasks.register('customModCheck') {
    doLast { throw new GradleException('inherited 1.21.1 failure') }
}
tasks.named('check') { dependsOn(customModCheck) }
''', encoding='utf-8')
            (project / 'mod/src/main/java/modpkg/ModEntry.java').write_text(
                'package modpkg; import corepkg.CoreApi; public class ModEntry extends CoreApi {}\n',
                encoding='utf-8',
            )
            record = Path(directory) / 'route-archive.json'
            environment = dict(os.environ, JAVA_HOME=str(JDK), TEMP=directory, TMP=directory)
            ok = subprocess.run(
                [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:mod',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--project-prop', 'modporterInheritedExcludedTasks=:mod:customModCheck',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertEqual(ok.returncode, 0, ok.stdout[-4000:] + ok.stderr[-4000:])
            exported = json.loads(record.read_text(encoding='utf-8'))
            self.assertEqual([t['path'] for t in exported['inheritedExcludedTasks']], [':mod:customModCheck'])

            probe = subprocess.run(
                [str(GRADLE), 'build', '--continue', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:mod',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--project-prop', 'modporterInheritedExcludedTasks=:mod:customModCheck',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertEqual(probe.returncode, 0, probe.stdout[-4000:] + probe.stderr[-4000:])

            blocked = subprocess.run(
                [str(GRADLE), 'build', 'modporterRouteArchive', '--init-script', str(INIT),
                 '--project-prop', 'modporterArchiveProject=:mod',
                 '--project-prop', f'modporterArchiveExport={record.as_posix()}',
                 '--project-prop', 'modporterInheritedExcludedTasks=:core:corePrep',
                 '--offline', '--no-configuration-cache', '--no-daemon', '--console=plain', '--no-scan'],
                cwd=project, env=environment, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            self.assertNotEqual(blocked.returncode, 0)
            self.assertIn('Inherited excluded task :core:corePrep is part of the archive assembly closure',
                          blocked.stdout + blocked.stderr)


if __name__ == '__main__':
    unittest.main()
