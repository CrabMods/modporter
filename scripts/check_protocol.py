"""Option 1. Audit the pipeline boundary without prescribing a backend rule engine."""
import argparse
from bisect import bisect_left
from collections import Counter, defaultdict, namedtuple
from itertools import chain
import json
from pathlib import Path
import re
import subprocess
import sys

from components import Catalog, require
from rule_inventory import digest, fields, read_json, snapshot_files, unique, validate_unified_v2
from rules import LEGACY, check_descriptor

ROOT = Path(__file__).resolve().parents[1]
TIERS = ("LEGACY", "SHADOW_ONLY", "LIVE_UNIFIED")
SHARED_COMPONENTS = {"GradleDslParser", "UnifiedRulePassAdapter"}
FORMATS = (".java", ".json", ".kt", ".ktfrag", ".rules", ".tsv", ".tsv.gz")
SCHEMA = "modporter.protocol-baseline.v1"
SOURCE = {".kt", ".ktfrag", ".java"}
FALLBACK = re.compile(r'\b(?:acceptFallback|RuleFallback)\s*(?:\(|\{)|::\s*(?:acceptFallback|RuleFallback)\b')
PASS = re.compile(r'\boverride\s+fun\s+apply\s*\(\s*\w+\s*:\s*Path\b|\bPassResult\s+apply\s*\(')
REGISTRATION = re.compile(r'\boverride\s+(?:val|var)\s+registeredRuleIds\b|\bgetRegisteredRuleIds\s*\(\s*\)\s*\{')
PARSER = re.compile(r'\bGradleDslParser\s*\.\s*parse\s*\(')
SCANNER = re.compile(r'\b(?:scan|tokenize|lex|parse)\w*Gradle\w*\s*\('
                     r'|\b(?:strip|remove|skip|mask|scan|parse|match|find|extract|split|read|matching)'
                     r'\w*(?:Comments?|Braces?|Block(?:End|Range)?)\s*\('
                     r'|\b(?:braceDepth|braceCount|blockDepth|inBlockComment|inLineComment)\b')
REGEX_OPERAND = re.compile(r'\b(?:Regex|Pattern\s*\.\s*compile)\s*\(\s*(?:pattern\s*=\s*)?'
                           r'|(?P<receiver>@|`[^`\n]+`|\b\w+|\))\s*\.\s*toRegex\s*\(')
TEMPLATE = re.compile(r'\$(?:([^\W\d]\w*)|\{\s*(\w+(?:\s*\+\s*\w+)*)\s*})')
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


# V1's regex-based source observations use their original string span convention.
V1_SPAN = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*')
LEXEME = re.compile(r'//[^\n]*|/\*|"""|"|\'(?:\\.|[^\'\\\n])*\'')
COMMENT_EDGE = re.compile(r'/\*|\*/')
TEMPLATE_EDGE = re.compile(LEXEME.pattern + r'|[{}]')
QUOTED = re.compile(r'\\.|"|\$\{')
RAW = re.compile(r'"{3,}|\$\{')
TOKEN = re.compile(r'`[^`\n]+`|\w+|->|::|==|!=|\+=|-=|\S')


def lexeme_end(text, match):
    """Consume one opaque span, including nested comments and strings inside templates."""
    cursor = match.end()
    if match[0] == "/*":
        depth = 1
        for edge in COMMENT_EDGE.finditer(text, cursor):
            depth += 1 if edge[0] == "/*" else -1
            if not depth:
                return edge.end()
        return len(text)
    if not match[0].startswith('"'):
        return cursor
    marker = RAW if match[0] == '"""' else QUOTED
    while edge := marker.search(text, cursor):
        cursor = edge.end()
        if edge[0].startswith('"'):
            return cursor
        if edge[0] == "${":
            depth = 1
            while depth and (inner := TEMPLATE_EDGE.search(text, cursor)):
                if inner[0] in ("{", "}"):
                    depth += 1 if inner[0] == "{" else -1
                    cursor = inner.end()
                else:
                    cursor = lexeme_end(text, inner)
    return len(text)


def literal_at(text, pos):
    match = LEXEME.match(text, pos)
    return text[pos:lexeme_end(text, match)] if match else None


def mask(text, spans=LEXEME):
    """Keep source offsets and line breaks for diagnostics and literal recovery."""
    parts, cursor = [], 0
    while match := spans.search(text, cursor):
        parts.append(text[cursor:match.start()])
        cursor = lexeme_end(text, match) if spans is LEXEME or match[0] == "/*" else match.end()
        parts.append(" " if match[0].startswith("/") else "@")
        parts.append(re.sub(r"[^\n]", " ", text[match.start() + 1:cursor]))
    return "".join(parts) + text[cursor:]


