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
        Neo262DependencyRanges.REFUSAL,
        RULE_WRAPPER_REFUSED,
        Neo262JeiDependencies.RULE,
        Neo262JeiDependencies.REFUSAL,
    )

    init {
        require(context.source.platform == Neo262Rules.SOURCE_PLATFORM && context.target.platform == Neo262Rules.TARGET_PLATFORM)
    }

    private val coordinates = Neo262Coordinates(context)

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = Neo262Project(projectDir).single(false, ::plan)
    override fun apply(projectDir: Path) = Neo262Project(projectDir).single(true, ::plan)

    internal fun plan(root: Path, view: Neo262Project): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()

        fun record(file: Path, before: String, after: String, desc: String, ruleId: String) {
            if (before == after) return
            edits[file] = after
            changes += Change(file, 1, desc, "26.1.2 coordinates", "26.2 coordinates", Confidence.HIGH, ruleId)
        }

        val modules = listOf(root, GradleModLayout.modModule(root)).distinct()
        if (modules.none { dir -> listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).isRegularFile() } }) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("No supported Gradle build script found in project"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val scripts = modules.flatMap { dir ->
            Files.list(dir).use { entries ->
                entries.filter { it.isRegularFile() && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts")) }
                    .sorted().toList()
            }
        }.associateWith { GradleDslParser.parse(view.read(it), GradleDslDialect.fromFileName(it.name)) }
        for (dir in modules) {
            val props = dir.resolve("gradle.properties")
            val original = if (props.isRegularFile()) view.read(props) else ""
            val updated = coordinates.migrateProperties(original)
            record(props, original, updated, "Update gradle.properties coordinates to NeoForge 26.2", RULE_PROPERTIES)
            val paired = Neo262JeiDependencies.migrate(dir, scripts, updated, refusals)
            record(props, updated, paired, "Retarget paired JEI APIs and development runtime to 26.2", Neo262JeiDependencies.RULE)
            for ((script, document) in scripts) {
                if (script.parent != dir) continue
                val before = document.source
                val after = Neo262Scripts.migrate(script, document, context, refusals)
                record(script, before, after, "Update Gradle plugin/version declarations to NeoForge 26.2", RULE_BUILD_SCRIPT)
            }

            val versionCatalog = dir.resolve("gradle/libs.versions.toml")
            if (versionCatalog.isRegularFile()) {
                val before = view.read(versionCatalog)
                val after = coordinates.migrateVersionCatalog(before)
                record(versionCatalog, before, after, "Update gradle/libs.versions.toml coordinates to NeoForge 26.2", RULE_BUILD_SCRIPT)
            }

            val wrapperProps = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (wrapperProps.isRegularFile()) {
                val before = view.read(wrapperProps)
                val match = coordinates.wrapperVersion(before)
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
                val before = view.read(toml)
                val after = Neo262DependencyRanges.migrate(
                    toml, before, context.target.minecraftRange ?: Neo262Rules.TARGET_MC_RANGE,
                    context.target.loaderRange ?: Neo262Rules.TARGET_NEO_RANGE, refusals,
                )
                record(toml, before, after, "Update literal dependency ranges in neoforge.mods.toml to 26.2", RULE_MODS_TOML)
            }
        }

        view.stage(edits)
        return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    companion object {
        const val RULE_PROPERTIES = "neo262-gradle-properties"
        const val RULE_BUILD_SCRIPT = "neo262-build-script"
        const val RULE_MODS_TOML = "neo262-mods-toml"
        const val RULE_WRAPPER_REFUSED = "neo262-gradle-wrapper-unsupported"
    }
}
