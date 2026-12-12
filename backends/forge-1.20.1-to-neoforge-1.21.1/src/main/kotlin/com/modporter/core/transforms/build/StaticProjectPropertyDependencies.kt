package com.modporter.core.transforms.build

/**
 * Recognizes a narrow Groovy Gradle dependency shape. Inferred coordinates are only
 * diagnostic hints: local gradle.properties cannot prove Gradle's effective graph.
 */
internal object StaticProjectPropertyDependencies {
    const val RULE_ID = "build-dependency-static-project-property"

    data class Declaration(
        val line: Int,
        val configuration: String,
        val original: String,
        val propertyNames: Set<String>,
        val inferredNotation: String?
    ) {
        /** Never expose raw values: gradle.properties may also contain private inputs. */
        fun unverified(file: String): String {
            val detail = if (inferredNotation != null) {
                "local literal properties do not prove the effective source dependency"
            } else {
                "a same-file literal is missing, duplicate or not statically safe"
            }
            return "$file:$line [$RULE_ID] $configuration dependency uses a property in its artifact identity " +
                "(${propertyNames.joinToString(", ")}; $detail); existing dependency behavior unchanged. " +
                "Resolve the exact source dependency and verify a target binding in the same configuration."
        }
    }

    private val statement = Regex(
        """(?m)^[ \t]*(implementation|api|compileOnly|compileOnlyApi|runtimeOnly|annotationProcessor)""" +
            """(?:[ \t]+"([^"\r\n]+)"|[ \t]*\([ \t]*"([^"\r\n]+)"[ \t]*\)|[ \t]+fg\.deobf\([ \t]*"([^"\r\n]+)"[ \t]*\))[ \t]*;?[ \t]*(?://[^\r\n]*)?(?=\r?$)"""
    )
    private val simpleProperty = Regex("""\x24\{project\.([A-Za-z_][A-Za-z0-9_]*)}""")
    private val token = Regex("""[A-Za-z0-9_][A-Za-z0-9_.+-]*""")
    // Alternate property assignment spelling contributes to ambiguity as a duplicate.
    private val property = Regex("""^[ \t]*([A-Za-z_][A-Za-z0-9_]*)(?=[ \t:=]|$)(.*)$""")
    private val propertyValue = Regex("""[ \t]*=[ \t]*([A-Za-z0-9_][A-Za-z0-9_.+-]*)[ \t]*""")

    fun find(build: String, properties: String): List<Declaration> {
        val model = GroovyMask(build).read() ?: return emptyList()
        val depth = IntArray(build.length + 1)
        for (i in model.indices) {
            depth[i + 1] = depth[i] + when (model[i]) { '{' -> 1; '}' -> -1; else -> 0 }
            if (depth[i + 1] < 0) return emptyList()
        }
        if (depth.last() != 0) return emptyList()
        val dependencyBlocks = Regex("""(?m)^[ \t]*dependencies[ \t]*\{""").findAll(model)
            .filter { depth[it.range.last] == 0 }
            .mapNotNull { block ->
                val start = block.range.last + 1
                val end = (start until model.length).firstOrNull { model[it] == '}' && depth[it] == 1 }
                if (end != null) start until end else null
            }.toList()
        if (dependencyBlocks.isEmpty()) return emptyList()

        val pairs = mutableMapOf<String, MutableList<String?>>()
        val propertyLines = properties.lineSequence().toList()
        // With escaped property keys or continuations we cannot prove a unique local value.
        val uncertainLines = propertyLines.any { line ->
            val visible = line.trimStart()
            !visible.startsWith("#") && !visible.startsWith("!") && visible.contains('\\')
        }
        if (!uncertainLines) for (line in propertyLines) {
            val m = property.matchEntire(line) ?: continue
            val value = propertyValue.matchEntire(m.groupValues[2])?.groupValues?.get(1)
            pairs.getOrPut(m.groupValues[1]) { mutableListOf() }.add(value)
        }

        return statement.findAll(build).mapNotNull { m ->
            val start = m.range.first
            if (depth[start] != 1 || dependencyBlocks.none { start in it }) return@mapNotNull null
            val config = m.groups[1]!!
            if (model.substring(config.range.first, config.range.last + 1) != config.value) return@mapNotNull null
            val notation = (2..4).firstNotNullOfOrNull { m.groups[it]?.value } ?: return@mapNotNull null
            val parts = notation.split(':')
            if (parts.size != 3 || !token.matches(parts[0]) || !simpleProperty.containsMatchIn(parts[1])) {
                return@mapNotNull null
            }
            // No arithmetic, execution, unbraced dollar, unrelated variable, classifier or escape.
            if (parts.drop(1).any { !token.matches(simpleProperty.replace(it, "X")) }) return@mapNotNull null
            val names = simpleProperty.findAll(notation).map { it.groupValues[1] }.toCollection(linkedSetOf())
            val values = names.associateWith { pairs[it]?.singleOrNull() }
            val inferred = if (values.values.any { it == null }) null else simpleProperty.replace(notation) {
                values.getValue(it.groupValues[1])!!
            }
            Declaration(build.take(start).count { it == '\n' } + 1, config.value, m.value, names, inferred)
        }.toList()
    }

    /** Preserves UTF-16 offsets and newlines; unknown syntax disables this scoped diagnostic. */
    private class GroovyMask(private val source: String) {
        private var i = 0
        private val out = source.toCharArray()
        fun read(): String? {
            while (i < source.length) {
                val start = i
                when {
                    source.startsWith("//", i) || source.startsWith("/*", i) ->
                        if (!comment()) return null
                    source[i] == '/' -> return null // division and slashy strings are outside this narrow lexer
                    source[i] == '\'' || source[i] == '"' ->
                        if (!quoted(0)) return null
                    else -> { i++; continue }
                }
                for (j in start until i) if (out[j] != '\n' && out[j] != '\r') out[j] = ' '
            }
            return String(out)
        }

        private fun comment(): Boolean {
            if (source.startsWith("//", i)) {
                i = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                return true
            }
            val end = source.indexOf("*/", i + 2)
            if (end < 0) return false
            i = end + 2
            return true
        }

        private fun quoted(level: Int): Boolean {
            if (level > 16) return false
            val quote = source[i]
            val triple = quote.toString().repeat(3)
            val delim = if (source.startsWith(triple, i)) triple else quote.toString()
            i += delim.length
            while (i < source.length) {
                when {
                    source[i] == '\\' -> i += 2
                    source.startsWith(delim, i) -> { i += delim.length; return true }
                    quote == '"' && source.startsWith("\${", i) -> {
                        i += 2
                        if (!expression(level + 1)) return false
                    }
                    delim.length == 1 && source[i] in charArrayOf('\r', '\n') -> return false
                    else -> i++
                }
            }
            return false
        }

        private fun expression(level: Int): Boolean {
            var braces = 1
            while (i < source.length) {
                when {
                    source.startsWith("//", i) || source.startsWith("/*", i) -> if (!comment()) return false
                    source[i] == '/' -> return false
                    source[i] == '\'' || source[i] == '"' -> if (!quoted(level)) return false
                    source[i] == '{' -> { i++; braces++ }
                    source[i] == '}' -> { i++; if (--braces == 0) return true }
                    else -> i++
                }
            }
            return false
        }
    }
}
