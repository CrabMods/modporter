package com.modporter.rules.neoforge2612to262

import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** Version data in Java properties and TOML. Gradle statements are handled by Neo262Scripts. */
internal class Neo262Coordinates(private val context: MigrationContext) {
    private val propertyLine = Regex("""^(\s*)([A-Za-z0-9_.]+)(\s*=\s*)(.*?)\s*$""")
    private val distribution = Regex("""gradle-([0-9]+)\.([0-9]+)(?:\.[0-9]+)?-(?:bin|all)\.zip""")
    private val catalogEntry = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*["'])([^"']+)(["'].*)$""")

    fun wrapperVersion(properties: String) = distribution.find(properties)

    internal fun migrateProperties(text: String): String {
        val targetMc = context.target.coordinate.minecraft
        val targetNeo = context.target.loaderVersion ?: Neo262Rules.TARGET_NEO_VERSION
        val targetMcRange = context.target.minecraftRange ?: Neo262Rules.TARGET_MC_RANGE
        val targetNeoRange = context.target.loaderRange ?: Neo262Rules.TARGET_NEO_RANGE
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        val updated = lines.mapNotNull { line ->
            val match = propertyLine.matchEntire(line) ?: return@mapNotNull line
            val prefix = match.groupValues[1]
            val key = match.groupValues[2]
            val sep = match.groupValues[3]
            val value = match.groupValues[4]
            when (key) {
                "org.gradle.java.home" -> null
                "minecraft_version", "minecraftVersion", "mc_version", "mcVersion" ->
                    if (value.startsWith("26.1")) "$prefix$key$sep$targetMc" else line
                "minecraft_version_range", "minecraftVersionRange", "mc_version_range", "mcVersionRange",
                "minecraft_dependency", "minecraftDependency" ->
                    if (value.contains("26.1")) "$prefix$key$sep$targetMcRange" else line
                "neo_version", "neoVersion", "neoforge_version", "neoforgeVersion" ->
                    if (value.startsWith("26.1")) "$prefix$key$sep$targetNeo" else line
                "neo_version_range", "neoVersionRange", "neoforge_version_range", "neoforgeVersionRange",
                "neoforge_dependency", "neoforgeDependency", "neo_dependency", "neoDependency" ->
                    if (value.contains("26.1")) "$prefix$key$sep$targetNeoRange" else line
                else -> line
            }
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    internal fun migrateVersionCatalog(text: String): String {
        val targetMc = context.target.coordinate.minecraft
        val targetNeo = context.target.loaderVersion ?: Neo262Rules.TARGET_NEO_VERSION
        val targetPlugin = context.target.buildPluginVersion ?: Neo262Rules.TARGET_MODDEV_VERSION
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        val updated = lines.map { line ->
            val m = catalogEntry.matchEntire(line) ?: return@map line
            val prefix = m.groupValues[1]
            val key = m.groupValues[2]
            val sep = m.groupValues[3]
            val value = m.groupValues[4]
            val suffix = m.groupValues[5]
            when {
                key in setOf("minecraft", "minecraft_version", "minecraftVersion", "mc") && value.startsWith("26.1") ->
                    "$prefix$key$sep$targetMc$suffix"
                key in setOf("neoforge", "neo", "neo_version", "neoVersion", "neoforge_version") && value.startsWith("26.1") ->
                    "$prefix$key$sep$targetNeo$suffix"
                key in setOf("moddev", "moddevgradle", "moddev_version") && isOlderModDev(value, targetPlugin) ->
                    "$prefix$key$sep$targetPlugin$suffix"
                else -> line
            }
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    fun isOlderModDev(current: String, target: String): Boolean {
        val c = current.split('.').map { it.toIntOrNull() ?: return false }
        val t = target.split('.').map { it.toIntOrNull() ?: return false }
        for (i in 0 until maxOf(c.size, t.size)) {
            val cv = c.getOrElse(i) { 0 }
            val tv = t.getOrElse(i) { 0 }
            if (cv != tv) return cv < tv
        }
        return false
    }

    // The same CoreLib release has different getFontColor descriptors in the two Minecraft builds.
    fun hasPairedCoreLib(project: Path, view: Neo262Project): Boolean {
        val props = project.resolve("gradle.properties")
        val build = project.resolve(Neo262Scripts.GROOVY_BUILD)
        if (!props.isRegularFile() || !build.isRegularFile()) return false
        val properties = view.read(props).lines()
        fun version(key: String): String? {
            val assignment = Regex("""\s*$key(?=[\s=:]|$).*""")
            val line = properties.singleOrNull { assignment.matches(it) } ?: return null
            return if (line.substringBefore('=').trim() == key) line.substringAfter('=', "").trim() else null
        }
        // Analysis sees the source version, application may follow the Gradle build pass.
        if (version("corelib_version") != "2.1.12" ||
            version("minecraft_version") !in setOf(context.source.coordinate.minecraft, context.target.coordinate.minecraft)
        ) return false
        return Neo262Scripts.hasCoreLib(view.read(build))
    }
}
