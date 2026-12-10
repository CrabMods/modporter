"""Local catalog of generated dependency candidates (docs/PORT_CANDIDATES.md): publish and resolve.

publish  Writes one validated candidate JAR into a local Maven repository (JAR, POM with its actual dependencies,
         checksums, the copied validation receipt) and adds its entry to the catalog. It refuses a receipt that is not
         a passed artifact-specific gate for exactly this JAR, a second entry for the same module/platform, and any
         existing file or entry whose bytes or hash differ. Attribution comes from the input's provenance files.
resolve  For a dependent's built JAR and its required runtime mod ids: the mods the JAR provides itself (its own
         [[mods]] and its jar-in-jar mods) need nothing; every other required mod must come from exactly one verified
         catalog candidate (plus, for `transitive` candidates, its POM dependencies). The result is the exact
         runtimeDependencies list of the validation target config: file:<jar>#sha256=<hex> and group:artifact:version.
jar-mods Lists the mod ids a JAR provides (its own and its jar-in-jar mods).

The catalog keeps exactly the fields of the ModPorter CLI loader (PortCandidateCatalog.kt, strict JSON), and the
loader's own checks are mirrored here, so a catalog this script writes is loadable by `--port-catalog`.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import tomllib
import zipfile
from xml.sax.saxutils import escape

SCHEMA_VERSION = 1
ENTRY_KEYS = ('sourceModule', 'targetPlatform', 'coordinate', 'repository', 'sha256', 'upstreamUrl', 'sourceRevision',
              'license', 'packagePrefixes', 'validationReceipt', 'validationReceiptSha256', 'producer', 'transitive')
MODULE = re.compile(r'[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+')
COORDINATE = re.compile(r'[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+')
SHA256 = re.compile(r'[0-9a-fA-F]{64}')
REVISION = re.compile(r'[0-9a-fA-F]{40,64}')
PACKAGE_PREFIX = re.compile(r'[A-Za-z_$][A-Za-z0-9_$.]*\.')
PLATFORM = re.compile(r'[a-z][a-z0-9_-]*@[0-9][0-9A-Za-z.+-]*')
PUBLISHER_GROUP = 'org.crabmods'
PUBLISHER = dict(name='CrabMods', url='https://github.com/CrabMods')
SCOPES = ('compile', 'runtime')
# Artifact-specific gate receipts: schema -> (what passed, how the receipt names the exact JAR).
GATE_RECEIPTS = {
    'modporter.neo2612-candidate-strict-checkpoint.v1': ('mod: route runner build, datagen, server, GameTest and client lanes',
                                                         ('candidate', 'sha256')),
    'modporter.neo2612-library-gate.v1': ('library: 26.1.2 linkage and API surface, its test mod through datagen, server, '
                                          'GameTest and client lanes', ('library', 'sha256')),
}
GATE_TARGETS = {'modporter.neo2612-candidate-strict-checkpoint.v1': 'neoforge@26.1.2',
                'modporter.neo2612-library-gate.v1': 'neoforge@26.1.2'}


class Refusal(Exception):
    pass


def sha256(path):
    digest = hashlib.sha256()
    with open(path, 'rb') as handle:
        for block in iter(lambda: handle.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def sha1(path):
    digest = hashlib.sha1()
    with open(path, 'rb') as handle:
        for block in iter(lambda: handle.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def maven_path(repository, coordinate, extension, suffix=''):
    group, artifact, version = coordinate.split(':')
    if any(part in ('.', '..') for part in (group, artifact, version)):
        raise Refusal(f'unsafe coordinate {coordinate}')
    path = (Path(repository) / group.replace('.', '/') / artifact / version / f'{artifact}-{version}{suffix}.{extension}')
    resolved = path.resolve()
    if not str(resolved).startswith(str(Path(repository).resolve())):
        raise Refusal(f'coordinate {coordinate} escapes the repository')
    return resolved


# --- JAR facts ---------------------------------------------------------------------------------------------------

def _toml(data, where):
    try:
        return tomllib.loads(data.decode('utf-8'))
    except (UnicodeDecodeError, tomllib.TOMLDecodeError) as error:
        raise Refusal(f'{where}: unreadable neoforge.mods.toml ({error})') from error


def jar_mods(jar, nested=True, _where=None):
    """Mod ids a JAR provides: its own [[mods]] and, with nested, those of its META-INF/jarjar JARs (recursively)."""
    where = _where or str(jar)
    provided = []
    with zipfile.ZipFile(jar) as archive:
        names = set(archive.namelist())
        if 'META-INF/neoforge.mods.toml' in names:
            document = _toml(archive.read('META-INF/neoforge.mods.toml'), where)
            for mod in document.get('mods', []):
                mod_id = mod.get('modId')
                if not isinstance(mod_id, str) or not re.fullmatch(r'[a-z][a-z0-9_]{1,63}', mod_id):
                    raise Refusal(f'{where}: mod id {mod_id!r} is not literal')
                provided.append(dict(modId=mod_id, origin=where))
        if nested and 'META-INF/jarjar/metadata.json' in names:
            metadata = json.loads(archive.read('META-INF/jarjar/metadata.json'))
            for entry in metadata.get('jars', []):
                inner = entry.get('path')
                if inner not in names:
                    raise Refusal(f'{where}: jar-in-jar {inner} is declared but missing')
                provided += jar_mods(io.BytesIO(archive.read(inner)), True, f'{where}!/{inner}')
    return provided


def jar_license(jar):
    with zipfile.ZipFile(jar) as archive:
        if 'META-INF/neoforge.mods.toml' not in archive.namelist():
            return None
        value = _toml(archive.read('META-INF/neoforge.mods.toml'), str(jar)).get('license')
    if value is None:
        return None
    if not isinstance(value, str) or not value.strip() or '${' in value:
        raise Refusal(f'{jar}: mods.toml license {value!r} is not a literal license')
    return value.strip()


# --- receipts and provenance ---------------------------------------------------------------------------------

def gate_binding(receipt_path):
    """(schema, gate description, bound JAR sha256, target) of a passed artifact-specific gate receipt."""
    try:
        receipt = json.loads(Path(receipt_path).read_text(encoding='utf-8-sig'))
    except (OSError, json.JSONDecodeError) as error:
        raise Refusal(f'validation receipt is unreadable: {receipt_path} ({error})') from error
    schema = receipt.get('schema') if isinstance(receipt, dict) else None
    if schema not in GATE_RECEIPTS:
        raise Refusal(f'validation receipt {receipt_path} is not an artifact-specific gate receipt (schema {schema!r})')
    description, (holder, key) = GATE_RECEIPTS[schema]
    if receipt.get('passed') is not True:
        raise Refusal(f'validation receipt {receipt_path} did not pass')
    if receipt.get('target') != GATE_TARGETS[schema]:
        raise Refusal(f'validation receipt {receipt_path} is for {receipt.get("target")!r}, not {GATE_TARGETS[schema]}')
    bound = (receipt.get(holder) or {}).get(key)
    if not isinstance(bound, str) or not SHA256.fullmatch(bound):
        raise Refusal(f'validation receipt {receipt_path} names no JAR hash at {holder}.{key}')
    return schema, description, bound.lower(), receipt.get('target'), receipt


def _lookup(document, paths):
    for path in paths:
        value = document
        for key in path:
            value = value.get(key) if isinstance(value, dict) else None
        if isinstance(value, str) and value.strip():
            return value.strip()
    return None


def read_provenance(paths):
    """upstreamUrl, sourceRevision and (optional) license from provenance files; conflicting values are refused."""
    found = {}

    def put(key, value, origin):
        if value is None:
            return
        if key in found and found[key][0] != value:
            raise Refusal(f'provenance conflict for {key}: {found[key][0]} ({found[key][1]}) != {value} ({origin})')
        found[key] = (value, origin)

    for path in paths:
        text = Path(path).read_text(encoding='utf-8-sig')
        if str(path).endswith('.json'):
            document = json.loads(text)
            put('upstreamUrl', _lookup(document, [('upstreamUrl',), ('repository',), ('pin', 'repository'),
                                                  ('source', 'repository')]), path)
            put('sourceRevision', _lookup(document, [('sourceRevision',), ('commit',), ('pin', 'commit'),
                                                     ('source', 'commit')]), path)
            put('license', _lookup(document, [('license',), ('pin', 'license')]), path)
        else:
            source = re.search(r'(?m)^\s*Source:\s*(https://\S+?)\s+branch\s+\S+\s+commit\s+([0-9A-Za-z]+)', text)
            if source:
                put('upstreamUrl', source.group(1), path)
                put('sourceRevision', source.group(2), path)
            license_line = re.search(r'(?m)^\s*License:\s*(\S.*?)\s*$', text)
            put('license', license_line.group(1) if license_line else None, path)
    if 'upstreamUrl' not in found or 'sourceRevision' not in found:
        raise Refusal('provenance names no upstream repository and commit ' + ', '.join(map(str, paths)))
    url = found['upstreamUrl'][0]
    url = url[:-4] if url.endswith('.git') else url
    if not url.startswith('https://'):
        raise Refusal(f'upstream URL is not https: {url}')
    revision = found['sourceRevision'][0]
    if not REVISION.fullmatch(revision):
        raise Refusal(f'provenance commit {revision} is abbreviated or not hexadecimal; record the full commit '
                      f'({found["sourceRevision"][1]})')
    return dict(upstreamUrl=url, sourceRevision=revision.lower(),
                license=found['license'][0] if 'license' in found else None,
                provenance=[dict(path=str(Path(p).resolve()), sha256=sha256(p)) for p in paths])


# --- catalog (mirrors PortCandidateCatalog.kt) ----------------------------------------------------------------

def check_entry(entry, base):
    if not isinstance(entry, dict) or set(entry) - set(ENTRY_KEYS) or set(ENTRY_KEYS[:12]) - set(entry):
        raise Refusal(f'catalog entry fields must be exactly {", ".join(ENTRY_KEYS)}: {entry}')
    if not PLATFORM.fullmatch(entry['targetPlatform']):
        raise Refusal(f'target platform is not loader@version: {entry["targetPlatform"]}')
    if not MODULE.fullmatch(entry['sourceModule']):
        raise Refusal(f'source module is not group:artifact: {entry["sourceModule"]}')
    if not COORDINATE.fullmatch(entry['coordinate']) or any(p in ('.', '..') for p in entry['coordinate'].split(':')):
        raise Refusal(f'port candidate requires a literal group:artifact:version: {entry["coordinate"]}')
    if not (SHA256.fullmatch(entry['sha256']) and SHA256.fullmatch(entry['validationReceiptSha256'])):
        raise Refusal('catalog hashes must be 64 hexadecimal characters')
    if not REVISION.fullmatch(entry['sourceRevision']):
        raise Refusal(f'source revision must be a full commit: {entry["sourceRevision"]}')
    if entry['producer'] != 'ModPorter' or not entry['license'].strip() or not entry['upstreamUrl'].startswith('https://'):
        raise Refusal('producer must be ModPorter, license nonblank and upstream URL https')
    prefixes = entry['packagePrefixes']
    if not prefixes or len(set(prefixes)) != len(prefixes) or not all(PACKAGE_PREFIX.fullmatch(p) for p in prefixes):
        raise Refusal(f'candidate package ownership must be explicit: {entry["sourceModule"]}')
    if not isinstance(entry.get('transitive', True), bool):
        raise Refusal('transitive must be a JSON boolean')
    repository = (base / entry['repository']).resolve()
    jar = maven_path(repository, entry['coordinate'], 'jar')
    return repository, jar, (base / entry['validationReceipt']).resolve()


def load_catalog(path):
    path = Path(path)
    if not path.exists():
        return dict(schemaVersion=SCHEMA_VERSION, candidates=[])
    document = json.loads(path.read_text(encoding='utf-8'))
    if set(document) != {'schemaVersion', 'candidates'} or document['schemaVersion'] != SCHEMA_VERSION:
        raise Refusal('unsupported port candidate catalog schema')
    keys = [(e.get('sourceModule'), e.get('targetPlatform')) for e in document['candidates']]
    if len(set(keys)) != len(keys):
        raise Refusal('ambiguous port candidate pins for the same module/platform')
    coordinates = [e.get('coordinate') for e in document['candidates']]
    if len(set(coordinates)) != len(coordinates):
        raise Refusal('two catalog entries share one coordinate')
    for entry in document['candidates']:
        check_entry(entry, path.resolve().parent)
    return document


def verify_entry(entry, base):
    """The loader's hash checks plus the gate binding: the receipt passed for exactly this JAR on this platform."""
    repository, jar, receipt = check_entry(entry, base)
    if not jar.is_file() or not receipt.is_file():
        raise Refusal(f'missing pinned port candidate file: {jar if not jar.is_file() else receipt}')
    if sha256(jar) != entry['sha256'].lower():
        raise Refusal(f'port candidate JAR hash mismatch: {jar}')
    if sha256(receipt) != entry['validationReceiptSha256'].lower():
        raise Refusal(f'port candidate validation receipt hash mismatch: {receipt}')
    schema, _, bound, target, _ = gate_binding(receipt)
    if bound != entry['sha256'].lower() or target != entry['targetPlatform']:
        raise Refusal(f'validation receipt {receipt} does not pass {entry["coordinate"]} on {entry["targetPlatform"]}')
    return jar, receipt, schema