class Kotlin:
    """Token indices for structural walks, source offsets for diagnostics and literal recovery."""

    def __init__(self, code):
        self.code = code
        self.words, self.starts = [], []
        self.close, self.open = {}, {}
        stack = []
        brackets = {")": "(", "]": "[", "}": "{"}
        for i, match in enumerate(TOKEN.finditer(code)):
            word = match[0]
            self.words.append(word)
            self.starts.append(match.start())
            if word in ("(", "[", "{"):
                stack.append(i)
            elif word in brackets and stack and self.words[stack[-1]] == brackets[word]:
                start = stack.pop()
                self.close[start] = i
                self.open[i] = start
        self.starts.append(len(code))

    def offset_pairs(self):
        return {self.starts[i]: self.starts[j] for i, j in self.close.items()}

    def catch_body(self, i):
        if self.word(i) == "catch" and self.word(i + 1) == "(" and i + 1 in self.close:
            body = self.close[i + 1] + 1
            if self.word(body) == "{" and body in self.close:
                return body
        return None

    def at(self, offset):
        return bisect_left(self.starts, offset)

    def word(self, i):
        return self.words[i] if 0 <= i < len(self.words) else ""

    def ident(self, i):
        w = self.word(i)
        if len(w) > 2 and w[0] == w[-1] == "`":
            return w[1:-1]
        return w if w.isidentifier() else ""

    def unwrap(self, i, end):
        while self.word(i) == "(" and self.close.get(i) == end - 1:
            i, end = i + 1, end - 1
        return i, end

    def generics(self, i):
        """Angles are delimiters only in type positions. An arrow is a single token."""
        if self.word(i) != "<":
            return i
        depth, j = 1, i + 1
        while (word := self.word(j)) and word not in (";", "{", "}", "="):
            depth += (word == "<") - (word == ">")
            if not depth:
                return j + 1
            j = self.close.get(j, j) + 1
        return i

    def annotations(self, i):
        while self.word(i) == "@":
            i += 1
            if self.word(i + 1) == ":":  # use-site target
                i += 2
            if self.word(i) == "[" and i in self.close:
                i = self.close[i] + 1
            else:
                while self.word(i + 1) == ".":
                    i += 2
                i = self.generics(i + 1)
                if self.word(i) == "(" and i in self.close:
                    i = self.close[i] + 1
        return i

    def type_end(self, i):
        i = self.annotations(i)
        if self.word(i) == "suspend":
            i = self.annotations(i + 1)
        if self.word(i) == "(" and i in self.close:
            i = self.close[i] + 1
        else:
            i = self.generics(i + 1)
            while self.word(i) == "." and self.ident(i + 1):
                i = self.generics(i + 2)
        i += self.word(i) == "?"
        # A receiver type can itself be nullable, generic or parenthesized.
        if self.words[i:i + 2] == [".", "("] and i + 1 in self.close:
            i = self.close[i + 1] + 1
        if self.word(i - 1) == ")" and self.word(i) == "->":
            return self.type_end(i + 1)
        return i

    def parameters(self, i, terminator="->"):
        """Read names, including destructured parameters. Never interpret a type as a name."""
        return {self.ident(j) for j in self.parameter_paths(i, terminator)}

    def parameter_paths(self, i, terminator, prefix=()):
        """Map each name token to its component indices, counting discarded slots too."""
        paths, slot = {}, 0
        while self.word(i) and self.word(i) != terminator:
            i = self.annotations(i)
            path = prefix + (slot,)
            if self.word(i) == "(" and i in self.close:
                nested = self.parameter_paths(i + 1, ")", path)
                if not nested:
                    return {}
                paths.update(nested)
                i = self.close[i] + 1
            elif self.ident(i):
                paths[i] = path
                i += 1
            else:
                return {}
            if self.word(i) == ":":
                i = self.type_end(i + 1)
            if self.word(i) == ",":
                slot += 1
                i += 1
            elif self.word(i) != terminator:
                return {}
        return paths if self.word(i) == terminator else {}

    def line_break(self, i):
        return i > 0 and "\n" in self.code[self.starts[i - 1]:self.starts[i]]

    def value_arms(self, start, limit=None):
        if limit is None:
            limit = len(self.words)
        arms, end = self._value_arms(start, limit)
        while end + 1 < limit and self.words[end:end + 2] == ["?", ":"]:
            other, end = self._value_arms(end + 2, limit)
            arms.extend(other)
        return arms, end

    def block_arms(self, start, end):
        """Only the final expression in a block contributes its result."""
        arms = []
        while start < end:
            if self.word(start) == ";":
                start += 1
                continue
            arms, after = self.value_arms(start, end)
            start = max(start + 1, after)
        return arms

    def _value_arms(self, start, limit):
        """Return possible result spans and the first token after the expression.

        Skip conditions, when labels and finally bodies. A branch block contributes
        its last expression, while bindings inside it retain their lexical scope.
        """
        word = self.word

        def branch(i, stop):
            if word(i) != "{" or i not in self.close:
                return self.value_arms(i, stop)
            end = self.close[i]
            return self.block_arms(i + 1, end), end + 1

        if start >= limit:
            return [], start
        i = start
        if word(i) == "if" and word(i + 1) == "(" and i + 1 in self.close:
            arms, i = branch(self.close[i + 1] + 1, limit)
            if word(i) == ";" and word(i + 1) == "else":
                i += 1
            if i < limit and word(i) == "else":
                other, i = branch(i + 1, limit)
                arms.extend(other)
            return arms, i
        if word(i) == "when":
            body = i + 1
            if word(body) == "(" and body in self.close:
                body = self.close[body] + 1
            if word(body) == "{" and body in self.close:
                arms, j, end = [], body + 1, self.close[body]
                while j < end:
                    if word(j) == "->":
                        result, j = branch(j + 1, end)
                        arms.extend(result)
                    else:
                        j = self.close.get(j, j) + 1
                return arms, end + 1
        if word(i) == "try" and word(i + 1) == "{" and i + 1 in self.close:
            arms, i = branch(i + 1, limit)
            while (body := self.catch_body(i)) is not None:
                other, i = branch(body, limit)
                arms.extend(other)
            if word(i) == "finally" and i + 1 in self.close:
                i = self.close[i + 1] + 1
            return arms, i
        while i < limit and word(i) not in (";", "}", ")", "]", ",", "else"):
            if self.words[i:i + 2] == ["?", ":"]:
                break
            if i > start and word(i - 1) == "+" and word(i) in ("if", "when", "try"):
                _, i = self.value_arms(i, limit)
                break
            if (i > start and word(i) not in (".", "?", "+") and word(i - 1) not in ("+", "=", ".")
                    and self.line_break(i)):
                break
            if word(i) == "<" and (after := self.generics(i)) > i and word(after) in ("(", "{"):
                i = after
            i = self.close.get(i, i) + 1
        if word(start) == "(" and self.close.get(start) == i - 1:
            return self.value_arms(start + 1, i - 1)[0], i
        return [(start, i)] if start < i else [], i

    def bindings(self, limit=None):
        """Yield declaration index, name, scope end, optional RHS and component path."""
        scopes, declared = [], defaultdict(list)
        for i in range(len(self.words) if limit is None else limit):
            word = self.word(i)
            if i in self.close:
                scopes.append(i)
            elif i in self.open:
                scopes.pop()
            if scopes and self.word(scopes[-1]) != "{":
                continue  # Call-site named arguments are not assignments.
            name = self.ident(i)
            if not name:
                continue
            prev, j = self.word(i - 1), i + 1
            if word in ("val", "var") and self.word(j) == "(" and j in self.close:
                rhs = self.close[j] + 2
                if self.word(rhs - 1) == "=":
                    end = self.close[scopes[-1]] if scopes else len(self.words)
                    for start, path in self.parameter_paths(j + 1, ")").items():
                        name = self.ident(start)
                        if name != "_":
                            declared[name].append((start, end))
                            yield start, name, end, rhs, path
                continue
            java_string = prev == "String" and self.word(j) == "=" and self.word(i - 2) != ":"
            if prev in ("val", "var") or java_string:
                if self.word(j) == ":":
                    j = self.type_end(j + 1)
                end = self.close[scopes[-1]] if scopes else len(self.words)
                declared[name].append((i, end))
                yield i, name, end, j + 1 if self.word(j) == "=" else None, ()
            elif self.word(j) == "=" and prev != "." and name in declared:
                for start, end in reversed(declared[name]):
                    if i < end:
                        yield start, name, end, j + 1, ()
                        break


