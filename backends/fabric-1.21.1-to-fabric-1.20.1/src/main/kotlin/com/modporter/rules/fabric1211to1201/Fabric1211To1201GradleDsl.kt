package com.modporter.rules.fabric1211to1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Shared GradleDslParser-backed build/settings recognition and rewriting for Fabric 1.21.1 -> 1.20.1.
 * Replaces all route-local Gradle scanners (`groovyToken`, `SourceMask`, raw regexes) with [GradleDslParser].
 */
internal object Fabric1211To1201GradleDsl {
    private const val YARN_RULE = "fabric.b1211.literal-yarn"
    private const val DATAGEN_RULE = "fabric.b1211.loom-datagen"
    private val IGNORED_DIRS = setOf(".git", ".gradle", "build", "out", "run", "runs", "run-client", "run-server")
    private val DEP_CONFIGS = setOf(
        "modImplementation", "modApi", "modCompileOnly", "modRuntimeOnly",
        "implementation", "api", "compileOnly", "runtimeOnly",
        "minecraft", "mappings",
    )
    private val PROPERTY_LOOKUP_CALLS = setOf(
        "gradleProperty", "findProperty", "property", "hasProperty", "getProperty",
    )
    private val CONTROL_KEYWORDS = setOf("if", "else", "for", "while", "when", "switch")
    private val IDENT_RX = Regex("""(?<![\w$])[A-Za-z_$][\w$-]*""")
    private val INTERP_PROP_RX = Regex("""^\$(?:\{((?:project\.)?[\w.-]+)}|((?:project\.)?[\w.-]+))$""")
    private val MOD_ID_RX = Regex("""[a-z][a-z0-9_-]{1,63}""")

    fun dialectFor(file: Path): GradleDslDialect = GradleDslDialect.fromFileName(file.fileName.toString())

    private fun codeTokens(stmt: GradleDslStatement): List<GradleDslToken> =
        stmt.tokens.filter { it.kind != GradleDslTokenKind.NEWLINE }

    private fun lineOf(source: String, offset: Int): Int =
        1 + source.take(offset.coerceIn(0, source.length)).count { it == '\n' }

    private fun rawStringInner(tok: GradleDslToken): String? {
        if (tok.kind != GradleDslTokenKind.STRING || tok.hasInterpolation) return null
        val delim = if (tok.text.startsWith("'''") || tok.text.startsWith("\"\"\"")) 3 else 1
        if (tok.text.length < delim * 2) return null
        return tok.text.substring(delim, tok.text.length - delim)
    }

    fun extractSourceSetDirs(
        root: Path,
        buildFile: Path,
        buildText: String,
        javaRels: MutableSet<String>,
        resRels: MutableSet<String>,
    ) {
        val dialect = dialectFor(buildFile)
        val doc = GradleDslParser.parse(buildText, dialect).requireBalanced()
        for (stmt in doc.allStatements) {
            val toks = codeTokens(stmt)
            if (toks.none { it.kind == GradleDslTokenKind.IDENTIFIER && it.text in setOf("srcDir", "srcDirs", "setSrcDirs") }) {
                continue
            }
            val stringToks = toks.filter { it.kind == GradleDslTokenKind.STRING }
            require(stringToks.isNotEmpty() && stringToks.all { rawStringInner(it) != null }) {
                "Computed Gradle source directory"
            }
            for (st in stringToks) {
                val rel = rawStringInner(st)!!
                val dir = Fabric1211To1201ProjectFiles.child(root, rel)
                if (Files.isDirectory(dir)) Fabric1211To1201ProjectFiles.verifyTree(dir)
            }
            val assignIdx = toks.indexOfFirst { it.kind == GradleDslTokenKind.COMPOUND_ASSIGN && it.text == "+=" }
            if (assignIdx > 0) {
                val lhs = toks.subList(0, assignIdx).joinToString("") { it.text }
                val kind = when (lhs) {
                    "sourceSets.main.java.srcDirs" -> "java"
                    "sourceSets.main.resources.srcDirs" -> "resources"
                    else -> null
                }
                if (kind != null) {
                    val rhs = toks.subList(assignIdx + 1, toks.size)
                    val allowedKinds = setOf(
                        GradleDslTokenKind.LBRACKET, GradleDslTokenKind.RBRACKET,
                        GradleDslTokenKind.COMMA, GradleDslTokenKind.STRING,
                    )
                    require(rhs.isNotEmpty() && rhs.all { it.kind in allowedKinds }) {
                        "Computed Gradle source directory"
                    }
                    val target = if (kind == "java") javaRels else resRels
                    for (tok in rhs) {
                        if (tok.kind == GradleDslTokenKind.STRING) {
                            val rel = requireNotNull(rawStringInner(tok)) { "Computed Gradle source directory" }
                            Fabric1211To1201ProjectFiles.child(root, rel)
                            target.add(rel)
                        }
                    }
                }
            }
        }
    }

