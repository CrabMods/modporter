"""Derive a mod's registered item ids statically from its Java source.

Rule (modporter.registered-items.v1): every item id is a compile-time constant name passed to a
DeferredRegister for items (DeferredRegister.create(<ITEM registry>, ns) or DeferredRegister.createItems(ns))
through register/registerItem/registerSimpleItem/registerSimpleBlockItem, directly or through a same-class
wrapper whose name parameter reaches that call, or to a Registrate item (`item("name", ...)`, a `block("name", ...)`
chain that adds `.item(...)`/`.simpleItem()`, or an `object("name")` chain: item, block item, spawn egg; see
registrate_object_items). A chain's transform(...) counts only when it provably registers no item. Anything that registers
items another way, or a name that is not a
source constant, is refused: the expected-content manifest must never guess.

A module with no item register, Registrate or direct registry call yields a zero-item proof
(modporter.no-item-registrations.v1) only when none of ZERO_ITEM_MECHANISMS appears, every DeferredRegister is on a
recognised non-item registry, every item registry use is a read and no other JVM source sits beside the Java scan; the
document then has noItemRegistrations=true, no ids and every scanned file as evidence. A refused document still lists the
registrations proven before the refusal (provableSubsetItemIds/-Files): a subset for cross-checks, never a manifest.

Usage:
  python -B source_registrations.py <source-root> <mod-id> <output.json> [--module <dir>] [--source-set <name>]
                                    [--files <relative path> ...]
Without --files every Java file of [<module>/]src/<source set, default main>/java is scanned; with --files only the listed files are read (used to
re-derive the result from the exact pinned files a manifest records). Exit 0 writes the ids; exit 2 a refusal.
"""
import json
from pathlib import Path
import re
import sys

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
from upstream_gametests import balanced, mask, split_top  # noqa: E402

RULE = 'modporter.registered-items.v1'
ITEM_REGISTRIES = ('Registries.ITEM', 'BuiltInRegistries.ITEM', 'ForgeRegistries.ITEMS')
# Library facts the derivation relies on, each read from the library itself (source or bytecode).
CONTRACTS = {
    'deferred-holder-id': dict(
        rule='<holder>.getId().getPath() of a holder returned by DeferredRegister.register(name, ...) is name',
        evidence=['net.minecraftforge:forge:1.20.1-47.1.33 sources sha256 610925fc49c74a2740d8883fee82adea80dd7481cc079218ef409297cf048a73: '
                  'DeferredRegister.register(String name, Supplier) keys the RegistryObject with new ResourceLocation(modid, name); '
                  'RegistryObject.getId() returns that key',
                  'NeoForge 21.1 sources (neoform output jar sha256 30e50e8cc4969b9c7a2033b1cfef683035c6d7c6d9450d5c93dff1b61eeca7c6): '
                  'DeferredRegister.register keys the DeferredHolder with ResourceLocation.fromNamespaceAndPath(namespace, name); '
                  'DeferredHolder.getId() returns key.location()']),
    'enum-key-mapper': dict(
        rule='ItemRegistryUtil.mapOfKeys(E.class, mapper) applies mapper to every constant of enum E',
        evidence=['cn.mcmod_mmf.mysterious_mountain_lib:MMLib:1.5.18-1.20.1 jar sha256 a13d02c2eb5e252fb2bae2f2ca4b7bb4ed8fd504fb54ec9bbf64f6b74cfa2eea: '
                  'mapOfKeys(Class, Function) delegates with predicate lambda$mapOfKeys$0 (iconst_1; ireturn) to a stream over '
                  'Class.getEnumConstants() collected by Collectors.toMap(identity, mapper)',
                  'MMLib 1.3.16 (1.21.1) source cn/mcmod_mmf/mmlib/registry/ItemRegistryUtil.java: mapOfKeys(enumClass, key -> true, valueMapper)']),
    'builder-name': dict(
        rule='cn.mcmod_mmf.mmlib.item.info.FoodInfo.getName() returns the argument of Builder.name(String) in FoodInfo.builder()...build()',
        evidence=['MMLib 1.5.18-1.20.1 jar: FoodInfo(Builder) copies Builder.name into field name; getName() returns it; '
                  'Builder.name(String) stores its argument',
                  'MMLib 1.3.16 source cn/mcmod_mmf/mmlib/item/info/FoodInfo.java: this.name = builder.name']),
}
CONTRACTS['resource-location-path'] = dict(
    rule='new ResourceLocation(ns, path) and ResourceLocation.fromNamespaceAndPath(ns, path) have getPath() == path',
    evidence=['Minecraft 1.20.1 / 1.21.1 ResourceLocation stores the path argument and getPath() returns it (vanilla sources in the '
              'neoform output jar sha256 30e50e8cc4969b9c7a2033b1cfef683035c6d7c6d9450d5c93dff1b61eeca7c6)'])
_REGISTRATE_SOURCE = ('Registrate MC1.21-1.3.0+67 (tterrag1098/Registrate 1.21/dev 1304409dd4d8ba9b4d25a76e3eb0c7e128bf140e) '
                      'source com/tterrag/registrate/')
CONTRACTS['registrate-object-name'] = dict(
    rule='<registrate>.object(name) makes name the current name, and a builder started without a name argument '
         '(item(factory), block(factory), entity(factory, category), fluid(...), blockEntity(...), menu(...), simple(...)) '
         'registers under it',
    evidence=[_REGISTRATE_SOURCE + 'AbstractRegistrate.java:784-785 object(String) assigns currentName and returns the '
              'registrate; the name-less builder overloads call their named overloads with currentName() (AbstractRegistrate.java:1008-1185: '
              'simple, generic, item, block, entity, blockEntity, fluid)'])
CONTRACTS['registrate-block-item'] = dict(
    rule='BlockBuilder#item() / item(factory) / simpleItem() register a BlockItem under the block builder\'s name',
    evidence=[_REGISTRATE_SOURCE + 'builders/BlockBuilder.java:182-208 (getOwner().item(this, getName(), ...))'])
CONTRACTS['registrate-spawn-egg'] = dict(
    rule='EntityBuilder#spawnEgg(..) / defaultSpawnEgg(..) register the item <name>_spawn_egg; an entity chain without them '
         'registers no item',
    evidence=[_REGISTRATE_SOURCE + 'builders/EntityBuilder.java:213-235 (getOwner().item(this, getName() + "_spawn_egg", ...))'])
CONTRACTS['registrate-fluid-no-bucket'] = dict(
    rule='FluidBuilder#noBucket() sets defaultBucket = false, so the fluid registers no bucket item',
    evidence=[_REGISTRATE_SOURCE + 'builders/FluidBuilder.java:509-515 (noBucket), 610-612 (bucket().register() only when '
              'defaultBucket == TRUE), 480-503 (bucket() registers <name>_bucket)'])
CONTRACTS['registrate-make-registry'] = dict(
    rule='<registrate>.makeRegistry(name, builder) creates a custom registry key and registers no item',
    evidence=[_REGISTRATE_SOURCE + 'AbstractRegistrate.java:961-965 makeRegistry: ResourceKey.createRegistryKey(...) plus a '
              'NewRegistryEvent listener registering that new registry'])
# Registrate builder calls that register an item; every other builder call of an object(...) chain registers none.
REGISTRATE_ITEM_CALLS = {'item', 'simpleItem', 'spawnEgg', 'defaultSpawnEgg', 'bucket', 'defaultBucket'}
REGISTRATE_NON_ITEM_STARTERS = {'blockEntity', 'menu', 'defaultCreativeTab', 'simple', 'generic'}
ENUM_MAPPERS = {('ItemRegistryUtil', 'mapOfKeys', 2): 'cn.mcmod_mmf.mmlib.registry.ItemRegistryUtil'}
BUILDER_GETTERS = {('cn.mcmod_mmf.mmlib.item.info.FoodInfo', 'getName'): ('builder', 'name', 'build')}
REGISTER_METHODS = {'register', 'registerItem', 'registerSimpleItem', 'registerSimpleBlockItem'}
# Zero-item proof (noItemRegistrations): a scanned module registers no items only if none of these mechanisms
# appears in it and every use of an item registry is a read.
ITEM_REGISTRY_SYMBOL = re.compile(r'\b(?:BuiltInRegistries\s*\.\s*ITEM|Registries\s*\.\s*ITEM|ForgeRegistries\s*\.\s*Keys\s*\.\s*ITEMS'
                                  r'|ForgeRegistries\s*\.\s*ITEMS|Registry\s*\.\s*ITEM)\b')
