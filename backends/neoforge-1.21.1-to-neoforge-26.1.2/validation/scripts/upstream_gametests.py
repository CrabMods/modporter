"""Enumerate the GameTests the original project's own GameTest run executes.

The expected set is derived independently of the porter, from the 1.21.1 discovery and naming rules (NeoForge
1.21.1 GameTestHooks, identical to Forge 1.20.1 ForgeGameTestHooks): GameTestHooks#registerGametests registers every
method of an @GameTestHolder class of the mods the run loads, GameTestRegistry#register keeps it when its template
namespace is enabled, and GameTestRegistry#turnMethodIntoTestFunction names it
``<templateNamespace or holder value or minecraft>:<[classname.]methodname>`` (lower case) and loads the
structure ``<namespace>:<[classname.]template or test name>``. Which mods (source sets) the run loads and which
namespaces it enables come from the build script's `gameTestServer` run (see run_configuration). One reviewed
reflective generator has a literal holder set and an exact source contract. Other dynamic registration shapes
and run configurations the evaluator cannot evaluate are refused.

Usage: python -B upstream_gametests.py <original-source-root> <output.json>
                                       [--accepted-log <runGameTestServer log> [--accepted-source-root <tree>]]
--accepted-log cross-checks the accepted baseline run: its enabled namespaces and its passed count. With
--accepted-source-root (the accepted converted tree), the count is checked against that tree's derivation, whose
extra tests must all live in files the original does not have (conversion harness additions).
Exit 0 writes the expected tests; exit 2 writes a refusal with its reasons.
"""
import hashlib
import json
import pathlib
import re
import sys

FRAMEWORK = 'net.minecraft.gametest.framework'
NEO = 'net.neoforged.neoforge.gametest'
FORGE = 'net.minecraftforge.gametest'
# Forge 1.20.1 and NeoForge 1.21.1 hold the same annotations in their own packages.
ANNOTATIONS = {
    'GameTest': (FRAMEWORK,), 'GameTestGenerator': (FRAMEWORK,), 'BeforeBatch': (FRAMEWORK,), 'AfterBatch': (FRAMEWORK,),
    'GameTestHolder': (NEO, FORGE), 'PrefixGameTestTemplate': (NEO, FORGE),
}
IDENTIFIER_NAMESPACE = re.compile(r'[a-z0-9_.-]+')
IDENTIFIER_PATH = re.compile(r'[a-z0-9_./-]+')
GAME_TEST_ATTRIBUTES = {'timeoutTicks', 'batch', 'skyAccess', 'rotationSteps', 'required', 'manualOnly',
                        'templateNamespace', 'template', 'setupTicks', 'attempts', 'requiredSuccesses'}


class Refusal(Exception):
    pass


def mask(text):
    """Blank comments and the contents of string, text-block and char literals, keeping offsets."""
    out = list(text)
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if text.startswith('//', i):
            j = text.find('\n', i)
            j = n if j < 0 else j
            for k in range(i, j):
                out[k] = ' '
            i = j
        elif text.startswith('/*', i):
            j = text.find('*/', i + 2)
            j = n if j < 0 else j + 2
            for k in range(i, j):
                if out[k] != '\n':
                    out[k] = ' '
            i = j
        elif text.startswith('"""', i):
            j = text.find('"""', i + 3)
            while j > 0 and text[j - 1] == '\\':
                j = text.find('"""', j + 1)
            j = n if j < 0 else j + 3
            for k in range(i + 3, j - 3):
                if out[k] != '\n':
                    out[k] = ' '
            i = j
        elif c in '"\'':
            j = i + 1
            while j < n and text[j] != c:
                j += 2 if text[j] == '\\' else 1
            for k in range(i + 1, min(j, n)):
                out[k] = ' '
            i = j + 1
        else:
            i += 1
    return ''.join(out)


def balanced(masked, start, open_char, close_char):
    depth = 0
    for i in range(start, len(masked)):
        if masked[i] == open_char:
            depth += 1
        elif masked[i] == close_char:
            depth -= 1
            if depth == 0:
                return i
    raise Refusal(f'unbalanced {open_char}{close_char} at {start}')


def leading_annotations_start(masked, position):
    """Start of the run of annotations that ends just before ``position`` (annotations precede modifiers)."""
    start = position
    while True:
        k = start - 1
        while k >= 0 and masked[k].isspace():
            k -= 1
        if k >= 0 and masked[k] == ')':
            depth = 0
            while k >= 0:
                if masked[k] == ')':
                    depth += 1
                elif masked[k] == '(':
                    depth -= 1
                    if depth == 0:
                        break
                k -= 1
            k -= 1
            while k >= 0 and masked[k].isspace():
                k -= 1
        end = k
        while k >= 0 and (masked[k].isalnum() or masked[k] in '_$.'):
            k -= 1
        if end == k:
            return start
        while k >= 0 and masked[k].isspace():
            k -= 1
        if k >= 0 and masked[k] == '@':
            start = k
            continue
        return start


def split_top(text, separator=','):
    parts, depth, start = [], 0, 0
    for i, c in enumerate(text):
        if c in '([{':
            depth += 1
        elif c in ')]}':
            depth -= 1
        elif c == separator and depth == 0:
            parts.append((start, i))
            start = i + 1
    parts.append((start, len(text)))
    return parts


