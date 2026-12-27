package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** A reviewed Maven coordinate pair. Only the dedicated Groovy property binding is in scope. */
internal object Neo262JeiDependencies {
    const val RULE = "neo262-jei-development-coordinates"
    const val REFUSAL = "neo262-refuse-jei-development-coordinates"

    private const val GROUP = "mezz.jei:jei-"
    private const val MC = "jei_minecraft"
    private const val VERSION = "jei_version"
    private const val COMMON = "compileOnly \"mezz.jei:jei-\${jei_minecraft}-common-api:\${jei_version}\""
    private const val API = "compileOnly \"mezz.jei:jei-\${jei_minecraft}-neoforge-api:\${jei_version}\""
    private const val RUNTIME = "localRuntime \"mezz.jei:jei-\${jei_minecraft}-neoforge:\${jei_version}\""
    private const val EXTENDS = "runtimeClasspath.extendsFrom localRuntime"
    private val property = Regex("""(?m)^([ \t]*(jei_minecraft|jei_version)[ \t]*=[ \t]*)([0-9.]+)([ \t]*)$""")
    private val key = Regex("""[ \t]*(jei_minecraft|jei_version)(?=[ \t:=]|$).*""")
    private val otherDependency = Regex(
        """(?:compileOnly|runtimeOnly|implementation|localRuntime) "[\w.-]+:[\w.${'$'}{}-]+:[\w.${'$'}{}:+-]+""""
    )
    private val stringOrComment = Regex("""'[^'\\]*'|"[^"\\]*"|//.*""")
    private val controlFlow = Regex("""(?:if|else|for|while|switch)\b.*""")

    fun migrate(
        dir: Path,
        scripts: Map<Path, String>,
        properties: String,
        refusals: MutableList<RuleRefusal>,
    ): String {
        val build = dir.resolve("build.gradle")
        val script = scripts[build] ?: return properties
        val lines = script.lines().map(String::trim).map { if (it.startsWith("//")) "" else it }
        val first = lines.indexOfFirst { GROUP in it && MC in it }
        if (first < 0) return properties

        fun refuse(reason: String): String {
            refusals += RuleRefusal(REFUSAL, build, first + 1, reason)
            return properties
        }

        val entries = property.findAll(properties).toList()
        val values = entries.associate { it.groupValues[2] to it.groupValues[3] }
        if (entries.size != 2 || values.size != 2 || properties.lines().count(key::matches) != 2 ||
            properties.lineSequence().any { it.endsWith('\\') || '\\' in it.substringBefore('=') }
        ) return refuse("Expected one unescaped literal assignment each for $MC and $VERSION.")

        val pair = values[MC] to values[VERSION]
        // Preserve the release line with the additional config dependency and its existing API scopes.
        val (expected, target) = when (pair) {
            "26.1.2" to "29.5.0.24", "26.1.2" to "29.5.0.26", "26.1.2" to "29.5.0.28",
            "26.1.2" to "29.6.2.31", "26.2" to "30.7.0.41" -> setOf(COMMON, API, RUNTIME) to "30.7.0.41"
            "26.1.2" to "29.43.0.106", "26.1.2" to "29.47.0.110", "26.2" to "30.48.0.244" ->
                (if (COMMON in lines) setOf(COMMON, API, RUNTIME) else setOf(API, RUNTIME)) to "30.48.0.244"
            else -> return refuse("Unverified JEI Minecraft and library version pair: $pair.")
        }
        if (scripts.any { (path, text) -> path != build && (GROUP in text || MC in text || VERSION in text) } ||
            !provesBindings(lines, expected)
        ) return refuse("Expected the reviewed JEI compileOnly and localRuntime declarations with exclusive property ownership.")

        return property.replace(properties) { m ->
            val value = if (m.groupValues[2] == MC) Neo262Rules.TARGET_MC_VERSION else target
            m.groupValues[1] + value + m.groupValues[4]
        }
    }

    // Deliberately accept a small line-oriented Groovy subset. Reject nested or commented-out
    // bindings, shadowing, secondary uses and configuration changes before editing either property.
    private fun provesBindings(lines: List<String>, expected: Set<String>): Boolean {
        val remaining = expected.toMutableSet()
        var depth = 0
        var block = ""
        var wired = false
        var dependencyBlocks = 0
        for (line in lines) {
            if (line.isEmpty()) continue
            val code = stringOrComment.replace(line, "").trimEnd()
            if ("'''" in line || "\"\"\"" in line || code.any { it in "/\\'\"" } ||
                code.startsWith("apply ") || code.startsWith("apply(") ||
                controlFlow.matches(code) && !code.endsWith('{')
            ) return false
            if (depth == 0) {
                block = line
                if (block == "dependencies {") dependencyBlocks++
            }
            when {
                line == EXTENDS -> {
                    if (depth != 1 || block != "configurations {" || wired) return false
                    wired = true
                }
                GROUP in line || MC in line || VERSION in line -> {
                    if (depth != 1 || block != "dependencies {" || !remaining.remove(line)) return false
                }
                depth == 1 && block == "dependencies {" && otherDependency.matches(line) -> continue
                "localRuntime" in line || depth == 1 && block == "dependencies {" && line != "}" -> return false
            }
            depth += code.count { it == '{' } - code.count { it == '}' }
            if (depth < 0) return false
        }
        return depth == 0 && dependencyBlocks == 1 && wired && remaining.isEmpty()
    }
}