def write_atomic(path, data):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + f'.{os.getpid()}.tmp')
    temporary.write_bytes(data)
    os.replace(temporary, path)


def place(path, data):
    """Writes data once; an existing file must already hold exactly these bytes."""
    path = Path(path)
    if path.exists():
        if path.read_bytes() != data:
            raise Refusal(f'published file already exists with different bytes: {path}')
        return False
    write_atomic(path, data)
    return True


# --- POM ------------------------------------------------------------------------------------------------------

def read_dependencies(path):
    document = json.loads(Path(path).read_text(encoding='utf-8'))
    if not isinstance(document, list):
        raise Refusal('POM dependencies must be a JSON list of {coordinate, scope}')
    dependencies = []
    for item in document:
        if not isinstance(item, dict) or set(item) != {'coordinate', 'scope'}:
            raise Refusal(f'POM dependency must be exactly {{coordinate, scope}}: {item}')
        coordinate, scope = item['coordinate'], item['scope']
        version = coordinate.split(':')[-1] if isinstance(coordinate, str) else ''
        if not isinstance(coordinate, str) or not COORDINATE.fullmatch(coordinate) or version.endswith('+') \
                or version.startswith('latest.') or any(c in version for c in '[](),'):
            raise Refusal(f'POM dependency needs an exact group:artifact:version: {coordinate}')
        if scope not in SCOPES:
            raise Refusal(f'POM dependency scope must be one of {SCOPES}: {item}')
        dependencies.append(dict(coordinate=coordinate, scope=scope))
    if len({d['coordinate'] for d in dependencies}) != len(dependencies):
        raise Refusal('duplicate POM dependency')
    return dependencies


