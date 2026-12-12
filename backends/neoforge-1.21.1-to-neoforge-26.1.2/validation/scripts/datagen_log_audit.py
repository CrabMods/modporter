"""Strict audit of a candidate's data-run log (rule modporter.datagen-log-audit.v1).

Every WARN, ERROR or FATAL line of the data run's latest.log is a finding, except a WARN line that a pinned known log
condition of the `datagen` lane (config/known-log-conditions.json, schema 3) allows. ERROR and FATAL lines are never
allowed. A datagen condition is always a development-dependency attribution (`devDependency`) and applies to a line only
when all of these hold for the audited run:

  1. the line ends with the condition's exact suffix (or matches its anchored regex), which names the WARN level and the
     dependency's logger;
  2. the run's own log shows FML building the game content classloader with the condition's mod loaded from a JAR whose
     SHA-256 is the condition's pinned JAR (the Gradle dependency JAR; for a jar-in-jar mod, its outer JAR), and that mod
     file declares exactly the pinned version;
  3. every jar-string evidence of the condition is present in that JAR (attribution to the dependency, by string search);
  4. no neoforge.mods.toml of the candidate's mod project declares that mod id as a required dependency.

The acceptance verifiers add the checks that need the built JAR (verify_not_shipped): the candidate JAR provides no such
mod (own or jar-in-jar), shares no class with the dependency JAR (not shipped) and holds none of the evidence strings
(the line is not the candidate's own). Each condition's provenance cites the 26.1.2 log line and, as its `baseline1211`
(the line's independence from the ported code), one of:
  verbatim-log-line  the same line in the same input's 1.21.1 data run;
  jar-code-path      the same code path in the 1.21.1 build of the same dependency;
  control-run        the line verbatim in this run's control data run (rule modporter.datagen-control-run.v1): the same
                     NeoForge build and run type, exactly the candidate run's development-only dependency JARs (same
                     SHA-256) and only an empty generated mod without project code. Such a line is produced by the
                     platform and the pinned development environment. It passes only with a control record given to
                     this audit that re-derives from the candidate run, its plan, the generated project and the
                     control run's own log, and only as often as the control run logged it.

The NeoGradle DEV JarSelector warning for MixinExtras also requires proof that the logged external JAR is the
loaded platform library and byte-identical to NeoForge's embedded copy. The candidate JAR must ship no copy.

Usage:
  python -B -I datagen_log_audit.py --candidate <project root> [--module <relative dir>] --runtime-log <latest.log>
                                    [--control-run <datagen-control.json>] --output <audit.json>
Exit 0 writes a passed audit; exit 2 writes the findings.

  ... --plan-control <project dir> --data-run <run name> --output <plan.json>
Writes the control plan and, when a WARN line needs control evidence, generates the control project (exit 0); exit 3:
no line needs a control run (no project); exit 2: a control run cannot reproduce the candidate run (plan reasons).

  ... --seal-control <plan.json> --control-project <dir> --control-session <receipt> --control-log <latest.log>
      --output <datagen-control.json>
Seals the finished control run (exit 0), or writes the record with the reasons it does not re-derive (exit 2).
"""
import collections
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import sys
import tomllib
import zipfile

RULE = 'modporter.datagen-log-audit.v1'
SCHEMA = 'modporter.datagen-log-audit-result.v1'
POLICY = Path(__file__).resolve().parents[1] / 'config' / 'known-log-conditions.json'
POLICY_SCHEMA_VERSION = 3
LANES = ('client', 'server', 'gametest', 'datagen')
FINDING = re.compile(r'\[[^\]]*/(?:WARN|ERROR|FATAL)\]|^\s*(?:WARN|ERROR|FATAL)\s')
FATAL = re.compile(r'\[[^\]]*/(?:ERROR|FATAL)\]|^\s*(?:ERROR|FATAL)\s')
CLASSLOADER = re.compile(r'\[net\.neoforged\.fml\.loading\.FMLLoader/[^\]]*\]: Building game content classloader:\s*$')
LOADED_MOD = re.compile(r'^ - ([a-z][a-z0-9_.]*) \((.*)\)$')
JAR_SOURCE = re.compile(r'^jar\(([^()>]+?)(?: > ([^()>]+?))?\)$')
MOD_ID = re.compile(r'[a-z][a-z0-9_]{1,63}')
SHA256 = re.compile(r'[0-9a-f]{64}')
COORDINATE = re.compile(r'[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+')
NOT_REQUIRED_TYPES = {'optional', 'incompatible', 'discouraged'}
# Control data run (modporter.datagen-control-run.v1).
CONTROL_RULE = 'modporter.datagen-control-run.v1'
CONTROL_PLAN_SCHEMA = 'modporter.datagen-control-plan.v1'
CONTROL_RECORD_SCHEMA = 'modporter.datagen-control-record.v1'
CONTROL_MOD_ID = 'modporter_datagen_control'
# Directories the control project's own Gradle build writes; everything else in it is a generated file.
CONTROL_OUTPUT_DIRECTORIES = ('.gradle', 'build')
EXTERNAL_MIXIN_REFMAP_RULE = 'modporter.external-dependency-dev-mixin-refmap.v1'
PLATFORM_MIXINEXTRAS_RULE = 'modporter.datagen-platform-mixinextras-duplicate.v1'
PLATFORM_MIXINEXTRAS_LINE = re.compile(
    r'^\[main/WARN\] \[net\.neoforged\.jarjar\.selection\.JarSelector/\]: Attempted to select a dependency jar '
    r'for JarJar which was passed in as source: library:mixinextras\.neoforge\. Using jar\(([^()]+)\)$'
)
MISSING_REFMAP_LINE = re.compile(
    r"^\[main/WARN\] \[mixin/\]: Reference map '([A-Za-z0-9_./-]+)' for ([A-Za-z0-9_./-]+) "
    r"could not be read\. If this is a development environment you can ignore this message$"
)
INHERITED_BIOME_FILTER_RULE = 'modporter.inherited-1211-biome-feature-filter.v1'
MISSING_BIOME_FILTER_LINE = re.compile(
    r'^\[[^\]]+/ERROR\] \[net\.minecraft\.util\.Util/\]: '
    r'Placed feature ([a-z0-9_.-]+:[a-z0-9_./-]+) in biome ([a-z0-9_.-]+:[a-z0-9_./-]+) '
    r'is missing BiomeFilter\.biome\(\)$'
)
TIMESTAMP = re.compile(r'^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?\] ')
FML_START = re.compile(r'\[net\.neoforged\.fml\.loading\.FMLLoader/[^\]]*\]: Starting FancyModLoader version (\S+) '
                       r'\(([A-Z_]+) in ([A-Z_]+)\)$')
NEOFORGE_LOADING = re.compile(r'\[net\.neoforged\.neoforge\.common\.NeoForgeMod/[^\]]*\]: NeoForge mod loading, version '
                              r'(\S+), for MC (\S+)$')
DATA_GATHERER = re.compile(r'\[net\.neoforged\.neoforge\.data\.loading\.DatagenModLoader/[^\]]*\]: Initializing Data '
                           r'Gatherer for mods \[(.*)\]$')
SOURCE_JAR = re.compile(r'jar\(([^()>]+?)(?: > ([^()>]+?))?\)')
SOURCE_FOLDER = re.compile(r'folder\(([^()]+)\)')
MODDEV_PLUGIN = re.compile(r'''\bid\s*\(?\s*['"]net\.neoforged\.moddev['"]\s*\)?\s*version\s*\(?\s*['"]([0-9][0-9A-Za-z.+-]*)['"]''')
DATA_RUN_TYPES = {'CLIENT': 'clientData', 'DEDICATED_SERVER': 'serverData'}
WRAPPER_FILES = ('gradlew', 'gradlew.bat', 'gradle/wrapper/gradle-wrapper.jar', 'gradle/wrapper/gradle-wrapper.properties')
REQUIRED_WRAPPER_FILES = ('gradlew.bat', 'gradle/wrapper/gradle-wrapper.jar', 'gradle/wrapper/gradle-wrapper.properties')


class PolicyError(ValueError):
    pass


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256(path):
    return sha256_bytes(Path(path).read_bytes())


def _require(condition, message):
    if not condition:
        raise PolicyError(message)


def exact_coordinate(value):
    """A literal group:artifact:version (no dynamic version or range)."""
    if not isinstance(value, str) or not COORDINATE.fullmatch(value):
        return False
    version = value.split(':')[-1]
    return not (version.endswith('+') or version.startswith('latest.') or any(c in version for c in '[](),'))


