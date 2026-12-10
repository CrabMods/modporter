package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

/** Migrate direct vanilla tile tick, position reads and description packet position. */
internal class Forge1710To189TileEntitiesPass : Pass {
    override val name = "Legacy Forge tile tick and position migration"
    override val order = 140

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = mutableMapOf<Path, String>()
        for (root in listOf(project.resolve("src/main/java"), project.resolve("src/api/java"))) {
            if (!Files.isDirectory(root)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }.sorted().forEach { file ->
                    val relative = project.relativize(file)
                    val source = Files.readString(file)
                    // Skip files without relevant declarations before parsing.
                    if ("net.minecraft.tileentity.TileEntity" !in source) return@forEach
                    val result = try {
                        Forge1710To189TileEntities.rewrite(source)
                    } catch (e: IllegalArgumentException) {
                        errors += "$relative: " + e.message
                        return@forEach
                    }
                    for (edit in result.edits) {
                        changes += Change(relative, edit.line, "Migrate direct tile callback or position", edit.before, edit.after,
                            Confidence.HIGH, "forge1710-forge189-tile-callback")
                    }
                    if (result.source != source) writes[file] = result.source
                }
            }
        }
        // Do not write a partially parsed project.
        if (apply && errors.isEmpty()) writes.forEach { (file, source) -> Files.writeString(file, source) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }
}
