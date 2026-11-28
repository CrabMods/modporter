"""Seal the artifact-specific gate of one non-mod library candidate for NeoForge 26.1.2.

A library has no mod of its own. Its gate binds three kinds of evidence to the exact library JAR:
  1. linkage: every class, field and method the library's bytecode links resolves in exactly the 26.1.2 runtime
     classpath it ships with (JarLinkage.java: its runtime classpath, its own jar-in-jar JARs and the JDK);
  2. its own test mod (src/test with META-INF/neoforge.mods.toml) through the route runner: the data run, then the
     server, GameTest and client lanes with the exact library JAR pinned on the runtime classpath;
  3. identity: the library JAR declares no mod, shares no class with the test mod, and the generated resources of the
     data run are the ones packaged into the test mod.

What it proves and what it does not is recorded in the receipt (`proves`, `doesNotProve`).
"""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile

import verify_neo2612_acceptance as audit

SCHEMA = 'modporter.neo2612-library-gate.v1'
PROVES = [
    'every class, field and method the library bytecode links resolves by name and descriptor in its exact 26.1.2 '
    'runtime classpath, so static linkage cannot fail with NoClassDefFoundError, NoSuchFieldError or NoSuchMethodError, '
    'and every type in its public API signatures exists there',
    'the library and its own test mod load in NeoForge 26.1.2 (dedicated server, GameTest server, client) with the '
    'exact library JAR on the classpath, and every library path the test mod drives at startup (registration, data '
    'generation, creative tabs, its native GameTests) completes without an unclassified WARN/ERROR line',
    "the test mod's registered item set equals its pinned expected-content manifest",
]
EQUIVALENCE_PROVES = ('every recipe and loot table JSON file the test mod\'s 26.1.2 data run generates equals the file the '
                      '1.21.1 data run of the same input generated, under the listed platform format rules only '
                      '(modporter.datagen-equivalence.v1), which judges the replicated 1.21.1 datagen helpers it uses')
