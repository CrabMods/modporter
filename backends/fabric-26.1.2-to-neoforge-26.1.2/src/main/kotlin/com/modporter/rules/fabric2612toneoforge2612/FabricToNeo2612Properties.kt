package com.modporter.rules.fabric2612toneoforge2612

/** Value formats used in property files, metadata, Maven coordinates and widener records. */
internal object FabricToNeo2612Properties {
    val distributionUrl = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
    val distributionSha = Regex("""(?m)^distributionSha256Sum\s*=.*$""")
    val lineBreak = Regex("""\r?\n""")
    val property = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""")
    val resourcePart = Regex("""[A-Za-z0-9_.-]+""")
    val whitespace = Regex("\\s+")
    val placeholder = Regex("""\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}""")
    val fabricVariant = Regex("""-fabric(?:$|-(?:\d|mc\d|\$\{?(?:project\.)?(?:minecraft_version|mc_version)\b))""")
}