def regex_literals(text, code):
    """Fold sums and templates over every visible branch value at each use."""
    if not REGEX_OPERAND.search(code):
        return
    tokens = Kotlin(code)
    assignments, resolve = binding_arms(tokens)
    values, active = {}, set()

    def lookup(name, i):
        start = resolve(name, i)
        result = set()
        for rhs, arms in assignments.get(start, {}).items():
            key = start, rhs  # Destructured names share an initializer, not its value.
            if rhs >= i or key in active:
                continue
            if key not in values:
                active.add(key)
                values[key] = {value for first, end in arms for value in sum_values(first, end)}
                active.remove(key)
            result.update(values[key])
        return result or {""}

    def join(left, right):
        return {a + b for a in left for b in right}

    def interpolate(literal, i):
        raw = literal.startswith('"""')
        body = literal[3:-3] if raw else literal[1:-1]
        result, cursor = {""}, 0
        for match in TEMPLATE.finditer(body):
            prefix = body[:match.start()]
            if not raw and (len(prefix) - len(prefix.rstrip("\\"))) % 2:
                continue
            result = join(result, {body[cursor:match.start()]})
            for name in (match[1] or match[2]).split("+"):
                result = join(result, lookup(name.strip(), i))
            cursor = match.end()
        return join(result, {body[cursor:]})

    def expression(i, limit=None):
        arms, _ = tokens.value_arms(i, limit)
        return {value for start, stop in arms for value in sum_values(start, stop)}

    def sum_values(i, stop):
        result = {""}
        start = i
        while i < stop:
            word = tokens.word(i)
            if word == "(" and i in tokens.close:
                part = expression(i + 1, tokens.close[i])
                i = tokens.close[i]
            elif i > start and word in ("if", "when", "try"):
                return join(result, expression(i, stop))
            elif word == "@" and (literal := literal_at(text, tokens.starts[i])):
                part = interpolate(literal, i)
            elif name := tokens.ident(i):
                part = lookup(name, i)
            else:
                break
            result = join(result, part)
            if i + 1 >= stop or tokens.word(i + 1) != "+":
                break
            i += 2
        return result

    for match in REGEX_OPERAND.finditer(code):
        i = tokens.at(match.start() if match["receiver"] else match.end())
        if match["receiver"] == ")":
            i = tokens.open.get(i, i)
        for pattern in expression(i):
            yield UNICODE_PROPERTY.sub("X", pattern)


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
        token = literal_at(text, match.start(1 if match[1] else 2))
        if token and token.strip("'\"") in {"{", "}", "//", "/*", "*/"}:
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


HANDLER = re.compile(r'\bcatch\b|\.\s*(?:getOrElse|recover)\s*\{')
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


def soft_handlers(code, pairs, tokens):
    for match in HANDLER.finditer(code):
        brace = match.end() - 1
        if match[0] == "catch":
            body = tokens.catch_body(tokens.at(match.start()))
            if body is None:
                continue
            brace = tokens.starts[body]
        end = pairs.get(brace)
        if end is None:
            continue
        body = code[brace + 1:end].strip().lstrip(";").strip()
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
        token = literal_at(text, pos)
        if not token or not token.startswith('"'):
            continue
        literal = token.strip('"')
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
        yield pos, pos + len(token)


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
    r'FileOutputStream|FileWriter)\s*\(')
STREAM_NAME = re.compile(r'out|output|stream|writer|os|fos|\w*(?:OutputStream|Writer)')
LAMBDA_BRACE = r'(?:\(\s*\)\s*)?(?:(?:[^\W\d]\w*|`[^`\n]+`)\s*@\s*)?\{'
LOOP = re.compile(r'\b(?:for|while)\s*\(|\bdo\b|\.\s*(?:forEachOrdered|(?:forEach|onEach|flatMap|map)'
                  r'(?:Indexed)?(?:NotNull)?)\b\s*(?:' + LAMBDA_BRACE + r'|\()')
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


def replace_option(option):
    """Peel only parentheses enclosing the entire option, never a call's arguments."""
    tokens = Kotlin(option)
    first, end = tokens.unwrap(0, len(tokens.words))
    value = option[tokens.starts[first]:tokens.starts[end]].strip()
    return re.fullmatch(r'(?:\w+\s*\.\s*)*REPLACE_EXISTING', value) is not None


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


def out_of_scope(code, pairs, declaration, pos):
    return any(code[i] == "{" and i < declaration < j < pos for i, j in pairs.items())


def connected(links, name):
    seen, pending = {name}, [name]
    while pending:
        for other in links[pending.pop()] - seen:
            seen.add(other)
            pending.append(other)
    return seen


def argument_spans(tokens, args):
    """Split top-level arguments, skipping nested calls, lambdas and type arguments."""
    end = tokens.close[args]
    start = i = args + 1
    while i < end:
        if tokens.word(i) == ",":
            yield start, i
            start = i + 1
        i = max(tokens.generics(i), tokens.close.get(i, i) + 1)
    if start < end:
        yield start, end


def tuple_components(tokens, first, end):
    """Split a complete Pair, Triple or infix pair without splitting nested calls."""
    head = first + 2 if tokens.words[first:first + 2] == ["kotlin", "."] else first
    if tokens.ident(head) in ("Pair", "Triple"):
        args = tokens.generics(head + 1)
        if tokens.word(args) == "(" and tokens.close.get(args) == end - 1:
            slots = {"first": 0, "second": 1, "third": 2}
            ordered = [None] * (2 if tokens.ident(head) == "Pair" else 3)
            for slot, (start, stop) in enumerate(argument_spans(tokens, args)):
                if tokens.ident(start) in slots and tokens.word(start + 1) == "=":
                    slot = slots[tokens.ident(start)]
                    start += 2
                if slot >= len(ordered) or ordered[slot] is not None or start >= stop:
                    return []
                ordered[slot] = (start, stop)
            return ordered if all(ordered) else []
    i, split = first, None
    while i < end:
        if first < i < end - 1 and tokens.word(i) == "to" and tokens.word(i - 1) != ".":
            split = i  # Infix calls associate to the left.
        i = tokens.close.get(i, i) + 1
    return [(first, split), (split + 1, end)] if split is not None else []


def block_argument(tokens, first, end):
    """Unpack a single Kotlin block argument inside the call's parentheses."""
    if tokens.word(end - 1) == ",":
        end -= 1
    if tokens.ident(first) == "block" and tokens.word(first + 1) == "=":
        first += 2
    first, end = tokens.unwrap(first, end)
    if tokens.word(first + 1) == "@" and tokens.ident(first):
        first += 2
    return tokens.unwrap(first, end)


def lambda_callee(tokens, before):
    """Find the call name before an argument list or trailing lambda, including type arguments."""
    if tokens.word(before - 1) == ">":
        depth = 1
        i = before - 2
        while i >= 0 and tokens.word(i) not in (";", "{", "}", "="):
            depth += (tokens.word(i) == ">") - (tokens.word(i) == "<")
            if not depth:
                return i - 1
            i = tokens.open.get(i, i) - 1
    return before - 1


def lambda_suffix(tokens, end):
    """Return the callee, lambda brace and optional with receiver for a complete call."""
    args = tokens.open.get(end - 1)
    if args is None:
        return None
    trailing = tokens.word(args) == "{"
    if trailing:
        block = args
        before = args - 2 if tokens.word(args - 1) == "@" else args
        if tokens.word(before - 1) != ")" or before - 1 not in tokens.open:
            return lambda_callee(tokens, before), block, None
        args = tokens.open[before - 1]
    elif tokens.word(args) != "(":
        return None
    callee = lambda_callee(tokens, args)
    receiver = None
    if tokens.ident(callee) == "with":
        parts = list(argument_spans(tokens, args))
        if len(parts) != (1 if trailing else 2):
            return None
        first, stop = parts[0]
        if tokens.ident(first) == "receiver" and tokens.word(first + 1) == "=":
            first += 2
        receiver = first, stop
        if not trailing:
            block, stop = block_argument(tokens, *parts[1])
    elif not trailing:
        block, stop = block_argument(tokens, args + 1, end - 1)
    if trailing or (tokens.word(block) == "{" and tokens.close.get(block) == stop - 1):
        return callee, block, receiver
    return None