def pom_dependencies(pom_path):
    text = Path(pom_path).read_text(encoding='utf-8')
    found = []
    for block in re.findall(r'<dependency>(.*?)</dependency>', text, re.S):
        values = {k: (re.search(rf'<{k}>(.*?)</{k}>', block, re.S) or [None, None])[1] for k in
                  ('groupId', 'artifactId', 'version', 'scope', 'optional')}
        if values['optional'] == 'true' or (values['scope'] or 'compile') not in SCOPES:
            continue
        found.append(dict(coordinate=f'{values["groupId"]}:{values["artifactId"]}:{values["version"]}',
                          scope=values['scope'] or 'compile'))
    return found


def render_pom(entry, dependencies):
    group, artifact, version = entry['coordinate'].split(':')
    lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"',
        '         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">',
        '  <modelVersion>4.0.0</modelVersion>',
        f'  <groupId>{escape(group)}</groupId>',
        f'  <artifactId>{escape(artifact)}</artifactId>',
        f'  <version>{escape(version)}</version>',
        '  <packaging>jar</packaging>',
        f'  <name>{escape(artifact)}</name>',
        f'  <description>{escape("ModPorter-generated " + entry["targetPlatform"] + " port of " + entry["sourceModule"] + " from " + entry["upstreamUrl"] + " at " + entry["sourceRevision"] + "; not an upstream release.")}</description>',
        f'  <url>{PUBLISHER["url"]}</url>',
        f'  <organization><name>{PUBLISHER["name"]}</name><url>{PUBLISHER["url"]}</url></organization>',
        f'  <licenses><license><name>{escape(entry["license"])}</name><distribution>repo</distribution></license></licenses>',
        f'  <scm><url>{escape(entry["upstreamUrl"])}</url><tag>{escape(entry["sourceRevision"])}</tag></scm>',
        '  <properties>',
        f'    <modporter.sourceModule>{escape(entry["sourceModule"])}</modporter.sourceModule>',
        f'    <modporter.targetPlatform>{escape(entry["targetPlatform"])}</modporter.targetPlatform>',
        f'    <modporter.jarSha256>{entry["sha256"]}</modporter.jarSha256>',
        f'    <modporter.validationReceiptSha256>{entry["validationReceiptSha256"]}</modporter.validationReceiptSha256>',
        '    <modporter.producer>ModPorter</modporter.producer>',
        '  </properties>',
    ]
    if dependencies:
        lines.append('  <dependencies>')
        for dependency in dependencies:
            d_group, d_artifact, d_version = dependency['coordinate'].split(':')
            lines += ['    <dependency>', f'      <groupId>{escape(d_group)}</groupId>',
                      f'      <artifactId>{escape(d_artifact)}</artifactId>', f'      <version>{escape(d_version)}</version>',
                      f'      <scope>{dependency["scope"]}</scope>', '    </dependency>']
        lines.append('  </dependencies>')
    lines.append('</project>')
    return ('\n'.join(lines) + '\n').encode('utf-8')


