package com.modporter.core.transforms.build

internal data class DataRunPlan(
    val programArgumentsLine: String,
    val kotlinProgramArgumentsLine: String,
    val generatedResourceDir: String?,
    val outputRoot: String,
    val explicitAuthoredArgs: Boolean,
    val resourceRoots: List<String> = listOf("src/main/resources", outputRoot).distinct(),
)

/**
 * Prove and preserve Forge 1.20.1 `runs.data` arguments and `sourceSets.main.resources` alignment
 * across the full active Gradle script (Groovy DSL `minecraft`/`legacyForge` AND Kotlin DSL
 * `configure<UserDevExtension>`). The caller strips comments and multiline strings without
 * shifting offsets; all scans here are token-based so single-line string literals cannot trigger
 * false positives.
 */
internal object DataRunInputs {
    private val literal = Regex("""'(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"""")
    // Tokenize string literals atomically, dotted identifiers split on '.' so chains like
    // minecraft.runs['data'].args or runs.data.args parse uniformly without matching inside strings.
    private val token = Regex("""${literal.pattern}|[A-Za-z_][\w]*|\n|\S""")
    private val identifier = Regex("""[A-Za-z_][\w]*""")
    private val pathCall = Regex("""(?:project\.)?file\((['"])([a-zA-Z0-9_./ -]+)\1\)(?:\.absolutePath|\.getAbsolutePath\(\))?""")
    private val idLiteral = Regex("""(['"])([a-z][a-z0-9_]{1,63})\1""")
    private val gstringInterpolation = Regex("""(?<!\\)\$""")
    private val modeFlags = setOf("--all", "--client", "--server", "--validate", "--reports", "--dev")
    private val argKeywords = setOf("args", "arg", "setArgs", "programArguments", "programArgument", "arguments")
    private val forbiddenRunOps = setOf("{", "}", "setArgs", "programArguments", "programArgument", "arguments")
    private val namedRunLookups = setOf("named", "getByName", "findByName", "getAt", "create", "register", "maybeCreate")
    private val runControlFlowOrWrapperKeywords = setOf(
        "if", "else", "for", "while", "switch", "when", "try", "catch", "finally",
        "with", "configure", "tap", "apply", "run", "let", "also", "each", "forEach",
        "configureEach", "all", "matching", "do"
    )
    val USER_DEV_BLOCK_HEADER_REGEX = Regex(
        """(?:^|\n)[ \t]*(?:extensions\s*\.\s*)?configure\s*<\s*(?:[\w.]+\.)?UserDevExtension\s*>\s*(?:\(\s*\)\s*)?\{"""
    )
    private val nonAliasKeywords = setOf(
        "if", "else", "for", "while", "return", "switch", "case", "catch", "class", "interface",
        "enum", "def", "val", "var", "final", "static", "public", "private", "protected", "import",
        "package", "true", "false", "null", "new", "in", "as", "try", "finally", "throw"
    )

    private const val DEFAULT_OUTPUT_ROOT = "src/generated/resources"
    private const val DEFAULT_PROGRAM_ARGS =
        "'--mod', project.mod_id, '--all', '--output', file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()"
    private const val DEFAULT_KOTLIN_PROGRAM_ARGS =
        "\"--mod\", project.property(\"mod_id\").toString(), \"--all\", \"--output\", file(\"src/generated/resources/\").getAbsolutePath(), \"--existing\", file(\"src/main/resources/\").getAbsolutePath()"

    private fun refuse(reason: String): Nothing = error("Cannot prove data run inputs: $reason")

    private fun tokenize(text: String): List<String> = token.findAll(text).map { it.value }.toList()

    private fun normalizeRelPath(raw: String): String {
        if (raw.isBlank() || raw.startsWith('/') || raw.startsWith('\\') || ':' in raw || '$' in raw || '\\' in raw) {
            refuse("non-project resource root '$raw'")
        }
        val parts = raw.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) refuse("non-project resource root '$raw'")
        return parts.joinToString("/")
    }

    private fun isStringLiteral(tok: String): Boolean = literal.matches(tok)

    private fun isStaticStringLiteral(tok: String): Boolean {
        if (!isStringLiteral(tok)) return false
        if (tok.startsWith("\"") && gstringInterpolation.containsMatchIn(tok)) return false
        return true
    }

    private fun unquote(tok: String): String = tok.drop(1).dropLast(1)

    /** Extract a top-level named child block (body tokens) and its start/end token range. */
    private fun findNamedChildBlock(tokens: List<String>, name: String): Triple<List<String>, Int, Int>? {
        var depth = 0
        var startBrace = -1
        var nameIdx = -1
        var found: Triple<List<String>, Int, Int>? = null
        for ((i, t) in tokens.withIndex()) {
            if (t == "{") {
                if (depth == 0) {
                    var prev = i - 1
                    while (prev >= 0 && tokens[prev] == "\n") prev--
                    if (prev >= 0 && tokens[prev] == name) {
                        if (found != null) refuse("multiple $name blocks")
                        nameIdx = prev
                        startBrace = i
                    }
                }
                depth++
            } else if (t == "}") {
                depth--
                if (depth < 0) refuse("unbalanced $name block")
                if (depth == 0 && startBrace >= 0) {
                    found = Triple(tokens.subList(startBrace + 1, i), nameIdx, i)
                    startBrace = -1
                    nameIdx = -1
                }
            }
        }
        if (depth != 0) refuse("unbalanced $name block")
        return found
    }

    private fun child(tokens: List<String>, name: String): List<String>? = findNamedChildBlock(tokens, name)?.first

    /** Return index of matching closing delimiter ('}' / ')' / ']') starting at openIdx, or -1. */
    private fun matchingClose(tokens: List<String>, openIdx: Int, open: String, close: String): Int {
        var depth = 0
        for (i in openIdx until tokens.size) {
            if (tokens[i] == open) depth++
            else if (tokens[i] == close) {
                depth--
                if (depth == 0) return i
            }
        }
        return -1
    }

    /** Return index of matching opening delimiter for closeIdx, or -1. */
    private fun matchingOpen(tokens: List<String>, closeIdx: Int, open: String, close: String): Int {
        var depth = 0
        for (i in closeIdx downTo 0) {
            if (tokens[i] == close) depth++
            else if (tokens[i] == open) {
                depth--
                if (depth == 0) return i
            }
        }
        return -1
    }

    private fun nextNonNl(tokens: List<String>, from: Int): Int {
        var i = from
        while (i < tokens.size && tokens[i] == "\n") i++
        return i
    }

    private fun prevNonNl(tokens: List<String>, from: Int): Int {
        var i = from
        while (i >= 0 && tokens[i] == "\n") i--
        return i
    }