def receiver_end(tokens, callee):
    """Exclude the selector operator, including the question mark in a safe call."""
    return callee - 1 - (tokens.word(callee - 2) == "?")


def unwrap_receiver_preserving(tokens, first, end):
    """Peel complete postfix operations whose result is the original receiver."""
    while True:
        first, end = tokens.unwrap(first, end)
        if end - first > 2 and tokens.words[end - 2:end] == ["!", "!"]:
            end -= 2
            continue
        # also/apply preserve their receiver for every block expression, including ::refs.
        args = tokens.open.get(end - 1)
        if args is not None and tokens.word(args) == "(":
            callee = lambda_callee(tokens, args)
        elif suffix := lambda_suffix(tokens, end):
            callee = suffix[0]
        else:
            return first, end
        if (tokens.ident(callee) in ("also", "apply") and tokens.word(callee - 1) == "."
                and receiver_end(tokens, callee) > first):
            end = receiver_end(tokens, callee)
            continue
        return first, end


def component_arms(tokens, arms, path, expand=None, seen=frozenset()):
    """Resolve each selected component before any name in the pattern becomes visible."""
    if not path:
        yield from arms
        return
    for first, end in arms:
        first, end = unwrap_receiver_preserving(tokens, first, end)
        if expand and first + 1 == end and (name := tokens.ident(first)):
            start, sources = expand(name, first)
            if sources:
                if start not in seen:
                    yield from component_arms(tokens, sources, path, expand, seen | {start})
                continue
        parts = tuple_components(tokens, first, end)
        if path[0] < len(parts):
            choices, _ = tokens.value_arms(*parts[path[0]])
            yield from component_arms(tokens, choices, path[1:], expand, seen)
        else:
            # Unknown componentN implementation: any input binding could escape.
            for i in range(first, end):
                if tokens.ident(i) and tokens.word(i - 1) != "." and tokens.word(i + 1) != "(":
                    yield i, i + 1


def binding_arms(tokens, limit=None):
    """Index branch values by declaration and assignment, projecting only selected tuple slots."""
    if limit is None:
        limit = len(tokens.words)
    declarations = defaultdict(list)
    raw_arms = {}

    def resolve(name, at):
        return next((start for start, visible, stop in reversed(declarations.get(name, ()))
                     if visible <= at < stop), name)

    # A branch can declare the tuple returned by an enclosing initializer.
    # Index the entire scope before looking up any component source.
    for start, name, stop, rhs, path in tokens.bindings(limit):
        # A local shadows its enclosing binding only after its initializer.
        # Later assignments to the same declaration do not move that boundary.
        if rhs is None:
            arms, visible = [], start + 1
        else:
            # A write at the limit can itself be part of this initializer.
            arms, visible = tokens.value_arms(rhs, stop)
        if start not in raw_arms:
            declarations[name].append((start, visible, stop))
            raw_arms[start] = {}
        if arms and visible <= limit:
            raw_arms[start][rhs] = arms, path

    projected, seen = {}, set()

    def expand(name, at):
        start = resolve(name, at)
        return start, [arm for rhs in raw_arms.get(start, ()) if rhs < at for arm in project(start, rhs)]

    def project(start, rhs):
        key = start, rhs
        if key in seen:
            return []
        if key not in projected:
            arms, path = raw_arms[start][rhs]
            seen.add(key)
            projected[key] = list(component_arms(tokens, arms, path, expand)) if path else arms
            seen.remove(key)
        return projected[key]

    return {start: {rhs: project(start, rhs) for rhs in sources}
            for start, sources in raw_arms.items()}, resolve


def journal_bindings(tokens, pos, journal):
    """Unify all possible assignments by declaration, including escaped local aliases."""
    limit = tokens.at(pos)
    links, views, initial = defaultdict(set), defaultdict(set), defaultdict(set)
    assignments, resolve = binding_arms(tokens, limit)
    names = {tokens.ident(start) for start in assignments} | {journal}
    for target, sources in assignments.items():
        for first, end in chain.from_iterable(sources.values()):
            root = first
            while tokens.word(root) == "(":
                root += 1
            symbol = tokens.ident(root)
            if symbol:
                names.add(symbol)
                source = resolve(symbol, root)
                if first + 1 == end:
                    links[source].add(target)
                    links[target].add(source)
                    continue
                views[source].add(target)
            initial[target].add(tokens.code[tokens.starts[first]:tokens.starts[end]].strip())

    # Only expose names visible at the try. Expired locals can still connect
    # two live names, but cannot shadow or merge unrelated sibling bindings.
    visible = {name: resolve(name, limit) for name in names}
    by_node = defaultdict(set)
    for name, node in visible.items():
        by_node[node].add(name)
    values = {}
    for name, node in visible.items():
        if name in values or (node not in links and node not in initial):
            continue
        group = connected(links, node)
        members = {key for member in group for key in by_node[member]}
        expressions = {value for member in group for value in initial[member]}
        value = min(members)
        if expressions:
            value = next(iter(expressions)) if len(expressions) == 1 else ""
        values.update(dict.fromkeys(members, value))
    for source, dependents in views.items():
        links[source].update(dependents)
    reachable = connected(links, visible[journal])
    return {name for name, node in visible.items() if node in reachable}, values


def single_visit_batch(header, target, values):
    """A map overwrites the first preimage on a second visit. A reverse list retains both."""
    loop = re.fullmatch(rf'\s*for\s*\(\s*{target}\s+in\s+(.+)\)\s*\{{\s*', header, re.S)
    if not loop:
        loop = re.fullmatch(rf'\s*(.+)\.\s*(?:forEach|onEach|map)\b\s*{LAMBDA_BRACE}\s*{target}\s*->\s*', header, re.S)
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


def journal_sites(code, pairs, tokens, loops):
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
        aliases, values = journal_bindings(tokens, attempt.start(), journal)
        uses = sum(tokens.ident(i) in aliases for i in range(tokens.at(attempt.end()), tokens.at(end)))
        if uses != 1 or failure == journal:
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


def try_regions(tokens):
    """Walk complete catch parameter lists, including annotation arguments and groups."""
    for i, word in enumerate(tokens.words):
        if word != "try" or tokens.word(i + 1) != "{" or i + 1 not in tokens.close:
            continue
        j = tokens.close[i + 1] + 1
        handlers = []
        while (body := tokens.catch_body(j)) is not None:
            handlers.append(body)
            j = tokens.close[body] + 1
        final = j + 1 if tokens.words[j:j + 2] == ["finally", "{"] and j + 1 in tokens.close else None
        yield i + 1, handlers, final


def exclusive_arms(code, pairs, tokens, scope):
    """Keep both braced and single-statement alternatives disjoint."""
    attempts, cleanup = [], []
    for body, handlers, final in try_regions(tokens):
        begin, close = tokens.starts[body] + 1, tokens.starts[tokens.close[body]]
        attempts.append((begin, close))
        if final is not None:
            cleanup.append((close + 1, tokens.starts[final], tokens.starts[final] + 1,
                            tokens.starts[tokens.close[final]]))
        # A lone direct move can enter a handler only on failure. An enclosing
        # call or a later statement could throw after a successful move.
        only = re.compile(r'\s*Files\s*\.\s*move\s*\(').match(code, begin)
        if (only and only.end() - 1 in pairs
                and not code[pairs[only.end() - 1] + 1:close].strip(" \t\r\n;")):
            for handler in handlers:
                yield begin, close, tokens.starts[handler] + 1, tokens.starts[tokens.close[handler]]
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


