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

/** Audited declarative ForgeGradle/optional-library forms. Unknown pin families fail closed. */
internal object Forge1192GradlePins : PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 Gradle pins"
    override val order = 13
    override val migratesBuildRoot = true

    private val plugin = Regex("""(?m)^[ \t]*id[ \t]+(['"])net\.minecraftforge\.gradle\1[ \t]+version[ \t]+(['"])([^\r\n'"]+)\2[ \t]*\r?$""")
    private val legacyBlock = Regex("""(?m)^buildscript \{\r?\n    repositories \{\r?\n        maven \{ url = 'https://maven\.minecraftforge\.net' }\r?\n        mavenCentral\(\)\r?\n    }\r?\n    dependencies \{\r?\n        classpath group: 'net\.minecraftforge\.gradle', name: 'ForgeGradle', version: '5\.1\.\+', changing: true\r?\n    }\r?\n}\r?\n\r?\n""")
    private val targetPlugin = "6.0.54"
    private val policy = linkedMapOf("jei_version" to ("15.2.0.22" to "11.81.0.1103"),
        "botania" to ("1.20.1-441-FORGE-SNAPSHOT" to "1.19.2-440.2-FORGE"))

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) = run(projectDir, false, precedingResults)

    // Analyze still sees the legacy buildscript. Only replay our own complete,
    // successful plan against this project; never parse a caller-supplied afterimage.
    internal fun projectedBuild(root: Path, prior: List<PassResult>): String? {
        val approved = prior.singleOrNull { it.passName == name } ?: return null
        if (approved.errorCount != 0 || approved.skipped.isNotEmpty() || approved.fallbacks.isNotEmpty() ||
            approved.hiddenRuleChanges.isNotEmpty()) return null
        val build = root.resolve("build.gradle")
        val prefix = approved.changes.singleOrNull {
            it.ruleId == "forge1192-gradle-legacy-classpath"
        } ?: return null
        if (prefix.file != build || prefix.after.isNotEmpty()) return null
        val files = setOf(build, root.resolve("settings.gradle"), root.resolve("settings.gradle.kts"),
            root.resolve("gradle/wrapper/gradle-wrapper.properties"))
        if (prior.any { other -> other !== approved && other.changes.any { it.file in files } }) return null
        val replay = mutableMapOf<Path, String>()
        val checked = run(root, write = false, outputs = replay)
        if (checked.errorCount != 0 || checked.changes != approved.changes) return null
        return replay[build]
    }

    internal fun projectedJavaRoots(root: Path, prior: List<PassResult>): Boolean =
        projectedBuild(root, prior)?.let { Forge1192GroovyLayout.standardJavaRoots(it) } == true

    private fun run(
        dir: Path, write: Boolean, prior: List<PassResult> = emptyList(),
        outputs: MutableMap<Path, String> = mutableMapOf()
    ): PassResult {
        fun fail(msg: String) = PassResult(name, emptyList(), errors = listOf(msg))
        val build = dir.resolve("build.gradle")
        val props = dir.resolve("gradle.properties")
        val wrapper = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (dir.resolve("build.gradle.kts").exists(LinkOption.NOFOLLOW_LINKS) ||
            !listOf(build, props, wrapper).all { it.isRegularFile(LinkOption.NOFOLLOW_LINKS) }) {
            return fail("Audited literal Groovy build and wrapper are required")
        }
        val changes = mutableListOf<Change>()
        fun plan(file: Path, content: String, edits: List<Triple<IntRange, String, String>>) {
            val out = StringBuilder(content)
            edits.sortedByDescending { it.first.first }.forEach { (span, replacement, id) ->
                val old = content.substring(span)
                if (old != replacement) {
                    out.replace(span.first, span.last + 1, replacement)
                    changes += Change(file, content.take(span.first).count { it == '\n' } + 1,
                        "Retarget audited Forge build binding", old, replacement, Confidence.HIGH, "forge1192-$id")
                }
            }
            outputs[file] = out.toString()
        }

        val g = Forge1192HistoricalBuildDispatch.preview(build,prior)
        val fg = plugin.findAll(g).toList().singleOrNull() ?: return fail("Ambiguous ForgeGradle plugin pin")
        val literal = requireNotNull(fg.groups[3])
        if (literal.value !in setOf("[6.0,6.2)", targetPlugin)) return fail("Unreviewed ForgeGradle plugin pin")
        val old = legacyBlock.findAll(g).toList()
        val count = Regex("""(?m)^\s*classpath\b[^\r\n]*ForgeGradle""").findAll(g).count()
        if (old.size > 1 || count != old.size || old.any { it.range.first != 0 }) return fail("Unknown duplicate ForgeGradle classpath")
        val p = Forge1192HistoricalBuildDispatch.preview(props,prior)
        if (!Forge1192VersionProperties.mappingConsumerMatches(g, p)) return fail("Unproved ForgeGradle mapping consumer")
        if (!Forge1192VersionProperties.forgeCoordinateMatches(g, p)) return fail("Unproved Forge coordinate consumer")
        val data = try {
            Forge1192ExistingPacks.plan(dir, g, p, old.singleOrNull()?.range?.last?.plus(1) ?: 0)
        } catch (_: IllegalArgumentException) {
            return fail("Cannot verify a single unfiltered mod pack and literal data arguments")
        } catch (_: java.io.IOException) {
            return fail("Cannot verify the data-run resource roots")
        } catch (_: java.io.UncheckedIOException) {
            return fail("Cannot enumerate the data-run resource roots")
        }
        val gradleEdits = mutableListOf(Triple(literal.range, targetPlugin, "gradle-plugin"))
        gradleEdits += old.map { Triple(it.range, "", "gradle-legacy-classpath") }
        if (data != null) gradleEdits += data
        val edits = mutableListOf<Triple<IntRange, String, String>>()
        for ((key, pair) in policy) {
            val lines = Regex("""(?m)^\s*${Regex.escape(key)}(?:[ \t]*[=:]|[ \t]+|\r?$)""").findAll(p).toList()
            val value = Regex("""(?m)^[ \t]*${Regex.escape(key)}=([^\r\n \t]+)[ \t]*\r?$""").findAll(p).toList()
            if (lines.size != value.size || value.size > 1) return fail("Ambiguous ${key} dependency pin")
            val v = value.singleOrNull()?.groups?.get(1) ?: continue
            if (v.value != pair.first && v.value != pair.second) return fail("Unreviewed ${key} dependency pin")
            if (key == "jei_version") {
                val runtime = try {
                    Forge1192JeiRuntime.plan(dir, g, p, v.value, old.singleOrNull()?.range?.last?.plus(1) ?: 0)
                } catch (_: IllegalArgumentException) {
                    return fail("Cannot prove the JEI API, active dev-runtime roles and mandatory companion")
                } catch (_: java.io.IOException) {
                    return fail("Cannot read the JEI project ownership settings")
                }
                if (runtime != null) gradleEdits += runtime
            } else if (!g.contains("vazkii.botania") || !g.contains("\${project.botania}")) {
                return fail("The audited ${key} coordinate consumers were not found")
            }
            edits += Triple(v.range, pair.second, "dependency-$key")
        }
        plan(build, g, gradleEdits)
        plan(props, p, edits)

        val w = wrapper.readText()
        val url = Regex("""(?m)^distributionUrl=(https\\://services\.gradle\.org/distributions/gradle-)(8\.1\.1|8\.8|8\.12)(-bin\.zip)\r?$""")
            .findAll(w).toList().singleOrNull() ?: return fail("Unreviewed Gradle wrapper distribution")
        if (Regex("""(?m)^\s*distributionSha256Sum\b""").containsMatchIn(w) && url.groupValues[2] != "8.8") {
            return fail("Retargeting a caller-mandated wrapper checksum requires a distinct audited profile")
        }
        plan(wrapper, w, listOf(Triple(requireNotNull(url.groups[2]).range, "8.8", "gradle-wrapper")))
        if (write) outputs.forEach { (file, output) -> if (file.readText() != output) file.writeText(output) }
        return PassResult(name, changes)
    }

    override val registeredRuleIds = setOf(
        "forge1192-gradle-plugin",
        "forge1192-gradle-wrapper",
        "forge1192-gradle-legacy-classpath",
        "forge1192-dependency-jei_version",
        "forge1192-dependency-botania",
        "forge1192-datagen-existing-mod",
        "forge1192-jei-required-dev-runtime",
    )
}
