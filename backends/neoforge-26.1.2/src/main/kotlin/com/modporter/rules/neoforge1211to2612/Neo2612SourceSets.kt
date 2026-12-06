package com.modporter.rules.neoforge1211to2612

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Java source roots of every source set, `main` first. Gradle's java plugin gives each source set `<name>` the
 * conventional root `src/<name>/java`; the resolved source classpath replaces this with the roots the build
 * actually declares once it is available.
 */
object Neo2612SourceSets {
    fun conventionalJavaRoots(project: Path): List<Path> {
        val src = project.resolve("src")
        if (!src.isDirectory()) return emptyList()
        val sets = Files.list(src).use { children -> children.filter { it.resolve("java").isDirectory() }.map { it.name }.sorted().toList() }
        return (listOf("main").filter { it in sets } + sets.filter { it != "main" }).map { src.resolve(it).resolve("java") }
            .filter { root -> Files.walk(root).use { files -> files.anyMatch { it.isRegularFile() && it.extension == "java" } } }
    }

    fun javaFiles(root: Path): List<Path> = if (!root.isDirectory()) emptyList() else
        Files.walk(root).use { files -> files.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList() }
}