STREAM_ADAPTER = re.compile(r'\s*(?:(?:!!|\?)\s*)?\.\s*(?:writer|bufferedWriter|buffered)\s*\(')


def stream_calls(tokens):
    """Accept only names and scope results, never an arbitrary call's arguments."""
    for i in range(len(tokens.words)):
        if tokens.word(i - 1) != "." or tokens.ident(i) not in ("write", "append", "appendLine"):
            continue
        if tokens.word(i + 1) != "(" or i + 1 not in tokens.close:
            continue
        end = i - 1
        if tokens.word(end - 1) == "?":
            end -= 1
        start = receiver_start(tokens, end)
        first, stop = unwrap_receiver_preserving(tokens, start, end)
        if first + 1 == stop:
            if not tokens.ident(first) or tokens.ident(first) == "Files":
                continue
        else:
            suffix = lambda_suffix(tokens, stop)
            if not suffix:
                continue
            callee, _, receiver = suffix
            if receiver is None and not (tokens.ident(callee) in ("let", "run")
                                         and tokens.word(callee - 1) == "." and receiver_end(tokens, callee) > first):
                continue
        yield tokens.starts[start], tokens.starts[tokens.close[i + 1]] + 1, (first, stop)


def receiver_start(tokens, end):
    """Walk a postfix receiver backwards, keeping calls and grouped expressions intact."""
    while end > 0:
        if tokens.words[end - 2:end] == ["!", "!"]:
            end -= 2
            continue
        first = tokens.open.get(end - 1, end - 1)
        if tokens.word(first) in ("(", "{"):
            suffix = lambda_suffix(tokens, end) if tokens.word(first) == "{" else None
            callee = suffix[0] if suffix else lambda_callee(tokens, first)
            if (tokens.ident(callee) and tokens.word(callee) not in ("return", "else", "do")
                    and (tokens.word(first) != "(" or not tokens.line_break(first))):
                first = callee
        if tokens.word(first - 1) != ".":
            return first
        end = receiver_end(tokens, first)
    return end


def scope_results(tokens, brace, start, labels):
    """Combine the tail with exits to this lambda, even from inside inline blocks."""
    end = tokens.close[brace]
    arms = [(a, b) for a, b in tokens.block_arms(start, end) if tokens.word(a) != "return"]
    for site in return_sites(tokens, brace):
        labeled = tokens.word(site + 1) == "@"
        target = tokens.ident(site + 2) if labeled else None
        if labeled and any(brace < i < site < tokens.close[i] and label == target
                           for i, label in labels.items()):
            continue  # A nearer lambda owns this label.
        value = site + (3 if labeled else 1)
        results, _ = tokens.value_arms(value, end)
        if target != labels[brace] or not results or tokens.line_break(value):
            # An unexplained exit cannot prove a buffer. Keep other reachable
            # results too, including captured writers on a non-writer receiver.
            arms.append((site, site + 1))
        arms.extend(results)
    return arms


def writer_shadow(tokens, writers, receiver):
    """Follow the receiver's reachable bindings back to enclosing file writers."""
    first, stop = receiver
    use = first if first + 1 == stop else stop
    body = min(writers)
    assignments, resolve = binding_arms(tokens, use)
    word = tokens.word
    # Include completed sibling blocks: a local alias can be initialized by
    # one of their results. Innermost parameters take precedence at each use.
    scopes, receivers, results, labels = {}, {}, {}, {}
    for i in range(use - 1, body - 1, -1):
        if i in writers:
            scopes[i] = writers[i]
            continue
        if word(i) != "{" or i not in tokens.close:
            continue
        paths = tokens.parameter_paths(i + 1, "->")
        # The first index selects the lambda argument, the rest select its components.
        scopes[i] = {tokens.ident(j): path[1:] for j, path in paths.items()}
        end = tokens.close[i] + 1
        call = lambda_suffix(tokens, end)
        while word(end) == ")" or (word(end) == "," and word(end + 1) == ")"):
            after = end + 1 + (word(end) == ",")
            suffix = lambda_suffix(tokens, after)
            if not suffix or suffix[1] != i:
                break
            call, end = suffix, after
        if not call:
            continue
        callee, _, with_receiver = call
        method = tokens.ident(callee)
        label = i
        while word(label - 1) == "(":
            label -= 1
        labels[i] = tokens.ident(label - 2) if word(label - 1) == "@" else method
        if word(callee - 1) == "." and method in ("let", "also", "run", "apply"):
            before = receiver_end(tokens, callee)
            receivers[i] = receiver_start(tokens, before), before
        elif with_receiver is not None:
            receivers[i] = with_receiver
        else:
            if not paths and method in ("forEach", "onEach", "map"):
                scopes[i] = {"it": ()}
            continue
        if not paths:
            scopes[i] = {"it" if method in ("let", "also") else "this": ()}
        if method in ("let", "run", "with"):
            start = i + 1
            if paths:
                # Skip any function-type arrows in the final parameter's type.
                arrow = max(paths) + 1
                while word(arrow) in (":", ",", ")"):
                    arrow = tokens.type_end(arrow + 1) if word(arrow) == ":" else arrow + 1
                if word(arrow) == "->":
                    start = arrow + 1
            results[end] = i, start

    def parameter(symbol, at):
        return next((i for i, names in scopes.items() if i < at < tokens.close.get(i, use + 1)
                     and symbol in names), None)

    def expand(symbol, at):
        start = resolve(symbol, at)
        return start, [arm for rhs, arms in assignments.get(start, {}).items() if rhs < at for arm in arms]

    def refers_to_writer(symbol, at, seen):
        start = resolve(symbol, at)
        binding = parameter(symbol, at)
        if not isinstance(start, int) or (binding is not None and start < binding):
            if binding in receivers:
                arms, _ = tokens.value_arms(*receivers[binding])
                parts = component_arms(tokens, arms, scopes[binding][symbol], expand)
                return any(aliases(a, b, seen) for a, b in parts)
            return binding in writers
        for rhs, arms in assignments[start].items():
            key = start, rhs
            if body < rhs < at and key not in seen and any(aliases(a, b, seen | {key}) for a, b in arms):
                return True
        return False

    def constructor(first, end):
        head = first + (word(first) == "new")
        while head + 2 < end and word(head + 1) == "." and tokens.ident(head + 2):
            head += 2
        if word(head + 1) == "(" and tokens.close.get(head + 1) == end - 1:
            return head
        return None

    buffers = {"StringBuilder", "StringBuffer", "StringWriter", "CharArrayWriter", "ByteArrayOutputStream"}

    def buffer_result(first, end, brace, seen=frozenset()):
        first, end = unwrap_receiver_preserving(tokens, first, end)
        if first + 1 == end:
            name = tokens.ident(first)
            start = resolve(name, first)
            if (not isinstance(start, int) or start <= brace or start in seen
                    or (parameter(name, first) or 0) > start):
                return False
            sources = [arms for rhs, arms in assignments[start].items() if rhs < first]
            return bool(sources) and all(arms and all(buffer_result(a, b, brace, seen | {start})
                                                      for a, b in arms) for arms in sources)
        head = constructor(first, end)
        return head is not None and tokens.ident(head) in buffers

    def aliases(first, end, seen):
        def reference(i):
            return refers_to_writer(tokens.ident(i), i, seen)

        first, end = unwrap_receiver_preserving(tokens, first, end)
        if first + 1 == end:
            return reference(first)

        if end in results:
            brace, start = results[end]
            arms = scope_results(tokens, brace, start, labels)
            if aliases(*receivers[brace], seen):
                # Only proven copies on every path disconnect an active writer.
                return not arms or not all(buffer_result(a, b, brace) for a, b in arms)
            return any(aliases(a, b, seen) for a, b in arms)

        # A buffer copies data even when its constructor reads the writer.
        # A stream adapter instead forwards writes to its first argument.
        head = constructor(first, end)
        if head is not None and tokens.ident(head) in buffers:
            return False
        if head is not None and tokens.ident(head) in ("BufferedWriter", "PrintWriter", "OutputStreamWriter"):
            arms, _ = tokens.value_arms(head + 2, end - 1)
            return any(aliases(a, b, seen) for a, b in arms)
        # An unknown wrapper may still forward the writer.
        return any(reference(i) for i in range(first, end)
                   if tokens.ident(i) and word(i - 1) != "." and word(i + 1) != "(")

    if aliases(first, stop, set()):
        return None
    if first + 1 != stop:
        return body
    name = tokens.ident(first)
    binding = parameter(name, use) or body
    start = resolve(name, use)
    return max(binding, start) if isinstance(start, int) else binding