def render_metadata(group, artifact, versions):
    ordered = sorted(set(versions))
    latest = ordered[-1]
    body = ''.join(f'      <version>{escape(v)}</version>\n' for v in ordered)
    return ('<?xml version="1.0" encoding="UTF-8"?>\n<metadata>\n'
            f'  <groupId>{escape(group)}</groupId>\n  <artifactId>{escape(artifact)}</artifactId>\n'
            f'  <versioning>\n    <latest>{escape(latest)}</latest>\n    <release>{escape(latest)}</release>\n'
            f'    <versions>\n{body}    </versions>\n  </versioning>\n</metadata>\n').encode('utf-8')


# --- publish ----------------------------------------------------------------------------------------------------

def publish(args):
    jar = Path(args.jar).resolve()
    receipt = Path(args.receipt).resolve()
    catalog_path = Path(args.catalog).resolve()
    maven_root = Path(args.maven_root).resolve()
    group, artifact, version = (args.coordinate.split(':') + ['', '', ''])[:3]
    if not COORDINATE.fullmatch(args.coordinate) or not (group == PUBLISHER_GROUP or group.startswith(PUBLISHER_GROUP + '.')):
        raise Refusal(f'publisher coordinate must be {PUBLISHER_GROUP}[.*]:artifact:version, got {args.coordinate}')
    if not PLATFORM.fullmatch(args.target_platform):
        raise Refusal(f'target platform is not loader@version: {args.target_platform}')
    jar_sha = sha256(jar)
    schema, gate, bound, target, receipt_document = gate_binding(receipt)
    if bound != jar_sha:
        raise Refusal(f'validation receipt passes JAR {bound}, not the published JAR {jar_sha}')
    if target != args.target_platform:
        raise Refusal(f'validation receipt is for {target}, not {args.target_platform}')
    provided = jar_mods(jar)
    if schema == 'modporter.neo2612-candidate-strict-checkpoint.v1':
        own = {p['modId'] for p in provided if p['origin'] == str(jar)}
        if receipt_document.get('modId') not in own:
            raise Refusal(f'mod gate receipt is for {receipt_document.get("modId")}, which the JAR does not declare')
    attribution = read_provenance(args.provenance)
    license_value = attribution['license'] or jar_license(jar)
    if not license_value:
        raise Refusal('no license in the provenance files or the JAR mods.toml; record the upstream license')
    dependencies = read_dependencies(args.pom_dependencies)
    if 'dependencies' in receipt_document:
        # A gate that ran the library with its declared dependencies fixes what its POM must carry.
        gated = {(d['coordinate'], d['scope']) for d in receipt_document['dependencies']}
        if gated != {(d['coordinate'], d['scope']) for d in dependencies}:
            raise Refusal(f'POM dependencies differ from the ones the gate ran with: {sorted(gated)}')
    catalog = load_catalog(catalog_path)
    base = catalog_path.parent
    for dependency in dependencies:
        module = ':'.join(dependency['coordinate'].split(':')[:2])
        for other in catalog['candidates']:
            if other['targetPlatform'] == args.target_platform and other['sourceModule'] == module:
                raise Refusal(f'POM dependency {dependency["coordinate"]} is an upstream module with a port candidate; '
                              f'depend on {other["coordinate"]}')
            if other['coordinate'] == dependency['coordinate'] and other['targetPlatform'] != args.target_platform:
                raise Refusal(f'POM dependency {dependency["coordinate"]} is a candidate for {other["targetPlatform"]}')

    jar_target = maven_path(maven_root, args.coordinate, 'jar')
    pom_target = maven_path(maven_root, args.coordinate, 'pom')
    receipt_target = maven_path(maven_root, args.coordinate, 'json', '-modporter-receipt')
    entry = dict(
        sourceModule=args.source_module,
        targetPlatform=args.target_platform,
        coordinate=args.coordinate,
        repository=Path(os.path.relpath(maven_root, base)).as_posix(),
        sha256=jar_sha,
        upstreamUrl=attribution['upstreamUrl'],
        sourceRevision=attribution['sourceRevision'],
        license=license_value,
        packagePrefixes=list(args.package_prefix),
        validationReceipt=Path(os.path.relpath(receipt_target, base)).as_posix(),
        validationReceiptSha256=sha256(receipt),
        producer='ModPorter',
        transitive=args.transitive == 'true',
    )
    check_entry(entry, base)
    existing = [e for e in catalog['candidates']
                if e['sourceModule'] == entry['sourceModule'] and e['targetPlatform'] == entry['targetPlatform']]
    same_coordinate = [e for e in catalog['candidates'] if e['coordinate'] == entry['coordinate']]
    if same_coordinate and same_coordinate[0] != entry:
        old = same_coordinate[0]
        if old['sha256'] != entry['sha256']:
            raise Refusal(f'{entry["coordinate"]} is already published with JAR {old["sha256"]}, not {entry["sha256"]}')
        raise Refusal(f'{entry["coordinate"]} is already cataloged with a different entry; publish a new version')
    if existing and existing[0] != entry and not args.supersede:
        raise Refusal(f'{entry["sourceModule"]} on {entry["targetPlatform"]} already has candidate '
                      f'{existing[0]["coordinate"]}; pass --supersede to replace the pin with {entry["coordinate"]}')

    written = []
    pom = render_pom(entry, dependencies)
    for target_path, data in ((jar_target, jar.read_bytes()), (pom_target, pom), (receipt_target, receipt.read_bytes())):
        if place(target_path, data):
            written.append(str(target_path))
        for suffix, function in (('.sha1', hashlib.sha1), ('.sha256', hashlib.sha256)):
            checksum = Path(str(target_path) + suffix)
            if place(checksum, function(data).hexdigest().encode('ascii')):
                written.append(str(checksum))
    versions_dir = jar_target.parent.parent
    versions = [p.name for p in versions_dir.iterdir() if p.is_dir() and (p / f'{artifact}-{p.name}.jar').is_file()]
    metadata = render_metadata(group, artifact, versions)
    write_atomic(versions_dir / 'maven-metadata.xml', metadata)
    for suffix, function in (('.sha1', hashlib.sha1), ('.sha256', hashlib.sha256)):
        write_atomic(versions_dir / f'maven-metadata.xml{suffix}', function(metadata).hexdigest().encode('ascii'))

    catalog['candidates'] = [e for e in catalog['candidates'] if e not in existing] + [entry]
    catalog['candidates'].sort(key=lambda e: (e['targetPlatform'], e['sourceModule']))
    write_atomic(catalog_path, (json.dumps(catalog, indent=2) + '\n').encode('utf-8'))
    load_catalog(catalog_path)
    verify_entry(entry, base)
    return dict(published=entry, gate=dict(schema=schema, description=gate), providedMods=provided,
                pom=dict(path=str(pom_target), sha256=hashlib.sha256(pom).hexdigest(), dependencies=dependencies),
                attribution=attribution, written=written, superseded=[e['coordinate'] for e in existing if e != entry],
                catalog=dict(path=str(catalog_path), sha256=sha256(catalog_path)))


