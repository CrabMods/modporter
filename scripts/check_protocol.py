"""Option 1. Audit the pipeline boundary without prescribing a backend rule engine."""
import argparse
from collections import Counter, defaultdict, namedtuple
import json
from pathlib import Path
import re
import sys

from components import Catalog, require
from rule_inventory import digest, fields, read_json, unique, validate_unified_v2
from rules import LEGACY, check_descriptor

ROOT = Path(__file__).resolve().parents[1]
TIERS = ("LEGACY", "SHADOW_ONLY", "LIVE_UNIFIED")
SHARED_COMPONENTS = {"GradleDslParser", "UnifiedRulePassAdapter"}
FORMATS = (".java", ".json", ".kt", ".ktfrag", ".rules", ".tsv", ".tsv.gz")
SCHEMA = "modporter.protocol-baseline.v1"
SOURCE = {".kt", ".ktfrag", ".java"}
# Keep offsets so that resource and registration literals can be checked in the original.
LEXEME = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/')
FALLBACK = re.compile(r'\b(?:acceptFallback|RuleFallback)\s*(?:\(|\{)|::\s*(?:acceptFallback|RuleFallback)\b')
DECLARATION = re.compile(r'(?<![:\w])(?P<mods>(?:(?:internal|abstract|private|public|protected|open|final|'
                         r'data|sealed|inner|static)\s+)*)(?:(?P<kind>class|object|interface)\s+(?P<name>\w+)'
                         r'|object(?=\s*:))')
PASS = re.compile(r'\boverride\s+fun\s+apply\s*\(\s*\w+\s*:\s*Path\b|\bPassResult\s+apply\s*\(')
REGISTRATION = re.compile(r'\boverride\s+(?:val|var)\s+registeredRuleIds\b|\bgetRegisteredRuleIds\s*\(\s*\)\s*\{')
PARSER = re.compile(r'\bGradleDslParser\s*\.\s*parse\s*\(')
SCANNER = re.compile(r'\b(?:scan|tokenize|lex|parse)\w*Gradle\w*\s*\('
                     r'|\b(?:strip|remove|skip|mask|scan|parse|match|find|extract|split|read|matching)'
                     r'\w*(?:Comments?|Braces?|Block(?:End|Range)?)\s*\('
                     r'|\b(?:braceDepth|braceCount|blockDepth|inBlockComment|inLineComment)\b')
REGEX_OPERAND = re.compile(r'\b(?:Regex|Pattern\s*\.\s*compile)\s*\(\s*(?:pattern\s*=\s*)?'
                           r'|(?P<receiver>@|\b\w+|\))\s*\.\s*toRegex\s*\(')
STRING_TYPE = r'(?:kotlin\s*\.\s*)?String\b'
STRING_CONSTANT = re.compile(
    rf'\b(?:val\s+(\w+)\s*(?::\s*{STRING_TYPE}\s*)?'
    r'|(?:final\s+)?(?:java\.lang\.)?String\s+(\w+)\s*)=\s*'
    rf'|\bval\s+(?P<pending>\w+)\s*:\s*{STRING_TYPE}(?=[ \t\r]*[;\n}}])'
    r'|(?<=[;{}\n])[ \t]*(?P<assigned>\w+)\s*=(?!=)\s*')
TEMPLATE = re.compile(r'\$(?:([^\W\d]\w*)|\{\s*(\w+(?:\s*\+\s*\w+)*)\s*})')
STRING_TERM = re.compile(r'@|\w+|\(')
PLUS = re.compile(r'\s*\+\s*')
UNICODE_PROPERTY = re.compile(r'\\+[pP]\{[\w =.-]+\}')
DSL_STRUCTURE = re.compile(r'(?<!:)//|/\\*\*|(?<!\$)\\+[{}]|\[[^\]]*[{}]|(?<!\\)\{(?!\d+(?:,\d*)?\})')
DSL_WORD = re.compile(r'\b(?:dependencies|plugins|repositories|buildscript|pluginManagement|sourceSets)\b')
SCRIPT_SCANNER = re.compile(r'\b(?:(?:tokenize|lex)(?:Script|Groovy|KotlinDsl)?|(?:scan|parse)(?:Script|Groovy|KotlinDsl))\s*\('
                            r'|\b(?:token|lexer|tokens)\s*\.\s*(?:matchAt|findAll|matcher)\s*\(')
HOST = re.compile(
    r'\b[a-z]:[\\/]|\\\\[^\\/\s]+[\\/]|'
    r'(?<![\w.-])(?:[\\/](?:home|Users|var/lib|tmp|mnt|opt|private|root|Documents and Settings)[\\/]'
    r'|~[\w.-]*[\\/]|%(?:USERPROFILE|HOMEPATH|APPDATA|LOCALAPPDATA)%'
    r'|\$(?:env:)?(?:HOME|USERPROFILE|HOMEPATH)\b|\$\{(?:HOME|USERPROFILE)\})', re.I)
BAD_INPUT = (ValueError, TypeError, KeyError, OSError, UnicodeError, AttributeError, RecursionError)

HINTS = {
    "silent_fallback": "Propagate the failure or record a blocking refusal instead of returning a default.",
    "hardcoded_target": "Use resolved owner and API evidence instead of a project ID or package literal.",
    "early_mutation": "Stage changes in isolation. Complete every validation and refusal gate before publishing.",
    "stale_pin": "Review the changed or removed site and retire its obsolete fingerprint.",
    "host_path": "Replace machine paths with project-relative paths, logical IDs or digests.",
    "invalid_summary": "Supply readable UTF-8 Markdown or valid JSON with unique keys.",
}
SOURCE_CHECKS = {"silent_fallback", "hardcoded_target", "early_mutation"}


def read(path):
    return read_json(path.read_bytes())


def mask(text):
    def blank(match):
        token = match[0]
        marker = " " if token.startswith("/") else "@"
        return marker + re.sub(r"[^\n]", " ", token[1:])
    return LEXEME.sub(blank, text)


def regex_literals(text, code):
    """Fold literal sums and aliases at their declaration site, respecting lexical scope."""
    pairs = delimiters(code)
    opening = {j: i for i, j in pairs.items()}
    blocks = [(i, j) for i, j in pairs.items() if code[i] == "{"]
    constants = defaultdict(list)

    def binding(name, pos):
        return next(((stop, value) for start, stop, value in reversed(constants[name])
                     if start < pos < stop), (None, ""))

    def lookup(name, pos):
        return binding(name, pos)[1] or ""

    def interpolate(literal, pos):
        raw = literal.startswith('"""')
        body = literal[3:-3] if raw else literal[1:-1]

        def expand(match):
            if not raw:
                prefix = body[:match.start()]
                if (len(prefix) - len(prefix.rstrip("\\"))) % 2:
                    return match[0]
            return "".join(lookup(name.strip(), pos) for name in (match[1] or match[2]).split("+"))

        return TEMPLATE.sub(expand, body)

    def expression(pos):
        parts = []
        while term := STRING_TERM.match(code, pos):
            end = term.end()
            if term[0] == "(" and pos in pairs:
                parts.append(expression(re.compile(r'\s*').match(code, end).end()))
                end = pairs[pos] + 1
            elif term[0] == "@":
                token = LEXEME.match(text, pos)
                if not token:
                    break
                parts.append(interpolate(token[0], pos))
            else:
                parts.append(lookup(term[0], pos))
            plus = PLUS.match(code, end)
            if not plus:
                break
            pos = plus.end()
        return "".join(parts)

    for decl in STRING_CONSTANT.finditer(code):
        if name := decl["assigned"]:
            # Only initialize a visible, still unassigned String. Named arguments
            # and assignments to unrelated variables must not redefine constants.
            end, current = binding(name, decl.start())
            if current is not None or next((code[i] for i, j in pairs.items() if i < decl.start() < j), "") == "(":
                continue
        else:
            name = decl[1] or decl[2] or decl["pending"]
            end = next((j for i, j in blocks if i < decl.start() < j), len(code))
        value = None if decl["pending"] else expression(decl.end())
        constants[name].append((decl.start(), end, value))
    for match in REGEX_OPERAND.finditer(code):
        pos = match.start() if match["receiver"] else match.end()
        if match["receiver"] == ")":
            pos = opening.get(pos, pos)
        yield UNICODE_PROPERTY.sub("X", expression(pos))


def bespoke_gradle(text, code, shared):
    """Distinguish script structure from value regexes on parsed coordinates and versions."""
    if SCRIPT_SCANNER.search(code):
        return True
    for scanner in SCANNER.finditer(code):
        if scanner[0].startswith("parse") and re.match(
                r'[^(){}]*\)\s*(?::\s*[\w.]+\s*)?(?:=|\{\s*return)\s*GradleDslParser\s*\.\s*parse\s*\(',
                code[scanner.end():]):
            continue
        return True
    for pattern in regex_literals(text, code):
        if DSL_STRUCTURE.search(pattern) or (not shared and DSL_WORD.search(pattern)):
            return True
    # A manual character walk can bypass the shared parser without using a Regex.
    for match in re.finditer(r'(?:==|!=|\bcase\b|\b(?:indexOf|startsWith|substringBefore)\s*\()\s*(@)|(@)\s*->', code):
        token = LEXEME.match(text, match.start(1 if match[1] else 2))
        if token and token[0].strip("'\"") in {"{", "}", "//", "/*", "*/"}:
            return True
    return False


def delimiters(code):
    """Index balanced blocks and calls in masked source. Keep original source offsets."""
    stack, pairs = [], {}
    for token in re.finditer(r'[{}()]', code):
        if token[0] in "({":
            stack.append(token.start())
        elif stack:
            start = stack.pop()
            pairs[start] = token.start()
    return pairs


HANDLER = re.compile(r'\bcatch\s*\([^()]*\)\s*\{|\.\s*(?:getOrElse|recover)\s*\{')
RUN_CATCHING = re.compile(r'\brunCatching\s*\{')
GET_DEFAULT = re.compile(r'\s*\.\s*getOrDefault\s*\(')
TRANSFORM = re.compile(r'\b(?:apply|rewrite|transform|migrate|convert|validate|verify|reparse)\w*\s*\(')
DEFAULT = (r'(?:null|true|false|Unit|[-+]?\d+(?:\.\d+)?[fFlL]?|@|'
           r'(?:\w+\.)*(?:EMPTY|DEFAULT|NO_?OP|UNCHANGED|SKIP|original|input|source|text|fallback|defaultValue)|'
           r'(?:\w+\.)*(?:empty\w*|listOf|setOf|mapOf|of|noOp|noChanges?|unchanged|success|identity|ofNullable)'
           r'\s*(?:<[^{}()]*>)?\s*\(\s*\))')