def _evidence_list(value, where):
    _require(isinstance(value, list) and value, f'{where}: jar evidence must be a non-empty list')
    for item in value:
        _require(isinstance(item, dict) and set(item) == {'entry', 'contains'}
                 and isinstance(item['entry'], str) and item['entry'] and not item['entry'].startswith('/')
                 and isinstance(item['contains'], str) and len(item['contains']) >= 8,
                 f'{where}: jar evidence must be exactly {{entry, contains}} with a jar entry and a distinctive string')


def check_dev_dependency(condition):
    """Schema of one datagen condition's development-dependency attribution."""
    where = f"known log condition {condition['id']}"
    dependency = condition.get('devDependency')
    _require(isinstance(dependency, dict), f'{where}: a datagen condition needs a devDependency attribution')
    keys = {'modId', 'coordinate', 'version', 'jarSha256', 'logger', 'jarEvidence', 'targetLog', 'baseline1211'}
    _require(set(dependency) == keys, f'{where}: devDependency fields must be exactly {sorted(keys)}')
    _require(isinstance(dependency['modId'], str) and MOD_ID.fullmatch(dependency['modId']), f'{where}: modId is not a mod id')
    _require(exact_coordinate(dependency['coordinate']), f'{where}: coordinate is not an exact group:artifact:version')
    _require(isinstance(dependency['version'], str) and dependency['version'].strip() and '${' not in dependency['version'],
             f'{where}: version must be the literal pinned mod version')
    _require(isinstance(dependency['jarSha256'], str) and SHA256.fullmatch(dependency['jarSha256']),
             f'{where}: jarSha256 must be 64 lowercase hexadecimal characters')
    logger = dependency['logger']
    _require(isinstance(logger, str) and re.fullmatch(r'[A-Za-z0-9_.|-]+', logger or ''), f'{where}: logger is not a logger name')
    value = condition['value']
    if condition['matchKind'] == 'suffix':
        _require(value.startswith(f'/WARN] [{logger}/'), f'{where}: the suffix must name the WARN level and the logger')
    else:
        _require(value.startswith('^') and value.endswith('$') and f'/WARN\\] \\[{re.escape(logger)}/' in value,
                 f'{where}: the regex must be anchored and name the WARN level and the logger')
    _evidence_list(dependency['jarEvidence'], where)
    target = dependency['targetLog']
    _require(isinstance(target, dict) and set(target) == {'path', 'sha256', 'line'} and SHA256.fullmatch(str(target['sha256']))
             and isinstance(target['line'], int) and target['line'] > 0, f'{where}: targetLog must be {{path, sha256, line}}')
    baseline = dependency['baseline1211']
    _require(isinstance(baseline, dict), f'{where}: baseline1211 is missing')
    if baseline.get('kind') in ('verbatim-log-line', 'control-run'):
        # control-run: provenance of the control data run that first showed the line; every audited run needs its own
        # control record (CONTROL_RULE), in which the line must appear verbatim. A control-run baseline may keep an
        # earlier 1.21.1 code-path baseline as secondary evidence; only the control run decides.
        fields = {'kind', 'log', 'logSha256', 'line', 'text'}
        secondary = baseline['kind'] == 'control-run' and 'secondary' in baseline
        _require(set(baseline) == (fields | {'secondary'} if secondary else fields)
                 and SHA256.fullmatch(str(baseline['logSha256']))
                 and isinstance(baseline['line'], int) and baseline['line'] > 0 and isinstance(baseline['text'], str),
                 f'{where}: a {baseline["kind"]} baseline is {{kind, log, logSha256, line, text}}'
                 + (' (control-run: optionally a secondary jar-code-path baseline)' if baseline['kind'] == 'control-run' else ''))
        _require(matches(baseline['text'], condition),
                 f'{where}: the {"1.21.1" if baseline["kind"] == "verbatim-log-line" else "control run"} line does not '
                 f'match the condition verbatim')
        if secondary:
            _require(isinstance(baseline['secondary'], dict) and baseline['secondary'].get('kind') == 'jar-code-path',
                     f'{where}: the secondary evidence of a control-run baseline is a jar-code-path baseline')
            _check_code_path_baseline(baseline['secondary'], dependency, where)
    elif baseline.get('kind') == 'jar-code-path':
        _check_code_path_baseline(baseline, dependency, where)
    else:
        _require(False, f'{where}: baseline1211.kind must be verbatim-log-line, jar-code-path or control-run')


def _check_code_path_baseline(baseline, dependency, where):
    _require(set(baseline) == {'kind', 'coordinate', 'jarSha256', 'jarEvidence', 'note'}
             and exact_coordinate(baseline['coordinate']) and SHA256.fullmatch(str(baseline['jarSha256']))
             and isinstance(baseline['note'], str) and baseline['note'].strip(),
             f'{where}: a 1.21.1 code-path baseline is {{kind, coordinate, jarSha256, jarEvidence, note}}')
    _require(baseline['coordinate'] != dependency['coordinate'] and baseline['jarSha256'] != dependency['jarSha256'],
             f'{where}: the 1.21.1 baseline must be the 1.21.1 build of the dependency')
    _evidence_list(baseline['jarEvidence'], where)


def load_policy(path=POLICY):
    """The known log conditions, checked against schema 3: lanes client/server/gametest/datagen; a datagen condition is
    scoped to the datagen lane alone and carries a devDependency attribution, which no runtime-lane condition has."""
    document = json.loads(Path(path).read_text(encoding='utf-8-sig'))
    _require(isinstance(document, dict) and document.get('schemaVersion') == POLICY_SCHEMA_VERSION,
             f'Unsupported known-log-conditions schema: {document.get("schemaVersion") if isinstance(document, dict) else None}')
    context = document.get('context') or {}
    _require(context.get('minecraftVersion') == '26.1.2' and context.get('neoForgeVersion') == '26.1.2.126',
             'Known log conditions are not pinned to Minecraft 26.1.2 and NeoForge 26.1.2.126')
    seen = set()
    for condition in document.get('conditions', []):
        identifier = condition.get('id') if isinstance(condition, dict) else None
        _require(isinstance(identifier, str) and identifier.strip() and identifier not in seen,
                 f'Blank or duplicate known log condition id: {identifier!r}')
        seen.add(identifier)
        # missingTextures (client lane, Test-ValidationLogs.ps1) pairs a multi-line ModelManager WARN with its 1.21.1 baseline.
        runtime_only = condition.get('matchKind') == 'missingTextures' and 'datagen' not in (condition.get('lanes') or [])
        _require((condition.get('matchKind') in ('suffix', 'regex') or runtime_only) and isinstance(condition.get('value'), str)
                 and condition['value'].strip() and isinstance(condition.get('provenance'), str)
                 and condition['provenance'].strip(), f'Incomplete known log condition: {identifier}')
        lanes = condition.get('lanes')
        _require(isinstance(lanes, list) and lanes and all(lane in LANES for lane in lanes) and len(set(lanes)) == len(lanes),
                 f'Invalid lanes in known log condition {identifier}: {lanes}')
        if 'datagen' in lanes:
            _require(lanes == ['datagen'], f'Known log condition {identifier}: a datagen condition applies to the datagen lane only')
            check_dev_dependency(condition)
        else:
            _require('devDependency' not in condition, f'Known log condition {identifier}: devDependency is datagen-only')
    return document


def matches(line, condition):
    if condition['matchKind'] == 'suffix':
        return line.endswith(condition['value'])
    return re.search(condition['value'], line) is not None


# --- JAR facts ------------------------------------------------------------------------------------------------

def _open_entry(archive, entry):
    """Bytes of `entry` in archive; `a.jar!b/c` reads inside the nested JAR a.jar."""
    head, _, rest = entry.partition('!')
    data = archive.read(head)
    if not rest:
        return data
    with zipfile.ZipFile(io.BytesIO(data)) as nested:
        return _open_entry(nested, rest)


def jar_contains(jar, evidence):
    try:
        with zipfile.ZipFile(jar) as archive:
            return evidence['contains'].encode('utf-8') in _open_entry(archive, evidence['entry'])
    except (KeyError, zipfile.BadZipFile):
        return False


def _toml(data):
    try:
        return tomllib.loads(data.decode('utf-8'))
    except (UnicodeDecodeError, tomllib.TOMLDecodeError):
        return None


def _project_toml(data):
    """A Gradle template can leave the dependency table's owner key unquoted until expansion."""
    document = _toml(data)
    if document is not None:
        return document
    header = rb'(?m)^([ \t]*\[\[dependencies\.)\$\{mod_id\}(\]\][ \t]*(?:#[^\r\n]*)?\r?)$'
    return _toml(re.sub(header, rb'\1"${mod_id}"\2', data))


