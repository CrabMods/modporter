package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.SourceMask
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Build logic for the target's Gradle (9.2.1, the NeoForge 26.1 MDK's). Gradle 9 removed APIs that several build
 * plugins of the 1.21.1 era still use, so a build applying one cannot even be configured. Each such plugin maps to a
 * successor with recorded evidence (`build-logic-gradle9.json`): its build-classpath coordinate, plugin ids, package
 * renames and the plugin portal version. Also:
 * - ModDevGradle as a build-classpath library (`buildSrc`) follows the target build plugin version;
 * - a Kotlin Gradle plugin 1.x (no Gradle 9 support) moves to Gradle's embedded Kotlin, with the
 *   `kotlinOptions.jvmTarget` assignment KGP 2 rejects rewritten to `compilerOptions.jvmTarget`;
 * - `configurations = ...` in a ShadowJar configuration becomes `configurations.set(...)` (a Property in Shadow 9);
 * - ShadowJar tasks of a ModDevGradle build do not shade the game files ModDevGradle declares ([shadowPlatformFiles]);
 * - a build testing on the JUnit Platform declares the launcher Gradle 9 no longer provides ([junitPlatformLauncher]).
 * It applies to every Gradle script of the build and to `buildSrc` sources, not only the mod module.
 */
internal class Neo2612BuildLogic(private val targetBuildPlugin: String, private val targetBuildPluginVersion: String) {
    @Serializable private data class Plugin(val fromModule: String, val toModule: String, val version: String, val fromIds: List<String>,
        val toId: String, val packageRenames: Map<String, String>, val evidence: List<String>)
    @Serializable private data class Data(val target: String, val gradle: String, val embeddedKotlin: String,
        val embeddedKotlinEvidence: String, val plugins: List<Plugin>)

