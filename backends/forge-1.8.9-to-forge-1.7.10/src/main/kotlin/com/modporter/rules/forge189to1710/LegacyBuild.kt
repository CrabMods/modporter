package com.modporter.rules.forge189to1710

import com.modporter.core.pipeline.GradleDslBlock
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.platforms.LegacyForgeGradleEvidence

/** A closed Groovy grammar. Only literal statements in their declared blocks are admitted. */
internal object LegacyBuild {
    private const val group = "net.minecraftforge.gradle:ForgeGradle:"
    private const val target = "1.7.10-10.13.4.1614-1.7.10"
    private const val fg12 = "1.2-20211118.175523-305"
    private val fg21 = setOf("2.1-SNAPSHOT", "2.1-20211118.174922-42")
    private val blocks = setOf("buildscript", "buildscript.repositories", "buildscript.repositories.maven",
        "buildscript.dependencies", "minecraft", "dependencies", "repositories", "repositories.maven", "processResources")
    private val repositories = setOf("buildscript.repositories", "repositories")
    private val mavenBlocks = repositories.map { "$it.maven" }.toSet()
    private val assignment = Regex("""(\w+)\s*=\s*(['"])([\w./+-]+)\2""")
    private val dependency = Regex("""classpath\s+(['"])([\w.:-]+)\1""")
    private val apply = Regex("""apply\s+plugin\s*:\s*(['"])net\.minecraftforge\.gradle\.forge\1""")
    private val forgeRepo = Regex("""url\s*=\s*(['"])https://(?:maven\.minecraftforge\.net|files\.minecraftforge\.net/maven)/?\1""")
    private val repoName = Regex("""name\s*=\s*(['"])[A-Za-z][A-Za-z0-9_.-]*\1""")
    private val java8 = Regex("""(sourceCompatibility|targetCompatibility)\s*=\s*1\.8""")
    private val bothJava8 = Regex("""sourceCompatibility\s*=\s*targetCompatibility\s*=\s*(?:1\.8|(['"])1\.8\1)""")
    private val encoding = Regex("""compileJava\.options\.encoding\s*=\s*(['"])UTF-8\1""")
    private val compatibility = Regex("""(srcCompat|targetCompat)\s*=\s*JavaVersion\.VERSION_1_8""")

    // Keep the two CopySpecs intact. Neither the include nor the expansion may leak
    // into the sibling spec. Inspect the parser's direct children in execution order.
    private fun checkResources(
        block: GradleDslBlock,
        source: String,
        replacements: MutableList<GradleDslTextEdit>,
        edits: MutableList<Edit>
    ) {
        val rows = block.statements
        val from = "from(sourceSets.main.resources.srcDirs)"
        fun spec(index: Int): List<com.modporter.core.pipeline.GradleDslStatement> {
            val child = rows[index].trailingBlock
            requireInput(child != null && child.qualifiedHeader == from) { "Expected main resource directories" }
            return requireNotNull(child).statements
        }
        requireInput(rows.size == 4 &&
            Regex("""inputs\.property\s+(['"])version\1\s*,\s*project\.version""").matches(rows[0].rawText)
        ) { "Expected version and mcversion inputs and two copy specs" }
        val propDynamic = Regex("""inputs\.property\s+(['"])mcversion\1\s*,\s*project\.minecraft\.version""").matches(rows[1].rawText)
        val propLiteral = Regex("""(inputs\.property\s+(['"])mcversion\2\s*,\s*(['"]))1\.8\.9(\3)""").matchEntire(rows[1].rawText)
        requireInput(propDynamic || propLiteral != null) { "Expected version and mcversion inputs and two copy specs" }
        val include = spec(2)
        val exclude = spec(3)
        requireInput(include.size == 2 && exclude.size == 1 &&
            Regex("""include\s+(['"])mcmod\.info\1""").matches(include[0].rawText) &&
            Regex("""exclude\s+(['"])mcmod\.info\1""").matches(exclude[0].rawText)
        ) { "Only the isolated mcmod.info version expansion is supported" }
        if (propDynamic) {
            requireInput(
                Regex("""expand\s+(['"])version\1\s*:\s*project\.version\s*,\s*(['"])mcversion\2\s*:\s*project\.minecraft\.version""").matches(include[1].rawText)
            ) { "Only the isolated mcmod.info version expansion is supported" }
        } else {
            val expLiteral = Regex("""(expand\s+(['"])version\2\s*:\s*project\.version\s*,\s*(['"])mcversion\3\s*:\s*(['"]))1\.8\.9(\4)""").matchEntire(include[1].rawText)
            requireInput(expLiteral != null) { "Only the isolated mcmod.info version expansion is supported" }
            for ((stmt, after) in listOf(
                rows[1] to "${propLiteral!!.groupValues[1]}1.7.10${propLiteral.groupValues[4]}",
                include[1] to "${expLiteral!!.groupValues[1]}1.7.10${expLiteral.groupValues[5]}"
            )) {
                replacements += GradleDslTextEdit(stmt.startOffset, stmt.endOffset, after)
                edits += Edit(Rule.BUILD, 1 + source.take(stmt.startOffset).count { it == '\n' }, stmt.rawText, after)
            }
        }
    }