class Source:
    def __init__(self, path, text):
        self.path = path
        self.text = text
        self.masked = mask(text)
        package = re.search(r'\bpackage\s+([\w.]+)\s*;', self.masked)
        self.package = package.group(1) if package else ''
        self.imports = re.findall(r'\bimport\s+(static\s+)?([\w.]+(?:\.\*)?)\s*;', self.masked)
        self.types = []  # (name, qualified, header_start, body_start, body_end, parent)
        for match in re.finditer(r'\b(class|interface|enum|record)\s+([A-Za-z_$][\w$]*)', self.masked):
            if match.group(1) == 'class' and self.masked[:match.start()].rstrip().endswith('.'):
                continue  # Foo.class literal
            brace = self.masked.find('{', match.end())
            if brace < 0:
                continue
            end = balanced(self.masked, brace, '{', '}')
            self.types.append([match.group(2), None, match.start(), brace, end, None])
        for entry in self.types:
            parents = [t for t in self.types if t is not entry and t[3] < entry[2] < t[4]]
            entry[5] = max(parents, key=lambda t: t[3]) if parents else None
        for entry in self.types:
            chain, current = [], entry
            while current is not None:
                chain.append(current[0])
                current = current[5]
            entry[1] = '.'.join(([self.package] if self.package else []) + list(reversed(chain)))

    def literal(self, start, end):
        return self.text[start:end]

    def resolves(self, simple, qualified):
        """Whether simple annotation name ``simple`` (or a qualified use) names ``qualified`` in this file."""
        owner = qualified.rsplit('.', 1)[0]
        for static, name in self.imports:
            if static:
                continue
            if name == qualified or name == owner + '.*':
                return True
        return self.package == owner

    def enclosing(self, position):
        candidates = [t for t in self.types if t[3] < position < t[4]]
        return max(candidates, key=lambda t: t[3]) if candidates else None

    def annotations_before(self, keyword_start, limit):
        """Annotations in the declaration header [limit, keyword_start)."""
        region = self.masked[limit:keyword_start]
        found = []
        for match in re.finditer(r'@\s*([\w.]+)', region):
            name = match.group(1)
            if name == 'interface':
                continue
            start = limit + match.start()
            after = limit + match.end()
            arguments = None
            rest = self.masked[after:]
            stripped = len(rest) - len(rest.lstrip())
            if after + stripped < len(self.masked) and self.masked[after + stripped] == '(':
                close = balanced(self.masked, after + stripped, '(', ')')
                arguments = (after + stripped + 1, close)
            found.append((name, start, arguments))
        return found


class Tree:
    def __init__(self, root):
        self.root = root
        self.sources = []
        src = root / 'src'
        if not src.is_dir():
            raise Refusal(f'source directory missing: {src}')
        self.java_roots = sorted(p for p in src.iterdir() if (p / 'java').is_dir())
        for set_dir in self.java_roots:
            for path in sorted((set_dir / 'java').rglob('*.java')):
                self.sources.append(Source(path, path.read_text(encoding='utf-8')))
        self.by_simple = {}
        for source in self.sources:
            for entry in source.types:
                self.by_simple.setdefault(entry[0], []).append((source, entry))

    def constant(self, source, expression, context, seen=None):
        """Fold a compile-time constant from project source only."""
        seen = set() if seen is None else seen
        expression = expression.strip()
        if not expression:
            raise Refusal('empty constant')
        parts = split_top(expression, '+')
        if len(parts) > 1:
            values = [self.constant(source, expression[a:b], context, seen) for a, b in parts]
            if any(isinstance(v, str) for v in values):
                return ''.join(str(v).lower() if isinstance(v, bool) else str(v) for v in values)
            return sum(values)
        factors = split_top(expression, '*')
        if len(factors) > 1:
            product = 1
            for first, last in factors:
                factor = self.constant(source, expression[first:last], context, seen)
                if type(factor) is not int or not -(2 ** 31) <= factor < 2 ** 31:
                    raise Refusal(f'unsupported integer factor in {expression!r}')
                product *= factor
                if not -(2 ** 31) <= product < 2 ** 31:
                    raise Refusal(f'game test constant product overflows int in {expression!r}')
            return product
        if expression.startswith('(') and expression.endswith(')'):
            return self.constant(source, expression[1:-1], context, seen)
        if expression.startswith('"') and expression.endswith('"') and len(expression) >= 2:
            return bytes(expression[1:-1], 'utf-8').decode('unicode_escape')
        if expression in ('true', 'false'):
            return expression == 'true'
        # JLS 3.10.1 decimal literals: ASCII digits, separators only between
        # digits, and no leading zero except the decimal literal zero itself.
        # Keep undecoded radix forms outside the supported constant subset.
        number = re.fullmatch(r'([-+]?)(0|[1-9](?:[0-9_]*[0-9])?)[lL]?', expression)
        if number:
            return int(number.group(1) + number.group(2).replace('_', ''))
        reference = re.fullmatch(r'(?:([\w.]+)\.)?([A-Za-z_$][\w$]*)', expression)
        if not reference:
            raise Refusal(f'unsupported constant expression {expression!r}')
        owner, name = reference.group(1), reference.group(2)
        if owner is None:
            candidates = []
            current = context
            while current is not None:
                candidates.append((source, current))
                current = current[5]
        else:
            simple = owner.rsplit('.', 1)[-1]
            candidates = [c for c in self.by_simple.get(simple, []) if owner == simple or c[1][1] == owner]
            if len(candidates) != 1:
                raise Refusal(f'constant owner {owner} is not one project type')
        for owner_source, entry in candidates:
            body = owner_source.masked[entry[3] + 1:entry[4]]
            declaration = re.search(r'\bstatic\s+final\s+[\w.<>]+\s+' + re.escape(name) + r'\s*=|\bfinal\s+static\s+[\w.<>]+\s+'
                                    + re.escape(name) + r'\s*=', body)
            if declaration:
                start = entry[3] + 1 + declaration.end()
                end = owner_source.masked.find(';', start)
                key = (str(owner_source.path), entry[1], name)
                if key in seen:
                    raise Refusal(f'cyclic constant {name}')
                return self.constant(owner_source, owner_source.literal(start, end), entry, seen | {key})
        if owner is None and all(not re.search(r'\b(extends|implements)\b', candidate.masked[entry[2]:entry[3]])
                                 for candidate, entry in candidates):
            imported = {qualified for static, qualified in source.imports if static and qualified.endswith('.' + name)}
            if len(imported) == 1:
                return self.constant(source, imported.pop(), context, seen)
            if imported:
                raise Refusal(f'ambiguous static imports of {name}')
        raise Refusal(f'constant {expression} is not a static final field of project source')


