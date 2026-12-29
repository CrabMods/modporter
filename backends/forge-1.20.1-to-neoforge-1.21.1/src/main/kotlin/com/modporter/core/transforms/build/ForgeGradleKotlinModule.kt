package com.modporter.core.transforms.build

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * A ForgeGradle 6 Kotlin-DSL build script of a mod module inside a multi-project build, migrated
 * statement by statement to ModDevGradle (the line rules for single-project MDK scripts would cut
 * multi-line statements apart):
 * - `plugins`: `net.minecraftforge.gradle` becomes `net.neoforged.moddev`; MixinGradle goes;
 * - ForgeGradle imports, the Forge maven repository block, the `"minecraft"(forge)` dependency and the
 *   mixin annotation processor go;
 * - `configure<UserDevExtension>` becomes a `neoForge { }` block with the same access transformer,
 *   the client/server runs plus the GameTest server, and the mod's source set;
 * - `configure<MixinExtension>` goes (NeoForge reads `[[mixins]]` from neoforge.mods.toml, which the
 *   resource migration writes) and so does everything that only exists for reobfuscation
 *   (`reobf*` configurations, variants and tasks, `RenameJarInPlace`), since 1.21 runs on Mojang names;
 * - the Minecraft and Forge version values become 1.21.1 and the NeoForge version, so the
 *   mods.toml expansion they feed keeps describing what the module builds against;
 * - a `javaRelease` below 21 becomes 21, the bytecode level of Minecraft 1.21, and the module (only
 *   the module: its sibling projects keep the build's convention) compiles with a Java 21 toolchain;
 * - resource expansion of `META-INF/mods.toml` follows its rename to `neoforge.mods.toml`;
 * - the configuration ForgeGradle's runs put on the game classpath through
 *   `lazyToken("minecraft_classpath")` (non-mod libraries such as the build's own core project)
 *   becomes ModDev's `additionalRuntimeClasspath`, extending what that configuration extended.
 */
internal object ForgeGradleKotlinModule {
    private const val MINECRAFT_VERSION = "1.21.1"

    fun applies(script: String): Boolean =
        script.contains("net.minecraftforge.gradle") && (script.contains("UserDevExtension") || script.contains("\"minecraft\"("))

    fun migrate(
        file: Path,
        modId: String,
        neoForgeVersion: String,
        dryRun: Boolean,
        projectRoot: Path = file.parent
    ): List<Change> {
        val original = file.readText()
        if (!applies(original)) return emptyList()
        val dataPlan = DataRunInputs.analyzeKotlinScript(original)
        val newline = if (original.contains("\r\n")) "\r\n" else "\n"
        val statements = KotlinScriptStatements.split(original)
        // the default java variants are skipped only to publish the reobfuscated ones instead
        val reobfVariants = statements.any { Regex("""addVariantsFromConfiguration\s*\(\s*reobf""").containsMatchIn(it) }
        val skippedDefaults = Regex("""withVariantsFromConfiguration\s*\(\s*configurations\s*\[\s*"(?:apiElements|runtimeElements)"\s*]\s*\)\s*\{\s*skip\(\)\s*}""")
        val runClasspathParents = runClasspathParents(statements)
        val runConfigs = planRunConfigs(statements, runClasspathParents)
        val migrated = statements
            .filterNot { reobfVariants && skippedDefaults.containsMatchIn(it) }
            .filterNot { it in runConfigs.consumed }
            .mapNotNull { statement -> migrateStatement(statement, runConfigs, modId, neoForgeVersion, newline, runClasspathParents, dataPlan) }
            // the resource migration renames the mod metadata the build expands
            .map { it.replace("\"META-INF/mods.toml\"", "\"META-INF/neoforge.mods.toml\"") }
        val result = migrated.joinToString("").replace(Regex("""(\r?\n){3,}"""), "$newline$newline")
        if (result == original) return emptyList()
        if (!dryRun) BuildSystemPass.writeOwnedBuildFileText(file, result, projectRoot)
        return listOf(
            Change(file, 0, "ForgeGradle Kotlin-DSL module build becomes a ModDevGradle build",
                "net.minecraftforge.gradle + configure<UserDevExtension> + reobf", "net.neoforged.moddev + neoForge { }",
                Confidence.HIGH, "build-forgegradle-kotlin-module")
        )
    }

    /**
     * What the configuration resolved into `lazyToken("minecraft_classpath")` extended
     * (`extendsFrom(...)` arguments of its `configurations.create`), or empty when there is none.
     */
    private fun runClasspathParents(statements: List<String>): List<String> {
        val classpath = Regex("""lazyToken\s*\(\s*"minecraft_classpath"\s*\)\s*\{\s*(\w+)\s*\.\s*resolve\(\)""")
        val tokens = statements.flatMap { statement ->
            val code = JavaSourceText.maskCommentsAndLiterals(statement)
            classpath.findAll(statement).filter { code[it.range.first] == 'l' }.map { it.groupValues[1] }.toList()
        }.distinct()
        require(tokens.size <= 1) { "Ambiguous RunConfig classpath" }
        val token = tokens.singleOrNull() ?: return emptyList()
        val creation = statements.firstOrNull { Regex("""^\s*val\s+${Regex.escape(token)}\s*=\s*configurations\.create\(""").containsMatchIn(it) }
            ?: return emptyList()
        return Regex("""extendsFrom\s*\(([^()]*(?:\([^()]*\)[^()]*)*)\)""").findAll(creation).map { it.groupValues[1].trim() }.toList()
    }

    private fun migrateStatement(
        statement: String,
        runConfigs: RunConfigs,
        modId: String,
        neoForgeVersion: String,
        newline: String,
        runClasspathParents: List<String>,
        dataPlan: DataRunPlan?
    ): String? {
        val code = statement.trim()
        return when {
            code.startsWith("import net.minecraftforge.gradle.") -> null
            code.startsWith("plugins") -> statement
                .replace(Regex("""id\s*\(\s*"net\.minecraftforge\.gradle"\s*\)"""), "id(\"net.neoforged.moddev\")")
                .replace(Regex("""(?m)^[ \t]*id\s*\(\s*"org\.spongepowered\.mixin"\s*\)[^\r\n]*\r?\n"""), "")
            DataRunInputs.USER_DEV_BLOCK_HEADER_REGEX.containsMatchIn("\n$code") ->
                neoForgeBlock(statement, runConfigs, modId, neoForgeVersion, newline, runClasspathParents, dataPlan)
            Regex("""^configure\s*<\s*(?:[\w.]+\.)?MixinExtension\s*>""").containsMatchIn(code) -> null
            Regex("""\breobf|RenameJarInPlace""").containsMatchIn(code) -> null
            code.startsWith("repositories") && code.contains("maven.minecraftforge.net") && !hasOtherRepository(code) -> null
            code.startsWith("dependencies") -> statement
                .replace(Regex("""(?m)^[ \t]*"minecraft"\s*\(\s*"net\.minecraftforge:forge:[^"]*"\s*\)[^\r\n]*\r?\n"""), "")
                .replace(Regex("""(?m)^[ \t]*"annotationProcessor"\s*\(\s*"org\.spongepowered:mixin:[^"]*"\s*\)[^\r\n]*\r?\n"""), "")
            Regex("""^val\s+minecraftVersion\s*=\s*"[^"]*"""").containsMatchIn(code) ->
                Regex("""=\s*"[^"]*"""").replace(statement, "= \"$MINECRAFT_VERSION\"")
            Regex("""^val\s+forgeVersion\s*=\s*"[^"]*"""").containsMatchIn(code) ->
                Regex("""=\s*"[^"]*"""").replace(statement, "= \"$neoForgeVersion\"")
            Regex("""\bjavaRelease\s*=\s*(\d+)""").find(code)?.groupValues?.get(1)?.toIntOrNull()?.let { it < 21 } == true ->
                Regex("""\bjavaRelease\s*=\s*\d+""").replace(statement, "javaRelease = 21")
            Regex("""^val\s+(\w+)\s*=\s*configurations\.create\(""").find(code)?.let { usedOnlyByForgeGradle(it.groupValues[1], code) } == true -> null
            else -> statement
        }
    }

    /** The classpath ForgeGradle 6 handed its runs through `lazyToken("minecraft_classpath")`. */
    private fun usedOnlyByForgeGradle(name: String, code: String): Boolean = name == "apiClasspath" && code.contains("extendsFrom")

    private fun hasOtherRepository(code: String): Boolean =
        Regex("""\bmaven\s*\{""").findAll(code).count() > 1 || Regex("""\b(?:mavenCentral|mavenLocal|google)\s*\(""").containsMatchIn(code)

    private data class RunConfigs(
        val extras: Map<String, List<String>> = emptyMap(),
        val consumed: Set<String> = emptySet()
    )

    fun preflightRunConfigs(script: String) {
        val statements = KotlinScriptStatements.split(script)
        planRunConfigs(statements, runClasspathParents(statements))
    }

    // A declaration becomes removable only after every statement has a target representation.
    private fun planRunConfigs(statements: List<String>, classpathParents: List<String>): RunConfigs {
        val maskedStatements = statements.map(JavaSourceText::maskCommentsAndLiterals)
        val userDevIndex = maskedStatements.indexOfFirst { DataRunInputs.USER_DEV_BLOCK_HEADER_REGEX.containsMatchIn(it) }
        if (userDevIndex < 0) return RunConfigs()
        val userDev = statements[userDevIndex]
        val code = maskedStatements[userDevIndex]
        val extras = linkedMapOf<String, List<String>>()
        val consumed = linkedSetOf<String>()
        // Only the binding and the exact argument tokens we successfully translated may disappear.
        val proven = mutableMapOf<String, MutableSet<Pair<Int, Int>>>()
        val extensionOpen = DataRunInputs.USER_DEV_BLOCK_HEADER_REGEX.find(code)!!.range.last
        val runsHeader = Regex("""(?:^|[;{\n])\s*runs\s*\{""")
        val nesting = mutableListOf<Int>()
        var cursor = 0
        val reference = Regex("""\b(?:create|register|named|maybeCreate)\s*\(\s*"(client|server)"\s*,\s*(\w+)\s*\)""")
        for (ref in reference.findAll(userDev)) {
            if (code[ref.range.first] != userDev[ref.range.first]) continue
            val (run, variable) = ref.destructured
            // A same-named call on another receiver or inside a nested expression is not a run declaration.
            while (cursor < ref.range.first) {
                when (code[cursor]) {
                    '{', '(', '[' -> nesting.add(cursor)
                    '}', ')', ']' -> if (nesting.isNotEmpty()) nesting.removeAt(nesting.lastIndex)
                }
                cursor++
            }
            val prefix = code.take(cursor)
            val lineStart = prefix.lastIndexOfAny(charArrayOf('{', ';', '\n')) + 1
            require(nesting.size == 2 && nesting.first() == extensionOpen &&
                runsHeader.findAll(code).any { it.range.last == nesting.last() } &&
                prefix.substring(lineStart).isBlank() && prefix.trimEnd().lastOrNull() != '.') {
                "Unproven RunConfig call for $variable"
            }
            require(run !in extras) { "Ambiguous RunConfig actions for $run" }
            val declaration = Regex("""\bval\s+(${Regex.escape(variable)})\s*=\s*Action(?:\s*<\s*(?:[\w.]+\.)?RunConfig\s*>)?\s*\{""")
            val candidates = maskedStatements.mapIndexedNotNull { index, masked ->
                val matches = declaration.findAll(masked).toList()
                require(matches.size <= 1) { "Ambiguous RunConfig declaration $variable" }
                val match = matches.singleOrNull() ?: return@mapIndexedNotNull null
                if (index != userDevIndex && masked.take(match.range.first).isNotBlank()) return@mapIndexedNotNull null
                index to match
            }
            val (index, binding) = requireNotNull(candidates.singleOrNull()) {
                "Cannot prove RunConfig action $variable for $run"
            }
            val statement = statements[index]
            val masked = maskedStatements[index]
            val open = binding.range.last
            val close = JavaSourceText.matchingBrace(masked, open)
            require(close > open) { "Unbalanced RunConfig action $variable" }
            extras[run] = extractRunConfigStatements(statement.substring(open + 1, close), classpathParents)
            val offsets = proven.getOrPut(variable) { mutableSetOf() }
            offsets.add(index to binding.groups[1]!!.range.first)
            offsets.add(userDevIndex to ref.groups[2]!!.range.first)
            if (index != userDevIndex) {
                require(masked.substring(close + 1).trim().removeSuffix(";").isBlank()) {
                    "Unconsumed code after RunConfig action $variable"
                }
                consumed += statement
            }
        }
        val directive = Regex("""\s*(?:import|package)\s+[\w.*]+\s*;?\s*""")
        for ((variable, offsets) in proven) {
            val identifier = Regex("""\b${Regex.escape(variable)}\b""")
            for ((index, masked) in maskedStatements.withIndex()) {
                // A package segment such as gradle.common.util is not a variable use.
                if (directive.matches(masked)) continue
                require(identifier.findAll(masked).all { (index to it.range.first) in offsets } &&
                    !referencesInTemplate(statements[index], masked, identifier)) {
                    "Unconsumed reference to RunConfig action $variable"
                }
            }
        }
        return RunConfigs(extras, consumed)
    }

    // The ordinary code mask leaves the opening quote but blanks Kotlin interpolation.
    // No interpolation is a consumed run argument, including inside raw strings.
    private fun referencesInTemplate(source: String, masked: String, identifier: Regex): Boolean {
        if ('$' !in source || !identifier.containsMatchIn(source)) return false
        var cursor = 0
        while (cursor < source.length) {
            val start = masked.indexOf('"', cursor)
            if (start < 0) return false
            val raw = source.startsWith("\"\"\"", start)
            val delimiter = if (raw) "\"\"\"" else "\""
            cursor = start + delimiter.length
            while (cursor < source.length && !source.startsWith(delimiter, cursor)) {
                when {
                    !raw && source[cursor] == '\\' -> cursor += 2
                    source[cursor] != '$' -> cursor++
                    source.getOrNull(cursor + 1) == '{' -> {
                        val expression = source.substring(cursor + 1)
                        val end = JavaSourceText.matchingBrace(JavaSourceText.maskCommentsAndLiterals(expression), 0)
                        if (end < 0 || identifier.containsMatchIn(expression.substring(1, end))) return true
                        cursor += end + 2
                    }
                    identifier.matchAt(source, cursor + 1) != null -> return true
                    else -> cursor++
                }
            }
            cursor += delimiter.length
        }
        return false
    }

    private fun extractRunConfigStatements(body: String, classpathParents: List<String>): List<String> {
        val code = JavaSourceText.maskCommentsAndLiterals(body)
        val result = mutableListOf<String>()
        val call = Regex("""(args|arg|jvmArgs|jvmArg|property)\s*\(""")
        val workDir = Regex("""workingDirectory\s*=\s*project\.file\(\s*"run"\s*\)\.canonicalPath""")
        val mainSource = Regex("""source\s*\(\s*sourceSets\s*\[\s*"main"\s*]\s*\)""")
        val classpath = Regex(
            """lazyToken\s*\(\s*"minecraft_classpath"\s*\)\s*\{\s*(\w+)\.resolve\(\)\s*""" +
                """\.joinToString\(\s*File\.pathSeparator\s*\)\s*\{\s*it\.absolutePath\s*}\s*}"""
        )
        fun nextStatement(end: Int): Int {
            var next = end
            while (next < code.length && code[next] in " \t\r") next++
            require(next == code.length || code[next] in ";\n") { "Unexpected code after RunConfig statement" }
            return next
        }
        var cursor = 0
        while (cursor < code.length) {
            if (code[cursor].isWhitespace() || code[cursor] == ';') {
                cursor++
                continue
            }
            // The module's mods block and additionalRuntimeClasspath already represent
            // these two exact ForgeGradle declarations. Reject alternate bodies.
            val moduleSetting = workDir.matchAt(body, cursor) ?: mainSource.matchAt(body, cursor)
                ?: classpath.matchAt(body, cursor)
            if (moduleSetting != null) {
                when {
                    moduleSetting.value.startsWith("workingDirectory") ->
                        result += """gameDirectory.set(project.file("run"))"""
                    moduleSetting.value.startsWith("lazyToken") ->
                        require(classpathParents.isNotEmpty()) { "Unproven RunConfig classpath" }
                }
                cursor = nextStatement(moduleSetting.range.last + 1)
                continue
            }
            val head = requireNotNull(call.matchAt(code, cursor)) { "Unsupported RunConfig statement at $cursor" }
            val open = head.range.last
            val close = JavaSourceText.matchingParen(code, open)
            require(close > open) { "Unbalanced RunConfig arguments" }
            val name = head.groupValues[1]
            val arguments = mutableListOf<String>()
            var start = open + 1
            var depth = 0
            for (i in start..close) {
                val ch = code[i]
                if (i == close || (ch == ',' && depth == 0)) {
                    val argument = code.substring(start, i).trim()
                    require(argument.isNotEmpty() && (!argument.startsWith('"') || argument == "\"")) {
                        "Malformed RunConfig argument for $name"
                    }
                    arguments += body.substring(start, i).trim()
                    start = i + 1
                } else when (ch) {
                    '(' -> depth++
                    ')' -> depth--
                    ';', '[', ']', '{', '}' -> error("Unsupported RunConfig argument for $name")
                }
            }
            val target = when (name) {
                "args" -> "programArguments.addAll"
                "jvmArgs" -> "jvmArguments.addAll"
                "arg", "jvmArg" -> {
                    require(arguments.size == 1) { "Expected one RunConfig argument for $name" }
                    if (name == "arg") "programArgument" else "jvmArgument"
                }
                else -> {
                    require(arguments.size == 2) { "Expected RunConfig property key and value" }
                    "systemProperty"
                }
            }
            result += "$target(${arguments.joinToString(", ")})"
            cursor = nextStatement(close + 1)
        }
        return result
    }

    private fun neoForgeBlock(
        statement: String,
        runConfigs: RunConfigs,
        modId: String,
        neoForgeVersion: String,
        newline: String,
        runClasspathParents: List<String>,
        dataPlan: DataRunPlan?
    ): String {
        val accessTransformers = Regex("""accessTransformer\s*\(\s*(file\s*\(\s*"[^"]+"\s*\)|"[^"]+")\s*\)""").findAll(statement)
            .map { it.groupValues[1] }.toList()
        val runNames = Regex("""\b(?:create|register|named|maybeCreate)\s*\(\s*"(\w+)"""").findAll(statement).map { it.groupValues[1] }.toSet()
        val clientRunConfigExtras = runConfigs.extras["client"].orEmpty()
        val serverRunConfigExtras = runConfigs.extras["server"].orEmpty()
        val lines = mutableListOf("neoForge {", "    version = \"$neoForgeVersion\"")
        if (accessTransformers.isNotEmpty()) {
            lines += ""
            accessTransformers.forEach { lines += "    accessTransformers.from($it)" }
        }
        lines += listOf("", "    runs {")
        if ("client" in runNames || runNames.isEmpty()) {
            lines += "        register(\"client\") {"
            lines += "            client()"
            clientRunConfigExtras.forEach { lines += "            $it" }
            lines += "        }"
            lines += listOf(
                "        register(\"clientWorld\") {",
                "            client()",
                "            programArguments.addAll(\"--quickPlayPath\", \"quickplay/modporter_smoke_world.json\", \"--quickPlaySingleplayer\", \"modporter_smoke_world\")",
                "        }"
            )
        }
        if ("server" in runNames || runNames.isEmpty()) {
            lines += "        register(\"server\") {"
            lines += "            server()"
            lines += "            programArgument(\"--nogui\")"
            serverRunConfigExtras.forEach { lines += "            $it" }
            lines += "        }"
        }
        if (dataPlan != null) {
            lines += listOf(
                "        register(\"data\") {",
                "            data()",
                "            programArguments.addAll(${dataPlan.kotlinProgramArgumentsLine})",
                "        }"
            )
        }
        lines += listOf(
            "        register(\"gameTestServer\") {",
            "            type = \"gameTestServer\"",
            "            systemProperty(\"neoforge.enabledGameTestNamespaces\", \"$modId\")",
            "        }",
            "    }",
            "",
            "    mods {",
            "        register(\"$modId\") {",
            "            sourceSet(sourceSets[\"main\"])",
            "        }",
            "    }",
            "}",
            "",
            "configure<JavaPluginExtension> {",
            "    toolchain.languageVersion.set(JavaLanguageVersion.of(21))",
            "}"
        )
        if (dataPlan?.generatedResourceDir != null) {
            lines += listOf(
                "",
                "sourceSets.named(\"main\") {",
                "    resources.srcDir(\"${dataPlan.generatedResourceDir}\")",
                "}"
            )
        }
        if (runClasspathParents.isNotEmpty()) {
            lines += listOf("", "configurations.named(\"additionalRuntimeClasspath\") {")
            runClasspathParents.forEach { lines += "    extendsFrom($it)" }
            lines += "}"
        }
        val indent = statement.takeWhile { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
        val trailing = statement.takeLastWhile { it == '\r' || it == '\n' }
        return indent + lines.joinToString(newline) + trailing.ifEmpty { newline }
    }
}

/**
 * The top-level statements of a Kotlin build script, each with the blank lines and comments before
 * it, so that joining them gives the script back. A statement ends at a line break where every
 * bracket opened in it is closed and the next code line does not continue it with a `.` call.
 */
internal object KotlinScriptStatements {
    fun split(script: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        var index = 0
        var inString = false
        var rawString = false
        var lineComment = false
        var blockComment = false
        var hasCode = false
        while (index < script.length) {
            val char = script[index]
            val next = script.getOrNull(index + 1)
            current.append(char)
            when {
                lineComment -> if (char == '\n') lineComment = false
                blockComment -> if (char == '*' && next == '/') { current.append(next); index++; blockComment = false }
                rawString -> if (script.startsWith("\"\"\"", index)) { current.append("\"\""); index += 2; rawString = false }
                inString -> if (char == '\\') { next?.let { current.append(it) }; index++ } else if (char == '"') inString = false
                char == '/' && next == '/' -> lineComment = true
                char == '/' && next == '*' -> blockComment = true
                script.startsWith("\"\"\"", index) -> { current.append("\"\""); index += 2; rawString = true; hasCode = true }
                char == '"' -> { inString = true; hasCode = true }
                char == '{' || char == '(' || char == '[' -> { depth++; hasCode = true }
                char == '}' || char == ')' || char == ']' -> depth--
                !char.isWhitespace() -> hasCode = true
            }
            if (char == '\n' && depth <= 0 && hasCode && !inString && !rawString && !blockComment) {
                val rest = script.substring(index + 1).trimStart()
                if (!rest.startsWith(".") && !rest.startsWith("?.")) {
                    statements += current.toString()
                    current.clear()
                    hasCode = false
                    depth = 0
                }
            }
            index++
        }
        if (current.isNotEmpty()) statements += current.toString()
        return statements
    }
}
