package com.modporter.rules.fabric1192to1182

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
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
        val mappingMode: MappingMode,
        val mixinDeclarations: List<MixinDeclaration>,
        val properties: Map<String, String>,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
    ) {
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

    fun parseProperties(projectDir: Path, textProvider: (Path) -> String = { it.readText() }): Map<String, String> {
        val propsFile = Fabric1192ProjectFiles(projectDir).checked(projectDir.resolve("gradle.properties"))
        if (!propsFile.isRegularFile()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (raw in textProvider(propsFile).lineSequence()) {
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
        val dsl = Fabric1192GradleDsl.parse(buildText, isKotlinDsl)
        var hasYarn = false
        var hasOfficial = false
        val code = dsl.codeTokens
        for (depBlock in dsl.projectDependencyBlocks()) {
            for (stmtStart in dsl.directStatementStartsIn(depBlock)) {
                val stmtEnd = dsl.statementEndIdx(stmtStart)
                val stmt = code.subList(stmtStart, stmtEnd)
                if (stmt.isEmpty()) continue
                val first = stmt[0]
                if (first.kind == Fabric1192GradleDsl.Kind.IDENT && first.text in setOf("def", "val", "var")) continue
                for (k in stmt.indices) {
                    val tok = stmt[k]
                    if (tok.kind == Fabric1192GradleDsl.Kind.STRING && !tok.isMultilineString && tok.unquoted.startsWith("net.fabricmc:yarn:")) {
                        hasYarn = true
                    } else if (tok.kind == Fabric1192GradleDsl.Kind.IDENT && tok.text == "yarn" &&
                        k + 2 < stmt.size &&
                        stmt[k + 1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                        stmt[k + 2].kind == Fabric1192GradleDsl.Kind.STRING && !stmt[k + 2].isMultilineString
                    ) {
                        hasYarn = true
                    } else if (tok.kind == Fabric1192GradleDsl.Kind.IDENT && tok.text == "officialMojangMappings" &&
                        k + 2 < stmt.size &&
                        stmt[k + 1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                        stmt[k + 2].kind == Fabric1192GradleDsl.Kind.RPAREN
                    ) {
                        hasOfficial = true
                    }
                }
            }
        }
        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    fun inspect(projectDir: Path, textProvider: (Path) -> String = { it.readText() }): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val files = Fabric1192ProjectFiles(root)
        val groovyBuild = files.checked(root.resolve("build.gradle"))
        val ktsBuild = files.checked(root.resolve("build.gradle.kts"))
        files.checked(root.resolve("gradle/wrapper/gradle-wrapper.properties"))
        val isKotlinDsl = !groovyBuild.isRegularFile() && ktsBuild.isRegularFile()
        val buildText = when {
            groovyBuild.isRegularFile() -> textProvider(groovyBuild)
            ktsBuild.isRegularFile() -> textProvider(ktsBuild)
            else -> null
        }

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (buildText != null) {
            val dsl = Fabric1192GradleDsl.parse(buildText, isKotlinDsl)
            val code = dsl.codeTokens
            val hasSplitEnv = code.indices.any { i ->
                !dsl.isInsideExcludedBlock(i) &&
                    code[i].kind == Fabric1192GradleDsl.Kind.IDENT && code[i].text == "splitEnvironmentSourceSets" &&
                    i + 2 < code.size &&
                    code[i + 1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                    code[i + 2].kind == Fabric1192GradleDsl.Kind.RPAREN
            }
            if (hasSplitEnv) {
                javaRels.add("src/client/java")
                resRels.add("src/client/resources")
            }
            for ((i, token) in code.withIndex()) {
                if (token.kind != Fabric1192GradleDsl.Kind.IDENT ||
                    token.text !in setOf("srcDir", "srcDirs", "setSrcDirs") || dsl.isInsideExcludedBlock(i)) continue
                val build = if (isKotlinDsl) ktsBuild else groovyBuild
                val scope = code.getOrNull(i - 2)?.text.takeIf { code.getOrNull(i - 1)?.text == "." }
                    ?: dsl.enclosingChain(i).firstOrNull { it.headerName in setOf("java", "resources") }?.headerName
                val args = code.subList(i + 1, dsl.statementEndIdx(i))
                    .takeWhile { it.text != "}" && it.text != ";" }
                val literals = args.filter { it.kind == Fabric1192GradleDsl.Kind.STRING }
                if (literals.isEmpty() || args.withIndex().any { (index, tok) ->
                        tok.text == "+" && (index != 0 || args.getOrNull(1)?.text != "=")
                    } || args.any { it.kind != Fabric1192GradleDsl.Kind.STRING &&
                        it.kind != Fabric1192GradleDsl.Kind.NEWLINE &&
                        it.text !in setOf("+", "=", "[", "]", "(", ")", ",", "listOf", "file", "setOf") }) {
                    throw InvalidProjectInput(build, "Unproved Gradle source root expression")
                }
                for (lit in literals) {
                    val rel = lit.unquoted
                    if ('$' in rel || '\\' in rel || lit.isMultilineString) throw InvalidProjectInput(build, "Dynamic Gradle source root")
                    files.resolve(root, rel, build)
                    when (scope) {
                        "java" -> javaRels.add(rel)
                        "resources" -> resRels.add(rel)
                        else -> throw InvalidProjectInput(build, "Unproved Gradle source root owner")
                    }
                }
            }
        }

        val build = if (isKotlinDsl) ktsBuild else groovyBuild
        val existingJava = javaRels.map { files.resolve(root, it, build) }.filter { it.isDirectory() }
        val existingRes = resRels.map { files.resolve(root, it, build) }.filter { it.isDirectory() }
        (existingJava + existingRes).distinct().forEach(files::checkTree)
        val javaRoots = existingJava.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = existingRes.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val descriptors = resRoots.map { files.checked(it.resolve("fabric.mod.json")) }.distinct().filter { it.isRegularFile() }
        if (descriptors.size > 1) throw InvalidProjectInput(descriptors[1], "Ambiguous Fabric descriptors")
        val fabricModJson = descriptors.singleOrNull()
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()

        if (fabricModJson != null) {
            fun requiredObject(path: Path): JsonObject = try {
                Json.parseToJsonElement(textProvider(files.checked(path))).jsonObject
            } catch (e: Exception) {
                throw InvalidProjectInput(path, "Missing, unreadable or malformed required JSON object")
            }
            fun string(value: kotlinx.serialization.json.JsonElement?, path: Path): String =
                (value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
                    ?: throw InvalidProjectInput(path, "Expected a non-empty string in Mixin metadata")
            val obj = requiredObject(fabricModJson)
            modId = (obj["id"] as? JsonPrimitive)?.content
            if ("mixins" in obj) {
                val mixinArray = obj["mixins"] as? JsonArray
                    ?: throw InvalidProjectInput(fabricModJson, "Expected a mixins array")
                for (el in mixinArray) {
                    val cfgName = string(if (el is JsonObject) el["config"] else el, fabricModJson)
                    val env = (el as? JsonObject)?.get("environment")?.let { string(it, fabricModJson) } ?: "*"
                    if (env !in setOf("*", "client", "server")) throw InvalidProjectInput(fabricModJson, "Invalid Mixin environment")
                    val candidates = resRoots.map { files.resolve(it, cfgName, fabricModJson) }.distinct()
                    val matches = candidates.filter { it.isRegularFile() }
                    val cfgPath = matches.singleOrNull()
                        ?: throw InvalidProjectInput(candidates.first(), "Missing or ambiguous declared Mixin config")
                    val cfgObj = requiredObject(cfgPath)
                    if (cfgObj.keys.none { it in setOf("mixins", "client", "server", "plugin", "compatibilityLevel") }) {
                        throw InvalidProjectInput(cfgPath, "Missing Mixin configuration fields")
                    }
                    cfgObj["plugin"]?.let { string(it, cfgPath) }
                    val pkg = cfgObj["package"]?.let { string(it, cfgPath) }
                    cfgObj["compatibilityLevel"]?.let { string(it, cfgPath) }
                    val req = cfgObj["required"]?.let {
                        (it as? JsonPrimitive)?.takeUnless { v -> v.isString }?.booleanOrNull
                            ?: throw InvalidProjectInput(cfgPath, "Expected boolean Mixin required flag")
                    } ?: true
                    fun names(key: String): List<String> {
                        if (key !in cfgObj) return emptyList()
                        val entries = cfgObj[key] as? JsonArray
                            ?: throw InvalidProjectInput(cfgPath, "Expected Mixin class array")
                        return entries.map { string(it, cfgPath) }
                    }
                    val common = names("mixins")
                    val client = names("client")
                    val server = names("server")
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
            mappingMode = detectMappingMode(buildText, isKotlinDsl),
            mixinDeclarations = mixins,
            properties = parseProperties(root, textProvider),
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        return try {
            val info = inspect(root)
            info.buildGradleText != null && (info.fabricModJson != null || info.buildGradleText.contains("fabric-loom"))
        } catch (_: InvalidProjectInput) {
            // The selected route must report invalid metadata as a blocking pass, never a skip.
            true
        }
    }
}