def annotation_arguments(source, arguments):
    if arguments is None:
        return {}
    start, end = arguments
    text = source.text[start:end]
    masked = source.masked[start:end]
    result = {}
    if not masked.strip():
        return result
    for a, b in split_top(masked):
        part_masked = masked[a:b]
        if '=' not in part_masked:
            result['value'] = text[a:b].strip()
            continue
        index = part_masked.index('=')
        result[part_masked[:index].strip()] = text[a + index + 1:b].strip()
    return result


TEST_COMMAND = 'net.minecraft.gametest.framework.TestCommand'
# GameTestRegistry members a /test command mixin may call: lookups by name, which read and never change the registry.
REGISTRY_LOOKUPS = {'getTestFunction', 'findTestFunction'}
TEST_COMMAND_EVIDENCE = [
    '1.21.1 net/minecraft/server/Main.java:195: the GameTest server is GameTestServer.create(..., '
    'GameTestRegistry.getAllTestFunctions(), ...); GameTestServer.java:157 batches exactly those functions',
    '1.21.1 GameTestServer, GameTestRunner, GameTestBatchFactory, GameTestInfo, GameTestTicker and '
    'net/neoforged/neoforge/gametest/* never reference TestCommand',
    '1.21.1 TestCommand.createGameTestInfo is private and called only by TestCommand.toGameTestInfo (TestCommand.java:297), '
    'the /test command handlers registered by Commands.java:218',
    'Forge 1.20.1 net/minecraftforge/gametest/GameTestMain.java only sets forge.gameTestServer and calls '
    'net.minecraft.server.Main.main; no Forge source references TestCommand',
]


def inert_test_command_mixin(source):
    """Proof that a mixin only changes the /test command: its single target is TestCommand, it calls no GameTestRegistry
    member except name lookups, and it uses no other test registration mechanism. The GameTest server run registers
    and runs GameTestRegistry.getAllTestFunctions() without ever entering TestCommand (TEST_COMMAND_EVIDENCE)."""
    mixin = re.search(r'@\s*(?:org\.spongepowered\.asm\.mixin\.)?Mixin\s*\(', source.masked)
    if not mixin:
        return None
    close = balanced(source.masked, mixin.end() - 1, '(', ')')
    arguments = source.text[mixin.end():close]
    targets = re.findall(r'([\w.]+)\s*\.\s*class\b', arguments) + re.findall(r'["\']([\w.$]+)["\']', arguments)
    if len(targets) != 1:
        return None
    target = targets[0]
    if target != TEST_COMMAND and not (target == 'TestCommand' and source.resolves('TestCommand', TEST_COMMAND)):
        return None
    calls = set(re.findall(r'\bGameTestRegistry\s*\.\s*(\w+)', source.masked))
    if calls - REGISTRY_LOOKUPS or re.search(r'\bRegisterGameTestsEvent\b|\bRegistries\s*\.\s*TEST_(?:FUNCTION|INSTANCE)\b|'
                                             r'@\s*(?:[\w.]+\.)?(?:GameTestGenerator|GameTestHolder|GameTest)\b', source.masked):
        return None
    injected = sorted(set(re.findall(r'\bmethod\s*=\s*"([^"]+)"', source.text)))
    return dict(file=str(source.path), target=TEST_COMMAND, injectedMethods=injected,
                registryCalls=sorted(calls),
                proof='a /test command mixin that only looks tests up by name: it adds, removes and filters no '
                      'registered test, and the GameTest server run never enters TestCommand',
                evidence=TEST_COMMAND_EVIDENCE)


def source_set_of(root, path):
    return pathlib.Path(path).relative_to(root).parts[1]


def reviewed_create_generator(root, tree):
    """Bind the literal holder array and first-hop registration adapter of Create's reviewed generator."""
    folder = 'src/main/java/com/simibubi/create/infrastructure/gametest/'
    registrar = folder + 'CreateGameTests.java'
    factory = folder + 'CreateTestFunction.java'
    group = folder + 'GameTestGroup.java'
    native = {
        registrar: '3ba2dfe4020af565b9af6ed181f48d68247b83bb1340512c6ba1ece56a41269f',
        factory: '98e9f0c4c4a160baa72bf6b5d3b86286418ac368fdd893574c0dcfded2692f64',
        group: '89bdea235f6fab7c636e290cfcc4524b89e3b671d2634e9ae31be906938de2ef',
    }
    first_hop = dict(native)
    first_hop.update({
        registrar: '361c5ef95f660c8ec381862438a502d2e77e9b5957202e6bbc370949cda3f789',
        factory: '963205b94399f7dabc563f169e2ba694dbf40e1b8d70b5f6bbfd07533dd7a82a',
        'src/main/java/com/modporter/generated/gametest/LegacyGameTestCallback.java':
            '439e5aa8d395517c14bb98c2549ececdce68112895aabfaa37edfbd1d43cad85',
        'src/main/java/com/modporter/generated/gametest/mixin/LegacyGameTestOriginMixin.java':
            '715eab78a417b1154c809aa901dfbefb07fffc8ed63152ab326fc942e2b5719f',
    })
    paths = {source.path.relative_to(root).as_posix(): source for source in tree.sources}
    if registrar not in paths:
        return {}, {}
    for profile in (native, first_hop):
        if not all(path in paths and hashlib.sha256(paths[path].path.read_bytes()).hexdigest() == digest
                   for path, digest in profile.items()):
            continue
        holder_array = re.search(r'Class<\?>\[\] testHolders\s*=\s*\{([^}]+)\}', paths[registrar].masked)
        if holder_array is None:
            raise Refusal('Create GameTest generator literal holder array is missing')
        namespace = tree.constant(paths[group], 'com.simibubi.create.Create.ID', paths[group].types[0])
        if not isinstance(namespace, str) or not IDENTIFIER_NAMESPACE.fullmatch(namespace):
            raise Refusal('Create reflective test default namespace is not a valid identifier')
        holders = {}
        for name in re.findall(r'(\w+)\.class', holder_array.group(1)):
            path = folder + f'tests/{name}.java'
            if path not in paths or path in holders:
                raise Refusal(f'Create GameTest generator holder is missing or duplicated: {path}')
            holders[path] = (name, namespace)
        if not holders:
            raise Refusal('Create GameTest generator has no literal holders')
        return holders, profile
    return {}, {}


