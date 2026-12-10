"""Prove that a candidate's declared data run is not applicable (rule modporter.datagen-not-applicable.v1).

A ModDevGradle MDK keeps its template data run even when the project generates nothing. The route runner records such
a data run as not applicable, instead of failing it for producing no JSON, only when all of the following hold:

  1. static, project: no JVM source file of the 26.1.2 candidate or of the 1.21.1 input (every source set of every
     Gradle project of the build) names GatherDataEvent. Every way to listen to it names the type: an @SubscribeEvent
     parameter, an addListener method reference, typed lambda or class literal, an IEventBus.register'ed object, a
     subclass, a cast of a supertype listener's event, a reflective class name string;
  2. static, 1.21.1 output: the input's data output roots (src/generated plus every literal --output of the mod
     project's build script) hold no generated file (.cache bookkeeping aside), and no .gitignore ignores, and no
     .gitattributes export-ignores, such a root (otherwise its absence from the input would prove nothing);
  3. dynamic, 26.1.2: the candidate's data run log shows DataGenerator finishing ("All providers took") without a
     single provider started, so no listener at all (also none a library registered on the project's behalf) added a
     data provider.

Usage:
  python -B -I datagen_applicability.py --candidate <project root> --input <1.21.1 project root>
                                        [--module <relative dir>] --runtime-log <latest.log> --output <proof.json>
Exit 0 writes a proof (proven=true); exit 2 writes a refusal (proven=false) with every reason.
"""
import argparse
import fnmatch
import hashlib
import json
import os
from pathlib import Path
import re
import sys

RULE = 'modporter.datagen-not-applicable.v1'
SCHEMA = 'modporter.datagen-applicability.v1'
JVM_SOURCES = ('.java', '.kt', '.kts', '.groovy', '.scala', '.clj')
BUILD_SCRIPTS = ('build.gradle', 'build.gradle.kts', 'settings.gradle', 'settings.gradle.kts')
# Gradle project outputs and tool state: pruned only directly beside a build script (a Java package may be named build).
PROJECT_OUTPUT_DIRECTORIES = {'build', '.gradle', 'run', 'runs'}
# Never source: names a Java package cannot have.
TOOL_DIRECTORIES = {'.git', '.gradle', '.modporter', '.idea'}
LISTENER_TOKEN = re.compile(r'\bGatherDataEvent\b')
RETAINED_RULE = 'modporter.datagen-retained-input.v1'
RETAINED_ROOT = 'src/modporter-retained/resources'
GENERATED_ROOT = 'src/generated/resources'
DATA_GENERATOR = r'\[net\.minecraft\.data\.DataGenerator/[^\]]*\]: '
ALL_PROVIDERS = re.compile(DATA_GENERATOR + r'All providers took: (\d+) ms')
PROVIDER_STARTED = re.compile(DATA_GENERATOR + r'(?:Starting (?:uncached )?provider: |.* finished after \d+ ms)')
CACHE_SUMMARY = re.compile(r'\[net\.minecraft\.data\.HashCache/[^\]]*\]: Caching: total files: (\d+), old count: (\d+), '
                           r'new count: (\d+), removed stale: (\d+), written: (\d+)')
OUTPUT_ARGUMENT = re.compile(r'''(["'])--output\1\s*,''')
STRING_LITERAL = re.compile(r'''(["'])((?:(?!\1)[^\\\n])*)\1''')
PLAIN_RELATIVE = re.compile(r'^[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*/?$')


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def source_files(root):
    """Every JVM source file of the build under root, ordinal relative-path order."""
    found = []
    for directory, names, files in os.walk(root):
        here = Path(directory)
        beside_build_script = any((here / script).is_file() for script in BUILD_SCRIPTS)
        names[:] = sorted(n for n in names if n not in TOOL_DIRECTORIES
                          and not (beside_build_script and n in PROJECT_OUTPUT_DIRECTORIES))
        for name in files:
            if name.endswith(JVM_SOURCES):
                found.append(here / name)
    return sorted(found, key=lambda p: p.relative_to(root).as_posix())


def listener_scan(root):
    root = Path(root)
    files = source_files(root)
    references = []
    digest = hashlib.sha256()
    for path in files:
        relative = path.relative_to(root).as_posix()
        data = path.read_bytes()
        digest.update(f'{relative}\t{hashlib.sha256(data).hexdigest()}\n'.encode('utf-8'))
        for number, line in enumerate(data.decode('utf-8', errors='replace').splitlines(), 1):
            if LISTENER_TOKEN.search(line):
                references.append(dict(path=relative, line=number, text=line.strip()[:200]))
    return dict(root=root.as_posix(), scannedFileCount=len(files), scannedDigest=digest.hexdigest(),
                listenerReferences=references)