    fun detectMappingMode(buildFile: Path?, buildText: String?): Fabric1211To1201ProjectLayout.MappingMode {
        if (buildFile == null || buildText == null) return Fabric1211To1201ProjectLayout.MappingMode.YARN
        val dialect = dialectFor(buildFile)
        val doc = GradleDslParser.parse(buildText, dialect)
        var hasYarn = false
        var hasOfficial = false
        for (stmt in doc.allStatements) {
            val toks = codeTokens(stmt)
            val head = toks.firstOrNull()
            if (head?.kind == GradleDslTokenKind.IDENTIFIER && head.text == "mappings") {
                if (toks.any { it.kind == GradleDslTokenKind.STRING && it.text.drop(1).startsWith("net.fabricmc:yarn:") }) {
                    hasYarn = true
                }
                if (toks.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "officialMojangMappings" }) {
                    hasOfficial = true
                }
            } else {
                if (toks.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "yarn_mappings" }) hasYarn = true
                if (toks.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "officialMojangMappings" }) hasOfficial = true
            }
        }
        return when {
            hasYarn && hasOfficial -> Fabric1211To1201ProjectLayout.MappingMode.AMBIGUOUS
            hasOfficial -> Fabric1211To1201ProjectLayout.MappingMode.OFFICIAL
            else -> Fabric1211To1201ProjectLayout.MappingMode.YARN
        }
    }

    private fun unwrapOptionalCallArgs(toks: List<GradleDslToken>): List<GradleDslToken>? {
        if (toks.isEmpty()) return null
        if (toks.first().kind == GradleDslTokenKind.LPAREN) {
            var depth = 0
            for (i in toks.indices) {
                when (toks[i].kind) {
                    GradleDslTokenKind.LPAREN -> depth++
                    GradleDslTokenKind.RPAREN -> {
                        depth--
                        if (depth == 0) {
                            return if (i == toks.lastIndex) toks.subList(1, i) else null
                        }
                    }
                    else -> Unit
                }
            }
            return null
        }
        return toks
    }

    private fun hasPrecedingUnbracedControlGuard(
        stmt: GradleDslStatement,
        codeTokens: List<GradleDslToken>,
    ): Boolean {
        val firstTokIdx = codeTokens.indexOfFirst { it.startOffset >= stmt.startOffset }
        if (firstTokIdx <= 0) return false
        val prev = codeTokens[firstTokIdx - 1]
        if (prev.kind == GradleDslTokenKind.IDENTIFIER && prev.text == "else") return true
        if (prev.kind != GradleDslTokenKind.RPAREN) return false
        var depth = 0
        for (j in firstTokIdx - 1 downTo 0) {
            when (codeTokens[j].kind) {
                GradleDslTokenKind.RPAREN -> depth++
                GradleDslTokenKind.LPAREN -> if (--depth == 0) {
                    val kw = codeTokens.getOrNull(j - 1)
                    return kw?.kind == GradleDslTokenKind.IDENTIFIER && kw.text in setOf("if", "while", "for")
                }
                else -> Unit
            }
        }
        return false
    }

    private fun parseDirectDependencyBinding(
        stmt: GradleDslStatement,
        dialect: GradleDslDialect,
        recognized: Map<String, String>,
    ): Pair<String, String>? {
        val toks = codeTokens(stmt)
        if (toks.size < 2) return null
        val cfg = toks[0]
        if (cfg.kind != GradleDslTokenKind.IDENTIFIER || cfg.text !in DEP_CONFIGS) return null
        if (toks.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text in CONTROL_KEYWORDS }) return null
        val inner = unwrapOptionalCallArgs(toks.subList(1, toks.size)) ?: return null

        if (inner.size == 1 && inner[0].kind == GradleDslTokenKind.STRING) {
            val strTok = inner[0]
            if (!strTok.hasInterpolation || strTok.interpolations.size != 1) return null
            val raw = strTok.text
            if (raw.length < 2 || raw.first() != '"' || raw.last() != '"') return null
            val interp = strTok.interpolations.single()
            val prefix = raw.substring(1, interp.startOffset - strTok.startOffset)
            val interpText = raw.substring(interp.startOffset - strTok.startOffset, interp.endOffset - strTok.startOffset)
            val suffix = raw.substring(interp.endOffset - strTok.startOffset, raw.length - 1)
            if (suffix.isNotEmpty() && suffix != ":v2") return null
            val owner = recognized[prefix] ?: return null
            val keyMatch = INTERP_PROP_RX.matchEntire(interpText) ?: return null
            val key = keyMatch.groupValues[1].ifEmpty { keyMatch.groupValues[2] }.removePrefix("project.")
            return key to owner
        }

        if (cfg.text in setOf("minecraft", "mappings")) return null
        var callToks = inner
        if (callToks.size >= 4 && callToks[0].kind == GradleDslTokenKind.IDENTIFIER && callToks[0].text == "include" &&
            callToks[1].kind == GradleDslTokenKind.LPAREN && callToks.last().kind == GradleDslTokenKind.RPAREN
        ) {
            callToks = callToks.subList(2, callToks.size - 1)
        }
        if (callToks.size >= 8 &&
            callToks[0].kind == GradleDslTokenKind.IDENTIFIER && callToks[0].text == "fabricApi" &&
            callToks[1].kind == GradleDslTokenKind.DOT &&
            callToks[2].kind == GradleDslTokenKind.IDENTIFIER && callToks[2].text == "module" &&
            callToks[3].kind == GradleDslTokenKind.LPAREN &&
            callToks[4].kind == GradleDslTokenKind.STRING && callToks[4].unquotedLiteralOrNull(dialect) != null &&
            callToks[5].kind == GradleDslTokenKind.COMMA &&
            callToks.last().kind == GradleDslTokenKind.RPAREN
        ) {
            val verToks = callToks.subList(6, callToks.size - 1)
            val key = when {
                verToks.size == 1 && verToks[0].kind == GradleDslTokenKind.IDENTIFIER -> verToks[0].text
                verToks.size == 3 && verToks[0].kind == GradleDslTokenKind.IDENTIFIER && verToks[0].text == "project" &&
                    verToks[1].kind == GradleDslTokenKind.DOT && verToks[2].kind == GradleDslTokenKind.IDENTIFIER -> verToks[2].text
                else -> null
            } ?: return null
            return key to "fabric-api"
        }
        return null
    }

    fun bindDependencyProperties(
        root: Path,
        build: Path?,
        coordinates: Map<String, String>,
        reserved: Map<String, String>,
        properties: Map<String, String>,
        readText: (Path) -> String,
    ): Map<String, String> {
        val owners = mutableMapOf<String, MutableSet<String>>()
        val opaque = mutableSetOf<String>()
        val special = mapOf(
            "minecraft_version" to "minecraft",
            "minecraftVersion" to "minecraft",
            "yarn_mappings" to "yarn",
            "yarnMappings" to "yarn",
        )
        val buildKeys = setOf("loom_version", "loomVersion", "java_version", "javaVersion", "target_java_version")
        val recognized = coordinates + mapOf("com.mojang:minecraft:" to "minecraft", "net.fabricmc:yarn:" to "yarn")
        val scripts = Files.walk(root).use { paths ->
            paths.filter { file ->
                val name = file.fileName.toString()
                (name.endsWith(".gradle") || name.endsWith(".gradle.kts")) &&
                    root.relativize(file).first().toString() !in IGNORED_DIRS &&
                    Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            }.sorted().toList()
        }
        for (path in scripts) {
            val file = Fabric1211To1201ProjectFiles.checked(path)
            val dialect = dialectFor(file)
            val text = readText(file)
            val doc = GradleDslParser.parse(text, dialect).requireBalanced()
            val allCode = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
            val recognizedStmtSpans = mutableListOf<IntRange>()

            for (stmt in doc.allStatements) {
                if (file == build && stmt.ownerChain == listOf("dependencies") &&
                    stmt.trailingBlock == null && !hasPrecedingUnbracedControlGuard(stmt, allCode)
                ) {
                    val bound = parseDirectDependencyBinding(stmt, dialect, recognized)
                    if (bound != null) {
                        val (key, owner) = bound
                        require(key in properties) { "Dependency property has no literal project value" }
                        owners.getOrPut(key) { mutableSetOf() }.add(owner)
                        recognizedStmtSpans.add(stmt.startOffset until stmt.endOffset)
                        continue
                    }
                }
            }

            for (idx in allCode.indices) {
                val tok = allCode[idx]
                if (recognizedStmtSpans.any { tok.startOffset in it }) continue
                when (tok.kind) {
                    GradleDslTokenKind.IDENTIFIER -> {
                        if (tok.text in properties) opaque.add(tok.text)
                    }
                    GradleDslTokenKind.STRING -> {
                        if (tok.hasInterpolation) {
                            require(recognized.keys.none { tok.text.contains(it + "$") }) {
                                "Opaque or conditional dependency expression"
                            }
                            for (interp in tok.interpolations) {
                                val raw = text.substring(interp.startOffset, interp.endOffset)
                                for (m in IDENT_RX.findAll(raw)) {
                                    if (m.value in properties) opaque.add(m.value)
                                }
                            }
                        } else {
                            val lit = tok.unquotedLiteralOrNull(dialect)
                            if (lit != null && lit in properties) {
                                val prev1 = allCode.getOrNull(idx - 1)
                                val prev2 = allCode.getOrNull(idx - 2)
                                val isPropLookup = (prev1?.kind == GradleDslTokenKind.LPAREN &&
                                    prev2?.kind == GradleDslTokenKind.IDENTIFIER && prev2.text in PROPERTY_LOOKUP_CALLS) ||
                                    (prev1?.kind == GradleDslTokenKind.IDENTIFIER && prev1.text in PROPERTY_LOOKUP_CALLS)
                                if (isPropLookup) opaque.add(lit)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        val declarations = Fabric1211To1201ProjectFiles.child(root, "gradle.properties")
        if (Files.isRegularFile(declarations)) {
            val keys = readText(declarations).lineSequence().map { it.trimStart() }
                .filterNot { it.isEmpty() || it.first() in "#!" }
                .map { it.takeWhile { c -> !c.isWhitespace() && c !in ":=" } }
                .filter { it in owners || it in special }.toList()
            require(keys.distinct().size == keys.size) { "Duplicate dependency property" }
        }
        val result = mutableMapOf<String, String>()
        for ((key, uses) in owners) {
            val owner = uses.singleOrNull()
            require(owner != null && key !in buildKeys && key !in opaque && (reserved[key] ?: special[key] ?: owner) == owner) {
                "Conflicting or opaque dependency property consumers"
            }
            if (owner !in setOf("minecraft", "yarn")) result[key] = owner
            else require(special[key] == owner) { "Unbound game or mappings version property" }
        }
        require(opaque.none { it in special }) { "Opaque game or mappings version consumer" }
        return result
    }

    /** Shared-parser replacement for literal Yarn mapping coordinate retargeting. */
    fun backportLiteralYarn(
        script: String,
        file: Path,
        sdk: Fabric1211To1201SdkContext,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): String {
        if ("net.fabricmc:yarn:" !in script) return script
        val dialect = dialectFor(file)
        val doc = GradleDslParser.parse(script, dialect)
        val allCode = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        fun tok(i: Int) = allCode.getOrNull(i)
        val sites = allCode.indices.filter { i ->
            tok(i)?.kind == GradleDslTokenKind.IDENTIFIER && tok(i)?.text == "mappings" &&
                tok(i - 1)?.kind != GradleDslTokenKind.DOT && tok(i - 1)?.kind != GradleDslTokenKind.SAFE_DOT
        }
        val literalIdx = sites.firstOrNull { i ->
            val arg = tok(i + if (tok(i + 1)?.kind == GradleDslTokenKind.LPAREN) 2 else 1) ?: return@firstOrNull false
            arg.kind == GradleDslTokenKind.STRING &&
                !arg.hasInterpolation &&
                (arg.unquotedLiteralOrNull(dialect)?.startsWith("net.fabricmc:yarn:") == true)
        } ?: return script

        val line = lineOf(script, allCode[literalIdx].startOffset)
        fun reject(reason: String): String {
            execution.match(YARN_RULE, file, line).refuse("[UNSUPPORTED_LOADER_API] Cannot bind literal Yarn mappings: $reason")
            return script
        }
        if (!doc.isBalanced) return reject("unbalanced scope")

        val matchedStmt = doc.allStatements.firstOrNull { stmt ->
            allCode[literalIdx].startOffset >= stmt.startOffset && allCode[literalIdx].endOffset <= stmt.endOffset
        } ?: return reject("expected root dependencies block")
        if (matchedStmt.ownerChain != listOf("dependencies") || matchedStmt.trailingBlock != null) {
            return reject("expected root dependencies block")
        }
        val depBlock = doc.blocks("dependencies").firstOrNull {
            matchedStmt.startOffset >= it.bodyStartOffset && matchedStmt.endOffset <= it.bodyEndOffset
        } ?: return reject("expected root dependencies block")
        val blockTokIdx = allCode.indexOfFirst { it.startOffset >= depBlock.headerStartOffset }
        fun guarded(tokenIdx: Int): Boolean {
            if (tok(tokenIdx - 1)?.kind != GradleDslTokenKind.RPAREN) return false
            var depth = 0
            for (j in tokenIdx - 1 downTo 0) {
                when (tok(j)?.kind) {
                    GradleDslTokenKind.RPAREN -> depth++
                    GradleDslTokenKind.LPAREN -> if (--depth == 0) {
                        val kw = tok(j - 1)
                        return kw?.kind == GradleDslTokenKind.IDENTIFIER && kw.text in setOf("if", "while", "for")
                    }
                    else -> Unit
                }
            }
            return true
        }
        fun startsLine(tokenIdx: Int) = script.substring(0, allCode[tokenIdx].startOffset).substringAfterLast('\n').isBlank()
        if (sites.size != 1 || guarded(blockTokIdx) || guarded(literalIdx) ||
            !startsLine(blockTokIdx) || !startsLine(literalIdx) ||
            tok(blockTokIdx - 1)?.text in setOf(".", "=", "else") ||
            tok(literalIdx - 1)?.text in setOf(".", "=", "else", "+")
        ) {
            return reject("ambiguous or conditional declaration")
        }

        val call = tok(literalIdx + 1)?.kind == GradleDslTokenKind.LPAREN
        val argIdx = literalIdx + if (call) 2 else 1
        val endIdx = argIdx + if (call) 1 else 0
        if (call && tok(endIdx)?.kind != GradleDslTokenKind.RPAREN) return reject("expected one argument")
        val tail = script.substring(allCode[endIdx].endOffset).substringBefore('\n').trim()
        if ((tail.isNotEmpty() && !tail.startsWith("//")) || tok(endIdx + 1)?.text in setOf(".", "+", "{", "?")) {
            return reject("computed coordinate or trailing configuration")
        }

        val argTok = allCode[argIdx]
        val source = argTok.unquotedLiteralOrNull(dialect) ?: return reject("computed coordinate")
        val from = sdk.sourceYarnVersion ?: return reject("missing verified source Yarn artifact")
        val to = sdk.targetYarnVersion ?: return reject("missing verified target Yarn artifact")
        if (source != "net.fabricmc:yarn:$from:v2") return reject("coordinate disagrees with SDK pair")
        val target = "net.fabricmc:yarn:$to:v2"
        val quote = argTok.text.first()
        changes.add(Change(file, line, "Retarget literal Yarn mappings from the SDK pair", source, target, Confidence.HIGH, YARN_RULE))
        execution.match(YARN_RULE, file, line).accept()
        return GradleDslParser.applyEdits(script, listOf(GradleDslTextEdit(argTok.startOffset, argTok.endOffset, "$quote$target$quote")))
    }

    /** Shared-parser replacement for Fabric API data generation backporting on Loom 1.8.13. */
    fun backportDatagen(
        script: String,
        file: Path,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): String? {
        if ("configureDataGeneration" !in script) return script
        val dialect = dialectFor(file)
        val doc = GradleDslParser.parse(script, dialect)
        val allCode = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        fun tok(i: Int) = allCode.getOrNull(i)

        val qualified = allCode.indices.any { i ->
            tok(i)?.kind == GradleDslTokenKind.IDENTIFIER && tok(i)?.text == "fabricApi" &&
                tok(i - 1)?.kind == GradleDslTokenKind.DOT &&
                tok(i - 2)?.text in setOf("project", "rootProject", "this", "delegate", "owner") &&
                (tok(i + 1)?.kind == GradleDslTokenKind.LBRACE || tok(i + 2)?.text == "configureDataGeneration")
        }
        val alias = allCode.indices.any { i ->
            tok(i)?.kind == GradleDslTokenKind.IDENTIFIER && tok(i)?.text == "fabricApi" && (
                tok(i - 1)?.kind == GradleDslTokenKind.ASSIGN ||
                    (tok(i - 2)?.text == "project" && tok(i - 3)?.kind == GradleDslTokenKind.ASSIGN)
                )
        }
        if (qualified || alias) {
            execution.match(DATAGEN_RULE, file, 1).refuse("[AMBIGUOUS_TARGET] Qualified Fabric datagen invocation.")
            return null
        }

        val sites = allCode.indices.filter { i ->
            tok(i)?.kind == GradleDslTokenKind.IDENTIFIER && tok(i)?.text == "fabricApi" &&
                tok(i - 1)?.kind != GradleDslTokenKind.DOT &&
                (tok(i + 1)?.kind == GradleDslTokenKind.LBRACE ||
                    (tok(i + 1)?.kind == GradleDslTokenKind.DOT && tok(i + 2)?.text == "configureDataGeneration"))
        }
        if (sites.isEmpty()) return script

        val startIdx = sites.first()
        val startOffset = allCode[startIdx].startOffset
        val line = lineOf(script, startOffset)
        fun reject(reason: String): String? {
            execution.match(DATAGEN_RULE, file, line).refuse(
                "[UNSUPPORTED_LOADER_API] Cannot preserve Fabric API data generation on Loom ${Fabric1211To1201GradleBuildPass.TARGET_LOOM_VERSION}: $reason"
            )
            return null
        }
        if (!doc.isBalanced) return reject("unbalanced Gradle DSL")
        if (sites.size != 1) return reject("multiple Fabric API blocks")

        val isBlockForm = tok(startIdx + 1)?.kind == GradleDslTokenKind.LBRACE
        val outerBlock = if (isBlockForm) {
            doc.blocks("fabricApi").singleOrNull { it.headerStartOffset == startOffset }
                ?: return reject("expected a single top-level Groovy datagen block owned by the Loom remap plugin")
        } else null

        if (outerBlock != null && outerBlock.statements.none { stmt ->
                codeTokens(stmt).firstOrNull()?.text == "configureDataGeneration"
            }
        ) {
            return script
        }

        val configStmt = if (outerBlock != null) {
            if (outerBlock.statements.size != 1) return reject("mixed Fabric API settings")
            val only = outerBlock.statements.single()
            if (codeTokens(only).firstOrNull()?.text != "configureDataGeneration") return reject("mixed Fabric API settings")
            only
        } else {
            doc.topLevelStatements.singleOrNull { it.startOffset == startOffset }
                ?: return reject("expected a single top-level Groovy datagen block owned by the Loom remap plugin")
        }

        val settingsBlock = configStmt.trailingBlock
        if (settingsBlock == null) {
            val stToks = codeTokens(configStmt)
            val cfgPos = stToks.indexOfFirst { it.text == "configureDataGeneration" }
            return if (cfgPos >= 0 && stToks.getOrNull(cfgPos + 1)?.kind == GradleDslTokenKind.LPAREN &&
                stToks.getOrNull(cfgPos + 2)?.kind == GradleDslTokenKind.RPAREN &&
                stToks.size == cfgPos + 3
            ) script else reject("unsupported invocation")
        }
        val beforeOpen = allCode.filter {
            it.startOffset >= configStmt.startOffset && it.endOffset <= settingsBlock.openBraceOffset
        }
        if (beforeOpen.any { it.kind == GradleDslTokenKind.LPAREN }) {
            return reject("unsupported invocation")
        }

        val settingsBodyTokens = allCode.filter {
            it.startOffset >= settingsBlock.bodyStartOffset && it.endOffset <= settingsBlock.bodyEndOffset
        }
        if (settingsBodyTokens.none { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "client" }) {
            return script
        }

        val spanEnd = outerBlock?.endOffset ?: settingsBlock.endOffset
        val spanRange = startOffset until spanEnd

        // Check for existing or unresolved datagen/runDatagen tasks/runs outside our replaced span
        for (i in allCode.indices) {
            val t = allCode[i]
            if (t.startOffset in spanRange) continue
            val unquoted = t.unquotedLiteralOrNull(dialect)?.lowercase() ?: t.text.lowercase()
            if (unquoted in setOf("datagen", "rundatagen")) {
                return reject("existing or unresolved datagen run/task name")
            }
            if (t.kind == GradleDslTokenKind.IDENTIFIER && t.text in setOf("create", "register", "maybeCreate") &&
                tok(i - 1)?.kind == GradleDslTokenKind.DOT &&
                tok(i - 2)?.text in setOf("tasks", "runs") &&
                tok(i + 1)?.kind == GradleDslTokenKind.LPAREN &&
                tok(i + 2)?.unquotedLiteralOrNull(dialect) == null
            ) {
                return reject("existing or unresolved datagen run/task name")
            }
        }

        // Verify plugins block before fabricApi declares net.fabricmc.fabric-loom-remap with literal version and no apply false
        val pluginsBlock = doc.blocks("plugins").singleOrNull { it.endOffset < startOffset }
        val hasRemapPlugin = pluginsBlock != null && pluginsBlock.statements.singleOrNull { stmt ->
            val st = codeTokens(stmt)
            st.size >= 4 &&
                st[0].kind == GradleDslTokenKind.IDENTIFIER && st[0].text == "id" &&
                st[1].unquotedLiteralOrNull(dialect) == "net.fabricmc.fabric-loom-remap" &&
                st[2].kind == GradleDslTokenKind.IDENTIFIER && st[2].text == "version" &&
                st[3].unquotedLiteralOrNull(dialect) != null &&
                st.getOrNull(4)?.text != "apply"
        } != null

        val lastTokIdx = allCode.indexOfLast { it.endOffset <= spanEnd }
        val nextTok = tok(lastTokIdx + 1)
        val hasOtherFabricApiUse = allCode.indices.any { i ->
            tok(i)?.kind == GradleDslTokenKind.IDENTIFIER && tok(i)?.text == "fabricApi" &&
                tok(i + 1)?.kind in setOf(GradleDslTokenKind.ASSIGN, GradleDslTokenKind.LPAREN)
        }
        val prevTok = tok(startIdx - 1)
        if (!hasRemapPlugin || file.fileName.toString() != "build.gradle" ||
            prevTok?.kind !in setOf(GradleDslTokenKind.RBRACE, GradleDslTokenKind.SEMICOLON) ||
            (nextTok != null && nextTok.kind != GradleDslTokenKind.SEMICOLON &&
                '\n' !in script.substring(spanEnd, nextTok.startOffset)) ||
            script.substring(0, startOffset).substringAfterLast('\n').isNotBlank() ||
            hasOtherFabricApiUse
        ) {
            return reject("expected a single top-level Groovy datagen block owned by the Loom remap plugin")
        }

        // Reject comments inside the replaced span using GradleDslParser trivia tokens
        if (doc.tokens.any { it.isTrivia && it.startOffset in spanRange }) {
            return reject("comments inside settings cannot be moved safely")
        }

        // Parse distinct literal settings inside configureDataGeneration { ... }
        val settings = mutableMapOf<String, String>()
        for (stmt in settingsBlock.statements) {
            val st = codeTokens(stmt)
            if (st.size != 3 || st[0].kind != GradleDslTokenKind.IDENTIFIER || st[1].kind != GradleDslTokenKind.ASSIGN) {
                return reject("expected distinct literal settings")
            }
            val key = st[0].text
            val valTok = st[2]
            if (key in settings) return reject("expected distinct literal settings")
            when (key) {
                "client", "strictValidation", "addToResources" -> {
                    if (valTok.kind != GradleDslTokenKind.IDENTIFIER || valTok.text !in setOf("true", "false")) {
                        return reject("non-literal $key")
                    }
                    settings[key] = valTok.text
                }
                "modId" -> {
                    val lit = valTok.unquotedLiteralOrNull(dialect)
                    if (lit == null || !MOD_ID_RX.matches(lit)) return reject("non-literal modId")
                    settings[key] = valTok.text
                }
                else -> return reject("unsupported setting $key")
            }
        }

        val parent = if (settings.getValue("client") == "true") "client" else "server"
        val nl = if ("\r\n" in script) "\r\n" else "\n"
        val replacement = buildList {
            if (settings["addToResources"] != "false") add("sourceSets.main.resources.srcDir('src/main/generated')")
            add("tasks.named('jar') { exclude('.cache/**') }")
            add("loom.runs.create('datagen') {")
            add("    inherit(project.loom.runs.getByName('$parent'))")
            add("    configName = 'Data Generation'")
            add("    property('fabric-api.datagen')")
            add("    property('fabric-api.datagen.output-dir', project.file('src/main/generated').absolutePath)")
            settings["modId"]?.let { add("    property('fabric-api.datagen.modid', $it)") }
            if (settings["strictValidation"] == "true") add("    property('fabric-api.datagen.strict-validation', 'true')")
            add("    runDir('run/datagen')")
            add("}")
            add("tasks.named('runDatagen') { outputs.dir('src/main/generated') }")
        }.joinToString(nl)

        changes.add(
            Change(
                file, line, "Preserve Loom $parent data generation on Fabric 1.20.1",
                script.substring(startOffset, spanEnd), replacement, Confidence.HIGH, DATAGEN_RULE,
            )
        )
        execution.match(DATAGEN_RULE, file, line).accept()
        return GradleDslParser.applyEdits(script, listOf(GradleDslTextEdit(startOffset, spanEnd, replacement)))
    }

    fun rewriteBuildGradle(
        buildFile: Path,
        origText: String,
        info: Fabric1211To1201ProjectLayout.ProjectInfo,
        sdk: Fabric1211To1201SdkContext,
        depModByCoord: List<Pair<String, Pair<String, String>>>,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): String {
        val dialect = dialectFor(buildFile)
        val doc = GradleDslParser.parse(origText, dialect).requireBalanced()
        val edits = mutableListOf<GradleDslTextEdit>()

        // 1. Loom plugin in plugins { ... }
        val loomIds = setOf("net.fabricmc.fabric-loom", "net.fabricmc.fabric-loom-remap", "fabric-loom")
        for (block in doc.blocks("plugins")) {
            for (stmt in block.statements) {
                val toks = codeTokens(stmt)
                if (toks.size < 2 || toks[0].kind != GradleDslTokenKind.IDENTIFIER || toks[0].text != "id") continue
                val idTok = if (toks[1].kind == GradleDslTokenKind.LPAREN) toks.getOrNull(2) else toks[1]
                val pluginId = idTok?.unquotedLiteralOrNull(dialect) ?: continue
                if (pluginId !in loomIds) continue
                val verSpan = stmt.clauseValueSpan("version") ?: continue
                val line = lineOf(origText, stmt.startOffset)
                val before = origText.substring(stmt.startOffset, stmt.endOffset)
                val rep = if (info.isKotlinDsl) {
                    """id("${Fabric1211To1201GradleBuildPass.TARGET_LOOM_PLUGIN}") version "${Fabric1211To1201GradleBuildPass.TARGET_LOOM_VERSION}""""
                } else {
                    "id '${Fabric1211To1201GradleBuildPass.TARGET_LOOM_PLUGIN}' version '${Fabric1211To1201GradleBuildPass.TARGET_LOOM_VERSION}'"
                }
                if (before != rep && verSpan.endOffset <= origText.length) {
                    edits.add(GradleDslTextEdit(stmt.startOffset, stmt.endOffset, rep))
                    changes.add(
                        Change(
                            buildFile, line,
                            "Switch to ${Fabric1211To1201GradleBuildPass.TARGET_LOOM_PLUGIN} ${Fabric1211To1201GradleBuildPass.TARGET_LOOM_VERSION} for Fabric 1.20.1",
                            before, rep, Confidence.HIGH, "fabric.b1211.loom-plugin",
                        )
                    )
                    execution.match("fabric.b1211.loom-plugin", buildFile, line).accept()
                }
            }
        }

        // 2. Java release edits (21 -> 17; non-trivia code tokens only)
        val allCode = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        for (i in allCode.indices) {
            val tok = allCode[i]
            if (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == "VERSION_21" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "JavaVersion" } == true
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = "VERSION_${Fabric1211To1201GradleBuildPass.TARGET_JAVA}"
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric1211To1201GradleBuildPass.TARGET_JAVA} for Fabric 1.20.1", "JavaVersion.VERSION_21", "JavaVersion.$rep", Confidence.HIGH, "fabric.b1211.java-release"))
                execution.match("fabric.b1211.java-release", buildFile, line).accept()
            }
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "21" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.LPAREN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "of" } == true &&
                allCode.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 4)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "JavaLanguageVersion" } == true &&
                allCode.getOrNull(i + 1)?.kind == GradleDslTokenKind.RPAREN
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric1211To1201GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric1211To1201GradleBuildPass.TARGET_JAVA} for Fabric 1.20.1", "JavaLanguageVersion.of(21)", "JavaLanguageVersion.of($rep)", Confidence.HIGH, "fabric.b1211.java-release"))
                execution.match("fabric.b1211.java-release", buildFile, line).accept()
            }
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "21" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.ASSIGN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "release" } == true &&
                allCode.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 4)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "options" } == true
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric1211To1201GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric1211To1201GradleBuildPass.TARGET_JAVA} for Fabric 1.20.1", "options.release = 21", "options.release = $rep", Confidence.HIGH, "fabric.b1211.java-release"))
                execution.match("fabric.b1211.java-release", buildFile, line).accept()
            }
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "21" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.LPAREN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "set" } == true &&
                allCode.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 4)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "release" } == true &&
                allCode.getOrNull(i - 5)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 6)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "options" } == true &&
                allCode.getOrNull(i + 1)?.kind == GradleDslTokenKind.RPAREN
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric1211To1201GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric1211To1201GradleBuildPass.TARGET_JAVA} for Fabric 1.20.1", "options.release.set(21)", "options.release.set($rep)", Confidence.HIGH, "fabric.b1211.java-release"))
                execution.match("fabric.b1211.java-release", buildFile, line).accept()
            }
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "21" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.ASSIGN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "targetJavaVersion" } == true
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric1211To1201GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric1211To1201GradleBuildPass.TARGET_JAVA} for Fabric 1.20.1", "targetJavaVersion = 21", "targetJavaVersion = $rep", Confidence.HIGH, "fabric.b1211.java-release"))
                execution.match("fabric.b1211.java-release", buildFile, line).accept()
            }
        }

        // 3. Hardcoded Maven coordinates inside dependencies { ... }
        for (stmt in doc.statementsIn("dependencies")) {
            val toks = codeTokens(stmt)
            if (toks.size < 2) continue
            val cfgTok = toks[0]
            if (cfgTok.kind != GradleDslTokenKind.IDENTIFIER || cfgTok.text !in DEP_CONFIGS) continue
            for (tok in toks) {
                if (tok.kind != GradleDslTokenKind.STRING) continue
                val quote = tok.text.firstOrNull() ?: continue
                if ((quote != '\'' && quote != '"') || tok.text.length < 2 || tok.text.last() != quote) continue
                val inner = tok.text.substring(1, tok.text.length - 1)
                val line = lineOf(origText, tok.startOffset)
                for ((oldPrefix, modPair) in depModByCoord) {
                    if (!inner.startsWith(oldPrefix)) continue
                    val (modId, newGroupArt) = modPair
                    val oldVer = inner.removePrefix(oldPrefix)
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "$quote$newGroupArt:$oldVer$quote"
                            edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                            changes.add(Change(buildFile, line, "Retarget Maven coordinate for $modId to 1.20.1", tok.text, rep, Confidence.HIGH, "fabric.b1211.dependency-coord"))
                            execution.match("fabric.b1211.dependency-coord", buildFile, line).accept()
                        }
                        break
                    }
                    val tgt = sdk.targetModsById[modId]
                    if (tgt == null) {
                        execution.match("fabric.b1211.dependency-coord", buildFile, line).refuse(
                            "[MISSING_TARGET_SDK] Missing target 1.20.1 SDK JAR for hardcoded dependency '${tok.text}' (mod id '$modId')."
                        )
                        break
                    }
                    val rep = "$quote$newGroupArt:${tgt.version}$quote"
                    if (rep != tok.text) {
                        edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                        changes.add(Change(buildFile, line, "Update dependency coordinate for $modId from 1.20.1 SDK lock", tok.text, rep, Confidence.HIGH, "fabric.b1211.dependency-coord"))
                        execution.match("fabric.b1211.dependency-coord", buildFile, line).accept()
                    }
                    break
                }
            }
        }
        return GradleDslParser.applyEdits(origText, edits)
    }
}