# --- resolve ----------------------------------------------------------------------------------------------------

def resolve(catalog_path, platform, candidate_jar, required):
    catalog_path = Path(catalog_path).resolve()
    catalog = load_catalog(catalog_path)
    base = catalog_path.parent
    entries = [e for e in catalog['candidates'] if e['targetPlatform'] == platform]
    verified = {}
    for entry in entries:
        jar, receipt, schema = verify_entry(entry, base)
        verified[entry['coordinate']] = (entry, jar, receipt, schema, jar_mods(jar))
    own = {p['modId'] for p in jar_mods(candidate_jar)}
    selected, unresolved, resolutions = [], [], []
    for mod_id in sorted(set(required)):
        if mod_id in own:
            resolutions.append(dict(modId=mod_id, providedBy='candidate JAR'))
            continue
        providers = [c for c, v in verified.items() if any(p['modId'] == mod_id for p in v[4])]
        if len(providers) != 1:
            unresolved.append(dict(modId=mod_id, providers=providers))
            continue
        resolutions.append(dict(modId=mod_id, providedBy=providers[0]))
        if providers[0] not in selected:
            selected.append(providers[0])
    external, index = [], 0
    while index < len(selected):
        entry, jar, _, _, _ = verified[selected[index]]
        index += 1
        if not entry.get('transitive', True):
            continue
        for dependency in pom_dependencies(maven_path((base / entry['repository']).resolve(), entry['coordinate'], 'pom')):
            coordinate = dependency['coordinate']
            module = ':'.join(coordinate.split(':')[:2])
            if coordinate in verified:
                if coordinate not in selected:
                    selected.append(coordinate)
            elif any(e['sourceModule'] == module for e in entries):
                raise Refusal(f'{entry["coordinate"]} depends on upstream {coordinate}, which has a port candidate')
            elif coordinate not in external:
                external.append(coordinate)
    dependencies = [f'file:{verified[c][1].as_posix()}#sha256={verified[c][0]["sha256"].lower()}' for c in selected] + external
    return dict(schema='modporter.port-catalog-resolution.v1', catalog=dict(path=str(catalog_path), sha256=sha256(catalog_path)),
                targetPlatform=platform, candidateJar=dict(path=str(Path(candidate_jar).resolve()), sha256=sha256(candidate_jar)),
                required=sorted(set(required)), providedByCandidate=sorted(own), resolutions=resolutions,
                selected=[dict(coordinate=c, jar=str(verified[c][1]), sha256=verified[c][0]['sha256'],
                               receipt=str(verified[c][2]), gate=verified[c][3]) for c in selected],
                externalDependencies=external, runtimeDependencies=dependencies, unresolved=unresolved,
                resolved=not unresolved)


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest='command', required=True)
    p = commands.add_parser('publish')
    p.add_argument('--jar', required=True)
    p.add_argument('--receipt', required=True)
    p.add_argument('--coordinate', required=True)
    p.add_argument('--source-module', required=True)
    p.add_argument('--target-platform', required=True)
    p.add_argument('--provenance', action='append', required=True)
    p.add_argument('--package-prefix', action='append', required=True)
    p.add_argument('--pom-dependencies', required=True)
    p.add_argument('--transitive', choices=('true', 'false'), required=True)
    p.add_argument('--maven-root', required=True)
    p.add_argument('--catalog', required=True)
    p.add_argument('--supersede', action='store_true')
    p.add_argument('--output')
    r = commands.add_parser('resolve')
    r.add_argument('--catalog', required=True)
    r.add_argument('--target-platform', required=True)
    r.add_argument('--candidate-jar', required=True)
    r.add_argument('--require', action='append', default=[])
    r.add_argument('--output', required=True)
    m = commands.add_parser('jar-mods')
    m.add_argument('--jar', required=True)
    m.add_argument('--output', required=True)
    args = parser.parse_args(argv)
    output = getattr(args, 'output', None)
    try:
        if args.command == 'publish':
            result, code = publish(args), 0
        elif args.command == 'resolve':
            result = resolve(args.catalog, args.target_platform, args.candidate_jar, args.require)
            code = 0 if result['resolved'] else 2
        else:
            result, code = dict(jar=str(Path(args.jar).resolve()), mods=jar_mods(args.jar)), 0
    except Refusal as refusal:
        result, code = dict(refused=True, reason=str(refusal)), 2
    text = json.dumps(result, indent=2) + '\n'
    if output:
        Path(output).write_text(text, encoding='utf-8')
    print(text, end='')
    return code


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
