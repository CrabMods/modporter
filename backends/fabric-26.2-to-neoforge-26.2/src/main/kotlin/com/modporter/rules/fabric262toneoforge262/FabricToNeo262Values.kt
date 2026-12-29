package com.modporter.rules.fabric262toneoforge262

/** Scalar formats only. Script scopes, statements, quoting and interpolation belong to the shared parser. */
internal object FabricToNeo262Values {
    val jsonTokens = Regex("""[{}]|"(?:\\.|[^"\\])*"(?:\s*:)?""")
    val propertyTemplate = Regex("""\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}""")
    val pathSegment = Regex("""[A-Za-z0-9_.-]+""")
    val distributionUrl = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
    val distributionHash = Regex("""(?m)^distributionSha256Sum\s*=.*$""")
    val propertyLine = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""")
    val whitespace = Regex("\\s+")
    val internalName = Regex("""[a-zA-Z_$][\w$]*(?:/[a-zA-Z_$][\w$]*)*""")
    val memberName = Regex("""[a-zA-Z_$][\w$]*|<init>""")
    val pluginVersion = Regex("""[\w.+-]+""")
    val fabricVariant = Regex("""-fabric(?:$|-(?:\d|mc\d|\$\{?(?:project\.)?(?:minecraft_version|mc_version)\b))""")
}

/** Compare Fabric predicates with this route's stable SDK pins. Build metadata has no precedence. */
internal object Fabric262Versions {
    const val LOADER = "0.20.1"
    const val API = "0.161.2+26.2"

    private val term = Regex("""(>=|<=|[=<>~^])?([0-9]+(?:\.[0-9]+){0,2})(\.[xX*])?""" +
        """(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?""")
    private val loaderCoordinate = Regex("""0\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)""")
    private val apiCoordinate = Regex("""0\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\+26\.2""")

    private val loaderPin = parseZeroMajorPin(LOADER)
    private val apiPin = parseZeroMajorPin(API.substringBefore('+'))

    private fun parseZeroMajorPin(version: String): Pair<Int, Int> {
        val parts = version.split('.')
        require(parts.size == 3 && parts[0] == "0") { "Expected 0.x.y SDK pin: $version" }
        return parts[1].toInt() to parts[2].toInt()
    }

    private fun withinZeroMajorPin(minorRaw: String, patchRaw: String, pin: Pair<Int, Int>): Boolean {
        val minor = minorRaw.toIntOrNull() ?: return false
        val patch = patchRaw.toIntOrNull() ?: return false
        if (minor == 0 && patch == 0) return false
        return minor < pin.first || (minor == pin.first && patch <= pin.second)
    }

    /** Direct Gradle coordinate must be a canonical stable 0.x.y release > 0.0.0 and <= pinned LOADER. */
    fun isSupportedLoaderCoordinate(version: String): Boolean {
        val match = loaderCoordinate.matchEntire(version) ?: return false
        return withinZeroMajorPin(match.groupValues[1], match.groupValues[2], loaderPin)
    }

    /** Direct Gradle coordinate must be a canonical stable 0.x.y+26.2 release > 0.0.0 and <= pinned API. */
    fun isSupportedApiCoordinate(version: String): Boolean {
        val match = apiCoordinate.matchEntire(version) ?: return false
        return withinZeroMajorPin(match.groupValues[1], match.groupValues[2], apiPin)
    }

    fun satisfies(pin: String, constraint: String): Boolean {
        val actual = pin.substringBefore('+').split('.').map { it.toInt() }
        return constraint.isNotBlank() && constraint.split(' ').all { token ->
            if (token.isEmpty() || token == "*") return@all true
            val (op, version, wildcard, prerelease) = term.matchEntire(token)?.destructured ?: return@all false
            val required = version.split('.').map { it.toIntOrNull() ?: return@all false }
            if (wildcard.isNotEmpty()) {
                return@all (op == "" || op == "=") && prerelease.isEmpty() && required.size < 3 &&
                    actual.take(required.size) == required
            }
            // Both pins are releases, so they sort after any prerelease of the same numeric version.
            val cmp = actual.indices.asSequence().map { actual[it].compareTo(required.getOrElse(it) { 0 }) }
                .firstOrNull { it != 0 } ?: if (prerelease.isEmpty()) 0 else 1
            when (op) {
                "", "=" -> cmp == 0
                ">=" -> cmp >= 0
                "<=" -> cmp <= 0
                ">" -> cmp > 0
                "<" -> cmp < 0
                "^" -> cmp >= 0 && actual[0] == required[0]
                "~" -> cmp >= 0 && actual[0] == required[0] && actual[1] == required.getOrElse(1) { 0 }
                else -> false
            }
        }
    }
}