def _templated_dependency_ids(document):
    return sorted(str(entry.get('modId')) for entries in (document.get('dependencies') or {}).values()
                  for entry in (entries if isinstance(entries, list) else [])
                  if isinstance(entry, dict) and '${' in str(entry.get('modId')))


def jar_mod_versions(jar, nested=None):
    """{modId: version} of the JAR's own mods.toml, or of its nested JAR `nested`."""
    with zipfile.ZipFile(jar) as archive:
        if nested is not None:
            with zipfile.ZipFile(io.BytesIO(archive.read(f'META-INF/jarjar/{nested}'))) as inner:
                return jar_mod_versions_of(inner)
        return jar_mod_versions_of(archive)


def jar_mod_versions_of(archive):
    if 'META-INF/neoforge.mods.toml' not in archive.namelist():
        return {}
    document = _toml(archive.read('META-INF/neoforge.mods.toml')) or {}
    return {mod.get('modId'): mod.get('version') for mod in document.get('mods', []) if isinstance(mod, dict)}


def required_dependency_declarations(document, mod_id):
    """[[dependencies.<owner>]] entries of a parsed mods.toml that require mod_id (type defaults to required)."""
    found = []
    for owner, entries in (document.get('dependencies') or {}).items():
        for entry in entries if isinstance(entries, list) else []:
            if not isinstance(entry, dict) or entry.get('modId') != mod_id:
                continue
            kind = entry.get('type')
            if entry.get('mandatory') is True or (kind is None and entry.get('mandatory') is not False) \
                    or (kind is not None and str(kind).lower() not in NOT_REQUIRED_TYPES):
                found.append(dict(owner=owner, type=kind, mandatory=entry.get('mandatory')))
    return found


def project_mod_tomls(candidate, module):
    root = (Path(candidate) / module) if module else Path(candidate)
    found = []
    for folder in ('resources', 'templates'):
        found += sorted(root.glob(f'src/*/{folder}/META-INF/neoforge.mods.toml'))
    return root, found


# --- log facts ------------------------------------------------------------------------------------------------

def loaded_mod_files(lines):
    """{modId: (outer JAR, nested JAR or None, log line)} of FML's 'Building game content classloader' listing."""
    loaded = {}
    for index, line in enumerate(lines):
        if not CLASSLOADER.search(line):
            continue
        for offset in range(index + 1, len(lines)):
            entry = LOADED_MOD.match(lines[offset])
            if not entry:
                break
            source = JAR_SOURCE.match(entry.group(2))
            if source:
                loaded[entry.group(1)] = (source.group(1), source.group(2), offset + 1)
    return loaded


def dependency_check(condition, loaded, candidate_tomls, candidate_root):
    dependency = condition['devDependency']
    reasons = []
    record = dict(conditionId=condition['id'], modId=dependency['modId'], coordinate=dependency['coordinate'],
                  version=dependency['version'], pinnedJarSha256=dependency['jarSha256'])
    source = loaded.get(dependency['modId'])
    if source is None:
        reasons.append(f"FML did not load {dependency['modId']} from a JAR in this run")
    else:
        outer, nested, line = source
        record.update(loadedFrom=dict(jar=outer, nestedJar=nested, logLine=line))
        jar = Path(outer)
        if not jar.is_file():
            reasons.append(f'the loaded JAR is missing: {outer}')
        elif sha256(jar) != dependency['jarSha256']:
            reasons.append(f"{dependency['modId']} was loaded from {outer} (sha256 {sha256(jar)}), not the pinned JAR")
        else:
            versions = jar_mod_versions(jar, nested)
            if versions.get(dependency['modId']) != dependency['version']:
                reasons.append(f"the loaded {dependency['modId']} declares version {versions.get(dependency['modId'])!r}, "
                               f"not {dependency['version']!r}")
            missing = [e for e in dependency['jarEvidence'] if not jar_contains(jar, e)]
            if missing:
                reasons.append(f'jar evidence not found in the dependency JAR: {missing}')
            record['jarEvidenceVerified'] = len(dependency['jarEvidence']) - len(missing)
    declarations = []
    for toml in candidate_tomls:
        document = _project_toml(toml.read_bytes())
        relative = toml.relative_to(candidate_root).as_posix()
        if document is None:
            reasons.append(f'candidate {relative} is not parseable TOML; its dependencies cannot be checked')
            continue
        if templated := _templated_dependency_ids(document):
            reasons.append(f'candidate {relative} has dependencies without a literal mod id: {templated}')
        for found in required_dependency_declarations(document, dependency['modId']):
            declarations.append(dict(file=relative, **found))
    if declarations:
        reasons.append(f"the candidate requires {dependency['modId']}: {declarations}")
    if not candidate_tomls:
        reasons.append('the candidate has no neoforge.mods.toml to check')
    record.update(candidateModsTomls=[t.relative_to(candidate_root).as_posix() for t in candidate_tomls],
                  candidateRequires=declarations, passed=not reasons, reasons=reasons)
    return record


# --- control data run (CONTROL_RULE) --------------------------------------------------------------------------

def read_log_lines(path):
    text = Path(path).read_bytes().decode('utf-8')  # strict: an undecodable log refuses
    return [line.rstrip('\r') for line in text.split('\n')]


def verbatim(line):
    """A log line without its timestamp: thread, level, logger, marker and message, as the control run compares them."""
    return TIMESTAMP.sub('', line, count=1)


def classloader_listing(lines):
    """{modId: {source, jars: [(outer, nested)], folders: [path], line}} of FML's 'Building game content classloader'."""
    listing = {}
    for index, line in enumerate(lines):
        if not CLASSLOADER.search(line):
            continue
        for offset in range(index + 1, len(lines)):
            entry = LOADED_MOD.match(lines[offset])
            if not entry:
                break
            source = entry.group(2)
            listing[entry.group(1)] = dict(source=source, line=offset + 1,
                                           jars=[(m.group(1), m.group(2)) for m in SOURCE_JAR.finditer(source)],
                                           folders=[m.group(1) for m in SOURCE_FOLDER.finditer(source)])
    return listing


def run_facts(lines):
    """FML version, distribution and environment, the NeoForge build line and the data gatherer's mods of one run."""
    def single(pattern, what):
        found = [(n, pattern.search(line)) for n, line in enumerate(lines, 1) if pattern.search(line)]
        _require(len(found) == 1, f'the log has {len(found)} {what} lines, not exactly one')
        return found[0]
    number, start = single(FML_START, 'FancyModLoader start')
    neo_number, neo = single(NEOFORGE_LOADING, 'NeoForge mod loading')
    _, gatherer = single(DATA_GATHERER, 'data gatherer')
    return dict(fml=dict(version=start.group(1), dist=start.group(2), environment=start.group(3),
                         text=verbatim(lines[number - 1])),
                neoForge=dict(version=neo.group(1), minecraft=neo.group(2), text=verbatim(lines[neo_number - 1])),
                gathererMods=[m.strip() for m in gatherer.group(1).split(',') if m.strip()],
                listing=classloader_listing(lines))


def required_mod_ids(document):
    """Mod ids a parsed mods.toml requires (any owner; type defaults to required)."""
    ids = set()
    for entries in (document.get('dependencies') or {}).values():
        for entry in entries if isinstance(entries, list) else []:
            if isinstance(entry, dict) and isinstance(entry.get('modId'), str) \
                    and required_dependency_declarations({'dependencies': {'_': [entry]}}, entry['modId']):
                ids.add(entry['modId'])
    return ids


def _platform_jar(listing):
    neoforge = listing.get('neoforge')
    _require(neoforge is not None and len(neoforge['jars']) >= 1 and len({j[0] for j in neoforge['jars']}) == 1
             and neoforge['jars'][0][1] is None, 'FML did not load neoforge from exactly one universal JAR')
    return neoforge['jars'][0][0]


def _is_platform(mod_id, entry, universal):
    return mod_id in ('minecraft', 'neoforge') or entry['source'].startswith('empty(') \
        or (entry['jars'] and all(outer == universal for outer, _ in entry['jars']))


