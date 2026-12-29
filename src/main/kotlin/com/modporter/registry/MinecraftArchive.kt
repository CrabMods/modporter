package com.modporter.registry

import java.util.jar.JarFile

/** Opt-in check for routes with one named game archive per compiler classpath. */
fun JarFile.checkMinecraftOwners(game: Boolean) {
    require(manifest?.mainAttributes?.getValue("Class-Path") == null) { "Unlocked SDK manifest class path" }
    val seen = hashSetOf<String>()
    for (entry in entries().asSequence()) {
        val name = entry.name
        if (!name.trimEnd('/').endsWith(".class")) continue
        // ZipFS collapses separators that JarFile enumeration preserves. Never
        // normalize and accept an entry under a different compiler-visible name.
        require('\\' !in name && ':' !in name && '\u0000' !in name &&
            name.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "Noncanonical SDK class entry"
        }
        // Reject version-specific game owners even if this JVM would not select
        // that version. Unrelated multi-release libraries remain supported.
        val owner = if (name.startsWith("META-INF/versions/")) {
            name.removePrefix("META-INF/versions/").substringAfter('/', "")
        } else name
        if (owner.startsWith("net/minecraft/")) {
            require(game && name == owner && seen.add(owner)) { "Conflicting SDK owner $owner" }
        }
    }
}