    data class Build(val rewrite: Rewrite, val expandsMetadata: Boolean)

    fun script(source: String) = inspect(source).rewrite

    fun inspect(source: String): Build {
        val document = GradleDslParser.parse(source).requireBalanced()
        requireInput(document.tokens.none { it.kind == GradleDslTokenKind.ARROW || it.hasInterpolation }) {
            "Gradle closures with parameters and interpolated strings are unsupported"
        }
        val seen = mutableSetOf<String>()
        val edits = mutableListOf<Edit>()
        val replacements = mutableListOf<GradleDslTextEdit>()
        fun once(key: String) = requireInput(seen.add(key)) { "Repeated Gradle declaration: $key" }
        // Resource children are validated together by checkResources.
        for (statement in document.allStatements.sortedBy { it.startOffset }) {
            if (statement.ownerChain.firstOrNull() == "processResources") continue
            val text = statement.rawText
            val parent = statement.ownerChain.joinToString(".")
            fun key(child: String) = if (parent.isEmpty()) child else "$parent.$child"
            fun replace(after: String) {
                replacements += GradleDslTextEdit(statement.startOffset, statement.endOffset, after)
                edits += Edit(Rule.BUILD, 1 + source.take(statement.startOffset).count { it == '\n' }, text, after)
            }
            val closure = statement.trailingBlock
            if (closure != null) {
                val block = key(closure.name)
                requireInput('.' !in closure.name && closure.qualifiedHeader == closure.name && block in blocks) {
                    "Unsupported Gradle block: ${closure.qualifiedHeader}"
                }
                if (block == "minecraft") requireInput("plugin" in seen) { "Apply Forge before minecraft" }
                if (block == "processResources") {
                    requireInput("version" in seen && "minecraft.version" in seen) { "Resource versions not yet set" }
                    checkResources(closure, source, replacements, edits)
                }
                once(block)
                continue
            }
            requireInput('\n' !in text && '\r' !in text) { "Expected one literal declaration per statement" }
            val setting = assignment.matchEntire(text)
            when {
                parent in repositories && text == "mavenCentral()" -> once(key("central"))
                parent in mavenBlocks && forgeRepo.matches(text) -> once(key("url"))
                parent in mavenBlocks && repoName.matches(text) -> once(key("name"))
                parent.isEmpty() && bothJava8.matches(text) -> {
                    requireInput("plugin" in seen) { "Apply Forge before configuring Java" }
                    once("sourceCompatibility")
                    once("targetCompatibility")
                }
                parent.isEmpty() && java8.matches(text) -> {
                    requireInput("plugin" in seen) { "Apply Forge before configuring Java" }
                    once(text.substringBefore('=').trim())
                }
                parent.isEmpty() && encoding.matches(text) -> {
                    requireInput("plugin" in seen) { "Apply Forge before configuring Java" }
                    once("compileJava.options.encoding")
                }
                parent.isEmpty() && compatibility.matches(text) -> {
                    requireInput("plugin" in seen) { "Apply Forge before configuring Java" }
                    once(text.substringBefore('=').trim())
                }
                parent == "minecraft" && Regex("""makeObfSourceJar\s*=\s*false""").matches(text) -> {
                    once("minecraft.makeObfSourceJar")
                    replace("")
                }
                parent == "buildscript.dependencies" -> {
                    val value = dependency.matchEntire(text)?.groupValues?.get(2)
                    requireInput(value != null && fg21.any { value == group + it }) { "Unsupported ForgeGradle classpath" }
                    once(key("classpath"))
                    replace("classpath '$group$fg12'")
                }
                parent.isEmpty() && apply.matches(text) -> {
                    requireInput("buildscript.dependencies.classpath" in seen) { "Missing preceding ForgeGradle classpath" }
                    once("plugin")
                    replace("apply plugin: 'forge'")
                }
                setting != null -> {
                    val field = key(setting.groupValues[1])
                    val value = setting.groupValues[3]
                    once(field)
                    when (field) {
                        "minecraft.version" -> {
                            requireInput(value in setOf("1.8.9-11.15.1.2318-1.8.9", "1.8.9-11.15.1.2318")) {
                                "Expected Forge 1.8.9 build 2318"
                            }
                            replace("version = '$target'")
                        }
                        "minecraft.mappings" -> {
                            requireInput(value == "stable_22") { "Only stable_22 mappings are proven" }
                            replace("")
                        }
                        "minecraft.runDir" -> requireInput(value == "run") { "Unsupported run directory" }
                        "version", "group", "archivesBaseName" -> Unit
                        "sourceCompatibility", "targetCompatibility" -> {
                            requireInput("plugin" in seen) { "Apply Forge before configuring Java" }
                            requireInput(value == "1.8") { "Expected Java 8" }
                        }
                        else -> throw InvalidInput("Unsupported Gradle assignment: $field")
                    }
                }
                else -> throw InvalidInput("Unsupported statement in ${parent.ifEmpty { "root" }}")
            }
        }
        val required = setOf("buildscript.dependencies.classpath", "plugin", "minecraft.version", "minecraft.mappings")
        requireInput(seen.containsAll(required)) { "Missing declarations: ${required - seen}" }
        if ("srcCompat" in seen || "targetCompat" in seen) {
            requireInput("srcCompat" in seen && "targetCompat" in seen &&
                "sourceCompatibility" !in seen && "targetCompatibility" !in seen) {
                "Incomplete or conflicting Java compatibility declarations"
            }
        }
        for (owner in repositories) {
            requireInput("$owner.maven" !in seen || "$owner.maven.url" in seen) { "Missing Forge repository URL" }
        }
        fun checkVersion(text: String, expected: String) {
            requireInput(LegacyForgeGradleEvidence.inspect(text).minecraftVersions == setOf(expected)) {
                "Cannot prove a unique Forge $expected SDK"
            }
        }
        checkVersion(source, "1.8.9")
        val output = GradleDslParser.applyEdits(source, replacements)
        GradleDslParser.parse(output).requireBalanced()
        checkVersion(output, "1.7.10")
        return Build(Rewrite(output, edits), "processResources" in seen)
    }

