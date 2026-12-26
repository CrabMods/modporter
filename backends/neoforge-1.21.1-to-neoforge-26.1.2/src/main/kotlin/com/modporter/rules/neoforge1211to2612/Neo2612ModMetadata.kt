package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*

import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * The owning mod id of a migrated module, used to name generated support packages
 * (`com.modporter.generated.<modid>.v2612`). In order: `mod_id`/`modid` in the module's gradle.properties, then in
 * each enclosing directory up to the Gradle build root (a multi-project build such as WorldEdit keeps them at the
 * root), then the single literal `[[mods]] modId` of the module's neoforge.mods.toml. A property and a literal
 * mods.toml id that disagree fail closed. A template alone is never evidence.
 * Without a property, a matching processed main descriptor can supply the id.
 */
internal object Neo2612ModMetadata {
    private val literal = Regex("[a-z][a-z0-9_]{1,63}")

    fun modIdOrNull(project: Path): String? {
        val fromProperties = propertyModId(project.toAbsolutePath().normalize())
        val fromToml = tomlModId(project)
        require(fromProperties == null || fromToml == null || fromProperties == fromToml) {
            "Mod id differs between gradle.properties ($fromProperties) and neoforge.mods.toml ($fromToml)"
        }
        return (fromProperties ?: fromToml)?.also { require(it.matches(literal)) { "Mod id is not a literal mod id: $it" } }
    }

    /**
     * The owner of generated support packages: the mod id, or for a library without one (Registrate's main source
     * set declares no mod) its Gradle `rootProject.name`, lower-cased to a Java package segment. Only package names
     * use this; registry namespaces still need [modIdOrNull].
     */
    fun supportOwner(project: Path): String? = modIdOrNull(project) ?: rootProjectName(project.toAbsolutePath().normalize())

    /**
     * The mod that owns the registry [namespace] in [project]: the project's literal mod id (main source set) when it is
     * that namespace; for a project without a literal mod id (a library such as Registrate, whose main source set declares
     * no mod), the single source set other than main whose own `src/<set>/resources/META-INF/neoforge.mods.toml` declares
     * exactly one literal `[[mods]] modId` equal to the namespace (the library's test mod). Null when no mod of the project
     * provably owns it.
     */
    fun namespaceOwner(project: Path, namespace: String): Neo2612GeneratedMixins.Owner? {
        val mod = modIdOrNull(project)
        if (mod != null) return if (mod == namespace) Neo2612GeneratedMixins.Owner("main", mod) else null
        val src = project.resolve("src")
        if (!java.nio.file.Files.isDirectory(src)) return null
        val sets = java.nio.file.Files.list(src).use { it.toList() }.map { it.fileName.toString() }.filter { it != "main" }.sorted()
        return sets.filter { tomlModId(project, it) == namespace }.singleOrNull()?.let { Neo2612GeneratedMixins.Owner(it, namespace) }
    }

    /**
     * The mod a source set other than main declares in its own `src/<set>/resources/META-INF/neoforge.mods.toml` (exactly
     * one literal `[[mods]] modId`, a library's test mod), or null.
     */
    fun sourceSetOwner(project: Path, sourceSet: String): Neo2612GeneratedMixins.Owner? =
        if (sourceSet == "main") null else tomlModId(project, sourceSet)?.let { Neo2612GeneratedMixins.Owner(sourceSet, it) }

    private fun rootProjectName(module: Path): String? {
        var directory: Path? = module
        while (directory != null) {
            val settings = listOf("settings.gradle", "settings.gradle.kts").map { directory!!.resolve(it) }.firstOrNull { it.isRegularFile() }
            if (settings != null) {
                val name = Regex("""(?m)^\s*rootProject\.name\s*=\s*['"]([^'"]+)['"]""").find(settings.readText())?.groupValues?.get(1) ?: return null
                return name.lowercase().replace(Regex("[^a-z0-9_]"), "_").takeIf { it.matches(literal) }
            }
            directory = directory.parent
        }
        return null
    }

    private fun propertyModId(module: Path): String? {
        var directory: Path? = module
        while (directory != null) {
            val file = directory.resolve("gradle.properties")
            if (file.isRegularFile()) {
                val properties = Properties().apply { file.inputStream().use { load(it) } }
                (properties.getProperty("mod_id") ?: properties.getProperty("modid"))?.trim()?.let { return it }
            }
            if (listOf("settings.gradle", "settings.gradle.kts").any { directory!!.resolve(it).exists() }) return null
            directory = directory.parent
        }
        return null
    }

    internal fun processedDescriptor(module: Path, expectedTemplateId: String? = null): String? {
        val leaf = module.toAbsolutePath().normalize()
        val root = generateSequence(leaf) { it.parent }.take(3).firstOrNull { dir ->
            dir.resolve("settings.gradle").isRegularFile() || dir.resolve("settings.gradle.kts").isRegularFile()
        } ?: leaf
        val evidence = root.resolve(".modporter/source-sdk/processed-mod.json")
        if (!evidence.isRegularFile(java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null
        val binding = Json.parseToJsonElement(evidence.readText()).jsonObject
        val recordedModule = binding["module"]?.jsonPrimitive?.contentOrNull ?: return null
        if (Path.of(recordedModule).toAbsolutePath().normalize() != leaf) return null
        val recordedTemplate = binding["template"]?.jsonPrimitive?.contentOrNull ?: return null
        if (expectedTemplateId != null && descriptorId(recordedTemplate) != expectedTemplateId) return null
        return binding["result"]?.jsonPrimitive?.contentOrNull
    }

    private fun tomlModId(module: Path, sourceSet: String = "main"): String? {
        val toml = module.resolve("src/$sourceSet/resources/META-INF/neoforge.mods.toml")
        if (!toml.isRegularFile()) return null
        val text = toml.readText()
        val id = descriptorId(text) ?: return null
        if (id.matches(literal)) return id
        if (sourceSet != "main" || !id.matches(Regex("""\$\{[A-Za-z_][A-Za-z0-9_]*}"""))) return null
        val processed = processedDescriptor(module, expectedTemplateId = id) ?: return null
        return descriptorId(processed)?.takeIf { it.matches(literal) }
    }

    private fun descriptorId(source: String): String? {
        val text = source.replace("\r\n", "\n")
        // A TOML table header may carry a trailing comment (`[[mods]] #mandatory`, the NeoForge MDK template).
        val blocks = Regex("""(?m)^\s*\[\[mods]]\s*(#.*)?$""").findAll(text).map { header ->
            val rest = text.substring(header.range.last + 1)
            rest.substring(0, Regex("""(?m)^\s*\[""").find(rest)?.range?.first ?: rest.length)
        }.toList()
        val block = blocks.singleOrNull() ?: return null
        return Regex("""(?m)^\s*modId\s*=\s*"([^"]*)"""").findAll(block).singleOrNull()?.groupValues?.get(1)
    }
}
