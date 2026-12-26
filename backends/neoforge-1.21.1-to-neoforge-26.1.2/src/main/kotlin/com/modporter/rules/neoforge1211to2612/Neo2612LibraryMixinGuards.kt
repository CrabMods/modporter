package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.io.StringReader
import java.nio.file.Path
import java.util.Properties
import java.util.zip.ZipFile
import kotlin.io.path.*

/**
 * Generated mixins of a library port and their version guard in its consumers (rule modporter.library-mixin-guard.v1).
 *
 * A library without a mod of its own (FMLModType GAMELIBRARY, jar-in-jar of its consumers, such as Registrate) has no
 * mods.toml that could declare the configuration of the mixins its port generates. Its port ships the configuration as
 * `META-INF/modporter/<library>.mixins.json` and the manifest `META-INF/modporter/<library>.properties` (`library`,
 * `version`, `mixinConfiguration`); see [Neo2612GeneratedMixins.libraryManifest]. Each consuming mod's port declares a
 * copy under its own name, `<consumer>.<library>.modporter.mixins.json`, that names a generated consumer-unique
 * IMixinConfigPlugin (`com.modporter.generated.<consumer>.v2612.librarymixins.<library>.ModporterLibraryMixinGuard`) on
 * the line after `package`. When Mixin selects the configuration, the guard byte-compares the declared configuration
 * (without that line) with the configuration the FML-loaded library ships, and on a difference logs an ERROR naming both
 * versions and throws an Error (sponge-mixin 0.17.4 selectConfigs catches only Exception, which would drop the
 * configuration with a WARN). Consumers of the same library configuration declare identical mixin sets, which Mixin
 * applies once. Runtime proof: S:/modporter-2612/evidence/library-mixin-version-guard (guard-proof-r3-summary.json).
 */
internal object LibraryMixins {
    const val RULE = "modporter.library-mixin-guard.v1"
    const val ROOT = "META-INF/modporter"
    const val GUARD = "ModporterLibraryMixinGuard"
    private val name = Regex("[a-z][a-z0-9_]{1,63}")
    private val version = Regex("[A-Za-z0-9][A-Za-z0-9_.+-]{0,127}")

    fun manifest(library: String) = "$ROOT/$library.properties"
    fun configuration(library: String) = "$ROOT/$library.mixins.json"
    fun mixinPackage(library: String) = "com.modporter.generated.$library.v2612.mixin"
    fun consumerConfiguration(consumer: String, library: String) = "$consumer.$library.modporter.mixins.json"
    fun guardPackage(consumer: String, library: String) = "com.modporter.generated.$consumer.v2612.librarymixins.$library"

    fun manifestText(library: String, version: String): String {
        require(library.matches(name)) { "Library mixin owner is not a package segment: $library" }
        require(version.matches(this.version)) { "Library version cannot be named by the version guard: $version" }
        return "library=$library\nversion=$version\nmixinConfiguration=${configuration(library)}\n"
    }

    fun pluginLine(consumer: String, library: String) = "  \"plugin\": \"${guardPackage(consumer, library)}.$GUARD\",\n"

    /** The consumer's declaration: the library's generated configuration with the guard plugin on the line after `package`. */
    fun consumerText(library: String, text: String, consumer: String): String {
        val pkg = "  \"package\": \"${mixinPackage(library)}\",\n"
        val at = text.indexOf(pkg)
        require(at >= 0 && text.indexOf(pkg, at + 1) < 0 && !text.contains("\"plugin\"")) {
            "The generated mixin configuration of $library does not name its package exactly once, or already names a plugin"
        }
        return text.substring(0, at + pkg.length) + pluginLine(consumer, library) + text.substring(at + pkg.length)
    }

    fun guardSource(consumer: String, library: String, version: String): String {
        require(consumer.matches(name) && library.matches(name) && version.matches(this.version)) {
            "Library mixin guard identities must be literal: $consumer, $library, $version"
        }
        val template = requireNotNull(LibraryMixins::class.java.getResourceAsStream("/rules/neoforge1211to2612/LibraryMixinGuard.java.template")) {
            "Missing bundled LibraryMixinGuard.java.template"
        }.bufferedReader().use { it.readText() }
        return template.replace("@PACKAGE@", guardPackage(consumer, library)).replace("@CONSUMER@", consumer).replace("@LIBRARY@", library)
            .replace("@VERSION@", version).replace("@CONFIGURATION@", consumerConfiguration(consumer, library)).replace("@MANIFEST@", manifest(library))
    }

    /** A library's shipped generated mixins, read from its pinned port artifact. */
    data class Shipped(val sourceModule: String, val artifact: Path, val library: String, val version: String, val configuration: String)