def use_lambda(tokens, i):
    """Locate the lambda passed to .use, including a grouped or named block argument."""
    if tokens.word(i) != "." or tokens.ident(i + 1) != "use":
        return None
    i = tokens.generics(i + 2)
    end = None
    if tokens.words[i:i + 2] == ["(", ")"]:
        i += 2  # Empty argument list before a trailing lambda.
    elif tokens.word(i) == "(" and i in tokens.close:
        i, end = block_argument(tokens, i + 1, tokens.close[i])
    if tokens.word(i + 1) == "@" and tokens.ident(i):
        i += 2
    if tokens.words[i:i + 2] == ["fun", "("] and i + 1 in tokens.close:
        params = tokens.parameters(i + 2, ")")
        i = tokens.close[i + 1] + 1
        if tokens.word(i) == ":":
            i = tokens.type_end(i + 1)
        if tokens.word(i) == "=" and end is not None and i + 1 < end:
            return i, end, params
    else:
        params = tokens.parameters(i + 1) or {"it"}
    if tokens.word(i) == "{" and i in tokens.close and (end is None or tokens.close[i] == end - 1):
        return i, tokens.close[i], params
    return None


def stream_write(code, pairs, tokens, pos, owner, receiver):
    """Distinguish output handles from in-memory buffers and unrelated write methods."""
    prefix = code[owner[0] if owner else 0:pos]
    writers = {}
    for opener in PUBLISH.finditer(code, owner[0] if owner else 0, pos):
        if (opener["file"] not in {"newOutputStream", "newBufferedWriter"}
                and opener["extension"] not in {"outputStream", "bufferedWriter", "FileOutputStream", "FileWriter"}):
            continue
        close = pairs.get(opener.end() - 1)
        while close is not None and (adapter := STREAM_ADAPTER.match(code, close + 1, pos)):
            close = pairs.get(adapter.end() - 1)
        if close is None:
            continue
        i = tokens.at(close + 1)
        if tokens.word(i) == "?":
            i += 1
        elif tokens.words[i:i + 2] == ["!", "!"]:
            i += 2
        block = use_lambda(tokens, i)
        if block is not None:
            body, end, params = block
            if tokens.starts[body] < pos < tokens.starts[end]:
                writers[body] = params
    first, stop = receiver
    name = tokens.ident(first) if first + 1 == stop else None
    named_writer = any(name in params for params in writers.values())
    if writers:
        shadow = writer_shadow(tokens, writers, receiver)
        if shadow is None:
            return True
        if named_writer:
            prefix = code[tokens.starts[shadow]:pos]
    if name is None:
        return False
    symbol = re.escape(name)
    if re.search(rf'\b{symbol}\s*=\s*(?:Files\s*\.\s*new(?:OutputStream|BufferedWriter)|'
                 rf'(?:new\s+)?File(?:OutputStream|Writer)|\w+\.(?:outputStream|bufferedWriter))\s*\(', prefix):
        return True
    buffer = (rf'\b(?:val|var|StringBuilder|StringBuffer|StringWriter|ByteArrayOutputStream)\s+{symbol}\s*=\s*'
              r'(?:new\s+)?(?:java\.(?:io|lang)\.)?(?:ByteArrayOutputStream|StringWriter|StringBuilder|StringBuffer)\s*\(')
    return not named_writer and STREAM_NAME.fullmatch(name) and not re.search(buffer, prefix)


def private_destination(text, code, pairs, tokens, owner, pos, argument=None):
    """Prove local creation of a temporary file or a child of a fresh directory."""
    if not owner or "createTemp" not in code[owner[0]:pos]:
        return False
    if argument is None:
        dest = PATH_RECEIVER.search(code, max(owner[0], pos - 256), pos)
    else:
        dest = PATH_EXPR.match(code, argument)
        if dest and not re.compile(r'\s*[,)]').match(code, dest.end()):
            return False
    return private_path(text, code, pairs, tokens, owner, pos, dest)


def private_path(text, code, pairs, tokens, owner, pos, dest):
    if not dest:
        return False
    name, child = dest.groups()
    if child == "@":
        # An absolute path or parent traversal can escape a temporary directory.
        literal = literal_at(text, dest.start(2))
        if not literal or not re.fullmatch(r'"(?!\.{1,2}")[\w.-]+"', literal):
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
            if not private_path(text, code, pairs, tokens, owner, decl.start(), resolved):
                return False
        if not re.compile(r'[ \t\r]*(?:;|\n(?!\s*\.)|})').match(code, end + 1):
            return False
        use = tokens.at(pos)
        for i in range(tokens.at(end + 1), use):
            if tokens.word(i) == "{" and tokens.close.get(i, 0) >= use:
                if name in tokens.parameters(i + 1):
                    return False
            if tokens.word(i) in ("val", "var") and tokens.word(i + 1) == "(":
                if not out_of_scope(code, pairs, tokens.starts[i], pos) and name in tokens.parameters(i + 2, ")"):
                    return False
        shadow = (rf'\b{name}\s*=(?!=)|\b(?:val|var|Path)\s+{name}\b|'
                  rf'\bfor\s*\([^{{}};]*\b{name}\b[^{{}};]*\bin\b')
        return not re.search(shadow, code[end + 1:pos])
    return False