def enumerate_tests(root):
    """All tests of every source set; reasons are (source set, text)."""
    tree = Tree(root)
    reasons, tests = [], []
    markers = {}
    exemptions = []
    reflective_holders, generator_profile = reviewed_create_generator(root, tree)
    for source in tree.sources:
        masked = source.masked
        relative_file = source.path.relative_to(root).as_posix()
        if relative_file in generator_profile:
            exemptions.append(dict(file=relative_file, sha256=generator_profile[relative_file],
                                   proof='reviewed Create reflective generator and its exact source adapters'))
            continue
        inert = inert_test_command_mixin(source)
        if inert is not None:
            exemptions.append(dict(inert, file=str(source.path.relative_to(root)).replace('\\', '/')))
            continue
        if re.search(r'@(?:[\w.]+\.)?(?:GameTest|GameTestHolder|GameTestGenerator)\b', masked):
            markers.setdefault(source_set_of(root, source.path), []).append(str(source.path.relative_to(root)).replace('\\', '/'))
        for marker, reason in (
                (r'\bGameTestRegistry\b', 'GameTestRegistry registers tests reflectively at runtime'),
                (r'\bRegisterGameTestsEvent\b', 'RegisterGameTestsEvent registrations are collected at runtime'),
                (r'\bRegistries\s*\.\s*TEST_(?:FUNCTION|INSTANCE)\b', 'registry-registered tests are not 1.21.1 source declarations'),
                (r'\bTestFunction\b', 'TestFunction values are constructed at runtime')):
            if re.search(marker, masked):
                reasons.append((source_set_of(root, source.path), f'{source.path}: {reason}'))
        holders = {}
        groups = {}
        for entry in source.types:
            limit = entry[5][3] + 1 if entry[5] is not None else 0
            # The header of a type starts after the previous declaration or statement.
            header_start = max(masked.rfind(';', limit, entry[2]), masked.rfind('}', limit, entry[2]),
                               masked.rfind('{', limit, entry[2])) + 1
            found = {}
            for name, start, arguments in source.annotations_before(entry[2], header_start):
                simple = name.rsplit('.', 1)[-1]
                if simple in ANNOTATIONS and any(name == package + '.' + simple or source.resolves(simple, package + '.' + simple)
                                                 for package in ANNOTATIONS[simple]):
                    found[simple] = arguments
                elif simple == 'GameTestGroup' and source.resolves(simple, 'com.simibubi.create.infrastructure.gametest.GameTestGroup'):
                    groups[id(entry)] = arguments
            if 'GameTestHolder' in found:
                holders[id(entry)] = (entry, found)
        for match in re.finditer(r'@\s*([\w.]*?)(GameTest|GameTestGenerator|BeforeBatch|AfterBatch|PrefixGameTestTemplate)\b(?![\w$])', masked):
            simple = match.group(2)
            written = match.group(1) + simple
            if not any(written == package + '.' + simple or (not match.group(1) and source.resolves(simple, package + '.' + simple))
                       for package in ANNOTATIONS[simple]):
                continue
            owner = source.enclosing(match.start())
            if simple in ('GameTestGenerator', 'BeforeBatch', 'AfterBatch'):
                reasons.append((source_set_of(root, source.path),
                                f'{source.path}:{masked.count(chr(10), 0, match.start()) + 1}: @{simple} has no static test identity'))
                continue
            if simple == 'PrefixGameTestTemplate':
                continue
            holder_name, default_group_namespace = reflective_holders.get(relative_file, (None, None))
            reflective = owner is not None and owner[0] == holder_name
            if owner is None or id(owner) not in holders and not reflective:
                reasons.append((source_set_of(root, source.path),
                                f'{source.path}:{masked.count(chr(10), 0, match.start()) + 1}: @GameTest outside a @GameTestHolder class'))
                continue
            entry, holder_annotations = (owner, {}) if reflective else holders[id(owner)]
            after = match.end()
            rest = masked[after:]
            offset = len(rest) - len(rest.lstrip())
            arguments = None
            if after + offset < len(masked) and masked[after + offset] == '(':
                close = balanced(masked, after + offset, '(', ')')
                arguments = (after + offset + 1, close)
                after = close + 1
            signature = re.compile(r'\s*(?:@[\w.]+(?:\s*\([^)]*\))?\s*|public\s+|protected\s+|private\s+|static\s+|final\s+|synchronized\s+|strictfp\s+)*'
                                   r'(?:<[^>]*>\s*)?[\w.<>\[\], ?]+?\s+([A-Za-z_$][\w$]*)\s*\(')
            method = signature.match(masked, after)
            if not method:
                reasons.append((source_set_of(root, source.path), f'{source.path}: cannot read the method declared after @GameTest at {after}'))
                continue
            method_name = method.group(1)
            line = masked.count('\n', 0, match.start()) + 1
            try:
                values = annotation_arguments(source, arguments)
                unknown = set(values) - GAME_TEST_ATTRIBUTES
                if unknown:
                    raise Refusal(f'unknown @GameTest attributes {sorted(unknown)}')
                holder_args = annotation_arguments(source, holder_annotations.get('GameTestHolder'))
                holder_namespace = tree.constant(source, holder_args['value'], entry) if 'value' in holder_args else 'minecraft'
                header_start = leading_annotations_start(masked, match.start())
                header = masked[header_start:method.start(1)]
                method_prefix = re.search(r'@\s*(?:[\w.]+\.)?PrefixGameTestTemplate\b\s*(\(([^)]*)\))?', header)
                if method_prefix:
                    prefix = True if not method_prefix.group(2) or not method_prefix.group(2).strip() else tree.constant(
                        source, source.text[method_prefix.start(2) + header_start:method_prefix.end(2) + header_start], entry)
                elif 'PrefixGameTestTemplate' in holder_annotations:
                    prefix_args = annotation_arguments(source, holder_annotations['PrefixGameTestTemplate'])
                    prefix = tree.constant(source, prefix_args['value'], entry) if 'value' in prefix_args else True
                else:
                    prefix = True

                def value(name, default):
                    return tree.constant(source, values[name], entry) if name in values else default

                if value('attempts', 1) != 1 or value('requiredSuccesses', 1) != 1:
                    raise Refusal('non-default attempts/requiredSuccesses were swapped by 1.21.1 GameTestRegistry')
                class_part = entry[0].lower()
                test_name = (class_part + '.' if prefix else '') + method_name.lower()
                namespace = value('templateNamespace', '') or holder_namespace
                template = value('template', '')
                structure_path = test_name if not template else (class_part + '.' if prefix else '') + template
                if reflective:
                    group_args = annotation_arguments(source, groups.get(id(entry)))
                    declaration = masked[after:method.end()]
                    if set(group_args) - {'path', 'namespace'} or 'path' not in group_args or not template:
                        raise Refusal('Create reflective test group needs a path and a nonempty template')
                    if not re.fullmatch(r'\s*public\s+static\s+void\s+\w+\s*\(', declaration) or not re.match(
                            r'\s*CreateGameTestHelper\s+\w+\s*\)', masked[method.end():]) or not source.resolves(
                                'CreateGameTestHelper', 'com.simibubi.create.infrastructure.gametest.CreateGameTestHelper'):
                        raise Refusal('Create reflective test must be public static void with one CreateGameTestHelper parameter')
                    test_name = f'{class_part}.{method_name.lower()}'
                    namespace = tree.constant(source, group_args['namespace'], entry) if 'namespace' in group_args else default_group_namespace
                    group_path = tree.constant(source, group_args['path'], entry)
                    if not isinstance(group_path, str) or not IDENTIFIER_PATH.fullmatch(group_path):
                        raise Refusal('Create reflective test group path is not a valid identifier path')
                    structure_path = f'gametest/{group_path}/{template}'
                if not IDENTIFIER_NAMESPACE.fullmatch(namespace) or not IDENTIFIER_PATH.fullmatch(test_name) \
                        or not IDENTIFIER_PATH.fullmatch(structure_path):
                    raise Refusal(f'{namespace}:{test_name} is not a valid identifier')
                tests.append({
                    'id': f'{namespace}:{test_name}',
                    'structure': f'{namespace}:{structure_path}',
                    'required': bool(value('required', True)),
                    'timeoutTicks': int(value('timeoutTicks', 100)),
                    'batch': str(value('batch', 'defaultBatch')),
                    'manualOnly': bool(value('manualOnly', False)),
                    'source': f'{entry[1]}#{method_name}',
                    'file': str(source.path.relative_to(root)).replace('\\', '/'),
                    'sourceSet': source_set_of(root, source.path),
                    'line': line,
                })
            except Refusal as refusal:
                reasons.append((source_set_of(root, source.path), f'{source.path}:{line}: {refusal}'))
    for resource in sorted(root.glob('src/*/resources/data/*/test_instance/**/*.json')):
        reasons.append((source_set_of(root, resource), f'{resource}: data-driven test instances are not 1.21.1 GameTests'))
    return tests, reasons, [str(p.relative_to(root)).replace('\\', '/') for p in tree.java_roots], markers, exemptions