REGISTRY_READ_METHODS = {'get', 'getValue', 'getKey', 'getKeys', 'keySet', 'containsKey', 'containsValue', 'getOptional',
                         'getHolder', 'getHolderOrThrow', 'getId', 'byId', 'entrySet', 'stream', 'iterator', 'holders',
                         'tags', 'getTag', 'getTagNames', 'getTagOrEmpty', 'wrapAsHolder', 'asLookup', 'listElements',
                         'getResourceKey', 'getDefaultKey', 'size', 'getValues', 'getEntries', 'forEach', 'isEmpty',
                         'getRegistryName', 'getRegistryKey', 'getDelegate', 'getDelegateOrThrow', 'getRandom', 'location'}
REGISTRY_KEY_READERS = re.compile(r'(?:\bTagKey\s*\.\s*create|\bResourceKey\s*\.\s*create|\.\s*(?:registryOrThrow|registry|lookupOrThrow|lookup))'
                                  r'\s*\(\s*$')
NON_ITEM_REGISTRY = re.compile(r'(?:Registries|BuiltInRegistries|ForgeRegistries(?:\s*\.\s*Keys)?|NeoForgeRegistries(?:\s*\.\s*Keys)?)'
                               r'\s*\.\s*(?!ITEMS?\b)[A-Z][A-Z0-9_]*')
ZERO_ITEM_MECHANISMS = [
    ('registrate', 'a Registrate instance or its item/block chains', re.compile(r'\bRegistrate\b|\bREGISTRATE\b')),
    ('register-event', 'RegisterEvent, RegistryEvent.Register or NewRegistryEvent handlers',
     re.compile(r'\b(?:RegisterEvent|RegistryEvent|NewRegistryEvent)\b')),
    ('deferred-item', 'DeferredItem holders, DeferredRegister.Items or DeferredRegister.createItems',
     re.compile(r'\bDeferredItem\b|\bDeferredRegister\s*\.\s*(?:Items|createItems)\b')),
    ('vanilla-item-helper', 'Items.registerItem / Items.registerBlock', re.compile(r'\bItems\s*\.\s*register\w*\s*\(')),
    ('static-registry-import', 'a static import of an item registry symbol',
     re.compile(r'\bimport\s+static\s+[\w.]*\b(?:Registries|ForgeRegistries(?:\s*\.\s*Keys)?)\s*\.\s*(?:ITEMS?|\*)\s*;')),
]
OTHER_JVM_SOURCES = ('.kt', '.kts', '.scala', '.groovy', '.clj')
REGISTRATE_READS = {'getModid', 'get', 'getAll', 'getOptional', 'isRegistered', 'addDataGenerator', 'addRawLang', 'addLang',
                    'setDataGenerator', 'getDataGenerator', 'registerEventListeners', 'defaultCreativeTab', 'setCreativeTab'}
READ_ONLY_METHODS = {'getEntries', 'getNamespace', 'getRegistryName', 'getRegistryKey', 'getRegistry', 'addAlias'}
IDENTIFIER_PATH = re.compile(r'[a-z0-9/._-]+')


class Refusal(Exception):
    pass


class JavaFile:
    def __init__(self, relative, text):
        self.relative = relative
        self.text = text
        self.masked = mask(text)
        package = re.search(r'\bpackage\s+([\w.]+)\s*;', self.masked)
        self.package = package.group(1) if package else ''
        top = re.search(r'\b(?:class|interface|enum|record)\s+([A-Za-z_$][\w$]*)', self.masked)
        self.simple = top.group(1) if top else Path(relative).stem
        self.qualified = f'{self.package}.{self.simple}' if self.package else self.simple
        self.static_imports = re.findall(r'\bimport\s+static\s+([\w.]+)\s*;', self.masked)
        self.braces = []
        stack = []
        for index, char in enumerate(self.masked):
            if char == '{':
                stack.append(index)
            elif char == '}' and stack:
                self.braces.append((stack.pop(), index))

    def line(self, position):
        return self.masked.count('\n', 0, position) + 1

    def where(self, position):
        return f'{self.relative}:{self.line(position)}'

    def enclosing_method(self, position):
        """(name, parameter names, body start) of the innermost method body around position."""
        for start, end in sorted((b for b in self.braces if b[0] < position < b[1]), key=lambda b: -b[0]):
            header = self.masked[max(0, start - 400):start]
            method = re.search(r'([A-Za-z_$][\w$]*)\s*\(([^()]*)\)\s*(?:throws\s+[\w.,\s]+)?\s*$', header)
            if method and method.group(1) not in {'if', 'for', 'while', 'switch', 'catch', 'synchronized', 'try'} \
                    and not re.search(r'(?:->|new\s+[\w.<>]+)\s*$', header[:method.start()].rstrip()):
                parameters = parameter_names(method.group(2))
                return method.group(1), parameters, start
        return None


def parameter_names(text):
    """Names of a parameter list, splitting only at top-level commas (generic arguments contain commas)."""
    names, depth, current = [], 0, ''
    for char in text + ',':
        if char in '<([':
            depth += 1
        elif char in '>)]':
            depth -= 1
        if char == ',' and depth == 0:
            if current.strip():
                names.append(re.sub(r'\[\s*\]', '', current.strip()).split()[-1].lstrip('.'))
            current = ''
        else:
            current += char
    return names


class Source:
    def __init__(self, root, files):
        self.root = root
        self.files = [JavaFile(name, (root / name).read_text(encoding='utf-8')) for name in files]
        self.by_simple = {}
        for java in self.files:
            self.by_simple.setdefault(java.simple, []).append(java)
        self.used = set()

    def constant(self, java, expression, seen=None):
        seen = set() if seen is None else seen
        expression = expression.strip()
        parts = split_top(expression, '+')
        if len(parts) > 1:
            return ''.join(str(self.constant(java, expression[a:b], seen)) for a, b in parts)
        if expression.startswith('(') and expression.endswith(')'):
            return self.constant(java, expression[1:-1], seen)
        if len(expression) >= 2 and expression[0] == '"' and expression[-1] == '"':
            return bytes(expression[1:-1], 'utf-8').decode('unicode_escape')
        reference = re.fullmatch(r'(?:([\w.]+)\.)?([A-Za-z_$][\w$]*)', expression)
        if not reference:
            raise Refusal(f'{java.relative}: name {expression!r} is not a source constant')
        owner, name = reference.group(1), reference.group(2)
        candidates = []
        if owner is None:
            candidates.append(java)
            for imported in java.static_imports:
                if imported.endswith('.' + name) or imported.endswith('.*'):
                    owner_name = imported.rsplit('.', 1)[0] if imported.endswith('.*') else imported.rsplit('.', 2)[-2]
                    candidates += self.by_simple.get(owner_name.rsplit('.', 1)[-1], [])
        else:
            candidates = [f for f in self.by_simple.get(owner.rsplit('.', 1)[-1], [])
                          if '.' not in owner or f.qualified == owner]
        for candidate in candidates:
            declaration = re.search(r'\bstatic\s+final\s+String\s+' + re.escape(name) + r'\s*=|\bfinal\s+static\s+String\s+'
                                    + re.escape(name) + r'\s*=', candidate.masked)
            if declaration:
                key = (candidate.relative, name)
                if key in seen:
                    raise Refusal(f'cyclic constant {name}')
                seen.add(key)
                end = candidate.masked.find(';', declaration.end())
                self.used.add(candidate.relative)
                return self.constant(candidate, candidate.text[declaration.end():end], seen)
        raise Refusal(f'{java.where(0)}: {expression} is not a static final String of the scanned source')


def chain_calls(masked, start):
    """Method calls at the top level of a fluent chain from start to the end of its statement: [(name, position)]."""
    calls, index = [], start
    while index < len(masked):
        match = re.compile(r'\s*\.\s*([A-Za-z_$][\w$]*)\s*(?:<[^<>()]*>\s*)?\(').match(masked, index)
        if not match:
            break
        calls.append((match.group(1), match.start(1)))
        index = balanced(masked, match.end() - 1, '(', ')') + 1
    return calls


def arguments(java, open_paren):
    close = balanced(java.masked, open_paren, '(', ')')
    inner = java.masked[open_paren + 1:close]
    return [(open_paren + 1 + a, open_paren + 1 + b) for a, b in split_top(inner)] if inner.strip() else [], close


JAVA_CALL_KEYWORDS = {'if', 'for', 'while', 'switch', 'catch', 'synchronized', 'return', 'new', 'super', 'this', 'throw', 'assert'}