def publication_risks(text, code, pairs, tokens, scope, journaled):
    """Detect partial publication even after the last gate, or in a gate-free helper."""
    calls = [m for m in PUBLISH.finditer(code) if m.end() - 1 in pairs]
    loops = list(loop_bodies(code, pairs))
    protected = journaled | set(journal_sites(code, pairs, tokens, loops))
    alternatives = []
    if sum(m["file"] == "move" for m in calls) > 1:
        alternatives = list(exclusive_arms(code, pairs, tokens, scope))
    risks, moves = {}, defaultdict(list)
    for pos, end, receiver in stream_calls(tokens):
        owner = scope(pos)
        if (any(a <= pos < b and scope(a) == owner for a, b in loops)
                and stream_write(code, pairs, tokens, pos, owner, receiver)):
            risks[pos] = end, "unjournaled_loop"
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
        if moving:
            replace = any(map(replace_option, args[2:]))
            for first, src, dst, replaced in moves[owner]:
                if any(a <= first < b and c <= pos < d for a, b, c, d in alternatives):
                    continue
                if (replaced and replace) or ((replace or replaced) and (dst == args[0] or src == dest)):
                    if first not in risks or risks[first][1] == "unjournaled_loop":
                        risks[first] = close + 1, "sequential_replace"
            moves[owner].append((pos, args[0], dest, replace))
        if loop is None:
            continue
        if not moving:
            argument = None
            if call["file"] or call["extension"] in {"copyTo", "FileOutputStream", "FileWriter"}:
                start = call.end()
                if call["file"] == "copy":
                    start = code.index(",", start + len(args[0]), close) + 1
                argument = re.compile(r'\s*').match(code, start).end()
            if private_destination(text, code, pairs, tokens, owner, pos, argument):
                continue
        risks[pos] = close + 1, "unjournaled_loop"
    return risks


def early_mutations(code, pairs, tokens, reasons=None, text=None):
    """Compare writes and later gates within one method, including nested control blocks."""
    writes = list(WRITE.finditer(code))
    if not writes and not PUBLISH.search(code) and "append" not in tokens.code and "write" not in tokens.code:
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
    risks = publication_risks(text or code, code, pairs, tokens, scope, journaled)
    gates.sort(key=lambda match: match.start())
    for write in writes:
        owner = scope(write.start())
        # A staged write is private. Moving the temporary file onto an input is publication.
        if "move" not in write[0] and "copy" not in write[0] and "rename" not in write[0]:
            argument = re.compile(r'\s*').match(code, write.end()).end() if "Files" in write[0] else None
            if private_destination(text or code, code, pairs, tokens, owner, write.start(), argument):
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


def source_findings(text, strict_code, reasons=None):
    """All structural checks share one lexer and one source coordinate system."""
    strict_pairs = delimiters(strict_code)
    tokens = Kotlin(strict_code)
    for start, end in soft_handlers(strict_code, strict_pairs, tokens):
        yield "silent_fallback", start, end
    for match in FALLBACK_BRANCH.finditer(strict_code):
        if not re.search(r'\bfun\s+$', strict_code[max(0, match.start() - 16):match.start()]):
            yield "silent_fallback", match.start(), match.end()
    for start, end in target_literals(text, strict_code, strict_pairs):
        yield "hardcoded_target", start, end
    for start, end in early_mutations(strict_code, strict_pairs, tokens, reasons, text):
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
        tokens = Kotlin(code)
        pairs = tokens.offset_pairs()
        types = {m.end() - 1: "" for m in re.finditer(r'\bcompanion\s+object\s*\{', code)}
        for header in class_headers(tokens):
            if header.body is not None and header.name != "anonymous":
                types[header.body] = header.name
        owners = [(start, pairs[start], name) for start, name in sorted(types.items()) if name and start in pairs]

        def context(pos, limit=None):
            classes = tuple(name for begin, end, name in owners if begin <= pos < end)
            return Expression(text, code[:limit], pos, package, classes, imports)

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
        for _, results in id_properties(tokens):
            choices = []
            for rhs, stop in results:
                pos = tokens.starts[rhs]
                # End a returned expression before its closing group or the next else arm.
                end = tokens.starts[stop] if stop is not None else len(code)
                # Dynamic builders and method calls still need runtime registration evidence.
                if pos not in forwarded and (SET_CALL.match(code, pos, end) or VALUE.match(code, pos, end)):
                    choices.append(context(pos, end))
            if choices:
                registrations.append(choices)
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
            token = literal_at(ctx.text, pos)
            require(token is not None, "invalid string")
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

    for choices in registrations:
        # Alternative exits of one getter can advertise the same ID. Preserve
        # repetitions within any one result and collisions with other passes.
        groups = defaultdict(Counter)
        for ctx in choices:
            try:
                values = evaluate(ctx, set())
                require(isinstance(values, tuple) and values and all(isinstance(v, str) for v in values),
                        "empty or invalid set")
                expr = VALUE.match(ctx.code, ctx.pos)
                reference = bool(expr and re.fullmatch(REFERENCE, expr[0]))
                groups[reference] |= Counter(values)
            except (ValueError, RecursionError):
                if errors is None:
                    raise
                errors.append("unresolved or empty rule ID in pass registration")
        for reference, counts in groups.items():
            yield reference, tuple(counts.elements())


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
    pairs = Kotlin(code).offset_pairs()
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
PassDeclaration = namedtuple("PassDeclaration", "name abstract parents direct registered")


VISIBILITY = {"private", "protected", "internal", "public"}
Header = namedtuple("Header", "start end body name abstract parents")


def class_headers(tokens):
    """Share class boundaries between field ownership and the pass inheritance graph."""
    word = tokens.word
    for i, kind in enumerate(tokens.words):
        if kind not in ("class", "object", "interface") or word(i - 1) in ("::", "."):
            continue
        anonymous = kind == "object" and word(i + 1) == ":"
        if not anonymous and not word(i + 1).isidentifier():
            continue
        name = "anonymous" if anonymous else word(i + 1)
        k = i - 1
        while word(k) in VISIBILITY or word(k) in ("static", "inner", "data", "open", "final"):
            k -= 1
        abstract = kind == "interface" or word(k) in ("abstract", "sealed")
        j = tokens.generics(i + 1 if anonymous else i + 2)
        ctor = tokens.annotations(j)
        while word(ctor) in VISIBILITY:
            ctor = tokens.annotations(ctor + 1)
        if word(ctor) == "constructor":
            ctor += 1
        if word(ctor) == "(" and ctor in tokens.close:
            j = tokens.close[ctor] + 1
        parents = set()
        while word(j) in (":", ",", "extends", "implements"):
            j = tokens.annotations(j + 1)
            if not word(j).isidentifier():
                break
            while word(j + 1) == ".":
                j += 2
            parents.add(word(j))
            j = tokens.generics(j + 1)
            if word(j) == "(" and j in tokens.close:
                j = tokens.close[j] + 1
            if word(j) == "by":
                j += 1
                first = j
                while word(j) and word(j) not in (",", "{", "}", ";", "where"):
                    if j > first and tokens.line_break(j) and word(j) not in (".", "?"):
                        break
                    after = tokens.generics(j)
                    j = after if after > j else tokens.close.get(j, j) + 1
        if word(j) == "where":
            while word(j + 2) == ":":
                j = tokens.type_end(j + 3)
                if word(j) != ",":
                    break
        body = tokens.starts[j] if word(j) == "{" and j in tokens.close else None
        end = tokens.starts[tokens.close[j]] + 1 if body is not None else tokens.starts[j]
        yield Header(tokens.starts[i], end, body, name, abstract, parents)