SOFT_EXIT = re.compile(r'\b(?:continue|break)(?:@\w+)?\s*;?$|\breturn(?:@\w+)?\s*'
                       r'(?!(?:reject(?:ed)?|refus(?:ed|al)|fail(?:ed|ure)|error)\b)'
                       r'(?:(?:' + DEFAULT + r'|\w+)\s*)?(?=;|$|\})', re.I)
SOFT_VALUE = re.compile(DEFAULT + r'\s*;?', re.I)
REFUSAL = re.compile(r'\b(?:refusals?|errors?|failures?|unresolved|held)\s*(?:\+=|\+\+|\.\s*add(?:All)?\s*\()'
                     r'|\b(?:refuse|reject|fail|hold|RuleRefusal|unresolvedAt)\s*\(')
TERMINAL_REFUSAL = re.compile(r'(?:^|[};])\s*(?:refuse|reject|fail|hold|unresolvedAt)\s*'
                              r'\([^{};]*\)\s*;?\s*return\s*;?$')
LOG_ONLY = re.compile(r'(?:log(?:ger)?\s*\.\s*(?:warn|error|debug|info|trace)|println|'
                      r'\w+\s*\.\s*printStackTrace)\s*\([^;{}]*\)\s*;?', re.I)
FALLBACK_BRANCH = re.compile(
    r'(?:\b(?:else|return|yield)\b|\?:|->)\s*\{?\s*(?:return\s+)?(?:\w+\s*\.\s*)*'
    r'(?:fallback\w*|useFallback|softFail|degradeGracefully|retryWithDefault|defaultValue)\b'
    r'|(?:\belse\b|\?:)\s*(?:->\s*)?\{?\s*(?:return\s+)?(?:original|unchanged|default|noOp)\b'
    r'|\bif\s*\(\s*!(?:hasProof|canRewrite|validated|verified)\s*\)\s*\{?\s*return\s+(?:original|input|text)\b'
    r'|\bif\s*\(\s*(?:\w+\.)*(?:allowFallback|useFallback|fallbackEnabled|softFail)\b'
    r'|\b(?:fallback\w*|softFail|degradeGracefully)\s*\(', re.I)


def soft_handlers(code, pairs):
    for match in HANDLER.finditer(code):
        end = pairs.get(match.end() - 1)
        if end is None:
            continue
        body = code[match.end():end].strip().lstrip(";").strip()
        # An unconditional refusal may legitimately be followed by a bare return.
        # A refusal confined to one arm cannot excuse a default in another.
        if REFUSAL.search(body):
            if not re.search(r'\b(?:if|when|switch)\b', body):
                continue
            if TERMINAL_REFUSAL.search(body) and not re.search(r'\breturn\s+[\w@]', body):
                continue
        if (not body or (LOG_ONLY.fullmatch(body) and not re.search(r'\bthrow\b', body))
                or SOFT_EXIT.search(body) or SOFT_VALUE.fullmatch(body)
                or re.fullmatch(r'(?:return\s+)?PassResult\s*\(\s*(?:\w+\s*,\s*)?'
                                r'(?:(?:changes\s*=\s*)?emptyList\s*\(\s*\))?\s*\)\s*;?', body)
                or re.search(r'\b(?:success|unchanged|noOp|noChanges?)\s*\(\s*\w*\s*\)\s*;?$', body, re.I)):
            yield match.start(), end + 1
    # A negative SDK lookup predicate alone is not a migration default.
    for match in RUN_CATCHING.finditer(code):
        end = pairs.get(match.end() - 1)
        call = GET_DEFAULT.match(code, end + 1) if end is not None else None
        if not call or call.end() - 1 not in pairs:
            continue
        close = pairs[call.end() - 1]
        value = code[call.end():close].strip()
        if (TRANSFORM.search(code, match.end(), end) or
                re.match(r'(?:input|source|original|unchanged|fallback|PassResult|defaultValue)\b', value, re.I)):
            yield match.start(), close + 1


# Match comparisons in code first. Recover only their actual literal operands from the source.
IDENTITY = (r'\b(?:\w*(?:mod_?id|package(?:name)?|pkg|namespace)|(?:mod|metadata)\s*\.\s*id)'
            r'\b(?:\s*\(\s*\))?(?:\s*\.\s*(?:lowercase|toLowerCase|trim)\s*\(\s*\))?')
COMPARE = r'(?:[!=]==?|\??\.\s*(?:equals(?:IgnoreCase)?|startsWith|endsWith|contains|matches)\s*\()'
DIRECT = re.compile(IDENTITY + r'\s*' + COMPARE + r'\s*(?P<literal>@)', re.I)
REVERSE = re.compile(r'(?P<literal>@)\s*' + COMPARE + r'\s*(?:\w+\s*\.\s*)*' + IDENTITY, re.I)
SELECT = re.compile(r'\b(?:when|switch)\s*\(\s*(?:\w+\s*\.\s*)*' + IDENTITY + r'\s*\)\s*\{', re.I)
CASE = re.compile(r'(?:\bcase\s+)?@(?:\s*,\s*@)*\s*(?=->|:)')
MARKER = re.compile('@')
MEMBERSHIP = re.compile(IDENTITY + r'\s+!?in\s+(?:setOf|listOf)\s*\(', re.I)
EQUALS = re.compile(r'\b(?:Objects|Intrinsics)\s*\.\s*(?:equals|areEqual)\s*\(\s*'
                    r'(?:(?:\w+\s*\.\s*)*' + IDENTITY + r'\s*,\s*(?P<right>@)|'
                    r'(?P<left>@)\s*,\s*(?:\w+\s*\.\s*)*' + IDENTITY + r')', re.I)
PLATFORM_ID = {"minecraft", "forge", "neoforge", "fabric", "fabricloader", "fabric-api", "java"}
PLATFORM_PACKAGE = ("net.minecraft", "net.minecraftforge", "net.neoforged", "net.fabricmc",
                    "com.mojang", "com.modporter.generated", "java", "javax", "kotlin")
SDK_PACKAGE = ("org.spongepowered", "cpw.mods", "org.joml")


def target_literals(text, code, pairs):
    def operands():
        for pattern in (DIRECT, REVERSE, EQUALS):
            for match in pattern.finditer(code):
                yield match.start(match.lastgroup), match[0]
        for selector in SELECT.finditer(code):
            for match in CASE.finditer(code, selector.end(), pairs.get(selector.end() - 1, selector.end())):
                for token in MARKER.finditer(code, match.start(), match.end()):
                    yield token.start(), selector[0]
        for member in MEMBERSHIP.finditer(code):
            end = pairs.get(member.end() - 1, member.end())
            for match in MARKER.finditer(code, member.end(), end):
                yield match.start(), member[0]

    for pos, comparison in operands():
        token = LEXEME.match(text, pos)
        if not token or not token[0].startswith('"'):
            continue
        literal = token[0].strip('"')
        if literal in {"", ".", ".."} or "$" in literal:
            continue
        if re.search(r'\bmatches\s*\(', comparison, re.I) and not re.fullmatch(r'[\w.-]+', literal):
            continue
        identity = re.findall(IDENTITY, comparison, re.I)[-1].lower()
        if re.search(r'package(?:name)?\b|pkg\b', identity) or ("." in literal and "namespace" in identity):
            if ("namespace" not in identity and
                    any(literal == prefix or literal.startswith(prefix + ".") for prefix in SDK_PACKAGE)):
                continue
            if (literal in {"net", "org", "client", "client."} or re.fullmatch(r'\.\w+', literal)
                    or any(literal == prefix or literal.startswith(prefix + ".") for prefix in PLATFORM_PACKAGE)):
                continue
        elif literal in PLATFORM_ID:
            continue
        yield pos, token.end()


WRITE = re.compile(
    r'\bFiles\s*\.\s*(?:write(?:String)?|newBufferedWriter|newOutputStream|copy|move|delete(?:IfExists)?|'
    r'create(?:File|Director(?:y|ies)))\s*\(|'
    r'\b(?:writeText|writeBytes|writeLines|writeString|writeFile|appendText|appendBytes|deleteRecursively|'
    r'deleteIfExists|renameTo|moveTo|copyTo|createNewFile)\s*\(|\bdelete\s*\((?=\s*\))')
GATE = re.compile(
    r'\b(?:require(?:NotNull)?|check(?:NotNull)?|validate\w*|verify\w*|reparse\w*|accept(?:ed)?|'
    r'reject(?:ed)?|refuse(?:d)?|RuleRefusal|has(?:Blocking)?Refusals?)\s*\('
    r'|\brefusals?\s*(?:\+=|\.\s*(?:add(?:All)?|isNotEmpty|isEmpty)\s*\()'
    r'|\bif\s*\(\s*!\s*(?:\w+\.)*(?:accepted|valid|validated|approved|isValid|isAccepted)\b')
IF = re.compile(r'\bif\s*\(')
BLOCKING_EXIT = re.compile(r'\s*\{?\s*(?:throw\b|return\s+(?:false|REJECT|REFUSED)\b)')
METHOD = re.compile(r'\b(?:fun\s+(?:<[^{}()]+>\s*)?[\w.]+|'
                    r'[\w.<>?\[\]]+\s+(?!(?:if|for|while|when|switch|catch)\b)\w+)\s*\(')
