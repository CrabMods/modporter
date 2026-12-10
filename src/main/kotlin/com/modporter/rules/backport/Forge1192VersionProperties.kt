package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.PassResult
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Narrow Forge→Forge version-property rule. It deliberately does not update
 * dependency pins, mod IDs, arbitrary mentions of 1.20.1, or unsupported mapping channels.
 */
internal object Forge1192VersionProperties : PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 version properties"
    override val order = 10
    override val migratesBuildRoot = true
    private val literal = Regex("""(?m)^([ \t]*)([A-Za-z][A-Za-z0-9_.-]*)([ \t]*=[ \t]*)([^\r\n]*?)([ \t]*)(?=\r?$)""")
    private val recognised = mapOf(
        "minecraft" to listOf("minecraft_version", "mc_version", "minecraftVersion", "mcversion"),
        "forge" to listOf("forge_version", "forgeVersion", "forgeversion"),
        "channel" to listOf("mapping_channel", "mcp_channel", "mappingChannel"),
        "mapping" to listOf("mapping_version", "mcp_mappings", "mappingVersion"),
        "minecraftRange" to listOf("minecraft_version_range", "minecraftVersionRange"),
        "forgeRange" to listOf("forge_version_range", "forgeVersionRange"),
        "loaderRange" to listOf("loader_version_range", "loaderVersionRange")
    )
    private val sourceVersion = "1.20.1"
    private val targetVersion = "1.19.2"
    private val targetForge = "43.5.0"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) = run(projectDir, false, precedingResults)

    private fun run(projectDir: Path, write: Boolean, prior: List<PassResult> = emptyList()): PassResult {
        val file = projectDir.resolve("gradle.properties")
        fun reject(reason: String) = PassResult(name, emptyList(), errors = listOf(reason))
        if (!file.exists(LinkOption.NOFOLLOW_LINKS)) return reject("No literal Forge version properties were found")
        if (!file.isRegularFile(LinkOption.NOFOLLOW_LINKS)) return reject("gradle.properties is not a regular file")
        val content = Forge1192HistoricalBuildDispatch.preview(file,prior)
        // Java properties permits escaped keys/line continuations/alternate delimiters.
        // Reject those when they could shadow one of the exact assignments we intend to rewrite.
        val suspicious = content.lineSequence().map(String::trim).filterNot {
            it.startsWith("#") || it.startsWith("!")
        }.any { it.substringBefore('=').contains('\\') || it.endsWith('\\') }
        if (suspicious || content.startsWith('\uFEFF')) return reject("Escaped or nonstandard properties are outside this audited rule")
        val all = literal.findAll(content).toList()
        val selected = recognised.mapValues { (_, names) -> all.filter { it.groupValues[2] in names } }
        val allKeys = recognised.values.flatten().joinToString("|", transform = Regex::escape)
        val alternate = Regex("""(?m)^[ \t]*(?:$allKeys)(?:[ \t]*:|[ \t]+(?![ \t]*=)[^ \t=\r\n]|[ \t]*\r?$)""")
        if (alternate.containsMatchIn(content)) return reject("Alternate Forge version property syntax requires explicit handling")
        if (selected.values.any { it.size > 1 }) return reject("Duplicate or ambiguous Forge version property")
        fun found(k: String) = selected.getValue(k).singleOrNull()
        fun value(k: String) = found(k)?.groupValues?.get(4)
        val minecraft = value("minecraft") ?: return reject("Missing exact source Minecraft property")
        val forge = value("forge") ?: return reject("Missing exact source Forge property")
        val mapping = value("mapping") ?: return reject("Missing exact Mojang mapping version")
        if (value("channel") != "official") return reject("Only exact official Mojang mappings are supported")
        val source = minecraft == sourceVersion && forge.matches(Regex("""47\.\d+\.\d+""")) && mapping == sourceVersion
        val target = minecraft == targetVersion && forge == targetForge && mapping == targetVersion
        if (!source && !target) return reject("Mixed or unsupported Forge, Minecraft or mapping provenance")
        val changes = mutableListOf<Change>()
        val replacements = linkedMapOf("minecraft" to targetVersion, "forge" to targetForge, "mapping" to targetVersion,
            "minecraftRange" to "[1.19.2]", "forgeRange" to "[43,)", "loaderRange" to "[43,)")
        val ranges = listOf("minecraftRange", "forgeRange", "loaderRange")
        if (ranges.any { key -> value(key)?.let { v ->
                if (target) v != replacements.getValue(key)
                // A source FML range may deliberately admit very old loader majors. Keep
                // this exact spelling scoped to the loader field after the exact source tuple
                // has been established; it is not a valid Forge dependency version range.
                else if (key == "loaderRange" && v == "[4,)") false
                else !v.matches(if (key == "minecraftRange") Regex("""[\[(]1\.20\.1(?:,[0-9A-Za-z.+-]*)?[\])]""")
                    else Regex("""[\[(]47(?:\.\d+){0,2}(?:,[0-9A-Za-z.+-]*)?[\])]"""))
            } == true
        }) return reject("A version range is incompatible with the exact source or target")
        if (target) return PassResult(name, emptyList())
        val edited = StringBuilder(content)
        val edits = replacements.mapNotNull { (role, replacement) ->
            val match = found(role) ?: return@mapNotNull null
            val old = match.groups[4] ?: return@mapNotNull null
            if (old.value == replacement) return@mapNotNull null
            changes += Change(file, content.take(old.range.first).count { it == '\n' } + 1,
                "Retarget the literal $role property", old.value, replacement, Confidence.HIGH, "forge1192-properties-$role")
            old.range to replacement
        }
        for ((location, value) in edits.sortedByDescending { it.first.first }) {
            edited.replace(location.first, location.last + 1, value)
        }
        if (write && changes.isNotEmpty()) file.writeText(edited.toString())
        return PassResult(name, changes)
    }
}
