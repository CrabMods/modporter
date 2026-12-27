package com.modporter.core.transforms.build

/** Read the direct runs.data DSL only. The caller blanks comments without changing string offsets. */
internal object DataRunInputs {
    private val literal = Regex("""'(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"""")
    private val token = Regex("""${literal.pattern}|[A-Za-z_][\w.]*|\n|\S""")
    private val path = Regex("""(?:project\.)?file\((['"])([a-zA-Z0-9_./ -]+)\1\)(?:\.absolutePath|\.getAbsolutePath\(\))?""")
    private val id = Regex("""(['"])([a-z][a-z0-9_]{1,63})\1""")

    private fun refuse(reason: String): Nothing = error("Cannot prove data run inputs: $reason")

    private fun child(tokens: List<String>, name: String): List<String>? {
        var depth = 0
        var start = -1
        var result: List<String>? = null
        for ((i, t) in tokens.withIndex()) {
            if (t == "{") {
                if (depth == 0 && tokens.subList(0, i).lastOrNull { it != "\n" } == name) {
                    if (result != null) refuse("multiple $name blocks")
                    start = i + 1
                }
                depth++
            } else if (t == "}") {
                depth--
                if (depth == 0 && start >= 0) {
                    result = tokens.subList(start, i)
                    start = -1
                }
            }
        }
        if (depth != 0) refuse("unbalanced $name block")
        return result
    }

    fun render(block: String): String? {
        val tokens = token.findAll(block.substringAfter('{').substringBeforeLast('}')).map { it.value }.toList()
        val runs = child(tokens, "runs") ?: return null
        val data = child(runs, "data")
        if (runs.any { it in setOf("'data'", "\"data\"", "data.args", "data.arg", "data.configure") }) refuse("indirect data configuration")
        for (shared in listOf("configureEach", "all")) {
            if (child(runs, shared)?.any { it in setOf("args", "arg", "setArgs") } == true) refuse("shared run arguments")
        }
        if (data == null) return null
        val args = mutableListOf<String>()
        var i = 0
        while (i < data.size) {
            val t = data[i++]
            if (t in setOf("\n", ";")) continue
            if (t !in setOf("args", "arg")) {
                if (t in setOf("{", "}", "setArgs", "programArguments", "programArgument", "arguments") || t.endsWith(".args")) {
                    refuse("indirect or nested arguments")
                }
                while (i < data.size && data[i] !in setOf("\n", ";")) {
                    if (data[i++] in setOf("{", "}", "args", "arg", "setArgs")) refuse("conditional arguments")
                }
                continue
            }
            val wrapped = data.getOrNull(i) == "("
            if (wrapped) i++
            var depth = 0
            val value = StringBuilder()
            while (i < data.size) {
                val part = data[i]
                if (depth == 0 && (part == ";" || (part == "\n" && !wrapped && value.isNotEmpty()) ||
                        (wrapped && part == ")"))) break
                i++
                if (part == "\n") continue
                if (part == "," && depth == 0) {
                    if (value.isEmpty()) refuse("empty argument")
                    args += value.toString()
                    value.clear()
                    continue
                }
                if (part == "(") depth++
                if (part == ")") depth--
                value.append(part)
            }
            if (depth != 0 || value.isEmpty()) refuse("incomplete arguments")
            if (wrapped && (data.getOrNull(i++) != ")" || data.getOrNull(i) !in listOf(null, "\n", ";"))) {
                refuse("ambiguous args call")
            }
            args += value.toString()
        }
        if (args.isEmpty()) return null
        val result = StringBuilder()
        var index = 0
        fun next() = args.getOrNull(index++) ?: refuse("missing argument")
        while (index < args.size) {
            val flag = next()
            if (!literal.matches(flag)) refuse("dynamic option")
            when (flag.drop(1).dropLast(1)) {
                "--all", "--client", "--server", "--validate", "--reports", "--dev" -> Unit
                "--mod" -> {
                    val value = next()
                    if (value !in setOf("mod_id", "project.mod_id", "modId", "project.modId") && !id.matches(value)) {
                        refuse("dynamic mod ID")
                    }
                }
                "--output", "--existing" -> {
                    val root = path.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic resource root")
                    if (root.isBlank() || root.startsWith('/') || ".." in root.split('/')) refuse("non-project resource root")
                    if ("--existing" in flag) result.append(", '--existing', file('$root').getAbsolutePath()")
                }
                "--existing-mod" -> {
                    val mod = id.matchEntire(next())?.groupValues?.get(2) ?: refuse("dynamic existing mod ID")
                    result.append(", '--existing-mod', '$mod'")
                }
                else -> refuse("unknown option $flag")
            }
        }
        return result.toString()
    }
}