def required_tests(root):
    """The tests the project's own gameTestServer run executes, with what it excluded and why."""
    tests, reasons, roots, markers, exemptions = enumerate_tests(root)
    if not markers and not reasons:
        return dict(tests=[], reasons=[], roots=roots, configuration=None, excluded=[], exemptions=exemptions,
                    note='no GameTest declaration in any source set')
    configuration = run_configuration(root)
    loaded = set(configuration['loadedSourceSets'])
    enabled = set(configuration['enabledNamespaces'])
    kept, excluded = [], []
    for test in tests:
        namespace = test['id'].split(':', 1)[0]
        if test['sourceSet'] not in loaded:
            excluded.append(dict(test, excludedBecause=f'source set {test["sourceSet"]} is not a mod of the {RUN_NAME} run'))
        elif enabled and namespace not in enabled:
            excluded.append(dict(test, excludedBecause=f'namespace {namespace} is not in {configuration["namespaceProperty"]}'))
        else:
            kept.append(test)
    blocking = [text for source_set, text in reasons if source_set in loaded]
    ids = [t['id'] for t in kept]
    blocking += [f'duplicate GameTest identity {d}' for d in sorted({i for i in ids if ids.count(i) > 1})]
    return dict(tests=kept, reasons=blocking, roots=roots, configuration=configuration, excluded=excluded, exemptions=exemptions,
                ignoredReasons=[text for source_set, text in reasons if source_set not in loaded])


def accepted_run(log_path):
    """Enabled namespaces and the passed count of an accepted runGameTestServer log."""
    text = pathlib.Path(log_path).read_text(encoding='utf-8', errors='replace')
    namespaces = re.findall(r'Enabled Gametest Namespaces: \[([^\]]*)\]', text)
    passed = re.findall(r'All (\d+) required tests passed', text)
    if len(namespaces) != 1 or len(passed) != 1:
        raise Refusal(f'accepted GameTest log {log_path} does not record one enabled-namespace set and one passed run')
    return sorted(n.strip() for n in namespaces[0].split(',') if n.strip()), int(passed[0])


# --- the project's own GameTest run configuration --------------------------------------------------------------
# The tests a GameTest run executes are not every @GameTest of the tree: GameTestHooks#registerGametests (NeoForge
# 1.21.1; ForgeGameTestHooks in Forge 1.20.1, the same code) registers the holder classes of the mods the run loads,
# and GameTestRegistry#register keeps a method only when its template namespace is in
# `<neoforge|forge>.enabledGameTestNamespaces` (unset or blank: every namespace). Both come from the build script's
# `gameTestServer` run, the run the accepted baseline executed (runGameTestServer). Anything the evaluator below cannot
# evaluate is refused.