BODY = re.compile(r'\s*(?::\s*[\w.<>?, \t]+|throws\s+[\w., \t]+)?\s*\{')
PATH_EXPR = re.compile(r'(?<![\w.])(\w+)(?:\s*\.\s*resolve\s*\(\s*(@|\w+\.fileName)\s*\))?')
PATH_RECEIVER = re.compile(PATH_EXPR.pattern + r'\s*\.\s*$')
TEMP_CREATE = re.compile(r'(?:java\.nio\.file\.)?Files\s*\.\s*createTemp(File|Directory)\s*\(')
ELSE_BLOCK = re.compile(r'\}\s*else\s*\{')
ATOMIC_REPLACE = r'(?:\w+\.)*ATOMIC_MOVE\s*,\s*(?:\w+\.)*REPLACE_EXISTING\s*\)'
REPLACE_AND_RETIRE = re.compile(
    r'Files\.move\(\s*\w+\s*,\s*(?P<file>\w+)\s*,\s*' + ATOMIC_REPLACE +
    r'\s*}?\s*(?P<journal>\w+)\.add\(\s*(?P<key>\w+)\s*\)\s*}\s*'
    r'(?P<stale>check\(\s*(?P<test>\w+)\(\s*(?P<old>\w+)\s*\)\s*\))\s*(?:\{\s*@\s*}\s*)?'
    r'(?P<retire>Files\.delete\(\s*(?P<root>\w+)\.resolve\(\s*(?P=old)\s*\)\s*\))')
REVERSE_CATCH = re.compile(
    r'\s*catch\s*\(\s*(?P<failure>\w+)\s*:\s*(?:Exception|Throwable)\s*\)\s*(?P<body>\{)\s*'
    r'(?P<journal>\w+)\.asReversed\(\)\.forEach\s*(?P<loop>\{)\s*(?P<key>\w+)\s*->')
RESTORE = re.compile(r'Files\.move\(\s*\w+\(\s*(?P<key>\w+)\s*,\s*(?P<before>\w+)\.getValue\((?P=key)\)'
                     r'\s*\)\s*,\s*(?P<file>\w+)\s*,\s*' + ATOMIC_REPLACE)


def recovery_checks(code, pairs, scope, journaled):
    """Pair a journalled atomic replace with its own stale-input and restoration probes only."""
    for attempt in re.finditer(r'\btry\s*\{', code):
        end = pairs.get(attempt.end() - 1)
        catch = REVERSE_CATCH.match(code, end + 1) if end is not None else None
        if not catch:
            continue
        reverse_end = pairs.get(catch.start("loop"))
        catch_end = pairs.get(catch.start("body"))
        if reverse_end is None or catch_end is None or not re.fullmatch(
                rf'\s*throw\s+(?:\w+\(\s*@\s*,\s*{catch["failure"]}\s*\)|{catch["failure"]})\s*;?\s*',
                code[reverse_end + 1:catch_end]):
            continue
        restore = RESTORE.search(code, catch.end(), reverse_end)
        if not restore or restore["key"] != catch["key"]:
            continue
        key, file, before = restore["key"], restore["file"], restore["before"]
        readback = re.compile(rf'\s*(?P<check>check\(\s*Files\.readString\({file}\)\s*==\s*'
                              rf'{before}\.getValue\({key}\)\s*\))').match(code, restore.end(), reverse_end)
        if readback:
            journaled.add(restore.start())
            yield restore.start(), readback.start("check")
        owner = scope(attempt.start())
        publish = REPLACE_AND_RETIRE.search(code, attempt.end(), end)
        if (not owner or not publish or publish["journal"] != catch["journal"] or publish["key"] != key
                or publish["file"] != file or code[publish.end():end].strip()):
            continue
        destination = rf'val\s+{file}\s*=\s*{publish["root"]}\.resolve\({key}\)'
        publishing = code[attempt.end():publish.start()]
        if not re.search(destination, publishing):
            continue
        # Require a direct restore or the exact opposite arm of a link/delete pair.
        # A restore hidden behind a second condition cannot protect publication.
        rollback = re.fullmatch(
            r'\s*(?:try\s*\{\s*)?' + destination + r'\s*'
            rf'(?:(?P<bytes>check\(\s*Files\.readString\({file}\)\s*==\s*\w+\.getValue\({key}\)\s*\))'
            r'\s*(?:\{\s*@\s*}\s*)?)?'
            rf'(?:if\s*\(\s*{key}\s*==\s*(?P<link>\w+)\s*\)\s*\{{\s*'
            rf'(?P<same>check\(\s*Files\.isSameFile\({file},\s*\w+\.getValue\({key}\)\)\s*\))\s*'
            rf'Files\.delete\({file}\)\s*}}\s*else\s*\{{\s*)?', code[catch.end():restore.start()])
        if not rollback or (rollback["link"] and not re.search(
                rf'if\s*\(\s*{key}\s*==\s*{rollback["link"]}\s*\)\s*\{{\s*Files\.createLink\({file},\s*\w+\)'
                r'\s*}\s*else\s*\{', publishing)):
            continue
        # The stale check must read the same preimage used to restore the replaced file.
        probe = (rf'\bfun\s+{publish["test"]}\(\s*{key}\s*:\s*String\s*\)\s*:\s*Boolean\s*\{{\s*'
                 + destination + rf'\s*return\s+(?:Files\.isRegularFile\({file}(?:,\s*NOFOLLOW_LINKS)?\)\s*&&\s*)?'
                 + rf'(?:{file}\.toRealPath\(\)\s*==\s*{file}\s*&&\s*)?'
                 + rf'Files\.readString\({file}\)\s*==\s*{before}\.getValue\({key}\)\s*}}')
        if not re.search(probe, code[owner[0]:attempt.start()]):
            continue
        journaled.update((publish.start(), restore.start()))
        yield publish.start(), publish.start("stale")
        probes = [catch.end() + rollback.start(name) for name in ("bytes", "same") if rollback[name]]
        if readback:
            probes.append(readback.start("check"))
        for check in probes:
            for write in (publish.start(), publish.start("retire")):
                yield write, check


PUBLISH = re.compile(
    r'\bFiles\s*\.\s*(?P<file>writeString|write|move|copy|newOutputStream|newBufferedWriter)\s*\('
    r'|\b(?P<extension>writeText|writeBytes|writeLines|appendText|appendBytes|copyTo|outputStream|bufferedWriter|'
    r'FileOutputStream|FileWriter)\s*\('
    r'|\b(?P<stream>\w+)\s*\.\s*(?:write|append|appendLine)\s*\(')
STREAM_NAME = re.compile(r'out|output|stream|writer|os|fos|\w*(?:OutputStream|Writer)')
LOOP = re.compile(r'\b(?:for|while)\s*\(|\bdo\b|\.\s*(?:forEachOrdered|(?:forEach|onEach|flatMap|map)'
                  r'(?:Indexed)?(?:NotNull)?)\s*(?:\{|\()')
FAILURE = re.compile(r'\s*catch\s*\(\s*(?:(\w+)\s*:\s*(?:Throwable|Exception|IOException)'
                     r'|(?:Throwable|Exception|IOException)\s+(\w+))\s*\)\s*\{')


STATEMENT_BREAK = re.compile(r'[;\n}]|\belse\b|[({]|\Z')


def statement(code, pairs, pos):
    """Return the span of a block or one statement, skipping nested call arguments."""
    start = re.compile(r'\s*').match(code, pos).end()
    if code.startswith("{", start) and start in pairs:
        return start, pairs[start] + 1
    token = STATEMENT_BREAK.search(code, start)
    while token.start() in pairs:
        token = STATEMENT_BREAK.search(code, pairs[token.start()] + 1)
    return start, token.start()


def loop_bodies(code, pairs):
    tails = set()
    for loop in LOOP.finditer(code):
        if loop.start() in tails:
            continue
        if loop[0] == "do":
            start, end = statement(code, pairs, loop.end())
            yield start, end
            tail = re.compile(r'[;\s]*(while)\s*\(').match(code, end)
            if tail:
                tails.add(tail.start(1))
            continue
        start = loop.end() - 1
        if start not in pairs:
            continue
        if code[start] == "{" or "." in loop[0]:
            yield start + 1, pairs[start]
            continue
        yield statement(code, pairs, pairs[start] + 1)


def call_args(code, pairs, call):
    """Split only top-level arguments, keeping nested path and staging calls intact."""
    start = pos = call.end()
    end = pairs[call.end() - 1]
    while pos < end:
        if code[pos] == ",":
            yield code[start:pos].strip()
            start = pos + 1
        pos = pairs.get(pos, pos) + 1
    yield code[start:end].strip()


def restores_preimage(operation, options):
    """Only default writes implicitly truncate. Explicit options must prove replacement."""
    args = [arg.strip() for arg in options.split(",")[1:]]
    if operation == "move":
        allowed = r'(?:(?:java\.nio\.file\.)?StandardCopyOption\.)?(REPLACE_EXISTING|ATOMIC_MOVE)'
        required = "REPLACE_EXISTING"
    else:
        if operation == "writeString" and args and re.fullmatch(
                r'(?:(?:java\.nio\.charset\.)?StandardCharsets\.|Charsets\.)?UTF_8', args[0]):
            args.pop(0)
        if not args:
            return True
        allowed = r'(?:(?:java\.nio\.file\.)?StandardOpenOption\.)?(TRUNCATE_EXISTING|CREATE|WRITE|SYNC|DSYNC)'
        required = "TRUNCATE_EXISTING"
    return all(re.fullmatch(allowed, arg) for arg in args) and any(
        arg.split(".")[-1] == required for arg in args)


LOCAL_VALUE = re.compile(r'\b(?:val|var)\s+(\w+)\s*(?::\s*[\w.,<>? \t]+)?=\s*')


def out_of_scope(code, pairs, declaration, pos):
    return any(code[i] == "{" and i < declaration < j < pos for i, j in pairs.items())


def journal_bindings(code, pairs, pos, journal):
    """Direct aliases share identity in either direction. Views follow their source."""
    links, values = defaultdict(set), {}
    for decl in LOCAL_VALUE.finditer(code, 0, pos):
        if out_of_scope(code, pairs, decl.start(), pos):
            continue
        start, end = statement(code, pairs, decl.end())
        value = code[start:end].strip()
        while value.startswith("(") and pairs.get(start) == start + len(value) - 1:
            start = re.compile(r'\s*').match(code, start + 1).end()
            value = value[1:-1].strip()
        root = re.match(r'\(*\s*(\w+)\b', value)
        if root:
            links[root[1]].add(decl[1])
            if value == root[1]:
                links[decl[1]].add(value)
        values[decl[1]] = values.get(value, value)
    aliases, pending = {journal}, [journal]
    while pending:
        for name in links[pending.pop()] - aliases:
            aliases.add(name)
            pending.append(name)
    return aliases, values


