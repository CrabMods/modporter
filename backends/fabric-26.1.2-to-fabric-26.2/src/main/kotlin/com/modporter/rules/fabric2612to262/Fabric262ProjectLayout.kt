package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.StagedProject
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

internal object Fabric262ProjectLayout {
    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    )

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val fabricModJson: Path?,
        val modId: String?,
        val mixinDeclarations: List<MixinDeclaration>,
        val properties: Map<String, String>,
        val buildGradleFile: Path?,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
    ) {
        val primaryJavaRoot: Path get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")
        val primaryResourceRoot: Path get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")
        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                buildList<Path> { collectJava(root, dir, this) }
            }.distinct().sorted()
    }

    private fun collectJava(root: Path, dir: Path, files: MutableList<Path>) {
        Files.list(StagedProject.owned(root, dir)).use { entries ->
            entries.forEach { entry ->
                StagedProject.checkEntry(entry)
                if (entry.isDirectory()) collectJava(root, entry, files)
                else if (entry.extension == "java") files.add(entry)
            }
        }
    }

    private val SOURCE_PATH = Regex(
        """\bsourceSets\.main\.(java|resources)\.srcDirs?\s*(?:\+=|=)?\s*(?:\(\s*)?(?:\[\s*)?((?:(?:file\s*\(\s*['"][^'"\r\n]+['"]\s*\)|['"][^'"\r\n]+['"])[ \t]*,?[ \t]*)+)(?:][ \t]*)?(?:\)[ \t]*)?(?=$|[;}\r\n])""",
        RegexOption.MULTILINE
    )
    private val QUOTED = Regex("""['"]([^'"]+)['"]""")

    private fun child(root: Path, base: Path, raw: String): Path {
        // Treat Windows roots, drive-relative paths, ADS, and separators identically on Unix.
        require(raw.isNotBlank() && raw == raw.trim() && !raw.startsWith('/') &&
            raw.none { it in "\\:\u0000$" } && raw.split('/').none {
                it == ".." || it == "." || it.endsWith(' ') || it.endsWith('.')
            }) { "Unsafe project-relative resource or source path" }
        val target = base.resolve(raw)
        require(target.startsWith(base) && target != base) { "Escaping project path" }
        return StagedProject.owned(root, target)
    }

    private fun sourceRoots(text: String, dialect: GradleDslDialect, java: MutableSet<String>, resources: MutableSet<String>) {
        val code = GradleDslParser.maskCode(text, dialect, maskStrings = true)
        val statements = GradleDslParser.maskCode(text, dialect, maskStrings = false)
        val declarations = SOURCE_PATH.findAll(statements).filter { code.startsWith("sourceSets", it.range.first) }.toList()
        for (use in Regex("""\bsrcDirs?\b""").findAll(code)) {
            require(declarations.any { use.range.first in it.range }) { "Opaque Gradle source root declaration" }
        }
        for (match in declarations) {
            val roots = if (match.groupValues[1] == "java") java else resources
            for (literal in QUOTED.findAll(match.groupValues[2])) roots.add(literal.groupValues[1])
        }
    }

    fun parseProperties(projectDir: Path): Map<String, String> {
        val f = child(projectDir, projectDir, "gradle.properties")
        if (!f.isRegularFile()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (raw in f.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            require(!line.endsWith('\\')) { "Opaque multiline Gradle property" }
            val eq = line.indexOfFirst { it == '=' || it == ':' || it.isWhitespace() }
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            require('\\' !in key) { "Opaque Gradle property key" }
            require(key !in out) { "Duplicate Gradle property" }
            out[key] = line.substring(eq).trim().removePrefix("=").removePrefix(":").trim()
        }
        return out
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val groovyFile = child(root, root, "build.gradle")
        val ktsFile = child(root, root, "build.gradle.kts")
        require(!groovyFile.isRegularFile() || !ktsFile.isRegularFile()) { "Ambiguous Gradle build files" }
        val buildFile = when {
            groovyFile.isRegularFile() -> groovyFile
            ktsFile.isRegularFile() -> ktsFile
            else -> null
        }
        val buildText = buildFile?.readText()
        val isKotlinDsl = buildFile?.fileName?.toString() == "build.gradle.kts"

        val javaRels = linkedSetOf("src/main/java", "src/client/java")
        val resRels = linkedSetOf("src/main/resources", "src/client/resources")
        if (buildText != null) {
            val dialect = GradleDslDialect.fromFileName(buildFile.fileName.toString())
            sourceRoots(buildText, dialect, javaRels, resRels)
        }
        val javaRoots = javaRels.map { child(root, root, it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { child(root, root, it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/resources")) }
        val descriptors = resRoots.map { child(root, it, "fabric.mod.json") }.filter { it.isRegularFile() }
        require(descriptors.size <= 1) { "Ambiguous fabric.mod.json source roots" }
        val fmj = descriptors.singleOrNull()
        child(root, root, "gradle/wrapper/gradle-wrapper.properties")
        for (dir in resRoots) {
            for (name in listOf("assets", "data", "pack.mcmeta")) child(root, dir, name)
        }
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        if (fmj != null) {
            val obj = try {
                Json.parseToJsonElement(fmj.readText()).jsonObject
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid fabric.mod.json")
            }
            modId = obj["id"]?.jsonPrimitive?.content
            val arr = obj["mixins"]
            if (arr != null) {
                require(arr is JsonArray) { "Expected a mixin configuration array" }
                for (el in arr) {
                    val config = (if (el is JsonObject) el["config"] else el) as? JsonPrimitive
                    require(config != null && config.isString) { "Invalid mixin config declaration" }
                    val cfgName = config.content
                    val env = (el as? JsonObject)?.get("environment")?.jsonPrimitive?.content ?: "*"
                    val configs = resRoots.map { child(root, it, cfgName) }.filter { it.isRegularFile() }
                    require(configs.size == 1) { "Missing or ambiguous mixin configuration" }
                    val cfgPath = configs.single()
                    val cfgObj = try {
                        Json.parseToJsonElement(cfgPath.readText()).jsonObject
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("Invalid mixin configuration JSON")
                    }
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            environment = env,
                            configPath = cfgPath,
                            packageName = cfgObj.get("package")?.jsonPrimitive?.content,
                            required = cfgObj.get("required")?.jsonPrimitive?.booleanOrNull ?: true,
                            commonMixins = (cfgObj.get("mixins") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            clientMixins = (cfgObj.get("client") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            serverMixins = (cfgObj.get("server") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                        )
                    )
                }
            }
        }
        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            fabricModJson = fmj,
            modId = modId,
            mixinDeclarations = mixins,
            properties = parseProperties(root),
            buildGradleFile = buildFile,
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val info = inspect(root)
        return info.buildGradleFile != null && (info.fabricModJson != null || info.buildGradleText?.contains("fabric-loom") == true)
    }
}