def transform_registers_no_item(java, receiver, position):
    """A Registrate chain's `.transform(Owner::method)` registers no item when the method is the one static method of that
    name in this class and its body calls none of REGISTRATE_ITEM_CALLS, reaches no Registrate (receiver, getOwner) and
    calls no unqualified method (another helper could register). Anything else keeps the chain refused."""
    refusal = Refusal(f'{java.where(position)}: Registrate chain uses transform(); its items are not statically enumerable')
    open_paren = java.masked.index('(', position)
    args, _ = arguments(java, open_paren)
    if len(args) != 1:
        raise refusal
    target = re.fullmatch(r'\s*(?:([A-Za-z_$][\w$]*)|this)\s*::\s*([A-Za-z_$][\w$]*)\s*', java.masked[args[0][0]:args[0][1]])
    if not target or target.group(1) not in (None, java.simple):
        raise refusal
    name = target.group(2)
    declarations = [m for m in re.finditer(r'\bstatic\b[^;{}=()]*?\b' + re.escape(name) + r'\s*\(', java.masked)]
    if len(declarations) != 1 or len(re.findall(r'(?<![\w$.])' + re.escape(name) + r'\s*\(', java.masked)) != 1:
        raise refusal
    close = balanced(java.masked, declarations[0].end() - 1, '(', ')')
    body_open = re.compile(r'\s*(?:throws[^{;]*)?\{').match(java.masked, close + 1)
    if not body_open:
        raise refusal
    body = java.masked[body_open.end():balanced(java.masked, body_open.end() - 1, '{', '}')]
    if re.search(r'\.\s*(?:' + '|'.join(sorted(REGISTRATE_ITEM_CALLS)) + r')\s*(?:<[^<>()]*>\s*)?\(', body) or \
            re.search(r'\b(?:getOwner|transform)\s*\(|\bRegistrate\b|(?<![\w$.])' + re.escape(receiver) + r'\b', body):
        raise refusal
    if any(m.group(1) not in JAVA_CALL_KEYWORDS for m in re.finditer(r'(?<![\w$.])([A-Za-z_$][\w$]*)\s*\(', body)):
        raise refusal


def registrate_object_items(source, java, receiver, open_paren, used_contracts):
    """Item ids of `<registrate>.object(name).<builder>(...)...` (contracts registrate-object-name, -block-item, -spawn-egg,
    -fluid-no-bucket): item(...) registers name; block(...) registers name with item()/simpleItem(); entity(...) registers
    name_spawn_egg with spawnEgg()/defaultSpawnEgg(); fluid(...) only with noBucket(); blockEntity, menu, creative tab and
    simple/generic entries of a non-item registry register none. A transform must provably register none."""
    where = java.where(open_paren)
    args, close = arguments(java, open_paren)
    if len(args) != 1:
        raise Refusal(f'{where}: Registrate {receiver}.object(...) does not take one name')
    name = source.constant(java, java.text[args[0][0]:args[0][1]].strip())
    calls = chain_calls(java.masked, close + 1)
    if not calls:
        raise Refusal(f'{where}: Registrate {receiver}.object(...) is not followed by a builder')
    for call_name, position in calls:
        if call_name == 'transform':
            transform_registers_no_item(java, receiver, position)
    starter, rest = calls[0][0], [n for n, _ in calls[1:]]
    producers = REGISTRATE_ITEM_CALLS & set(rest)
    used_contracts.add('registrate-object-name')
    if starter == 'item':
        return [name]
    if starter == 'block':
        if producers - {'item', 'simpleItem'}:
            raise Refusal(f'{where}: Registrate block chain {name} calls {sorted(producers)}')
        if producers:
            used_contracts.add('registrate-block-item')
            return [name]
        return []
    if starter == 'entity':
        if producers - {'spawnEgg', 'defaultSpawnEgg'}:
            raise Refusal(f'{where}: Registrate entity chain {name} calls {sorted(producers)}')
        if producers:
            used_contracts.add('registrate-spawn-egg')
            return [name + '_spawn_egg']
        return []
    if starter == 'fluid':
        if producers or 'noBucket' not in rest:
            raise Refusal(f'{where}: Registrate fluid chain {name} may register a bucket item')
        used_contracts.add('registrate-fluid-no-bucket')
        return []
    if starter in REGISTRATE_NON_ITEM_STARTERS:
        if producers:
            raise Refusal(f'{where}: Registrate {starter} chain {name} calls {sorted(producers)}')
        if starter in ('simple', 'generic'):
            first = calls[0][1]
            starter_args, _ = arguments(java, java.masked.index('(', first))
            registry = java.masked[starter_args[0][0]:starter_args[0][1]] if starter_args else ''
            if not starter_args or ITEM_REGISTRY_SYMBOL.search(registry) or not re.fullmatch(r'\s*[A-Za-z_$][\w$.]*\s*', registry):
                raise Refusal(f'{where}: Registrate {starter} entry {name} names no provable non-item registry')
            if not NON_ITEM_REGISTRY.search(registry) and not re.search(
                    r'\bResourceKey\s*<\s*Registry\s*<[^;]*?\b' + re.escape(registry.strip()) + r'\s*=\s*\w+\s*\.\s*makeRegistry\s*\(', java.masked):
                raise Refusal(f'{where}: Registrate {starter} entry {name} names no provable non-item registry')
        return []
    raise Refusal(f'{where}: Registrate {receiver}.object({name}).{starter}(...) is not statically enumerable')


def block_item_callback_sites(java, item_register, mod_id, all_registers):
    """Prove a subset, never a complete manifest, through a block-holder callback.

    The caller supplies a literal path to a two-argument wrapper. Its three-argument
    delegate registers the block under that path and invokes an item factory on the
    resulting holder. Trace both method references and expression lambdas; leave
    any extra call paths to the required runtime inventory.
    """
    if ".getPath" not in java.masked or "DeferredHolder" not in java.masked:
        return
    methods = {}
    end_by_start = dict(java.braces)
    classes = [(m.group(1), m.end() - 1, end_by_start.get(m.end() - 1, -1))
               for m in re.finditer(r'\bclass\s+(\w+)\s*\{', java.masked)]

    def owner(pos):
        containing = [(start, name) for name, start, end in classes if start < pos < end]
        return max(containing)[1] if containing else None

    for m in re.finditer(r'\bprivate\s+static\s+DeferredHolder\s*<\s*(Block|Item)\s*,\s*\1\s*>\s+'
                         r'(\w+)\s*\(([^(){};]*)\)\s*\{', java.masked):
        start = m.end() - 1
        if start not in end_by_start:
            continue
        params = parameter_names(m.group(3))
        body = re.sub(r'\s+', '', java.masked[start + 1:end_by_start[start]])
        key = (owner(start), m.group(2), len(params))
        methods[key] = None if key in methods else (m.group(1), params, body)

    def register_item(cls, name):
        method = methods.get((cls, name, 2))
        if not method or method[0] != 'Item':
            return False
        path, supplier = method[1]
        call = re.escape(f'{item_register}.register({path},{supplier})')
        return re.fullmatch(r'return' + call + r';', method[2]) or re.fullmatch(
            r'(?:final)?DeferredHolder<Item,Item>(\w+)=' + call + r';(?:\w+\.add\(\1\);)?return\1;', method[2])

    def callback(raw):
        ref = re.fullmatch(r'(\w+)::(\w+)', raw)
        if ref:
            cls, name = ref.groups()
            method = methods.get((cls, name, 1))
            if not method or method[0] != 'Item':
                return False
            block = method[1][0]
            match = re.fullmatch(r'return(\w+)\(' + re.escape(block) + r'\.getId\(\)\.getPath\(\),\(\)->new.+\);', method[2])
            return match and register_item(cls, match[1])
        expr = re.fullmatch(r'(\w+)->(\w+)\.(\w+)\(\1\.getId\(\)\.getPath\(\),\(\)->new[^;]+\)', raw)
        return expr and register_item(expr[2], expr[3])

    def paired(cls, name):
        short = methods.get((cls, name, 2))
        if not short or short[0] != 'Block':
            return False
        path, supplier = short[1]
        wrapper = re.fullmatch(r'return(\w+)\(' + re.escape(path + ',' + supplier + ',') + r'(.+)\);', short[2])
        if not wrapper or not callback(wrapper[2]):
            return False
        long = methods.get((cls, wrapper[1], 3))
        if not long or long[0] != 'Block':
            return False
        path, supplier, factory = long[1]
        relay = re.fullmatch(r'(?:final)?DeferredHolder<Block,Block>(\w+)=(\w+)\.register\(' +
                             re.escape(path + ',' + supplier) + r'\);(?:final)?DeferredHolder<Item,Item>\w+=' +
                             re.escape(factory) + r'\.apply\(\1\);return\1;', long[2])
        return relay and all_registers.get((java.relative, relay[2])) == mod_id and re.search(
            r'\bDeferredRegister\.Blocks\s+' + re.escape(relay[2]) + r'\s*=\s*DeferredRegister\.createBlocks\s*\(', java.masked)

    for field in re.finditer(r'\bstatic\s+final\s+DeferredHolder\s*<\s*Block\s*,\s*Block\s*>\s+\w+\s*=\s*(\w+)\s*\(', java.masked):
        if not paired(owner(field.start()), field[1]):
            continue
        args, close = arguments(java, field.end() - 1)
        if len(args) != 2 or not re.match(r'\s*;', java.masked[close + 1:]):
            continue
        path = java.text[slice(*args[0])].strip()
        if re.fullmatch(r'"[a-z0-9/._-]+"', path):
            yield path[1:-1], field.start()