def single_visit_batch(header, target, values):
    """A map overwrites the first preimage on a second visit. A reverse list retains both."""
    loop = re.fullmatch(rf'\s*for\s*\(\s*{target}\s+in\s+(.+)\)\s*\{{\s*', header, re.S)
    if not loop:
        loop = re.fullmatch(rf'\s*(.+)\.\s*(?:forEach|onEach|map)\s*\{{\s*{target}\s*->\s*', header, re.S)
    if not loop:
        return False
    batch = loop[1].strip()
    batch = values.get(batch, batch)
    # Preserve the existing named-batch contract. Check visible initializers and
    # require any deduplication to cover the whole batch, not just its last term.
    if re.fullmatch(r'\w+', batch) or re.fullmatch(
            r'[\w.]+(?:\s*\([^()]*\))?\s*\.\s*(?:distinct|toSet)\s*\(\s*\)', batch):
        return True
    literal = re.fullmatch(r'(?:kotlin\.collections\.)?(\w+Of)\s*(?:<[^>]+>)?\s*\(([^()]*)\)', batch)
    if not literal:
        return False
    if literal[1] in {"setOf", "linkedSetOf", "mutableSetOf"}:
        return True
    items = [s.strip() for s in literal[2].rstrip().rstrip(",").split(",")]
    return (literal[1] in {"listOf", "mutableListOf", "arrayOf", "sequenceOf"}
            and all(re.fullmatch(r'\w+', s) for s in items)
            and len({values.get(s, s) for s in items}) == len(items))


def journal_sites(code, pairs, loops):
    """Recognize bounded preimage/restore pairs. Never exempt a whole method or catch."""
    for attempt in re.finditer(r'\btry\s*\{', code):
        end = pairs.get(attempt.end() - 1)
        catch = FAILURE.match(code, end + 1) if end is not None else None
        if not catch or catch.end() - 1 not in pairs:
            continue
        failure = catch[1] or catch[2]
        handler = code[catch.end():pairs[catch.end() - 1]]
        # A single replacement guarded by moving the old target aside and putting it back.
        move = r'Files\s*\.\s*move\(\s*(\w+)\s*,\s*(\w+)\s*(?:,\s*[\w.,\s]+)?\)\s*;?\s*'
        prior = re.search(move + r'\Z', code[:attempt.start()])
        install = re.fullmatch(r'\s*' + move, code[attempt.end():end])
        restore = re.fullmatch(r'\s*' + move + rf'throw\s+{failure}\s*;?\s*', handler)
        if (prior and install and restore and not any(i <= prior.start() < j for i, j in loops)
                and not re.search(r'\bif\s*\([^{};\n]*\)\s*$', code[:prior.start()])
                and prior[1] == install[2] == restore[2]
                and prior[2] == restore[1] and prior[2] not in install.groups()):
            yield prior.start()
            yield attempt.end() + install[0].index("Files")
            yield catch.end() + restore[0].index("Files")

        # Record the old bytes before a possibly partial write. Restore the same
        # journal in reverse order on failure, then propagate the original error.
        rollback = re.fullmatch(
            r'\s*(?:for\s*\(\s*\((\w+),\s*(\w+)\)\s+in\s+(\w+)(?:\.entries\.toList\(\))?\.asReversed\(\)\s*\)\s*\{'
            r'|(\w+)(?:\.entries\.toList\(\))?\.asReversed\(\)\.forEach\s*\{\s*\((\w+),\s*(\w+)\)\s*->)'
            r'\s*(?P<restore>Files\.(?P<op>writeString|write|move)\(\s*(?P<a>\w+)\s*,\s*(?P<b>\w+)'
            r'(?P<options>(?:\s*,\s*[\w.]+)*)\s*\))'
            rf'\s*;?\s*}}\s*;?\s*throw\s+{failure}\s*;?\s*', handler)
        if not rollback or not restores_preimage(rollback["op"], rollback["options"]):
            continue
        path, old, journal = rollback[1] or rollback[5], rollback[2] or rollback[6], rollback[3] or rollback[4]
        moving = rollback["op"] == "move"
        if (rollback["a"], rollback["b"]) != ((old, path) if moving else (path, old)):
            continue
        # Only the recognized capture may reference this journal in the try.
        # A second reference could shadow it, leak a mutable view or destroy an entry.
        aliases, values = journal_bindings(code, pairs, attempt.start(), journal)
        uses = list(re.compile(r'\b(?:' + '|'.join(aliases) + r')\b').finditer(code, attempt.end(), end))
        if len(uses) != 1 or failure == journal:
            continue
        if moving:
            save = (r'Files\.copy\(\s*(?P<target>\w+)\s*,\s*(?P<backup>\w+)\s*,\s*'
                    r'(?:(?:java\.nio\.file\.)?StandardCopyOption\.)?REPLACE_EXISTING\s*\)\s*;?\s*')
            value = r'(?P=backup)'
        else:
            save = ""
            read = "readString" if rollback["op"] == "writeString" else "readAllBytes"
            value = rf'Files\.{read}\(\s*(?P=target)\s*\)'
        key = r'(?P=target)' if moving else r'(?P<target>\w+)'
        capture = re.compile(save + rf'\b{journal}(?:(?P<index>\s*\[\s*)|\.add\(\s*|\s*\+=\s*){key}'
                             rf'(?:\s*]\s*=|\s+to)\s*{value}\s*\)?\s*;?\s*'
                             r'(?P<write>Files\.(?:writeString|write|move)\s*\()')
        for record in capture.finditer(code, attempt.end(), end):
            loop = next((i for i, j in reversed(loops) if attempt.end() <= i <= record.start() < j <= end), None)
            if loop is None:
                continue
            if record["index"] or ".entries.toList()" in handler:
                if not single_visit_batch(code[attempt.end():record.start()], record["target"], values):
                    continue
            # Require the capture at loop entry. An unbraced multiline condition
            # can otherwise guard just the read, leaving the write unconditional.
            entry = r'\s*(?:\{\s*)?(?:(?:\w+|\([\w,\s]+\))\s*->\s*)?'
            if moving:
                entry += rf'val\s+{record["backup"]}\s*=\s*Files\.createTempFile\('
                create = re.compile(entry).match(code, loop, record.start())
                if not create or record["backup"] == record["target"]:
                    continue
                close = pairs.get(create.end() - 1)
                if close is None or not re.fullmatch(r'\s*;?\s*', code[close + 1:record.start()]):
                    continue
            elif not re.fullmatch(entry, code[loop:record.start()]):
                continue
            write = PUBLISH.match(code, record.start("write"))
            if not write or write.end() - 1 not in pairs:
                continue
            args = list(call_args(code, pairs, write))
            if len(args) >= 2 and args[int(write["file"] == "move")] == record["target"]:
                if moving:
                    yield record.start()
                yield write.start()
                yield catch.end() + rollback.start("restore")


def exclusive_arms(code, pairs, scope):
    """Keep both braced and single-statement alternatives disjoint."""
    attempts = [(m.end(), pairs[m.end() - 1]) for m in re.finditer(r'\btry\s*\{', code)
                if m.end() - 1 in pairs]
    catch = re.compile(r'\s*catch\s*\([^()]*\)\s*\{')
    cleanup = []
    for _, close in attempts:
        first = close + 1
        while (handler := catch.match(code, close + 1)) and handler.end() - 1 in pairs:
            close = pairs[handler.end() - 1]
        final = re.compile(r'\s*finally\s*\{').match(code, close + 1)
        if final and final.end() - 1 in pairs:
            cleanup.append((first, close, final.end(), pairs[final.end() - 1]))
    for guard in IF.finditer(code):
        close = pairs.get(guard.end() - 1)
        if close is None:
            continue
        start, end = statement(code, pairs, close + 1)
        other = re.compile(r'\s*;?\s*else\b').match(code, end)
        if other:
            yield start, end, *statement(code, pairs, other.end())
        elif code.startswith("{", start) and re.search(r'(?:^|[;\n])\s*(?:return|throw)\b[^;{}\n]*;?\s*}$',
                                                       code[start:end]):
            owner = scope(start)
            if owner:
                # Exiting a try can transfer control to its handlers. Exiting a
                # catch skips the remaining statements but still runs finally.
                limit = min((j for i, j in attempts if owner[0] <= i <= start < j), default=owner[1])
                cursor = end
                for i, j, begin, close in reversed(cleanup):
                    if owner[0] <= i <= start < j and close < limit:
                        yield start, end, cursor, begin
                        cursor = close + 1
                yield start, end, cursor, limit
    # A lone direct move can only enter catch on failure. Any subsequent
    # operation (including an enclosing call) could throw after a successful move.
    for begin, close in attempts:
        only = re.compile(r'\s*Files\s*\.\s*move\s*\(').match(code, begin)
        if (not only or only.end() - 1 not in pairs
                or code[pairs[only.end() - 1] + 1:close].strip(" \t\r\n;")):
            continue
        handler = catch.match(code, close + 1)
        if handler and handler.end() - 1 in pairs:
            yield begin, close, handler.end(), pairs[handler.end() - 1]


STREAM_ADAPTER = re.compile(r'\s*\.\s*(?:writer|bufferedWriter|buffered)\s*\(')
STREAM_USE = re.compile(r'\s*\.\s*use\s*\{\s*(?:(\w+)\s*(?::[^{}]+)?->)?')


def stream_write(code, pairs, pos, owner, name):
    """Distinguish output handles from in-memory buffers and unrelated write methods."""
    prefix = code[owner[0] if owner else 0:pos]
    for opener in PUBLISH.finditer(code, owner[0] if owner else 0, pos):
        if (opener["file"] not in {"newOutputStream", "newBufferedWriter"}
                and opener["extension"] not in {"outputStream", "bufferedWriter", "FileOutputStream", "FileWriter"}):
            continue
        close = pairs.get(opener.end() - 1)
        while close is not None and (adapter := STREAM_ADAPTER.match(code, close + 1, pos)):
            close = pairs.get(adapter.end() - 1)
        use = STREAM_USE.match(code, close + 1, pos) if close is not None else None
        if use and (use[1] or "it") == name and pos < pairs.get(code.index("{", close, use.end()), 0):
            return True
    if re.search(rf'\b{name}\s*=\s*(?:Files\s*\.\s*new(?:OutputStream|BufferedWriter)|'
                 rf'(?:new\s+)?File(?:OutputStream|Writer)|\w+\.(?:outputStream|bufferedWriter))\s*\(', prefix):
        return True
    buffer = (rf'\b(?:val|var|StringBuilder|StringBuffer|StringWriter|ByteArrayOutputStream)\s+{name}\s*=\s*'
              r'(?:new\s+)?(?:java\.(?:io|lang)\.)?(?:ByteArrayOutputStream|StringWriter|StringBuilder|StringBuffer)\s*\(')
    return STREAM_NAME.fullmatch(name) and not re.search(buffer, prefix)