    fun settings(text: String): Rewrite {
        GradleDslParser.parse(text).requireBalanced()
        requireInput(Regex("""(?:rootProject\.name\s*=\s*(['"])[\w.-]+\1)?""").matches(text.trim())) {
            "Only a literal rootProject.name is supported"
        }
        return Rewrite(text)
    }

    fun properties(text: String): Rewrite {
        requireInput(text.lineSequence().all {
            it.isBlank() || it.trimStart().startsWith('#') || it.matches(Regex("""org\.gradle\.jvmargs=-Xmx\d+[mMgG]"""))
        }) { "Unreviewed Gradle project property" }
        return Rewrite(text)
    }

    // Same pinned distributions as scripts/legacy_forge_inputs.json.
    fun wrapper(text: String): Rewrite {
        val digests = mapOf(
            "2.7" to "cde43b90945b5304c43ee36e58aab4cc6fb3a3d5f9bd9449bb1709a68371cb06",
            "2.14" to "993b4f33b652c689e9721917d8e021cab6bbd3eae81b39ab2fd46fdb19a928d5"
        )
        val props = mutableMapOf<String, String>()
        for (line in text.lineSequence().filterNot { it.isBlank() || it.trimStart().startsWith('#') }) {
            val key = line.substringBefore('=')
            val value = line.substringAfter('=')
            requireInput('=' in line && props.put(key, value) == null) { "Ambiguous wrapper property: $key" }
            when (key) {
                "distributionBase", "zipStoreBase" -> requireInput(value == "GRADLE_USER_HOME") { "Invalid wrapper base" }
                "distributionPath", "zipStorePath" -> requireInput(value == "wrapper/dists") { "Invalid wrapper path" }
                "distributionUrl", "distributionSha256Sum" -> Unit
                else -> throw InvalidInput("Unsupported wrapper property: $key")
            }
        }
        val url = props.getValue("distributionUrl")
        val version = digests.keys.singleOrNull {
            url.replace("\\:", ":") == "https://services.gradle.org/distributions/gradle-$it-bin.zip"
        } ?: throw InvalidInput("Unsupported Gradle distribution")
        val checksum = props["distributionSha256Sum"]
        requireInput(checksum == null || checksum == digests.getValue(version)) { "Wrong Gradle distribution hash" }
        val newline = if ("\r\n" in text) "\r\n" else "\n"
        val edits = mutableListOf<Edit>()
        val result = Regex("""(?m)^distribution(?:Url|Sha256Sum)=[^\r\n]+""").replace(text) { match ->
            val hash = "distributionSha256Sum=${digests.getValue("2.14")}"
            val after = if (match.value.startsWith("distributionUrl=")) {
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-2.14-bin.zip" +
                    if (checksum == null) newline + hash else ""
            } else hash
            if (after != match.value) edits += Edit(Rule.BUILD, 1 + text.take(match.range.first).count { it == '\n' },
                match.value, after)
            after
        }
        return Rewrite(result, edits)
    }
}