def expression_after(text, start):
    """The argument expression starting at text[start], up to the next top-level comma or closing bracket."""
    depth, index = 0, start
    while index < len(text):
        char = text[index]
        if char in '([{':
            depth += 1
        elif char in ')]}':
            if depth == 0:
                break
            depth -= 1
        elif char == ',' and depth == 0:
            break
        elif char in '"\'':
            literal = STRING_LITERAL.match(text, index)
            if literal:
                index = literal.end()
                continue
        index += 1
    return text[start:index].strip()


def output_roots(module, reasons):
    """src/generated plus the literal --output roots of the module's build script, relative to the module."""
    roots = ['src/generated']
    scripts = [module / name for name in ('build.gradle', 'build.gradle.kts') if (module / name).is_file()]
    if len(scripts) != 1:
        reasons.append(f'The 1.21.1 mod project needs exactly one build script: {[s.name for s in scripts]}')
        return roots, None
    text = scripts[0].read_text(encoding='utf-8', errors='replace')
    for match in OUTPUT_ARGUMENT.finditer(text):
        expression = expression_after(text, match.end())
        literals = [m.group(2) for m in STRING_LITERAL.finditer(expression)]
        if len(literals) != 1 or '$' in literals[0] or not PLAIN_RELATIVE.match(literals[0]) \
                or '..' in literals[0].split('/'):
            reasons.append(f'The data output argument is not one plain relative path literal: {expression[:120]}')
            continue
        root = literals[0].rstrip('/')
        if root not in roots:
            roots.append(root)
    return roots, scripts[0]


def ignore_patterns(path, attribute=None):
    patterns = []
    if not path.is_file():
        return patterns
    for raw in path.read_text(encoding='utf-8', errors='replace').splitlines():
        line = raw.strip()
        if not line or line.startswith('#'):
            continue
        if attribute is not None:
            parts = line.split()
            if len(parts) < 2 or attribute not in parts[1:]:
                continue
            line = parts[0]
        if line.startswith('!'):
            continue  # a negation only re-includes; skipping it can only refuse more
        patterns.append(line)
    return patterns


GLOB_CHARACTERS = re.compile(r'[*?\[]')
GENERATED_FILE_PROBES = ('a.json', 'generated.json')


def pattern_hides(pattern, relative):
    """Conservative: could this .gitignore / export-ignore pattern (relative to its own file) hide the directory
    `relative`, one of its parents, or a generated JSON file below it?"""
    body = pattern.rstrip('/')
    if not body:
        return False
    parts = relative.split('/')
    if '/' in body:
        body = body.lstrip('/')
        if body.startswith('**/'):
            tail = body[3:]
            return any(fnmatch.fnmatchcase('/'.join(parts[i:j]), tail) for i in range(len(parts))
                       for j in range(i + 1, len(parts) + 1)) or any(fnmatch.fnmatchcase(p, tail) for p in GENERATED_FILE_PROBES)
        prefix = GLOB_CHARACTERS.split(body, 1)[0]
        return (any(fnmatch.fnmatchcase('/'.join(parts[:i]), body) for i in range(1, len(parts) + 1))
                or body.startswith(relative + '/') or (prefix != body and relative.startswith(prefix)))
    return (any(fnmatch.fnmatchcase(component, body) for component in parts)
            or any(fnmatch.fnmatchcase(probe, body) for probe in GENERATED_FILE_PROBES))


def excluded_by(input_root, module, root):
    """The .gitignore / .gitattributes export-ignore lines of the input that could hide an output root's content."""
    hits = []
    top = input_root.resolve()
    target = (module / root).resolve()
    directories = [top] + [d for d in reversed(target.parents) if top in d.parents]
    for directory in directories:
        relative = target.relative_to(directory).as_posix()
        for name, attribute in (('.gitignore', None), ('.gitattributes', 'export-ignore')):
            file = directory / name
            for pattern in ignore_patterns(file, attribute):
                if pattern_hides(pattern, relative):
                    hits.append(dict(file=file.relative_to(top).as_posix(), pattern=pattern))
    return hits


def input_output_check(input_root, module_relative, reasons, retained_paths):
    input_root = Path(input_root).resolve()
    module = (input_root / module_relative).resolve() if module_relative else input_root
    roots, script = output_roots(module, reasons)
    checked = []
    for root in roots:
        directory = module / root
        generated = []
        if directory.is_dir():
            for path in sorted(directory.rglob('*')):
                if path.is_file() and '.cache' not in path.relative_to(directory).parts:
                    generated.append(path.relative_to(module).as_posix())
        hidden = excluded_by(input_root, module, root)
        unaccounted = [path for path in generated if path not in retained_paths]
        if unaccounted:
            reasons.append(f'The 1.21.1 input has generated output under {root}: {unaccounted[:5]}')
        if hidden:
            reasons.append(f'The 1.21.1 input could not carry {root}: {hidden}')
        checked.append(dict(path=root, present=directory.is_dir(), generatedFileCount=len(generated), excludedBy=hidden))
    return dict(module=module_relative or '', buildScript=None if script is None else
                dict(path=script.relative_to(input_root).as_posix(), sha256=sha256(script)), outputRoots=checked)


