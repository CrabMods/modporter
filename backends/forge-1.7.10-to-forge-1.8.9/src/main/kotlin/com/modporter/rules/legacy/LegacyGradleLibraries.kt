package com.modporter.rules.legacy

import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bind literal developer dependencies to the paired, caller-supplied target libraries. */
internal object LegacyGradleLibraries {
    private val dependency = Regex(
        """(?m)^([ \t]*)(compile|provided|runtime)[ \t]+(['"])([\w.-]+):([\w.-]+):([\w.-]+):(dev|deobf|api)\3[ \t]*(?=\r?$)"""
    )
    private val artifactName = Regex("""[\w.+-]+\.jar""")

    data class Binding(val line: Int, val range: IntRange, val target: Path, val before: String, val after: String)

    fun plan(source: String, inputs: List<Path>, targets: List<Path>): List<Binding> {
        if (inputs.isEmpty() || targets.isEmpty()) return emptyList()
        val code = SourceMask.mask(source)
        return dependency.findAll(source).mapNotNull { match ->
            if (!code.startsWith(match.groupValues[2], match.groups[2]!!.range.first)) return@mapNotNull null
            val module = match.groupValues[5]
            val version = match.groupValues[6]
            val original = inputs.distinct().singleOrNull {
                val name = it.fileName.toString()
                name.equals("$module-$version.jar", ignoreCase = true) ||
                    name.startsWith("$module-$version-", ignoreCase = true)
            } ?: return@mapNotNull null
            val candidates = targets.distinct().filter {
                val name = it.fileName.toString()
                artifactName.matches(name) && name.startsWith("$module-", ignoreCase = true) &&
                    name.getOrNull(module.length + 1)?.isDigit() == true
            }
            if (candidates.isEmpty()) return@mapNotNull null
            val target = candidates.singleOrNull()
                ?: throw IllegalArgumentException("More than one target library for $module")
            require(Files.isRegularFile(target) && Files.isRegularFile(original) && !Files.isSameFile(original, target)) {
                "Missing or unchanged target library for $module"
            }
            require(sharedClasses(original, target)) { "The source and target libraries for $module share no classes" }
            val replacement = match.groupValues[1] + match.groupValues[2] + " files('gradle/modporter-libs/" + target.fileName + "')"
            Binding(source.take(match.range.first).count { it == '\n' } + 1, match.range, target, match.value, replacement)
        }.toList()
    }

    private fun sharedClasses(source: Path, target: Path): Boolean = ZipFile(source.toFile()).use { input ->
        ZipFile(target.toFile()).use { output ->
            input.entries().asSequence().any {
                val name = it.name
                name.endsWith(".class") && '/' in name && !name.startsWith("META-INF/") &&
                    !name.endsWith("/package-info.class") && output.getEntry(name) != null
            }
        }
    }

    fun stage(project: Path, bindings: List<Binding>, apply: Boolean) {
        if (bindings.isEmpty()) return
        val gradle = project.resolve("gradle")
        val folder = gradle.resolve("modporter-libs")
        for (directory in listOf(gradle, folder)) {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) continue
            require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) &&
                directory.toRealPath().startsWith(project.toRealPath())) { "Invalid project libraries directory" }
        }
        val targets = bindings.map { it.target }.distinct()
        require(targets.map { it.fileName.toString().lowercase() }.distinct().size == targets.size) {
            "Conflicting target library names"
        }
        val additions = targets.filter { input ->
            val output = folder.resolve(input.fileName)
            if (!Files.exists(output, LinkOption.NOFOLLOW_LINKS)) return@filter true
            require(Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS) && Files.mismatch(input, output) == -1L) {
                "Existing local library differs: " + output.fileName
            }
            false
        }
        if (!apply || additions.isEmpty()) return
        Files.createDirectories(folder)
        for (input in additions) {
            val output = folder.resolve(input.fileName)
            val staging = Files.createTempFile(folder, "target-", ".tmp")
            try {
                Files.copy(input, staging, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                require(Files.mismatch(input, staging) == -1L) { "Library changed while being copied: $input" }
                Files.move(staging, output)
            } finally {
                Files.deleteIfExists(staging)
            }
        }
    }
}