def _moddev_version(candidate, module):
    """The literal ModDevGradle plugin version the candidate build declares (root settings/build, module build)."""
    scripts = [candidate / name for name in ('settings.gradle', 'settings.gradle.kts', 'build.gradle', 'build.gradle.kts')]
    if module:
        scripts += [candidate / module / name for name in ('build.gradle', 'build.gradle.kts')]
    found = {}
    for script in scripts:
        if script.is_file():
            for version in MODDEV_PLUGIN.findall(script.read_text(encoding='utf-8-sig')):
                found.setdefault(version, []).append(script.relative_to(candidate).as_posix())
    _require(len(found) == 1, f'the candidate build declares no single literal ModDevGradle version: {found}')
    version, files = next(iter(found.items()))
    return dict(version=version, declaredIn=sorted(set(files)))


def control_plan(candidate, module, runtime_log, data_run):
    """What the control data run of this candidate run must be. Development-only dependencies are the mods the
    candidate run loaded from a JAR that are neither the candidate's own, nor platform (Minecraft, NeoForge and what it
    nests, virtual JARs), nor required by a candidate mods.toml. The plan's `reasons` say why no control run can
    reproduce the run."""
    candidate = Path(candidate).resolve()
    log = Path(runtime_log).resolve()
    reasons, development, required_loaded = [], [], []
    plan = dict(schema=CONTROL_PLAN_SCHEMA, rule=CONTROL_RULE, candidate=candidate.as_posix(), module=module or '',
                candidateLog=dict(path=log.as_posix(), sha256=sha256(log)), controlModId=CONTROL_MOD_ID,
                dataRun=dict(name=data_run, type=None), fml=None, neoForge=None, moddev=None, candidateMods=[],
                requiredDependencies=required_loaded, devDependencies=development, jars=[], wrapper=[], reasons=reasons)
    if not isinstance(data_run, str) or not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*', data_run):
        reasons.append(f'the data run name is not a Gradle run name: {data_run!r}')
    root, tomls = project_mod_tomls(candidate, module)
    own, required = set(), set()
    for toml in tomls:
        document = _project_toml(toml.read_bytes())
        if document is None:
            reasons.append(f'candidate {toml.relative_to(candidate).as_posix()} is not parseable TOML')
            continue
        # A templated [[mods]] id (expanded by processResources) is recognised by where the run loaded it from.
        own |= {m['modId'] for m in document.get('mods', []) if isinstance(m, dict) and isinstance(m.get('modId'), str)
                and '${' not in m['modId']}
        templated = _templated_dependency_ids(document)
        if templated:
            reasons.append(f'candidate {toml.relative_to(candidate).as_posix()} has dependencies without a literal mod id: '
                           f'{templated}')
        required |= required_mod_ids(document)
    try:
        facts = run_facts(read_log_lines(log))
        plan['fml'] = {k: facts['fml'][k] for k in ('version', 'dist', 'environment')}
        plan['neoForge'] = {k: facts['neoForge'][k] for k in ('version', 'minecraft')}
        plan['dataRun']['type'] = DATA_RUN_TYPES.get(facts['fml']['dist'])
        if plan['dataRun']['type'] is None:
            reasons.append(f"no data run type runs FML as {facts['fml']['dist']}")
        listing = facts['listing']
        # The candidate's own mods: declared literally, or loaded from its own tree (folders, or JARs it built).
        for mod_id, entry in listing.items():
            if mod_id != 'minecraft' and any(Path(p).resolve().is_relative_to(candidate)
                                             for p in entry['folders'] + [outer for outer, _ in entry['jars']]):
                own.add(mod_id)
        universal = _platform_jar(listing)
        jars = {}
        for mod_id in sorted(listing):
            entry = listing[mod_id]
            if mod_id in own or _is_platform(mod_id, entry, universal):
                continue
            if not entry['jars'] or entry['folders'] or len(entry['jars']) != 1:
                reasons.append(f"{mod_id} is not loaded from exactly one JAR ({entry['source']}); a control run cannot "
                               f'reproduce it')
                continue
            outer, nested = entry['jars'][0]
            if not Path(outer).is_file():
                reasons.append(f'the JAR {mod_id} was loaded from is missing: {outer}')
                continue
            record = dict(modId=mod_id, jar=outer, nestedJar=nested, sha256=sha256(outer))
            if mod_id in required:
                required_loaded.append(record)
                continue
            development.append(record)
            jars[outer] = record['sha256']
        plan['jars'] = [dict(path=p, sha256=jars[p]) for p in sorted(jars)]
    except PolicyError as error:
        reasons.append(str(error))
    if not own:
        reasons.append('the candidate declares no mod')
    plan['candidateMods'] = sorted(own)
    try:
        plan['moddev'] = _moddev_version(candidate, module)
    except PolicyError as error:
        reasons.append(str(error))
    for name in WRAPPER_FILES:
        path = candidate / name
        if path.is_file():
            plan['wrapper'].append(dict(path=name, sha256=sha256(path)))
        elif name in REQUIRED_WRAPPER_FILES:
            reasons.append(f'the candidate has no Gradle wrapper file {name}')
    return plan


def _groovy(value):
    return "'" + value.replace('\\', '\\\\').replace("'", "\\'") + "'"


def control_project_files(plan):
    """{relative path: bytes} of the control project: generated build files, an empty mod (only its mods.toml, no
    code) and the candidate's own Gradle wrapper (same Gradle)."""
    _require(not plan['reasons'], f"the control plan has reasons: {plan['reasons']}")
    run, mod = plan['dataRun'], plan['controlModId']
    dependencies = ''.join(f"    implementation files({_groovy(jar['path'])})\n" for jar in plan['jars'])
    build = (
        f"// Generated control data run ({CONTROL_RULE}): an empty mod without project code, the candidate run's NeoForge\n"
        f"// build and run type, and exactly its development-only dependency JARs.\n"
        f"plugins {{\n    id 'java'\n    id 'net.neoforged.moddev' version {_groovy(plan['moddev']['version'])}\n}}\n\n"
        f"java.toolchain.languageVersion = JavaLanguageVersion.of(25)\n\n"
        f"neoForge {{\n    version = {_groovy(plan['neoForge']['version'])}\n    runs {{\n        {run['name']} {{\n"
        f"            {run['type']}()\n"
        f"            programArguments.addAll '--mod', {_groovy(mod)}, '--all', '--output', "
        f"file('build/control-generated').absolutePath\n        }}\n    }}\n"
        f"    mods {{\n        {mod} {{\n            sourceSet(sourceSets.main)\n        }}\n    }}\n}}\n\n"
        f"dependencies {{\n{dependencies}}}\n")
    settings = ("pluginManagement {\n    repositories {\n        gradlePluginPortal()\n"
                "        maven { url = 'https://maven.neoforged.net/releases' }\n    }\n}\n\n"
                "rootProject.name = 'modporter-datagen-control'\n")
    properties = 'org.gradle.jvmargs=-Xmx1G\norg.gradle.daemon=false\norg.gradle.caching=false\norg.gradle.configuration-cache=false\n'
    toml = (f'license = "Apache-2.0"\n\n[[mods]]\nmodId = "{mod}"\nversion = "1.0.0"\ndisplayName = "ModPorter datagen control"\n'
            f'description = "The empty generated mod of a control data run. It has no code."\n')
    files = {'settings.gradle': settings.encode(), 'build.gradle': build.encode(), 'gradle.properties': properties.encode(),
             'src/main/resources/META-INF/neoforge.mods.toml': toml.encode()}
    for wrapper in plan['wrapper']:
        data = (Path(plan['candidate']) / wrapper['path']).read_bytes()
        _require(sha256_bytes(data) == wrapper['sha256'], f"the candidate's Gradle wrapper changed: {wrapper['path']}")
        files[wrapper['path']] = data
    return files


def write_control_project(plan, directory):
    directory = Path(directory)
    if directory.exists():
        raise SystemExit(f'Refusing to overwrite {directory}')
    for name, data in control_project_files(plan).items():
        path = directory / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def _artifact(path):
    path = Path(path).resolve()
    return dict(path=path.as_posix(), sha256=sha256(path))


def _same_artifact(record, what):
    _require(isinstance(record, dict) and Path(record.get('path', '')).is_file() and sha256(record['path']) == record['sha256'],
             f'the control {what} changed or is missing')
    return Path(record['path'])


def _project_tree(directory):
    files = {}
    for path in sorted(directory.rglob('*')):
        relative = path.relative_to(directory)
        if relative.parts[0] in CONTROL_OUTPUT_DIRECTORIES or not path.is_file():
            continue
        files[relative.as_posix()] = sha256(path)
    return files


