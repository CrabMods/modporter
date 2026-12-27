package com.modporter.rules.fabric2612to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Shared GradleDslParser-backed build/settings recognition and rewriting for Fabric 26.1.2 -> 1.21.1.
 * All lexical scanning, block scoping, and span-safe text edits delegate to [GradleDslParser].
 */
internal object Fabric2612To1211GradleDsl {
    private val IGNORED_DIRS = setOf(".git", ".gradle", "build", "out", "run", "runs", "run-client", "run-server")
    private val DEP_CONFIGS = setOf(
        "modImplementation", "modApi", "modCompileOnly", "modRuntimeOnly",
        "implementation", "api", "compileOnly", "runtimeOnly",
        "minecraft", "mappings",
    )
    private val PROMOTABLE_CONFIGS = setOf("implementation", "api", "compileOnly", "runtimeOnly")
    private val PROPERTY_LOOKUP_CALLS = setOf(
        "gradleProperty", "findProperty", "property", "hasProperty", "getProperty",
    )
    private val CONTROL_KEYWORDS = setOf("if", "else", "for", "while", "when", "switch")
    private val IDENT_RX = Regex("""(?<![\w$])[A-Za-z_$][\w$-]*""")
    private val INTERP_PROP_RX = Regex("""^\$(?:\{((?:project\.)?[\w.-]+)}|((?:project\.)?[\w.-]+))$""")

    fun dialectFor(file: Path): GradleDslDialect = GradleDslDialect.fromFileName(file.fileName.toString())

