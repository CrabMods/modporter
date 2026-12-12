package com.modporter.rules.legacy

import com.modporter.platforms.LegacyForgeGradleEvidence
import com.modporter.platforms.SourceMask
import java.io.StringReader
import java.util.Properties

/** Relocate supported ForgeGradle Groovy DSL declarations without evaluating the input. */
internal object Forge1710To189GradleBuild {
    const val forgeVersion = "1.8.9-11.15.1.2318-1.8.9"
    const val forgeGradleVersion = "2.1-20211118.174922-42"
    const val mappings = "stable_22"
    const val forgeRepository = "https://maven.minecraftforge.net"

    private val classpath = Regex("""(?m)^[ \t]*classpath[ \t]+(['"])net\.minecraftforge\.gradle:ForgeGradle:1\.2-SNAPSHOT\1[ \t]*$""")
    private val plugin = Regex("""(?m)^[ \t]*apply[ \t]+plugin[ \t]*:[ \t]*(['"])forge\1[ \t]*$""")
    private val repo = Regex("""(?m)^[ \t]*url[ \t]*=[ \t]*(['"])https?://(?:files\.minecraftforge\.net/maven|maven\.minecraftforge\.net)/?\1[ \t]*$""")
    private val minecraft = Regex("""(?m)^minecraft[ \t]*\{""")
    private val existingMappings = Regex("""\bmappings\b""")
    private val oldAssetDir = Regex("""(?m)^[ \t]*assetDir[ \t]*=[ \t]*(['"])[A-Za-z0-9_][A-Za-z0-9_/-]*/assets\1[ \t]*(?=\r?$)""")
    private val assetDirReference = Regex("""\bassetDir\b""")
    fun minecraftProperties(properties: String, build: String): String {
        val code = SourceMask.mask(build)
        val names = Regex("""(?m)^[ \t]*(minecraft_version|minecraftVersion|mc_version|mcVersion)[ \t]*[=:][ \t]*([^\r\n]+)""")
        val values = names.findAll(properties).groupBy { it.groupValues[1] }
        val suffix = Regex("""(?m)^([ \t]*version[ \t]*[=:][ \t]*[\w.+-]+-mc)1\.7\.10(?=[ \t]*\r?$)""")
        val projectVersion = Regex("""(?m)^[ \t]*version[ \t]*[=:]""")
        val adjusted = if (projectVersion.findAll(properties).count() == 1 &&
            Regex("""\bproject\.version\b""").containsMatchIn(code)) {
            suffix.replace(properties) { it.groupValues[1] + "1.8.9" }
        } else properties
        return names.replace(adjusted) { property ->
            val key = property.groupValues[1]
            if (values[key]?.size == 1 && property.groupValues[2].trim() == "1.7.10" &&
                Regex("""\bproject\.$key\b""").containsMatchIn(code)) property.value.replace("1.7.10", "1.8.9")
            else property.value
        }
    }

    private val explicitJava = Regex("""(?m)^[ \t]*(sourceCompatibility|targetCompatibility)\b""")
    private val javaLiteral = Regex("""(?m)^[ \t]*(sourceCompatibility|targetCompatibility)[ \t]*=[ \t]*(['"])1\.[678]\2[ \t]*$""")

    // FG 2.1's jar task visits each output path separately; pointing both main
    // outputs at the same directory emits duplicate classes and resources.
    private val mergedOutput = Regex(
        """(?m)^[ \t]*sourceSets[ \t]*\{[ \t]*\r?\n[ \t]*main[ \t]*\{[ \t]*output\.resourcesDir[ \t]*=[ \t]*output\.classesDir[ \t]*\}[ \t]*\r?\n[ \t]*\}[ \t]*$"""
    )
    private val mainOutputAlias = Regex("""\boutput\.resourcesDir[ \t]*=[ \t]*output\.classesDir\b""")