def derive(root, mod_id, files):
    source = Source(root, files)
    ids, reasons, registers = {}, [], []

    used_contracts = set()

    def add(item_id, java, position):
        if not IDENTIFIER_PATH.fullmatch(item_id):
            raise Refusal(f'{java.where(position)}: {item_id!r} is not an identifier path')
        ids.setdefault(f'{mod_id}:{item_id}', java.where(position))
        source.used.add(java.relative)

    # Every DeferredRegister field of the source (any registry) with its constant namespace, if it has one.
    all_registers = {}
    for java in source.files:
        for match in re.finditer(r'\bDeferredRegister\s*\.\s*create\w*\s*\(', java.masked):
            field = re.search(r'([A-Za-z_$][\w$]*)\s*=\s*$', java.masked[max(0, match.start() - 200):match.start()])
            args, _ = arguments(java, match.end() - 1)
            if not field or not args:
                continue
            try:
                all_registers[(java.relative, field.group(1))] = source.constant(java, java.text[args[-1][0]:args[-1][1]])
            except Refusal:
                all_registers[(java.relative, field.group(1))] = None

    def owners(java, owner, name):
        if owner is not None:
            return [f for f in source.by_simple.get(owner.rsplit('.', 1)[-1], []) if '.' not in owner or f.qualified == owner]
        found = [java]
        for imported in java.static_imports:
            if imported.endswith('.' + name) or imported.endswith('.*'):
                owner_name = imported.rsplit('.', 1)[0] if imported.endswith('.*') else imported.rsplit('.', 2)[-2]
                found += source.by_simple.get(owner_name.rsplit('.', 1)[-1], [])
        return found

    def holder_path(java, text):
        """Path of a holder field initialised exactly by <DeferredRegister>.register(<constant>, ...) in this mod's namespace."""
        reference = re.fullmatch(r'(?:([\w.]+)\.)?([A-Za-z_$][\w$]*)', text.strip())
        if not reference:
            raise Refusal(f'{java.where(0)}: holder {text} is not a field reference')
        for candidate in owners(java, reference.group(1), reference.group(2)):
            declaration = re.search(r'\bstatic\s+final\s+[^=;(){}]+?\s' + re.escape(reference.group(2)) + r'\s*=\s*', candidate.masked)
            if not declaration:
                continue
            initializer = re.match(r'(?:([\w.]+)\s*\.\s*)?([A-Za-z_$][\w$]*)\s*\.\s*register\s*\(', candidate.masked[declaration.end():])
            if not initializer:
                raise Refusal(f'{candidate.where(declaration.start())}: holder {text} is not initialised by DeferredRegister.register')
            register_files = owners(candidate, initializer.group(1), initializer.group(2))
            namespaces = [all_registers[(f.relative, initializer.group(2))] for f in register_files if (f.relative, initializer.group(2)) in all_registers]
            if namespaces != [mod_id]:
                raise Refusal(f'{candidate.where(declaration.start())}: holder {text} is not registered by a {mod_id} DeferredRegister')
            args, close = arguments(candidate, declaration.end() + initializer.end() - 1)
            if not args or candidate.masked[close + 1:].lstrip()[:1] != ';':
                raise Refusal(f'{candidate.where(declaration.start())}: holder {text} initialiser is not exactly one register call')
            used_contracts.add('deferred-holder-id')
            source.used.update({candidate.relative, *(f.relative for f in register_files)})
            return source.constant(candidate, candidate.text[args[0][0]:args[0][1]])
        raise Refusal(f'{java.where(0)}: holder {text} is not a static final field of the scanned source')

    def bus_array_use(java, position):
        """The register is only an element of a local array that is iterated to call register(<one argument>)."""
        pairs = [b for b in java.braces if b[0] < position < b[1]]
        if not pairs:
            return False
        start, end = max(pairs, key=lambda b: b[0])
        declaration = re.search(r'\[\s*\]\s+([A-Za-z_$][\w$]*)\s*=\s*$', java.masked[max(0, start - 200):start])
        elements = [java.masked[start + 1 + a:start + 1 + b].strip() for a, b in split_top(java.masked[start + 1:end])]
        if not declaration or not all(re.fullmatch(r'[\w.]+', e) for e in elements if e):
            return False
        local = declaration.group(1)
        method_pairs = [b for b in java.braces if b[0] < start and b[1] > end and b != (start, end)]
        if not method_pairs:
            return False
        body_start, body_end = max(method_pairs, key=lambda b: b[0])
        body = java.masked[end:body_end]
        uses = [m.start() for m in re.finditer(r'\b' + re.escape(local) + r'\b', body)]
        loops = list(re.finditer(r'\bfor\s*\(\s*[\w.<>?\[\]\s]+?\s([A-Za-z_$][\w$]*)\s*:\s*' + re.escape(local) + r'\s*\)', body))
        if not uses or len(uses) != len(loops):
            return False
        for loop in loops:
            after = body[loop.end():].lstrip()
            offset = len(body[loop.end():]) - len(after)
            if after.startswith('{'):
                block = body[loop.end() + offset:loop.end() + offset + balanced(after, 0, '{', '}') + 1]
            else:
                block = after[:after.find(';') + 1]
            variable = loop.group(1)
            occurrences = list(re.finditer(r'(?<![\w$.])' + re.escape(variable) + r'\b(?!\s*\()', block))
            calls = list(re.finditer(r'(?<![\w$.])' + re.escape(variable) + r'\s*\.\s*register\s*\(([^(),]*(?:\([^()]*\))?[^(),]*)\)', block))
            if not occurrences or len(occurrences) != len(calls):
                return False
        return True

    def integer(text):
        number = re.fullmatch(r'(-?)(0[xX][0-9a-fA-F_]+|\d[\d_]*)[lL]?', text.strip())
        return None if not number else int(number.group(1) + number.group(2).replace('_', ''), 0)

    def block_names(java, start, end):
        """Constant names registered in a block, or None if the block registers anything else."""
        names = []
        for call in re.finditer(r'\.\s*(register\w*)\s*\(', java.masked[start:end]):
            if call.group(1) not in REGISTER_METHODS:
                continue
            args, _ = arguments(java, start + call.end() - 1)
            if len(args) == 1:
                continue
            try:
                names.append(source.constant(java, java.text[args[0][0]:args[0][1]]))
            except Refusal:
                return None
        return sorted(names)

    def branches_register_alike(java, start, end, header):
        """An if { } else { } pair (no else-if) whose two blocks register the same constant names."""
        if re.search(r'\belse$', header):
            for s, e in java.braces:
                if e < start and re.fullmatch(r'\s*else\s*', java.masked[e + 1:start]):
                    if_header = java.masked[max(0, s - 300):s].rstrip()
                    if re.search(r'\bif\s*\([^{};]*\)$', if_header) and not re.search(r'\belse\s+if\s*\([^{};]*\)$', if_header):
                        first, second = (s, e), (start, end)
                        break
            else:
                return False
        elif re.search(r'\bif\s*\([^{};]*\)$', header) and not re.search(r'\belse\s+if\s*\([^{};]*\)$', header):
            following = re.match(r'\s*else\s*\{', java.masked[end + 1:])
            if not following:
                return False
            open_brace = end + 1 + following.end() - 1
            first, second = (start, end), (open_brace, balanced(java.masked, open_brace, '{', '}'))
        else:
            return False
        left, right = block_names(java, *first), block_names(java, *second)
        return left is not None and left == right and len(left) > 0

    def conditions(java, position, enclosing):
        """Guards of a registration (or call) inside its method: only if-blocks of `param != / == int` conjunctions."""
        parameters = enclosing[1] if enclosing else []
        statement = java.masked[max(java.masked.rfind(c, 0, position) for c in ';{}') + 1:position]
        if re.search(r'\b(?:if|for|while|switch|else|do|case)\b|\?(?!\s*(?:extends\b|super\b|[>,]))|&&|\|\|', statement):
            raise Refusal(f'{java.where(position)}: item registration is guarded inside its statement')
        found = []
        body_start = enclosing[2] if enclosing else -1
        for start, end in java.braces:
            if not (start < position < end) or start <= body_start:
                continue
            header = java.masked[max(0, start - 300):start].rstrip()
            if re.search(r'\b(?:class|interface|enum|record)\s+[A-Za-z_$][\w$]*[^;{}()]*(?:\([^()]*\)[^;{}()]*)?$', header) or re.search(r'(?:^|[;{}])\s*static$', header):
                continue  # a type body or a static initializer runs unconditionally
            guard = re.search(r'\bif\s*\(([^{};]*)\)$', header)
            if branches_register_alike(java, start, end, header):
                continue  # exactly one of if/else runs, and both register the same constant names
            if guard is None or re.search(r'\belse$', header[:guard.start()].rstrip()) or '||' in guard.group(1):
                raise Refusal(f'{java.where(position)}: item registration sits in a block whose execution is not statically known')
            for clause in guard.group(1).split('&&'):
                comparison = re.fullmatch(r'\s*([A-Za-z_$][\w$]*)\s*(!=|==)\s*(\S+)\s*', clause)
                value = integer(comparison.group(3)) if comparison else None
                if comparison is None or value is None or comparison.group(1) not in parameters:
                    raise Refusal(f'{java.where(position)}: unsupported registration guard {guard.group(1).strip()}')
                found.append((parameters.index(comparison.group(1)), comparison.group(2), value))
        return found

    def location_path(java, text, depth=0):
        """Path of a ResourceLocation built from source constants: new ResourceLocation(ns, path),
        ResourceLocation.fromNamespaceAndPath(ns, path), a static field holding one, or a one-line source helper
        returning one of those for its String parameter (optionally .toLowerCase(Locale.ROOT))."""
        if depth > 8:
            raise Refusal(f'{java.where(0)}: location {text} nests too deeply')
        text = text.strip()
        direct = re.fullmatch(r'(?:new\s+ResourceLocation|ResourceLocation\s*\.\s*fromNamespaceAndPath)\s*\((.*)\)', text, re.S)
        if direct:
            pieces = split_top(direct.group(1))
            if len(pieces) != 2:
                raise Refusal(f'{java.where(0)}: location {text} does not name namespace and path')
            used_contracts.add('resource-location-path')
            return source.constant(java, direct.group(1)[pieces[1][0]:pieces[1][1]])
        helper = re.fullmatch(r'(?:([\w.]+)\s*\.\s*)?([A-Za-z_$][\w$]*)\s*\((.*)\)', text, re.S)
        if helper:
            pieces = split_top(helper.group(3))
            argument = helper.group(3)[pieces[0][0]:pieces[0][1]] if len(pieces) == 1 else None
            for candidate in owners(java, helper.group(1), helper.group(2)):
                declaration = re.search(r'\bstatic\s+ResourceLocation\s+' + re.escape(helper.group(2)) + r'\s*\(\s*(?:final\s+)?String\s+([A-Za-z_$][\w$]*)\s*\)\s*\{\s*return\s+'
                                        r'(?:new\s+ResourceLocation|ResourceLocation\s*\.\s*fromNamespaceAndPath)\s*\(([^;]*)\)\s*;\s*\}', candidate.masked)
                if declaration is None or argument is None:
                    continue
                body = candidate.text[declaration.start(2):declaration.end(2)]
                body_pieces = split_top(body)
                path_text = body[body_pieces[-1][0]:body_pieces[-1][1]].strip() if len(body_pieces) == 2 else ''
                parameter = declaration.group(1)
                value = source.constant(java, argument)
                source.used.add(candidate.relative)
                used_contracts.add('resource-location-path')
                if path_text == parameter:
                    return value
                if re.fullmatch(re.escape(parameter) + r'\s*\.\s*toLowerCase\s*\(\s*Locale\s*\.\s*ROOT\s*\)', path_text):
                    if not value.isascii():
                        raise Refusal(f'{java.where(0)}: non-ASCII location path {value!r} needs Java case mapping')
                    return value.lower()
                raise Refusal(f'{candidate.relative}: {helper.group(2)} builds its path from {path_text}')
            raise Refusal(f'{java.where(0)}: location {text} has no source helper contract')
        reference = re.fullmatch(r'(?:([\w.]+)\.)?([A-Za-z_$][\w$]*)', text)
        if reference:
            for candidate in owners(java, reference.group(1), reference.group(2)):
                declaration = re.search(r'\bstatic\s+final\s+ResourceLocation\s+' + re.escape(reference.group(2)) + r'\s*=\s*', candidate.masked)
                if declaration:
                    end = candidate.masked.find(';', declaration.end())
                    source.used.add(candidate.relative)
                    return location_path(candidate, candidate.text[declaration.end():end], depth + 1)
        raise Refusal(f'{java.where(0)}: location {text} is not built from source constants')

    def resolve(java, text, kind):
        if kind == 'string':
            return source.constant(java, text)
        if kind == 'holder':
            return holder_path(java, text)
        return location_path(java, text)

    def template(java, position, name_text):
        """A registration's name over its method's parameters, with its guards; a constant site is added at once."""
        enclosing = java.enclosing_method(position)
        parameters = enclosing[1] if enclosing else []
        parts = []
        for a, b in split_top(name_text, '+'):
            piece = name_text[a:b].strip()
            holder = re.fullmatch(r'([A-Za-z_$][\w$]*)\s*\.\s*getId\s*\(\s*\)\s*\.\s*getPath\s*\(\s*\)', piece)
            location = re.fullmatch(r'([A-Za-z_$][\w$]*)\s*\.\s*getPath\s*\(\s*\)', piece)
            if piece in parameters:
                parts.append(('param', parameters.index(piece), 'string'))
            elif holder and holder.group(1) in parameters:
                parts.append(('param', parameters.index(holder.group(1)), 'holder'))
            elif location and location.group(1) in parameters:
                parts.append(('param', parameters.index(location.group(1)), 'path'))
            else:
                try:
                    parts.append(('const', source.constant(java, piece)))
                except Refusal:
                    raise Refusal(f'{java.where(position)}: item name {name_text} is not a source constant')
        condition = conditions(java, position, enclosing)
        if not condition and all(p[0] == 'const' for p in parts):
            add(''.join(p[1] for p in parts), java, position)
            return None
        if enclosing is None:
            raise Refusal(f'{java.where(position)}: item name {name_text} is not a source constant')
        return (java, enclosing[0], len(parameters), parts, condition, position)

    def only_read(body, variable):
        """Every use of variable in body is a read-only call, or a for-each whose variable is only read."""
        uses = list(re.finditer(r'(?<![\w$.])' + re.escape(variable) + r'\b(?!\s*\()', body))
        for use in uses:
            call = re.match(r'\s*\.\s*([A-Za-z_$][\w$]*)\s*\(', body[use.end():])
            if call and call.group(1) in READ_ONLY_METHODS:
                continue
            loop = re.search(r'\bfor\s*\(\s*[\w.<>?\[\]\s]+?\s([A-Za-z_$][\w$]*)\s*:\s*$', body[:use.start()])
            if loop and re.match(r'\s*\)', body[use.end():]):
                after = body[use.end():]
                block_start = after.find('{')
                block = after[block_start:block_start + balanced(after, block_start, '{', '}') + 1] if block_start >= 0 and after[:block_start].strip() == ')' else after[:after.find(';') + 1]
                if only_read(block, loop.group(1)):
                    continue
            return False
        return bool(uses)

    def read_only_argument(java, start, end):
        """The register is passed whole to a source method whose parameter is only read (e.g. addAlias)."""
        for call in re.finditer(r'(?<![\w$])(?:([A-Za-z_$][\w$]*)\s*\.\s*)?([A-Za-z_$][\w$]*)\s*\(', java.masked[:start]):
            args, close = arguments(java, call.end() - 1)
            if close < end:
                continue
            index = next((i for i, (a, b) in enumerate(args) if java.masked[a:b].strip() == java.masked[start:end].strip() and a <= start and end <= b), None)
            if index is None:
                continue
            for target in owners(java, call.group(1), call.group(2)) if call.group(1) else [java]:
                for declaration in re.finditer(r'\bstatic\s+[^=;(){}]+?\s' + re.escape(call.group(2)) + r'\s*\(([^()]*)\)\s*\{', target.masked):
                    parameters = parameter_names(declaration.group(1))
                    variadic = declaration.group(1).rstrip().split(',')[-1].count('...') == 1 if parameters else False
                    if not (len(parameters) == len(args) or (variadic and len(args) >= len(parameters) - 1)):
                        continue
                    name = parameters[min(index, len(parameters) - 1)]
                    body_start = declaration.end() - 1
                    body = target.masked[body_start:balanced(target.masked, body_start, '{', '}') + 1]
                    if only_read(body, name):
                        source.used.add(target.relative)
                        return True
            return False
        return False

    def enum_mapped_names(caller, position, text):
        """Names produced by an enum key mapper whose lambda passes <constant>.getter()[.builderGetter()] as the name."""
        for mapper in re.finditer(r'\b([A-Za-z_$][\w$]*)\s*\.\s*([A-Za-z_$][\w$]*)\s*\(', caller.masked):
            args, close = arguments(caller, mapper.end() - 1)
            if not (mapper.end() <= position <= close) or len(args) < 2 or not (args[1][0] <= position <= args[1][1]):
                continue
            fqn = ENUM_MAPPERS.get((mapper.group(1), mapper.group(2), len(args)))
            if fqn is None or not re.search(r'\bimport\s+' + re.escape(fqn) + r'\s*;', caller.masked):
                raise Refusal(f'{caller.where(mapper.start())}: {mapper.group(1)}.{mapper.group(2)} has no recorded enum-mapper contract')
            enum_name = re.fullmatch(r'([A-Za-z_$][\w$]*)\s*\.\s*class', caller.masked[args[0][0]:args[0][1]].strip())
            lambda_param = re.match(r'\s*\(?\s*([A-Za-z_$][\w$]*)\s*\)?\s*->', caller.masked[args[1][0]:args[1][1]])
            chain = re.fullmatch(r'([A-Za-z_$][\w$]*)\s*\.\s*(\w+)\s*\(\s*\)(?:\s*\.\s*(\w+)\s*\(\s*\))?', text)
            if not enum_name or not lambda_param or not chain or chain.group(1) != lambda_param.group(1):
                raise Refusal(f'{caller.where(position)}: name {text} is not an enum getter of the mapper lambda')
            enum_files = [f for f in source.by_simple.get(enum_name.group(1), []) if re.search(r'\benum\s+' + re.escape(enum_name.group(1)) + r'\b', f.masked)]
            if len(enum_files) != 1:
                raise Refusal(f'{caller.where(position)}: enum {enum_name.group(1)} is not one source enum')
            enum = enum_files[0]
            header = re.search(r'\benum\s+' + re.escape(enum_name.group(1)) + r'\b[^{]*\{', enum.masked)
            body_end = balanced(enum.masked, header.end() - 1, '{', '}')
            body = enum.masked[header.end():body_end]
            getter = re.search(r'\b' + re.escape(chain.group(2)) + r'\s*\(\s*\)\s*\{\s*return\s+(?:this\s*\.\s*)?([A-Za-z_$][\w$]*)\s*;\s*\}', body)
            if not getter:
                raise Refusal(f'{enum.relative}: {chain.group(2)}() does not return one field')
            field = getter.group(1)
            field_type = re.search(r'\bfinal\s+([\w.]+)\s+' + re.escape(field) + r'\s*;', body)
            constructors = list(re.finditer(r'\b' + re.escape(enum_name.group(1)) + r'\s*\(([^()]*)\)\s*\{', body))
            if not field_type or len(constructors) != 1:
                raise Refusal(f'{enum.relative}: {field} is not a final field set by one constructor')
            parameters = parameter_names(constructors[0].group(1))
            constructor_body = body[constructors[0].end():constructors[0].end() + balanced(body[constructors[0].end() - 1:], 0, '{', '}')]
            assignment = re.findall(r'(?:this\s*\.\s*)?\b' + re.escape(field) + r'\s*=\s*([A-Za-z_$][\w$]*)\s*;', constructor_body)
            if len(assignment) != 1 or assignment[0] not in parameters:
                raise Refusal(f'{enum.relative}: {field} is not assigned once from a constructor parameter')
            index = parameters.index(assignment[0])
            constants_end = len(body)
            depth = 0
            for offset, char in enumerate(body):
                depth += char in '({'
                depth -= char in ')}'
                if char == ';' and depth == 0:
                    constants_end = offset
                    break
            names = []
            for a, b in split_top(body[:constants_end]):
                constant = body[a:b].strip()
                if not constant:
                    continue
                a += len(body[a:b]) - len(body[a:b].lstrip())
                parsed = re.match(r'([A-Za-z_$][\w$]*)\s*(\()?', constant)
                if '{' in constant[constant.rfind(')') + 1 if parsed.group(2) else 0:]:
                    raise Refusal(f'{enum.relative}: constant {parsed.group(1)} has a class body that may override {chain.group(2)}()')
                if not parsed.group(2):
                    raise Refusal(f'{enum.relative}: constant {parsed.group(1)} has no constructor arguments')
                start = header.end() + a + parsed.end() - 1
                constant_args, _ = arguments(enum, start)
                if len(constant_args) != len(parameters):
                    raise Refusal(f'{enum.relative}: constant {parsed.group(1)} does not match the constructor')
                value_text = enum.text[constant_args[index][0]:constant_args[index][1]].strip()
                value_masked = enum.masked[constant_args[index][0]:constant_args[index][1]].strip()
                if chain.group(3) is None:
                    names.append(source.constant(enum, value_text))
                    continue
                imported = re.search(r'\bimport\s+([\w.]*\b' + re.escape(field_type.group(1).rsplit('.', 1)[-1]) + r')\s*;', enum.masked)
                contract = BUILDER_GETTERS.get(((imported.group(1) if imported else field_type.group(1)), chain.group(3)))
                if contract is None:
                    raise Refusal(f'{enum.relative}: {field_type.group(1)}.{chain.group(3)}() has no recorded builder contract')
                simple = field_type.group(1).rsplit('.', 1)[-1]
                start_call, setter, finish = contract
                if not re.match(re.escape(simple) + r'\s*\.\s*' + start_call + r'\s*\(\s*\)', value_masked) \
                        or not re.search(r'\.\s*' + finish + r'\s*\(\s*\)$', value_masked):
                    raise Refusal(f'{enum.relative}: constant {parsed.group(1)} is not a {simple}.{start_call}()...{finish}() chain')
                setters = list(re.finditer(r'\.\s*' + setter + r'\s*\(', value_masked))
                if len(setters) != 1:
                    raise Refusal(f'{enum.relative}: constant {parsed.group(1)} sets {setter} {len(setters)} times')
                setter_start = constant_args[index][0] + (len(enum.masked[constant_args[index][0]:constant_args[index][1]]) - len(
                    enum.masked[constant_args[index][0]:constant_args[index][1]].lstrip())) + setters[0].end() - 1
                setter_args, _ = arguments(enum, setter_start)
                names.append(source.constant(enum, enum.text[setter_args[0][0]:setter_args[0][1]]))
                used_contracts.add('builder-name')
            used_contracts.add('enum-key-mapper')
            source.used.update({caller.relative, enum.relative})
            return names
        return None

    # 1. Item DeferredRegisters.
    declared = []
    for java in source.files:
        masked = java.masked
        for match in re.finditer(r'\bDeferredRegister\s*\.\s*(create|createItems)\s*\(', masked):
            args, close = arguments(java, match.end() - 1)
            texts = [java.text[a:b].strip() for a, b in args]
            is_item = match.group(1) == 'createItems' or (texts and any(texts[0].endswith(r) for r in ITEM_REGISTRIES))
            if not is_item:
                if texts and re.search(r'\bITEMS?\b', texts[0]):
                    reasons.append(f'{java.where(match.start())}: item DeferredRegister with an unrecognised registry {texts[0]}')
                continue
            field = re.search(r'([A-Za-z_$][\w$]*)\s*=\s*$', masked[max(0, match.start() - 200):match.start()])
            if not field or not re.search(r'\bstatic\s+final\b', masked[max(0, match.start() - 300):match.start()]):
                reasons.append(f'{java.where(match.start())}: item DeferredRegister is not a static final field')
                continue
            try:
                namespace = source.constant(java, texts[-1])
            except Refusal as refusal:
                reasons.append(str(refusal))
                continue
            if namespace != mod_id:
                reasons.append(f'{java.where(match.start())}: item DeferredRegister namespace {namespace} is not {mod_id}')
                continue
            declared.append((java, field.group(1)))
            registers.append(dict(file=java.relative, field=field.group(1), namespace=namespace))
            source.used.add(java.relative)

    # 2. Every use of each register must be an enumerable registration, a bus registration or a read.
    wrappers = []
    for owner, field in declared:
        pattern = re.compile(r'(?<![\w$.])(?:(?:[\w.]*\.)?' + re.escape(owner.simple) + r'\s*\.\s*)?' + re.escape(field) + r'\b(?!\s*=)')
        for java in source.files:
            if java is not owner and not re.search(r'\b' + re.escape(owner.simple) + r'\b', java.masked) \
                    and not any(i.endswith('.' + field) or i.endswith(owner.simple + '.*') for i in java.static_imports):
                continue
            for use in pattern.finditer(java.masked):
                if java is not owner and owner.simple not in use.group(0) and not any(
                        i.endswith('.' + field) or i.endswith(owner.simple + '.*') for i in java.static_imports):
                    continue
                rest = java.masked[use.end():]
                call = re.match(r'\s*\.\s*([A-Za-z_$][\w$]*)\s*\(', rest)
                if not call:
                    if not bus_array_use(java, use.start()) and not read_only_argument(java, use.start(), use.end()):
                        reasons.append(f'{java.where(use.start())}: item register {field} escapes static enumeration')
                    continue
                method = call.group(1)
                args, _ = arguments(java, use.end() + call.end() - 1)
                if method in READ_ONLY_METHODS:
                    continue
                if method == 'register' and len(args) == 1:
                    continue  # register(IEventBus)
                if method not in REGISTER_METHODS or not args:
                    reasons.append(f'{java.where(use.start())}: {field}.{method} is not an enumerable item registration')
                    continue
                try:
                    site = template(java, use.start(), java.text[args[0][0]:args[0][1]].strip())
                except Refusal as refusal:
                    reasons.append(str(refusal))
                    continue
                if site is not None:
                    wrappers.append(site)

    # 3. Wrappers (any depth). A registration whose name or guard depends on its method's parameters becomes a
    #    template over that method; every call substitutes source constants (or holders, locations, enum values) or
    #    the caller's own parameters, which makes the caller a wrapper too. Guards are evaluated per call.
    pending, seen_wrappers = list(wrappers), set()
    while pending:
        java, method, arity, parts, condition, position = pending.pop()
        key = (java.relative, method, arity, tuple(parts), tuple(condition))
        if key in seen_wrappers:
            continue
        seen_wrappers.add(key)
        declarations = [parameter_names(m.group(1)) for m in re.finditer(r'[\w$>\]]\s+' + re.escape(method) + r'\s*\(([^()]*)\)\s*(?:throws\s+[\w.,\s]+)?\{', java.masked)]
        if not any(len(d) == arity for d in declarations):
            reasons.append(f'{java.where(position)}: cannot bind the declaration of wrapper {method} with {arity} parameters')
            continue
        for caller in source.files:
            if caller is not java and not re.search(r'\b' + re.escape(java.simple) + r'\s*\.\s*' + re.escape(method) + r'\s*\(', caller.masked) \
                    and not any(i.endswith('.' + method) or i.endswith(java.simple + '.*') for i in caller.static_imports):
                continue
            for call in re.finditer(r'(?<![\w$.])(?:' + re.escape(java.simple) + r'\s*\.\s*)?' + re.escape(method) + r'\s*\(', caller.masked):
                previous = caller.masked[:call.start()].rstrip()
                if (previous.endswith('>') and not previous.endswith('->')) or (
                        re.search(r'[\w$\]]$', previous) and not re.search(r'\b(?:return|new|throw|case|else|yield)$', previous)):
                    continue  # the method's declaration, not a call
                args, _ = arguments(caller, call.end() - 1)
                if len(args) != arity:
                    continue  # another overload
                enclosing = caller.enclosing_method(call.start())
                parameters = enclosing[1] if enclosing else []
                try:
                    next_condition = conditions(caller, call.start(), enclosing)
                    taken = True
                    for index, operator, value in condition:
                        argument = caller.text[args[index][0]:args[index][1]].strip()
                        if argument in parameters:
                            next_condition.append((parameters.index(argument), operator, value))
                            continue
                        number = integer(argument)
                        if number is None:
                            raise Refusal(f'{caller.where(call.start())}: guard argument {argument} of {method} is not an integer literal')
                        taken = taken and ((number != value) if operator == '!=' else (number == value))
                    if not taken:
                        continue  # the 1.21.1 guard is false for this call: it registers nothing
                    choices = [[]]
                    for part in parts:
                        if part[0] == 'const':
                            choices = [c + [part] for c in choices]
                            continue
                        argument = caller.text[args[part[1]][0]:args[part[1]][1]].strip()
                        if argument in parameters:
                            choices = [c + [('param', parameters.index(argument), part[2])] for c in choices]
                            continue
                        try:
                            values = [resolve(caller, argument, part[2])]
                        except Refusal as refusal:
                            mapped = enum_mapped_names(caller, call.start(), argument) if part[2] == 'string' else None
                            if mapped is None:
                                raise Refusal(f'{caller.where(call.start())}: wrapper {method} is called with non-constant name {argument} ({refusal})')
                            values = mapped
                        choices = [c + [('const', v)] for c in choices for v in values]
                except Refusal as refusal:
                    reasons.append(str(refusal))
                    continue
                for choice in choices:
                    if not next_condition and all(p[0] == 'const' for p in choice):
                        try:
                            add(''.join(p[1] for p in choice), caller, call.start())
                        except Refusal as refusal:
                            reasons.append(str(refusal))
                    elif enclosing is not None:
                        pending.append((caller, enclosing[0], len(parameters), choice, next_condition, call.start()))
                    else:
                        reasons.append(f'{caller.where(call.start())}: wrapper {method} call depends on values outside a method')
        # A wrapper nobody calls registers nothing; one passed as a method reference cannot be enumerated.
        for caller in source.files:
            for reference in re.finditer(r'(?:\b' + re.escape(java.simple) + r'|\bthis)\s*::\s*' + re.escape(method) + r'\b', caller.masked):
                reasons.append(f'{caller.where(reference.start())}: wrapper {method} is used as a method reference')
    # Keep the refusal: these callback paths anchor the runtime receipt but
    # do not prove the absence of other dynamic item names.
    if reasons:
        for java, field in declared:
            for path, position in block_item_callback_sites(java, field, mod_id, all_registers):
                add(path, java, position)

    # 4. Registrate items: `<registrate>.item("name", ...)` and `<registrate>.block("name", ...)` chains whose top-level
    # calls include `.item(...)`/`.simpleItem()`. Every other use of a Registrate instance (object(), entity() with its
    # spawn egg, fluid() with its bucket, a custom helper, the instance passed on or used from another class) may
    # register items this rule cannot name, so it is refused rather than left out of the list.
    for java in source.files:
        if 'Registrate' not in java.masked:
            continue
        for decl in re.finditer(r'\b(?:static\s+final\s+)?([\w.]*Registrate)\s+([A-Za-z_$][\w$]*)\s*=', java.masked):
            receiver = decl.group(2)
            registers.append(dict(file=java.relative, field=receiver, namespace='registrate'))
            for use in re.finditer(r'(?<![\w$.])(?:this\s*\.\s*)?' + re.escape(receiver) + r'\b', java.masked):
                if use.start() <= decl.start(2) < use.end():
                    continue
                call = re.match(r'\s*\.\s*([A-Za-z_$][\w$]*)\s*\(', java.masked[use.end():])
                if call is None:
                    reasons.append(f'{java.where(use.start())}: Registrate {receiver} escapes static enumeration')
                    continue
                method = call.group(1)
                if method in REGISTRATE_READS:
                    continue
                if method == 'makeRegistry':
                    used_contracts.add('registrate-make-registry')
                    continue
                if method == 'object':
                    try:
                        for item_id in registrate_object_items(source, java, receiver, use.end() + call.end() - 1, used_contracts):
                            add(item_id, java, use.start())
                    except Refusal as refusal:
                        reasons.append(str(refusal))
                    continue
                if method not in ('item', 'block'):
                    reasons.append(f'{java.where(use.start())}: Registrate {receiver}.{method}(...) is not statically enumerable')
                    continue
                args, close = arguments(java, use.end() + call.end() - 1)
                calls = chain_calls(java.masked, close + 1)
                try:
                    for name_, position in calls:
                        if name_ == 'transform':
                            transform_registers_no_item(java, receiver, position)
                except Refusal as refusal:
                    reasons.append(str(refusal))
                    continue
                name_text = java.text[args[0][0]:args[0][1]].strip() if args else ''
                try:
                    name = source.constant(java, name_text)
                except Refusal as refusal:
                    reasons.append(str(refusal))
                    continue
                if method == 'item' or any(name_ in ('item', 'simpleItem') for name_, _ in calls):
                    add(name, java, use.start())
            for other in source.files:
                if other is not java and (re.search(r'\b' + re.escape(java.simple) + r'\s*\.\s*' + re.escape(receiver) + r'\b',
                                                    other.masked)
                                          or any(i.endswith('.' + receiver) or i.endswith(java.simple + '.*')
                                                 for i in other.static_imports)):
                    reasons.append(f'{other.relative}: Registrate {java.simple}.{receiver} is used outside its declaring class')

    # 5. Other item registration mechanisms cannot be enumerated.
    for java in source.files:
        for match in re.finditer(r'\b(?:Registry\s*\.\s*register\s*\(\s*(?:BuiltInRegistries\.ITEM|Registries\.ITEM)'
                                 r'|\.register\s*\(\s*(?:Registries\.ITEM|ForgeRegistries\.Keys\.ITEMS|ForgeRegistries\.ITEMS)\s*,'
                                 r'|(?:ForgeRegistries\.ITEMS|BuiltInRegistries\.ITEM)\s*\.\s*register\s*\(|RegistryEvent\s*\.\s*Register\s*<\s*Item\s*>)', java.masked):
            reasons.append(f'{java.where(match.start())}: direct item registry registration is not statically enumerable')
    proof = zero_item_proof(source) if source.files and not registers and not reasons else None
    return ids, reasons, registers, sorted(source.used), sorted(used_contracts), proof


