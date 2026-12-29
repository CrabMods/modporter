package com.modporter.core.transforms.build

internal data class DataRunPlan(
    val programArgumentsLine: String,
    val generatedResourceDir: String?,
    val outputRoot: String,
    val explicitAuthoredArgs: Boolean,
    val resourceRoots: List<String> = listOf("src/main/resources", outputRoot).distinct(),
)

/**
 * Prove and preserve Forge 1.20.1 `runs.data` arguments and `sourceSets.main.resources` alignment
 * across the full active Gradle script. The caller strips comments and multiline strings without
 * shifting offsets; all scans here are token-based so single-line string literals cannot trigger
 * false positives.
 */
internal object DataRunInputs {
    private val literal = Regex("""'(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"""")
    // Tokenize string literals atomically, dotted identifiers split on '.' so chains like
    // minecraft.runs['data'].args or runs.data.args parse uniformly without matching inside strings.
    private val token = Regex("""${literal.pattern}|[A-Za-z_][\w]*|\n|\S""")
    private val pathCall = Regex("""(?:project\.)?file\((['"])([a-zA-Z0-9_./ -]+)\1\)(?:\.absolutePath|\.getAbsolutePath\(\))?""")
    private val idLiteral = Regex("""(['"])([a-z][a-z0-9_]{1,63})\1""")
    private val gstringInterpolation = Regex("""(?<!\\)\$""")
    private val modeFlags = setOf("--all", "--client", "--server", "--validate", "--reports", "--dev")
    private val argKeywords = setOf("args", "arg", "setArgs", "programArguments", "programArgument", "arguments")
    private val forbiddenRunOps = setOf("{", "}", "setArgs", "programArguments", "programArgument", "arguments")
    private val namedRunLookups = setOf("named", "getByName", "findByName", "getAt")

    private const val DEFAULT_OUTPUT_ROOT = "src/generated/resources"
    private const val DEFAULT_PROGRAM_ARGS =
        "'--mod', project.mod_id, '--all', '--output', file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()"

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

    private fun nextNonNl(tokens: List<String>, from: Int): Int {
        var i = from
        while (i < tokens.size && tokens[i] == "\n") i++
        return i
    }

    private fun sliceBlockOrLine(tokens: List<String>, startIdx: Int): List<String> {
        var i = startIdx
        while (i < tokens.size && tokens[i] !in setOf("\n", ";", "{")) i++
        if (i < tokens.size && tokens[i] == "{") {
            val end = matchingClose(tokens, i, "{", "}")
            if (end < 0) refuse("unbalanced block")
            return tokens.subList(startIdx, end + 1)
        }
        return tokens.subList(startIdx, i)
    }

    /**
     * Validate a `runs.named(...)` / `runs[...]` key expression.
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
     * Scan token sequence (outside the primary `runs { ... }` block, both inside `minecraft { ... }`
     * and elsewhere in `build.gradle`) for ANY external/indirect `runs.data`, dynamic `runs[...]` /
     * `runs.named(...)`, or shared-runs configuration. Because string literals are single tokens,
     * comments and string examples cannot false-trigger.
     */
    private fun checkExternalRunTokens(tokens: List<String>, allowSecondRootCheck: Boolean) {
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (allowSecondRootCheck && t in setOf("minecraft", "legacyForge")) {
                val nx = nextNonNl(tokens, i + 1)
                if (nx < tokens.size && tokens[nx] == "{") {
                    refuse("multiple minecraft/legacyForge blocks")
                }
            }
            if (t == "runs") {
                val p1 = nextNonNl(tokens, i + 1)
                if (p1 < tokens.size) {
                    when (tokens[p1]) {
                        "." -> {
                            val p2 = nextNonNl(tokens, p1 + 1)
                            if (p2 < tokens.size) {
                                when (tokens[p2]) {
                                    "data" -> refuse("external runs.data configuration")
                                    in namedRunLookups -> {
                                        val lp = nextNonNl(tokens, p2 + 1)
                                        if (lp < tokens.size && tokens[lp] == "(") {
                                            val rp = matchingClose(tokens, lp, "(", ")")
                                            if (rp < 0) refuse("unbalanced runs.${tokens[p2]} call")
                                            val argSlice = tokens.subList(lp + 1, rp).filter { it != "\n" }
                                            checkRunKeySlice(argSlice, "external runs.${tokens[p2]}")
                                        }
                                    }
                                    "configureEach", "all", "matching" -> {
                                        val scope = sliceBlockOrLine(tokens, p2 + 1)
                                        if (scope.any { it in argKeywords || (isStringLiteral(it) && unquote(it) == "data") }) {
                                            refuse("external shared run arguments")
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
                            // Standalone `minecraft.runs { ... }` or `runs { ... }` outside primary runs block
                            val rb = matchingClose(tokens, p1, "{", "}")
                            if (rb < 0) refuse("unbalanced external runs block")
                            val body = tokens.subList(p1 + 1, rb)
                            if (child(body, "data") != null ||
                                body.any { isStringLiteral(it) && unquote(it) == "data" } ||
                                child(body, "configureEach")?.any { it in argKeywords } == true ||
                                child(body, "all")?.any { it in argKeywords } == true ||
                                child(body, "matching")?.any { it in argKeywords } == true
                            ) {
                                refuse("external runs.data configuration")
                            }
                            checkRunsInnerLookups(body)
                            checkExternalRunTokens(body, allowSecondRootCheck = false)
                        }
                    }
                }
            }
            i++
        }
    }

    /** Check `named(...)` / `getByName(...)` / `findByName(...)` / `getAt(...)` calls inside a `runs { ... }` body. */
    private fun checkRunsInnerLookups(runsOutsideData: List<String>) {
        var idx = 0
        while (idx < runsOutsideData.size) {
            val tok = runsOutsideData[idx]
            if (isStringLiteral(tok) && unquote(tok) == "data") {
                refuse("indirect data configuration")
            }
            if (tok == "data") {
                val nx = nextNonNl(runsOutsideData, idx + 1)
                if (nx < runsOutsideData.size && runsOutsideData[nx] == ".") {
                    refuse("indirect data configuration")
                }
            }
            if (tok in namedRunLookups) {
                val lp = nextNonNl(runsOutsideData, idx + 1)
                if (lp < runsOutsideData.size && runsOutsideData[lp] == "(") {
                    val rp = matchingClose(runsOutsideData, lp, "(", ")")
                    if (rp < 0) refuse("unbalanced runs $tok call")
                    val argSlice = runsOutsideData.subList(lp + 1, rp).filter { it != "\n" }
                    checkRunKeySlice(argSlice, "runs.$tok")
                    idx = rp + 1
                    continue
                }
            }
            idx++
        }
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
                    var j = 0
                    while (j < body.size) {
                        if (body[j] == "main") {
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
                        "named", "getByName", "findByName", "configureEach", "all", "matching" -> {
                            if (strictRefusal) {
                                val scope = sliceBlockOrLine(outsideTokens, p2 + 1)
                                if (scope.any { it == "resources" }) {
                                    refuse("unprovable custom main.resources source directory configuration")
                                }
                            }
                            i = p2 + 1
                        }
                        else -> i = p2 + 1
                    }
                }
                "[" -> {
                    if (strictRefusal) {
                        val scope = sliceBlockOrLine(outsideTokens, p1)
                        if (scope.any { it == "resources" }) {
                            refuse("unprovable custom main.resources source directory configuration")
                        }
                    }
                    i = p1 + 1
                }
                else -> i++
            }
        }
        return dirs.filter { it != "src/main/resources" }
    }

    /**
     * Non-refusing harvest of statically declared `sourceSets.main.resources` directories for
     * already-migrated scripts (`neoForge { }`) so repeated runs preserve custom resource roots
     * for GameTest structure discovery and stay idempotent.
     */
    fun extractKnownStaticResourceRoots(fullActiveScript: String): List<String> {
        val tokens = tokenize(fullActiveScript)
        val dirs = extractMainResourceDirs(tokens, strictRefusal = false)
        return (listOf("src/main/resources", DEFAULT_OUTPUT_ROOT) + dirs).distinct()
    }

    fun analyze(fullActiveScript: String, blockStartOffset: Int, blockEndOffset: Int): DataRunPlan {
        val outsideText = fullActiveScript.substring(0, blockStartOffset) + "\n" + fullActiveScript.substring(blockEndOffset + 1)
        val outsideTokens = tokenize(outsideText)
        checkExternalRunTokens(outsideTokens, allowSecondRootCheck = true)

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
        checkExternalRunTokens(blockOutsideRuns, allowSecondRootCheck = false)

        val runs = runsMatch?.first
        if (runs != null) {
            // Check indirect/dynamic data references inside `runs { ... }` (excluding direct `data { ... }`)
            val dataMatch = findNamedChildBlock(runs, "data")
            val runsOutsideData = if (dataMatch != null) {
                runs.subList(0, dataMatch.second) + listOf("\n") + runs.subList(dataMatch.third + 1, runs.size)
            } else {
                runs
            }
            checkRunsInnerLookups(runsOutsideData)
            for (shared in listOf("configureEach", "all", "matching")) {
                if (child(runs, shared)?.any { it in argKeywords } == true) {
                    refuse("shared run arguments")
                }
            }
        }

        val data = runs?.let { child(it, "data") }
        val args = mutableListOf<String>()
        if (data != null) {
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
        }

        val programArgsLine: String
        val outputRoot: String
        val explicit: Boolean
        if (args.isEmpty()) {
            programArgsLine = DEFAULT_PROGRAM_ARGS
            outputRoot = DEFAULT_OUTPUT_ROOT
            explicit = false
        } else {
            val rendered = mutableListOf<String>()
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
                        rendered += "'$opt'"
                    }
                    "--mod" -> {
                        modCount++
                        if (modCount > 1) refuse("multiple --mod options")
                        val value = next()
                        val formatted = when {
                            value in setOf("mod_id", "project.mod_id") -> "project.mod_id"
                            value in setOf("modId", "project.modId") -> "project.modId"
                            idLiteral.matches(value) -> "'${idLiteral.matchEntire(value)!!.groupValues[2]}'"
                            else -> refuse("dynamic mod ID")
                        }
                        rendered += "'--mod'"
                        rendered += formatted
                    }
                    "--output" -> {
                        outputCount++
                        if (outputCount > 1) refuse("duplicate --output option")
                        val raw = pathCall.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic resource root")
                        parsedOutputRoot = normalizeRelPath(raw)
                        rendered += "'--output'"
                        rendered += "file('$raw').getAbsolutePath()"
                    }
                    "--existing" -> {
                        val raw = pathCall.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic resource root")
                        normalizeRelPath(raw)
                        rendered += "'--existing'"
                        rendered += "file('$raw').getAbsolutePath()"
                    }
                    "--existing-mod" -> {
                        val mod = idLiteral.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic existing mod ID")
                        rendered += "'--existing-mod'"
                        rendered += "'$mod'"
                    }
                    else -> refuse("unknown option $flag")
                }
            }
            if (modCount == 0) refuse("missing --mod option")
            if (outputCount == 0 || parsedOutputRoot == null) refuse("missing --output option")
            if (seenModes.isEmpty()) refuse("missing datagen mode option")
            programArgsLine = rendered.joinToString(", ")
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
            programArgumentsLine = programArgsLine,
            generatedResourceDir = generatedResourceDir,
            outputRoot = outputRoot,
            explicitAuthoredArgs = explicit,
            resourceRoots = resourceRoots,
        )
    }
}