def private_destination(text, code, pairs, owner, pos, argument=None):
    """Prove local creation of a temporary file or a child of a fresh directory."""
    if not owner or "createTemp" not in code[owner[0]:pos]:
        return False
    if argument is None:
        dest = PATH_RECEIVER.search(code, max(owner[0], pos - 256), pos)
    else:
        dest = PATH_EXPR.match(code, argument)
        if dest and not re.compile(r'\s*[,)]').match(code, dest.end()):
            return False
    return private_path(text, code, pairs, owner, pos, dest)


def private_path(text, code, pairs, owner, pos, dest):
    if not dest:
        return False
    name, child = dest.groups()
    if child == "@":
        # An absolute path or parent traversal can escape a temporary directory.
        literal = LEXEME.match(text, dest.start(2))
        if not literal or not re.fullmatch(r'"(?!\.{1,2}")[\w.-]+"', literal[0]):
            return False
    declaration = re.compile(rf'\b(?:val\s+{name}\s*(?::\s*Path)?|(?:final\s+)?Path\s+{name})\s*=\s*')
    for decl in reversed(list(declaration.finditer(code, owner[0], pos))):
        if out_of_scope(code, pairs, decl.start(), pos):
            continue
        create = TEMP_CREATE.match(code, decl.end())
        if create:
            end = pairs.get(create.end() - 1)
            if end is None or (child and create[1] != "Directory"):
                return False
        else:
            resolved = PATH_EXPR.match(code, decl.end())
            if not resolved or not resolved[2] or child:
                return False
            end = resolved.end() - 1
            if not private_path(text, code, pairs, owner, decl.start(), resolved):
                return False
        if not re.compile(r'[ \t\r]*(?:;|\n(?!\s*\.)|})').match(code, end + 1):
            return False
        destructure = re.compile(rf'\b(?:val|var)\s*\([^()]*\b{name}\b[^()]*\)\s*=')
        if any(not out_of_scope(code, pairs, m.start(), pos) for m in destructure.finditer(code, end + 1, pos)):
            return False
        params = re.compile(rf'\{{[\w,():.<>?\s]*\b{name}\b[\w,():.<>?\s]*->')
        if any(pairs.get(m.start(), pos) >= pos for m in params.finditer(code, end + 1, pos)):
            return False
        shadow = (rf'\b{name}\s*=(?!=)|\b(?:val|var|Path)\s+{name}\b|'
                  rf'\bfor\s*\([^{{}};]*\b{name}\b[^{{}};]*\bin\b')
        return not re.search(shadow, code[end + 1:pos])
    return False


def publication_risks(text, code, pairs, scope, journaled):
    """Detect partial publication even after the last gate, or in a gate-free helper."""
    calls = [m for m in PUBLISH.finditer(code) if m.end() - 1 in pairs]
    if not calls:
        return {}
    loops = list(loop_bodies(code, pairs))
    protected = journaled | set(journal_sites(code, pairs, loops))
    alternatives = list(exclusive_arms(code, pairs, scope)) if sum(m["file"] == "move" for m in calls) > 1 else []
    risks, moves = {}, defaultdict(list)
    for call in calls:
        pos, close = call.start(), pairs[call.end() - 1]
        args = list(call_args(code, pairs, call))
        if pos in protected:
            continue
        owner = scope(pos)
        moving = call["file"] == "move"
        loop = next((start for start, end in reversed(loops) if start <= pos < end and scope(start) == owner), None)
        if loop is None and not moving:
            continue
        if call["file"] in {"move", "copy"}:
            if len(args) < 2:
                continue
            dest = args[1]
        elif call["stream"]:
            if not stream_write(code, pairs, pos, owner, call["stream"]):
                continue
        if moving:
            replace = any(re.fullmatch(r'(?:\w+\.)*REPLACE_EXISTING', opt) for opt in args[2:])
            for first, src, dst, replaced in moves[owner]:
                if any(a <= first < b and c <= pos < d for a, b, c, d in alternatives):
                    continue
                if (replaced and replace) or ((replace or replaced) and (dst == args[0] or src == dest)):
                    if first not in risks or risks[first][1] == "unjournaled_loop":
                        risks[first] = close + 1, "sequential_replace"
            moves[owner].append((pos, args[0], dest, replace))
        if loop is None:
            continue
        if not moving and not call["stream"]:
            argument = None
            if call["file"] or call["extension"] in {"copyTo", "FileOutputStream", "FileWriter"}:
                start = call.end()
                if call["file"] == "copy":
                    start = code.index(",", start + len(args[0]), close) + 1
                argument = re.compile(r'\s*').match(code, start).end()
            if private_destination(text, code, pairs, owner, pos, argument):
                continue
        risks[pos] = close + 1, "unjournaled_loop"
    return risks


def early_mutations(code, pairs, reasons=None, text=None):
    """Compare writes and later gates within one method, including nested control blocks."""
    writes = list(WRITE.finditer(code))
    if not writes and not PUBLISH.search(code):
        return
    gates = [gate for gate in GATE.finditer(code)
             if not re.search(r'\bfun\s+$', code[max(0, gate.start() - 16):gate.start()])]
    for guard in IF.finditer(code):
        close = pairs.get(guard.end() - 1)
        if close is not None and BLOCKING_EXIT.match(code, close + 1):
            gates.append(guard)
    methods = []
    for header in METHOD.finditer(code):
        close = pairs.get(header.end() - 1)
        body = BODY.match(code, close + 1) if close is not None else None
        if body and body.end() - 1 in pairs:
            methods.append((body.end(), pairs[body.end() - 1]))

    def scope(pos):
        return next((span for span in reversed(methods) if span[0] <= pos < span[1]), None)

    journaled = set()
    recovery = set(recovery_checks(code, pairs, scope, journaled)) if "asReversed" in code else set()
    # A write in the success arm cannot reach a refusal confined to the opposite arm.
    opening = {end: start for start, end in pairs.items()}
    alternatives = [(opening[m.start()], m.start(), pairs[m.end() - 1])
                    for m in ELSE_BLOCK.finditer(code) if m.start() in opening and m.end() - 1 in pairs]
    risks = publication_risks(text or code, code, pairs, scope, journaled)
    gates.sort(key=lambda match: match.start())
    for write in writes:
        owner = scope(write.start())
        # A staged write is private. Moving the temporary file onto an input is publication.
        if "move" not in write[0] and "copy" not in write[0] and "rename" not in write[0]:
            argument = re.compile(r'\s*').match(code, write.end()).end() if "Files" in write[0] else None
            if private_destination(text or code, code, pairs, owner, write.start(), argument):
                continue
        for gate in gates:
            if gate.start() <= pairs.get(write.end() - 1, write.start()) or scope(gate.start()) != owner:
                continue
            if any(start < write.start() < split < gate.start() < end for start, split, end in alternatives):
                continue
            if (write.start(), gate.start()) in recovery:
                continue
            risks.pop(write.start(), None)
            yield write.start(), gate.end()
            break
    for pos, (end, reason) in risks.items():
        if reasons is not None:
            reasons[pos] = reason
        yield pos, end


def source_findings(text, code, reasons=None):
    pairs = delimiters(code)
    for start, end in soft_handlers(code, pairs):
        yield "silent_fallback", start, end
    for match in FALLBACK_BRANCH.finditer(code):
        if not re.search(r'\bfun\s+$', code[max(0, match.start() - 16):match.start()]):
            yield "silent_fallback", match.start(), match.end()
    for start, end in target_literals(text, code, pairs):
        yield "hardcoded_target", start, end
    for start, end in early_mutations(code, pairs, reasons, text):
        yield "early_mutation", start, end


def finding_key(rel, kind, text, start, end, reason=None):
    """Bind observations to full statement lines, or the whole file for nonlocal evidence."""
    if kind == "early_mutation" and not reason:
        # A staging name only strengthens fingerprint coverage. It never proves privacy.
        staging = r'\b(?:tmp|temp|temporary|stage|staged|staging|scratch)(?:File|Path|Dir|Root)?\b'
        if (re.match(r'Files\s*\.\s*copy\s*\(', text[start:end])
                or re.match(r'Files\s*\.\s*(?:write\w*|createFile)\s*\(\s*' + staging, text[start:end])
                or re.match(r'write\w*\s*\(', text[start:end]) and re.search(
                    staging + r'(?:\s*\.\s*resolve\([^()]*\))?\s*\.\s*$', text[max(0, start - 256):start])):
            reason = "destination_before_gate"
    if reason:
        # A journal or loop can change far from a write. Bind new publication
        # observations to the complete file and distinguish identical statements.
        signature = f"{reason}:{start}:{end}:{digest(text.encode('utf-8'))}"
        return f"{kind}:{rel}#{digest(signature.encode('utf-8'))}"
    line = text.rfind("\n", 0, start)
    first = text.rfind("\n", 0, max(0, line)) + 1
    last = text.find("\n", end)
    snippet = text[first:last if last >= 0 else len(text)]
    # Two operands on the same line are distinct sites. Ignore unrelated line shifts.
    signature = f"{start - first}:{end - first}:{snippet}"
    return f"{kind}:{rel}#{digest(signature.encode('utf-8'))}"


REFERENCE = r'\w+(?:\s*\.\s*\w+)*'
SET_CALL = re.compile(r'(?:(?:kotlin\.collections\.)?(?:setOf|linkedSetOf|mutableSetOf)(?:\s*<\s*String\s*>)?'
                      r'|(?:java\.util\.)?Set\s*\.\s*of)\s*\(')