def runtime_log_check(log, reasons):
    log = Path(log)
    if not log.is_file():
        reasons.append(f'The 26.1.2 data run wrote no runtime log: {log}')
        return dict(path=log.as_posix(), present=False)
    text = log.read_text(encoding='utf-8', errors='replace')
    finished = [m.group(0) for m in ALL_PROVIDERS.finditer(text)]
    started = [line.strip()[:200] for line in text.splitlines() if PROVIDER_STARTED.search(line)]
    caches = [dict(totalFiles=int(m.group(1)), written=int(m.group(5))) for m in CACHE_SUMMARY.finditer(text)]
    if not finished:
        reasons.append('The 26.1.2 data run log does not show DataGenerator finishing ("All providers took")')
    if started:
        reasons.append(f'The 26.1.2 data run started data providers: {started[:5]}')
    if any(cache['written'] != 0 for cache in caches):
        reasons.append(f'The 26.1.2 data run cache recorded written files: {caches}')
    return dict(path=log.as_posix(), present=True, sha256=sha256(log), allProvidersFinished=finished,
                providersStarted=started, cacheSummaries=caches)


def retained_input(candidate, input_module, reasons):
    """Read exactly the pre-existing input JSON files and the candidate's retained resource tree."""
    input_data = input_module / GENERATED_ROOT
    target_data = candidate / RETAINED_ROOT

    def inventory(root, module):
        files = {}
        if root.resolve() != root or not root.is_dir():
            reasons.append(f'Resource directory is missing or redirected: {root}')
            return files
        for file in sorted(root.rglob('*')):
            relative = file.relative_to(root)
            if '.cache' in relative.parts:
                continue
            if file.resolve() != file:
                reasons.append(f'Resource path is redirected: {file}')
                continue
            if file.is_dir():
                continue
            if not file.is_file() or file.suffix != '.json' or relative.parts[0] != 'data':
                reasons.append(f'Retained input contains a non-data JSON path: {file.relative_to(module)}')
                continue
            content = file.read_bytes()
            try:
                json.loads(content)
            except (ValueError, UnicodeError):
                reasons.append(f'Retained input contains invalid JSON: {file.relative_to(module)}')
                continue
            files[relative.as_posix()] = hashlib.sha256(content).hexdigest()
        return files

    source = inventory(input_data, input_module)
    target = inventory(target_data, candidate)
    if not source or source != target:
        reasons.append('Retained files do not exactly match the complete 1.21.1 generated resource tree')
    for name in target:
        if any((candidate / root / name).exists() for root in (GENERATED_ROOT, 'src/main/resources')):
            reasons.append(f'Another candidate resource shadows retained file {name}')
    return dict(root=RETAINED_ROOT, files=target), {f'{GENERATED_ROOT}/{name}' for name in source}


def prove(candidate_root, input_root, module_relative, runtime_log, *, allow_retained=False):
    reasons = []
    candidate_root = Path(candidate_root).resolve()
    input_root = Path(input_root).resolve()
    candidate = listener_scan(candidate_root)
    original = listener_scan(input_root)
    for label, scan in (('26.1.2 candidate', candidate), ('1.21.1 input', original)):
        if scan['listenerReferences']:
            first = scan['listenerReferences'][0]
            reasons.append(f"The {label} names GatherDataEvent ({len(scan['listenerReferences'])} line(s), first "
                           f"{first['path']}:{first['line']})")
        if scan['scannedFileCount'] == 0:
            reasons.append(f'The {label} has no JVM source to scan')
    retained, retained_paths = (None, set())
    if allow_retained:
        retained, retained_paths = retained_input(candidate_root / module_relative, input_root / module_relative, reasons)
    output = input_output_check(input_root, module_relative, reasons, retained_paths)
    dynamic = runtime_log_check(runtime_log, reasons)
    if allow_retained and dynamic.get('cacheSummaries') != [dict(totalFiles=0, written=0)]:
        reasons.append('The retained-input data run must record one empty output cache')
    proof = dict(schema=RETAINED_RULE if allow_retained else SCHEMA, rule=RETAINED_RULE if allow_retained else RULE,
                 proven=not reasons, reasons=reasons, candidate=candidate,
                 input=dict(original, generatedOutput=output), dataRun=dynamic)
    if retained is not None:
        proof['retainedInput'] = retained
    return proof


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--input', type=Path, required=True)
    parser.add_argument('--module', default='')
    parser.add_argument('--runtime-log', type=Path, required=True)
    parser.add_argument('--retained-input', action='store_true')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args(argv)
    if args.module and (not PLAIN_RELATIVE.match(args.module) or '..' in args.module.split('/')):
        parser.error(f'--module is not a plain relative path: {args.module}')
    result = prove(args.candidate, args.input, args.module, args.runtime_log, allow_retained=args.retained_input)
    if args.output.exists():
        raise SystemExit(f'Refusing to overwrite {args.output}')
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    return 0 if result['proven'] else 2


if __name__ == '__main__':
    sys.exit(main())