def _compare_listings(plan, candidate_listing, control_listing, project):
    """The control run loaded the control mod from its project folders, exactly the plan's development-only JARs and the
    candidate run's platform (same JARs; Minecraft from the same patched artifact name); nothing else."""
    own = set(plan['candidateMods'])
    control = control_listing.get(plan['controlModId'])
    _require(control is not None and not control['jars'] and control['folders']
             and all(Path(f).resolve().is_relative_to(project) for f in control['folders']),
             'the control run did not load the empty mod from its own project folders')
    required = {r['modId'] for r in plan['requiredDependencies']}
    for mod_id in sorted(set(candidate_listing) | set(control_listing)):
        left, right = candidate_listing.get(mod_id), control_listing.get(mod_id)
        if mod_id in own or mod_id == plan['controlModId']:
            _require(mod_id == plan['controlModId'] or right is None, f'the control run loaded the candidate mod {mod_id}')
            continue
        if right is None:
            _require(mod_id in required, f'the control run did not load {mod_id}')
            continue
        _require(left is not None and mod_id not in required, f'the control run loaded {mod_id}, which the candidate run '
                                                              f'did not load as a development dependency')
        if mod_id == 'minecraft':
            _require([Path(o).name for o, _ in left['jars']] == [Path(o).name for o, _ in right['jars']] and left['jars']
                     and not right['folders'], 'the control run loaded another Minecraft artifact')
            continue
        _require(not left['folders'] and not right['folders'] and len(left['jars']) == len(right['jars']),
                 f'{mod_id} was loaded from other sources in the control run')
        if not left['jars']:
            _require(left['source'] == right['source'], f'{mod_id} was loaded from other sources in the control run')
        for (outer, nested), (control_outer, control_nested) in zip(left['jars'], right['jars']):
            _require(nested == control_nested and Path(outer).is_file() and Path(control_outer).is_file()
                     and sha256(outer) == sha256(control_outer), f'{mod_id} was loaded from another JAR in the control run')


def control_evidence(record_path, candidate, module, runtime_log, candidate_lines):
    """Re-derives a sealed control record for this candidate run. Returns (summary, {verbatim line: [control line]})."""
    record_path = Path(record_path).resolve()
    summary = dict(record=_artifact(record_path), plan=None, runtimeLog=None, passed=False, reasons=[])
    counts = {}
    try:
        record = json.loads(record_path.read_text(encoding='utf-8'))
        _require(isinstance(record, dict) and record.get('schema') == CONTROL_RECORD_SCHEMA and record.get('rule') == CONTROL_RULE,
                 'not a control data run record')
        plan_path = _same_artifact(record.get('plan'), 'plan')
        session_path = _same_artifact(record.get('session'), 'session receipt')
        log_path = _same_artifact(record.get('runtimeLog'), 'runtime log')
        summary.update(plan=record['plan'], runtimeLog=record['runtimeLog'])
        plan = json.loads(plan_path.read_text(encoding='utf-8'))
        derived = control_plan(candidate, module, runtime_log, (plan.get('dataRun') or {}).get('name'))
        _require(plan == derived, 'the control plan does not re-derive from the candidate run')
        _require(not plan['reasons'], f"the control plan has reasons: {plan['reasons']}")
        session = json.loads(session_path.read_text(encoding='utf-8-sig'))
        _require(session.get('passed') is True and session.get('exitCode') == 0, 'the control data run session did not pass')
        _require(Path(session['runtimeDirectory']).resolve() / 'logs' / 'latest.log' == log_path.resolve(),
                 'the control log is not the latest.log of the control session runtime')
        project = Path(record.get('project', '')).resolve()
        _require(project.is_dir(), 'the control project is missing')
        expected = {name: sha256_bytes(data) for name, data in control_project_files(plan).items()}
        _require(_project_tree(project) == expected, 'the control project is not exactly the generated empty-mod project')
        control_lines = read_log_lines(log_path)
        candidate_facts, control_facts = run_facts(candidate_lines), run_facts(control_lines)
        _require(candidate_facts['fml'] == control_facts['fml'],
                 'the control run started another FancyModLoader version, distribution or environment')
        # The NeoForge build itself: the same universal JAR (sha256) in _compare_listings; the line's thread may differ.
        _require({k: candidate_facts['neoForge'][k] for k in ('version', 'minecraft')}
                 == {k: control_facts['neoForge'][k] for k in ('version', 'minecraft')},
                 'the control run loaded another NeoForge build')
        _require(control_facts['gathererMods'] == [plan['controlModId']], 'the control run gathered data for other mods')
        _compare_listings(plan, candidate_facts['listing'], control_facts['listing'], project)
        for number, line in enumerate(control_lines, 1):
            counts.setdefault(verbatim(line), []).append(number)
        summary['passed'] = True
    except (PolicyError, ValueError, OSError, KeyError, TypeError) as error:
        summary['reasons'].append(str(error))
        counts = {}
    return summary, counts


def seal_control(plan_path, project, session, control_log):
    return dict(schema=CONTROL_RECORD_SCHEMA, rule=CONTROL_RULE, plan=_artifact(plan_path),
                project=Path(project).resolve().as_posix(), session=_artifact(session), runtimeLog=_artifact(control_log))


def _top_class_entries(archive):
    return {name for name in archive.namelist() if name.endswith('.class') and not name.startswith('META-INF/')}


def _is_dev_environment(lines):
    starts = [FML_START.search(line) for line in lines]
    found = [m for m in starts if m is not None]
    return len(found) == 1 and found[0].group(3) == 'DEV'


def _candidate_declares_mixin_config(candidate_root, candidate_tomls, config_name):
    for toml in candidate_tomls:
        document = _project_toml(toml.read_bytes())
        if document is None:
            return f'candidate {toml.relative_to(candidate_root).as_posix()} is not parseable TOML'
        for entry in document.get('mixins', []):
            if isinstance(entry, dict) and entry.get('config') == config_name:
                return f'candidate declares mixin config {config_name} in {toml.relative_to(candidate_root).as_posix()}'
    for folder in ('resources', 'templates'):
        for base in candidate_root.glob(f'src/*/{folder}'):
            target = (base / config_name)
            if target.is_file():
                return f'candidate ships mixin config {target.relative_to(candidate_root).as_posix()}'
    return None


def _read_dep_archive_bytes(outer_jar, nested_jar):
    try:
        outer_bytes = Path(outer_jar).read_bytes()
    except OSError:
        return None, None
    outer_sha = sha256_bytes(outer_bytes)
    if nested_jar is None:
        return outer_bytes, (outer_sha, outer_sha)
    try:
        with zipfile.ZipFile(io.BytesIO(outer_bytes)) as archive:
            nested_bytes = archive.read(f'META-INF/jarjar/{nested_jar}')
        return nested_bytes, (outer_sha, sha256_bytes(nested_bytes))
    except (KeyError, zipfile.BadZipFile):
        return None, None


def _verify_dep_missing_refmap_archive(archive_bytes, dep_mod_id, config_name, refmap_name):
    try:
        with zipfile.ZipFile(io.BytesIO(archive_bytes)) as archive:
            names = set(archive.namelist())
            if 'META-INF/neoforge.mods.toml' not in names or config_name not in names or refmap_name in names:
                return False
            toml_doc = _toml(archive.read('META-INF/neoforge.mods.toml')) or {}
            mod_ids = {m.get('modId') for m in toml_doc.get('mods', []) if isinstance(m, dict)}
            mixin_configs = {m.get('config') for m in toml_doc.get('mixins', []) if isinstance(m, dict)}
            if dep_mod_id not in mod_ids or config_name not in mixin_configs:
                return False
            mixin_doc = json.loads(archive.read(config_name).decode('utf-8-sig'))
            if not isinstance(mixin_doc, dict) or mixin_doc.get('refmap') != refmap_name:
                return False
            return True
    except (ValueError, UnicodeDecodeError, zipfile.BadZipFile):
        return False


def _match_platform_mixinextras(path, lines, context):
    """NeoGradle can pass the same MixinExtras JAR as the one NeoForge embeds."""
    try:
        facts = run_facts(lines)
        if (facts['fml']['environment'] != 'DEV'
                or facts['neoForge']['version'] != context.get('neoForgeVersion')
                or facts['neoForge']['minecraft'] != context.get('minecraftVersion')):
            return None
        loaded = facts['listing'].get('mixinextras.neoforge')
        if not loaded or loaded['folders'] or loaded['jars'] != [(path, None)]:
            return None
        external = Path(path).resolve(strict=True)
        platform = Path(_platform_jar(facts['listing'])).resolve(strict=True)
        if platform == external:
            return None
        with zipfile.ZipFile(platform) as archive:
            metadata = json.loads(archive.read('META-INF/jarjar/metadata.json'))
            matches = [entry for entry in metadata['jars'] if entry['identifier'] == {
                'group': 'io.github.llamalad7', 'artifact': 'mixinextras-neoforge'
            }]
            if len(matches) != 1:
                return None
            nested = matches[0]['path']
            if nested != f'META-INF/jarjar/{external.name}':
                return None
            embedded = archive.read(nested)
        if embedded != external.read_bytes():
            return None
        return dict(kind='platform-mixinextras-duplicate', rule=PLATFORM_MIXINEXTRAS_RULE,
                    platform=str(platform), platformSha256=sha256(platform), embeddedEntry=nested,
                    jar=str(external), jarSha256=sha256_bytes(embedded), classloaderLogLine=loaded['line'])
    except (ValueError, TypeError, KeyError, OSError, zipfile.BadZipFile):
        return None


