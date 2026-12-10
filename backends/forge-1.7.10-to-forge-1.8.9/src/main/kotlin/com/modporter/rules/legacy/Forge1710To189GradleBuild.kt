package com.modporter.rules.legacy

import com.modporter.platforms.LegacyForgeGradleEvidence
import com.modporter.platforms.SourceMask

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
    private val explicitJava = Regex("""(?m)^[ \t]*(sourceCompatibility|targetCompatibility)\b""")
    private val javaLiteral = Regex("""(?m)^[ \t]*(sourceCompatibility|targetCompatibility)[ \t]*=[ \t]*(['"])1\.[678]\2[ \t]*$""")

    // FG 2.1's jar task visits each output path separately; pointing both main
    // outputs at the same directory emits duplicate classes and resources.
    private val mergedOutput = Regex(
        """(?m)^[ \t]*sourceSets[ \t]*\{[ \t]*\r?\n[ \t]*main[ \t]*\{[ \t]*output\.resourcesDir[ \t]*=[ \t]*output\.classesDir[ \t]*\}[ \t]*\r?\n[ \t]*\}[ \t]*$"""
    )
    private val mainOutputAlias = Regex("""\boutput\.resourcesDir[ \t]*=[ \t]*output\.classesDir\b""")

    data class Edit(val line: Int, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>, val unsupported: String? = null)

    fun rewrite(source: String, propertiesSource: String = ""): Result {
        val facts = LegacyForgeGradleEvidence.inspect(source, propertiesSource)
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
        val changes = listOf(
            replace(dependency) { "classpath 'net.minecraftforge.gradle:ForgeGradle:$forgeGradleVersion'" },
            replace(pluginStatement) { indent ->
                val missing = listOf("sourceCompatibility", "targetCompatibility")
                    .filter { key -> knownJava.none { it.groupValues[1] == key } }
                (listOf("apply plugin: 'net.minecraftforge.gradle.forge'") + missing.map { "$it = '1.8'" })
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
        check(LegacyForgeGradleEvidence.inspect(result, propertiesSource).minecraftVersions == setOf("1.8.9"))
        return Result(result, changes.sortedBy { it.first.first }.map { it.second })
    }
}
