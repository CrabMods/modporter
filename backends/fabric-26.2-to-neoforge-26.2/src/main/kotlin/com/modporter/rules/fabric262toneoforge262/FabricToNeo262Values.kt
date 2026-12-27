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
    val loaderVersion = Regex("""\d+\.\d+\.\d+""")
    val apiVersion = Regex("""[\w.-]+\+26\.2""")
    val pluginVersion = Regex("""[\w.+-]+""")
    val fabricVariant = Regex("""-fabric(?:$|-(?:\d|mc\d|\$\{?(?:project\.)?(?:minecraft_version|mc_version)\b))""")
}