def _match_external_dev_mixin_refmap(refmap_name, config_name, lines, candidate, candidate_root, candidate_tomls):
    """Attribute a DEV-only missing Mixin refmap WARN to an external loaded dependency JAR."""
    if not _is_dev_environment(lines):
        return None, ['run is not a FancyModLoader DEV environment']
    own_issue = _candidate_declares_mixin_config(candidate_root, candidate_tomls, config_name)
    if own_issue:
        return None, [own_issue]
    own = set()
    for toml in candidate_tomls:
        doc = _project_toml(toml.read_bytes()) or {}
        own |= {m['modId'] for m in doc.get('mods', []) if isinstance(m, dict) and isinstance(m.get('modId'), str) and '${' not in m['modId']}
    listing = classloader_listing(lines)
    for mod_id, entry in listing.items():
        if mod_id != 'minecraft' and any(Path(p).resolve().is_relative_to(candidate)
                                         for p in entry['folders'] + [outer for outer, _ in entry['jars']]):
            own.add(mod_id)
    universal = None
    neoforge = listing.get('neoforge')
    if neoforge and len(neoforge['jars']) >= 1 and len({j[0] for j in neoforge['jars']}) == 1 and neoforge['jars'][0][1] is None:
        universal = neoforge['jars'][0][0]
    matches = []
    for mod_id in sorted(listing):
        entry = listing[mod_id]
        if mod_id in own or (universal is not None and _is_platform(mod_id, entry, universal)):
            continue
        if mod_id in ('minecraft', 'neoforge') or entry['folders'] or len(entry['jars']) != 1:
            continue
        outer, nested = entry['jars'][0]
        if not Path(outer).is_file():
            continue
        archive_bytes, shas = _read_dep_archive_bytes(outer, nested)
        if archive_bytes is None:
            continue
        if _verify_dep_missing_refmap_archive(archive_bytes, mod_id, config_name, refmap_name):
            outer_sha, archive_sha = shas
            matches.append(dict(
                modId=mod_id, jar=str(Path(outer).resolve()), nestedJar=nested,
                jarSha256=outer_sha, archiveSha256=archive_sha,
                logLine=entry['line']
            ))
    if not matches:
        return None, [f"no external dependency JAR declares mixin config {config_name} with missing refmap {refmap_name}"]
    if len(matches) != 1:
        return None, [f"ambiguous external dependency owners for mixin config {config_name}: {[m['modId'] for m in matches]}"]
    matched = matches[0]
    return matched, []


def _find_data_json(root, rel_path):
    for sub in ('src/generated/resources', 'src/main/resources'):
        candidate = root / sub / rel_path
        if candidate.is_file():
            return candidate
    return None


def _parse_resource_id(value):
    if ':' not in value:
        return None
    ns, path = value.split(':', 1)
    if not ns or not path or '..' in path.split('/'):
        return None
    return ns, path


def _biome_feature_count(biome_obj, feature_id):
    if not isinstance(biome_obj, dict):
        return 0
    features = biome_obj.get('features')
    if not isinstance(features, list):
        return 0
    count = 0
    for step in features:
        if isinstance(step, list):
            for entry in step:
                if isinstance(entry, str) and entry == feature_id:
                    count += 1
    return count


def _has_biome_filter(placed_obj):
    if not isinstance(placed_obj, dict):
        return None
    placement = placed_obj.get('placement')
    if not isinstance(placement, list):
        return None
    for entry in placement:
        if isinstance(entry, dict) and entry.get('type') in ('minecraft:biome', 'biome'):
            return True
    return False


def _match_inherited_1211_biome_filter(feature_id, biome_id, input_module_root, candidate_module_root, lines):
    parsed_feature = _parse_resource_id(feature_id)
    parsed_biome = _parse_resource_id(biome_id)
    if parsed_feature is None or parsed_biome is None:
        return None, 0, [f'malformed feature/biome resource id: {feature_id} / {biome_id}']
    f_ns, f_path = parsed_feature
    b_ns, b_path = parsed_biome
    biome_rel = f'data/{b_ns}/worldgen/biome/{b_path}.json'
    feature_rel = f'data/{f_ns}/worldgen/placed_feature/{f_path}.json'

    input_biome_file = _find_data_json(input_module_root, biome_rel)
    if input_biome_file is None:
        return None, 0, [f'1.21.1 input has no biome JSON {biome_rel}']
    try:
        input_biome = json.loads(input_biome_file.read_text(encoding='utf-8'))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        return None, 0, [f'1.21.1 input biome JSON {biome_rel} is invalid: {exc}']
    input_count = _biome_feature_count(input_biome, feature_id)
    if input_count < 1:
        return None, 0, [f'1.21.1 input biome {biome_id} does not reference placed feature {feature_id}']

    minecraft_jar_sha = None
    input_feature_file = _find_data_json(input_module_root, feature_rel)
    if input_feature_file is not None:
        input_feature_source = str(input_feature_file.resolve())
        input_feature_bytes = input_feature_file.read_bytes()
        input_feature_sha = sha256_bytes(input_feature_bytes)
    elif f_ns == 'minecraft':
        mc_jars = [j for j, nested in classloader_listing(lines).get('minecraft', {}).get('jars', [])
                   if nested is None and Path(j).is_file()]
        found_bytes = None
        found_jar = None
        for jar in dict.fromkeys(mc_jars):
            try:
                with zipfile.ZipFile(jar) as archive:
                    if feature_rel in archive.namelist():
                        found_bytes = archive.read(feature_rel)
                        found_jar = jar
                        break
            except (OSError, zipfile.BadZipFile):
                continue
        if found_bytes is None or found_jar is None:
            return None, 0, [f'neither 1.21.1 input nor loaded minecraft JAR provides {feature_rel}']
        input_feature_source = f'{Path(found_jar).resolve()}!{feature_rel}'
        input_feature_bytes = found_bytes
        input_feature_sha = sha256_bytes(found_bytes)
        minecraft_jar_sha = sha256(found_jar)
    else:
        return None, 0, [f'1.21.1 input has no placed_feature JSON {feature_rel}']

    try:
        input_feature = json.loads(input_feature_bytes.decode('utf-8'))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        return None, 0, [f'placed_feature JSON {feature_rel} is invalid: {exc}']
    if _has_biome_filter(input_feature) is not False:
        return None, 0, [f'1.21.1 placed_feature {feature_id} already has BiomeFilter.biome() or invalid placement']

    cand_biome_file = _find_data_json(candidate_module_root, biome_rel)
    if cand_biome_file is None:
        return None, 0, [f'candidate has no biome JSON {biome_rel}']
    try:
        cand_biome = json.loads(cand_biome_file.read_text(encoding='utf-8'))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        return None, 0, [f'candidate biome JSON {biome_rel} is invalid: {exc}']
    if _biome_feature_count(cand_biome, feature_id) < 1:
        return None, 0, [f'candidate biome {biome_id} does not reference placed feature {feature_id}']

    if f_ns != 'minecraft':
        cand_feature_file = _find_data_json(candidate_module_root, feature_rel)
        if cand_feature_file is None:
            return None, 0, [f'candidate has no placed_feature JSON {feature_rel}']
        try:
            cand_feature = json.loads(cand_feature_file.read_text(encoding='utf-8'))
        except (OSError, UnicodeDecodeError, json.JSONDecodeError) as exc:
            return None, 0, [f'candidate placed_feature JSON {feature_rel} is invalid: {exc}']
        if _has_biome_filter(cand_feature) is not False:
            return None, 0, [f'candidate placed_feature {feature_id} has BiomeFilter.biome() or invalid placement']

    evidence = dict(
        kind='inherited-1211-biome-feature-filter',
        rule=INHERITED_BIOME_FILTER_RULE,
        feature=feature_id,
        biome=biome_id,
        inputBiomePath=str(input_biome_file.resolve()),
        inputBiomeSha256=sha256(input_biome_file),
        inputFeatureSource=input_feature_source,
        inputFeatureSha256=input_feature_sha,
        inputOccurrenceBound=input_count,
        note=(f'Inherited 1.21.1 worldgen biome {biome_id} referencing placed feature {feature_id} without '
              f'BiomeFilter.biome() checked by VanillaRegistries#validateThatAllBiomeFeaturesHaveBiomeFilter'),
    )
    if minecraft_jar_sha is not None:
        evidence['minecraftJarSha256'] = minecraft_jar_sha
    return evidence, input_count, []