TERM = re.compile(SET_CALL.pattern + r'[^()]*\)|@|' + REFERENCE)
VALUE = re.compile(r'(?:' + TERM.pattern + r')(?:\s*\+\s*(?:' + TERM.pattern + r'))*(?=[ \t\r]*(?:[,;}\n]|$))')
FIELD = re.compile(r'\b(?:const\s+)?val\s+(\w+)\s*(?::\s*(?:String|Set\s*<\s*String\s*>)\s*)?=\s*'
                   r'|\b(?:static\s+final|final\s+static)\s+(?:String|(?:java\.util\.)?Set\s*<\s*String\s*>)\s+(\w+)\s*=\s*')
ID_INITIALIZER = (r'\bregisteredRuleIds\b(?:\s*:\s*' + REFERENCE + r'(?:\s*<\s*' + REFERENCE + r'\s*>)?)?'
                  r'(?:\s*get\s*\(\s*\))?\s*=\s*')
IDS = re.compile(r'\boverride\s+(?:val|var)\s+' + ID_INITIALIZER +
                 r'|\bgetRegisteredRuleIds\s*\(\s*\)\s*\{\s*return\s+')
TYPE = re.compile(r'\b(?:class|object|interface)\s+(\w+)')
CONSTRUCTOR_MODIFIER = re.compile(r'\s*(?:@[\w.]+(?:\s*\()?|(?:private|protected|internal|public)\b)')
CONSTRUCTOR = re.compile(r'\s*(?:constructor\s*)?\(')
TYPE_BODY = re.compile(r'\s*(?:(?::|implements\b|extends\b)[^{};]*)?\{')
CHOICE = re.compile(r'if\s*\(\s*\w+\s*\)\s*(\w+)\s+else\s+(\w+)(?=[ \t\r]*(?:[;}\n]|$))')
Expression = namedtuple("Expression", "text code pos package owners imports")


def forwarded_ids(code, pairs):
    """Recognize a typed pass/plan wrapper, not arbitrary unknown field references."""
    if ".registeredRuleIds" not in code:
        return
    wrapper = re.compile(
        r'\bclass\s+\w+\s*\(\s*(?:private\s+)?val\s+(?P<steps>\w+)\s*:\s*List\s*<\s*Pair\s*<\s*Pass\s*,'
        r'\s*\([^()]*\)\s*->\s*\w+\s*>\s*>\s*\)\s*\{')
    for match in wrapper.finditer(code):
        body = pairs.get(match.end() - 1, match.end())
        mapping = re.compile(
            rf'=\s*{match["steps"]}\.mapIndexed\s*\{{\s*\w+\s*,\s*\((\w+)\s*,\s*_\)\s*->\s*'
            r'object\s*:\s*(?:ProjectScoped)?Pass\s*\{')
        for entry in mapping.finditer(code, match.end(), body):
            end = pairs.get(entry.end() - 1, entry.end())
            header = re.compile(
                rf'\s*(?:override\s+val\s+(\w+)\s*=\s*{entry[1]}\.\1\s+)*'
                rf'override\s+val\s+registeredRuleIds\s*=\s*(?P<ids>{entry[1]}\.registeredRuleIds)\s*(?=override|\Z)')
            direct = header.match(code, entry.end(), end)
            if direct:
                yield direct.start("ids")


def registration_index(sources):
    """Index definitions per component. Bind references in the declaring file's scope."""
    fields, registrations = defaultdict(list), []
    for text, code in sources.values():
        if not re.search(r'\b(?:registeredRuleIds|getRegisteredRuleIds|const\s+val|static\s+final|final\s+static|'
                         r'val\s+\w+\s*(?::\s*Set\b|=\s*(?:setOf|linkedSetOf|mutableSetOf)))', code):
            continue
        package = re.search(r'\bpackage\s+([\w.]+)', code)
        package = package[1] + "." if package else ""
        imports = re.findall(r'\bimport\s+(?:static\s+)?([\w.]+(?:\*)?)(?:\s+as\s+(\w+))?', code)
        pairs = delimiters(code)
        types = {m.end() - 1: "" for m in re.finditer(r'\bcompanion\s+object\s*\{', code)}
        for header in TYPE.finditer(code):
            start = after_constructor(code, pairs, header.end())
            body = TYPE_BODY.match(code, start)
            if body:
                types[body.end() - 1] = header[1]
        owners = [(start, pairs[start], name) for start, name in sorted(types.items()) if name and start in pairs]

        def context(pos):
            classes = tuple(name for begin, end, name in owners if begin <= pos < end)
            return Expression(text, code, pos, package, classes, imports)

        # Exclude function locals, including shadows of imported constants.
        blocks = iter(sorted((start, end) for start, end in pairs.items() if code[start] == "{" and start not in types))
        block = next(blocks, None)
        for decl in FIELD.finditer(code):
            while block and block[1] < decl.start():
                block = next(blocks, None)
            name = decl[1] or decl[2]
            if name == "registeredRuleIds" or (block and block[0] < decl.start()):
                continue
            entry = context(decl.end())
            prefix = package + "".join(n + "." for n in entry.owners)
            fields[prefix + name].append(entry)
            if decl[2]:  # Java permits several field declarators after a single type.
                end = code.find(";", decl.end())
                for extra in re.finditer(r',\s*(\w+)\s*=\s*', code[decl.end():end]):
                    fields[prefix + extra[1]].append(context(decl.end() + extra.end()))
        forwarded = set(forwarded_ids(code, pairs))
        for decl in IDS.finditer(code):
            # Dynamic builders and method calls still need runtime registration evidence.
            if decl.end() not in forwarded and (SET_CALL.match(code, decl.end()) or VALUE.match(code, decl.end())):
                registrations.append(context(decl.end()))
    return fields, registrations


def registration_groups(sources, errors=None):
    """Resolve the static subset of registration expressions without executing backend code."""
    definitions, registrations = registration_index(sources)

    def resolve(name, ctx, stack):
        name = re.sub(r'\s+', '', name)
        first, _, rest = name.partition(".")
        explicit = {path + name[len(first):] for path, alias in ctx.imports
                    if (alias or path.split(".")[-1]) == first}
        require(len(explicit) <= 1, "ambiguous import")
        local = [{ctx.package + ".".join(ctx.owners[:i]) + "." + name} for i in range(len(ctx.owners), 0, -1)]
        stars = {path[:-1] + name for path, _ in ctx.imports if path.endswith(".*")}
        groups = [*local, explicit] if explicit else [*local, {ctx.package + name}, stars, {name} if rest else set()]
        for group in groups:
            matches = [key for key in group if key in definitions]
            if matches:
                require(len(matches) == 1, "ambiguous or missing import")
                key = matches[0]
                require(key not in stack and len(definitions[key]) == 1, "cyclic or ambiguous field")
                return evaluate(definitions[key][0], stack | {key})
        raise ValueError("unknown field")

    def atom(ctx, pos, end, stack):
        if ctx.code[pos] == "@":
            token = LEXEME.match(ctx.text, pos)
            require(token is not None, "invalid string")
            token = token[0]
            require(token.startswith('"') and "$" not in token, "nonconstant string")
            return token[3:-3] if token.startswith('"""') else json.loads(token)
        return resolve(ctx.code[pos:end], ctx, stack)

    def evaluate(ctx, stack):
        code, pos = ctx.code, ctx.pos
        # A field may select one of two constant IDs. Both must be unique across routes.
        choice = CHOICE.match(code, pos)
        if choice:
            return tuple(resolve(name, ctx, stack) for name in choice.groups())
        expr = VALUE.match(code, pos)
        require(expr is not None, "unsupported constant expression")
        result = None
        for term in TERM.finditer(code, pos, expr.end()):
            if "(" in term[0]:
                values = []
                begin = code.index("(", term.start()) + 1
                for arg in re.finditer(r'[^,]+', code[begin:term.end() - 1]):
                    operand = arg[0].strip()
                    if not operand:
                        continue
                    start = begin + arg.start() + arg[0].index(operand)
                    part = r'(?:@|' + REFERENCE + r')'
                    require(re.fullmatch(part + r'(?:\s*\+\s*' + part + r')*', operand), "unsupported set element")
                    parts = [atom(ctx, start + m.start(), start + m.end(), stack) for m in re.finditer(part, operand)]
                    if len(parts) > 1:
                        require(all(isinstance(i, str) for i in parts), "invalid string concatenation")
                    item = parts[0] if len(parts) == 1 else "".join(parts)
                    values.extend(item if isinstance(item, tuple) else (item,))
                value = tuple(values)
            else:
                value = atom(ctx, term.start(), term.end(), stack)
            if result is None:
                result = value
            elif isinstance(result, tuple):
                result += value if isinstance(value, tuple) else (value,)
            else:
                require(isinstance(value, str), "invalid string concatenation")
                result += value
        return result

    for ctx in registrations:
        try:
            values = evaluate(ctx, set())
            require(isinstance(values, tuple) and values and all(isinstance(v, str) for v in values),
                    "empty or invalid set")
            expr = VALUE.match(ctx.code, ctx.pos)
            yield bool(expr and re.fullmatch(REFERENCE, expr[0])), values
        except (ValueError, RecursionError):
            if errors is None:
                raise
            errors.append("unresolved or empty rule ID in pass registration")


def literal_registrations(sources):
    for _, values in registration_groups(sources):
        yield from values


DELEGATE = re.compile(
    r'\b(?:fun|class)\s+\w+\s*\(\s*(?:(?:private\s+)?val\s+)?(?P<pass>\w+)\s*:\s*(?:\w+\.)*Pass\s*,?\s*\)'
    r'\s*(?:(?::\s*(?:\w+\.)*(?:StagedProject)?Pass\s*)?(?:=|\{\s*return)\s*object\s*)?:\s*'
    r'(?:(?:\w+\.)*StagedProjectPass\s*,\s*)?(?:\w+\.)*Pass\s+by\s+(?P=pass)\b'
    r'(?:\s*,\s*(?:\w+\.)*ProjectScopedPass)?\s*(?P<body>\{|(?=\n|$))')


def delegated_wrappers(code):
    """Remove only the forwarding object from the registration check, never from source checks."""
    if not re.search(r'\bPass\s+by\b', code):
        return code
    pairs = delimiters(code)
    for wrapper in DELEGATE.finditer(code):
        end = pairs.get(wrapper.end() - 1) if wrapper["body"] else wrapper.end()
        if end is None:
            continue
        body = code[wrapper.end():end]
        if REGISTRATION.search(body) or re.search(r'\b(?:class|object)\b', body):
            continue
        code = code[:wrapper.start()] + " " * (end - wrapper.start()) + code[end:]
    return code