def zero_item_proof(source):
    """Proof that the scanned source registers no item: no mechanism of ZERO_ITEM_MECHANISMS, every DeferredRegister
    on a recognised non-item registry, and every item registry use a read. Returns the proof or the refusals."""
    refusals, reads, mechanisms = [], [], []
    for name, description, pattern in ZERO_ITEM_MECHANISMS:
        sites = [java.where(match.start()) for java in source.files for match in pattern.finditer(java.masked)]
        mechanisms.append(dict(id=name, description=description, sites=len(sites)))
        refusals += [f'{site}: {description} may register items' for site in sites]
    unrecognised, non_reads = [], []
    for java in source.files:
        for match in re.finditer(r'\bDeferredRegister\s*\.\s*create\w*\s*\(', java.masked):
            args, _ = arguments(java, match.end() - 1)
            first = java.masked[args[0][0]:args[0][1]].strip() if args else ''
            if not NON_ITEM_REGISTRY.fullmatch(first):
                unrecognised.append(f'{java.where(match.start())}: DeferredRegister on {first or "no registry"} is not a '
                                    'recognised non-item registry')
        for match in ITEM_REGISTRY_SYMBOL.finditer(java.masked):
            symbol = re.sub(r'\s+', '', match.group(0))
            method = re.match(r'\s*\.\s*([A-Za-z_$][\w$]*)\s*\(', java.masked[match.end():])
            reader = REGISTRY_KEY_READERS.search(java.masked[max(0, match.start() - 120):match.start()])
            if method and method.group(1) in REGISTRY_READ_METHODS:
                reads.append(dict(site=java.where(match.start()), symbol=symbol, form=f'.{method.group(1)}(...)'))
            elif reader and re.match(r'\s*[,)]', java.masked[match.end():]):
                tail = ', ...)' if re.match(r'\s*,', java.masked[match.end():]) else ')'
                reads.append(dict(site=java.where(match.start()), symbol=symbol,
                                  form=re.sub(r'\s+', '', reader.group(0)) + symbol + tail))
            else:
                non_reads.append(f'{java.where(match.start())}: {symbol} is used other than as a read')
    mechanisms.append(dict(id='unrecognised-deferred-register',
                           description='a DeferredRegister whose registry is not a recognised non-item registry constant',
                           sites=len(unrecognised)))
    mechanisms.append(dict(id='item-registry-non-read',
                           description='a use of an item registry symbol other than a read method or a '
                                       'TagKey/ResourceKey/registry lookup key argument',
                           sites=len(non_reads)))
    return dict(refusals=refusals + unrecognised + non_reads, mechanisms=mechanisms, itemRegistryReads=reads)