def audit(candidate, module, runtime_log, policy_path=POLICY, control_run=None, input_root=None):
    policy_path = Path(policy_path).resolve()
    policy = load_policy(policy_path)
    conditions = [c for c in policy['conditions'] if 'datagen' in c['lanes']]
    log = Path(runtime_log).resolve()
    lines = read_log_lines(log)
    loaded = loaded_mod_files(lines)
    candidate_path = Path(candidate).resolve()
    candidate_root, tomls = project_mod_tomls(candidate_path, module)
    input_module_root = ((Path(input_root).resolve() / module).resolve() if module else Path(input_root).resolve()) if input_root is not None else None
    control, control_lines = (None, {}) if control_run is None else control_evidence(control_run, candidate, module, log, lines)
    occurrences = collections.Counter(verbatim(line) for line in lines)
    checks, refmap_checks, biome_filter_checks, findings, allowed = {}, {}, {}, [], []
    for number, line in enumerate(lines, 1):
        if not FINDING.search(line):
            continue
        fatal = FATAL.search(line) is not None
        in_control = dict(inControlRun=verbatim(line) in control_lines) if control is not None and control['passed'] else {}
        if fatal:
            bf_match = MISSING_BIOME_FILTER_LINE.match(verbatim(line))
            if bf_match is not None:
                feature_id, biome_id = bf_match.groups()
                if input_module_root is None:
                    findings.append(dict(line=number, severity='fatal', text=line.strip(),
                                         refusedBecause=['no --input 1.21.1 root provided to prove inherited biome feature filter'], **in_control))
                    continue
                cache_key = (feature_id, biome_id)
                if cache_key not in biome_filter_checks:
                    biome_filter_checks[cache_key] = _match_inherited_1211_biome_filter(
                        feature_id, biome_id, input_module_root, candidate_root, lines
                    )
                ev, input_count, bf_reasons = biome_filter_checks[cache_key]
                v_count = occurrences[verbatim(line)]
                if ev is not None and v_count > input_count:
                    bf_reasons = list(bf_reasons) + [
                        f'log emitted missing BiomeFilter.biome() {v_count} times for {feature_id} in {biome_id}, exceeding 1.21.1 count {input_count}'
                    ]
                if ev is not None and not bf_reasons:
                    allowed.append(dict(
                        line=number,
                        conditionId=f'inherited-1211-biome-feature-filter:{biome_id}:{feature_id}',
                        text=line.strip(),
                        evidence=ev,
                    ))
                    continue
                findings.append(dict(line=number, severity='fatal', text=line.strip(),
                                     refusedBecause=bf_reasons, **in_control))
                continue
        condition = next((c for c in conditions if matches(line, c)), None)
        refused_reasons = None
        if condition is not None and not fatal:
            if condition['id'] not in checks:
                checks[condition['id']] = dependency_check(condition, loaded, tomls, candidate_root)
            check = checks[condition['id']]
            reasons = list(check['reasons'])
            evidence = {}
            if condition['devDependency']['baseline1211']['kind'] == 'control-run':
                seen = control_lines.get(verbatim(line), [])
                if control is None:
                    reasons.append('the line needs a control data run, and this run has none')
                elif not control['passed']:
                    reasons.append(f"the control data run does not re-derive: {control['reasons']}")
                elif not seen:
                    reasons.append(f"the line is not verbatim in the control data run {control['record']['path']}")
                elif occurrences[verbatim(line)] > len(seen):
                    reasons.append(f'the run logged the line {occurrences[verbatim(line)]} times, the control data run '
                                   f'{len(seen)} times')
                else:
                    evidence = dict(evidence=dict(kind='control-run', controlRun=control['record']['path'],
                                                  controlLogLines=seen,
                                                  note=f"verbatim in the control data run {control['record']['path']} "
                                                       f"(line {seen[0]}): platform and pinned development environment"))
            if not reasons:
                allowed.append(dict(line=number, conditionId=condition['id'], text=line.strip(), **evidence))
                continue
            refused_reasons = reasons
        if not fatal:
            message = verbatim(line)
            platform_match = PLATFORM_MIXINEXTRAS_LINE.fullmatch(message)
            if platform_match and occurrences[message] == 1:
                platform_evidence = _match_platform_mixinextras(platform_match[1], lines, policy.get('context', {}))
                if platform_evidence:
                    allowed.append(dict(line=number, conditionId='datagen-platform-mixinextras-duplicate',
                                        text=line.strip(), evidence=platform_evidence))
                    continue
            refmap_match = MISSING_REFMAP_LINE.match(message)
            if refmap_match is not None:
                refmap_name, config_name = refmap_match.groups()
                cache_key = (refmap_name, config_name)
                if cache_key not in refmap_checks:
                    refmap_checks[cache_key] = _match_external_dev_mixin_refmap(
                        refmap_name, config_name, lines, candidate_path, candidate_root, tomls
                    )
                dep_info, dep_reasons = refmap_checks[cache_key]
                v_count = occurrences[verbatim(line)]
                if dep_info is not None and v_count > 1:
                    dep_reasons = list(dep_reasons) + [f'mixin refmap warning logged {v_count} times for one dependency archive']
                if dep_info is not None and not dep_reasons:
                    cond_id = f"external-dep-dev-mixin-refmap:{dep_info['modId']}:{config_name}"
                    allowed.append(dict(
                        line=number,
                        conditionId=cond_id,
                        text=line.strip(),
                        evidence=dict(
                            kind='external-dependency-dev-mixin-refmap',
                            rule=EXTERNAL_MIXIN_REFMAP_RULE,
                            modId=dep_info['modId'],
                            jar=dep_info['jar'],
                            nestedJar=dep_info['nestedJar'],
                            jarSha256=dep_info['jarSha256'],
                            archiveSha256=dep_info['archiveSha256'],
                            classloaderLogLine=dep_info['logLine'],
                            mixinConfig=config_name,
                            refmap=refmap_name,
                            note=(f"DEV-only missing mixin refmap '{refmap_name}' for {config_name} proved against loaded "
                                  f"external dependency mod {dep_info['modId']} ({dep_info['jar']})")
                        )
                    ))
                    continue
                if refused_reasons is None:
                    findings.append(dict(line=number, severity='warning', text=line.strip(),
                                         refusedBecause=dep_reasons, **in_control))
                    continue
        if condition is not None and not fatal and refused_reasons is not None:
            findings.append(dict(line=number, severity='warning', text=line.strip(), conditionId=condition['id'],
                                 refusedBecause=refused_reasons, **in_control))
            continue
        findings.append(dict(line=number, severity='fatal' if fatal else 'warning', text=line.strip(), **in_control))
    return dict(schema=SCHEMA, rule=RULE, lane='datagen',
                policy=dict(path=str(policy_path), sha256=sha256(policy_path), schemaVersion=policy['schemaVersion']),
                runtimeLog=dict(path=str(log), sha256=sha256(log)), module=module or '',
                findingCount=len(findings), allowedConditionCount=len(allowed), findings=findings,
                allowedConditions=allowed, devDependencies=[checks[k] for k in sorted(checks)],
                controlRun=control, passed=not findings)


def _class_entries(data):
    names = set()
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for name in archive.namelist():
            if name.endswith('.jar') and name.startswith('META-INF/jarjar/'):
                names |= _class_entries(archive.read(name))
            elif name.endswith('.class') and not name.startswith('META-INF/'):
                names.add(name)
    return names


def _all_entries(data):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for name in archive.namelist():
            if name.endswith('/'):
                continue
            content = archive.read(name)
            yield name, content
            if name.endswith('.jar'):
                yield from ((f'{name}!{inner}', body) for inner, body in _all_entries(content))


