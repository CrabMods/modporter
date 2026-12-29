package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTokenKind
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
 */
internal object Fabric1192ProjectLayout {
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
        val buildGradleFile: Path?,
        val buildGradleText: String?,
        val settingsGradleFile: Path?,
        val settingsGradleText: String?,
    ) {
        val primaryJavaRoot: Path
            get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")

        val clientJavaRoot: Path
            get() = javaRoots.firstOrNull { it.endsWith(Path.of("src", "client", "java")) } ?: primaryJavaRoot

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

        val allClientMixinFqns: Set<String>
            get() = mixinDeclarations.flatMap { it.clientFqns }.toSet()

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    fun parseProperties(projectDir: Path): Map<String, String> {
        val file = projectDir.resolve("gradle.properties")
        return if (file.isRegularFile()) Fabric1192Properties(file.readText()).effective else emptyMap()
    }

    private fun detectMappingMode(doc: GradleDslDocument?): MappingMode {
        val calls = doc?.calls(listOf("dependencies"), "mappings").orEmpty()
        val hasYarn = calls.any { call ->
            call.tokens.any { it.kind == GradleDslTokenKind.STRING && it.text.drop(1).startsWith("net.fabricmc:yarn:") }
        }
        val hasOfficial = calls.any { call -> call.qualifiedNames.any { it.name == "loom.officialMojangMappings" } }
        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val buildFile = listOf(root.resolve("build.gradle"), root.resolve("build.gradle.kts"))
            .firstOrNull { it.isRegularFile() }
        val buildText = buildFile?.readText()
        val settingsFile = listOf(root.resolve("settings.gradle"), root.resolve("settings.gradle.kts"))
            .firstOrNull { it.isRegularFile() }
        val settingsText = settingsFile?.readText()

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (root.resolve("src/client/java").isDirectory()) {
            javaRels.add("src/client/java")
        }
        if (root.resolve("src/client/resources").isDirectory()) {
            resRels.add("src/client/resources")
        }
        val doc = buildFile?.let {
            GradleDslParser.parse(requireNotNull(buildText), GradleDslDialect.fromFileName(it.fileName.toString()))
        }
        if (doc != null) {
            fun addSource(path: String, kind: String) {
                if (path.isBlank()) return
                when (kind) {
                    "java" -> javaRels.add(path)
                    "resources" -> resRels.add(path)
                }
            }
            for (stmt in doc.topLevelStatements) {
                val tokens = stmt.tokens
                val op = tokens.indexOfFirst { it.kind == GradleDslTokenKind.COMPOUND_ASSIGN && it.text == "+=" }
                if (op < 0) continue
                val target = tokens.take(op).joinToString("") { it.text }
                if (target !in setOf("sourceSets.main.java.srcDirs", "sourceSets.main.resources.srcDirs")) continue
                val kind = target.substringAfter("sourceSets.main.").substringBefore('.')
                val rhs = tokens.drop(op + 1)
                if (rhs.size != 1 && (rhs.firstOrNull()?.kind != GradleDslTokenKind.LBRACKET ||
                        rhs.lastOrNull()?.kind != GradleDslTokenKind.RBRACKET)) continue
                for (token in rhs) token.unquotedLiteralOrNull(doc.dialect)?.let { addSource(it, kind) }
            }
            val sourceSets = doc.blocks("sourceSets").flatMap { it.statements }
            for (owner in sourceSets + doc.topLevelStatements) {
                val block = owner.trailingBlock ?: continue
                val header = owner.tokens
                val name = block.name.removePrefix("sourceSets.")
                if (owner.ownerChain.isEmpty() && !block.name.startsWith("sourceSets.")) continue
                if (name != "main" && !(name in setOf("named", "getByName") &&
                        header.takeLast(3).let { it.size == 3 && it[0].kind == GradleDslTokenKind.LPAREN &&
                            it[1].unquotedLiteralOrNull(doc.dialect) == "main" && it[2].kind == GradleDslTokenKind.RPAREN })) continue
                for (call in block.statements) {
                    val target = call.callTarget ?: continue
                    if (target !in setOf("java.srcDir", "resources.srcDir")) continue
                    val arg = call.tokens.singleOrNull { it.span == call.callArgumentsSpan } ?: continue
                    arg.unquotedLiteralOrNull(doc.dialect)?.let { addSource(it, target.substringBefore('.')) }
                }
            }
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
            mappingMode = detectMappingMode(doc),
            mixinDeclarations = mixins,
            properties = parseProperties(root),
            buildGradleFile = buildFile,
            buildGradleText = buildText,
            settingsGradleFile = settingsFile,
            settingsGradleText = settingsText,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val hasBuild = root.resolve("build.gradle").isRegularFile() || root.resolve("build.gradle.kts").isRegularFile()
        if (!hasBuild) return false
        val info = inspect(root)
        return info.fabricModJson != null || (info.buildGradleText?.contains("fabric-loom") == true)
    }

    /**
     * Picks the shortest project package NOT inside any Mixin package declared by `*.mixins.json`
     * (Sponge Mixin throws `IllegalClassLoadError` if a non-Mixin class resides in a mixin package).
     */
    fun discoverSafeHelperPackage(
        root: Path,
        parsed: Map<Path, com.github.javaparser.ast.CompilationUnit>,
    ): String {
        val mixinPackages = inspect(root).mixinDeclarations
            .mapNotNull { it.packageName?.trim()?.takeIf { p -> p.isNotEmpty() } }
            .toSet()
        fun isInsideMixinPackage(pkg: String): Boolean =
            mixinPackages.any { mp -> pkg == mp || pkg.startsWith("$mp.") }
        val pkgs = parsed.values.mapNotNull { cu -> cu.packageDeclaration.map { it.nameAsString }.orElse(null) }
        if (pkgs.isEmpty()) return "com.modporter.generated"
        val safe = pkgs.filterNot(::isInsideMixinPackage)
        if (safe.isNotEmpty()) return safe.minByOrNull { it.length } ?: "com.modporter.generated"
        val shortest = pkgs.minByOrNull { it.length } ?: return "com.modporter.generated"
        val parent = shortest.substringBeforeLast('.', "")
        if (parent.isNotEmpty() && !isInsideMixinPackage(parent)) return parent
        return "com.modporter.generated"
    }
}
