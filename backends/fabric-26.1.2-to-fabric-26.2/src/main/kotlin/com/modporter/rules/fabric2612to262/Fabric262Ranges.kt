package com.modporter.rules.fabric2612to262

/** Restricted Fabric predicates over release versions, mode-specific wildcard and interval handling. */
internal object Fabric262Ranges {
    private data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
        override fun compareTo(other: Version) = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
    }

    private val source = Version(26, 1, 2)
    private val target = Version(26, 2, 0)
    private val atom = Regex("""(>=|<=|>|<|=|~|\^)?(\d+)\.(\d+)(?:\.(\d+|x))?(-?)""")

    private data class Interval(val first: Version?, val last: Version?) {
        operator fun contains(v: Version) = (first == null || v >= first) && (last == null || v <= last)
    }

    private fun interval(text: String): Interval {
        if (text == "*") return Interval(null, null)
        var lower: Version? = null
        var upper: Version? = null
        fun min(v: Version) { lower = maxOf(lower ?: v, v) }
        fun max(v: Version) { upper = minOf(upper ?: v, v) }
        for (term in text.split(Regex("""\s+"""))) {
            val (op, major, minor, patch, pre) = requireNotNull(atom.matchEntire(term)) {
                "Unsupported Minecraft version predicate"
            }.destructured
            fun number(s: String): Int = requireNotNull(s.toIntOrNull()?.takeIf { it in 0..999999 }) {
                "Invalid Minecraft version component"
            }
            val wildcard = patch == "x"
            val v = Version(number(major), number(minor), if (wildcard || patch.isEmpty()) 0 else number(patch))
            require(pre.isEmpty() || op in setOf(">=", "<")) { "Unsupported pre-release predicate" }
            require(!wildcard || op in setOf("", "=")) { "Unsupported wildcard comparison" }
            when (op) {
                ">=" -> min(v)
                ">" -> min(v.copy(patch = v.patch + 1))
                "<=" -> max(v)
                "<" -> max(v.copy(patch = v.patch - 1))
                "~", "^", "", "=" -> {
                    min(v)
                    max(when {
                        wildcard || op == "~" -> v.copy(patch = Int.MAX_VALUE)
                        op == "^" && v.major > 0 -> Version(v.major, Int.MAX_VALUE, Int.MAX_VALUE)
                        op == "^" -> throw IllegalArgumentException("Unsupported caret range")
                        else -> v
                    })
                }
            }
        }
        val result = Interval(lower, upper)
        require(lower == null || upper == null || lower!! <= upper!!) { "Empty Minecraft version interval" }
        return result
    }

    fun migrate(alternatives: List<String>): List<String> {
        val before = alternatives.map { interval(it.trim()) }
        require(before.any { source in it }) { "Minecraft range excludes the source release" }
        val result = alternatives.mapIndexed { index, raw ->
            val bounds = before[index]
            val text = raw.trim()
            when {
                source !in bounds || text == "*" -> raw
                text == "26.1.x" -> "26.2.x"
                text in setOf("26.1.2", "=26.1.2", "~26.1.2", "^26.1.2") ->
                    text.removeSuffix("26.1.2") + "26.2"
                target in bounds -> raw
                bounds.first?.let { it.major == 26 && it.minor == 1 } == true &&
                    bounds.last != null -> ">=26.2 <26.3"
                else -> throw IllegalArgumentException("Cannot safely migrate Minecraft version bounds")
            }
        }
        val after = result.map { interval(it.trim()) }
        require(after.any { target in it } && before.indices.all { source !in before[it] || target in after[it] }) {
            "Minecraft range excludes the target release"
        }
        return result
    }
}
