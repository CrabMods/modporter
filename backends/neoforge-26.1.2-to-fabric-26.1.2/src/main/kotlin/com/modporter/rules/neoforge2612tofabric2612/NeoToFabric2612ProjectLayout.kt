package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Inspects a NeoForge 26.1.2 project layout: Gradle scripts, `gradle.properties`,
 * `META-INF/neoforge.mods.toml`, mixin configs, `META-INF/accesstransformer.cfg`,
 * NeoForge biome modifier JSONs, and source/resource roots.
 *
 * Strictly fail-closed: never invents default values for `modId`, `version`, or `license`.
 */
internal object NeoToFabric2612ProjectLayout {
    data class DependencyDecl(
        val modId: String,
        val type: String,
        val owner: String,
        val versionRange: String,
        val side: String,
    )

    data class NeoForgeModMetadata(
        val modId: String,
        val version: String,
        val displayName: String,
        val description: String,
        val authors: List<String>,
        val license: String,
        val modLoader: String,
        val logoFile: String?,
        val displayURL: String?,
        val issueTrackerURL: String?,
        val mixinConfigs: List<String>,
        val accessTransformers: List<String>,
        val dependencies: List<DependencyDecl>,
        val modsBlockCount: Int,
    )

    data class MixinDeclaration(
        val configName: String,
        val configPath: Path,
        val packageName: String,
        val document: JsonObject,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    )