PASS_TYPES = {"Pass", "ProjectScopedPass", "StagedProjectPass", "OutcomeGatePass", "PlannedChangesAwarePass"}
SUPER_TYPE = re.compile(r'\s*(?::|,|\bextends\b|\bimplements\b)\s*(?:\w+\s*\.\s*)*(\w+)')
EMPTY_IDS = re.compile(ID_INITIALIZER +
                       r'(?:kotlin\.collections\.)?(?:emptySet|setOf)\s*(?:<[^>]+>)?\s*\(\s*\)')
PassDeclaration = namedtuple("PassDeclaration", "name abstract parents direct registered")


def skip_generics(code, pos):
    """Skip nested type arguments without consuming the following class declaration."""
    start = re.compile(r'\s*<').match(code, pos)
    if not start:
        return pos
    depth = 1
    for token in re.compile(r'<|(?<!-)>|[{};]').finditer(code, start.end()):
        if token[0] in "{};":
            break
        depth += 1 if token[0] == "<" else -1
        if not depth:
            return token.end()
    return pos


def after_constructor(code, pairs, pos):
    pos = skip_generics(code, pos)
    cursor = pos
    while modifier := CONSTRUCTOR_MODIFIER.match(code, cursor):
        cursor = modifier.end()
        if code[cursor - 1] == "(":
            if cursor - 1 not in pairs:
                return pos
            cursor = pairs[cursor - 1] + 1
    constructor = CONSTRUCTOR.match(code, cursor)
    if constructor and constructor.end() - 1 in pairs:
        return pairs[constructor.end() - 1] + 1
    return pos


def pass_declarations(code):
    """Isolate each named declaration, including bodyless and nested Kotlin classes."""
    code = delegated_wrappers(code)
    pairs = delimiters(code)
    declarations = []
    for decl in DECLARATION.finditer(code):
        pos = after_constructor(code, pairs, decl.end())
        parents = set()
        while parent := SUPER_TYPE.match(code, pos):
            parents.add(parent[1])
            pos = skip_generics(code, parent.end())
            args = re.compile(r'\s*\(').match(code, pos)
            if args and args.end() - 1 in pairs:
                pos = pairs[args.end() - 1] + 1
            delegate = re.compile(r'\s+by\s+[\w.]+').match(code, pos)
            if delegate:
                pos = delegate.end()
        body = re.compile(r'\s*\{').match(code, pos)
        end = pairs.get(body.end() - 1, pos - 1) + 1 if body else pos
        declarations.append((decl, end, parents))

    # Work inside out so a child's registration cannot satisfy its enclosing pass or vice versa.
    for decl, end, parents in reversed(declarations):
        scope = code[decl.start():end]
        abstract = decl["kind"] == "interface" or bool({"abstract", "sealed"} & set(decl["mods"].split()))
        registered = bool(REGISTRATION.search(scope) and not EMPTY_IDS.search(scope)
                          and not re.search(r'\babstract\s+(?:override\s+)?val\s+registeredRuleIds\b', scope))
        yield PassDeclaration(decl["name"] or "anonymous", abstract, parents, bool(PASS.search(scope)), registered)
        code = code[:decl.start()] + " " * (end - decl.start()) + code[end:]
    if PASS.search(code):
        yield PassDeclaration("anonymous", False, set(), True, bool(REGISTRATION.search(code)))


def required_bases(declarations):
    """Close the component's inheritance graph independently of file/declaration order."""
    children = defaultdict(set)
    bases = PASS_TYPES.copy()
    for decl in declarations:
        if decl.registered:
            continue
        if decl.direct:
            bases.add(decl.name)
        for parent in decl.parents:
            children[parent].add(decl.name)
    pending = list(bases)
    while pending:
        for child in children[pending.pop()] - bases:
            bases.add(child)
            pending.append(child)
    return bases


def pass_bases(codes):
    return required_bases(decl for code in codes for decl in pass_declarations(code))


def unregistered_passes(code, bases=None):
    declarations = list(pass_declarations(code))
    if bases is None:
        bases = required_bases(declarations)
    for decl in declarations:
        if not decl.abstract and not decl.registered and (decl.direct or decl.parents & bases):
            yield decl.name


def has_host_path(value):
    """Inspect decoded JSON (including keys) or Markdown without returning the matched text."""
    if isinstance(value, str):
        return bool(HOST.search(value))
    if isinstance(value, list):
        return any(map(has_host_path, value))
    if isinstance(value, dict):
        return any(has_host_path(k) or has_host_path(v) for k, v in value.items())
    return False


def safe(value):
    return not has_host_path(value)


def check_summary(path):
    """Return a safe error code or None. Never expose a supplied filename or parse exception."""
    def reject_constant(_):
        raise ValueError("non-JSON number")

    try:
        path = Path(path)
        if path.suffix.lower() == ".json":
            value = json.loads(path.read_text(encoding="utf-8-sig"), object_pairs_hook=unique,
                               parse_constant=reject_constant)
        elif path.suffix.lower() in {".md", ".markdown"}:
            value = path.read_text(encoding="utf-8-sig")
        else:
            return "invalid_summary"
        return "host_path" if has_host_path(value) else None
    except BAD_INPUT:
        return "invalid_summary"


def baseline(root):
    doc = read(root / "docs/rules/protocol-baseline.json")
    fields(doc, {"schema", "routes"})
    require(doc["schema"] == SCHEMA and isinstance(doc["routes"], dict) and safe(doc), "invalid baseline")
    for item in doc["routes"].values():
        fields(item, {"informational", "adopted", "missingRegistrations", "fallbacks"}, {"reviewedFindings"})
        info = item["informational"]
        fields(info, {"tier", "formats"})
        require(info["tier"] in TIERS and isinstance(info["formats"], list)
                and set(info["formats"]) <= set(FORMATS), "invalid internal format inventory")
        for key in ("adopted", "missingRegistrations", "fallbacks"):
            values = item[key]
            require(isinstance(values, list) and all(isinstance(v, str) and v for v in values)
                    and values == sorted(set(values)), "invalid exception list")
        require(set(item["fallbacks"]) <= {"legacy-enchantment-post-hurt"}, "unknown fallback")
        require(set(item["adopted"]) <= SHARED_COMPONENTS, "unknown shared component")
        pins = item.get("reviewedFindings", [])
        require(isinstance(pins, list) and pins == sorted(set(pins))
                and all(pin.partition(":")[0] in SOURCE_CHECKS and
                        re.fullmatch(r'\w+:[\w./-]+\.(?:kt|ktfrag|java)#[0-9a-f]{64}', pin) for pin in pins),
                "invalid static finding")
        require(info["tier"] != "LIVE_UNIFIED" or "UnifiedRulePassAdapter" in item["adopted"],
                "live adoption must be protected")
    return doc["routes"]


def check_sources(main, sources, pins):
    reviewed, known, findings = set(pins), Counter(), []
    for path, (text, code) in sources.items():
        rel = path.relative_to(main).as_posix()
        reasons = {}
        for kind, start, end in source_findings(text, code, reasons):
            pin = finding_key(rel, kind, text, start, end, reasons.get(start))
            if pin in reviewed:
                reviewed.remove(pin)
                known[kind] += 1
                continue
            line = text.count("\n", 0, start) + 1
            finding = dict(code=kind, file=rel, line=line, hint=HINTS[kind])
            if start in reasons:
                finding.update(reason=reasons[start], hint="Journal each destination before publication and restore on failure.")
            elif kind == "early_mutation":
                finding["gateLine"] = text.count("\n", 0, end) + 1
            findings.append(finding)
    for pin in sorted(reviewed):
        findings.append(dict(code="stale_pin", pin=pin, hint=HINTS["stale_pin"]))
    return findings, dict(known)


def scan(root, main):
    sources, missing, scanners, fallbacks, errors = {}, [], [], [], []
    formats = set()
    shared = False
    for path in sorted(main.rglob("*")):
        if not path.is_file():
            continue
        if path.name.endswith(FORMATS):
            formats.add(".tsv.gz" if path.name.endswith(".tsv.gz") else path.suffix)
        if path.suffix not in SOURCE:
            continue
        text = path.read_text(encoding="utf-8-sig")
        code = mask(text)
        sources[path] = (text, code)
        rel = path.relative_to(main).as_posix()
        for match in FALLBACK.finditer(code):
            line = text[text.rfind("\n", 0, match.start()) + 1:].splitlines()[0].strip()
            if not fallbacks and (path.relative_to(root).as_posix(), line) == LEGACY:
                fallbacks.append("legacy-enchantment-post-hurt")
            else:
                errors.append(f"unauthorized fallback in {rel} at line {text.count(chr(10), 0, match.start()) + 1}")
        parsed = bool(PARSER.search(code))
        shared |= parsed
        gradle_source = (re.search(r'Gradle|Build(?:System)?Pass', path.stem, re.I)
                         or re.search(r'(?:build|settings)\.gradle|\b(?:scan|tokenize|parse)\w*Gradle', text))
        # A private Groovy lexer need not mention a file name (e.g. LegacyBuild.script).
        script_source = (gradle_source or re.search(r'\b\w*Gradle\w*\b', code)
                         or re.search(r'\bfun\s+(?:script|settings)\s*\(', code)
                         and re.search(r'Build(?:Script)?$', path.stem))
        if ((gradle_source or parsed) and bespoke_gradle(text, code, parsed)
                or script_source and SCRIPT_SCANNER.search(code)):
            scanners.append(rel)
    bases = pass_bases(code for _, code in sources.values())
    for path, (_, code) in sources.items():
        rel = path.relative_to(main).as_posix()
        missing.extend(f"{rel}#{name}" for name in unregistered_passes(code, bases))
    gradle = "BESPOKE" if scanners else "SHARED" if shared else "UNVERIFIED"
    return sources, sorted(missing), sorted(scanners), shared, gradle, fallbacks, errors, sorted(formats)