    private const val apiOutput = "from(sourceSets.api.output)"
    private val officialGradle = Regex("""https?://(?:services|downloads)\.gradle\.org/distributions/gradle-(\d+)\.(\d+)(?:\.\d+)?-(bin|all)\.zip""")
    private val wrapperProperty = Regex("""(?m)^[ \t]*(distributionUrl|distributionSha256Sum)[ \t]*[:=][^\r\n]*""")
    private val gradle27Checksums = mapOf(
        "bin" to "cde43b90945b5304c43ee36e58aab4cc6fb3a3d5f9bd9449bb1709a68371cb06",
        "all" to "2ba0aaa11a3e96ec0af31d532d808e1f09cc6dcad0954e637902a1ab544b9e60"
    )

    /**
     * The `api` source set is compiled with the mod, and the mod's classes link against it at runtime; ForgeGradle
     * 2.1's jar task packages only `main`. Ship the api classes (FML deduplicates `@API` packages across mods) and
     * the non-Java files kept beside them, such as API licenses. Returns null when already present.
     */
    fun apiPackaging(source: String): Edit? {
        if (apiOutput in SourceMask.mask(source, literals = false)) return null
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val block = listOf(
            "jar {",
            "    $apiOutput",
            "    from(sourceSets.api.java.srcDirs) {",
            "        exclude '**/*.java'",
            "    }",
            "}"
        ).joinToString(newline)
        val line = source.count { it == '\n' } + 1
        return Edit(line, "", (if (source.endsWith(newline)) "" else newline) + newline + block + newline)
    }

    data class Edit(val line: Int, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>, val unsupported: String? = null)

    /** Use the target MDK's Gradle release for public wrappers predating it. */
    fun rewriteWrapper(source: String): Result {
        val properties = Properties().apply { load(StringReader(source)) }
        val distribution = officialGradle.matchEntire(properties.getProperty("distributionUrl").orEmpty())
            ?: return Result(source, emptyList())
        val (major, minor, archive) = distribution.destructured
        if (major.toInt() > 2 || major.toInt() == 2 && minor.toInt() >= 7) return Result(source, emptyList())
        val entries = wrapperProperty.findAll(source).toList()
        if (entries.count { it.groupValues[1] == "distributionUrl" } != 1 ||
            entries.count { it.groupValues[1] == "distributionSha256Sum" } > 1) {
            return Result(source, emptyList(), "Ambiguous Gradle wrapper properties")
        }
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val url = "distributionUrl=https\\://services.gradle.org/distributions/gradle-2.7-$archive.zip"
        val checksum = "distributionSha256Sum=${gradle27Checksums.getValue(archive)}"
        val edits = entries.map { entry ->
            val indentation = entry.value.takeWhile { it == ' ' || it == '\t' }
            val after = indentation + if (entry.groupValues[1] == "distributionUrl") url else checksum
            entry.range to Edit(source.take(entry.range.first).count { it == '\n' } + 1, entry.value, after)
        }.toMutableList()
        if (entries.none { it.groupValues[1] == "distributionSha256Sum" }) {
            val separator = if (source.endsWith(newline)) "" else newline
            edits += (source.length until source.length) to
                Edit(source.count { it == '\n' } + 1, "", separator + checksum + newline)
        }
        val generated = edits.sortedByDescending { it.first.first }.fold(source) { text, (range, edit) ->
            text.replaceRange(range.first, range.last + 1, edit.after)
        }
        return Result(generated, edits.map { it.second })
    }