DOES_NOT_PROVE = [
    'library APIs the test mod does not call, and the specific way a dependent (for example Create) calls them',
    'reflection, string-based lookups, access checks and static/instance agreement (not linkage)',
    'behaviour beyond startup, registration, data generation, creative rendering and the test mod\'s own GameTests',
    'binary compatibility with the 1.21.1 API: dependents are re-ported and validated with their own exact artifacts',
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def class_entries(jar):
    with zipfile.ZipFile(jar) as archive:
        return {n for n in archive.namelist() if n.endswith('.class') and not n.startswith('META-INF/')}


def declared_mods(jar):
    return audit.declared_mod_ids(jar)


def verify_library_identity(library, test_mod):
    require(not declared_mods(library), 'A library candidate declares a mod; validate it as a mod target instead')
    mods = declared_mods(test_mod)
    require(len(mods) == 1, f'The test mod must declare exactly one mod: {mods}')
    shared = class_entries(library) & class_entries(test_mod)
    require(not shared, f'Library and test mod share classes: {sorted(shared)[:5]}')
    require(class_entries(library), 'The library JAR holds no classes')
    return mods[0]


def verify_linkage(report_path, library_sha):
    report = audit.read(report_path)
    require(report.get('schema') == 'modporter.jar-linkage.v1', 'Not a linkage report')
    require(report['jar']['sha256'] == library_sha, 'Linkage report is for another JAR')
    require(report['passed'] is True and report['unresolved'] == [] and report['missingClasses'] == []
            and report['classesChecked'] > 0, 'Library linkage did not pass')
    for entry in report['classpath']:
        if 'sha256' in entry:
            require(audit.sha(entry['path']) == entry['sha256'], f"Linkage classpath entry changed: {entry['path']}")
    return dict(report=audit.artifact(report_path), classesChecked=report['classesChecked'],
                classReferences=report['classReferences'], fieldReferences=report['fieldReferences'],
                methodReferences=report['methodReferences'], interfaceMethodReferences=report['interfaceMethodReferences'],
                publicTypes=report['publicTypes'], publicMembers=report['publicMembers'],
                classpathEntries=len(report['classpath']), notChecked=report['notChecked'])


def verify_datagen(evidence_path, project, test_mod, input_root=None, library=None):
    datagen = audit.read(evidence_path)
    require(Path(datagen['candidate']).resolve() == project, 'Datagen identity drift')
    # The data run's log audit, re-derived; allowed development-dependency lines bind both built JARs.
    jars = [test_mod] + ([library] if library is not None else [])
    if datagen.get('applicable', True) is False:
        require(datagen['passed'] is True and datagen['generatedJsonCount'] == 0, 'No-datagen claim drifted')
        if datagen.get('dataRuns'):
            # A declared data run proven inapplicable (modporter.datagen-not-applicable.v1), re-derived here.
            require(input_root is not None, 'A not-applicable data run needs the 1.21.1 input to re-derive its proof')
            proof = audit.verify_datagen_not_applicable(datagen, project, input_root, '')
            log_audit = audit.verify_datagen_log_audit(datagen, project, '', jars)
            return dict(applicable=False, evidence=audit.artifact(evidence_path), notApplicable=proof, logAudit=log_audit)
        return dict(applicable=False, evidence=audit.artifact(evidence_path))
    require(datagen['passed'] is True and datagen['runtimeWarnErrorFatalCount'] == 0, 'Datagen failed')
    require(audit.sha(datagen['runtimeLog']) == datagen['runtimeLogSha256'], 'Datagen identity drift')
    with zipfile.ZipFile(test_mod) as archive:
        for name, expected in datagen['files'].items():
            require(audit.sha(project / 'src/generated/resources' / name) == expected
                    and hashlib.sha256(archive.read(name)).hexdigest() == expected,
                    f'Generated resource not bound to the exact test mod JAR: {name}')
    log_audit = audit.verify_datagen_log_audit(datagen, project, '', jars)
    return dict(applicable=True, evidence=audit.artifact(evidence_path), generatedJsonCount=datagen['generatedJsonCount'],
                logAudit=log_audit)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ('candidate', 'input', 'producer', 'build-log', 'datagen-evidence', 'server', 'gametest', 'client',
                 'receipt', 'library-gate', 'linkage'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--datagen-equivalence', type=Path)
    args = parser.parse_args(argv)
    require(not args.receipt.exists(), 'Refusing to overwrite a sealed library gate')
    project = args.candidate.resolve(strict=True)
    provenance = audit.read(project / 'MODPORTER-PROVENANCE.json')
    require(audit.sha(args.producer) == provenance['generator']['jarSha256'], 'Candidate producer drifted')
    require('BUILD SUCCESSFUL' in args.build_log.read_text(encoding='utf-8-sig'), 'Library gate build did not pass')
    export = audit.read(args.library_gate)
    require(export.get('schema') == 'modporter.library-gate-build.v1' and Path(export['project']).resolve() == project,
            'Library gate build export is for another project')
    library, test_mod = Path(export['libraryJar']), Path(export['testModJar'])
    library_sha, test_sha = audit.sha(library), audit.sha(test_mod)
    test_mod_id = verify_library_identity(library, test_mod)
    linkage = verify_linkage(args.linkage, library_sha)
    datagen = verify_datagen(args.datagen_evidence, project, test_mod, args.input.resolve(strict=True), library)
    # Replicated 1.21.1 datagen helpers are judged by what the test mod's data run generates with them.
    replicas = audit.datagen_replicas(project)
    equivalence = None
    if args.datagen_equivalence is not None:
        require(datagen['applicable'] is True, 'Datagen equivalence without an applicable data run')
        equivalence = audit.verify_datagen_equivalence(args.datagen_equivalence, project, args.input.resolve(strict=True),
                                                       audit.read(args.datagen_evidence))
    else:
        require(not replicas or datagen['applicable'] is False,
                f'Replicated 1.21.1 datagen helpers need the comparison with the 1.21.1 data run: {replicas}')
    lanes = {}
    for lane in audit.SCENARIOS:
        result = audit.verify_lane(getattr(args, lane), lane, test_sha, test_mod_id)
        pins = [p for p in result['pinnedRuntimeDependencies'] if p['sha256'] == library_sha]
        require(len(pins) == 1 and Path(pins[0]['jar']).resolve() == library.resolve(),
                f'The {lane} lane did not run with the exact library JAR pinned')
        lanes[lane] = result
    require(len({v['sourceSha256'] for v in lanes.values()}) == 1, 'Native harness differs between lanes')
    receipt = dict(
        schema=SCHEMA, passed=True, target='neoforge@26.1.2',
        library=audit.artifact(library),
        testMod=dict(modId=test_mod_id, jar=audit.artifact(test_mod)),
        dependencies=[dict(coordinate=d['coordinate'], scope=d['scope']) for d in export['dependencies']],
        buildExport=audit.artifact(args.library_gate), linkage=linkage, datagen=datagen, lanes=lanes,
        datagenEquivalence=equivalence, datagenReplicas=replicas,
        producer=audit.artifact(args.producer), buildLog=audit.artifact(args.build_log),
        proves=PROVES + ([EQUIVALENCE_PROVES] if equivalence is not None else []), doesNotProve=DOES_NOT_PROVE,
        verifier=audit.artifact(__file__),
        verifierDependencies=[audit.artifact(Path(audit.__file__))] + (
            [datagen['notApplicable'].pop('dependency')] if 'notApplicable' in datagen else []) + (
            [datagen['logAudit'].pop('dependency')] if 'logAudit' in datagen else []) + (
            [equivalence.pop('dependency')] if equivalence is not None else []),
    )
    args.receipt.write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(receipt, indent=2))


if __name__ == '__main__':
    main()