def _verify_archive_excludes_dep(archive_bytes, dep_mod_id, config_name, dep_classes, expected_jarjar_sha, jar_label):
    with zipfile.ZipFile(io.BytesIO(archive_bytes)) as archive:
        top_classes = _top_class_entries(archive)
        shared = sorted(dep_classes & top_classes)
        if shared:
            raise ValueError(f'{jar_label} ships classes of {dep_mod_id}: {shared[:5]}')
        for name in archive.namelist():
            if name.endswith('/'):
                continue
            if name.startswith('META-INF/jarjar/') and name.endswith('.jar'):
                nested_bytes = archive.read(name)
                if expected_jarjar_sha is not None and sha256_bytes(nested_bytes) == expected_jarjar_sha:
                    continue
                _verify_archive_excludes_dep(nested_bytes, dep_mod_id, config_name, dep_classes, None, f'{jar_label}!{name}')
                continue
            if name == config_name:
                raise ValueError(f'{jar_label} contains dependency mixin config {config_name}')
            if name == 'META-INF/neoforge.mods.toml':
                document = _toml(archive.read(name)) or {}
                if any(m.get('modId') == dep_mod_id for m in document.get('mods', []) if isinstance(m, dict)):
                    raise ValueError(f'{jar_label} provides {dep_mod_id} ({name})')
                if any(m.get('config') == config_name for m in document.get('mixins', []) if isinstance(m, dict)):
                    raise ValueError(f'{jar_label} declares mixin config {config_name} ({name})')


def verify_not_shipped(result, jars, policy_path=POLICY):
    """For every development dependency an allowed line relied on: no candidate JAR provides its mod (own or
    jar-in-jar), requires it, ships one of its classes or holds one of its evidence strings."""
    used = {a['conditionId'] for a in result['allowedConditions']}
    conditions = {c['id']: c for c in load_policy(policy_path)['conditions']}
    records = []
    for check in result['devDependencies']:
        if check['conditionId'] not in used:
            continue
        condition = conditions.get(check['conditionId'])
        if condition is None:
            raise ValueError(f"Allowed datagen condition is no longer pinned: {check['conditionId']}")
        dependency = condition['devDependency']
        dependency_jar = Path(check['loadedFrom']['jar'])
        if sha256(dependency_jar) != dependency['jarSha256']:
            raise ValueError(f'Development dependency JAR changed: {dependency_jar}')
        dependency_classes = _class_entries(dependency_jar.read_bytes())
        needles = [e['contains'].encode('utf-8') for e in dependency['jarEvidence']]
        for jar in jars:
            data = Path(jar).read_bytes()
            entries = dict(_all_entries(data))
            shared = sorted(dependency_classes & {n.rsplit('!', 1)[-1] for n in entries if n.endswith('.class')})
            if shared:
                raise ValueError(f"{jar} ships classes of {dependency['modId']}: {shared[:5]}")
            for name, content in entries.items():
                if name.endswith('META-INF/neoforge.mods.toml'):
                    document = _toml(content) or {}
                    if any(m.get('modId') == dependency['modId'] for m in document.get('mods', []) if isinstance(m, dict)):
                        raise ValueError(f"{jar} provides {dependency['modId']} ({name})")
                    if required_dependency_declarations(document, dependency['modId']):
                        raise ValueError(f"{jar} requires {dependency['modId']} ({name})")
                hit = next((n for n in needles if n in content), None)
                if hit is not None:
                    raise ValueError(f"{jar} holds the evidence string {hit.decode()!r} of {check['conditionId']} ({name}); "
                                     f'the line could be the candidate\'s own')
        records.append(dict(conditionId=check['conditionId'], modId=dependency['modId'], dependencyClassCount=len(dependency_classes),
                            candidateJars=[dict(path=str(Path(j).resolve()), sha256=sha256(j)) for j in jars],
                            notProvided=True, notRequired=True, notShipped=True, evidenceStringsAbsent=True))
    seen_ext = set()
    for item in result['allowedConditions']:
        ev = item.get('evidence') if isinstance(item, dict) else None
        if isinstance(ev, dict) and ev.get('kind') == 'platform-mixinextras-duplicate':
            dep = Path(ev['jar'])
            if sha256(dep) != ev['jarSha256'] or sha256(Path(ev['platform'])) != ev['platformSha256']:
                raise ValueError(f"Platform duplicate JAR proof changed: {dep}")
            dep_classes = _class_entries(dep.read_bytes())
            for jar in jars:
                _verify_archive_excludes_dep(Path(jar).read_bytes(), 'mixinextras.neoforge', None,
                                             dep_classes, None, str(jar))
            records.append(dict(conditionId=item['conditionId'], modId='mixinextras.neoforge',
                                dependencyClassCount=len(dep_classes),
                                candidateJars=[dict(path=str(Path(j).resolve()), sha256=sha256(j)) for j in jars],
                                notProvided=True, notShipped=True))
            continue
        if not isinstance(ev, dict) or ev.get('kind') != 'external-dependency-dev-mixin-refmap':
            continue
        if item['conditionId'] in seen_ext:
            continue
        seen_ext.add(item['conditionId'])
        dep_jar = Path(ev['jar'])
        if not dep_jar.is_file() or sha256(dep_jar) != ev['jarSha256']:
            raise ValueError(f"External dependency JAR changed: {dep_jar}")
        dep_bytes, shas = _read_dep_archive_bytes(dep_jar, ev.get('nestedJar'))
        if dep_bytes is None or shas[1] != ev['archiveSha256'] or not _verify_dep_missing_refmap_archive(
                dep_bytes, ev['modId'], ev['mixinConfig'], ev['refmap']):
            raise ValueError(f"External dependency archive proof failed: {dep_jar}")
        with zipfile.ZipFile(io.BytesIO(dep_bytes)) as dep_zip:
            dep_classes = _top_class_entries(dep_zip)
        expected_jarjar_sha = ev['jarSha256'] if ev.get('nestedJar') is None else None
        for jar in jars:
            _verify_archive_excludes_dep(Path(jar).read_bytes(), ev['modId'], ev['mixinConfig'], dep_classes,
                                         expected_jarjar_sha, str(jar))
        records.append(dict(conditionId=item['conditionId'], modId=ev['modId'], dependencyClassCount=len(dep_classes),
                            candidateJars=[dict(path=str(Path(j).resolve()), sha256=sha256(j)) for j in jars],
                            notProvided=True, notShipped=True, mixinConfigExclusive=True))
    return records


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--module', default='')
    parser.add_argument('--input', type=Path, help='1.21.1 input root for dynamic inherited biome filter proofs')
    parser.add_argument('--runtime-log', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--control-run', type=Path, help='audit: the sealed control data run record of this run')
    parser.add_argument('--plan-control', type=Path, metavar='PROJECT_DIR', help='write the control plan and project')
    parser.add_argument('--data-run', help='with --plan-control: the candidate data run name')
    parser.add_argument('--seal-control', type=Path, metavar='PLAN', help='seal the finished control run')
    parser.add_argument('--control-project', type=Path)
    parser.add_argument('--control-session', type=Path)
    parser.add_argument('--control-log', type=Path)
    args = parser.parse_args(argv)
    if args.module and (not re.fullmatch(r'[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*', args.module) or '..' in args.module.split('/')):
        parser.error(f'--module is not a plain relative path: {args.module}')
    if args.plan_control and args.seal_control:
        parser.error('--plan-control and --seal-control are separate steps')
    if args.output.exists():
        raise SystemExit(f'Refusing to overwrite {args.output}')
    if args.plan_control:
        if not args.data_run:
            parser.error('--plan-control needs --data-run')
        plan = control_plan(args.candidate, args.module, args.runtime_log, args.data_run)
        needed = any(f['severity'] == 'warning' for f in audit(args.candidate, args.module, args.runtime_log, input_root=args.input)['findings'])
        args.output.write_text(json.dumps(plan, indent=2) + '\n', encoding='utf-8')
        if not needed:
            return 3
        if plan['reasons']:
            return 2
        write_control_project(plan, args.plan_control)
        return 0
    if args.seal_control:
        if not (args.control_project and args.control_session and args.control_log):
            parser.error('--seal-control needs --control-project, --control-session and --control-log')
        record = seal_control(args.seal_control, args.control_project, args.control_session, args.control_log)
        args.output.write_text(json.dumps(record, indent=2) + '\n', encoding='utf-8')
        summary, _ = control_evidence(args.output, args.candidate, args.module, args.runtime_log,
                                      read_log_lines(args.runtime_log))
        print(json.dumps(summary, indent=2))
        return 0 if summary['passed'] else 2
    result = audit(args.candidate, args.module, args.runtime_log, control_run=args.control_run, input_root=args.input)
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    return 0 if result['passed'] else 2


if __name__ == '__main__':
    sys.exit(main())