def return_sites(tokens, body):
    """Walk inline blocks, excluding returns owned by nested functions and types."""
    i = body + 1
    end = tokens.close.get(body, body)
    nested_types = set()
    if any(word in ("class", "object", "interface") for word in tokens.words[i:end]):
        nested_types = {header.body for header in class_headers(tokens)}
    while i < end:
        if tokens.starts[i] in nested_types:
            i = tokens.close[i]
        elif tokens.word(i) == "return":
            yield i
        elif tokens.word(i) == "fun":
            # Named and anonymous functions may have default arguments and
            # either a block body or an expression containing inline calls.
            j = i + 1
            while j < end and tokens.word(j) not in ("{", "=", ";", "}"):
                j = tokens.close.get(j, j) + 1
            if tokens.word(j) == "{" and j in tokens.close:
                i = tokens.close[j]
            elif tokens.word(j) == "=":
                _, after = tokens.value_arms(j + 1, end)
                i = after - 1
        i += 1


def getter_returns(tokens, body):
    """Unlabeled returns cross lambda boundaries, but never a nested function."""
    for i in return_sites(tokens, body):
        if tokens.word(i + 1) != "@":
            yield from tokens.value_arms(i + 1, tokens.close[body])[0]


def id_properties(tokens):
    """Yield each registration site and its possible result spans."""
    for i, word in enumerate(tokens.words):
        if word == "getRegisteredRuleIds" and tokens.words[i + 1:i + 4] == ["(", ")", "{"]:
            yield tokens.starts[i], tuple(getter_returns(tokens, i + 3))
        if word != "override":
            continue
        j = tokens.annotations(i + 1)
        if tokens.word(j) not in ("val", "var") or tokens.word(j + 1) != "registeredRuleIds":
            continue
        j += 2
        if tokens.word(j) == ":":
            j = tokens.type_end(j + 1)
        j = tokens.annotations(j)
        if tokens.words[j:j + 3] == ["get", "(", ")"]:
            j += 3
            if tokens.word(j) == ":":
                j = tokens.type_end(j + 1)
            if tokens.word(j) == "{":
                yield tokens.starts[i], tuple(getter_returns(tokens, j))
                continue
        yield tokens.starts[i], ((j + 1, None),) if tokens.word(j) == "=" else ()


def empty_ids(tokens, i):
    while tokens.word(i) == "(":
        i += 1
    if tokens.words[i:i + 4] == ["kotlin", ".", "collections", "."]:
        i += 4
    if tokens.word(i) not in ("setOf", "emptySet"):
        return False
    j = tokens.generics(i + 1)
    return tokens.words[j:j + 2] == ["(", ")"]


def pass_declarations(code):
    """Isolate each named declaration, including bodyless and nested Kotlin classes."""
    code = delegated_wrappers(code)
    tokens = Kotlin(code)
    properties = list(id_properties(tokens))

    def registered(start, end):
        sites = [results for pos, results in properties if start <= pos < end and code[pos] != " "]
        return bool(sites and not any(empty_ids(tokens, rhs) for results in sites for rhs, _ in results)
                    and not re.search(r'\babstract\s+(?:override\s+)?val\s+registeredRuleIds\b', code[start:end]))

    # A child's registration cannot satisfy its enclosing pass or vice versa.
    for header in reversed(list(class_headers(tokens))):
        start, end = header.start, header.end
        yield PassDeclaration(header.name, header.abstract, header.parents,
                              bool(PASS.search(code, start, end)), registered(start, end))
        code = code[:start] + " " * (end - start) + code[end:]
    if PASS.search(code):
        yield PassDeclaration("anonymous", False, set(), True, registered(0, len(code)))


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


def missing_passes(sources):
    declarations = {path: list(pass_declarations(code)) for path, (_, code) in sources.items()}
    bases = required_bases(decl for group in declarations.values() for decl in group)
    for path, group in declarations.items():
        for decl in group:
            if not decl.abstract and not decl.registered and (decl.direct or decl.parents & bases):
                yield path, decl.name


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


# Immutable input trees from 24baf75527c8. Read only the files needed to
# distinguish pre-existing lexer differences from changes to a backend.
V1_BACKENDS_TREE = "6cf4ce7c3dc52f71cd18b62314d64d4098466b60"
V1_RULES_TREE = "9658cb6317f5d58ee0fd15b0b793079309bf4092"


def legacy_inventory(root, key, main, sources, candidates, pins):
    """Compare lexer visibility only for unpinned sites on identical R6 inputs."""
    if not candidates or main != root / "backends" / key / "src/main" or not (root / ".git").exists():
        return set()
    prefix = f"{key}/src/main/"
    paths = [prefix + rel for rel in candidates]
    try:
        docs = dict(snapshot_files(root, V1_RULES_TREE, ["protocol-baseline.json"]))
        original = read_json(docs["protocol-baseline.json"])["routes"].get(key)
        if original is None or set(original.get("reviewedFindings", [])) != set(pins):
            return set()
        differences = set()
        for path, data in snapshot_files(root, V1_BACKENDS_TREE, paths):
            rel = path.removeprefix(prefix)
            if rel not in candidates:
                continue
            text, strict_code = sources[main / rel]
            if data.decode("utf-8-sig").replace("\r\n", "\n") != text:
                continue
            legacy_code = mask(text, V1_SPAN)
            # The old mask can hide the enclosing loop even when the write
            # itself is visible. Never walk control flow on the old mask.
            loops = None
            for start, end, reason in candidates[rel]:
                if legacy_code[start:end] != strict_code[start:end]:
                    differences.add((rel, start))
                elif reason == "unjournaled_loop":
                    if loops is None:
                        loops = list(loop_bodies(strict_code, delimiters(strict_code)))
                    if any(a <= start < b and legacy_code[a:b] != strict_code[a:b] for a, b in loops):
                        differences.add((rel, start))
        return differences
    except (OSError, subprocess.CalledProcessError, ValueError, KeyError):
        # Without the historical inputs every unpinned observation blocks.
        return set()


def check_sources(main, sources, pins, *, root=None, key=None, pending=None):
    reviewed, known, findings = set(pins), Counter(), []
    candidates = defaultdict(list)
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
            findings.append((start, finding))
            if pending is not None and '"' in text:
                candidates[rel].append((start, end, reasons.get(start)))
    differences = set()
    if pending is not None and not reviewed:
        differences = legacy_inventory(root, key, main, sources, candidates, pins)
        pending.extend(f for start, f in findings if (f["file"], start) in differences)
    findings = [f for start, f in findings if (f["file"], start) not in differences]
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
    for path, name in missing_passes(sources):
        missing.append(f"{path.relative_to(main).as_posix()}#{name}")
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
    pending = []
    observations, known = check_sources(main, sources, existing.get("reviewedFindings", []),
                                        root=root, key=key, pending=pending if floor is not None else None)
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
                                   unreviewedLegacyFindings=pending,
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