    fun rewrite(source: String, propertiesSource: String = "", propertyFiles: (String) -> String? = { null }): Result {
        val facts = LegacyForgeGradleEvidence.inspect(source, propertiesSource, propertyFiles)
        if (facts.minecraftVersions == setOf("1.8.9") && source.contains("ForgeGradle:$forgeGradleVersion")) {
            // Idempotence only. Evidence still comes from the strict target build, not this detection.
            return Result(source, emptyList())
        }
        fun unsupported(reason: String) = Result(source, emptyList(), reason)
        if (facts.minecraftVersions != setOf("1.7.10")) return unsupported("No unique statically resolved Forge 1.7.10 SDK")
        val uncommented = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        fun guarded(pattern: Regex, keyword: String, input: String = uncommented, offset: Int = 0): List<IntRange> =
            pattern.findAll(input).mapNotNull { match ->
                val start = offset + match.range.first
                val firstCode = match.value.indexOfFirst { it != ' ' && it != '\t' }
                if (firstCode < 0 || !code.startsWith(keyword, start + firstCode)) null
                else start..(offset + match.range.last)
            }.toList()

        val dependency = guarded(classpath, "classpath").singleOrNull() ?: return unsupported("Unsupported ForgeGradle 1.2 declaration")
        val pluginStatement = guarded(plugin, "apply").singleOrNull() ?: return unsupported("Unsupported Forge plugin application")
        val repository = guarded(repo, "url").singleOrNull() ?: return unsupported("Unsupported Forge Maven repository declaration")
        val forge = minecraft.findAll(code).singleOrNull() ?: return unsupported("Unsupported minecraft configuration count")
        var braceDepth = 1
        val end = (forge.range.last + 1 until code.length).firstOrNull {
            when (code[it]) {
                '{' -> braceDepth++
                '}' -> braceDepth--
            }
            braceDepth == 0
        } ?: return unsupported("Unclosed minecraft configuration")
        val start = forge.range.last + 1
        val body = code.substring(start, end)
        if (existingMappings.containsMatchIn(body)) return unsupported("Existing mappings require a separate migration")
        // ForgeGradle 2.1 owns the asset cache; it no longer exposes the 1.x assetDir setter.
        val assets = guarded(oldAssetDir, "assetDir", uncommented.substring(start, end), start)
            .filter { range ->
                val preceding = code.substring(start, range.first)
                preceding.count { it == '{' } == preceding.count { it == '}' }
            }
        val references = assetDirReference.findAll(code).count()
        if (references > 1 || references != assets.size) {
            return unsupported("A custom or reused legacy assetDir needs review")
        }
        val knownJava = javaLiteral.findAll(uncommented).filter {
            val preceding = code.substring(0, it.range.first)
            preceding.count { ch -> ch == '{' } == preceding.count { ch -> ch == '}' } &&
                guarded(javaLiteral, it.groupValues[1]).contains(it.range)
        }.toList()
        if (explicitJava.findAll(code).count() != knownJava.size ||
            knownJava.map { it.groupValues[1] }.distinct().size != knownJava.size) {
            return unsupported("Existing Java compatibility configuration requires a separate migration")
        }
        val sdk = facts.sdk?.range ?: return unsupported("Unsupported or ambiguous minecraft version assignment")
        val lineStart = source.lastIndexOf('\n', sdk.first - 1) + 1
        val inlineSdk = source.substring(lineStart, sdk.first).isNotBlank()
        val sdkEditRange = (if (inlineSdk) sdk.first else lineStart)..sdk.last

        fun replace(range: IntRange, statement: (String) -> String): Pair<IntRange, Edit> {
            val original = source.substring(range.first, range.last + 1)
            val indentation = original.takeWhile { it == ' ' || it == '\t' }
            val output = indentation + statement(indentation)
            return range to Edit(source.take(range.first).count { it == '\n' } + 1, original, output)
        }
        val merged = mergedOutput.findAll(code).toList()
        if (merged.size > 1 || mainOutputAlias.findAll(code).count() != merged.size) {
            return unsupported("Ambiguous class/resource output alias requires a separate migration")
        }
        // ForgeGradle 1.x bundled an optional upload plugin which 2.1 no longer ships.
        // Keep its task and configuration intact, but only request it for a publication
        // invocation. Never change artifacts, test dependencies, or other plugin tasks here.
        val optionalPublishing = mutableListOf<Pair<IntRange, Edit>>()
        val uploads = Regex("""(?m)^apply[ \t]+plugin[ \t]*:[ \t]*(['"])curseforge\1[ \t]*(?=\r?$)""")
            .findAll(uncommented).filter { code.startsWith("apply", it.range.first) }.toList()
        if (uploads.isNotEmpty()) {
            if (uploads.size != 1 || "modporterLegacyUpload" in code) return unsupported("Ambiguous old upload plugin")
            val block = Regex("""(?m)^curse\s*\{""").findAll(code).singleOrNull()
                ?: return unsupported("Unrecognized old upload task configuration")
            var level = 1
            var close = block.range.last + 1
            while (close < code.length && level > 0) {
                when (code[close++]) { '{' -> level++; '}' -> level-- }
            }
            if (level != 0 || block.range.first < uploads.single().range.last) {
                return unsupported("Unbalanced or misplaced publication block")
            }
            val body = code.substring(block.range.last + 1, close - 1)
            // Older releases also use declarative upload metadata. SourceMask has
            // removed the string literals, including multiline changelogs.
            val metadata = Regex("""(?:apiKey|projectId|changelog|releaseType|gameVersion|displayName)\s*=\s*(?:[A-Za-z_]\w*(?:\.\w+)*)?|relatedProject\s*:\s*""")
            val statements = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (!Regex("""^\s*doFirst\s*\{""").containsMatchIn(body) &&
                !(statements.isNotEmpty() && statements.all { metadata.matches(it) })) {
                return unsupported("Old publication block is not an isolated task action")
            }
            val references = Regex("""(?m)^curse\.dependsOn[ \t]+[A-Za-z_]\w*[ \t]*(?=\r?$)""")
                .findAll(code).map { it.range }.toList()
            val config = block.range.first until close
            if (Regex("""\bcurse\b""").findAll(code).any { ref ->
                    ref.range.first !in config && references.none { ref.range.first in it } }) {
                return unsupported("Upload task is referenced from another action")
            }
            val plugin = uploads.single().range
            optionalPublishing += replace(plugin) {
                "def modporterLegacyUpload = gradle.startParameter.taskNames.any { it.tokenize(':').last() == 'curse' }" +
                    newline + "if (modporterLegacyUpload) { " + source.substring(plugin) + " }"
            }
            for (range in listOf(config) + references) {
                optionalPublishing += replace(range) {
                    "if (modporterLegacyUpload) {" + newline + source.substring(range) + newline + "}"
                }
            }
        }
        val archives = Regex("""(?m)^archivesBaseName[ \t]*=[ \t]*(['"])[A-Za-z0-9_. -]+-1\.7\.10\1[ \t]*(?=\r?$)""")
            .findAll(uncommented).filter { code.startsWith("archivesBaseName", it.range.first) }.toList()
        if (archives.size == 1) {
            val range = archives.single().range
            optionalPublishing += replace(range) { source.substring(range).replace("-1.7.10", "-1.8.9") }
        }
        val changes = optionalPublishing + listOf(
            replace(dependency) { "classpath 'net.minecraftforge.gradle:ForgeGradle:$forgeGradleVersion'" },
            replace(pluginStatement) { indent ->
                val missing = listOf("sourceCompatibility", "targetCompatibility")
                    .filter { key -> knownJava.none { it.groupValues[1] == key } }
                // Java sources are emitted as UTF-8. Do not depend on the system code page of javac.
                val encoding = if (Regex("""\bencoding\b""").containsMatchIn(code)) emptyList()
                    else listOf("tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }")
                (listOf("apply plugin: 'net.minecraftforge.gradle.forge'") + missing.map { "$it = '1.8'" } + encoding)
                    .joinToString(newline + indent)
            },
            replace(repository) { "url = '$forgeRepository'" },
            replace(sdkEditRange) { indent ->
                val separator = if (inlineSdk) "; " else newline + indent
                "version = '$forgeVersion'" + separator + "mappings = '$mappings'"
            }
        ) + knownJava.mapNotNull { current ->
            val key = current.groupValues[1]
            if ("1.8" in current.value) null else replace(current.range) { "$key = '1.8'" }
        } + (merged.map { it.range } + assets).map { range ->
            val line = source.take(range.first).count { it == '\n' } + 1
            range to Edit(line, source.substring(range), "")
        }
        val result = changes.sortedByDescending { it.first.first }.fold(source) { output, (range, edit) ->
            output.replaceRange(range.first, range.last + 1, edit.after)
        }
        check(LegacyForgeGradleEvidence.inspect(result, propertiesSource, propertyFiles).minecraftVersions == setOf("1.8.9"))
        return Result(result, changes.sortedBy { it.first.first }.map { it.second })
    }
}
