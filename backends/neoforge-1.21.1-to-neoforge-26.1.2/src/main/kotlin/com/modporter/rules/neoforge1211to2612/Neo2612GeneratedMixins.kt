package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Generated mixins of a migrated project, shared by every family that needs an exact 26.1.2 hook no API provides.
 *
 * A family registers each generated mixin class with the 26.1.2 class it targets and that class's source sha256
 * (minecraft-patched-26.1.2.126-sources.jar). The API pass writes the classes under
 * `com.modporter.generated.<owner>.v2612.mixin`; the resources pass writes one `<modid>.modporter.mixins.json` and
 * declares it as its own `[[mixins]]` entry of the project's neoforge.mods.toml, leaving the project's own mixin
 * configurations untouched. The configuration uses the sponge-mixin 0.17.4 (NeoForge 26.1.2) compatibility level
 * JAVA_25, class version 69, which the 26.1.2 toolchain compiles the mixins to; Mixin and MixinExtras 0.5.5 are
 * NeoForge 26.1.2 runtime and compile dependencies, and the unobfuscated 26.1.2 names need no refmap.
 *
 * A mixin with an [Mixin.owner] in another source set (a library's own test mod, [Neo2612ModMetadata.namespaceOwner])
 * belongs to that mod: its class lives under `src/<set>/java` in `com.modporter.generated.<owner modid>.v2612.mixin`, and
 * its configuration `<owner modid>.modporter.mixins.json` under `src/<set>/resources` is declared by that source set's
 * own neoforge.mods.toml.
 *
 * A library port (no mod of its own) cannot declare its main configuration: it ships it as
 * `META-INF/modporter/<library>.mixins.json` with its manifest ([libraryManifest]), and every consuming mod's port declares
 * that configuration under its own name, guarded against another loaded library version ([Neo2612LibraryMixinGuards]).
 */
class Neo2612GeneratedMixins {
    enum class Side(val array: String) { COMMON("mixins"), CLIENT("client"), SERVER("server") }

    /** A mod of the project and the source set that declares it in its own `META-INF/neoforge.mods.toml`. */
    data class Owner(val sourceSet: String, val modId: String)

    /**
     * A generated mixin: its simple class name, Java source (with `@PACKAGE@` for the mixin package), target and evidence;
     * [owner] names the mod of another source set it belongs to (null: the project's main mod).
     */
    data class Mixin(val name: String, val source: String, val target: String, val targetSource: String, val targetSourceSha256: String,
        val side: Side = Side.COMMON, val family: String, val owner: Owner? = null, val loaderOnly: Boolean = false)

    private val registered = linkedMapOf<Path, LinkedHashMap<String, Mixin>>()
    private val retired = linkedMapOf<Path, LinkedHashMap<String, MutableSet<String>>>()

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    fun packageName(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.mixin"

    /** The mixin package of [owner]'s mod, or of the project's main mod when [owner] is null. */
    fun packageName(project: Path, owner: Owner?) =
        if (owner == null) packageName(project) else "com.modporter.generated.${owner.modId}.v2612.mixin"

    private fun mixinPackage(project: Path, mixin: Mixin): String =
        if (mixin.loaderOnly) "${packageName(project, mixin.owner)}.loader" else packageName(project, mixin.owner)

    private fun entryName(mixin: Mixin): String =
        if (mixin.loaderOnly) "loader.${mixin.name}" else mixin.name

    /** Registers [mixin] for [project] and returns its qualified class name. Registering the same class twice must agree. */
    fun register(project: Path, mixin: Mixin): String {
        require(Regex("[A-Z][A-Za-z0-9]*").matches(mixin.name)) { "Generated mixin class name is not a simple class name: ${mixin.name}" }
        require(mixin.owner == null || mixin.owner.sourceSet != "main") { "A generated mixin of the main source set has no separate owner: ${mixin.name}" }
        val mixins = registered.getOrPut(key(project)) { linkedMapOf() }
        val slot = (mixin.owner?.let { "${it.sourceSet}/" } ?: "") + entryName(mixin)
        val existing = mixins[slot]
        require(existing == null || existing == mixin) { "Generated mixin ${mixin.name} is registered twice with different contents" }
        mixins[slot] = mixin
        return "${mixinPackage(project, mixin)}.${mixin.name}"
    }

    fun registered(project: Path): List<Mixin> = registered[key(project)]?.values?.toList().orEmpty()

    /** Forgets the project's mixins; the API pass calls it before planning and when its Java edits are not applied. */
    fun reset(project: Path) {
        registered.remove(key(project))
        retired.remove(key(project))
    }

    fun retire(project: Path, configuration: String, member: String) {
        require(configuration.matches(Regex("[a-zA-Z0-9_.-]+\\.json"))) { "Invalid mixin configuration $configuration" }
        retired.getOrPut(key(project)) { linkedMapOf() }.getOrPut(configuration) { linkedSetOf() }.add(member)
    }

    internal fun retireMainRegistration(project: Path, qualifiedName: String, extraResourceRoots: List<Path> = emptyList()): Boolean {
        val resourceDirs = (listOfNotNull(
            project.resolve("src/main/resources"),
            project.parent?.resolve("common/src/main/resources")
        ) + extraResourceRoots).map { it.toAbsolutePath().normalize() }.distinct().filter { it.isDirectory() }
        if (resourceDirs.isEmpty()) return false
        var retiredEntry = false
        for (resources in resourceDirs) {
            for (configuration in resources.listDirectoryEntries("*.mixins.json").filter { it.isRegularFile() }.sorted()) {
                val model = Json.parseToJsonElement(configuration.readText()).jsonObject
                val pkg = model["package"]?.jsonPrimitive?.contentOrNull ?: continue
                if (!qualifiedName.startsWith("$pkg.")) continue
                val member = qualifiedName.removePrefix("$pkg.")
                if (Side.entries.any { side -> (model[side.array] as? JsonArray)?.contains(JsonPrimitive(member)) == true }) {
                    retire(project, configuration.name, member)
                    retiredEntry = true
                }
            }
        }
        return retiredEntry
    }

    internal fun activeMixinPackages(project: Path, extraResourceRoots: List<Path> = emptyList()): Set<String> {
        val resourceDirs = (listOfNotNull(
            project.resolve("src/main/resources"),
            project.parent?.resolve("common/src/main/resources")
        ) + extraResourceRoots).map { it.toAbsolutePath().normalize() }.distinct().filter { it.isDirectory() }
        val packages = linkedSetOf<String>()
        for (resources in resourceDirs) {
            for (configuration in resources.listDirectoryEntries("*.mixins.json").filter { it.isRegularFile() }.sorted()) {
                val model = Json.parseToJsonElement(configuration.readText()).jsonObject
                val pkg = model["package"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                packages += pkg
            }
        }
        return packages
    }

    fun retired(project: Path): Map<String, Set<String>> = retired[key(project)].orEmpty()

    /**
     * A library port (a project without a mod of its own, Registrate's main source set): no mods.toml can declare its
     * generated configuration, so it ships it as `META-INF/modporter/<library>.mixins.json` with the manifest
     * `META-INF/modporter/<library>.properties`, and each consuming mod's port declares it ([Neo2612LibraryMixinGuards]).
     */
    fun isLibrary(project: Path) = ClientContracts.isLibrary(project)

    fun configName(project: Path): String = configName(project, null)

    /**
     * The library manifest of a library port with generated mixins of its main source set: its name, the literal version
     * of the ported project and its generated configuration (modporter.library-mixin-guard.v1).
     */
    fun libraryManifest(project: Path): Pair<Path, String>? {
        if (!isLibrary(project) || !hasMain(project)) return null
        val library = requireNotNull(Neo2612ModMetadata.supportOwner(project))
        val module = com.modporter.core.pipeline.GradleModLayout.modModule(project)
        val version = requireNotNull(Neo2612Packaging.literalProjectVersion(module) ?: Neo2612Packaging.literalProjectVersion(project)) {
            "Generated library mixins need a literal project version for the consumers' version guard: $library"
        }
        return project.resolve("src/main/resources/${LibraryMixins.manifest(library)}") to LibraryMixins.manifestText(library, version)
    }

    private fun configName(project: Path, owner: Owner?): String {
        if (owner == null && isLibrary(project)) {
            return LibraryMixins.configuration(requireNotNull(Neo2612ModMetadata.supportOwner(project)))
        }
        val mod = owner?.modId ?: requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Generated mixins need a literal mod id to name their configuration"
        }
        val defaultName = "$mod.modporter.mixins.json"
        val existing = project.resolve("src/${owner?.sourceSet ?: "main"}/resources/$defaultName")
        if (existing.isRegularFile()) {
            val existingPkg = runCatching {
                (Json.parseToJsonElement(existing.readText()).jsonObject["package"] as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
            if (!existingPkg.isNullOrBlank() && existingPkg != packageName(project, owner) && "modporter" in existingPkg) {
                return "$mod.v2612.modporter.mixins.json"
            }
        }
        return defaultName
    }

    /** The generated mixin classes, written by the API pass with the other generated Java. */
    fun javaSources(project: Path): Map<Path, String> = registered(project).associate { mixin ->
        val pkg = mixinPackage(project, mixin)
        project.resolve("src/${mixin.owner?.sourceSet ?: "main"}/java/${pkg.replace('.', '/')}/${mixin.name}.java") to mixin.source.replace("@PACKAGE@", pkg)
    }

    /** The main mod's generated mixin configuration, written by the resources pass. */
    fun configuration(project: Path): Pair<Path, String>? = configuration(project, null)

    /** Whether the project's main mod has generated mixins of its own. */
    fun hasMain(project: Path): Boolean = registered(project).any { it.owner == null }

    /** A configuration of mixins owned by the mod of another source set, and the neoforge.mods.toml that must declare it. */
    data class OwnedConfiguration(val owner: Owner, val file: Path, val text: String, val toml: Path)

    fun ownedConfigurations(project: Path): List<OwnedConfiguration> =
        registered(project).mapNotNull { it.owner }.distinct().map { owner ->
            val (file, text) = requireNotNull(configuration(project, owner))
            OwnedConfiguration(owner, file, text, project.resolve("src/${owner.sourceSet}/resources/META-INF/neoforge.mods.toml"))
        }

    private fun configuration(project: Path, owner: Owner?): Pair<Path, String>? {
        val mixins = registered(project).filter { it.owner == owner }.ifEmpty { return null }
        fun array(side: Side) = mixins.filter { it.side == side }.joinToString(", ") { "\"${entryName(it)}\"" }
        val text = buildString {
            append("{\n")
            append("  \"required\": true,\n")
            append("  \"minVersion\": \"0.8\",\n")
            append("  \"package\": \"${packageName(project, owner)}\",\n")
            append("  \"compatibilityLevel\": \"JAVA_25\",\n")
            append("  \"mixins\": [${array(Side.COMMON)}],\n")
            append("  \"client\": [${array(Side.CLIENT)}],\n")
            append("  \"server\": [${array(Side.SERVER)}],\n")
            append("  \"injectors\": {\n    \"defaultRequire\": 1\n  }\n")
            append("}\n")
        }
        return project.resolve("src/${owner?.sourceSet ?: "main"}/resources/${configName(project, owner)}") to text
    }

    /** [toml] with a separate `[[mixins]]` entry for the generated configuration; an existing entry for it is kept. */
    fun declare(project: Path, toml: String): String = declare(project, toml, null)

    /** [toml] of [owner]'s mod (the main mod when null) with a separate `[[mixins]]` entry for its generated configuration. */
    fun declare(project: Path, toml: String, owner: Owner?): String {
        if (registered(project).none { it.owner == owner }) return toml
        require(owner != null || !isLibrary(project)) { "A library port's generated mixins are declared by its consumers, not by a mods.toml of its own" }
        val config = configName(project, owner)
        val entries = Regex("""(?m)^\s*config\s*=\s*["']([^"']+)["']""").findAll(toml).map { it.groupValues[1] }.toList()
        if (config in entries) return toml
        val newline = if (toml.contains("\r\n")) "\r\n" else "\n"
        val separator = if (toml.isEmpty() || toml.endsWith(newline)) "" else newline
        return "$toml$separator$newline[[mixins]]$newline    config = \"$config\"$newline"
    }

    fun notes(project: Path): List<ReportNote> = registered(project).map { mixin ->
        ReportNote("Generated mixins", "`${mixinPackage(project, mixin)}.${mixin.name}` (${mixin.family}) targets `${mixin.target}`, " +
            "26.1.2 source `${mixin.targetSource}` sha256 `${mixin.targetSourceSha256}`; declared in `${configName(project, mixin.owner)}`" +
            (mixin.owner?.let { " of the `${it.modId}` mod (src/${it.sourceSet})" }
                ?: if (isLibrary(project)) ", which this library ships with its manifest `${LibraryMixins.manifest(requireNotNull(Neo2612ModMetadata.supportOwner(project)))}` " +
                    "for each consuming mod's port to declare under its own name with a generated version guard (${LibraryMixins.RULE})" else ""))
    }
}
