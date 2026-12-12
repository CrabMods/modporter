package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

internal class Forge1710To189WindmillStatesPass : Pass {
    override val name = "RF Windmills persisted block states"
    override val order = 170
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!Files.isRegularFile(project.resolve("src/main/java/com/piepenguin/rfwindmill/RFWindmill.java"))) {
            return PassResult(name, emptyList(), emptyList())
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = mutableMapOf<Path, String>()
        for ((owner, pkg) in Forge1710To189WindmillStates.classes) {
            val file = project.resolve("src/main/java/" + pkg.replace('.', '/') + "/$owner.java")
            val relative = project.relativize(file)
            if (!Files.isRegularFile(file)) {
                errors += "$relative: Missing exact RF persisted-state input"
                continue
            }
            try {
                val source = Files.readString(file)
                val result = Forge1710To189WindmillStates.rewrite(source, owner)
                for (edit in result.edits) {
                    changes += Change(relative, edit.line, "Preserve RF saved block state", edit.before, edit.after,
                        Confidence.HIGH, "forge1710-forge189-rf-state")
                }
                if (source != result.source) writes[file] = result.source
            } catch (e: IllegalArgumentException) {
                errors += "$relative: " + e.message
            }
        }
        if (apply && errors.isEmpty()) writes.forEach { (file, text) -> Files.writeString(file, text) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }
}
