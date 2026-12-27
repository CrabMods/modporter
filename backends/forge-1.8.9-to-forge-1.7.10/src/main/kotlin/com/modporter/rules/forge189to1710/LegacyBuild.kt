package com.modporter.rules.forge189to1710

import com.modporter.platforms.LegacyForgeGradleEvidence

/** A closed Groovy grammar. Only literal statements in their declared blocks are admitted. */
internal object LegacyBuild {
    private const val plugin = "net.minecraftforge.gradle.forge"
    private const val group = "net.minecraftforge.gradle:ForgeGradle:"
    private const val target = "1.7.10-10.13.4.1614-1.7.10"
    private const val fg12 = "1.2-20211118.175523-305"
    private val fg21 = setOf("2.1-SNAPSHOT", "2.1-20211118.174922-42")
    private val blocks = setOf("buildscript", "buildscript.repositories", "buildscript.repositories.maven",
        "buildscript.dependencies", "minecraft", "dependencies")
    private val assignment = Regex("""(\w+)\s*=\s*(['"])([\w./+-]+)\2""")
    private val dependency = Regex("""classpath\s+(['"])([\w.:-]+)\1""")
    private val apply = Regex("""apply\s+plugin\s*:\s*(['"])net\.minecraftforge\.gradle\.forge\1""")
    private val forgeRepo = Regex("""url\s*=\s*(['"])https://maven\.minecraftforge\.net/?\1""")
    private val token = Regex("""//[^\r\n]*|/\*[\s\S]*?\*/|'[^'\\$\r\n]*'|"[^"\\$\r\n]*"|[ \t]+|\r?\n|[{};]|[\w.:=()]+""")

    fun script(source: String): Rewrite {
        val scope = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val edits = mutableListOf<Pair<IntRange, Edit>>()
        var start = -1
        var end = 0
        fun once(key: String) = require(seen.add(key)) { "Repeated Gradle declaration: $key" }
        fun statement(open: Boolean) {
            if (start < 0) {
                require(!open) { "Anonymous Gradle block" }
                return
            }
            val range = start until end
            val text = source.substring(range)
            start = -1
            val parent = scope.lastOrNull().orEmpty()
            fun key(child: String) = if (parent.isEmpty()) child else "$parent.$child"
            fun replace(after: String) {
                edits += range to Edit(Rule.BUILD, 1 + source.take(range.first).count { it == '\n' }, text, after)
            }
            if (open) {
                val block = key(text)
                require(block in blocks) { "Unsupported Gradle block: $block" }
                if (block == "minecraft") require("plugin" in seen) { "Apply Forge before minecraft" }
                once(block)
                scope += block
                return
            }
            val setting = assignment.matchEntire(text)
            when {
                parent == "buildscript.repositories" && text == "mavenCentral()" -> once(key("central"))
                parent == "buildscript.repositories.maven" && forgeRepo.matches(text) -> once(key("url"))
                parent == "buildscript.dependencies" -> {
                    val value = dependency.matchEntire(text)?.groupValues?.get(2)
                    require(value != null && fg21.any { value == group + it }) { "Unsupported ForgeGradle classpath" }
                    once(key("classpath"))
                    replace("classpath '$group$fg12'")
                }
                parent.isEmpty() && apply.matches(text) -> {
                    require("buildscript.dependencies.classpath" in seen) { "Missing preceding ForgeGradle classpath" }
                    once("plugin")
                    replace("apply plugin: 'forge'")
                }
                setting != null -> {
                    val field = key(setting.groupValues[1])
                    val value = setting.groupValues[3]
                    once(field)
                    when (field) {
                        "minecraft.version" -> {
                            require(value in setOf("1.8.9-11.15.1.2318-1.8.9", "1.8.9-11.15.1.2318")) {
                                "Expected Forge 1.8.9 build 2318"
                            }
                            replace("version = '$target'")
                        }
                        "minecraft.mappings" -> {
                            require(value == "stable_22") { "Only stable_22 mappings are proven" }
                            replace("")
                        }
                        "minecraft.runDir" -> require(value == "run") { "Unsupported run directory" }
                        "version", "group", "archivesBaseName" -> Unit
                        "sourceCompatibility", "targetCompatibility" -> require(value == "1.8") { "Expected Java 8" }
                        else -> error("Unsupported Gradle assignment: $field")
                    }
                }
                else -> error("Unsupported statement in ${parent.ifEmpty { "root" }}: $text")
            }
        }
        var at = 0
        while (at < source.length) {
            val match = token.matchAt(source, at) ?: error("Unsupported Groovy syntax at offset $at")
            val part = match.value
            when {
                part == "{" -> statement(true)
                part == "}" -> {
                    statement(false)
                    require(scope.isNotEmpty()) { "Unmatched closing brace" }
                    scope.removeAt(scope.lastIndex)
                }
                part == ";" || part.endsWith('\n') -> statement(false)
                part.isBlank() || part.startsWith("//") || part.startsWith("/*") -> Unit
                else -> {
                    if (start < 0) start = at
                    end = match.range.last + 1
                }
            }
            at = match.range.last + 1
        }
        statement(false)
        require(scope.isEmpty()) { "Unclosed Gradle block" }
        val required = setOf("buildscript.dependencies.classpath", "plugin", "minecraft.version", "minecraft.mappings")
        require(seen.containsAll(required)) { "Missing declarations: ${required - seen}" }
        require("buildscript.repositories.maven" !in seen || "buildscript.repositories.maven.url" in seen) {
            "Missing Forge repository URL"
        }
        fun checkVersion(text: String, expected: String) {
            require(LegacyForgeGradleEvidence.inspect(text).minecraftVersions == setOf(expected)) {
                "Cannot prove a unique Forge $expected SDK"
            }
        }
        checkVersion(source, "1.8.9")
        val output = StringBuilder(source)
        for ((range, edit) in edits.asReversed()) output.replace(range.first, range.last + 1, edit.after)
        checkVersion(output.toString(), "1.7.10")
        return Rewrite(output.toString(), edits.map { it.second })
    }

    fun settings(text: String): Rewrite {
        require(Regex("""(?:rootProject\.name\s*=\s*(['"])[\w.-]+\1)?""").matches(text.trim())) {
            "Only a literal rootProject.name is supported"
        }
        return Rewrite(text)
    }

    fun properties(text: String): Rewrite {
        require(text.lineSequence().all {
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
            require('=' in line && props.put(key, value) == null) { "Ambiguous wrapper property: $key" }
            when (key) {
                "distributionBase", "zipStoreBase" -> require(value == "GRADLE_USER_HOME")
                "distributionPath", "zipStorePath" -> require(value == "wrapper/dists")
                "distributionUrl", "distributionSha256Sum" -> Unit
                else -> error("Unsupported wrapper property: $key")
            }
        }
        val url = props.getValue("distributionUrl")
        val version = digests.keys.singleOrNull {
            url.replace("\\:", ":") == "https://services.gradle.org/distributions/gradle-$it-bin.zip"
        } ?: error("Unsupported Gradle distribution")
        val checksum = props["distributionSha256Sum"]
        require(checksum == null || checksum == digests.getValue(version)) { "Wrong Gradle distribution hash" }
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
