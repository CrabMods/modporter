package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import com.modporter.routes.MigrationContext
import com.modporter.dependencies.PortCandidateCatalog
import java.nio.file.Path
import kotlin.io.path.*

/** Build changes belong to this exact platform edge, not to the Forge migration implementation. */
class Neo2612BuildPass(private val context: MigrationContext, candidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY) : ProjectScopedPass {
    private val dependencies = Neo2612Dependencies(context.target.coordinate, candidates)
    override val name = "NeoForge 26.1.2 build"
    override val order = 0
    override val migratesBuildRoot = true
    init {
        require(context.source.platform == "neoforge@1.21.1" && context.target.platform == "neoforge@26.1.2")
    }

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun process(root: Path, write: Boolean): PassResult {
        val profile = context.target
        val changes = mutableListOf<Change>()
        val edits = linkedMapOf<Path, String>()
        val errors = mutableListOf<String>()
        fun edit(file: Path, transform: (String) -> String) {
            if (!file.isRegularFile()) return
            val before = file.readText()
            val after = transform(before)
            if (before == after) return
            edits[file] = after
            changes += Change(file, 1, "Migrate build settings to ${profile.platform}", before, after,
                Confidence.HIGH, "neo2612-build-profile")
        }
        try {
            val modules = listOf(root, GradleModLayout.modModule(root)).distinct()
            require(modules.any { dir -> listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).exists() } }) {
                "No supported Gradle build script found"
            }
            modules.forEach { dir ->
                listOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts").forEach { name ->
                    edit(dir.resolve(name)) { script ->
                        val migrated = migrateScript(script, name.endsWith(".kts"))
                        if (name.startsWith("build.")) Neo2612Packaging.migrate(migrated, name.endsWith(".kts")) else migrated
                    }
                }
                edit(dir.resolve("gradle/modporter-testing.gradle"), Neo2612PublicRuntime::migrate)
                edit(dir.resolve("scripts/modporter_build.py"), Neo2612PublicRuntime::migrateLauncher)
                edit(dir.resolve("gradle.properties")) { properties ->
                    properties.lineSequence().mapNotNull { line ->
                        val match = Regex("""^\s*([A-Za-z0-9_.]+)\s*=\s*(.*?)\s*$""").matchEntire(line) ?: return@mapNotNull line
                        val (key, value) = match.destructured
                        when (key) {
                            "org.gradle.java.home" -> null // A source-host pin cannot select the target toolchain.
                            "minecraft_version", "minecraftVersion", "mc_version", "mcVersion" -> {
                                require(value in setOf(context.source.coordinate.minecraft, profile.coordinate.minecraft)) {
                                    "Conflicting Minecraft property $key=$value"
                                }
                                "$key=${profile.coordinate.minecraft}"
                            }
                            "neo_forge_version", "neoforge_version", "neo_version" -> "$key=${profile.loaderVersion}"
                            "minecraft_version_range" -> "$key=${profile.minecraftRange}"
                            "neoforge_version_range" -> "$key=${profile.loaderRange}"
                            "mod_version" -> "$key=${value.replace(Regex("^1\\.21\\.1(?=-)"), profile.coordinate.minecraft)}"
                            else -> line
                        }
                    }.joinToString("\n")
                }
            }
            edit(root.resolve("gradle/wrapper/gradle-wrapper.properties")) { wrapper ->
                val url = Regex("""(?m)^distributionUrl=.*$""")
                require(url.containsMatchIn(wrapper)) { "Gradle wrapper distribution URL is missing" }
                var result = wrapper.replace(url, "distributionUrl=https\\://services.gradle.org/distributions/gradle-${profile.gradleVersion}-bin.zip")
                val checksum = requireNotNull(profile.gradleDistributionSha256)
                val sha = Regex("""(?m)^distributionSha256Sum=.*$""")
                result = if (sha.containsMatchIn(result)) result.replace(sha, "distributionSha256Sum=$checksum")
                    else result.trimEnd() + "\ndistributionSha256Sum=$checksum\n"
                result
            }
            edit(root.resolve("gradlew.bat")) { launcher ->
                launcher.replace(Regex("""(?m)^(set DEFAULT_JVM_OPTS=)([^\r\n]*)""")) {
                    if (it.groupValues[2].contains("--enable-native-access")) it.value
                    else it.value + " \"--enable-native-access=ALL-UNNAMED\""
                }
            }
            edit(root.resolve("gradlew")) { launcher ->
                launcher.replace(Regex("""(?m)^(DEFAULT_JVM_OPTS=)'([^\r\n]*)'$""")) {
                    if (it.groupValues[2].contains("--enable-native-access")) it.value
                    else it.groupValues[1] + "'" + it.groupValues[2] + " \"--enable-native-access=ALL-UNNAMED\"'"
                }
            }
        } catch (error: IllegalArgumentException) {
            errors += error.message ?: "Unsupported build shape"
        }
        if (write && errors.isEmpty()) edits.forEach { (file, after) -> file.writeText(after) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }

    private fun migrateScript(source: String, kotlinDsl: Boolean): String {
        var result = source
        fun replaceActive(pattern: Regex, replacement: (MatchResult) -> String) {
            val active = SourceMask.mask(result)
            for (match in pattern.findAll(active).toList().asReversed()) {
                result = result.replaceRange(match.range, replacement(match))
            }
        }
        fun plugin(id: String, version: String) {
            val pattern = Regex("""\bid\s*(?:\(\s*)?(['"])${Regex.escape(id)}\1\s*\)?\s*version\s*(['"])([^'"]+)\2""")
            val active = SourceMask.mask(result, literals = false)
            val identifiers = SourceMask.mask(result)
            pattern.findAll(active).filter { identifiers.substring(it.range.first, it.range.first + 2) == "id" }
                .toList().asReversed().forEach { match ->
                result = result.replaceRange(requireNotNull(match.groups[3]).range, version)
            }
        }
        plugin(requireNotNull(context.target.buildPlugin), requireNotNull(context.target.buildPluginVersion))
        plugin("org.gradle.toolchains.foojay-resolver-convention", "1.0.0")
        replaceActive(Regex("""JavaLanguageVersion\.of\(\s*(?:17|21|25)\s*\)""")) {
            "JavaLanguageVersion.of(${context.target.javaRelease})"
        }
        replaceActive(Regex("""\bJavaVersion\.VERSION_(?:17|21)\b""")) { "JavaVersion.VERSION_${context.target.javaRelease}" }
        result = migrateCompilerRelease(result)
        replaceActive(Regex("""(?m)^(\s*)archivesBaseName(\s*=)""")) { "${it.groupValues[1]}base.archivesName${it.groupValues[2]}" }
        replaceActive(Regex("""\barchivesBaseName\b""")) { "base.archivesName.get()" }
        // Remove only the named configuration block. Strings/comments do not contribute braces.
        blocks(result, listOf("neoForge", "parchment")).asReversed().forEach { range ->
            result = result.removeRange(range)
        }
        val withoutLiterals = SourceMask.mask(result)
        val dataRuns = blocks(result, listOf("neoForge", "runs", "data"))
        Regex("""\bdata\s*\(\s*\)""").findAll(withoutLiterals).filter { match ->
            dataRuns.any { match.range.first in it }
        }.toList().asReversed().forEach {
            result = result.replaceRange(it.range, "clientData()")
        }
        return dependencies.migrate(result, blocks(result, listOf("dependencies")), kotlinDsl)
    }

    private fun migrateCompilerRelease(source: String): String {
        val code = SourceMask.mask(source)
        val type = "(?:org\\.gradle\\.api\\.tasks\\.compile\\.)?JavaCompile"
        val declaration = Regex("\\btasks\\.withType\\s*(?:\\(\\s*$type(?:\\.class|::class\\.java)?\\s*\\)|<\\s*$type\\s*>\\s*\\(\\s*\\))\\s*(?:\\.(?:configureEach|all)\\s*)?\\{")
        val scopes = declaration.findAll(code).map { match ->
            var depth = 1
            var end = match.range.last + 1
            while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
            require(depth == 0) { "Unclosed JavaCompile configuration block" }
            require(!Regex("""\b(?:def|val|var)\s+options\b""").containsMatchIn(code.substring(match.range.last + 1, end))) {
                "JavaCompile options are shadowed by a local value"
            }
            match.range.last until end
        }.toList()
        var result = source
        val forms = listOf(Regex("""(?m)^[ \t]*options\.release\s*=\s*(17|21)\b"""), Regex("""(?m)^[ \t]*options\.release\.set\(\s*(17|21)\s*\)"""))
        for (form in forms) for (match in form.findAll(code).toList().asReversed()) {
            if (scopes.none { match.range.first in it }) continue
            result = result.replaceRange(requireNotNull(match.groups[1]).range, context.target.javaRelease.toString())
        }
        return result
    }

    private fun blocks(source: String, path: List<String>): List<IntRange> {
        val active = SourceMask.mask(source)
        var parents = listOf(0 until source.length)
        for (name in path) {
            parents = parents.flatMap { parent ->
                Regex("\\b${Regex.escape(name)}\\s*\\{").findAll(active, parent.first)
                    .takeWhile { it.range.last <= parent.last }.map { match ->
                        var depth = 1
                        var end = match.range.last + 1
                        while (end <= parent.last && depth > 0) {
                            when (active[end++]) { '{' -> depth++; '}' -> depth-- }
                        }
                        require(depth == 0) { "Unclosed $name block" }
                        match.range.first until end
                    }.toList()
            }
        }
        return parents
    }
}
