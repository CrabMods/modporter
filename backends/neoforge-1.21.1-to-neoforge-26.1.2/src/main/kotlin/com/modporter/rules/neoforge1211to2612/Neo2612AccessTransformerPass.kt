package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Access transformers name platform members, so each entry follows the 26.1.2 declared members
 * ([Neo2612AccessTransformers]). This runs after the typed Java migration: whether a vanished target is still
 * named by the project is decided on the migrated sources, so a reference the Java families rewrote away no
 * longer holds the entry, and one they left in place keeps the fail-closed error. Entries the Java families
 * require for members whose 26.1.2 access narrowed ([Neo2612AccessWidenings]) are appended to the module's first
 * access transformer file; a module without one fails closed.
 */
class Neo2612AccessTransformerPass(
    /** The resolved 1.21.1 compile classpath JARs, when the source classpath pass resolved them. */
    private val sourceArtifacts: () -> List<Path> = { emptyList() },
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()
) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 access transformers"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun process(root: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val edits = linkedMapOf<Path, String>()
        val errors = mutableListOf<String>()
        val modules = listOf(root, GradleModLayout.modModule(root)).distinct()
        val files = modules.flatMap { Neo2612AccessTransformers.files(it) }.distinct()
        val required = modules.associateWith { widenings.entries(it) }.filterValues { it.isNotEmpty() }
        for ((module, entries) in required) {
            if (Neo2612AccessTransformers.files(module).isEmpty()) errors += "$module: migrated Java needs access transformer entries " +
                "(${entries.joinToString { "${it.line} for ${it.reason}" }}) but the module declares no access transformer file"
        }
        if (files.isEmpty()) return PassResult(name, emptyList(), errors)
        val sourceMembers = sourceArtifacts().takeIf { it.isNotEmpty() }?.let { Neo2612AccessTransformers.SourceMembers(it) }
        val references by lazy { Neo2612AccessTransformers.ProjectReferences.scan(root) }
        val appendTo = required.mapNotNull { (module, entries) -> Neo2612AccessTransformers.files(module).firstOrNull()?.let { it to entries } }.toMap()
        files.forEach { file ->
            val before = file.readText()
            val result = Neo2612AccessTransformers.migrate(before, sourceMembers, references)
            errors += result.errors.map { "$file: $it" }
            val after = appendTo[file]?.let { Neo2612AccessWidenings.append(result.text, it) } ?: result.text
            if (after != before) {
                edits[file] = after
                changes += Change(file, 1, "Keep access transformer entries whose 26.1.2 targets exist", before, after,
                    Confidence.HIGH, "neo2612-access-transformers")
            }
        }
        if (write && errors.isEmpty()) edits.forEach { (file, after) -> file.writeText(after) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }
}