def binding(provider, resource):
    """Require the documented direct provider binding. A loader import or a shadow test is insufficient."""
    text, code = provider
    create = re.search(r'\b(?:override\s+fun|List<Pass>)\s+create\s*\(', code)
    if not create:
        return False
    # Only inspect the provider factory, not a second method in the same file.
    end = re.search(r'\bfun\s+\w+\s*\(|\bclass\s+\w+', code[create.end():])
    limit = create.end() + end.start() if end else len(code)
    body = code[create.end():limit]
    for call in re.finditer(r'\b(?:val|var|UnifiedRuleSet)\s+(\w+)\s*=\s*UnifiedRuleLoader\s*\.\s*loadResource\s*\(', body):
        literal = text[create.end() + call.end():limit].lstrip()
        if not literal.startswith((f'"/{resource}"', f'"{resource}"')):
            continue
        if re.search(r'\breturn\s+listOf(?:<Pass>)?\s*\([^;{}]*?\bUnifiedRulePassAdapter\s*\([^;{}]*?\bruleSet\s*=\s*' +
                     re.escape(call[1]) + r'\s*[,)]', body[call.end():]):
            return True
    return False


def audit_route(root, catalog, key, floor, seen):
    edge = catalog.routes[key]
    main = root / catalog.owners[key] / "src/main"
    spec = read(root / "docs/rules/pipelines" / (key + ".json"))
    check_descriptor(spec)
    require(safe(spec) and spec["id"] == key and spec["packs"] == edge["rulePacks"] and spec["packs"],
            "registration mismatch")
    existing = floor or {}
    sources, missing, scanners, shared, gradle, fallbacks, errors, formats = scan(root, main)
    observations, known = check_sources(main, sources, existing.get("reviewedFindings", []))
    stale = [f["pin"] for f in observations if f["code"] == "stale_pin"]
    findings = [f for f in observations if f["code"] != "stale_pin"]
    errors.extend(f"stale reviewed finding: {pin}" for pin in stale)
    errors.extend(f"{f['code'].replace('_', ' ')} in {f['file']} at line {f['line']}" for f in findings)
    names = Counter(path.name for path in sources)
    if any(names[name] != 1 for name in spec["directionSpecific"]):
        errors.append("missing or ambiguous directional implementation")
    providers = {}
    for pack in spec["packs"]:
        stem = catalog.providers[pack].replace(".", "/")
        files = [main / lang / (stem + ext) for lang, ext in (("kotlin", ".kt"), ("java", ".java"))]
        found = [sources[p] for p in files if p in sources]
        require(len(found) == 1, "missing provider")
        providers[pack] = found[0]

    doc = root / "docs/rules/unified" / (key + ".unified-v2.json")
    documents = [doc] if doc.is_file() else []
    resources = main / "resources"
    live = sorted(resources.rglob("*.unified-v2.json"))
    declared = {name for name, role in spec["tables"].items() if role == "unified-v2"}
    if declared != {path.name for path in live}:
        errors.append("unified resource inventory mismatch")
    documents.extend(live)
    ids, custom, wired = set(), set(), set()
    for path in documents:
        data = read(path)
        if not safe(data):
            errors.append("host path in rule data")
            continue
        try:
            validate_unified_v2(data)
        except BAD_INPUT as exc:
            category = "duplicate rule ID" if "Duplicate rule id" in str(exc) else "invalid unified-v2 rules"
            errors.append(category)
            continue
        pack = data["packId"]
        require(pack in providers and data["routeId"] == key and
                all(data[k] == edge[k] for k in ("from", "to")), "wrong v2 metadata")
        if path != doc:
            rel = path.relative_to(resources).as_posix()
            if spec["tables"].get(path.name) != "unified-v2" or not binding(providers[pack], rel):
                errors.append("unbound live resource")
            elif pack in wired:
                errors.append("multiple live resources for pack")
            else:
                wired.add(pack)
        for rule in data["rules"]:
            rid = rule["id"]
            if rid in seen or rid in ids:
                errors.append("duplicate rule ID across tables")
            ids.add(rid)
            if rule["kind"] == "CUSTOM_AST":
                custom.add(rid)
    # An entire named set can also advertise an ID owned by a direct pass in this route.
    # Keep duplicate checks within both inventories and compare their union across routes.
    direct, named = [], []
    for reference, values in registration_groups(sources, errors):
        (named if reference else direct).extend(values)
    literals = set(direct) | set(named)
    collisions = literals & (seen | ids)
    if any(not value.strip() for value in literals):
        errors.append("blank rule ID in pass registration")
    if len(direct) != len(set(direct)) or len(named) != len(set(named)) or collisions:
        errors.append("duplicate rule ID in pass registration")
    seen.update(ids)
    seen.update(literals)
    tier = "LIVE_UNIFIED" if wired == set(providers) else "SHADOW_ONLY" if documents else "LEGACY"
    # Compare explicit commitments, never the relative ordering of internal formats.
    new_route = floor is None
    adopted = set(existing.get("adopted", []))
    if "UnifiedRulePassAdapter" in adopted and tier != "LIVE_UNIFIED":
        errors.append("adopted UnifiedRulePassAdapter missing from production")
    if "GradleDslParser" in adopted and gradle != "SHARED":
        errors.append("adopted GradleDslParser regressed")
    if set(missing) - set(existing.get("missingRegistrations", [])):
        errors.append("missing registeredRuleIds")
    if set(fallbacks) - set(existing.get("fallbacks", [])):
        errors.append("fallback debt increased")
    required = sorted(set(errors))
    day_one = ["new route requires shared GradleDslParser"] if new_route and gradle != "SHARED" else []
    return dict(id=key, tier=tier, registered=True, rules=len(ids), newRoute=new_route,
                required_black_box=required, new_route_required=day_one, adopted=sorted(adopted),
                informational=dict(formats=formats, baseline=existing.get("informational"), reviewedFindings=known,
                                   namedSetOverlaps=len(set(direct) & set(named))),
                findings=findings, stalePins=stale,
                literalRegistrations=len(literals), conflictingRegistrations=len(collisions),
                gradle=gradle, parserUsed=shared, scannerCandidates=scanners,
                missingRegistrations=missing, fallbacks=fallbacks, customAst=len(custom),
                errors=required + day_one)


def audit(root=ROOT, summaries=()):
    rows, errors, seen = [], [], set()
    try:
        floors = baseline(root)
        manifests = {p.parent.relative_to(root).as_posix(): read(p)
                     for p in root.glob("backends/*/component.json")}
        require(manifests and safe(manifests), "invalid components")
        catalog = Catalog(manifests)
        keys = set(catalog.routes)
        require(all(re.fullmatch(r'[a-z0-9.-]+', k) for k in keys), "invalid route ID")
        if set(floors) - keys:
            errors.append("baseline contains removed routes")
        if {p.stem for p in (root / "docs/rules/pipelines").glob("*.json")} != keys:
            errors.append("component/pipeline inventory mismatch")
        if any(p.name.removesuffix(".unified-v2.json") not in keys
               for p in (root / "docs/rules/unified").glob("*.unified-v2.json")):
            errors.append("orphan unified shadow table")
        if any(p.parent.relative_to(root).as_posix() not in manifests for p in root.glob("backends/*/src")):
            errors.append("backend source without component registration")
        for key in sorted(keys):
            try:
                row = audit_route(root, catalog, key, floors.get(key), seen)
                require(safe(row), "unsafe diagnostic")
            except BAD_INPUT as exc:
                # Never echo untrusted JSON, host paths or exceptions in the scorecard.
                failure = ["invalid registration or rule data: " + type(exc).__name__]
                row = dict(id=key, registered=False, required_black_box=failure, new_route_required=[], errors=failure)
            rows.append(row)
    except BAD_INPUT as exc:
        errors.append("invalid baseline or catalog: " + type(exc).__name__)
    summary_errors = []
    for index, path in enumerate(summaries, 1):
        code = check_summary(path)
        if code:
            summary_errors.append(dict(summary=index, code=code, hint=HINTS[code]))
    return dict(schema="modporter.protocol-scorecard.v1", policy="black-box-io",
                ok=not errors and not summary_errors and all(not r["errors"] for r in rows),
                required_black_box=dict(failedRoutes=sum(bool(r["required_black_box"]) for r in rows),
                                        catalogErrors=len(errors), summaryErrors=len(summary_errors)),
                summaries=dict(checked=len(summaries), findings=summary_errors),
                new_route_required=dict(routes=sum(bool(r.get("newRoute")) for r in rows),
                                        failedRoutes=sum(bool(r["new_route_required"]) for r in rows)),
                backends=len(rows), rules=sum(r.get("rules", 0) for r in rows),
                tiers={t: sum(r.get("tier") == t for r in rows) for t in TIERS},
                errors=errors, routes=rows)


def remediation(error):
    if error.startswith("stale reviewed finding"):
        return HINTS["stale_pin"]
    for code in SOURCE_CHECKS:
        if error.startswith(code.replace("_", " ")):
            return HINTS[code]
    if "host path" in error:
        return HINTS["host_path"]
    if "fallback" in error:
        return HINTS["silent_fallback"]
    if "GradleDslParser" in error:
        return "Use GradleDslParser.parse in production and remove bespoke Gradle scanners."
    if "registeredRuleIds" in error or "rule ID" in error:
        return "Register each rule exactly once with a unique nonblank ID."
    if "unified" in error or "resource" in error or "UnifiedRulePassAdapter" in error:
        return "Check the v2 schema, pack metadata, resource inventory and live provider binding."
    return "Check the baseline, component manifests and pipeline inventories with scripts/rules.py check."


class ProtocolParser(argparse.ArgumentParser):
    def error(self, message):
        # argparse normally quotes the offending argument, which may be a private filename.
        print(json.dumps(dict(ok=False, code="invalid_arguments", hint="Use --json and repeat --summary FILE.")))
        self.exit(2)


def main(root=ROOT, argv=(), *, prog=None):
    parser = ProtocolParser(prog=prog, description=__doc__, allow_abbrev=False)
    parser.add_argument("--json", action="store_true", help="Include structured remediation hints in the scorecard")
    parser.add_argument("--summary", action="append", default=[], metavar="FILE",
                        help="Also check one JSON or Markdown summary for host paths (repeatable)")
    args = parser.parse_args(argv)
    report = audit(root, args.summary)
    if args.json:
        for item in [report, *report["routes"]]:
            item["hints"] = sorted({remediation(error) for error in item["errors"]})
    print(json.dumps(report, sort_keys=True, separators=(",", ":")))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main(argv=sys.argv[1:]))