    private fun sliceBlockOrLine(tokens: List<String>, startIdx: Int): List<String> {
        var i = startIdx
        var parenDepth = 0
        var bracketDepth = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            if (parenDepth == 0 && bracketDepth == 0 && tok in setOf("\n", ";", "{")) break
            when (tok) {
                "(" -> parenDepth++
                ")" -> if (parenDepth > 0) parenDepth--
                "[" -> bracketDepth++
                "]" -> if (bracketDepth > 0) bracketDepth--
            }
            i++
        }
        if (i < tokens.size && tokens[i] == "{") {
            val end = matchingClose(tokens, i, "{", "}")
            if (end < 0) refuse("unbalanced block")
            return tokens.subList(startIdx, end + 1)
        }
        return tokens.subList(startIdx, i)
    }

    /**
     * Collect variable aliases assigned from `runs` (e.g., `def r = minecraft.runs`,
     * `val r = (minecraft.runs)`, `def r2 = r`, `def r = minecraft.getRuns()`) via fixed-point scan
     * so aliased receivers such as `r['da' + 'ta']` or `r.data` cannot bypass the pre-write contract.
     */
    private fun collectRunAliases(tokens: List<String>): Set<String> {
        val aliases = linkedSetOf("runs")
        var changed = true
        while (changed) {
            changed = false
            var i = 0
            while (i < tokens.size) {
                val lhs = tokens[i]
                if (identifier.matches(lhs) && lhs !in nonAliasKeywords && lhs !in aliases) {
                    val eqIdx = nextNonNl(tokens, i + 1)
                    if (eqIdx < tokens.size && tokens[eqIdx] == "=" &&
                        tokens.getOrNull(eqIdx + 1) != "=" &&
                        tokens.getOrNull(eqIdx - 1) !in setOf("!", "=", "<", ">", "+", "-", "*", "/")
                    ) {
                        val rhs = mutableListOf<String>()
                        var j = nextNonNl(tokens, eqIdx + 1)
                        var depth = 0
                        while (j < tokens.size) {
                            val tok = tokens[j]
                            if (depth == 0 && tok in setOf(";", "}", ",")) break
                            if (depth == 0 && tok == "\n") {
                                val lastTok = rhs.lastOrNull()
                                val nextIdx = nextNonNl(tokens, j + 1)
                                val nextTok = tokens.getOrNull(nextIdx)
                                val continues = lastTok in setOf(".", "?", "(", "[") || nextTok == "." || nextTok == "?"
                                if (!continues) break
                                j++
                                continue
                            }
                            if (tok in setOf("(", "[", "{")) depth++
                            else if (tok in setOf(")", "]", "}")) {
                                if (depth == 0) break
                                depth--
                            }
                            if (tok != "\n") rhs += tok
                            j++
                        }
                        if (rhsEvaluatesToRuns(rhs, aliases)) {
                            aliases += lhs
                            changed = true
                        }
                    }
                }
                i++
            }
        }
        return aliases
    }

    private fun rhsEvaluatesToRuns(rhsTokens: List<String>, aliases: Set<String>): Boolean {
        var slice = rhsTokens
        while (slice.size >= 2 && slice.first() == "(" && slice.last() == ")" &&
            matchingClose(slice, 0, "(", ")") == slice.lastIndex
        ) {
            slice = slice.subList(1, slice.lastIndex)
        }
        if (slice.isEmpty()) return false
        val asIdx = slice.indexOf("as")
        if (asIdx > 0) {
            slice = slice.subList(0, asIdx)
            while (slice.size >= 2 && slice.first() == "(" && slice.last() == ")" &&
                matchingClose(slice, 0, "(", ")") == slice.lastIndex
            ) {
                slice = slice.subList(1, slice.lastIndex)
            }
        }
        if (slice.size == 1 && slice[0] in aliases) return true
        if (slice.size >= 2 && slice[slice.lastIndex - 1] == "." && slice.last() in aliases) return true
        if (slice.size >= 3 && slice[slice.lastIndex - 2] == "?" && slice[slice.lastIndex - 1] == "." && slice.last() in aliases) return true
        if (slice.size >= 4 &&
            slice[slice.lastIndex - 3] == "." &&
            slice[slice.lastIndex - 2] == "getRuns" &&
            slice[slice.lastIndex - 1] == "(" &&
            slice.last() == ")"
        ) return true
        return false
    }

    /**
     * Advance past grouping closing parentheses enclosing a receiver expression such as
     * `(minecraft.runs)['data']` or `((minecraft.runs)).'data'`, while refusing to skip past
     * function-call argument lists like `foo(minecraft.runs).bar()`.
     */
    private fun advancePastGroupingCloseParens(tokens: List<String>, receiverIdx: Int, afterIdx: Int): Int {
        var pos = nextNonNl(tokens, afterIdx)
        while (pos < tokens.size && tokens[pos] == ")") {
            val openIdx = matchingOpen(tokens, pos, "(", ")")
            if (openIdx < 0 || openIdx >= receiverIdx) break
            val beforeOpen = prevNonNl(tokens, openIdx - 1)
            if (beforeOpen >= 0 && identifier.matches(tokens[beforeOpen]) && tokens[beforeOpen] !in nonAliasKeywords) {
                break
            }
            pos = nextNonNl(tokens, pos + 1)
        }
        return pos
    }

    /** Extract the first argument (before any top-level `,`) from a parenthesized call argument slice. */
    private fun firstCallArg(argSlice: List<String>): Pair<List<String>, Boolean> {
        var depth = 0
        for ((idx, tok) in argSlice.withIndex()) {
            when (tok) {
                "(", "[", "{" -> depth++
                ")", "]", "}" -> if (depth > 0) depth--
                "," -> if (depth == 0) return argSlice.subList(0, idx) to true
            }
        }
        return argSlice to false
    }

    /**
     * Validate a `runs.named(...)` / `runs[...]` / `runs.'...'` key expression.
     * Only a single static non-interpolated string literal different from `"data"` is provably unrelated
     * to `data`; `'data'` and any dynamic/concatenated/interpolated key (e.g. `'da' + 'ta'`, `"da$x"`,
     * variables) refuse pre-write.
     */
    private fun checkRunKeySlice(keySlice: List<String>, contextLabel: String) {
        if (keySlice.size == 1 && isStaticStringLiteral(keySlice[0])) {
            if (unquote(keySlice[0]) == "data") {
                refuse("$contextLabel('data') configuration")
            }
            return
        }
        refuse("dynamic $contextLabel configuration")
    }

    /**
     * Return closing `}` index if `minecraft.runs.data { ... }` is strictly the legal top-level
     * mod-sources-only form `minecraft.runs.data { mods { <id> { source <sourceSet> } ... } }`
     * migrated by `BuildSystemPass.migrateTopLevelRunModSources` (with zero custom args); otherwise -1.
     */
    private fun allowedTopLevelRunModSourcesEnd(tokens: List<String>, receiverIdx: Int, dataIdx: Int): Int {
        if (tokens[receiverIdx] != "runs") return -1
        val dotBeforeRuns = prevNonNl(tokens, receiverIdx - 1)
        if (dotBeforeRuns < 0 || tokens[dotBeforeRuns] != ".") return -1
        val ownerBeforeDot = prevNonNl(tokens, dotBeforeRuns - 1)
        if (ownerBeforeDot < 0 || tokens[ownerBeforeDot] != "minecraft") return -1
        val openBrace = nextNonNl(tokens, dataIdx + 1)
        if (openBrace >= tokens.size || tokens[openBrace] != "{") return -1
        val closeBrace = matchingClose(tokens, openBrace, "{", "}")
        if (closeBrace < 0) return -1
        val body = tokens.subList(openBrace + 1, closeBrace)
        val modsMatch = try {
            findNamedChildBlock(body, "mods")
        } catch (_: IllegalStateException) {
            return -1
        } ?: return -1
        val outsideMods = body.subList(0, modsMatch.second) + body.subList(modsMatch.third + 1, body.size)
        if (outsideMods.any { it != "\n" && it != ";" }) return -1
        val modsBody = modsMatch.first
        var k = 0
        var entries = 0
        while (k < modsBody.size) {
            val tok = modsBody[k]
            if (tok == "\n" || tok == ";") {
                k++
                continue
            }
            if (!identifier.matches(tok)) return -1
            val lb = nextNonNl(modsBody, k + 1)
            if (lb >= modsBody.size || modsBody[lb] != "{") return -1
            val rb = matchingClose(modsBody, lb, "{", "}")
            if (rb < 0) return -1
            val entryToks = modsBody.subList(lb + 1, rb).filter { it != "\n" && it != ";" }
            if (entryToks.size < 2 || entryToks[0] != "source") return -1
            val sourceExpr = entryToks.subList(1, entryToks.size)
            if (sourceExpr.any { it in argKeywords || it in setOf("{", "}", "(", ")", "[", "]") }) return -1
            entries++
            k = rb + 1
        }
        return if (entries > 0) closeBrace else -1
    }

    /**
     * Scan token sequence (outside the primary `runs { ... }` block, both inside `minecraft { ... }`
     * and elsewhere in `build.gradle` / `build.gradle.kts`) for ANY external/indirect `runs.data`,
     * dynamic `runs[...]` / `runs.named(...)` / `runs.'...'`, aliased receivers (`def r = minecraft.runs`),
     * parenthesized receivers (`(minecraft.runs)[...]`), or shared-runs configuration.
     */
    private fun checkExternalRunTokens(
        tokens: List<String>,
        allowSecondRootCheck: Boolean,
        runAliases: Set<String>
    ) {
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (allowSecondRootCheck && t in setOf("minecraft", "legacyForge")) {
                val nx = nextNonNl(tokens, i + 1)
                if (nx < tokens.size && tokens[nx] == "{") {
                    refuse("multiple minecraft/legacyForge blocks")
                }
            }
            val receiverEndIdx: Int = when {
                t in runAliases -> i
                t == "getRuns" -> {
                    val lp = nextNonNl(tokens, i + 1)
                    val rp = if (lp < tokens.size && tokens[lp] == "(") matchingClose(tokens, lp, "(", ")") else -1
                    if (rp >= 0 && tokens.subList(lp + 1, rp).all { it == "\n" }) rp else -1
                }
                else -> -1
            }
            if (receiverEndIdx >= 0) {
                var p1 = advancePastGroupingCloseParens(tokens, i, receiverEndIdx + 1)
                // Support Groovy safe-navigation (`?.`) and safe-index (`?[`) operators (P1-1)
                if (p1 < tokens.size && tokens[p1] == "?") {
                    val afterQ = nextNonNl(tokens, p1 + 1)
                    if (afterQ < tokens.size && tokens[afterQ] in setOf(".", "[")) {
                        p1 = afterQ
                    }
                }
                if (p1 < tokens.size) {
                    when (tokens[p1]) {
                        "." -> {
                            val p2 = nextNonNl(tokens, p1 + 1)
                            if (p2 < tokens.size) {
                                when (tokens[p2]) {
                                    "data" -> {
                                        val allowedEnd = if (receiverEndIdx == i) allowedTopLevelRunModSourcesEnd(tokens, i, p2) else -1
                                        if (allowedEnd >= 0) {
                                            i = allowedEnd + 1
                                            continue
                                        }
                                        refuse("external runs.data configuration")
                                    }
                                    in namedRunLookups -> {
                                        val lp = nextNonNl(tokens, p2 + 1)
                                        if (lp < tokens.size && tokens[lp] == "(") {
                                            val rp = matchingClose(tokens, lp, "(", ")")
                                            if (rp < 0) refuse("unbalanced runs.${tokens[p2]} call")
                                            val argSlice = tokens.subList(lp + 1, rp).filter { it != "\n" }
                                            val (keyArg, _) = firstCallArg(argSlice)
                                            checkRunKeySlice(keyArg, "external runs.${tokens[p2]}")
                                        }
                                    }
                                    "configureEach", "all", "matching" -> {
                                        val scope = sliceBlockOrLine(tokens, p2 + 1)
                                        if (scope.any { it in argKeywords || (isStringLiteral(it) && unquote(it) == "data") }) {
                                            refuse("external shared run arguments")
                                        }
                                    }
                                    "with", "configure", "tap" -> {
                                        val lb = nextNonNl(tokens, p2 + 1)
                                        if (lb < tokens.size && tokens[lb] == "{") {
                                            val rb = matchingClose(tokens, lb, "{", "}")
                                            if (rb < 0) refuse("unbalanced external runs.${tokens[p2]} block")
                                            val body = tokens.subList(lb + 1, rb)
                                            checkExternalRunsBlockBody(body, runAliases)
                                        }
                                    }
                                    else -> {
                                        if (isStringLiteral(tokens[p2])) {
                                            checkRunKeySlice(listOf(tokens[p2]), "external runs.<quoted>")
                                        }
                                    }
                                }
                            }
                        }
                        "[" -> {
                            val rb = matchingClose(tokens, p1, "[", "]")
                            if (rb < 0) refuse("unbalanced runs[...] subscript")
                            val keySlice = tokens.subList(p1 + 1, rb).filter { it != "\n" }
                            checkRunKeySlice(keySlice, "external runs[...]")
                        }
                        "{" -> {
                            // Standalone `minecraft.runs { ... }` or `r { ... }` outside primary runs block
                            val rb = matchingClose(tokens, p1, "{", "}")
                            if (rb < 0) refuse("unbalanced external runs block")
                            val body = tokens.subList(p1 + 1, rb)
                            checkExternalRunsBlockBody(body, runAliases)
                        }
                    }
                }
            }
            i++
        }
    }

    private fun checkExternalRunsBlockBody(body: List<String>, runAliases: Set<String>) {
        if (child(body, "data") != null ||
            child(body, "configureEach")?.any { it in argKeywords } == true ||
            child(body, "all")?.any { it in argKeywords } == true ||
            child(body, "matching")?.any { it in argKeywords } == true
        ) {
            refuse("external runs.data configuration")
        }
        checkRunsInnerLookups(body, runAliases)
        checkExternalRunTokens(body, allowSecondRootCheck = false, runAliases = runAliases)
    }

    /**
     * Structural scan inside a `runs { ... }` body (excluding the canonical top-level `data { ... }` block):
     * - Refuses `data({ ... })`, `data(...)`, `data.args`, `'data' { ... }`, dynamic run names,
     *   and `named(...)` / `getByName(...)` / `create(...)` with `'data'` or dynamic keys.
     * - Recurses into control-flow and wrapper blocks (`if (...) { ... }`, `else { ... }`, `for`,
     *   `while`, `when`, `with`, `configure`, `tap`, `apply`, etc.) so `if (true) { data({ ... }) }`
     *   and `if (true) { create("data") { ... } }` are ALWAYS refused pre-write.
     * - Inside known non-`data` sibling run blocks (e.g., `client { args '--username', 'data' }`),
     *   NEVER treats a plain string literal `'data'` as a `data` run key, while still running
     *   `checkExternalRunTokens` inside sibling bodies.
     */
    private fun checkRunsInnerLookups(runsOutsideData: List<String>, runAliases: Set<String>, insideNestedControlFlow: Boolean = false) {
        var idx = 0
        while (idx < runsOutsideData.size) {
            val tok = runsOutsideData[idx]
            if (tok == "data") {
                val nx = nextNonNl(runsOutsideData, idx + 1)
                if (nx < runsOutsideData.size && runsOutsideData[nx] in setOf(".", "(", "?")) {
                    refuse("indirect data configuration")
                }
                if (insideNestedControlFlow && nx < runsOutsideData.size && runsOutsideData[nx] == "{") {
                    refuse("conditional or indirect data configuration")
                }
            }
            if (isStringLiteral(tok)) {
                if (isStaticStringLiteral(tok)) {
                    if (unquote(tok) == "data") {
                        refuse("indirect data configuration")
                    }
                } else {
                    val nx = nextNonNl(runsOutsideData, idx + 1)
                    if (nx < runsOutsideData.size && runsOutsideData[nx] in setOf("{", "(", ".", "[")) {
                        refuse("dynamic runs key configuration")
                    }
                }
            }
            if (tok in namedRunLookups) {
                val lp = nextNonNl(runsOutsideData, idx + 1)
                if (lp < runsOutsideData.size && runsOutsideData[lp] == "(") {
                    val rp = matchingClose(runsOutsideData, lp, "(", ")")
                    if (rp < 0) refuse("unbalanced runs $tok call")
                    val argSlice = runsOutsideData.subList(lp + 1, rp).filter { it != "\n" }
                    val (keyArg, _) = firstCallArg(argSlice)
                    checkRunKeySlice(keyArg, "runs.$tok")
                    val afterCall = nextNonNl(runsOutsideData, rp + 1)
                    if (afterCall < runsOutsideData.size && runsOutsideData[afterCall] == "{") {
                        val close = matchingClose(runsOutsideData, afterCall, "{", "}")
                        if (close < 0) refuse("unbalanced runs $tok block")
                        // Safe static non-data sibling run block: check external runs tokens only
                        checkExternalRunTokens(runsOutsideData.subList(afterCall + 1, close), allowSecondRootCheck = false, runAliases = runAliases)
                        idx = close + 1
                        continue
                    }
                    idx = rp + 1
                    continue
                }
            }
            if (tok == "[") {
                val rb = matchingClose(runsOutsideData, idx, "[", "]")
                if (rb < 0) refuse("unbalanced runs[...] subscript")
                val prevTok = runsOutsideData.getOrNull(prevNonNl(runsOutsideData, idx - 1))
                if (prevTok == null || prevTok == "this" || prevTok in runAliases || prevTok == ")") {
                    val keySlice = runsOutsideData.subList(idx + 1, rb).filter { it != "\n" }
                    checkRunKeySlice(keySlice, "runs[...]")
                }
                idx = rb + 1
                continue
            }
            if (tok in runControlFlowOrWrapperKeywords) {
                var pos = nextNonNl(runsOutsideData, idx + 1)
                if (pos < runsOutsideData.size && runsOutsideData[pos] == "(") {
                    val rp = matchingClose(runsOutsideData, pos, "(", ")")
                    if (rp < 0) refuse("unbalanced $tok condition")
                    pos = nextNonNl(runsOutsideData, rp + 1)
                }
                if (pos < runsOutsideData.size && runsOutsideData[pos] == "{") {
                    val close = matchingClose(runsOutsideData, pos, "{", "}")
                    if (close < 0) refuse("unbalanced $tok block")
                    val body = runsOutsideData.subList(pos + 1, close)
                    if (tok in setOf("configureEach", "all", "matching") && body.any { it in argKeywords }) {
                        refuse("shared run arguments")
                    }
                    checkRunsInnerLookups(body, runAliases, insideNestedControlFlow = true)
                    idx = close + 1
                    continue
                }
                idx++
                continue
            }
            if (tok == "{") {
                val close = matchingClose(runsOutsideData, idx, "{", "}")
                if (close < 0) refuse("unbalanced block inside runs")
                val prevIdx = prevNonNl(runsOutsideData, idx - 1)
                val prevTok = runsOutsideData.getOrNull(prevIdx)
                val isSafeNamedSiblingRun = prevTok != null &&
                    identifier.matches(prevTok) &&
                    prevTok !in runControlFlowOrWrapperKeywords &&
                    prevTok != "data" &&
                    prevTok !in nonAliasKeywords
                val body = runsOutsideData.subList(idx + 1, close)
                if (isSafeNamedSiblingRun) {
                    // Sibling run block (e.g., `client { args '--username', 'data' }`):
                    // do not reject bare 'data' string args, but still check external runs.* / aliases.
                    checkExternalRunTokens(body, allowSecondRootCheck = false, runAliases = runAliases)
                } else {
                    checkRunsInnerLookups(body, runAliases, insideNestedControlFlow = true)
                }
                idx = close + 1
                continue
            }
            idx++
        }
        // Catch any nested `minecraft.runs.data`, `minecraft.getRuns()`, or aliased `r[...]`
        checkExternalRunTokens(runsOutsideData, allowSecondRootCheck = false, runAliases = runAliases)
    }

    private fun parseStaticResourcePathExpr(exprTokens: List<String>, strictRefusal: Boolean): String? {
        fun fail(): String? {
            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
            return null
        }
        val cleaned = exprTokens.filter { it != "\n" }
        if (cleaned.isEmpty()) return fail()
        val unwrapped = if (cleaned.first() == "(" && cleaned.last() == ")") {
            val close = matchingClose(cleaned, 0, "(", ")")
            if (close == cleaned.lastIndex) cleaned.subList(1, cleaned.lastIndex) else cleaned
        } else cleaned
        if (unwrapped.isEmpty()) return fail()
        var parenDepth = 0
        for (tok in unwrapped) {
            if (tok == "(") parenDepth++
            else if (tok == ")") parenDepth--
            else if (parenDepth == 0 && tok in setOf(",", "+", "{", "}")) {
                return fail()
            }
        }
        if (parenDepth != 0) return fail()
        val raw = if (unwrapped.size == 1 && isStaticStringLiteral(unwrapped[0])) {
            unquote(unwrapped[0])
        } else {
            val joined = unwrapped.joinToString("")
            val m = pathCall.matchEntire(joined) ?: return fail()
            m.groupValues[2]
        }
        return if (strictRefusal) {
            normalizeRelPath(raw)
        } else {
            runCatching { normalizeRelPath(raw) }.getOrNull()
        }
    }

    private fun parseAdditiveSrcDirs(
        toks: List<String>,
        startIdx: Int,
        outDirs: MutableList<String>,
        strictRefusal: Boolean
    ): Int {
        fun skipToStmtEnd(from: Int): Int {
            var k = from
            var d = 0
            while (k < toks.size) {
                val p = toks[k]
                if (d == 0 && p in setOf("\n", ";")) break
                if (p in setOf("(", "[", "{")) d++
                else if (p in setOf(")", "]", "}")) d--
                k++
            }
            return k
        }
        val plusIdx = nextNonNl(toks, startIdx)
        if (plusIdx + 1 >= toks.size || toks[plusIdx] != "+" || toks[plusIdx + 1] != "=") {
            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
            return skipToStmtEnd(startIdx)
        }
        val rhsIdx = nextNonNl(toks, plusIdx + 2)
        if (rhsIdx >= toks.size) {
            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
            return rhsIdx
        }
        if (toks[rhsIdx] == "[") {
            val close = matchingClose(toks, rhsIdx, "[", "]")
            if (close < 0) {
                if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                return skipToStmtEnd(rhsIdx)
            }
            val parsed = mutableListOf<String>()
            val elem = mutableListOf<String>()
            var depth = 0
            var ok = true
            for (k in (rhsIdx + 1) until close) {
                val part = toks[k]
                if (part == "\n") continue
                if (part == "(") depth++
                else if (part == ")") depth--
                else if (part in setOf("{", "}", "[", "]")) {
                    if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    ok = false
                    break
                } else if (depth == 0 && part == ",") {
                    val dir = parseStaticResourcePathExpr(elem, strictRefusal)
                    if (dir == null) { ok = false; break }
                    parsed += dir
                    elem.clear()
                    continue
                }
                elem += part
            }
            if (ok) {
                if (depth != 0 || elem.isEmpty()) {
                    if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    ok = false
                } else {
                    val dir = parseStaticResourcePathExpr(elem, strictRefusal)
                    if (dir == null) ok = false else parsed += dir
                }
            }
            var tail = close + 1
            while (tail < toks.size && toks[tail] !in setOf("\n", ";")) {
                if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                ok = false
                tail++
            }
            if (ok) outDirs.addAll(parsed)
            return tail
        }
        val expr = mutableListOf<String>()
        var i = rhsIdx
        var depth = 0
        var ok = true
        while (i < toks.size) {
            val part = toks[i]
            if (depth == 0 && (part == ";" || (part == "\n" && expr.isNotEmpty()))) break
            i++
            if (part == "\n") continue
            if (part == "(") depth++
            else if (part == ")") depth--
            else if (part in setOf("{", "}", "[", "]")) {
                if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                ok = false
            }
            expr += part
        }
        if (depth != 0) {
            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
            return i
        }
        if (ok) {
            parseStaticResourcePathExpr(expr, strictRefusal)?.let { outDirs += it }
        }
        return i
    }

    private fun parseResourcesBlockTokens(
        toks: List<String>,
        outDirs: MutableList<String>,
        strictRefusal: Boolean
    ) {
        var i = 0
        while (i < toks.size) {
            val t = toks[i++]
            if (t in setOf("\n", ";")) continue
            when (t) {
                "srcDirs" -> {
                    i = parseAdditiveSrcDirs(toks, i, outDirs, strictRefusal)
                }
                "srcDir" -> {
                    val expr = mutableListOf<String>()
                    var depth = 0
                    var ok = true
                    while (i < toks.size) {
                        val part = toks[i]
                        if (depth == 0 && (part == ";" || (part == "\n" && expr.isNotEmpty()))) break
                        i++
                        if (part == "\n") continue
                        if (part == "(") depth++
                        else if (part == ")") depth--
                        else if (part in setOf("{", "}")) {
                            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                            ok = false
                        }
                        expr += part
                    }
                    if (depth != 0) {
                        if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    } else if (ok) {
                        parseStaticResourcePathExpr(expr, strictRefusal)?.let { outDirs += it }
                    }
                }
                "exclude", "include" -> {
                    var depth = 0
                    while (i < toks.size) {
                        val part = toks[i]
                        if (depth == 0 && part in setOf("\n", ";")) break
                        i++
                        if (part == "(") depth++
                        else if (part == ")") depth--
                        else if (part in setOf("{", "}")) {
                            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                        }
                    }
                    if (depth != 0 && strictRefusal) {
                        refuse("unprovable custom main.resources source directory configuration")
                    }
                }
                else -> {
                    if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    var depth = 0
                    while (i < toks.size) {
                        val part = toks[i++]
                        if (part == "{") depth++
                        else if (part == "}") {
                            depth--
                            if (depth <= 0) break
                        } else if (depth == 0 && part in setOf("\n", ";")) break
                    }
                }
            }
        }
    }

    private fun parseResourcesContinuation(
        toks: List<String>,
        startIdx: Int,
        outDirs: MutableList<String>,
        strictRefusal: Boolean
    ): Int {
        val nx = nextNonNl(toks, startIdx)
        if (nx >= toks.size) {
            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
            return nx
        }
        when (toks[nx]) {
            "{" -> {
                val close = matchingClose(toks, nx, "{", "}")
                if (close < 0) {
                    if (strictRefusal) refuse("unbalanced sourceSets.main.resources block")
                    return toks.size
                }
                parseResourcesBlockTokens(toks.subList(nx + 1, close), outDirs, strictRefusal)
                return close + 1
            }
            "." -> {
                val opIdx = nextNonNl(toks, nx + 1)
                if (opIdx >= toks.size) {
                    if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    return opIdx
                }
                val op = toks[opIdx]
                if (op == "srcDirs") {
                    return parseAdditiveSrcDirs(toks, opIdx + 1, outDirs, strictRefusal)
                } else if (op == "srcDir") {
                    val expr = mutableListOf<String>()
                    var i = opIdx + 1
                    var depth = 0
                    var ok = true
                    while (i < toks.size) {
                        val part = toks[i]
                        if (depth == 0 && (part == ";" || (part == "\n" && expr.isNotEmpty()))) break
                        i++
                        if (part == "\n") continue
                        if (part == "(") depth++
                        else if (part == ")") depth--
                        else if (part in setOf("{", "}")) {
                            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                            ok = false
                        }
                        expr += part
                    }
                    if (depth != 0) {
                        if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    } else if (ok) {
                        parseStaticResourcePathExpr(expr, strictRefusal)?.let { outDirs += it }
                    }
                    return i
                } else if (op in setOf("exclude", "include")) {
                    var i = opIdx + 1
                    var depth = 0
                    while (i < toks.size) {
                        val part = toks[i]
                        if (depth == 0 && part in setOf("\n", ";")) break
                        i++
                        if (part == "(") depth++
                        else if (part == ")") depth--
                        else if (part in setOf("{", "}")) {
                            if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                        }
                    }
                    return i
                } else {
                    if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                    return opIdx + 1
                }
            }
            else -> {
                if (strictRefusal) refuse("unprovable custom main.resources source directory configuration")
                return nx + 1
            }
        }
    }

    private fun parseMainBlockTokens(
        toks: List<String>,
        outDirs: MutableList<String>,
        strictRefusal: Boolean
    ) {
        var i = 0
        while (i < toks.size) {
            val t = toks[i++]
            if (t in setOf("\n", ";")) continue
            if (t == "resources") {
                i = parseResourcesContinuation(toks, i, outDirs, strictRefusal)
                continue
            }
            // Skip unrelated statements/blocks (e.g. java { ... }) while checking no hidden resources ref
            var depth = 0
            while (i < toks.size) {
                val part = toks[i++]
                if (part == "{") depth++
                else if (part == "}") {
                    depth--
                    if (depth == 0) break
                } else if (depth == 0 && part in setOf("\n", ";")) {
                    break
                } else if (part == "resources" && strictRefusal) {
                    refuse("unprovable custom main.resources source directory configuration")
                }
            }
        }
    }

    /**
     * Handle `named(...)`, `getByName(...)`, `findByName(...)`, `maybeCreate(...)`,
     * `configureEach`, `all`, `matching` on `sourceSets` (both dotted `sourceSets.named(...)`
     * AND block-scoped `sourceSets { named('main') { resources.setSrcDirs(['wrong']) } }`).
     */
    private fun handleSourceSetLookup(
        toks: List<String>,
        opIdx: Int,
        dirs: MutableList<String>,
        strictRefusal: Boolean
    ): Int {
        val op = toks[opIdx]
        if (op in setOf("named", "getByName", "findByName", "maybeCreate")) {
            val lp = nextNonNl(toks, opIdx + 1)
            if (lp < toks.size && toks[lp] == "(") {
                val rp = matchingClose(toks, lp, "(", ")")
                if (rp < 0) {
                    if (strictRefusal) refuse("unbalanced sourceSets.$op call")
                    return toks.size
                }
                val argSlice = toks.subList(lp + 1, rp).filter { it != "\n" }
                val (keySlice, hasExtraArgs) = firstCallArg(argSlice)
                val staticKey = if (keySlice.size == 1 && isStaticStringLiteral(keySlice[0])) {
                    unquote(keySlice[0])
                } else null
                val after = nextNonNl(toks, rp + 1)
                if (staticKey != null && staticKey != "main") {
                    // Unrelated sourceSet (e.g., 'test', 'api') — skip cleanly
                    return if (after < toks.size && toks[after] == "{") {
                        val close = matchingClose(toks, after, "{", "}")
                        if (close >= 0) close + 1 else toks.size
                    } else after
                }
                if (staticKey == "main") {
                    if (hasExtraArgs) {
                        val extraTokens = argSlice.subList(keySlice.size + 1, argSlice.size)
                        if (extraTokens.size >= 2 &&
                            extraTokens.first() == "{" &&
                            extraTokens.last() == "}" &&
                            matchingClose(extraTokens, 0, "{", "}") == extraTokens.lastIndex
                        ) {
                            parseMainBlockTokens(extraTokens.subList(1, extraTokens.lastIndex), dirs, strictRefusal)
                            return rp + 1
                        }
                        if (strictRefusal) {
                            refuse("unprovable custom main.resources source directory configuration")
                        }
                        return rp + 1
                    }
                    if (after < toks.size && toks[after] == "{") {
                        val close = matchingClose(toks, after, "{", "}")
                        if (close < 0) {
                            if (strictRefusal) refuse("unbalanced sourceSets.$op('main') block")
                            return toks.size
                        }
                        parseMainBlockTokens(toks.subList(after + 1, close), dirs, strictRefusal)
                        return close + 1
                    }
                    if (after < toks.size && toks[after] == ".") {
                        val member = nextNonNl(toks, after + 1)
                        if (member < toks.size && toks[member] == "resources") {
                            return parseResourcesContinuation(toks, member + 1, dirs, strictRefusal)
                        }
                        if (member < toks.size && toks[member] == "configure") {
                            val cb = nextNonNl(toks, member + 1)
                            if (cb < toks.size && toks[cb] == "{") {
                                val close = matchingClose(toks, cb, "{", "}")
                                if (close < 0) {
                                    if (strictRefusal) refuse("unbalanced sourceSets.$op('main').configure block")
                                    return toks.size
                                }
                                parseMainBlockTokens(toks.subList(cb + 1, close), dirs, strictRefusal)
                                return close + 1
                            }
                        }
                    }
                }
                val scope = sliceBlockOrLine(toks, rp + 1)
                if (strictRefusal && (argSlice.any { it == "resources" } || scope.any { it == "resources" })) {
                    refuse("unprovable custom main.resources source directory configuration")
                }
                return rp + 1 + scope.size
            }
        }
        val scope = sliceBlockOrLine(toks, opIdx + 1)
        if (strictRefusal && scope.any { it == "resources" }) {
            refuse("unprovable custom main.resources source directory configuration")
        }
        return opIdx + 1 + scope.size
    }

    /**
     * Token-based `sourceSets.main.resources` extractor (ignores comments & string literals).
     * When [strictRefusal] is true (explicit authored `runs.data` args present), any dynamic or
     * unprovable `sourceSets.main.resources` construct refuses pre-write.
     * When [strictRefusal] is false (ordinary project without custom `runs.data` args), statically
     * provable dirs are harvested without widening refusal scope.
     */
    private fun extractMainResourceDirs(outsideTokens: List<String>, strictRefusal: Boolean): List<String> {
        val dirs = mutableListOf<String>()
        var i = 0
        while (i < outsideTokens.size) {
            if (outsideTokens[i] != "sourceSets") {
                i++
                continue
            }
            val p1 = nextNonNl(outsideTokens, i + 1)
            if (p1 >= outsideTokens.size) break
            when (outsideTokens[p1]) {
                "{" -> {
                    val close = matchingClose(outsideTokens, p1, "{", "}")
                    if (close < 0) {
                        if (strictRefusal) refuse("unbalanced sourceSets block")
                        break
                    }
                    val body = outsideTokens.subList(p1 + 1, close)
                    val suspiciousNestedTokens = setOf(
                        "resources", "main", "named", "getByName", "findByName",
                        "maybeCreate", "configureEach", "all", "matching",
                        "srcDir", "srcDirs", "setSrcDirs"
                    )
                    var j = 0
                    while (j < body.size) {
                        val bt = body[j]
                        if (bt == "main") {
                            val mNext = nextNonNl(body, j + 1)
                            if (mNext < body.size) {
                                if (body[mNext] == "{") {
                                    val mClose = matchingClose(body, mNext, "{", "}")
                                    if (mClose < 0) {
                                        if (strictRefusal) refuse("unbalanced sourceSets.main block")
                                        break
                                    }
                                    parseMainBlockTokens(body.subList(mNext + 1, mClose), dirs, strictRefusal)
                                    j = mClose + 1
                                    continue
                                } else if (body[mNext] == ".") {
                                    val m2 = nextNonNl(body, mNext + 1)
                                    if (m2 < body.size && body[m2] == "resources") {
                                        j = parseResourcesContinuation(body, m2 + 1, dirs, strictRefusal)
                                        continue
                                    }
                                }
                            }
                        } else if (bt in setOf("named", "getByName", "findByName", "maybeCreate", "configureEach", "all", "matching")) {
                            j = handleSourceSetLookup(body, j, dirs, strictRefusal)
                            continue
                        } else if (bt == "{") {
                            val nestedClose = matchingClose(body, j, "{", "}")
                            if (nestedClose < 0) {
                                if (strictRefusal) refuse("unbalanced nested block inside sourceSets")
                                break
                            }
                            val prevIdx = prevNonNl(body, j - 1)
                            val prevTok = body.getOrNull(prevIdx)
                            val isStaticNamedOtherSourceSet = prevTok != null &&
                                identifier.matches(prevTok) &&
                                prevTok !in setOf("main", "if", "else", "for", "while", "when", "with", "configure", "tap", "apply", "try", "catch", "finally")
                            if (strictRefusal && !isStaticNamedOtherSourceSet) {
                                val nestedBody = body.subList(j + 1, nestedClose)
                                if (nestedBody.any { it in suspiciousNestedTokens }) {
                                    refuse("conditional or nested sourceSets configuration")
                                }
                            }
                            j = nestedClose + 1
                            continue
                        }
                        j++
                    }
                    i = close + 1
                }
                "." -> {
                    val p2 = nextNonNl(outsideTokens, p1 + 1)
                    if (p2 >= outsideTokens.size) break
                    when (outsideTokens[p2]) {
                        "main" -> {
                            val p3 = nextNonNl(outsideTokens, p2 + 1)
                            if (p3 < outsideTokens.size) {
                                if (outsideTokens[p3] == "{") {
                                    val close = matchingClose(outsideTokens, p3, "{", "}")
                                    if (close < 0) {
                                        if (strictRefusal) refuse("unbalanced sourceSets.main block")
                                        break
                                    }
                                    parseMainBlockTokens(outsideTokens.subList(p3 + 1, close), dirs, strictRefusal)
                                    i = close + 1
                                    continue
                                } else if (outsideTokens[p3] == ".") {
                                    val p4 = nextNonNl(outsideTokens, p3 + 1)
                                    if (p4 < outsideTokens.size && outsideTokens[p4] == "resources") {
                                        i = parseResourcesContinuation(outsideTokens, p4 + 1, dirs, strictRefusal)
                                        continue
                                    }
                                }
                            }
                            i = p2 + 1
                        }
                        "named", "getByName", "findByName", "maybeCreate", "configureEach", "all", "matching" -> {
                            i = handleSourceSetLookup(outsideTokens, p2, dirs, strictRefusal)
                        }
                        else -> i = p2 + 1
                    }
                }
                "[" -> {
                    val rb = matchingClose(outsideTokens, p1, "[", "]")
                    if (rb < 0) {
                        if (strictRefusal) refuse("unbalanced sourceSets[...] subscript")
                        break
                    }
                    val keySlice = outsideTokens.subList(p1 + 1, rb).filter { it != "\n" }
                    val staticKey = if (keySlice.size == 1 && isStaticStringLiteral(keySlice[0])) {
                        unquote(keySlice[0])
                    } else null
                    val after = nextNonNl(outsideTokens, rb + 1)
                    if (staticKey != null && staticKey != "main") {
                        i = rb + 1
                    } else if (staticKey == "main" && after < outsideTokens.size && outsideTokens[after] == ".") {
                        val member = nextNonNl(outsideTokens, after + 1)
                        if (member < outsideTokens.size && outsideTokens[member] == "resources") {
                            i = parseResourcesContinuation(outsideTokens, member + 1, dirs, strictRefusal)
                        } else {
                            i = rb + 1
                        }
                    } else {
                        val scope = sliceBlockOrLine(outsideTokens, p1)
                        if (strictRefusal && scope.any { it == "resources" }) {
                            refuse("unprovable custom main.resources source directory configuration")
                        }
                        i = p1 + 1
                    }
                }
                else -> i++
            }
        }
        return dirs.filter { it != "src/main/resources" }
    }

    /**
     * Non-refusing harvest of statically declared `sourceSets.main.resources` directories for
     * already-migrated scripts (`neoForge { }`) so repeated runs preserve custom resource roots
     * for GameTest structure discovery and NEVER re-add the default `src/generated/resources` root.
     */
    fun extractKnownStaticResourceRoots(fullActiveScript: String): List<String> {
        val tokens = tokenize(fullActiveScript)
        val dirs = extractMainResourceDirs(tokens, strictRefusal = false)
        return if (dirs.isNotEmpty()) {
            (listOf("src/main/resources") + dirs).distinct()
        } else {
            listOf("src/main/resources", DEFAULT_OUTPUT_ROOT)
        }
    }

    private fun extractDataRunArgs(data: List<String>): List<String> {
        val args = mutableListOf<String>()
        var i = 0
        while (i < data.size) {
            val t = data[i++]
            if (t in setOf("\n", ";")) continue
            if (t !in setOf("args", "arg")) {
                if (t == "mods" && data.getOrNull(nextNonNl(data, i)) == "{") {
                    i = nextNonNl(data, i)
                    var depth = 0
                    while (i < data.size) {
                        val tok = data[i++]
                        if (tok == "{") depth++
                        else if (tok == "}") {
                            depth--
                            if (depth == 0) break
                        } else if (tok in argKeywords) {
                            refuse("indirect or nested arguments")
                        }
                    }
                    if (depth != 0) refuse("unbalanced mods block")
                    continue
                }
                if (t in forbiddenRunOps) {
                    refuse("indirect or nested arguments")
                }
                while (i < data.size && data[i] !in setOf("\n", ";")) {
                    val tok = data[i++]
                    if (tok in setOf("{", "}", "args", "arg", "setArgs", "programArguments", "programArgument", "arguments")) {
                        refuse("conditional or indirect arguments")
                    }
                }
                continue
            }
            val wrapped = data.getOrNull(i) == "("
            if (wrapped) i++
            var depth = 0
            val value = StringBuilder()
            while (i < data.size) {
                val part = data[i]
                if (depth == 0 && (part == ";" || (part == "\n" && !wrapped && value.isNotEmpty()) ||
                        (wrapped && part == ")"))) break
                i++
                if (part == "\n") continue
                if (part == "," && depth == 0) {
                    if (value.isEmpty()) refuse("empty argument")
                    args += value.toString()
                    value.clear()
                    continue
                }
                if (part == "(") depth++
                if (part == ")") depth--
                value.append(part)
            }
            if (depth != 0 || value.isEmpty()) refuse("incomplete arguments")
            if (wrapped && (data.getOrNull(i++) != ")" || data.getOrNull(i) !in listOf(null, "\n", ";"))) {
                refuse("ambiguous args call")
            }
            args += value.toString()
        }
        return args
    }

    private fun buildPlanFromArgs(args: List<String>, outsideTokens: List<String>): DataRunPlan {
        val groovyProgramArgsLine: String
        val kotlinProgramArgsLine: String
        val outputRoot: String
        val explicit: Boolean
        if (args.isEmpty()) {
            groovyProgramArgsLine = DEFAULT_PROGRAM_ARGS
            kotlinProgramArgsLine = DEFAULT_KOTLIN_PROGRAM_ARGS
            outputRoot = DEFAULT_OUTPUT_ROOT
            explicit = false
        } else {
            val groovyRendered = mutableListOf<String>()
            val kotlinRendered = mutableListOf<String>()
            val seenModes = mutableSetOf<String>()
            var modCount = 0
            var outputCount = 0
            var parsedOutputRoot: String? = null
            var index = 0
            fun next() = args.getOrNull(index++) ?: refuse("missing argument")
            while (index < args.size) {
                val flag = next()
                if (!isStaticStringLiteral(flag)) refuse("dynamic option")
                val opt = unquote(flag)
                when (opt) {
                    in modeFlags -> {
                        if (opt in seenModes) refuse("duplicate option $opt")
                        if (opt == "--all" && seenModes.isNotEmpty()) {
                            refuse("conflicting options: --all cannot be combined with ${seenModes.joinToString()}")
                        }
                        if ("--all" in seenModes) {
                            refuse("conflicting options: --all cannot be combined with $opt")
                        }
                        seenModes += opt
                        groovyRendered += "'$opt'"
                        kotlinRendered += "\"$opt\""
                    }
                    "--mod" -> {
                        modCount++
                        if (modCount > 1) refuse("multiple --mod options")
                        val value = next()
                        val (groovyFmt, kotlinFmt) = when {
                            value in setOf("mod_id", "project.mod_id") ->
                                "project.mod_id" to "project.property(\"mod_id\").toString()"
                            value in setOf("modId", "project.modId") ->
                                "project.modId" to "modId"
                            idLiteral.matches(value) -> {
                                val id = idLiteral.matchEntire(value)!!.groupValues[2]
                                "'$id'" to "\"$id\""
                            }
                            else -> refuse("dynamic mod ID")
                        }
                        groovyRendered += "'--mod'"
                        groovyRendered += groovyFmt
                        kotlinRendered += "\"--mod\""
                        kotlinRendered += kotlinFmt
                    }
                    "--output" -> {
                        outputCount++
                        if (outputCount > 1) refuse("duplicate --output option")
                        val raw = pathCall.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic resource root")
                        parsedOutputRoot = normalizeRelPath(raw)
                        groovyRendered += "'--output'"
                        groovyRendered += "file('$raw').getAbsolutePath()"
                        kotlinRendered += "\"--output\""
                        kotlinRendered += "file(\"$raw\").getAbsolutePath()"
                    }
                    "--existing" -> {
                        val raw = pathCall.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic resource root")
                        normalizeRelPath(raw)
                        groovyRendered += "'--existing'"
                        groovyRendered += "file('$raw').getAbsolutePath()"
                        kotlinRendered += "\"--existing\""
                        kotlinRendered += "file(\"$raw\").getAbsolutePath()"
                    }
                    "--existing-mod" -> {
                        val mod = idLiteral.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic existing mod ID")
                        groovyRendered += "'--existing-mod'"
                        groovyRendered += "'$mod'"
                        kotlinRendered += "\"--existing-mod\""
                        kotlinRendered += "\"$mod\""
                    }
                    else -> refuse("unknown option $flag")
                }
            }
            if (modCount == 0) refuse("missing --mod option")
            if (outputCount == 0 || parsedOutputRoot == null) refuse("missing --output option")
            if (seenModes.isEmpty()) refuse("missing datagen mode option")
            groovyProgramArgsLine = groovyRendered.joinToString(", ")
            kotlinProgramArgsLine = kotlinRendered.joinToString(", ")
            outputRoot = parsedOutputRoot
            explicit = true
        }

        // Strict sourceSets.main.resources refusal applies ONLY when custom data args are authored;
        // ordinary projects without custom data args do NOT have their refusal scope widened.
        val declaredResourceDirs = extractMainResourceDirs(outsideTokens, strictRefusal = explicit)

        val generatedResourceDir: String? = if (!explicit) {
            if (outputRoot in declaredResourceDirs) null else outputRoot
        } else if (declaredResourceDirs.isEmpty()) {
            outputRoot
        } else if (declaredResourceDirs.toSet() == setOf(outputRoot)) {
            null
        } else {
            refuse("mismatched sourceSets.main.resources directory ${declaredResourceDirs.distinct()} vs datagen --output '$outputRoot'")
        }
        val resourceRoots = (listOf("src/main/resources", outputRoot) + declaredResourceDirs).distinct()

        return DataRunPlan(
            programArgumentsLine = groovyProgramArgsLine,
            kotlinProgramArgumentsLine = kotlinProgramArgsLine,
            generatedResourceDir = generatedResourceDir,
            outputRoot = outputRoot,
            explicitAuthoredArgs = explicit,
            resourceRoots = resourceRoots,
        )
    }

    /**
     * Preflight external `runs.data` / `minecraft.runs[...]` / `minecraft.getRuns()` / aliased
     * data-run configurations even when a build script has NO primary `minecraft { ... }` or
     * `legacyForge { ... }` block (e.g. convention-plugin builds). Any already-migrated top-level
     * `neoForge { ... }` block is masked out so repeated runs on migrated scripts stay idempotent.
     */
    fun analyzeExternalOnly(fullActiveScript: String, codeOnlyScript: String) {
        val neoForgeBlockRegex = Regex("""(?:^|\n)[ \t]*neoForge\s*\{""")
        val neoMatch = neoForgeBlockRegex.find(codeOnlyScript)
        val scanText = if (neoMatch != null) {
            val braceStart = neoMatch.range.last
            val blockEnd = findMatchingBraceOffset(codeOnlyScript, braceStart)
            if (blockEnd > braceStart) {
                fullActiveScript.substring(0, neoMatch.range.first) + "\n" + fullActiveScript.substring(blockEnd + 1)
            } else {
                fullActiveScript
            }
        } else {
            fullActiveScript
        }
        val tokens = tokenize(scanText)
        val runAliases = collectRunAliases(tokens)
        checkExternalRunTokens(tokens, allowSecondRootCheck = false, runAliases = runAliases)
    }

    fun analyze(fullActiveScript: String, blockStartOffset: Int, blockEndOffset: Int): DataRunPlan {
        val fullTokens = tokenize(fullActiveScript)
        val runAliases = collectRunAliases(fullTokens)

        val outsideText = fullActiveScript.substring(0, blockStartOffset) + "\n" + fullActiveScript.substring(blockEndOffset + 1)
        val outsideTokens = tokenize(outsideText)
        checkExternalRunTokens(outsideTokens, allowSecondRootCheck = true, runAliases = runAliases)

        val block = fullActiveScript.substring(blockStartOffset, blockEndOffset + 1)
        val blockTokens = tokenize(block.substringAfter('{').substringBeforeLast('}'))
        val runsMatch = findNamedChildBlock(blockTokens, "runs")
        // Also scan tokens inside minecraft/legacyForge OUTSIDE the primary `runs { ... }` block
        // (e.g., `minecraft { runs { data { ... } } runs.data.args '--existing-mod', 'addon' }`).
        val blockOutsideRuns = if (runsMatch != null) {
            blockTokens.subList(0, runsMatch.second) + listOf("\n") + blockTokens.subList(runsMatch.third + 1, blockTokens.size)
        } else {
            blockTokens
        }
        checkExternalRunTokens(blockOutsideRuns, allowSecondRootCheck = false, runAliases = runAliases)

        val runs = runsMatch?.first
        if (runs != null) {
            // Check indirect/dynamic data references inside `runs { ... }` (excluding direct `data { ... }`)
            val dataMatch = findNamedChildBlock(runs, "data")
            val runsOutsideData = if (dataMatch != null) {
                runs.subList(0, dataMatch.second) + listOf("\n") + runs.subList(dataMatch.third + 1, runs.size)
            } else {
                runs
            }
            checkRunsInnerLookups(runsOutsideData, runAliases)
            for (shared in listOf("configureEach", "all", "matching")) {
                if (child(runs, shared)?.any { it in argKeywords } == true) {
                    refuse("shared run arguments")
                }
            }
        }

        val data = runs?.let { child(it, "data") }
        val args = if (data != null) extractDataRunArgs(data) else emptyList()
        return buildPlanFromArgs(args, outsideTokens)
    }

    /**
     * Strip comments and triple-quoted strings while preserving character offsets for Kotlin DSL
     * `build.gradle.kts` scripts so `analyzeKotlinScript` can be invoked directly by both
     * `BuildSystemPass.preflightDataRunInputs` and `ForgeGradleKotlinModule.migrate`.
     */
    private fun stripCommentsAndRawStringsKotlin(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    out.append("  ")
                    i += 2
                    while (i < n && text[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    out.append("  ")
                    i += 2
                    while (i < n) {
                        if (text[i] == '*' && i + 1 < n && text[i + 1] == '/') {
                            out.append("  ")
                            i += 2
                            break
                        }
                        out.append(if (text[i] == '\n') '\n' else ' ')
                        i++
                    }
                }
                c == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"' -> {
                    out.append("   ")
                    i += 3
                    while (i < n) {
                        if (text[i] == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"') {
                            out.append("   ")
                            i += 3
                            break
                        }
                        out.append(if (text[i] == '\n') '\n' else ' ')
                        i++
                    }
                }
                c == '"' -> {
                    out.append(c)
                    i++
                    while (i < n) {
                        val ch = text[i]
                        out.append(ch)
                        i++
                        if (ch == '\\' && i < n) {
                            out.append(text[i])
                            i++
                            continue
                        }
                        if (ch == '"' || ch == '\n') break
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun maskCommentsAndStringsKotlin(text: String): String {
        val active = stripCommentsAndRawStringsKotlin(text)
        val out = StringBuilder(active.length)
        var i = 0
        val n = active.length
        while (i < n) {
            val c = active[i]
            if (c == '"') {
                out.append(' ')
                i++
                while (i < n) {
                    val ch = active[i]
                    if (ch == '\\' && i + 1 < n) {
                        out.append(' ')
                        out.append(if (active[i + 1] == '\n') '\n' else ' ')
                        i += 2
                        continue
                    }
                    if (ch == '\n') {
                        out.append('\n')
                        i++
                        break
                    }
                    out.append(' ')
                    i++
                    if (ch == '"') break
                }
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun findMatchingBraceOffset(text: String, openBrace: Int): Int {
        var depth = 0
        var i = openBrace
        while (i < text.length) {
            val ch = text[i]
            if (ch == '{') depth++
            else if (ch == '}') {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }

    /**
     * Enforce the exact same pre-write data-run contract on ForgeGradle Kotlin-DSL multi-module
     * scripts (`configure<UserDevExtension> { runs { create("data") { ... } } }`).
     * Returns `null` when no `data` run is configured (preserving existing client/server modules
     * without widening refusal scope), a proven [DataRunPlan] when a statically provable `data` run
     * is present, or throws via [refuse] on any missing `--output`, dynamic key/arg, or indirect config.
     */
    fun analyzeKotlinScript(rawScript: String): DataRunPlan? {
        val active = stripCommentsAndRawStringsKotlin(rawScript)
        val codeOnly = maskCommentsAndStringsKotlin(rawScript)
        val matches = USER_DEV_BLOCK_HEADER_REGEX.findAll(codeOnly).toList()
        if (matches.isEmpty()) {
            analyzeExternalOnly(active, codeOnly)
            return null
        }
        if (matches.size > 1) refuse("multiple configure<UserDevExtension> blocks")

        val match = matches.single()
        val braceStart = match.range.last
        val blockEnd = findMatchingBraceOffset(codeOnly, braceStart)
        if (blockEnd <= braceStart) refuse("unbalanced configure<UserDevExtension> block")

        val fullTokens = tokenize(active)
        val runAliases = collectRunAliases(fullTokens)
        val outsideText = active.substring(0, match.range.first) + "\n" + active.substring(blockEnd + 1)
        val outsideTokens = tokenize(outsideText)
        checkExternalRunTokens(outsideTokens, allowSecondRootCheck = false, runAliases = runAliases)

        val block = active.substring(match.range.first, blockEnd + 1)
        val blockTokens = tokenize(block.substringAfter('{').substringBeforeLast('}'))
        val runsMatch = findNamedChildBlock(blockTokens, "runs")
        val blockOutsideRuns = if (runsMatch != null) {
            blockTokens.subList(0, runsMatch.second) + listOf("\n") + blockTokens.subList(runsMatch.third + 1, blockTokens.size)
        } else {
            blockTokens
        }
        checkExternalRunTokens(blockOutsideRuns, allowSecondRootCheck = false, runAliases = runAliases)

        val runs = runsMatch?.first ?: return null
        for (shared in listOf("configureEach", "all", "matching")) {
            if (child(runs, shared)?.any { it in argKeywords } == true) {
                refuse("shared run arguments")
            }
        }

        // Scan depth-0 run declarations in Kotlin `runs { ... }`
        var dataBody: List<String>? = null
        val nonDataTokens = mutableListOf<String>()
        var idx = 0
        var braceDepth = 0
        while (idx < runs.size) {
            val tok = runs[idx]
            if (braceDepth == 0 && tok in namedRunLookups) {
                val lp = nextNonNl(runs, idx + 1)
                if (lp < runs.size && runs[lp] == "(") {
                    val rp = matchingClose(runs, lp, "(", ")")
                    if (rp < 0) refuse("unbalanced runs $tok call")
                    val argSlice = runs.subList(lp + 1, rp).filter { it != "\n" }
                    val (keySlice, hasExtraArgs) = firstCallArg(argSlice)
                    val staticKey = if (keySlice.size == 1 && isStaticStringLiteral(keySlice[0])) {
                        unquote(keySlice[0])
                    } else null
                    if (staticKey == null) {
                        refuse("dynamic runs.$tok configuration")
                    }
                    if (staticKey == "data") {
                        if (hasExtraArgs) {
                            refuse("indirect data configuration")
                        }
                        val lb = nextNonNl(runs, rp + 1)
                        if (lb >= runs.size || runs[lb] != "{") {
                            refuse("indirect data configuration")
                        }
                        val rb = matchingClose(runs, lb, "{", "}")
                        if (rb < 0) refuse("unbalanced data run block")
                        if (dataBody != null) refuse("multiple data blocks")
                        dataBody = runs.subList(lb + 1, rb)
                        idx = rb + 1
                        continue
                    }
                    // Static non-data run (e.g., create("client") { ... }): keep tokens for nested checks
                    nonDataTokens.addAll(runs.subList(idx, rp + 1))
                    idx = rp + 1
                    continue
                }
            }
            if (braceDepth == 0 && tok == "data") {
                val nx = nextNonNl(runs, idx + 1)
                if (nx < runs.size && runs[nx] == "{") {
                    val rb = matchingClose(runs, nx, "{", "}")
                    if (rb < 0) refuse("unbalanced data run block")
                    if (dataBody != null) refuse("multiple data blocks")
                    dataBody = runs.subList(nx + 1, rb)
                    idx = rb + 1
                    continue
                }
            }
            if (tok == "{") braceDepth++
            else if (tok == "}" && braceDepth > 0) braceDepth--
            nonDataTokens += tok
            idx++
        }

        checkRunsInnerLookups(nonDataTokens, runAliases)

        val foundData = dataBody ?: return null
        val args = extractDataRunArgs(foundData)
        return buildPlanFromArgs(args, outsideTokens)
    }
}
