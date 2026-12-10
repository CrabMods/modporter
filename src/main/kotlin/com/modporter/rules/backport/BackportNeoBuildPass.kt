package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Exact ModDevGradle bootstrap pins; SDK/API migration and strict validation are separate. */
internal class BackportNeoBuildPass(private val changeWrapper: Boolean = true) : Pass {
    override val name = "Backport NeoForge build bootstrap to 1.21.1"
    override val order = 1
    override val migratesBuildRoot = true
    private val plugin = Regex("""(?m)^[ \t]*id[ \t]*\([ \t]*(['"])net\.neoforged\.moddev\1[ \t]*\)[ \t]+version[ \t]+(['"])2\.0\.148\2""")
    private val java = Regex("""(?m)^[ \t]*java\.toolchain\.languageVersion[ \t]*=[ \t]*JavaLanguageVersion\.of\([ \t]*25[ \t]*\)""")
    private val datagen = Regex("""(?m)^[ \t]*data[ \t]*\{[ \t]*\r?\n[ \t]*clientData\([ \t]*\)""")
    private val buildNames = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
    private val excludes = setOf(".git", ".gradle", "build", "run", "out", "runs")
    private val wrapperChecksum = "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val edits = mutableMapOf<Path, Pair<String, String>>()
        fun edit(file: Path, replace: (String) -> String) {
            require(Files.isRegularFile(file) && !Files.isSymbolicLink(file)) { "Missing or linked required file: ${project.relativize(file)}" }
            var parent = project
            for (part in project.relativize(file).toList().dropLast(1)) {
                parent = parent.resolve(part)
                require(!Files.isSymbolicLink(parent)) { "Linked path prefix: $parent" }
            }
            val before = file.readText()
            val after = replace(before)
            if (before != after) edits[file] = before to after
        }
        fun changePin(text: String, keys: List<String>, old: String, new: String): String {
            val regex = Regex("""(?m)^([ \t]*(?:${keys.joinToString("|")})[ \t]*=[ \t]*)([^\r\n]*)(?=\r?$)""")
            val pins = regex.findAll(text).toList()
            require(pins.size == 1 && pins.single().groupValues[2].trimEnd() == old) { "Expected one unambiguous literal ${keys.joinToString("/")}=$old" }
            return regex.replace(text) { entry -> entry.groupValues[1] + new + entry.groupValues[2].takeLastWhile { it == ' ' || it == '\t' } }
        }
        var pluginPins = 0
        try {
            edit(project.resolve("gradle.properties")) { before ->
                changePin(changePin(before, listOf("minecraft_version", "minecraftVersion", "mc_version"), "26.1.2", "1.21.1"),
                    listOf("neo_forge_version", "neoforge_version", "neo_version", "neoForgeVersion"), "26.1.2.126", "21.1.230")
            }
            if (changeWrapper) edit(project.resolve("gradle/wrapper/gradle-wrapper.properties")) { before ->
                val url = Regex("""(?m)^(distributionUrl[ \t]*=[ \t]*https\\?:/{2}services\.gradle\.org/distributions/gradle-)9\.2\.1(-bin\.zip[ \t]*)(?=\r?$)""")
                require(url.findAll(before).count() == 1) { "Gradle 9.2.1 official binary wrapper pin missing or ambiguous" }
                val migrated = url.replace(before) { it.groupValues[1] + "8.14.4" + it.groupValues[2] }
                val k = "distributionSha256Sum"
                if (Regex("(?m)^[ \\t]*$k[ \\t]*=").containsMatchIn(before))
                    changePin(migrated, listOf(k), "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f", wrapperChecksum)
                else migrated.trimEnd('\r', '\n') + (if ("\r\n" in migrated) "\r\n" else "\n") + "$k=$wrapperChecksum" + (if ("\r\n" in migrated) "\r\n" else "\n")
            }
            Files.walk(project).use { paths ->
                paths.filter { it.fileName.toString() in buildNames && Files.isRegularFile(it) &&
                    project.relativize(it.parent).none { rel -> rel.toString() in excludes } }.sorted().forEach { script ->
                    edit(script) { original ->
                        val code = SourceMask.mask(original, literals = false)
                        val syntax = SourceMask.mask(original)
                        fun Regex.syntaxMatches() = findAll(code).filter { r ->
                            val offset = r.range.first + r.value.indexOfFirst { !it.isWhitespace() }
                            !syntax[offset].isWhitespace()
                        }.toList()
                        val pluginMatches = plugin.syntaxMatches()
                        pluginPins += pluginMatches.size
                        val replacements = (pluginMatches.map { it.range to ("2.0.148" to "2.0.140") } +
                            java.syntaxMatches().map { it.range to ("25" to "21") } +
                            datagen.syntaxMatches().map { it.range to ("clientData" to "data") })
                        StringBuilder(original).also { out ->
                            for ((range, pair) in replacements.sortedByDescending { it.first.first }) {
                                val originalSpan = original.substring(range.first, range.last + 1)
                                val inside = code.substring(range.first, range.last + 1).lastIndexOf(pair.first)
                                require(inside >= 0 && originalSpan.startsWith(pair.first, inside)) { "Gradle token source positions drifted" }
                                val start = range.first + inside
                                out.replace(start, start + pair.first.length, pair.second)
                            }
                        }.toString()
                    }
                }
            }
            require(pluginPins == 1) { "Expected one exact ModDevGradle 2.0.148 plugin producer; found $pluginPins" }
        } catch (err: IllegalArgumentException) {
            return PassResult(name, emptyList(), listOf(err.message ?: "Cannot prove NeoForge source build pins"))
        }
        if (apply) edits.forEach { (file, edit) -> file.writeText(edit.second) }
        return PassResult(name, edits.map { (file, edit) ->
            Change(file, 1, name, edit.first, edit.second, Confidence.HIGH, "backport-neoforge-build-pins") })
    }
}