RUN_NAME = 'gameTestServer'
RELEVANT = re.compile(r'\bmods\b|\bsourceSets?\b|\bmodSource\b|enabledGameTestNamespaces|\bloadedMods\b|' + RUN_NAME)


def without_comments(text):
    """The text with comments blanked and string literals kept (mask() blanks both)."""
    out = list(text)
    i, n = 0, len(text)
    while i < n:
        if text.startswith('//', i) or text.startswith('/*', i):
            if text.startswith('//', i):
                end = text.find('\n', i)
                end = n if end < 0 else end
            else:
                end = text.find('*/', i + 2)
                end = n if end < 0 else end + 2
            for k in range(i, end):
                if out[k] != '\n':
                    out[k] = ' '
            i = end
        elif text[i] in '"\'':
            quote = text[i]
            if text.startswith(quote * 3, i):
                end = text.find(quote * 3, i + 3)
                i = n if end < 0 else end + 3
                continue
            j = i + 1
            while j < n and text[j] != quote and text[j] != '\n':
                j += 2 if text[j] == '\\' else 1
            i = j + 1
        else:
            i += 1
    return ''.join(out)


def parse_blocks(text, masked):
    """Every brace block with its header (the text before `{` on that statement), parent and body range."""
    blocks, stack, boundary = [], [], 0
    for i, c in enumerate(masked):
        if c == '{':
            line_start = masked.rfind('\n', 0, i) + 1
            start = max(boundary, line_start)
            if not masked[start:i].strip() and start == line_start and line_start > boundary:
                previous = masked.rfind('\n', 0, line_start - 1) + 1
                start = max(boundary, previous)
            block = dict(header=' '.join(text[start:i].split()), start=i, end=None, parent=stack[-1] if stack else None)
            blocks.append(block)
            stack.append(block)
            boundary = i + 1
        elif c == '}':
            if stack:
                stack.pop()['end'] = i
            boundary = i + 1
        elif c == ';':
            boundary = i + 1
    if stack:
        raise Refusal('unbalanced braces in the build script')
    return blocks


def ancestors(block):
    while block is not None:
        yield block
        block = block['parent']


def gradle_properties(root):
    """gradle.properties of the project and of its parents up to the Gradle root (settings script)."""
    values, directory = {}, root
    while True:
        path = directory / 'gradle.properties'
        if path.is_file():
            for line in path.read_text(encoding='utf-8').splitlines():
                line = line.strip()
                if line and not line.startswith(('#', '!')) and '=' in line:
                    key, value = line.split('=', 1)
                    values.setdefault(key.strip(), value.strip())
        if (directory / 'settings.gradle').is_file() or (directory / 'settings.gradle.kts').is_file() \
                or directory.parent == directory:
            return values
        directory = directory.parent


def evaluate_value(expression, properties):
    """A string from a literal, a Gradle property (mod_id, project.mod_id, property('mod_id'), "${mod_id}") or both."""
    expression = re.sub(r'\s+as\s+String\s*$', '', expression.strip())
    reference = re.fullmatch(r'(?:project\s*\.\s*)?(?:(?:find)?[pP]roperty\s*\(\s*["\'](\w+)["\']\s*\)|(\w+))', expression)
    if reference:
        key = reference.group(1) or reference.group(2)
        if key not in properties:
            raise Refusal(f'Gradle property {key} is not defined in gradle.properties')
        return properties[key]
    literal = re.fullmatch(r'(["\'])(.*)\1', expression)
    if not literal:
        raise Refusal(f'cannot evaluate {expression!r}')
    value = literal.group(2)
    if literal.group(1) == "'":
        return value

    def substitute(match):
        key = match.group(1) or match.group(2)
        if key not in properties:
            raise Refusal(f'Gradle property {key} is not defined in gradle.properties')
        return properties[key]
    value = re.sub(r'\$\{\s*(?:project\s*\.\s*)?(\w+)\s*\}|\$(\w+)', substitute, value)
    if '$' in value:
        raise Refusal(f'cannot evaluate {expression!r}')
    return value


