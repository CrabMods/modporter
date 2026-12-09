package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

/** Report unresolved FML imports explicitly; never guess wildcard or removed-API ownership. */
internal class Forge1710To189FmlPass : Pass {
    override val name = "Legacy Forge FML import relocation"
    override val order = 120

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
                    // Avoid parsing files that cannot contain this exact executable import owner.
                    if ("cpw.mods.fml." !in source) return@forEach
                    val result = try {
                        Forge1710To189FmlImports.rewrite(source)
                    } catch (e: IllegalArgumentException) {
                        errors += "$relative: " + e.message
                        return@forEach
                    }
                    for (unresolved in result.unresolved) errors += "$relative: unsupported legacy FML import $unresolved"
                    for (edit in result.edits) {
                        changes += Change(relative, edit.line, "Relocate FML type", edit.oldOwner, edit.newOwner,
                            Confidence.HIGH, "forge1710-forge189-fml-import")
                    }
                    if (result.source != source) writes[file] = result.source
                }
            }
        }
        // Keep this pass transactional with respect to unmatched FML symbols.
        if (apply && errors.isEmpty()) writes.forEach { (file, source) -> Files.writeString(file, source) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }
}
