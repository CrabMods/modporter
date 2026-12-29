package com.modporter.core.transforms

import java.nio.file.Files
import java.nio.file.Path

/**
 * Backend-private in-memory source overlay shared across passes created by a single
 * `Forge1201ToNeo1211RulePackProvider.create()` invocation during `dryRun = true`.
 *
 * Keeps dry-run strictly 0-write on disk while allowing downstream passes
 * (`TextReplacementPass` -> `AstTransformPass` -> `StructuralRefactorPass` -> `ResourceMigrationPass`)
 * and sequential structural rules inside `StructuralRefactorPass` to observe the exact
 * intermediate Java source produced by earlier rules, guaranteeing dry-run == apply parity.
 * Cleared deterministically in `LegacyMigrationInventoryPrepass.finishProject()`.
 */
internal class DryRunSourceOverlay {
    private val files = linkedMapOf<Path, String>()

    private fun key(path: Path): Path = path.toAbsolutePath().normalize()

    fun readText(path: Path): String {
        val k = key(path)
        return files[k] ?: Files.readString(path)
    }

    fun readTextOrNull(path: Path): String? {
        val k = key(path)
        return if (k in files) files[k] else runCatching { Files.readString(path) }.getOrNull()
    }

    fun put(path: Path, content: String) {
        files[key(path)] = content
    }

    fun writeOrRecord(path: Path, content: String, dryRun: Boolean) {
        if (dryRun) {
            put(path, content)
        } else {
            Files.writeString(path, content)
        }
    }

    fun clear() {
        files.clear()
    }
}
