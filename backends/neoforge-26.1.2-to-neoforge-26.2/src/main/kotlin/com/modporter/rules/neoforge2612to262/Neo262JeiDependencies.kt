package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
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
    private val readers = setOf(
        "property", "findProperty", "getProperty", "hasProperty", "gradleProperty", "getAt", "getProperties",
    )
    private val opaque = setOf(
        "properties", "extraProperties", "extra", "ext", "setProperty", "putAt", "setProperties",
        "invokeMethod", "metaClass", "getMetaClass", "evaluate", "propertyMissing", "apply",
        "gradlePropertiesPrefixedBy", "getExtraProperties", "getExtensions", "getDynamicObject", "getAsDynamicObject",
    )
    private val otherScopes = setOf("compileOnly", "runtimeOnly", "implementation", "localRuntime")

    fun migrate(
        dir: Path,
        scripts: Map<Path, GradleDslDocument>,
        properties: String,
        refusals: MutableList<RuleRefusal>,
    ): String {
        val build = dir.resolve(Neo262Scripts.GROOVY_BUILD)
        val script = scripts[build] ?: return properties
        val first = script.tokens.firstOrNull {
            it.kind != GradleDslTokenKind.LINE_COMMENT && GROUP in it.text && MC in it.text
        }
            ?: return properties
        val line = script.source.take(first.startOffset).count { it == '\n' } + 1
        val declarations = script.statementsIn("dependencies").map { it.rawText }
        fun refuse(reason: String): String {
            refusals += RuleRefusal(REFUSAL, build, line, reason)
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
                (if (COMMON in declarations) setOf(COMMON, API, RUNTIME) else setOf(API, RUNTIME)) to "30.48.0.244"
            else -> return refuse("Unverified JEI Minecraft and library version pair.")
        }
        if (!provesBindings(script, expected) ||
            scripts.any { (path, other) -> path != build && !exclusive(other, emptySet()) }
        ) return refuse("Expected the reviewed JEI compileOnly and localRuntime declarations with exclusive property ownership.")

        return property.replace(properties) { m ->
            val value = if (m.groupValues[2] == MC) Neo262Rules.TARGET_MC_VERSION else target
            m.groupValues[1] + value + m.groupValues[4]
        }
    }

    private fun provesBindings(script: GradleDslDocument, expected: Set<String>): Boolean {
        val dependencies = script.blocks("dependencies").singleOrNull() ?: return false
        if (dependencies.qualifiedHeader != "dependencies" || dependencies.closureParameters.isNotEmpty()) return false
        val wiring = script.statementsIn("configurations").singleOrNull { it.rawText == EXTENDS } ?: return false
        val allowed = wiring.tokens.mapTo(mutableSetOf()) { it.startOffset }
        val remaining = expected.toMutableSet()
        for (declaration in dependencies.statements) {
            if (declaration.trailingBlock != null || declaration.tokens.size != 2) return false
            val (scope, argument) = declaration.tokens
            if (remaining.remove(declaration.rawText)) {
                allowed += argument.startOffset
            } else {
                if (scope.text !in otherScopes || argument.quoteStyle != GradleStringQuoteStyle.DOUBLE ||
                    argument.text.count { it == ':' } != 2
                ) return false
            }
            allowed += scope.startOffset
        }
        return remaining.isEmpty() && exclusive(script, allowed)
    }

    // Accept only a proven literal (possibly concatenated) key for independent reads.
    // Escapes, variables, nested calls and map/extra-property access are not ownership proof.
    private fun independentRead(tokens: List<GradleDslToken>, index: Int, dialect: GradleDslDialect): Boolean {
        var i = index + 1
        if (tokens.getOrNull(i++)?.text != "(") return false
        val key = StringBuilder()
        while (i < tokens.size) {
            val part = tokens[i++]
            if ('\\' in part.text) return false
            key.append(part.unquotedLiteralOrNull(dialect) ?: return false)
            when (tokens.getOrNull(i++)?.text) {
                ")" -> return key.toString() !in setOf(MC, VERSION)
                "+" -> continue
                else -> return false
            }
        }
        return false
    }

    private fun independentInterpolation(expression: String, dialect: GradleDslDialect): Boolean {
        val (tokens, diagnostics) = GradleDslParser.lex(expression, dialect)
        if (diagnostics.isNotEmpty() || tokens.isEmpty()) return false
        // A fixed environment variable does not read the project's property map.
        if (tokens.size == 7 && tokens.take(6).map { it.text } == listOf("System", ".", "getenv", "(", ")", ".")) {
            return tokens.last().kind == GradleDslTokenKind.IDENTIFIER
        }
        return tokens.size % 2 == 1 && tokens.withIndex().all { (index, token) ->
            if (index % 2 == 1) token.kind == GradleDslTokenKind.DOT
            else token.kind == GradleDslTokenKind.IDENTIFIER && token.text !in readers && token.text !in opaque
        }
    }

    private fun exclusive(script: GradleDslDocument, allowed: Set<Int>): Boolean {
        if (!script.isBalanced) return false
        val tokens = script.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        for ((index, token) in tokens.withIndex()) {
            if (token.startOffset in allowed) continue
            val text = token.text
            if (GROUP in text || MC in text || VERSION in text || "localRuntime" in text) return false
            if (text in readers && !independentRead(tokens, index, script.dialect)) return false
            if (text in opaque || text == "/" || text == "\\" || token.kind == GradleDslTokenKind.UNKNOWN) return false
            if (text in setOf("project", "rootProject", "delegate", "this") &&
                tokens.getOrNull(index + 1)?.text in setOf("[", ".&", ".@", "?.[")
            ) return false
            if (text in setOf(".", "?.") && tokens.getOrNull(index + 1)?.kind == GradleDslTokenKind.STRING) return false
            if (text == "[" && tokens.getOrNull(index - 1)?.kind == GradleDslTokenKind.IDENTIFIER) return false
            for (span in token.interpolations) {
                val expression = span.slice(script.source).removePrefix("$").removeSurrounding("{", "}")
                if (!independentInterpolation(expression, script.dialect)) return false
            }
        }
        // A newline after an unbraced condition can make an apparently top-level block conditional.
        return script.allStatements.none {
            it.tokens.firstOrNull()?.text in setOf("if", "else", "for", "while", "switch") && it.trailingBlock == null
        }
    }
}
