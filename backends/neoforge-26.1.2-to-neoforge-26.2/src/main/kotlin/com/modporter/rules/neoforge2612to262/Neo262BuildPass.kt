package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Migrates NeoForge 26.1.2 Gradle build files, properties, and literal mod metadata ranges
 * to NeoForge 26.2 (26.2.0.95, ModDevGradle 2.0.151, Java 25, Gradle 9.2.1).
 */
class Neo262BuildPass(private val context: MigrationContext) : ProjectScopedPass {
    override val name = "NeoForge 26.2 build"
    override val order = 0
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_PROPERTIES,
        RULE_BUILD_SCRIPT,
        RULE_MODS_TOML,
        RULE_WRAPPER_REFUSED,
        Neo262JeiDependencies.RULE,
        Neo262JeiDependencies.REFUSAL,
    )

    init {
        require(context.source.platform == Neo262Rules.SOURCE_PLATFORM && context.target.platform == Neo262Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(root: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()
        val errors = mutableListOf<String>()

        fun record(file: Path, before: String, after: String, desc: String, ruleId: String) {
            if (before == after) return
            edits[file] = after
            changes += Change(file, 1, desc, before, after, Confidence.HIGH, ruleId)
        }

        val modules = listOf(root, GradleModLayout.modModule(root)).distinct()
        if (modules.none { dir -> listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).isRegularFile() } }) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("No supported Gradle build script found under $root"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        for (dir in modules) {
            val props = dir.resolve("gradle.properties")
            val gradleScripts = Files.list(dir).use { entries ->
                entries
                    .filter { it.isRegularFile() && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts")) }
                    .sorted()
                    .toList()
            }
            val scripts = gradleScripts.associateWith { it.readText() }
            val original = if (props.isRegularFile()) props.readText() else ""
            val updated = migrateProperties(original)
            record(props, original, updated, "Update gradle.properties coordinates to NeoForge 26.2", RULE_PROPERTIES)
            val paired = Neo262JeiDependencies.migrate(dir, scripts, updated, refusals)
            record(props, updated, paired, "Retarget paired JEI APIs and development runtime to 26.2", Neo262JeiDependencies.RULE)
            for ((script, before) in scripts) {
                val after = migrateBuildScript(before, script.name.endsWith(".kts"))
                record(script, before, after, "Update Gradle plugin/version declarations to NeoForge 26.2", RULE_BUILD_SCRIPT)
            }

            val versionCatalog = dir.resolve("gradle/libs.versions.toml")
            if (versionCatalog.isRegularFile()) {
                val before = versionCatalog.readText()
                val after = migrateVersionCatalog(before)
                record(versionCatalog, before, after, "Update gradle/libs.versions.toml coordinates to NeoForge 26.2", RULE_BUILD_SCRIPT)
            }

            val wrapperProps = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (wrapperProps.isRegularFile()) {
                val before = wrapperProps.readText()
                val match = GRADLE_VERSION_IN_URL.find(before)
                if (match != null) {
                    val major = match.groupValues[1].toIntOrNull() ?: 0
                    if (major in 1..8) {
                        refusals += RuleRefusal(
                            RULE_WRAPPER_REFUSED,
                            wrapperProps,
                            1,
                            "Gradle ${match.groupValues[1]}.${match.groupValues[2]} is incompatible with NeoForge 26.2 (requires Gradle 9.x).",
                        )
                    }
                }
            }

            for (tomlRel in listOf(
                "src/main/resources/META-INF/neoforge.mods.toml",
                "src/main/templates/META-INF/neoforge.mods.toml",
            )) {
                val toml = dir.resolve(tomlRel)
                if (!toml.isRegularFile()) continue
                val before = toml.readText()
                val after = migrateModsToml(before)
                record(toml, before, after, "Update literal dependency ranges in neoforge.mods.toml to 26.2", RULE_MODS_TOML)
            }
        }

        if (write && errors.isEmpty() && refusals.isEmpty()) {
            for ((file, content) in edits) {
                file.parent?.let { Files.createDirectories(it) }
                file.writeText(content)
            }
        }
        return PassResult(name, changes, errors = errors, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    internal fun migrateProperties(text: String): String {
        val targetMc = context.target.coordinate.minecraft
        val targetNeo = context.target.loaderVersion ?: Neo262Rules.TARGET_NEO_VERSION
        val targetMcRange = context.target.minecraftRange ?: Neo262Rules.TARGET_MC_RANGE
        val targetNeoRange = context.target.loaderRange ?: Neo262Rules.TARGET_NEO_RANGE
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        val updated = lines.mapNotNull { line ->
            val match = PROP_LINE.matchEntire(line) ?: return@mapNotNull line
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

    internal fun migrateBuildScript(text: String, kotlinDsl: Boolean): String {
        val targetPlugin = context.target.buildPluginVersion ?: Neo262Rules.TARGET_MODDEV_VERSION
        val targetNeo = context.target.loaderVersion ?: Neo262Rules.TARGET_NEO_VERSION
        var out = text
        val moddevPattern = if (kotlinDsl) MODDEV_KTS else MODDEV_GROOVY
        out = moddevPattern.replace(out) { m ->
            val existing = m.groupValues[2]
            if (isOlderModDev(existing, targetPlugin)) "${m.groupValues[1]}$targetPlugin${m.groupValues[3]}" else m.value
        }
        out = NEO_VERSION_LITERAL.replace(out) { m ->
            "${m.groupValues[1]}$targetNeo${m.groupValues[3]}"
        }
        return out
    }

    internal fun migrateVersionCatalog(text: String): String {
        val targetMc = context.target.coordinate.minecraft
        val targetNeo = context.target.loaderVersion ?: Neo262Rules.TARGET_NEO_VERSION
        val targetPlugin = context.target.buildPluginVersion ?: Neo262Rules.TARGET_MODDEV_VERSION
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        val updated = lines.map { line ->
            val m = TOML_VERSION_ENTRY.matchEntire(line) ?: return@map line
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

    internal fun migrateModsToml(text: String): String {
        val targetMcRange = context.target.minecraftRange ?: Neo262Rules.TARGET_MC_RANGE
        val targetNeoRange = context.target.loaderRange ?: Neo262Rules.TARGET_NEO_RANGE
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        var currentDepModId: String? = null
        val updated = lines.map { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("[[") && trimmed.endsWith("]]")) {
                currentDepModId = null
            }
            val modIdMatch = TOML_MODID.matchEntire(trimmed)
            if (modIdMatch != null) {
                currentDepModId = modIdMatch.groupValues[1]
            }
            val rangeMatch = TOML_VERSION_RANGE.matchEntire(line)
            if (rangeMatch != null && !rangeMatch.groupValues[2].contains("${'$'}{")) {
                val value = rangeMatch.groupValues[2]
                when (currentDepModId) {
                    "minecraft" -> if (value.contains("26.1")) {
                        "${rangeMatch.groupValues[1]}$targetMcRange${rangeMatch.groupValues[3]}"
                    } else line
                    "neoforge" -> if (value.contains("26.1")) {
                        "${rangeMatch.groupValues[1]}$targetNeoRange${rangeMatch.groupValues[3]}"
                    } else line
                    else -> line
                }
            } else line
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    private fun isOlderModDev(current: String, target: String): Boolean {
        val c = current.split('.').map { it.toIntOrNull() ?: return false }
        val t = target.split('.').map { it.toIntOrNull() ?: return false }
        for (i in 0 until maxOf(c.size, t.size)) {
            val cv = c.getOrElse(i) { 0 }
            val tv = t.getOrElse(i) { 0 }
            if (cv != tv) return cv < tv
        }
        return false
    }

    companion object {
        const val RULE_PROPERTIES = "neo262-gradle-properties"
        const val RULE_BUILD_SCRIPT = "neo262-build-script"
        const val RULE_MODS_TOML = "neo262-mods-toml"
        const val RULE_WRAPPER_REFUSED = "neo262-gradle-wrapper-unsupported"

        private val PROP_LINE = Regex("""^(\s*)([A-Za-z0-9_.]+)(\s*=\s*)(.*?)\s*$""")
        private val MODDEV_GROOVY = Regex("""(id\s+['"]net\.neoforged\.moddev(?:\.repositories)?['"]\s+version\s+['"])([0-9]+\.[0-9]+\.[0-9]+)(['"])""")
        private val MODDEV_KTS = Regex("""(id\s*\(\s*"net\.neoforged\.moddev(?:\.repositories)?"\s*\)\s*version\s*\(\s*")([0-9]+\.[0-9]+\.[0-9]+)("\s*\))""")
        private val NEO_VERSION_LITERAL = Regex("""((?:version\s*=\s*|neoForge\s*\{\s*version\s*=\s*)['"])(26\.1\.2\.[0-9]+(?:-[A-Za-z0-9._-]+)?)(['"])""")
        private val GRADLE_VERSION_IN_URL = Regex("""gradle-([0-9]+)\.([0-9]+)(?:\.[0-9]+)?-(?:bin|all)\.zip""")
        private val TOML_MODID = Regex("""^modId\s*=\s*["']([a-zA-Z0-9_.-]+)["']""")
        private val TOML_VERSION_RANGE = Regex("""^(\s*versionRange\s*=\s*["'])([^"']*)(["'].*)$""")
        private val TOML_VERSION_ENTRY = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*["'])([^"']+)(["'].*)$""")
    }
}