    fun parseBalanced(source: String, file: Path): GradleDslDocument =
        GradleDslParser.parse(source, dialectFor(file)).requireBalanced()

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
                val dir = Fabric2612To1211ProjectFiles.child(root, rel)
                if (Files.isDirectory(dir)) Fabric2612To1211ProjectFiles.verifyTree(dir)
            }
            // Match `sourceSets.main.(java|resources).srcDirs += ...`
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
                            Fabric2612To1211ProjectFiles.child(root, rel)
                            target.add(rel)
                        }
                    }
                }
            }
        }
    }

    fun detectSourceMappingMode(buildFile: Path?, buildText: String?): Fabric2612To1211ProjectLayout.SourceMappingMode {
        if (buildFile == null || buildText == null) return Fabric2612To1211ProjectLayout.SourceMappingMode.UNOBFUSCATED
        val dialect = dialectFor(buildFile)
        val doc = GradleDslParser.parse(buildText, dialect)
        val hasRemapPlugin = doc.blocks("plugins").any { block ->
            block.statements.any { stmt ->
                stmt.tokens.any { it.unquotedLiteralOrNull(dialect) == "net.fabricmc.fabric-loom-remap" }
            }
        }
        val hasMappingsDecl = doc.allStatements.any { stmt ->
            val head = codeTokens(stmt).firstOrNull()
            head?.kind == GradleDslTokenKind.IDENTIFIER && head.text == "mappings" &&
                (stmt.callTarget == "mappings" || codeTokens(stmt).size >= 2)
        }
        return if (hasRemapPlugin || hasMappingsDecl) {
            Fabric2612To1211ProjectLayout.SourceMappingMode.NON_UNOBFUSCATED_CUSTOM_MAPPINGS
        } else {
            Fabric2612To1211ProjectLayout.SourceMappingMode.UNOBFUSCATED
        }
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

        // Form 1: single interpolated coordinate string `"group:artifact:${project.prop}"` (optional `:v2`)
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

        // Form 2: `fabricApi.module("...", prop)` or `include(fabricApi.module("...", prop))`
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
            val file = Fabric2612To1211ProjectFiles.checked(path)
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

            // Scan every non-trivia token outside recognized root dependency statements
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
                                // Only mark as opaque when passed to a property lookup call (e.g. gradleProperty('loader_version'))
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
        val declarations = Fabric2612To1211ProjectFiles.child(root, "gradle.properties")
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

    fun rewriteBuildGradle(
        buildFile: Path,
        origText: String,
        info: Fabric2612To1211ProjectLayout.ProjectInfo,
        sdk: Fabric2612To1211SdkContext,
        targetYarn: String,
        hasPropsFile: Boolean,
        modGroupPrefixes: List<String>,
        depModByCoord: List<Pair<String, Pair<String, String>>>,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): String {
        val dialect = dialectFor(buildFile)
        val doc = GradleDslParser.parse(origText, dialect).requireBalanced()
        val nl = if (origText.contains("\r\n")) "\r\n" else "\n"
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
                val line = lineOf(origText, stmt.startOffset)
                val verSpan = stmt.clauseValueSpan("version")
                val before = origText.substring(stmt.startOffset, stmt.endOffset)
                val rep = if (verSpan != null) {
                    if (info.isKotlinDsl) {
                        """id("${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN}") version "${Fabric2612To1211GradleBuildPass.TARGET_LOOM_VERSION}""""
                    } else {
                        "id '${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN}' version '${Fabric2612To1211GradleBuildPass.TARGET_LOOM_VERSION}'"
                    }
                } else {
                    if (info.isKotlinDsl) {
                        """id("${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN}")"""
                    } else {
                        "id '${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN}'"
                    }
                }
                if (before != rep) {
                    edits.add(GradleDslTextEdit(stmt.startOffset, stmt.endOffset, rep))
                    changes.add(
                        Change(
                            buildFile, line,
                            "Switch to ${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN} ${Fabric2612To1211GradleBuildPass.TARGET_LOOM_VERSION} for remapped 1.21.1",
                            before, rep, Confidence.HIGH, "fabric.b2612.loom-plugin",
                        )
                    )
                    execution.match("fabric.b2612.loom-plugin", buildFile, line).accept()
                }
            }
        }

        // 2. Java release edits (tokens/statements only; comments & strings untouched)
        val allCode = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        val handledOffsets = mutableSetOf<Int>()
        for (stmt in doc.allStatements) {
            val toks = codeTokens(stmt)
            // Top-level `sourceCompatibility = JavaVersion.VERSION_25` -> `java.sourceCompatibility = JavaVersion.VERSION_21`
            if (stmt.ownerChain.isEmpty() && stmt.statementKind == GradleDslStatementKind.ASSIGNMENT &&
                stmt.assignmentTarget in setOf("sourceCompatibility", "targetCompatibility") &&
                toks.size == 5 &&
                toks[2].kind == GradleDslTokenKind.IDENTIFIER && toks[2].text == "JavaVersion" &&
                toks[3].kind == GradleDslTokenKind.DOT &&
                toks[4].kind == GradleDslTokenKind.IDENTIFIER && toks[4].text == "VERSION_25"
            ) {
                val rep = "java.${stmt.assignmentTarget} = JavaVersion.VERSION_${Fabric2612To1211GradleBuildPass.TARGET_JAVA}"
                val before = origText.substring(stmt.startOffset, stmt.endOffset)
                val line = lineOf(origText, stmt.startOffset)
                edits.add(GradleDslTextEdit(stmt.startOffset, stmt.endOffset, rep))
                handledOffsets.add(toks[4].startOffset)
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric2612To1211GradleBuildPass.TARGET_JAVA} for Fabric 1.21.1", before, rep, Confidence.HIGH, "fabric.b2612.java-release"))
                execution.match("fabric.b2612.java-release", buildFile, line).accept()
            }
        }
        for (i in allCode.indices) {
            val tok = allCode[i]
            if (tok.startOffset in handledOffsets) continue
            // JavaVersion.VERSION_25
            if (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == "VERSION_25" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "JavaVersion" } == true
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = "VERSION_${Fabric2612To1211GradleBuildPass.TARGET_JAVA}"
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric2612To1211GradleBuildPass.TARGET_JAVA} for Fabric 1.21.1", "JavaVersion.VERSION_25", "JavaVersion.$rep", Confidence.HIGH, "fabric.b2612.java-release"))
                execution.match("fabric.b2612.java-release", buildFile, line).accept()
            }
            // JavaLanguageVersion.of(25)
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "25" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.LPAREN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "of" } == true &&
                allCode.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 4)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "JavaLanguageVersion" } == true &&
                allCode.getOrNull(i + 1)?.kind == GradleDslTokenKind.RPAREN
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric2612To1211GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric2612To1211GradleBuildPass.TARGET_JAVA} for Fabric 1.21.1", "JavaLanguageVersion.of(25)", "JavaLanguageVersion.of($rep)", Confidence.HIGH, "fabric.b2612.java-release"))
                execution.match("fabric.b2612.java-release", buildFile, line).accept()
            }
            // options.release = 25
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "25" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.ASSIGN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "release" } == true &&
                allCode.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 4)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "options" } == true
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric2612To1211GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric2612To1211GradleBuildPass.TARGET_JAVA} for Fabric 1.21.1", "options.release = 25", "options.release = $rep", Confidence.HIGH, "fabric.b2612.java-release"))
                execution.match("fabric.b2612.java-release", buildFile, line).accept()
            }
            // options.release.set(25)
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "25" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.LPAREN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "set" } == true &&
                allCode.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 4)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "release" } == true &&
                allCode.getOrNull(i - 5)?.kind == GradleDslTokenKind.DOT &&
                allCode.getOrNull(i - 6)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "options" } == true &&
                allCode.getOrNull(i + 1)?.kind == GradleDslTokenKind.RPAREN
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric2612To1211GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric2612To1211GradleBuildPass.TARGET_JAVA} for Fabric 1.21.1", "options.release.set(25)", "options.release.set($rep)", Confidence.HIGH, "fabric.b2612.java-release"))
                execution.match("fabric.b2612.java-release", buildFile, line).accept()
            }
            // targetJavaVersion = 25
            if (tok.kind == GradleDslTokenKind.NUMBER && tok.text == "25" &&
                allCode.getOrNull(i - 1)?.kind == GradleDslTokenKind.ASSIGN &&
                allCode.getOrNull(i - 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "targetJavaVersion" } == true
            ) {
                val line = lineOf(origText, tok.startOffset)
                val rep = Fabric2612To1211GradleBuildPass.TARGET_JAVA.toString()
                edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                changes.add(Change(buildFile, line, "Set Java release to ${Fabric2612To1211GradleBuildPass.TARGET_JAVA} for Fabric 1.21.1", "targetJavaVersion = 25", "targetJavaVersion = $rep", Confidence.HIGH, "fabric.b2612.java-release"))
                execution.match("fabric.b2612.java-release", buildFile, line).accept()
            }
        }

        // 3. Restore Yarn mappings right after `minecraft` call in dependencies { ... } when missing
        val depStatements = doc.statementsIn("dependencies")
        val hasMappings = depStatements.any { codeTokens(it).firstOrNull()?.let { t -> t.kind == GradleDslTokenKind.IDENTIFIER && t.text == "mappings" } == true }
        if (!hasMappings) {
            val mcStmt = depStatements.firstOrNull { stmt ->
                val toks = codeTokens(stmt)
                toks.firstOrNull()?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "minecraft" } == true &&
                    toks.any { it.kind == GradleDslTokenKind.STRING && it.text.drop(1).startsWith("com.mojang:minecraft:") }
            }
            if (mcStmt != null) {
                val lineStart = origText.lastIndexOf('\n', (mcStmt.startOffset - 1).coerceAtLeast(0)) + 1
                val indent = origText.substring(lineStart, mcStmt.startOffset).takeWhile { it == ' ' || it == '\t' }
                val yarnDep = if (info.isKotlinDsl) {
                    "${indent}mappings(\"net.fabricmc:yarn:$targetYarn:v2\")"
                } else if (hasPropsFile) {
                    "${indent}mappings \"net.fabricmc:yarn:\${project.yarn_mappings}:v2\""
                } else {
                    "${indent}mappings \"net.fabricmc:yarn:$targetYarn:v2\""
                }
                val line = lineOf(origText, mcStmt.startOffset)
                edits.add(GradleDslTextEdit(mcStmt.endOffset, mcStmt.endOffset, "$nl$yarnDep"))
                changes.add(Change(buildFile, line, "Restore Yarn mappings dependency for Fabric 1.21.1", "(no mappings)", yarnDep.trim(), Confidence.HIGH, "fabric.b2612.mappings-restore"))
                execution.match("fabric.b2612.mappings-restore", buildFile, line).accept()
            }
        }

        // 4. Promote known Fabric coordinates / fabricApi.module(...) to mod* configurations inside dependencies { ... }
        var modCfgChanged = false
        for (stmt in depStatements) {
            val toks = codeTokens(stmt)
            if (toks.size < 2) continue
            val cfgTok = toks[0]
            if (cfgTok.kind != GradleDslTokenKind.IDENTIFIER || cfgTok.text !in PROMOTABLE_CONFIGS) continue
            val firstStr = toks.firstOrNull { it.kind == GradleDslTokenKind.STRING }
            val matchesModCoord = firstStr != null && modGroupPrefixes.any { firstStr.text.drop(1).startsWith(it) }
            val matchesFabricApiMod = toks.indices.any { idx ->
                toks[idx].kind == GradleDslTokenKind.IDENTIFIER && toks[idx].text == "fabricApi" &&
                    toks.getOrNull(idx + 1)?.kind == GradleDslTokenKind.DOT &&
                    toks.getOrNull(idx + 2)?.let { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "module" } == true
            }
            if (matchesModCoord || matchesFabricApiMod) {
                val modCfg = "mod" + cfgTok.text.replaceFirstChar { it.uppercaseChar() }
                edits.add(GradleDslTextEdit(cfgTok.startOffset, cfgTok.endOffset, modCfg))
                modCfgChanged = true
            }
        }
        if (modCfgChanged) {
            changes.add(Change(buildFile, 1, "Restore Loom mod* configurations for known Fabric mod dependencies", "implementation/api/...", "modImplementation/modApi/...", Confidence.HIGH, "fabric.b2612.mod-configs"))
            execution.match("fabric.b2612.mod-configs", buildFile, 1).accept()
        }

        // 5. Retarget hardcoded Maven coordinates & refuse opaque maven.modrinth:* inside dependencies { ... }
        for (stmt in depStatements) {
            val toks = codeTokens(stmt)
            if (toks.size < 2) continue
            val cfgTok = toks[0]
            if (cfgTok.kind != GradleDslTokenKind.IDENTIFIER || cfgTok.text !in DEP_CONFIGS) continue
            for (tok in toks) {
                if (tok.kind != GradleDslTokenKind.STRING) continue
                val quote = tok.text.firstOrNull() ?: continue
                if (quote != '\'' && quote != '"' || tok.text.length < 2 || tok.text.last() != quote) continue
                val inner = tok.text.substring(1, tok.text.length - 1)
                val line = lineOf(origText, tok.startOffset)
                if (sdk.targetModsById.isNotEmpty() && inner.startsWith("maven.modrinth:")) {
                    execution.match("fabric.b2612.dependency-coord", buildFile, line).refuse(
                        "[MISSING_TARGET_SDK] Opaque Modrinth Maven coordinate '$inner' pins a 26.1.2 artifact with no verified 1.21.1 coordinate in the SDK lock."
                    )
                    continue
                }
                for ((oldPrefix, modPair) in depModByCoord) {
                    if (!inner.startsWith(oldPrefix)) continue
                    val (modId, newGroupArt) = modPair
                    val oldVer = inner.removePrefix(oldPrefix)
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "$quote$newGroupArt:$oldVer$quote"
                            edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                            changes.add(Change(buildFile, line, "Retarget Maven coordinate for $modId to 1.21.1", tok.text, rep, Confidence.HIGH, "fabric.b2612.dependency-coord"))
                            execution.match("fabric.b2612.dependency-coord", buildFile, line).accept()
                        }
                        break
                    }
                    val tgt = sdk.targetModsById[modId]
                    if (tgt == null) {
                        execution.match("fabric.b2612.dependency-coord", buildFile, line).refuse(
                            "[MISSING_TARGET_SDK] Missing target 1.21.1 SDK JAR for hardcoded dependency '${tok.text}' (mod id '$modId')."
                        )
                        break
                    }
                    val rep = "$quote$newGroupArt:${tgt.version}$quote"
                    if (rep != tok.text) {
                        edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                        changes.add(Change(buildFile, line, "Update dependency coordinate for $modId from 1.21.1 SDK lock", tok.text, rep, Confidence.HIGH, "fabric.b2612.dependency-coord"))
                        execution.match("fabric.b2612.dependency-coord", buildFile, line).accept()
                    }
                    break
                }
            }
        }

        var updated = GradleDslParser.applyEdits(origText, edits)

        // 6. Enable Loom legacy Mixin AP + default refmap when project declares mixins
        val hasLegacyMixinAp = doc.tokens.any { !it.isTrivia && it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "useLegacyMixinAp" }
        if (info.mixinDeclarations.isNotEmpty() && !hasLegacyMixinAp) {
            val archiveBase = info.properties["archives_base_name"]?.takeIf { it.isNotBlank() }
                ?: info.modId?.takeIf { it.isNotBlank() }
            if (archiveBase == null || !Regex("""[A-Za-z0-9_.-]+""").matches(archiveBase)) {
                execution.match("fabric.b2612.mixin-legacy-ap", buildFile, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Mixins are declared but neither 'archives_base_name' in gradle.properties nor a valid 'id' in fabric.mod.json is present; refusing to guess defaultRefmapName."
                )
            } else {
                val refmapBlock = "${nl}loom {${nl}\tmixin {${nl}\t\tuseLegacyMixinAp.set(true)${nl}\t\tdefaultRefmapName.set(\"$archiveBase-refmap.json\")${nl}\t}${nl}}${nl}"
                updated = updated.trimEnd() + nl + refmapBlock
                changes.add(
                    Change(
                        buildFile, 1,
                        "Enable Loom legacy Mixin AP and default refmap for remapped Yarn 1.21.1 mixins",
                        "(no loom.mixin block)",
                        "loom { mixin { useLegacyMixinAp.set(true); defaultRefmapName.set(\"$archiveBase-refmap.json\") } }",
                        Confidence.HIGH, "fabric.b2612.mixin-legacy-ap",
                    )
                )
                execution.match("fabric.b2612.mixin-legacy-ap", buildFile, 1).accept()
            }
        }
        return updated
    }

    fun rewriteSettingsGradle(
        settingsFile: Path,
        origText: String,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): String {
        val dialect = dialectFor(settingsFile)
        val doc = GradleDslParser.parse(origText, dialect).requireBalanced()
        val edits = mutableListOf<GradleDslTextEdit>()
        for (stmt in doc.allStatements) {
            val inPluginScope = stmt.ownerChain.firstOrNull() in setOf("pluginManagement", "plugins")
            if (!inPluginScope) continue
            for (tok in stmt.tokens) {
                if (tok.kind != GradleDslTokenKind.STRING) continue
                if (tok.unquotedLiteralOrNull(dialect) == "net.fabricmc.fabric-loom") {
                    val quote = tok.text.first()
                    val rep = "$quote${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN}$quote"
                    val line = lineOf(origText, tok.startOffset)
                    edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, rep))
                    changes.add(
                        Change(
                            settingsFile, line,
                            "Switch pluginManagement Loom plugin ID in ${settingsFile.fileName} to ${Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN}",
                            "net.fabricmc.fabric-loom",
                            Fabric2612To1211GradleBuildPass.TARGET_LOOM_PLUGIN,
                            Confidence.HIGH, "fabric.b2612.loom-plugin",
                        )
                    )
                    execution.match("fabric.b2612.loom-plugin", settingsFile, line).accept()
                }
            }
        }
        return GradleDslParser.applyEdits(origText, edits)
    }
}
