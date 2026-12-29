package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

/**
 * Discovers a Fabric Gradle project's source roots, resource roots, metadata,
 * mapping mode, and mixin registrations without mod-specific assumptions.
 * All Gradle DSL inspection delegates to the shared [GradleDslParser].
 */
internal object Fabric1182ProjectLayout {
    enum class MappingMode { YARN, OFFICIAL, UNKNOWN, AMBIGUOUS }

    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path?,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    ) {
        val clientFqns: Set<String>
            get() = if (packageName == null) emptySet() else clientMixins.map { "$packageName.$it" }.toSet()

        val commonFqns: Set<String>
            get() = if (packageName == null) emptySet() else commonMixins.map { "$packageName.$it" }.toSet()
    }

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val fabricModJson: Path?,
        val modId: String?,
        val mappingMode: MappingMode,
        val mixinDeclarations: List<MixinDeclaration>,
        val properties: Map<String, String>,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
        val buildDslDocument: GradleDslDocument? = null,
    ) {
        val primaryJavaRoot: Path
            get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")

        val primaryResourceRoot: Path
            get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")

        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "java" }
                        .sorted()
                        .toList()
                }
            }.distinct()

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    internal fun stringDelimiter(tok: GradleDslToken): String? = when (tok.quoteStyle) {
        GradleStringQuoteStyle.SINGLE -> "'"
        GradleStringQuoteStyle.DOUBLE -> "\""
        GradleStringQuoteStyle.TRIPLE_SINGLE -> "'''"
        GradleStringQuoteStyle.TRIPLE_DOUBLE -> "\"\"\""
        null -> null
    }

    internal fun rawStringInnerOrNull(tok: GradleDslToken): String? {
        if (tok.kind != GradleDslTokenKind.STRING) return null
        val delim = stringDelimiter(tok) ?: return null
        if (tok.text.length < delim.length * 2 || !tok.text.startsWith(delim) || !tok.text.endsWith(delim)) return null
        return tok.text.substring(delim.length, tok.text.length - delim.length)
    }

    internal fun extractPluginId(stmt: GradleDslStatement, dialect: GradleDslDialect): String? {
        if (stmt.callTarget != "id") return null
        val toks = stmt.tokens
        var i = 1
        if (i < toks.size && toks[i].kind == GradleDslTokenKind.LPAREN) i++
        if (i < toks.size && toks[i].kind == GradleDslTokenKind.STRING) {
            return toks[i].unquotedLiteralOrNull(dialect)
        }
        return null
    }

    internal fun hasFabricLoomPlugin(doc: GradleDslDocument?): Boolean {
        if (doc == null) return false
        val inPlugins = doc.statementsIn("plugins").any { extractPluginId(it, doc.dialect) == "fabric-loom" }
        if (inPlugins) return true
        return doc.calls(ownerChain = emptyList(), target = "apply").any { stmt ->
            stmt.mapEntries.any { it.key == "plugin" && it.valueLiteralOrNull == "fabric-loom" }
        }
    }

    fun parseProperties(projectDir: Path): Map<String, String> {
        val propsFile = projectDir.resolve("gradle.properties")
        if (!propsFile.isRegularFile()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (raw in propsFile.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            result[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return result
    }

    fun detectMappingMode(buildText: String?, isKotlinDsl: Boolean = false): MappingMode {
        if (buildText == null) return MappingMode.UNKNOWN
        val dialect = if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
        return detectMappingMode(GradleDslParser.parse(buildText, dialect))
    }

    internal fun detectMappingMode(doc: GradleDslDocument?): MappingMode {
        if (doc == null) return MappingMode.UNKNOWN
        var hasYarn = false
        var hasOfficial = false

        fun scanMappingTokens(tokens: List<GradleDslToken>) {
            for (i in tokens.indices) {
                val tok = tokens[i]
                when (tok.kind) {
                    GradleDslTokenKind.STRING -> {
                        val inner = rawStringInnerOrNull(tok) ?: continue
                        if (inner.startsWith("net.fabricmc:yarn:")) {
                            hasYarn = true
                        }
                    }
                    GradleDslTokenKind.IDENTIFIER -> {
                        val next = tokens.getOrNull(i + 1)
                        val afterNext = tokens.getOrNull(i + 2)
                        if (tok.text == "yarn" && next?.kind == GradleDslTokenKind.LPAREN &&
                            afterNext?.kind == GradleDslTokenKind.STRING
                        ) {
                            hasYarn = true
                        } else if (tok.text == "officialMojangMappings" &&
                            next?.kind == GradleDslTokenKind.LPAREN &&
                            afterNext?.kind == GradleDslTokenKind.RPAREN
                        ) {
                            hasOfficial = true
                        }
                    }
                    else -> Unit
                }
            }
        }

        for (stmt in doc.allStatements) {
            val depIdx = stmt.ownerChain.indexOf("dependencies")
            if (depIdx < 0) continue
            val isDirectMappingsCall = stmt.ownerChain.lastOrNull() == "dependencies" &&
                (stmt.callTarget == "mappings" || stmt.headName == "mappings")
            val isInsideMappingsBlock = stmt.ownerChain.indexOf("mappings") > depIdx
            if (isDirectMappingsCall || isInsideMappingsBlock) {
                scanMappingTokens(stmt.tokens)
            }
        }

        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    private fun extractExtraSourceDirs(doc: GradleDslDocument, javaRels: MutableSet<String>, resRels: MutableSet<String>) {
        fun addLiterals(tokens: List<GradleDslToken>, target: MutableSet<String>) {
            for (tok in tokens) {
                if (tok.kind != GradleDslTokenKind.STRING) continue
                val rel = tok.unquotedLiteralOrNull(doc.dialect)?.trim() ?: continue
                if (rel.isNotEmpty()) target.add(rel)
            }
        }

        for (stmt in doc.allStatements) {
            val toks = stmt.tokens
            // Form 1: sourceSets.main.(java|resources).srcDirs += 'dir' / ['dir1', 'dir2']
            val plusEqIdx = toks.indexOfFirst { it.kind == GradleDslTokenKind.COMPOUND_ASSIGN && it.text == "+=" }
            if (plusEqIdx > 0) {
                val lhs = toks.subList(0, plusEqIdx).joinToString("") { it.text }
                val target = when (lhs) {
                    "sourceSets.main.java.srcDirs" -> javaRels
                    "sourceSets.main.resources.srcDirs" -> resRels
                    "srcDirs" -> when (stmt.ownerChain.takeLast(3)) {
                        listOf("sourceSets", "main", "java") -> javaRels
                        listOf("sourceSets", "main", "resources") -> resRels
                        else -> null
                    }
                    else -> null
                }
                if (target != null) {
                    addLiterals(toks.subList(plusEqIdx + 1, toks.size), target)
                }
                continue
            }
            // Form 2: sourceSets { main { java { srcDir('...') / srcDirs('...') } } }
            val chainTail = stmt.ownerChain.takeLast(3)
            val blockTarget = when (chainTail) {
                listOf("sourceSets", "main", "java") -> javaRels
                listOf("sourceSets", "main", "resources") -> resRels
                else -> null
            }
            if (blockTarget != null && stmt.callTarget in setOf("srcDir", "srcDirs")) {
                addLiterals(toks.drop(1), blockTarget)
            }
        }
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val groovyBuild = root.resolve("build.gradle")
        val ktsBuild = root.resolve("build.gradle.kts")
        val isKotlinDsl = !groovyBuild.isRegularFile() && ktsBuild.isRegularFile()
        val buildText = when {
            groovyBuild.isRegularFile() -> groovyBuild.readText()
            ktsBuild.isRegularFile() -> ktsBuild.readText()
            else -> null
        }
        val dialect = if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
        val buildDoc = buildText?.let { GradleDslParser.parse(it, dialect) }

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (buildDoc != null) {
            extractExtraSourceDirs(buildDoc, javaRels, resRels)
        }

        val existingJava = javaRels.map { root.resolve(it) }.filter { it.isDirectory() }
        val existingRes = resRels.map { root.resolve(it) }.filter { it.isDirectory() }
        val javaRoots = existingJava.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = existingRes.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val fabricModJson = resRoots.map { it.resolve("fabric.mod.json") }.firstOrNull { it.isRegularFile() }
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()

        if (fabricModJson != null) {
            val obj = runCatching { Json.parseToJsonElement(fabricModJson.readText()).jsonObject }.getOrNull()
            modId = obj?.get("id")?.jsonPrimitive?.content
            val mixinArray = obj?.get("mixins") as? JsonArray
            if (mixinArray != null) {
                for (el in mixinArray) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> el.content to "*"
                        is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: continue) to
                            (el["environment"]?.jsonPrimitive?.content ?: "*")
                        else -> continue
                    }
                    val cfgPath = resRoots.map { it.resolve(cfgName) }.firstOrNull { it.isRegularFile() }
                    val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(p.readText()).jsonObject }.getOrNull() }
                    val pkg = cfgObj?.get("package")?.jsonPrimitive?.content
                    val req = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true
                    val common = (cfgObj?.get("mixins") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    val client = (cfgObj?.get("client") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    val server = (cfgObj?.get("server") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    mixins.add(MixinDeclaration(cfgName, env, cfgPath, pkg, req, common, client, server))
                }
            }
        }

        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            fabricModJson = fabricModJson,
            modId = modId,
            mappingMode = detectMappingMode(buildDoc),
            mixinDeclarations = mixins,
            properties = parseProperties(root),
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
            buildDslDocument = buildDoc,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val hasBuild = root.resolve("build.gradle").isRegularFile() || root.resolve("build.gradle.kts").isRegularFile()
        if (!hasBuild) return false
        val info = inspect(root)
        return info.fabricModJson != null || hasFabricLoomPlugin(info.buildDslDocument)
    }
}
