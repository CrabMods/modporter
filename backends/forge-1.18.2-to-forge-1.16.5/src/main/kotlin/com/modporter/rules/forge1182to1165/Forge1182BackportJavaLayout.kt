package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Discovers Java source and resource roots across standard and custom ForgeGradle 1.18.2 layouts. */
internal object Forge1182BackportJavaLayout {
    private val rootMemberPattern = Regex(
        """^(?:(?:sourceSets\.(?:main|test)\.)?(?:java|resources)\.)?(?:srcDirs?|setSrcDirs)$"""
    )
    private val rootDirPrefix = Regex("""^\$(?:\{(?:rootDir|projectDir)\}|(?:rootDir|projectDir))/""")

    fun javaFiles(project: Path, includeTests: Boolean = false): List<Path> =
        collectFiles(project, sourceRoots(project, includeTests, resources = false), ".java")

    fun javaRoots(project: Path): List<Path> {
        val realProject = project.toRealPath()
        return sourceRoots(project, includeTests = false, resources = false).mapNotNull { name ->
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) return@mapNotNull null
            val path = project.resolve(rel)
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(realProject)) path else null
        }
    }

    fun resourceRoots(project: Path): List<Path> {
        val realProject = project.toRealPath()
        return sourceRoots(project, includeTests = false, resources = true).mapNotNull { name ->
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) return@mapNotNull null
            val path = project.resolve(rel)
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(realProject)) path else null
        }
    }

    fun settingsSubprojects(project: Path): List<String> {
        val settingsFile = project.resolve("settings.gradle")
        if (!Files.isRegularFile(settingsFile)) return emptyList()
        val raw = Files.readString(settingsFile)
        val doc = GradleDslParser.parse(raw, GradleDslDialect.GROOVY)
        val out = linkedSetOf<String>()
        for (stmt in doc.calls(ownerChain = emptyList(), target = "include")) {
            val argsSpan = stmt.callArgumentsSpan ?: continue
            for (tok in stmt.tokens) {
                if (tok.kind != GradleDslTokenKind.STRING) continue
                if (tok.startOffset < argsSpan.startOffset || tok.endOffset > argsSpan.endOffset) continue
                val colonPath = tok.unquotedLiteralOrNull(GradleDslDialect.GROOVY)?.trim()?.trimStart(':') ?: continue
                if (colonPath.isNotEmpty() && !colonPath.startsWith("$")) {
                    out += ":$colonPath"
                }
            }
        }
        return out.toList()
    }

    fun subprojectDir(project: Path, gradlePath: String): Path {
        val parts = gradlePath.trimStart(':').split(':').filter { it.isNotEmpty() }
        var cur = project
        for (p in parts) cur = cur.resolve(p)
        return cur
    }

    fun isForgeModule(dir: Path): Boolean {
        if (!Files.isDirectory(dir)) return false
        val build = dir.resolve("build.gradle")
        if (Files.isRegularFile(build)) {
            val doc = GradleDslParser.parse(Files.readString(build), GradleDslDialect.GROOVY)
            val hasForgePluginOrDep = doc.allStatements.any { stmt ->
                stmt.statementKind != GradleDslStatementKind.VARIABLE_DECLARATION &&
                    stmt.tokens.any { tok ->
                        tok.kind == GradleDslTokenKind.STRING &&
                            (tok.text.contains("net.minecraftforge.gradle") || tok.text.contains("ForgeGradle"))
                    }
            } || doc.allQualifiedNames.any { it.name.contains("net.minecraftforge.gradle") }
            if (hasForgePluginOrDep) return true
        }
        return Files.isRegularFile(dir.resolve("src/main/resources/META-INF/mods.toml"))
    }

    fun forgeModuleRoot(project: Path): Path {
        if (isForgeModule(project)) return project
        for (sp in settingsSubprojects(project)) {
            val dir = subprojectDir(project, sp)
            if (isForgeModule(dir)) return dir
        }
        return project
    }

    fun sourceRoots(project: Path, includeTests: Boolean = false, resources: Boolean = false): List<String> {
        val forgeRoot = forgeModuleRoot(project)
        val prefix = if (forgeRoot == project) "" else project.relativize(forgeRoot).toString().replace('\\', '/').trimEnd('/') + "/"
        val build = forgeRoot.resolve("build.gradle")
        val buildText = if (Files.isRegularFile(build)) Files.readString(build) else ""
        val kind = if (resources) "resources" else "java"
        val mainDefaults = if (resources) listOf("src/main/resources", "resources") else listOf("src/main/java", "java")
        val configured = linkedSetOf<String>()
        val test = linkedSetOf("src/test/$kind")
        var replacedMain = false

        if (buildText.isNotEmpty()) {
            val doc = GradleDslParser.parse(buildText, GradleDslDialect.GROOVY)
            for (stmt in doc.allStatements) {
                val member = stmt.assignmentTarget ?: stmt.callTarget ?: stmt.headName ?: continue
                if (!rootMemberPattern.matches(member)) continue
                val scopeParts = stmt.ownerChain.flatMap { it.split('.') }
                val memberParts = member.split('.')
                val isResourceStmt = "resources" in memberParts || "resources" in scopeParts
                val isJavaStmt = "java" in memberParts || "java" in scopeParts
                if (isResourceStmt != resources) continue
                if (!resources && !isJavaStmt) continue
                val isTest = "test" in memberParts || "test" in scopeParts
                if (isTest && !includeTests) continue

                val hasPlusEq = stmt.tokens.any { it.kind == GradleDslTokenKind.COMPOUND_ASSIGN && it.text == "+=" }
                val isAssign = stmt.statementKind == GradleDslStatementKind.ASSIGNMENT
                val isCall = stmt.statementKind == GradleDslStatementKind.CALL
                if (!isAssign && !isCall && !(stmt.statementKind == GradleDslStatementKind.EXPRESSION && hasPlusEq)) continue

                val method = member.substringAfterLast('.')
                val replaced = method == "setSrcDirs" || (isAssign && !hasPlusEq)
                val paths = extractSourceRootValues(stmt, isAssign, hasPlusEq) ?: continue
                val target = if (isTest) test else configured
                if (replaced) {
                    target.clear()
                    if (!isTest) replacedMain = true
                }
                target.addAll(paths)
            }
        }

        if (!replacedMain) {
            val defaultMain = mainDefaults.first()
            if (Files.isDirectory(forgeRoot.resolve(defaultMain)) && defaultMain !in configured) {
                val combined = linkedSetOf(defaultMain)
                combined.addAll(configured)
                configured.clear()
                configured.addAll(combined)
            }
        }
        if (configured.isEmpty()) {
            configured.addAll(mainDefaults.filter { Files.isDirectory(forgeRoot.resolve(it)) }.ifEmpty { listOf(mainDefaults.first()) })
        }
        val apiDefault = "src/api/$kind"
        if (Files.isDirectory(forgeRoot.resolve(apiDefault)) && apiDefault !in configured) {
            configured.add(apiDefault)
        }
        val raw = (if (includeTests) configured + test else configured).distinct()
        return if (prefix.isEmpty()) raw else raw.map { "$prefix$it" }
    }

    fun readUtf8(file: Path): String = decodeSource(Files.readAllBytes(file))

    fun decodeSource(bytes: ByteArray): String {
        decodeStrict(bytes, StandardCharsets.UTF_8)?.let { return it.trimStart('\uFEFF') }
        for (csName in listOf("GB18030", "windows-1252")) {
            val cs = runCatching { Charset.forName(csName) }.getOrNull() ?: continue
            decodeStrict(bytes, cs)?.let { return it }
        }
        return String(bytes, StandardCharsets.ISO_8859_1)
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    private fun collectFiles(project: Path, roots: List<String>, ext: String): List<Path> {
        val realProject = project.toRealPath()
        val seen = linkedSetOf<Path>()
        for (name in roots) {
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) continue
            val root = project.resolve(rel)
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.toRealPath().startsWith(realProject)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.fileName.toString().endsWith(ext) }
                    .sorted()
                    .forEach { seen.add(it) }
            }
        }
        return seen.toList()
    }

    private fun extractSourceRootValues(
        stmt: GradleDslStatement,
        isAssign: Boolean,
        hasPlusEq: Boolean,
    ): List<String>? {
        val valueTokens: List<GradleDslToken> = when {
            isAssign -> {
                val span = stmt.assignmentValueSpan ?: return null
                stmt.tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
            }
            hasPlusEq -> {
                val opIdx = stmt.tokens.indexOfFirst { it.kind == GradleDslTokenKind.COMPOUND_ASSIGN && it.text == "+=" }
                if (opIdx < 0 || opIdx + 1 >= stmt.tokens.size) return null
                stmt.tokens.subList(opIdx + 1, stmt.tokens.size)
            }
            else -> {
                val span = stmt.callArgumentsSpan ?: return null
                stmt.tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
            }
        }
        val out = mutableListOf<String>()
        var pDepth = 0
        var bDepth = 0
        for (tok in valueTokens) {
            when (tok.kind) {
                GradleDslTokenKind.LPAREN -> pDepth++
                GradleDslTokenKind.RPAREN -> if (pDepth > 0) pDepth--
                GradleDslTokenKind.LBRACKET -> bDepth++
                GradleDslTokenKind.RBRACKET -> if (bDepth > 0) bDepth--
                GradleDslTokenKind.IDENTIFIER -> {
                    if (pDepth == 0 && bDepth == 0 && (tok.text == "include" || tok.text == "exclude")) break
                }
                GradleDslTokenKind.STRING -> {
                    val literal = extractSourcePathLiteral(tok) ?: continue
                    val normalized = literal.trim().replace('\\', '/').replace(rootDirPrefix, "").trimEnd('/')
                    if (normalized.isNotEmpty() && '$' !in normalized) {
                        out += normalized
                    }
                }
                else -> Unit
            }
        }
        return out.ifEmpty { null }
    }

    private fun extractSourcePathLiteral(tok: GradleDslToken): String? {
        if (!tok.hasInterpolation) return tok.unquotedLiteralOrNull(GradleDslDialect.GROOVY)
        val delimLen = when (tok.quoteStyle) {
            GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE -> 1
            GradleStringQuoteStyle.TRIPLE_SINGLE, GradleStringQuoteStyle.TRIPLE_DOUBLE -> 3
            null -> return null
        }
        if (tok.text.length < delimLen * 2) return null
        val inner = tok.text.substring(delimLen, tok.text.length - delimLen)
        if (!rootDirPrefix.containsMatchIn(inner)) return null
        val stripped = inner.replace(rootDirPrefix, "")
        return if ('$' in stripped) null else stripped
    }
}