def run_configuration(root):
    scripts = [p for p in (root / 'build.gradle', root / 'build.gradle.kts') if p.is_file()]
    if len(scripts) != 1:
        raise Refusal(f'expected one build script in {root}')
    script = scripts[0]
    text = script.read_text(encoding='utf-8')
    masked = mask(text)
    properties = gradle_properties(root)
    code = without_comments(text)  # plugin ids are string literals, so only comments are removed
    if re.search(r'net\.minecraftforge\.gradle|moddev\.legacyforge|\blegacyForge\s*\{', code):
        platform, key = 'forge', 'forge.enabledGameTestNamespaces'
    elif re.search(r'net\.neoforged\.moddev|net\.neoforged\.gradle\.userdev|\bneoForge\s*\{', code):
        platform, key = 'neoforge', 'neoforge.enabledGameTestNamespaces'
    else:
        raise Refusal(f'{script.name}: no ForgeGradle, NeoGradle or ModDevGradle plugin to read GameTest runs from')
    blocks = parse_blocks(text, masked)

    # Conditional blocks: `if (flag)` where `flag = (root)project.hasProperty("p")` is decided by gradle.properties.
    flags = {m.group(1): m.group(2) in properties for m in re.finditer(
        r'(?:boolean|def|final|var|val)\s+(\w+)\s*=\s*(?:rootProject|project)\s*\.\s*hasProperty\s*\(\s*["\']([\w.]+)["\']\s*\)', text)}
    dropped = set()
    previous = None
    for block in blocks:
        condition = re.fullmatch(r'(?:\}\s*)?(else\s+)?if\s*\((.*)\)', block['header'])
        is_else = re.fullmatch(r'(?:\}\s*)?else', block['header'])
        decided = None
        if condition:
            simple = re.fullmatch(r'\s*(!?)\s*(\w+)\s*', condition.group(2))
            if simple and simple.group(2) in flags:
                decided = flags[simple.group(2)] != bool(simple.group(1))
            elif simple and simple.group(2) in ('true', 'false'):
                decided = (simple.group(2) == 'true') != bool(simple.group(1))
        elif is_else and previous is not None and previous[0]['parent'] is block['parent']:
            decided = None if previous[1] is None else not previous[1]
        if condition or is_else:
            body = masked[block['start']:block['end']]
            if decided is None and RELEVANT.search(text[block['start']:block['end']]):
                raise Refusal(f'{script.name}: cannot evaluate the condition of a block that configures runs or mods: '
                              f'{block["header"]}')
            if decided is False:
                dropped.add(id(block))
            previous = (block, decided)
    live = [b for b in blocks if not any(id(a) in dropped for a in ancestors(b))]
    # The text the live configuration consists of: dropped conditional blocks blanked out.
    chars = list(text)
    for block in blocks:
        if id(block) in dropped:
            for k in range(block['start'], block['end'] + 1):
                if chars[k] != '\n':
                    chars[k] = ' '
    text = ''.join(chars)

    def is_runs(header):
        return re.fullmatch(r'(?:\w+\s*\.\s*)*runs', header) is not None

    runs_containers = {id(b) for b in live if is_runs(b['header'])}
    run_blocks, shared_blocks = [], []
    for block in live:
        header, parent = block['header'], block['parent']
        in_runs = parent is not None and id(parent) in runs_containers
        name = None
        if in_runs:
            named = re.fullmatch(r'(?:register|create|named|maybeCreate)\s*\(\s*["\'](\w+)["\']\s*\)|(\w+)', header)
            if named and (named.group(2) or '') not in ('configureEach', 'all', 'if', 'else'):
                name = named.group(1) or named.group(2)
            elif header in ('configureEach', 'all'):
                shared_blocks.append(block)
        dotted = re.fullmatch(r'(?:\w+\s*\.\s*)*runs\s*\.\s*(?:named\s*\(\s*["\'](\w+)["\']\s*\)|(\w+))', header)
        if dotted:
            if dotted.group(2) in ('configureEach', 'all'):
                shared_blocks.append(block)
            else:
                name = dotted.group(1) or dotted.group(2)
        if name:
            run_blocks.append((name, block))
    game_test_blocks = [b for n, b in run_blocks if n == RUN_NAME]
    typed = {n for n, b in run_blocks if re.search(r'\btype\s*=?\s*\(?\s*["\']gameTestServer["\']|\bgameTestServer\s*\(\s*\)',
                                                   text[b['start']:b['end']])}
    if not game_test_blocks:
        raise Refusal(f'{script.name}: no `{RUN_NAME}` run, so the build declares no GameTest run of these tests')
    if typed - {RUN_NAME}:
        raise Refusal(f'{script.name}: other GameTest-typed runs {sorted(typed - {RUN_NAME})}; which one ran is not decided')

    def inside(block, containers):
        return any(id(a) in {id(c) for c in containers} for a in ancestors(block))

    # enabledGameTestNamespaces: every occurrence must be a supported property call in the GameTest run or a shared block.
    values = {}
    for occurrence in re.finditer(r'(?:neo)?forge\.enabledGameTestNamespaces', text):
        owner = next((b for b in reversed(live) if b['start'] < occurrence.start() < (b['end'] or 0)), None)
        # The statement around the occurrence: delimited by `{`, `}`, `;` or a line end outside string literals.
        line_start = max(masked.rfind(c, 0, occurrence.start()) for c in '\n{};') + 1
        ends = [e for e in (masked.find(c, occurrence.end()) for c in '\n};') if e >= 0]
        line = text[line_start:min(ends) if ends else len(text)].strip()
        call = re.fullmatch(r'(?:property|systemProperty)\s*\(?\s*["\']((?:neo)?forge\.enabledGameTestNamespaces)["\']\s*,\s*(.+?)\s*\)?',
                            line)
        scope = 'gametest' if owner is not None and inside(owner, game_test_blocks) else \
            'shared' if owner is not None and inside(owner, shared_blocks) else \
            'other-run' if owner is not None and any(inside(owner, [b]) for n, b in run_blocks if n != RUN_NAME) else None
        if scope is None or call is None:
            raise Refusal(f'{script.name}: cannot evaluate this enabledGameTestNamespaces setting: {line}')
        if scope == 'other-run' or call.group(1) != key:
            continue  # another run's setting, or the other platform's property, which this runtime never reads
        values.setdefault(scope, set()).add(evaluate_value(call.group(2), properties))
    if any(len(v) > 1 for v in values.values()) or ('gametest' in values and 'shared' in values
                                                     and values['gametest'] != values['shared']):
        raise Refusal(f'{script.name}: conflicting {key} values {values}')
    chosen = next(iter(values.get('gametest') or values.get('shared') or {''}))
    namespaces = sorted({n.strip() for n in chosen.split(',') if n.strip()})

    # Loaded mod source sets.
    def source_sets(block):
        body = text[block['start']:block['end']]
        foreign = re.findall(r'project\s*\(\s*["\'][^"\']+["\']\s*\)\s*\.\s*sourceSets', body)
        if foreign:
            raise Refusal(f'{script.name}: the GameTest run loads mod sources of another Gradle project')
        reference = r'\b(?:source|sourceSet|modSource|sources)\b\s*\(?\s*(?:project\s*\.\s*)?sourceSets\s*'
        found = re.findall(reference + r'\.\s*(?!getByName\b|named\b)(\w+)', body)
        found += re.findall(reference + r'(?:\.\s*(?:getByName|named)\s*\(\s*|\[\s*)["\'](\w+)["\']', body)
        return found
    if platform == 'forge' and re.search(r'net\.minecraftforge\.gradle', text):
        # ForgeGradle: mods are declared per run (in the run or in configureEach).
        mod_blocks = [b for b in live if b['header'] == 'mods' and (inside(b, game_test_blocks) or inside(b, shared_blocks))]
        mod_sources = sorted({s for b in mod_blocks for s in source_sets(b)})
        mechanism = 'ForgeGradle per-run mods'
    else:
        # ModDevGradle and NeoGradle: one global mods container; a run loads all of them unless loadedMods says otherwise.
        mod_blocks = [b for b in live if b['header'] == 'mods' and not inside(b, [rb for _, rb in run_blocks] + shared_blocks)]
        mod_sources = sorted({s for b in mod_blocks for s in source_sets(b)})
        neo_gradle = sorted({s for b in game_test_blocks + shared_blocks for s in re.findall(
            r'\bmodSource\s*\(?\s*(?:project\s*\.\s*)?sourceSets\s*\.\s*(\w+)', text[b['start']:b['end']])})
        mod_sources = sorted(set(mod_sources) | set(neo_gradle))
        mechanism = 'ModDevGradle/NeoGradle mods'
        for occurrence in re.finditer(r'\bloadedMods\b', masked):
            owner = next((b for b in reversed(live) if b['start'] < occurrence.start() < (b['end'] or 0)), None)
            line_start = text.rfind('\n', 0, occurrence.start()) + 1
            line = text[line_start:text.find('\n', occurrence.start())].split('//')[0]
            if owner is not None and any(inside(owner, [b]) for n, b in run_blocks if n != RUN_NAME):
                continue
            if re.search(r'\bif\s*\(\s*\w+\s*\.\s*name\s*!=\s*["\']' + RUN_NAME + r'["\']\s*\)', line):
                continue
            raise Refusal(f'{script.name}: cannot evaluate the loadedMods of the GameTest run: {line.strip()}')
    if not mod_sources:
        raise Refusal(f'{script.name}: the GameTest run loads no mod source set of this project')
    return dict(buildScript=script.name, platform=platform, run=RUN_NAME, mechanism=mechanism, namespaceProperty=key,
                enabledNamespaces=namespaces, loadedSourceSets=mod_sources)


