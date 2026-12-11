package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Inventory only. Conventional source directories do not prove effective Gradle packaging. */
internal class ForgePackSurfaceReview(private val limits: Formats) : ProjectScopedPass {
    data class Formats(val oldClient: Int, val oldData: Int, val newClient: Int, val newData: Int)
    override val name = "Forge resource and datapack surface review"
    override val order = -1
    override val abortOnErrors = false
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private fun inspect(projectDir: Path): PassResult {
        val project = projectDir.toAbsolutePath().normalize()
        return try {
            val static = inventory(project, "src/main/resources")
            val generated = inventory(project, "src/generated/resources")
            if (!static.metadata && !generated.metadata) return PassResult(name, emptyList())
            val conflicts = static.paths.intersect(generated.paths).size
            val message = "Conventional source roots only (Gradle packaging not inferred). " +
                "Main: client=${static.client}, data=${static.data}, other=${static.other}; " +
                "generated: client=${generated.client}, data=${generated.data}, other=${generated.other}; " +
                "duplicate relative paths=$conflicts. " +
                "Client format ${limits.oldClient} → ${limits.newClient}; data format ${limits.oldData} → ${limits.newData}. " +
                "Resource presence does not prove runtime acceptance or authorize changing pack.mcmeta."
            PassResult(name, emptyList(), notes=listOf(ReportNote(name, message)))
        } catch (exception: Exception) {
            PassResult(name, emptyList(), notes=listOf(ReportNote(name,
                "Conventional resource roots could not be surveyed: ${exception.message ?: "unreadable tree"}. No metadata writes.")))
        }
    }

    private data class Inventory(val paths: Set<String>) {
        val metadata = "pack.mcmeta" in paths
        val client = paths.count { it.startsWith("assets/") }
        val data = paths.count { it.startsWith("data/") }
        val other = paths.size - client - data - if (metadata) 1 else 0
    }

    private fun inventory(project: Path, relativeRoot: String): Inventory {
        var root = project
        require(!Files.isSymbolicLink(root)) { "symbolic project directory" }
        for (component in relativeRoot.split('/')) {
            root = root.resolve(component)
            require(!Files.isSymbolicLink(root)) { "symbolic resource ancestor" }
        }
        if (!Files.exists(root, NOFOLLOW_LINKS)) return Inventory(emptySet())
        require(Files.isDirectory(root, NOFOLLOW_LINKS)) { "resource root is not a directory" }
        val files = LinkedHashSet<String>()
        var observed = 0
        Files.walk(root).use { stream ->
            for (path in stream) {
                require(++observed <= 200_000) { "resource inventory exceeds bounded review" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) continue
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "unsupported staged resource entry" }
                files.add(root.relativize(path).joinToString("/"))
            }
        }
        return Inventory(files)
    }
}