    data class ProjectInfo(
        val root: Path,
        val buildFile: Path?,
        val isKotlinDsl: Boolean,
        val buildGradleText: String?,
        val appliedGradleFiles: List<Path>,
        val settingsFile: Path?,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val hasGeneratedResources: Boolean,
        val modsTomlFile: Path?,
        val metadata: NeoForgeModMetadata?,
        val modsTomlParseError: String?,
        val mixinDeclarations: List<MixinDeclaration>,
        val accessTransformerFiles: List<Path>,
        val biomeModifierFiles: List<Path>,
        val properties: Map<String, String>,
    ) {
        val primaryJavaRoot: Path get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")
        val primaryResourceRoot: Path get() = root.resolve("src/main/resources")

        val allJavaFiles: List<Path> by lazy {
            javaRoots.filter { it.isDirectory() }
                .flatMap { dir ->
                    Files.walk(dir).use { s ->
                        s.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }
                            .toList()
                    }
                }
                .distinctBy { it.toAbsolutePath().normalize() }
                .sortedBy { it.toString() }
        }
    }

    private val SRC_DIR_RX = Regex("""(java|resources)\.srcDirs?\b\s*(?:=\s*)?\(?\s*\[?\s*((?:['"][^'"]+['"]\s*,\s*)*['"][^'"]+['"])""")
    private val SOURCE_LITERAL = Regex("""['"]([^'"]+)['"]""")
    private val AT_FILE_RX = Regex("""accessTransformers\.from\s*\(\s*file\s*\(\s*['"]([^'"]+)['"]\s*\)\s*\)""")
    private val APPLY_FROM_RX = Regex("""apply\s+from\s*:\s*['"]([^'"]+\.gradle(?:\.kts)?)['"]""")

    fun parseProperties(root: Path): Map<String, String> {
        val f = OwnedProject(root).checkFile(root.resolve("gradle.properties"))
        if (!f.isRegularFile()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (raw in f.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            out[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return out
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        return try {
            inspectOwned(root, OwnedProject(root))
        } catch (error: Exception) {
            val reason = if (error is LayoutError) error.message else "Unsafe, unreadable or malformed project path or metadata"
            ProjectInfo(
                root, null, false, null, emptyList(), null, emptyList(), emptyList(),
                false, null, null, reason, emptyList(), emptyList(), emptyList(), emptyMap(),
            )
        }
    }

    private class LayoutError(message: String) : IllegalArgumentException(message)

    private fun inspectOwned(root: Path, project: OwnedProject): ProjectInfo {
        fun local(name: String) = project.resolve(root, name)
        project.checkFile(local("gradle/wrapper/gradle-wrapper.properties"))
        val buildGroovy = project.checkFile(local("build.gradle"))
        val buildKts = project.checkFile(local("build.gradle.kts"))
        val buildFile = when {
            buildGroovy.isRegularFile() -> buildGroovy
            buildKts.isRegularFile() -> buildKts
            else -> null
        }
        val isKotlinDsl = buildFile?.fileName?.toString() == "build.gradle.kts"
        val buildText = buildFile?.readText()
        val settingsFile = listOf("settings.gradle", "settings.gradle.kts")
            .map { project.checkFile(local(it)) }
            .firstOrNull { it.isRegularFile() }

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        val hasGenerated = local("src/main/generated").isDirectory() || local("src/generated/resources").isDirectory()
        for (name in listOf("src/main/generated", "src/generated/resources", "src/main/templates")) {
            if (local(name).isDirectory()) resRels.add(name)
        }
        val appliedGradleFiles = mutableListOf<Path>()
        val buildDialect = if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
        val uncommentedBuildText = buildText?.let { GradleDslParser.maskCode(it, buildDialect, maskStrings = false) }
        if (uncommentedBuildText != null) {
            for (m in APPLY_FROM_RX.findAll(uncommentedBuildText)) {
                val rel = m.groupValues[1].trim()
                val f = project.checkFile(local(rel))
                if (f.isRegularFile()) appliedGradleFiles.add(f)
            }
            for (m in SRC_DIR_RX.findAll(uncommentedBuildText)) {
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                for (literal in SOURCE_LITERAL.findAll(m.groupValues[2])) target.add(literal.groupValues[1])
            }
        }
        fun roots(names: Set<String>): List<Path> = names.map { project.checkedTree(local(it)) }
            .filter { it.isDirectory() }.ifEmpty { listOf(local(names.first())) }
        val javaRoots = roots(javaRels)
        val resRoots = roots(resRels)

        fun resources(name: String) = resRoots.map { project.checkFile(project.resolve(it, name)) }
            .filter { it.isRegularFile() }
        fun requiredResource(name: String, kind: String): Path = resources(name).singleOrNull()
            ?: throw LayoutError("Missing or ambiguous $kind resource")

        val props = parseProperties(root)
        val descriptors = resources("META-INF/neoforge.mods.toml")
        require(descriptors.size <= 1)
        val modsToml = descriptors.singleOrNull()
        var metadata: NeoForgeModMetadata? = null
        var parseError: String? = null
        val mixins = mutableListOf<MixinDeclaration>()

        if (modsToml != null) {
            val parsed = runCatching { parseNeoForgeModsToml(modsToml.readText(), props) }
            if (parsed.isFailure) {
                parseError = (parsed.exceptionOrNull() as? LayoutError)?.message ?: "Invalid META-INF/neoforge.mods.toml"
            } else {
                metadata = parsed.getOrThrow()
                metadata.logoFile?.let { name -> resRoots.forEach { project.resolve(it, name) } }
                for (cfgName in metadata.mixinConfigs) {
                    val cfgPath = requiredResource(cfgName, "Mixin config")
                    mixins.add(readMixin(cfgName, cfgPath, props))
                }
            }
        }

        val atFiles = linkedSetOf<Path>()
        for (rel in metadata?.accessTransformers.orEmpty()) {
            atFiles.add(requiredResource(rel, "access transformer"))
        }
        if (uncommentedBuildText != null) {
            for (m in AT_FILE_RX.findAll(uncommentedBuildText)) {
                val cand = project.checkFile(local(m.groupValues[1]))
                if (!cand.isRegularFile()) throw LayoutError("Missing Gradle access transformer")
                atFiles.add(cand)
            }
        }
        atFiles.addAll(resources("META-INF/accesstransformer.cfg"))

        val biomeMods = mutableListOf<Path>()
        for (resRoot in resRoots) {
            val dataDir = resRoot.resolve("data")
            if (!dataDir.isDirectory()) continue
            Files.walk(dataDir).use { stream ->
                stream.filter { p ->
                    p.isRegularFile() &&
                        p.fileName.toString().endsWith(".json") &&
                        p.toString().replace('\\', '/').contains("/neoforge/biome_modifier/")
                }.forEach { biomeMods.add(it.toAbsolutePath().normalize()) }
            }
        }

        return ProjectInfo(
            root = root,
            buildFile = buildFile,
            isKotlinDsl = isKotlinDsl,
            buildGradleText = buildText,
            appliedGradleFiles = appliedGradleFiles.distinct(),
            settingsFile = settingsFile,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            hasGeneratedResources = hasGenerated,
            modsTomlFile = modsToml,
            metadata = metadata,
            modsTomlParseError = parseError,
            mixinDeclarations = mixins,
            accessTransformerFiles = atFiles.toList(),
            biomeModifierFiles = biomeMods.distinct().sortedBy { it.toString() },
            properties = props,
        )
    }

    private fun readMixin(name: String, path: Path, props: Map<String, String>): MixinDeclaration {
        val rawText = try {
            path.readText()
        } catch (_: Exception) {
            throw LayoutError("Mixin config '$name': unreadable file or invalid UTF-8")
        }
        val obj = try {
            Json.parseToJsonElement(rawText).jsonObject
        } catch (_: Exception) {
            throw LayoutError("Mixin config '$name': malformed JSON object")
        }
        val unknownFields = obj.keys.filterNot { it in MIXIN_CONFIG_FIELDS }.sorted()
        if (unknownFields.isNotEmpty()) {
            throw LayoutError("Mixin config '$name': unsupported field(s): ${unknownFields.joinToString(", ")}")
        }
        val identifier = Regex("""[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*""")
        fun requireStringPrimitive(element: kotlinx.serialization.json.JsonElement?, field: String): String {
            val prim = element as? JsonPrimitive
                ?: throw LayoutError("Mixin config '$name': '$field' must be a JSON string")
            if (!prim.isString) throw LayoutError("Mixin config '$name': '$field' must be a JSON string")
            return prim.content
        }
        fun requireBooleanPrimitive(element: kotlinx.serialization.json.JsonElement, field: String): Boolean {
            val prim = element as? JsonPrimitive
                ?: throw LayoutError("Mixin config '$name': '$field' must be a JSON boolean")
            if (prim.isString) throw LayoutError("Mixin config '$name': '$field' must be a JSON boolean")
            return prim.booleanOrNull ?: throw LayoutError("Mixin config '$name': '$field' must be a JSON boolean")
        }
        fun requireIntPrimitive(element: kotlinx.serialization.json.JsonElement, field: String): Int {
            val prim = element as? JsonPrimitive
                ?: throw LayoutError("Mixin config '$name': '$field' must be a JSON integer")
            if (prim.isString) throw LayoutError("Mixin config '$name': '$field' must be a JSON integer")
            return prim.content.toIntOrNull()
                ?: throw LayoutError("Mixin config '$name': '$field' must be a JSON integer")
        }
        fun entries(key: String): List<String> {
            val raw = obj[key] ?: return emptyList()
            val list = raw as? JsonArray
                ?: throw LayoutError("Mixin config '$name': '$key' must be a JSON array")
            return list.map { elem ->
                val value = requireStringPrimitive(elem, "$key[]")
                if (!identifier.matches(value)) {
                    throw LayoutError("Mixin config '$name': invalid class entry '$value' in '$key'")
                }
                value
            }
        }

        val rawPkg = requireStringPrimitive(obj["package"], "package")
        val pkg = if ("\${" in rawPkg) {
            val resolved = resolvePropertyTemplate(rawPkg, props)
            if ("\${" in resolved) {
                throw LayoutError("Mixin config '$name': unresolved template placeholder in 'package': '$rawPkg'")
            }
            if (!identifier.matches(resolved)) {
                throw LayoutError("Mixin config '$name': invalid resolved 'package' '$resolved' from template '$rawPkg'")
            }
            resolved
        } else {
            if (!identifier.matches(rawPkg)) {
                throw LayoutError("Mixin config '$name': invalid 'package' identifier '$rawPkg'")
            }
            rawPkg
        }

        obj["target"]?.let { targetElem ->
            val targetVal = requireStringPrimitive(targetElem, "target")
            if (targetVal != "@env(DEFAULT)") {
                throw LayoutError(
                    "Mixin config '$name': unsupported 'target' value '$targetVal' (only '@env(DEFAULT)' is proven portable)",
                )
            }
        }

        val required = obj["required"]?.let { requireBooleanPrimitive(it, "required") } ?: true
        val common = entries("mixins")
        val client = entries("client")
        val server = entries("server")
        val names = common + client + server
        if (names.isEmpty()) {
            throw LayoutError("Mixin config '$name': declares no mixin classes in 'mixins', 'client', or 'server'")
        }
        if (names.size != names.distinct().size) {
            throw LayoutError("Mixin config '$name': declares duplicate mixin class entries")
        }

        obj["injectors"]?.let { rawInjectors ->
            val settings = rawInjectors as? JsonObject
                ?: throw LayoutError("Mixin config '$name': 'injectors' must be a JSON object")
            val badKeys = settings.keys.filterNot { it == "defaultRequire" }.sorted()
            if (badKeys.isNotEmpty()) {
                throw LayoutError("Mixin config '$name': unsupported 'injectors' field(s): ${badKeys.joinToString(", ")}")
            }
            settings["defaultRequire"]?.let { value ->
                val n = requireIntPrimitive(value, "injectors.defaultRequire")
                if (n !in setOf(0, 1)) {
                    throw LayoutError(
                        "Mixin config '$name': unsupported 'injectors.defaultRequire' value '$n' (only integer 0 or 1 is proven)",
                    )
                }
            }
        }

        for (key in listOf("compatibilityLevel", "refmap", "minVersion")) {
            obj[key]?.let {
                val value = requireStringPrimitive(it, key)
                if (value.isBlank()) {
                    throw LayoutError("Mixin config '$name': '$key' must be a non-blank string")
                }
            }
        }
        obj["verbose"]?.let { requireBooleanPrimitive(it, "verbose") }
        for (key in listOf("priority", "mixinPriority")) {
            obj[key]?.let { requireIntPrimitive(it, key) }
        }
        obj["overwrites"]?.let { rawOverwrites ->
            val overwrites = rawOverwrites as? JsonObject
                ?: throw LayoutError("Mixin config '$name': 'overwrites' must be a JSON object")
            overwrites.forEach { (key, value) ->
                if (key !in setOf("conformVisibility", "requireAnnotations")) {
                    throw LayoutError("Mixin config '$name': unsupported 'overwrites' field '$key'")
                }
                requireBooleanPrimitive(value, "overwrites.$key")
            }
        }
        return MixinDeclaration(name, path, pkg, obj, required, common, client, server)
    }

    private val MIXIN_CONFIG_FIELDS = setOf(
        "required", "minVersion", "compatibilityLevel", "package", "mixins", "client", "server",
        "refmap", "target", "injectors", "overwrites", "verbose", "priority", "mixinPriority",
    )

    fun isNeoForgeProject(projectDir: Path): Boolean {
        val info = inspect(projectDir)
        return info.modsTomlParseError != null || info.modsTomlFile != null || info.buildGradleText?.contains("net.neoforged.moddev") == true
    }

    fun resolvePropertyTemplate(raw: String, props: Map<String, String>): String {
        val rx = Regex("""\$\{\s*(?:project\.)?([A-Za-z0-9_.-]+)\s*\}""")
        return rx.replace(raw) { m ->
            val key = m.groupValues[1]
            props[key] ?: when (key) {
                "version", "file.jarVersion" -> props["version"] ?: props["mod_version"]
                else -> null
            } ?: m.value
        }
    }

    /**
     * Parses NeoForge `META-INF/neoforge.mods.toml` cleanly (handling single-line strings,
     * multi-line `'''...'''` and `"""..."""`, comments, `[[mods]]`, `[[mixins]]`,
     * `[[accessTransformers]]`, and `[[dependencies.<modId>]]`).
     */
    fun parseNeoForgeModsToml(text: String, props: Map<String, String>): NeoForgeModMetadata {
        val top = linkedMapOf<String, String>()
        val mods = mutableListOf<MutableMap<String, String>>()
        val mixins = mutableListOf<MutableMap<String, String>>()
        val ats = mutableListOf<MutableMap<String, String>>()
        val deps = mutableListOf<Pair<String, MutableMap<String, String>>>()

        var currentMap: MutableMap<String, String> = top
        val lines = text.split(Regex("""\r?\n"""))
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                i++
                continue
            }
            val headerCandidate = trimmed.substringBefore('#').trim()
            if (headerCandidate.startsWith("[[") && headerCandidate.endsWith("]]")) {
                val section = headerCandidate.removePrefix("[[").removeSuffix("]]").trim()
                val m = linkedMapOf<String, String>()
                when {
                    section == "mods" -> mods.add(m)
                    section == "mixins" -> mixins.add(m)
                    section == "accessTransformers" -> ats.add(m)
                    section.startsWith("dependencies.") -> deps.add(section.removePrefix("dependencies.").trim('"', '\'') to m)
                }
                currentMap = m
                i++
                continue
            }
            if (headerCandidate.startsWith("[") && headerCandidate.endsWith("]")) {
                // Other table section: isolate so keys don't pollute previous table
                currentMap = linkedMapOf()
                i++
                continue
            }
            val eq = trimmed.indexOf('=')
            if (eq <= 0) throw LayoutError("Malformed NeoForge metadata assignment")
            val key = trimmed.substring(0, eq).trim().trim('"', '\'')
            val rhs = trimmed.substring(eq + 1).trim()
            val value: String
            if (rhs.startsWith("'''") || rhs.startsWith("\"\"\"")) {
                val delim = rhs.substring(0, 3)
                val afterOpen = rhs.substring(3)
                val closeIdx = afterOpen.indexOf(delim)
                if (closeIdx >= 0) {
                    value = afterOpen.substring(0, closeIdx)
                } else {
                    val sb = StringBuilder()
                    if (afterOpen.isNotEmpty()) sb.appendLine(afterOpen)
                    i++
                    while (i < lines.size) {
                        val ln = lines[i]
                        val idx = ln.indexOf(delim)
                        if (idx >= 0) {
                            sb.append(ln.substring(0, idx))
                            break
                        }
                        sb.appendLine(ln)
                        i++
                    }
                    require(i < lines.size)
                    value = sb.toString().trim('\r', '\n')
                }
            } else {
                value = parseTomlScalar(rhs)
            }
            require(currentMap.put(key, value) == null) { "Duplicate TOML key" }
            i++
        }

        val firstMod = mods.firstOrNull().orEmpty()
        val rawModId = firstMod["modId"].orEmpty()
        val modId = resolvePropertyTemplate(rawModId, props).trim()
        val rawVersion = firstMod["version"].orEmpty().trim()
        val version = resolvePropertyTemplate(rawVersion, props).trim()
        val displayName = resolvePropertyTemplate(firstMod["displayName"].orEmpty(), props).trim()
        val description = resolvePropertyTemplate(firstMod["description"].orEmpty(), props).trim()
        val authorsRaw = resolvePropertyTemplate(firstMod["authors"].orEmpty(), props).trim()
        val authors = authorsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val license = resolvePropertyTemplate(top["license"].orEmpty(), props).trim()
        val modLoader = resolvePropertyTemplate(top["modLoader"].orEmpty(), props).trim()
        val logoFile = firstMod["logoFile"]?.let { resolvePropertyTemplate(it, props).trim() }?.takeIf { it.isNotEmpty() }
        val displayURL = firstMod["displayURL"]?.let { resolvePropertyTemplate(it, props).trim() }?.takeIf { it.isNotEmpty() }
        val issueTrackerURL = top["issueTrackerURL"]?.let { resolvePropertyTemplate(it, props).trim() }?.takeIf { it.isNotEmpty() }

        val mixinConfigs = mixins.map {
            if (it.keys != setOf("config")) throw LayoutError("Missing or unsupported Mixin config declaration")
            resolvePropertyTemplate(it.getValue("config"), props).trim().also { name -> require(name.isNotEmpty()) }
        }
        require(mixinConfigs.size == mixinConfigs.distinct().size)
        val atList = ats.map {
            require(it.keys == setOf("file"))
            resolvePropertyTemplate(it.getValue("file"), props).trim().also { name -> require(name.isNotEmpty()) }
        }
        val depList = deps.map { (owner, dm) ->
            val depModId = resolvePropertyTemplate(dm["modId"].orEmpty(), props).trim()
            if (depModId.isEmpty()) throw LayoutError("Missing dependency modId")
            val type = dm["type"]?.trim()?.lowercase()
            val mandatory = dm["mandatory"]?.trim()?.lowercase()
            if (type != null && mandatory != null || mandatory != null && mandatory !in setOf("true", "false")) {
                throw LayoutError("Ambiguous dependency type")
            }
            DependencyDecl(
                modId = depModId,
                type = type ?: if (mandatory == "false") "optional" else "required",
                owner = resolvePropertyTemplate(owner, props).trim(),
                versionRange = resolvePropertyTemplate(dm["versionRange"].orEmpty(), props).trim(),
                side = dm["side"]?.trim()?.uppercase() ?: "BOTH",
            )
        }

        return NeoForgeModMetadata(
            modId = modId,
            version = version,
            displayName = displayName,
            description = description,
            authors = authors,
            license = license,
            modLoader = modLoader,
            logoFile = logoFile,
            displayURL = displayURL,
            issueTrackerURL = issueTrackerURL,
            mixinConfigs = mixinConfigs,
            accessTransformers = atList,
            dependencies = depList,
            modsBlockCount = mods.size,
        )
    }

    private fun parseTomlScalar(rhs: String): String {
        val s = rhs.trim()
        if (s.startsWith("\"")) {
            val sb = StringBuilder()
            var i = 1
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    val n = s[++i]
                    when (n) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> throw LayoutError("Unsupported TOML escape")
                    }
                } else if (c == '"') {
                    break
                } else {
                    sb.append(c)
                }
                i++
            }
            require(i < s.length && s.substring(i + 1).trim().let { it.isEmpty() || it.startsWith("#") })
            return sb.toString()
        }
        if (s.startsWith("'")) {
            val end = s.indexOf('\'', 1)
            require(end >= 1 && s.substring(end + 1).trim().let { it.isEmpty() || it.startsWith("#") })
            return s.substring(1, end)
        }
        // Unquoted boolean/number: strip trailing comment
        return s.substringBefore('#').trim()
    }
}