def main(argv):
    root = pathlib.Path(argv[1]).resolve()
    output = pathlib.Path(argv[2])
    options = dict(zip(argv[3::2], argv[4::2]))
    if set(options) - {'--accepted-log', '--accepted-source-root'} or ('--accepted-source-root' in options
                                                                         and '--accepted-log' not in options):
        raise SystemExit('expected [--accepted-log <log> [--accepted-source-root <tree>]]')
    configuration, excluded, ignored, accepted, exemptions = None, [], [], None, []
    try:
        derived = required_tests(root)
        tests, reasons, roots = derived['tests'], derived['reasons'], derived['roots']
        configuration, excluded, ignored = derived['configuration'], derived['excluded'], derived.get('ignoredReasons', [])
        exemptions = derived['exemptions']
        if '--accepted-log' in options and not reasons:
            namespaces, passed = accepted_run(options['--accepted-log'])
            accepted = dict(log=str(pathlib.Path(options['--accepted-log']).resolve()), enabledNamespaces=namespaces,
                            passedCount=passed)
            if '--accepted-source-root' in options:
                accepted_root = pathlib.Path(options['--accepted-source-root']).resolve()
                baseline = required_tests(accepted_root)
                if baseline['reasons']:
                    raise Refusal('the accepted tree is not enumerable: ' + '; '.join(baseline['reasons'][:3]))
                baseline_ids = {t['id']: t for t in baseline['tests']}
                logged = (baseline['configuration'] or {}).get('enabledNamespaces', [])
                if baseline['configuration'] is not None and logged != namespaces:
                    raise Refusal(f'accepted tree enables {logged}, the accepted run logged {namespaces}')
                if len(baseline_ids) != passed:
                    raise Refusal(f'the accepted tree derives {len(baseline_ids)} tests, the accepted run passed {passed}')
                missing = sorted(t['id'] for t in tests if t['id'] not in baseline_ids)
                if missing:
                    raise Refusal(f'tests the accepted run did not have: {missing[:5]}')
                extra = [t for i, t in sorted(baseline_ids.items()) if i not in {x['id'] for x in tests}]
                upstream_extra = [t['id'] for t in extra if (root / t['file']).exists()]
                if upstream_extra:
                    raise Refusal(f'the accepted run had upstream tests this derivation drops: {upstream_extra[:5]}')
                accepted.update(acceptedSourceRoot=str(accepted_root), acceptedTreeCount=len(baseline_ids),
                                conversionAddedTests=[dict(id=t['id'], file=t['file']) for t in extra])
            elif len(tests) != passed:
                raise Refusal(f'derived {len(tests)} tests, the accepted run passed {passed}')
            accepted['matches'] = True
    except Refusal as refusal:
        tests, reasons, roots = [], [str(refusal)], []
    document = {
        'schemaVersion': 2,
        'rule': '1.21.1 GameTestHooks#registerGametests + GameTestRegistry#register/turnMethodIntoTestFunction over the '
                'gameTestServer run\'s loaded mods and enabled namespaces',
        'sourceRoot': str(root),
        'sourceSets': roots,
        'runConfiguration': configuration,
        'requiredSourceSets': ([f'src/{s}' for s in configuration['loadedSourceSets']] if configuration else roots),
        'excludedTests': [] if reasons else sorted(excluded, key=lambda t: t['id']),
        'ignoredReasonsOutsideTheRun': ignored,
        # Sources that mention GameTest machinery but are proven not to add, remove or filter registered tests.
        'exemptions': exemptions,
        'acceptedRun': accepted,
        'refused': bool(reasons),
        'reasons': reasons,
        # A refused tree has no partial expected set.
        'tests': [] if reasons else sorted((t for t in tests if not t['manualOnly']), key=lambda t: t['id']),
        'manualOnlyTests': [] if reasons else sorted((t for t in tests if t['manualOnly']), key=lambda t: t['id']),
    }
    output.write_text(json.dumps(document, indent=2) + '\n', encoding='utf-8')
    return 2 if reasons else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