def module_java_files(root, module, source_set='main'):
    java_root = (root / module if module else root) / 'src' / source_set / 'java'
    return sorted(p.relative_to(root).as_posix() for p in java_root.rglob('*.java')) if java_root.is_dir() else []


def other_jvm_sources(root, module, source_set='main'):
    """JVM sources the Java scan does not read: for main, those of [<module>/]src except tests; for another source set,
    those of its own directory."""
    source_root = (root / module if module else root) / 'src'
    if source_set != 'main':
        source_root = source_root / source_set
    scanned = set(module_java_files(root, module, source_set))
    found = []
    for path in sorted(source_root.rglob('*')) if source_root.is_dir() else []:
        relative = path.relative_to(root).as_posix()
        parts = path.relative_to(source_root).parts
        if not path.is_file() or (source_set == 'main' and parts and parts[0] == 'test') or relative in scanned:
            continue
        if path.suffix in OTHER_JVM_SOURCES or path.suffix == '.java':
            found.append(relative)
    return found


def main(argv):
    root = Path(argv[1]).resolve()
    mod_id = argv[2]
    output = Path(argv[3])
    module, source_set, shared = '', 'main', []
    rest = list(argv[4:])
    while rest[:1] in (['--module'], ['--source-set'], ['--shared-module']):
        if rest[0] == '--module':
            module = rest[1].strip('/\\')
        elif rest[0] == '--shared-module':
            path = rest[1]
            if not re.fullmatch(r'[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*', path):
                raise SystemExit('invalid shared module')
            shared.append(path)
        else:
            source_set = rest[1]
            if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*', source_set):
                raise SystemExit(f'source set is not a Gradle source set name: {source_set}')
        rest = rest[2:]
    if rest:
        if rest[0] != '--files' or shared:
            raise SystemExit('expected --module <dir>, --source-set <name> and/or --files <paths>')
        files = rest[1:]
    else:
        files = module_java_files(root, module, source_set)
        for name in shared:
            extra = module_java_files(root, name, source_set)
            if not extra or not files or set(extra).intersection(files):
                raise SystemExit(f'Missing or overlapping source tree for shared module {name}')
            files = sorted(files + extra)
    no_items, proof = False, None
    try:
        ids, reasons, registers, used, contracts, proof = derive(root, mod_id, files)
        if not files:
            reasons.append('no Java source was scanned')
        elif proof is not None:
            other = [] if rest else other_jvm_sources(root, module, source_set)
            if shared:
                reasons.append('A shared project with no proven items needs a full cross-module zero-item inventory')
            extra_java = [path for path in other if Path(path).suffix == '.java']
            if extra_java:
                # A separately named Java source set may be part of the production build. Scan its contents
                # with the same zero-item proof, and pin every file examined as evidence.
                files = sorted(files + extra_java)
                proof = zero_item_proof(Source(root, files))
                other = [path for path in other if Path(path).suffix != '.java']
            reasons += proof['refusals'] + [f'{path}: {Path(path).suffix} source is outside the Java scan, so zero items '
                                            'cannot be proven' for path in other]
            # Zero items proven: every scanned file is evidence, because any of them could have registered one.
            no_items, used = not reasons, sorted(files)
    except Refusal as refusal:
        ids, reasons, registers, used, contracts = {}, [str(refusal)], [], [], []
    zero_proof = None if not no_items else dict(
        rule='modporter.no-item-registrations.v1', module=module, scannedFileCount=len(files),
        scannedRoot=(module + '/' if module else '') + f'src/{source_set}/java', mechanismsAbsent=proof['mechanisms'],
        itemRegistryReads=proof['itemRegistryReads'])
    document = dict(schemaVersion=1, rule=RULE, sourceRoot=str(root), module=module, sourceSet=source_set, modId=mod_id,
                    scannedFileCount=len(files),
                    noItemRegistrations=no_items, zeroItemProof=zero_proof,
                    refused=bool(reasons), reasons=reasons, registers=registers,
                    evidenceFiles=[] if reasons else used,
                    contracts={name: CONTRACTS[name] for name in ([] if reasons else contracts)},
                    itemIds=[] if reasons else sorted(ids), registrationSites=[] if reasons else [dict(id=k, site=v) for k, v in sorted(ids.items())],
                    # Registrations proven before a refusal: a subset of the items, never a manifest (a cross-check only).
                    provableSubsetItemIds=sorted(ids) if reasons else [],
                    provableSubsetFiles=sorted(used) if reasons else [])
    output.write_text(json.dumps(document, indent=2) + '\n', encoding='utf-8')
    return 2 if reasons else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