    /** The library mixin manifests of [jar] (a pinned port artifact), checked against the generated layout. */
    fun shipped(sourceModule: String, jar: Path): List<Shipped> = ZipFile(jar.toFile()).use { zip ->
        val manifests = zip.entries().asSequence().map { it.name }.filter { it.startsWith("$ROOT/") && it.endsWith(".properties") }
            .filter { it.removePrefix("$ROOT/").removeSuffix(".properties").let { library -> library.matches(name) && !library.contains('/') } }
            .sorted().toList()
        manifests.map { entry ->
            val library = entry.removePrefix("$ROOT/").removeSuffix(".properties")
            val text = zip.getInputStream(zip.getEntry(entry)).use { it.readBytes().decodeToString() }
            val properties = Properties().apply { load(StringReader(text)) }
            val version = properties.getProperty("version").orEmpty()
            require(properties.getProperty("library") == library && properties.getProperty("mixinConfiguration") == configuration(library) &&
                properties.stringPropertyNames() == setOf("library", "version", "mixinConfiguration") && text == manifestText(library, version)) {
                "Library mixin manifest $entry of $sourceModule ($jar) is not a generated $RULE manifest"
            }
            val config = requireNotNull(zip.getEntry(configuration(library))) { "$sourceModule ($jar) ships $entry without ${configuration(library)}" }
            val toml = zip.getEntry("META-INF/neoforge.mods.toml")
            require(toml == null || !Regex("""(?m)^\s*\[\[mods]]""").containsMatchIn(zip.getInputStream(toml).use { it.readBytes().decodeToString() })) {
                "$sourceModule ($jar) declares a mod and a library mixin manifest; a mod declares its own mixins"
            }
            Shipped(sourceModule, jar, library, version, zip.getInputStream(config).use { it.readBytes().decodeToString() })
        }
    }
}

/**
 * The consumer side of [LibraryMixins]: for every pinned port candidate whose 1.21.1 module is on this project's resolved
 * source classpath and whose artifact ships a library mixin manifest, the mod's port declares the library's generated
 * configuration under its own name with its generated guard. Runs after the resources pass (same order), before provenance.
 */
class Neo2612LibraryMixinGuards(private val candidates: PortCandidateCatalog, private val target: PlatformCoordinate,
                                private val modules: () -> List<ResolvedSourceModule>) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 library mixin guards"
    override val order = 3
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    /** The generated mixins of the linked library ports, in source module order. */
    internal fun linked(): List<LibraryMixins.Shipped> {
        val keys = modules().map { it.key }.toSet()
        val shipped = candidates.verifyFor(target).filter { it.entry.sourceModules().any(keys::contains) }.sortedBy { it.entry.sourceModule }
            .flatMap { LibraryMixins.shipped(it.entry.sourceModule, it.artifact) }
        val duplicates = shipped.groupBy { it.library }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "Several linked library ports ship generated mixins for the same library: $duplicates" }
        return shipped
    }

    private fun process(project: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val notes = mutableListOf<ReportNote>()
        val edits = linkedMapOf<Path, String>()
        try {
            val libraries = linked()
            if (libraries.isEmpty()) return PassResult(name, emptyList())
            val module = GradleModLayout.modModule(project)
            val consumer = requireNotNull(Neo2612ModMetadata.modIdOrNull(module)) {
                "${libraries.joinToString { it.library }} ships generated library mixins, but this project has no mod of its own to declare them"
            }
            fun edit(file: Path, text: String, description: String) {
                val before = edits[file] ?: if (file.exists()) file.readText() else ""
                if (before == text) return
                edits[file] = text
                changes.removeAll { it.file == file }
                changes += Change(file, 1, description, before, text, Confidence.HIGH, LibraryMixins.RULE)
            }
            val toml = listOf("src/main/resources/META-INF/neoforge.mods.toml", "src/main/templates/META-INF/neoforge.mods.toml")
                .map { module.resolve(it) }.firstOrNull { it.isRegularFile() }
                ?: throw IllegalArgumentException("Library mixin guards need the mod's neoforge.mods.toml to declare their configurations")
            var declarations = toml.readText()
            for (library in libraries) {
                val configName = LibraryMixins.consumerConfiguration(consumer, library.library)
                val config = module.resolve("src/main/resources/$configName")
                val text = LibraryMixins.consumerText(library.library, library.configuration, consumer)
                require(!config.exists() || config.readText() == text) { "Library mixin configuration conflicts with an input file: $config" }
                edit(config, text, "Declare the generated mixins of ${library.library} ${library.version} under this mod's name, guarded")
                val pkg = LibraryMixins.guardPackage(consumer, library.library)
                val guard = module.resolve("src/main/java/${pkg.replace('.', '/')}/${LibraryMixins.GUARD}.java")
                val source = LibraryMixins.guardSource(consumer, library.library, library.version)
                require(!guard.exists() || guard.readText() == source) { "Library mixin guard conflicts with an input file: $guard" }
                edit(guard, source, "Generate the version guard of the ${library.library} mixin configuration")
                val entries = Regex("""(?m)^\s*config\s*=\s*["']([^"']+)["']""").findAll(declarations).map { it.groupValues[1] }.toList()
                if (configName !in entries) {
                    val newline = if (declarations.contains("\r\n")) "\r\n" else "\n"
                    val separator = if (declarations.isEmpty() || declarations.endsWith(newline)) "" else newline
                    declarations = "$declarations$separator$newline[[mixins]]$newline    config = \"$configName\"$newline"
                }
                notes += ReportNote("Library mixin guards", "`$configName` declares the generated mixin configuration `${LibraryMixins.configuration(library.library)}` " +
                    "of ${library.library} ${library.version} (${library.sourceModule}, ${library.artifact.fileName}); `$pkg.${LibraryMixins.GUARD}` refuses to " +
                    "start when the loaded ${library.library} ships another configuration, naming both versions (${LibraryMixins.RULE})")
            }
            edit(toml, declarations, "Declare the guarded library mixin configurations")
        } catch (failure: IllegalArgumentException) {
            errors += failure.message ?: "Cannot generate library mixin guards"
        }
        if (write && errors.isEmpty()) edits.forEach { (file, text) -> file.parent.createDirectories(); file.writeText(text) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, notes = if (errors.isEmpty()) notes else emptyList())
    }
}