    private val data = Json.decodeFromString<Data>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/build-logic-gradle9.json"))
        .bufferedReader().use { it.readText() }).also { data -> require(data.plugins.all { it.evidence.isNotEmpty() }) }

    /** Every Gradle script of the build and the sources of its `buildSrc`, outside build and run outputs. */
    fun files(root: Path): List<Path> {
        val outputs = setOf("build", ".gradle", "run", "runs", "out", ".modporter")
        return Files.walk(root).use { paths ->
            paths.filter { path ->
                val relative = root.relativize(path)
                path.isRegularFile() && relative.none { it.toString() in outputs } && (path.name.endsWith(".gradle") || path.name.endsWith(".gradle.kts") ||
                    (relative.firstOrNull()?.toString() == "buildSrc" && path.extension in setOf("kt", "groovy", "java")))
            }.sorted().toList()
        }
    }

    /**
     * `buildSrc` function parameters (`fun Project.f(javaRelease: Int)`) whose every use is a Java release sink
     * (`options.release.set(p)`, `options.release = p`, `JavaLanguageVersion.of(p)`) or a named pass-through to
     * another such parameter. A call site's literal for one is the source Java release it compiles for.
     */
    fun releaseParameters(files: List<Path>): Set<Pair<String, String>> {
        val functions = files.filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            val code = SourceMask.mask(text)
            Regex("""\bfun\s+(?:[\w.<>?, ]+\.)?(\w+)\s*\(([^)]*)\)[^{=]*\{""").findAll(code).map { match ->
                var depth = 1
                var end = match.range.last + 1
                while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
                val parameters = Regex("""(\w+)\s*:\s*Int\b""").findAll(match.groupValues[2]).map { it.groupValues[1] }.toList()
                Triple(match.groupValues[1], parameters, code.substring(match.range.last + 1, end - 1))
            }.toList()
        }
        val sinks = listOf("""options\.release\.set\(\s*%s\s*\)""", """options\.release\s*=\s*%s\b""", """JavaLanguageVersion\.of\(\s*%s\s*\)""")
        var known = emptySet<Pair<String, String>>()
        while (true) {
            val next = functions.flatMap { (name, parameters, body) ->
                parameters.filter { parameter ->
                    val uses = Regex("""\b${Regex.escape(parameter)}\b""").findAll(body).toList()
                    uses.isNotEmpty() && uses.all { use ->
                        sinks.any { sink -> Regex(sink.format(Regex.escape(parameter))).findAll(body).any { use.range.first in it.range } } ||
                            Regex("""\b(\w+)\s*=\s*${Regex.escape(parameter)}\b""").findAll(body).any { pass ->
                                use.range.first in pass.range && functions.any { (other, otherParameters, _) ->
                                    otherParameters.contains(pass.groupValues[1]) && (other to pass.groupValues[1]) in known
                                }
                            }
                    }
                }.map { name to it }
            }.toSet()
            if (next == known) return known
            known = next
        }
    }

    /**
     * Kotlin `object` string/int `const val` declarations under `buildSrc/` (`const val MOD_JAVA = "21"`) whose
     * qualified reference (`Versions.MOD_JAVA`) flows into a Java release sink (`options.release` or
     * `JavaLanguageVersion.of`, optionally via `.toInt()`). Only constants whose literal equals the source Java
     * release are rewritten; unrelated constants (e.g. a subproject's Java 8 target) remain untouched.
     */
    fun releaseConstants(files: List<Path>): Set<Pair<String, String>> {
        val buildScripts = files.filter { it.name.endsWith(".gradle.kts") || it.extension == "kt" }
        val sinkPatterns = listOf(
            Regex("""options\.release\.set\(\s*([A-Z]\w*)\.([A-Z0-9_]+)(?:\.toInt\(\))?\s*\)"""),
            Regex("""options\.release\s*=\s*([A-Z]\w*)\.([A-Z0-9_]+)(?:\.toInt\(\))?\b"""),
            Regex("""JavaLanguageVersion\.of\(\s*([A-Z]\w*)\.([A-Z0-9_]+)(?:\.toInt\(\))?\s*\)""")
        )
        return buildScripts.flatMap { file ->
            val code = SourceMask.mask(file.readText())
            sinkPatterns.flatMap { pattern ->
                pattern.findAll(code).map { it.groupValues[1] to it.groupValues[2] }.toList()
            }
        }.toSet()
    }

    /** Whole-literal platform versions and Java release arguments of the source platform, in any build file. */
    fun migratePlatformLiterals(source: String, versions: Map<String, String>, release: Pair<Int, Int>,
                                releaseParameters: Set<Pair<String, String>>,
                                releaseConstants: Set<Pair<String, String>> = emptySet()): String {
        var result = source
        val code = SourceMask.mask(result, literals = false)
        for (match in Regex("""(['"])([^'"\r\n]+)\1""").findAll(code).toList().asReversed()) {
            val replacement = versions[match.groupValues[2]] ?: continue
            result = result.replaceRange(match.range.first + 1, match.range.last, replacement)
        }
        if (releaseConstants.isNotEmpty()) {
            val active = SourceMask.mask(result, literals = false)
            for (obj in Regex("""\bobject\s+([A-Z]\w*)\s*\{""").findAll(active).toList().asReversed()) {
                val objName = obj.groupValues[1]
                val wanted = releaseConstants.filter { it.first == objName }.map { it.second }.toSet()
                if (wanted.isEmpty()) continue
                var depth = 1
                var end = obj.range.last + 1
                while (end < active.length && depth > 0) when (active[end++]) { '{' -> depth++; '}' -> depth-- }
                val bodyRange = obj.range.last + 1 until (end - 1).coerceAtLeast(obj.range.last + 1)
                val body = active.substring(bodyRange)
                val constPattern = Regex("""\bconst\s+val\s+([A-Z0-9_]+)\s*(?::\s*(?:String|Int)\s*)?=\s*("${release.first}"|${release.first}\b)""")
                for (decl in constPattern.findAll(body).toList().asReversed()) {
                    if (decl.groupValues[1] !in wanted) continue
                    val literal = requireNotNull(decl.groups[2])
                    val replacement = if (literal.value.startsWith("\"")) "\"${release.second}\"" else release.second.toString()
                    result = result.replaceRange(bodyRange.first + literal.range.first, bodyRange.first + literal.range.last + 1, replacement)
                }
            }
        }
        for ((function, parameter) in releaseParameters) {
            val masked = SourceMask.mask(result)
            for (call in Regex("""\b${Regex.escape(function)}\s*\(""").findAll(masked).toList().asReversed()) {
                var depth = 1
                var end = call.range.last + 1
                while (end < masked.length && depth > 0) when (masked[end++]) { '(' -> depth++; ')' -> depth-- }
                val arguments = call.range.last + 1 until end - 1
                val argument = Regex("""\b${Regex.escape(parameter)}\s*=\s*(${release.first})\b""").find(masked.substring(arguments)) ?: continue
                val value = requireNotNull(argument.groups[1]).range
                result = result.replaceRange(arguments.first + value.first, arguments.first + value.last + 1, release.second.toString())
            }
        }
        return result
    }

    fun migrate(source: String, kotlinDsl: Boolean = true): String {
        var result = source
        fun mapModuleVersion(module: String, version: String): Pair<String, String>? = when {
            module == "net.neoforged:moddev-gradle" && targetBuildPlugin == "net.neoforged.moddev" -> module to targetBuildPluginVersion
            module == "org.jetbrains.kotlin:kotlin-gradle-plugin" && version.startsWith("1.") -> module to data.embeddedKotlin
            else -> data.plugins.firstOrNull { it.fromModule == module }?.let { it.toModule to it.version }
        }
        fun literals(transform: (String) -> String?) {
            val code = SourceMask.mask(result, literals = false) // comments masked, literals kept
            for (match in Regex("""(['"])([^'"\r\n]+)\1""").findAll(code).toList().asReversed()) {
                val value = match.groupValues[2]
                val replacement = transform(value) ?: continue
                result = result.replaceRange(match.range.first + 1, match.range.last, replacement)
            }
        }
        literals { value ->
            val parts = value.split(':')
            val module = parts.take(2).joinToString(":")
            when {
                parts.size == 3 -> mapModuleVersion(module, parts[2])?.let { (toModule, toVersion) -> "$toModule:$toVersion" }
                else -> data.plugins.firstOrNull { value in it.fromIds }?.toId
            }
        }
        result = migrateNamedDependencies(result, ::mapModuleVersion)
        for (plugin in data.plugins) {
            result = versionOf(result, Regex("""\bid\s*\(?\s*(['"])${Regex.escape(plugin.toId)}\1\s*\)?\s*version\s*(?:\(\s*)?(['"])([^'"]+)\2(?:\s*\))?"""), plugin.version)
            plugin.packageRenames.forEach { (from, to) -> result = result.replace(Regex("""\b${Regex.escape(from)}\.(?=[A-Za-z*])"""), "$to.") }
        }
        // Remove stale Gradle 8 precompiled-script Kotlin DSL accessor imports (IDE auto-imports whose hash changes under Gradle 9).
        val activeImports = SourceMask.mask(result)
        for (match in Regex("""(?m)^[ \t]*import[ \t]+gradle\.kotlin\.dsl\.accessors\._[0-9a-f]{32}\.[A-Za-z0-9_.*]+[ \t]*\r?\n?""").findAll(activeImports).toList().asReversed()) {
            result = result.removeRange(match.range)
        }
        result = versionOf(result, Regex("""\bkotlin\s*\(\s*(['"])jvm\1\s*\)\s*version\s*(['"])(1\.[^'"]+)\2"""), data.embeddedKotlin)
        result = versionOf(result, Regex("""\bid\s*\(?\s*(['"])org\.jetbrains\.kotlin\.jvm\1\s*\)?\s*version\s*(['"])(1\.[^'"]+)\2"""), data.embeddedKotlin)
        result = Regex("""\bkotlinOptions\.jvmTarget\s*=\s*(['"])(1\.8|9|1[0-9]|2[0-9])\1""").replace(result) { match ->
            "compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_${match.groupValues[2].replace('.', '_')})"
        }
        return gradle9AnnotationProcessorFork(
            modDevAdditionalRuntimeClasspath(
                projectDependencyCapabilityGroup(gradleModUtilsChangelog(modDevDataFileCollections(projectExecOperations(shadowConfigurations(result))), kotlinDsl))
            ),
            kotlinDsl
        )
    }

    /**
     * ModDevGradle 2.0 for Minecraft 26.1+ removed the `additionalRuntimeClasspath` configuration ("there is no
     * additional classpath anymore for Minecraft 26.1.2. Add the dependency to a standard configuration such as
     * implementation or runtimeOnly"). Rewrite `additionalRuntimeClasspath` dependency declarations inside
     * `dependencies { ... }` blocks to `runtimeOnly`.
     */
    private fun modDevAdditionalRuntimeClasspath(source: String): String {
        if (targetBuildPlugin != "net.neoforged.moddev") return source
        val active = SourceMask.mask(source)
        val depBlocks = Regex("""(?<![.\w])dependencies\s*\{""").findAll(active).mapNotNull { match ->
            var depth = 1
            var end = match.range.last + 1
            while (end < active.length && depth > 0) when (active[end++]) { '{' -> depth++; '}' -> depth-- }
            if (depth != 0) null else match.range.last until end
        }.toList()
        if (depBlocks.isEmpty()) return source
        val literalsKept = SourceMask.mask(source, literals = false)
        val callPattern = Regex("""(?<![.\w])(additionalRuntimeClasspath)\b(?=[ \t]*\(|[ \t]+['"\w])""")
        val addCallPattern = Regex("""(?<![.\w])add(?:\s*\(\s*|[ \t]+)(['"])(additionalRuntimeClasspath)\1(?=\s*,)""")
        val quotedInvokePattern = Regex("""(?m)(?:^[ \t]*|[;{}]\s*|\)\s*)(['"])(additionalRuntimeClasspath)\1(?=[ \t]*\()""")
        val replacements = buildList {
            for (block in depBlocks) {
                val blockActive = active.substring(block)
                if (Regex("""\b(?:def|val|var)\s+additionalRuntimeClasspath\b""").containsMatchIn(blockActive)) continue
                val blockLiterals = literalsKept.substring(block)
                callPattern.findAll(blockLiterals).forEach { match ->
                    val g = requireNotNull(match.groups[1]).range
                    if (blockActive[g.first] == 'a') {
                        add((block.first + g.first)..(block.first + g.last))
                    }
                }
                addCallPattern.findAll(blockLiterals).forEach { match ->
                    val g = requireNotNull(match.groups[2]).range
                    add((block.first + g.first)..(block.first + g.last))
                }
                quotedInvokePattern.findAll(blockLiterals).forEach { match ->
                    val g = requireNotNull(match.groups[2]).range
                    add((block.first + g.first)..(block.first + g.last))
                }
            }
        }.distinct().sortedByDescending { it.first }
        var result = source
        for (range in replacements) {
            result = result.replaceRange(range, "runtimeOnly")
        }
        return result
    }

    /**
     * Gradle 9 switched its internal compiler worker logging to SLF4J 2 (`StaticLoggerProvider`), which collides
     * (`ServiceConfigurationError`) with annotation processors that bundle `slf4j-api` 2.x. Forking external `javac`
     * via `options.forkOptions.executable` isolates annotation processors from Gradle's internal worker classpath.
     */
    private fun gradle9AnnotationProcessorFork(source: String, kotlinDsl: Boolean): String {
        val marker = "// modporter-gradle9-ap-fork-v1"
        if (marker in source) return source
        val active = SourceMask.mask(source)
        val hasDependenciesBlock = Regex("""\bdependencies\s*\{""").containsMatchIn(active)
        val hasAnnotationProcessor = Regex("""\bannotationProcessor\s*[\(\s"']""").containsMatchIn(active)
        if (!hasDependenciesBlock || !hasAnnotationProcessor) return source
        val snippet = if (kotlinDsl) """
            $marker
            tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
                options.isFork = true
                doFirst {
                    if (javaCompiler.isPresent) {
                        options.forkOptions.executable = javaCompiler.get().executablePath.asFile.absolutePath
                    }
                }
            }
        """.trimIndent() else """
            $marker
            tasks.withType(org.gradle.api.tasks.compile.JavaCompile).configureEach { t ->
                t.options.fork = true
                t.doFirst {
                    if (t.javaCompiler.isPresent()) {
                        t.options.forkOptions.executable = t.javaCompiler.get().executablePath.asFile.absolutePath
                    }
                }
            }
        """.trimIndent()
        return source.trimEnd() + "\n\n" + snippet + "\n"
    }

    /**
     * Under Gradle 9's decoupled `ProjectDependency` and `--configure-on-demand`, inside a
     * `compileOnly(project(":...")) { capabilities { requireCapability("$group:...") } }` block an unqualified `$group`
     * resolves to `ProjectDependency#getGroup()` of the not-yet-configured target project (defaulting to
     * `rootProject.name`) rather than the consuming project's `group`. Qualify it as `${project.group}`.
     */
    private fun projectDependencyCapabilityGroup(source: String): String {
        val code = SourceMask.mask(source, literals = false)
        val pattern = Regex("""\brequireCapability\s*\(\s*"(\$(?:group\b|\{group\}))""")
        var result = source
        for (match in pattern.findAll(code).toList().asReversed()) {
            result = result.replaceRange(requireNotNull(match.groups[1]).range, "\${project.group}")
        }
        return result
    }

    /** Migrate named-argument Gradle dependency notations (`group = ..., name = ..., version = ...` or Groovy map syntax). */
    private fun migrateNamedDependencies(source: String, mapModuleVersion: (String, String) -> Pair<String, String>?): String {
        val code = SourceMask.mask(source, literals = false)
        val pattern = Regex(
            """(\bgroup\s*[:=]\s*)(['"])([^'"\r\n]+)\2(\s*,\s*name\s*[:=]\s*)(['"])([^'"\r\n]+)\5(\s*,\s*version\s*[:=]\s*)(['"])([^'"\r\n]+)\8"""
        )
        var result = source
        for (match in pattern.findAll(code).toList().asReversed()) {
            val module = "${match.groupValues[3]}:${match.groupValues[6]}"
            val (toModule, toVersion) = mapModuleVersion(module, match.groupValues[9]) ?: continue
            val (toGroup, toName) = toModule.split(':', limit = 2)
            val replacement = "${match.groupValues[1]}${match.groupValues[2]}$toGroup${match.groupValues[2]}" +
                "${match.groupValues[4]}${match.groupValues[5]}$toName${match.groupValues[5]}" +
                "${match.groupValues[7]}${match.groupValues[8]}$toVersion${match.groupValues[8]}"
            result = result.replaceRange(match.range, replacement)
        }
        return result
    }

    /**
     * `com.blamejared:gradle-mod-utils:1.0.6` removed `GMUtils.smallChangelog(project, repo)` (which called Gradle 8's
     * removed `Project#exec`) and replaced it with `ValueSource` `com.blamejared.gradle.mod.utils.values.GitChangelogValue`.
     */
    private fun gradleModUtilsChangelog(source: String, kotlinDsl: Boolean): String {
        val code = SourceMask.mask(source)
        val imported = Regex("""(?m)^\s*import\s+com\.blamejared\.gradle\.mod\.utils\.(?:GMUtils|\*)\b""").containsMatchIn(code)
        val pattern = Regex("""\b(?:(com\.blamejared\.gradle\.mod\.utils\.)?GMUtils)\.smallChangelog\s*\(""")
        val matches = pattern.findAll(code).toList()
        if (matches.isEmpty()) return source
        var result = source
        for (match in matches.asReversed()) {
            val qualified = match.groupValues[1].isNotEmpty()
            if (!qualified && !imported) continue
            var depth = 1
            var end = match.range.last + 1
            var comma = -1
            while (end < code.length && depth > 0) {
                when (code[end]) {
                    '(' -> depth++
                    ')' -> depth--
                    ',' -> if (depth == 1 && comma < 0) comma = end else if (depth == 1) { comma = -2 }
                }
                end++
            }
            if (depth != 0 || comma < 0) continue
            val projectArg = result.substring(match.range.last + 1, comma).trim()
            val repoArg = result.substring(comma + 1, end - 1).trim()
            if (projectArg.isEmpty() || repoArg.isEmpty()) continue
            val valueSource = "com.blamejared.gradle.mod.utils.values.GitChangelogValue"
            val replacement = if (kotlinDsl) {
                "runCatching { ($projectArg).providers.of($valueSource::class.java) { parameters.repository.set($repoArg) }.get() }.getOrDefault(\"\")"
            } else {
                "({ try { ($projectArg).providers.of($valueSource) { it.parameters.repository.set($repoArg) }.get() } catch (Exception ignored) { \"\" } })()"
            }
            result = result.replaceRange(match.range.first, end, replacement)
        }
        return result
    }

    /**
     * ModDevGradle 2.0 changed `neoForge.accessTransformers` and `neoForge.interfaceInjectionData` from
     * `ListProperty<String>` (`add` / `addAll`) to `DataFileCollection` (`from(Object...)`).
     */
    private fun modDevDataFileCollections(source: String): String {
        if (targetBuildPlugin != "net.neoforged.moddev") return source
        val code = SourceMask.mask(source)
        val blocks = Regex("""(?:\bneoForge\b|\bconfigure\s*<\s*(?:[\w.]+\.)?NeoForgeExtension\s*>\s*\(\s*\)|\bconfigure\s*\(\s*(?:[\w.]+\.)?NeoForgeExtension(?:::class(?:\.java)?|\.class)\s*\))[^{};\r\n]*\{""")
            .findAll(code).mapNotNull { match ->
                var depth = 1
                var end = match.range.last + 1
                while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
                if (depth != 0) null else match.range.last until end
            }.toList()
        var result = source
        val dotted = Regex("""\bneoForge\s*\.\s*(accessTransformers|interfaceInjectionData)\s*\.\s*(addAll|add)(?=\s*(?:\(|['"\w]))""")
        val scoped = Regex("""(?<![.\w])(accessTransformers|interfaceInjectionData)\s*\.\s*(addAll|add)(?=\s*(?:\(|['"\w]))""")
        val replacements = buildList {
            dotted.findAll(code).forEach { add(requireNotNull(it.groups[2]).range) }
            scoped.findAll(code).forEach { match ->
                val prop = match.groupValues[1]
                val block = blocks.firstOrNull { match.range.first in it } ?: return@forEach
                if (Regex("""\b(?:def|val|var)\s+${Regex.escape(prop)}\b""").containsMatchIn(code.substring(block))) return@forEach
                add(requireNotNull(match.groups[2]).range)
            }
        }.distinct().sortedByDescending { it.first }
        for (range in replacements) {
            result = result.replaceRange(range, "from")
        }
        return result
    }

    /**
     * Gradle 9 removed `Project#exec(Action<ExecSpec>)` and `Project#javaexec(Action<JavaExecSpec>)`.
     * Replace active `exec { ... }` / `project.exec { ... }` / `rootProject.exec { ... }` (and `javaexec`) calls
     * with `providers.exec { ... }.result.get().assertNormalExitValue()`, preserving exit-code checking in both
     * Groovy and Kotlin DSL without extra imports.
     */
    private fun projectExecOperations(source: String): String {
        val code = SourceMask.mask(source)
        val pattern = Regex("""(?<![.\w])(?:(project|rootProject)\.)?(exec|javaexec)\s*\{""")
        val matches = pattern.findAll(code).toList()
        if (matches.isEmpty()) return source
        var result = source
        for (match in matches.asReversed()) {
            val prefixBefore = code.substring(0, match.range.first).trimEnd()
            if (Regex("""\b(?:fun|def|val|var|class|interface)\s*$""").containsMatchIn(prefixBefore)) continue
            var depth = 1
            var end = match.range.last + 1
            while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
            if (depth != 0) continue
            val receiver = match.groupValues[1].ifEmpty { "project" }
            val kind = match.groupValues[2]
            val body = result.substring(match.range.last + 1, end - 1)
            result = result.replaceRange(match.range.first, end, "$receiver.providers.$kind {$body}.result.get().assertNormalExitValue()")
        }
        return result
    }

    private fun versionOf(source: String, pattern: Regex, version: String): String {
        var result = source
        val code = SourceMask.mask(result, literals = false)
        for (match in pattern.findAll(code).toList().asReversed()) {
            val group = requireNotNull(match.groups[3])
            result = result.replaceRange(group.range, version)
        }
        return result
    }

    private fun shadowConfigurations(source: String): String {
        val code = SourceMask.mask(source)
        val blocks = Regex("""\bShadowJar\b[^{};\r\n]*\{""").findAll(code).map { match ->
            var depth = 1
            var end = match.range.last + 1
            while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
            match.range.last until end
        }.toList()
        var result = source
        for (match in Regex("""(?m)^([ \t]*)configurations[ \t]*=[ \t]*(\S[^\r\n]*?)[ \t]*$""").findAll(code).toList().asReversed()) {
            if (blocks.none { match.range.first in it }) continue
            val value = source.substring(requireNotNull(match.groups[2]).range)
            result = result.replaceRange(match.range, "${match.groupValues[1]}configurations.set($value)")
        }
        return result
    }

    /** New texts of the build files a build-wide rule changed, and the evidence it reports. */
    data class Rewrite(val texts: Map<Path, String>, val notes: List<String>)

    /**
     * ModDevGradle declares the game (the patched Minecraft jar, and on 1.21.1 also NeoForge and the client resources)
     * as file dependencies of `modDevRuntimeDependencies` / `modDevCompileDependencies`, which a source set's classpath
     * configurations extend. A Shadow dependency filter, in 8.1.1 and 9.2.2 alike, resolves to
     * `files(configuration.files) - files(excluded module artifacts)`: `include(...)`/`exclude(...)` only select module
     * dependencies, so file dependencies are always shaded. A ShadowJar task shading a classpath configuration therefore
     * bundles the game the loader provides itself, and FML refuses the jar ("Modules minecraft and <mod> export package
     * ..."). Wherever the build applies Shadow, every ShadowJar task's included dependencies (Shadow 9's convention: its
     * dependency filter applied to its configurations) leave out the files of those two configurations. Dependency
     * resolution is untouched, so every other shaded artifact keeps its version.
     */
    fun shadowPlatformFiles(root: Path, texts: Map<Path, String>): Rewrite {
        if (targetBuildPlugin != "net.neoforged.moddev") return Rewrite(emptyMap(), emptyList())
        val changed = linkedMapOf<Path, String>()
        val notes = mutableListOf<String>()
        var configured = false
        var applied = false
        for ((file, text) in texts) {
            val code = SourceMask.mask(text, literals = false)
            if (Regex("""\bShadowJar\b|\bshadowJar\b|\balias\s*\(\s*libs\.plugins\.[\w.]*shadow""").containsMatchIn(code)) configured = true
            val anchors = shadowApplications(code)
            if (anchors.isEmpty()) continue
            applied = true
            if (SHADOW_PLATFORM_MARKER in text) continue
            val kotlin = file.name.endsWith(".kts") || file.extension == "kt"
            require(kotlin || file.extension in setOf("gradle", "groovy")) {
                "${file.name} applies Shadow from Java; ModDevGradle's game files cannot be kept out of its ShadowJar tasks there"
            }
            val newline = if ("\r\n" in text) "\r\n" else "\n"
            var result = text
            for (anchor in anchors.asReversed()) {
                val lineStart = result.lastIndexOf('\n', anchor.first - 1) + 1
                val indent = result.substring(lineStart).takeWhile { it == ' ' || it == '\t' }
                val lineEnd = result.indexOf('\n', anchor.last).let { if (it < 0) result.length else it + 1 }
                val prefix = if (lineEnd == result.length && !result.endsWith("\n")) newline else ""
                val snippet = (if (kotlin) SHADOW_PLATFORM_KOTLIN else SHADOW_PLATFORM_GROOVY).lines().joinToString("") { "$indent$it$newline" }
                result = result.substring(0, lineEnd) + prefix + snippet + result.substring(lineEnd)
            }
            changed[file] = result
            notes += "${root.relativize(file).invariantSeparatorsPathString}: ShadowJar tasks leave out the file dependencies of modDevRuntimeDependencies and modDevCompileDependencies " +
                "(the game ModDevGradle declares; Shadow 8.1.1 and 9.2.2 dependency filters never remove file dependencies, and the loader provides the game)"
        }
        require(!configured || applied) {
            "The build configures Shadow, but where it applies the Shadow plugin could not be located; ModDevGradle's game files would be shaded into its jar"
        }
        return Rewrite(changed, notes)
    }

    /** Statements and `plugins` blocks applying Shadow, in a text whose comments are masked. */
    private fun shadowApplications(code: String): List<IntRange> {
        val statements = listOf(
            Regex("""\bapply\s*\(\s*plugin\s*=\s*"com\.gradleup\.shadow"\s*\)"""),
            Regex("""\bapply\s*\(?\s*plugin\s*:\s*(['"])com\.gradleup\.shadow\1\s*\)?"""),
            Regex("""\b(?:pluginManager|plugins)\s*\.\s*apply\s*\(\s*(['"])com\.gradleup\.shadow\1\s*\)"""),
        ).flatMap { pattern -> pattern.findAll(code).map { it.range } }
        val masked = SourceMask.mask(code)
        val blocks = Regex("""(?m)^[ \t]*plugins\s*\{""").findAll(masked).mapNotNull { match ->
            var depth = 1
            var end = match.range.last + 1
            while (end < masked.length && depth > 0) when (masked[end++]) { '{' -> depth++; '}' -> depth-- }
            val body = code.substring(match.range.last + 1, end - 1)
            val applies = Regex("""\bid\s*\(?\s*(['"])com\.gradleup\.shadow\1\s*\)?([^\r\n;]*)""").findAll(body)
                .any { !Regex("""\bapply\s*\(?\s*false\b""").containsMatchIn(it.groupValues[2]) }
            if (applies) match.range.first until end else null
        }.toList()
        return (statements + blocks).sortedBy { it.first }
    }

    /**
     * Gradle 8 put its own JUnit Platform launcher on a test runtime classpath without one, deprecated as "The automatic
     * loading of test framework implementation dependencies" and removed in Gradle 9.0 ([GRADLE9_LAUNCHER]); a test task
     * using the JUnit Platform then fails with "Failed to load JUnit Platform". When the build uses the JUnit Platform
     * and declares no launcher, each script and source set declaring JUnit Jupiter or Vintage gets the version-less
     * launcher next to that declaration, aligned by `platform("org.junit:junit-bom:<the declaration's version>")` unless
     * a junit-bom platform is already declared there. Each junit-bom since 5.2.0 manages the launcher of its own release
     * ([JUNIT_BOM]); a version that cannot be resolved to one of those fails closed.
     */
    fun junitPlatformLauncher(root: Path, texts: Map<Path, String>): Rewrite {
        val none = Rewrite(emptyMap(), emptyList())
        if (texts.values.none { Regex("""\buseJUnitPlatform\b""").containsMatchIn(SourceMask.mask(it)) }) return none
        val catalog = root.resolve("gradle/libs.versions.toml").takeIf { it.isRegularFile() }?.readText().orEmpty()
        val codes = texts.mapValues { (_, text) -> SourceMask.mask(text, literals = false) }
        if (codes.values.any { "org.junit.platform:junit-platform-launcher" in it }) return none
        Regex("""(?m)^\s*([\w.-]+)\s*=.*junit-platform-launcher""").findAll(catalog).forEach { entry ->
            val accessor = "libs." + entry.groupValues[1].replace('-', '.').replace('_', '.')
            if (codes.values.any { Regex("""\b${Regex.escape(accessor)}\b(?!\.)""").containsMatchIn(it) }) return none
        }
        val declaration = Regex("""(?:"(\w+)"|\b(\w+))\s*(\(\s*|[ \t]+)((?:enforcedPlatform|platform)\s*\(\s*)?(['"])(org\.junit(?:\.jupiter|\.vintage)?):([\w.-]+)(?::([^'"\r\n:@]*)(?:[:@][^'"\r\n]*)?)?\5""")
        val namedDeclaration = Regex(
            """(?m)^[ \t]*(\w+)[ \t]*(\([ \t]*|[ \t]+)group\s*:\s*(['"])(org\.junit\.(?:jupiter|vintage|platform))\3\s*,\s*name\s*:\s*(['"])([\w.-]+)\5(?:\s*,\s*version\s*:\s*(['"])([^'"\r\n]+)\7)?[ \t]*\)?[ \t]*(?://[^\r\n]*)?\r?$"""
        )
        val namedByFile = codes.mapValues { (_, text) -> namedDeclaration.findAll(text).toList() }
        if (namedByFile.values.flatten().any { it.groupValues[4] == "org.junit.platform" && it.groupValues[6] == "junit-platform-launcher" }) return none
        val dependencyConfiguration = Regex("""^(?:implementation|runtimeOnly|api|\w+(?:Implementation|RuntimeOnly|Api))$""")
        val changed = linkedMapOf<Path, String>()
        val notes = mutableListOf<String>()
        var declared = false
        for ((file, text) in texts) {
            val kotlin = file.name.endsWith(".kts") || file.extension == "kt"
            val coordinates = declaration.findAll(codes.getValue(file)).mapNotNull { match ->
                val configuration = match.groupValues[1].ifEmpty { match.groupValues[2] }
                val group = match.groupValues[6]
                val artifact = match.groupValues[7]
                val bom = match.groupValues[4].isNotEmpty() && group == "org.junit" && artifact == "junit-bom"
                if (group == "org.junit" && !bom) return@mapNotNull null
                if (!dependencyConfiguration.matches(configuration)) return@mapNotNull null
                Junit(match, configuration, match.groupValues[1].isNotEmpty(), match.groupValues[3].startsWith("("), bom, artifact,
                    match.groups[8]?.value?.takeIf { it.isNotBlank() }, group, match.groupValues[5])
            }.toList()
            val named = namedByFile.getValue(file).mapNotNull { match ->
                val (configuration, syntax, quote, group, _, artifact) = match.destructured
                if (group == "org.junit.platform" || !dependencyConfiguration.matches(configuration)) return@mapNotNull null
                Junit(match, configuration, false, syntax.startsWith("("), false, artifact, match.groups[8]?.value, group, quote)
            }
            val found = (coordinates + named).sortedBy { it.match.range.first }
            require(found.isEmpty() || file.extension != "java") {
                "${file.name} declares JUnit from Java; the JUnit Platform launcher Gradle 9 needs cannot be added there"
            }
            val bySourceSet = found.groupBy { it.configuration.replace(Regex("""(Implementation|RuntimeOnly|Api|implementation|runtimeOnly|api)$"""), "") }
            var result = text
            val insertions = mutableListOf<Pair<Int, String>>()
            for ((sourceSet, junit) in bySourceSet) {
                val anchors = junit.filter { !it.bom }
                if (anchors.isEmpty()) continue
                declared = true
                val anchor = anchors.firstOrNull { it.artifact in setOf("junit-jupiter-engine", "junit-jupiter", "junit-vintage-engine") } ?: anchors.first()
                val launcherConfiguration = if (sourceSet.isEmpty()) "runtimeOnly" else "${sourceSet}RuntimeOnly"
                val quote = if (kotlin) "\"" else anchor.quote
                fun statement(argument: String) = when {
                    anchor.quoted -> "\"$launcherConfiguration\"($argument)"
                    anchor.call -> "$launcherConfiguration($argument)"
                    else -> "$launcherConfiguration $argument"
                }
                val lines = mutableListOf<String>()
                val alignment: String
                if (junit.any { it.bom }) {
                    alignment = "the junit-bom platform declared there"
                } else {
                    val version = requireNotNull(anchor.version) {
                        "${file.name} declares ${anchor.group}:${anchor.artifact} without a version and no junit-bom platform; " +
                            "the JUnit Platform launcher Gradle 9 needs cannot be aligned with it"
                    }
                    val resolved = requireNotNull(resolveVersion(version, root, texts.values, catalog)) {
                        "${file.name}: JUnit version $version does not resolve to a single value; the JUnit Platform launcher Gradle 9 needs cannot be aligned with it"
                    }
                    val release = Regex("""^(\d+)\.(\d+)""").find(resolved)?.destructured?.let { (major, minor) -> major.toInt() to minor.toInt() }
                    require(release != null && (release.first > 5 || (release.first == 5 && release.second >= 2))) {
                        "${file.name}: JUnit $resolved has no junit-bom (first published for 5.2.0); the JUnit Platform launcher Gradle 9 needs cannot be aligned with it"
                    }
                    lines += statement("platform(${quote}org.junit:junit-bom:$version$quote)")
                    alignment = "platform org.junit:junit-bom:$version (= $resolved)"
                }
                lines += statement("${quote}org.junit.platform:junit-platform-launcher$quote")
                val lineStart = text.lastIndexOf('\n', anchor.match.range.first - 1) + 1
                val indent = text.substring(lineStart).takeWhile { it == ' ' || it == '\t' }
                val newline = if ("\r\n" in text) "\r\n" else "\n"
                val lineEnd = text.indexOf('\n', anchor.match.range.last).let { if (it < 0) text.length else it + 1 }
                val prefix = if (lineEnd == text.length && !text.endsWith("\n")) newline else ""
                insertions += lineEnd to prefix + lines.joinToString("") { "$indent$it$newline" }
                notes += "${root.relativize(file).invariantSeparatorsPathString}: $launcherConfiguration declares org.junit.platform:junit-platform-launcher, aligned by $alignment " +
                    "with ${anchor.group}:${anchor.artifact} ($GRADLE9_LAUNCHER; $JUNIT_BOM)"
            }
            for ((offset, insertion) in insertions.sortedByDescending { it.first }) result = result.substring(0, offset) + insertion + result.substring(offset)
            if (result != text) changed[file] = result
        }
        if (!declared) {
            val tests = Files.walk(root).use { paths ->
                paths.anyMatch { path ->
                    val relative = root.relativize(path).map { it.toString() }
                    path.isRegularFile() && path.extension in setOf("java", "kt", "groovy", "scala") && relative.none { it in setOf("build", ".gradle", "buildSrc") } &&
                        relative.windowed(2).any { it == listOf("src", "test") }
                }
            }
            require(!tests) {
                "The build runs tests on the JUnit Platform (useJUnitPlatform) but declares no JUnit Jupiter or Vintage dependency to align " +
                    "the JUnit Platform launcher with; Gradle 9 no longer provides the launcher ($GRADLE9_LAUNCHER)"
            }
        }
        return Rewrite(changed, notes)
    }

    /**
     * In ModDevGradle (`net.neoforged.moddev`), modding libraries (Gson, Guava, Minecraft, NeoForge) are wired onto
     * `sourceSets.main` compile/runtime classpaths rather than Gradle's `test` source set, whereas 1.20.1 ForgeGradle
     * exposed them to `test`. Append `sourceSets.main`'s compile and runtime classpaths to `test` whenever a module
     * has unit test sources, uses ModDevGradle, is not a library test mod, and does not already extend them.
     */
    fun modDevTestClasspath(root: Path, texts: Map<Path, String>): Rewrite {
        val changed = linkedMapOf<Path, String>()
        val notes = mutableListOf<String>()
        for ((file, text) in texts) {
            if (!file.name.endsWith("build.gradle") && !file.name.endsWith("build.gradle.kts")) continue
            val moduleDir = file.parent ?: continue
            val hasTests = listOf("src/test/java", "src/test/kotlin").any { sub ->
                val dir = moduleDir.resolve(sub)
                dir.isDirectory() && Files.walk(dir).use { paths ->
                    paths.anyMatch { it.isRegularFile() && (it.extension == "java" || it.extension == "kt") }
                }
            }
            if (!hasTests) continue
            if (moduleDir.resolve("src/test/resources/META-INF/neoforge.mods.toml").isRegularFile()) continue
            val code = SourceMask.mask(text, literals = false)
            if (MODDEV_TEST_CLASSPATH_MARKER in text) continue
            if ("net.neoforged.moddev" !in text && !Regex("""\bneoForge\s*\{""").containsMatchIn(code)) continue
            if (Regex("""sourceSet\s*\(\s*sourceSets\.test\s*\)|addModdingDependenciesTo\s*\(\s*sourceSets\.test\s*\)|named\s*\(\s*['"]test['"]\s*\)\s*\{[^}]*compileClasspath\s*\+=""").containsMatchIn(code)) {
                continue
            }
            val newline = if ("\r\n" in text) "\r\n" else "\n"
            val block = if (file.name.endsWith(".kts")) {
                """
                |
                |// $MODDEV_TEST_CLASSPATH_MARKER
                |the<org.gradle.api.tasks.SourceSetContainer>().named("test") {
                |    val main = the<org.gradle.api.tasks.SourceSetContainer>().getByName("main")
                |    compileClasspath += main.compileClasspath
                |    runtimeClasspath += main.runtimeClasspath
                |}
                """.trimMargin().replace("\n", newline)
            } else {
                """
                |
                |// $MODDEV_TEST_CLASSPATH_MARKER
                |sourceSets.named('test') {
                |    compileClasspath += sourceSets.main.compileClasspath
                |    runtimeClasspath += sourceSets.main.runtimeClasspath
                |}
                """.trimMargin().replace("\n", newline)
            }
            changed[file] = text.trimEnd() + block + newline
            notes += "${root.relativize(file).invariantSeparatorsPathString}: added main modding compile/runtime classpaths to sourceSets.test"
        }
        return Rewrite(changed, notes)
    }

    /** A JUnit dependency declaration: its configuration, statement form, and whether it is a junit-bom platform. */
    private data class Junit(val match: MatchResult, val configuration: String, val quoted: Boolean, val call: Boolean, val bom: Boolean,
                             val artifact: String, val version: String?, val group: String, val quote: String)

    /** The single value a build gives a version expression (`${Versions.JUNIT}`, `$junitVersion`, `${property("x")}`, a catalog version), or null. */
    private fun resolveVersion(expression: String, root: Path, texts: Collection<String>, catalog: String): String? {
        if ('$' !in expression) return expression
        val reference = Regex("""^\$\{(.+)}$|^\$([\w.]+)$""").matchEntire(expression.trim()) ?: return null
        val body = reference.groupValues[1].ifEmpty { reference.groupValues[2] }.trim()
        val values = mutableSetOf<String>()
        val catalogVersion = Regex("""^libs\.versions\.([\w.]+?)(?:\.get\(\))?$""").matchEntire(body)?.groupValues?.get(1)
        if (catalogVersion != null) {
            val versions = catalog.substringAfter("[versions]", "").substringBefore("\n[")
            Regex("""(?m)^\s*([\w.-]+)\s*=\s*"([^"]+)"""").findAll(versions)
                .filter { it.groupValues[1].replace('-', '.').replace('_', '.') == catalogVersion }.forEach { values += it.groupValues[2] }
            return values.singleOrNull()
        }
        val name = Regex("""['"]([\w.-]+)['"]""").find(body)?.groupValues?.get(1)
            ?: Regex("""^(?:\w+\.)*(\w+)$""").matchEntire(body)?.groupValues?.get(1) ?: return null
        val n = Regex.escape(name)
        val literal = """(['"])([^'"$\r\n]+)\1"""
        val definitions = listOf(
            Regex("""\b(?:const\s+val|val|var|def|String)\s+$n\b(?:\s*:\s*String)?\s*=\s*$literal"""),
            Regex("""\bext(?:ra)?\s*(?:\.\s*$n\b|\[\s*['"]$n['"]\s*])\s*=\s*$literal"""),
            Regex("""\bset\s*\(\s*['"]$n['"]\s*,\s*$literal"""),
            Regex("""(?m)^[ \t]*$n\s*=\s*$literal"""),
        )
        for (text in texts) {
            val code = SourceMask.mask(text, literals = false)
            for (definition in definitions) definition.findAll(code).forEach { values += it.groupValues[2] }
            Regex("""\bval\s+$n\s+by\s+extra\s*\(\s*"([^"$]+)"\s*\)""").findAll(code).forEach { values += it.groupValues[1] }
        }
        for (properties in listOf(root.resolve("gradle.properties"), root.resolve("buildSrc/gradle.properties")).filter { it.isRegularFile() }) {
            Regex("""(?m)^\s*$n\s*[=:]\s*([^\s#!]+)\s*$""").findAll(properties.readText()).forEach { values += it.groupValues[1] }
        }
        return values.singleOrNull()
    }

    companion object {
        const val SHADOW_PLATFORM_RULE = "neo2612-shadow-platform-files"
        const val JUNIT_LAUNCHER_RULE = "neo2612-junit-platform-launcher"
        const val MODDEV_TEST_CLASSPATH_RULE = "neo2612-build-moddev-test-classpath"
        private const val MODDEV_TEST_CLASSPATH_MARKER = "modporter-test-modding-classpath"
        const val GRADLE9_LAUNCHER = "Gradle 8.14.4 warns 'The automatic loading of test framework implementation dependencies has been deprecated. " +
            "This is scheduled to be removed in Gradle 9.0', https://docs.gradle.org/8.14.4/userguide/upgrading_version_8.html#test_framework_implementation_dependencies"
        const val JUNIT_BOM = "org.junit:junit-bom manages junit-platform-launcher of its own release since 5.2.0 (5.2.0: 1.2.0, 5.8.1: 1.8.1, 6.0.0: 6.0.0)"
        private const val SHADOW_PLATFORM_MARKER = "ModPorter: ModDevGradle declares the game as file dependencies"
        private val SHADOW_PLATFORM_KOTLIN = """
            // $SHADOW_PLATFORM_MARKER (modDevRuntimeDependencies, modDevCompileDependencies), which a Shadow
            // dependency filter never removes; the loader provides the game, so ShadowJar tasks leave those files out.
            tasks.withType(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class.java).configureEach(object : org.gradle.api.Action<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar> {
                override fun execute(task: com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar) {
                    val configurations = task.project.configurations
                    val platform = task.project.files(task.project.provider {
                        listOf("modDevRuntimeDependencies", "modDevCompileDependencies").mapNotNull { configurations.findByName(it) }
                            .flatMap { it.allDependencies.withType(org.gradle.api.artifacts.FileCollectionDependency::class.java) }.map { it.files }
                    })
                    task.includedDependencies.convention(task.dependencyFilter.zip(task.configurations) { filter, shaded -> filter.resolve(shaded).minus(platform) })
                }
            })
        """.trimIndent()
        private val SHADOW_PLATFORM_GROOVY = """
            // $SHADOW_PLATFORM_MARKER (modDevRuntimeDependencies, modDevCompileDependencies), which a Shadow
            // dependency filter never removes; the loader provides the game, so ShadowJar tasks leave those files out.
            tasks.withType(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar).configureEach { task ->
                def platform = task.project.files(task.project.provider {
                    ['modDevRuntimeDependencies', 'modDevCompileDependencies'].collect { task.project.configurations.findByName(it) }.findAll { it != null }
                        .collectMany { it.allDependencies.withType(org.gradle.api.artifacts.FileCollectionDependency).collect { dependency -> dependency.files } }
                })
                task.includedDependencies.convention(task.dependencyFilter.zip(task.configurations) { filter, shaded -> filter.resolve(shaded).minus(platform) })
            }
        """.trimIndent()
    }
}
