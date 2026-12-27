package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/** A property can only be changed globally if every occurrence has a known, identical owner. */
object DependencyProperties {
    private val direct = Regex(
        """^\s*(?:modImplementation|modApi|modCompileOnly|modRuntimeOnly|implementation|api|compileOnly|runtimeOnly|minecraft|mappings)\s*\(?\s*"([^":]+:[^":]+:)\$(?:\{((?:project\.)?[\w.-]+)}|((?:project\.)?[\w.-]+))(:v2)?"\s*\)?\s*$"""
    )
    private val module = Regex(
        """^\s*(?:modImplementation|modApi|modCompileOnly|modRuntimeOnly|implementation|api|compileOnly|runtimeOnly)\s*\(?\s*(?:include\s*\(\s*)?fabricApi\.module\s*\(\s*['"][\w.-]+['"]\s*,\s*(?:project\.)?([\w.-]+)\s*\)\s*\)*\s*$"""
    )
    private val identifier = Regex("""(?<![\w-])[\w-]+(?![\w-])""")

    fun bind(root: Path, build: Path?, coordinates: Map<String, String>, reserved: Map<String, String>,
             properties: Map<String, String>): Map<String, String> {
        val owners = mutableMapOf<String, MutableSet<String>>()
        val opaque = mutableSetOf<String>()
        val special = mapOf("minecraft_version" to "minecraft", "minecraftVersion" to "minecraft",
            "yarn_mappings" to "yarn", "yarnMappings" to "yarn")
        val buildKeys = setOf("loom_version", "loomVersion", "java_version", "javaVersion", "target_java_version")
        val recognized = coordinates + mapOf("com.mojang:minecraft:" to "minecraft", "net.fabricmc:yarn:" to "yarn")
        val scripts = Files.walk(root).use { paths ->
            paths.filter { file ->
                val name = file.fileName.toString()
                (name.endsWith(".gradle") || name.endsWith(".gradle.kts")) &&
                    root.relativize(file).first().toString() !in setOf(".git", ".gradle", "build", "out", "run") &&
                    Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }.toList()
        }
        for (path in scripts) {
            val file = ProjectFiles.checked(path)
            val script = com.modporter.platforms.SourceMask.mask(file.readText(), literals = false)
            for (line in script.lineSequence()) {
                val dep = direct.matchEntire(line)
                val moduleCall = module.matchEntire(line)
                val owner = if (moduleCall != null) "fabric-api" else dep?.let { recognized[it.groupValues[1]] }
                val key = moduleCall?.groupValues?.get(1) ?: dep?.let {
                    it.groupValues[2].ifEmpty { it.groupValues[3] }.removePrefix("project.")
                }
                if (owner != null && key != null && file == build) {
                    require(key in properties) { "Dependency property has no literal project value" }
                    owners.getOrPut(key) { mutableSetOf() }.add(owner)
                } else {
                    for (token in identifier.findAll(line)) {
                        if (token.value in properties) opaque.add(token.value)
                    }
                    require(recognized.keys.none { line.contains(it + "$") }) { "Opaque dependency expression" }
                }
            }
        }
        val declarations = ProjectFiles.child(root, "gradle.properties")
        if (Files.isRegularFile(declarations)) {
            val keys = declarations.readText().lineSequence().map { it.trimStart() }
                .filterNot { it.isEmpty() || it.first() in "#!" }.map { it.takeWhile { c -> !c.isWhitespace() && c !in ":=" } }
                .filter { it in owners || it in special }.toList()
            require(keys.distinct().size == keys.size) { "Duplicate dependency property" }
        }
        val result = mutableMapOf<String, String>()
        for ((key, uses) in owners) {
            val owner = uses.singleOrNull()
            require(owner != null && key !in buildKeys && key !in opaque && (reserved[key] ?: special[key] ?: owner) == owner) {
                "Conflicting or opaque dependency property consumers"
            }
            if (owner !in setOf("minecraft", "yarn")) result[key] = owner
            else require(special[key] == owner) { "Unbound game or mappings version property" }
        }
        require(opaque.none { it in special }) { "Opaque game or mappings version consumer" }
        return result
    }
}
