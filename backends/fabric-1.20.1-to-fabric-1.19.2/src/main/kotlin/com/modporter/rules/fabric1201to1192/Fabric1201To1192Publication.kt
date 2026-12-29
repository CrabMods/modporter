package com.modporter.rules.fabric1201to1192

import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.ProjectFileJournal.Step
import java.nio.file.Path

/** The first read fixes the input for every pass, including validation and publication. */
internal class Fabric1201To1192Publication(
    private val before: (Step, Path) -> Unit = { _, _ -> },
) {
    private var journal: ProjectFileJournal? = null

    fun inputs(root: Path): ProjectFileJournal {
        val active = journal ?: ProjectFileJournal(root).also { journal = it }
        require(active.root == root) { "Project changed between passes" }
        return active
    }

    fun readText(file: Path) = requireNotNull(journal).readText(file)

    fun commit(root: Path, writes: Map<Path, String?>): Int {
        val active = requireNotNull(journal) { "Missing analysis snapshot" }
        require(active.root == root)
        return active.commit(writes.mapValues { it.value?.toByteArray() }, before = before)
    }

    fun clear() {
        journal = null
    }
}
