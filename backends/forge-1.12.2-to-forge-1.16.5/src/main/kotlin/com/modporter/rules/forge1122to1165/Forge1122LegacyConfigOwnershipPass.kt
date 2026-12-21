package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/** Original startup ownership evidence is not a rewrite authority or target binding. */
internal class Forge1122LegacyConfigOwnershipPass(
    private val oldJar: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
) : Pass {
    override val name = "Forge legacy config owner continuation gate"
    override val order = 1
    override fun isApplicable(projectDir: Path): Boolean = oldJar != null
    override fun apply(projectDir: Path): PassResult = analyze(projectDir)
    override fun analyze(projectDir: Path): PassResult {
        if (oldJar == null) return PassResult(name,emptyList())
        val observed=try { Forge1122LegacyPreInitConfigFlow(oldJar).observe(projectDir) }
        catch (_: Exception) { return PassResult(name,emptyList(),skipped=listOf(
            "Could not establish exact source config ownership; no config startup edits made.")) }
        return PassResult(name,emptyList(),
            skipped=observed.map {
                "${it.file}:${it.line} Source owner ${it.modId} observed; target binding, external callbacks and GUI remain held."
            },
            notes=observed.map {
                ReportNote("Legacy config ownership",
                    "${it.file}:${it.line} ${it.modId}: exact native pre-init configuration allocation → ${it.processor} " +
                    "with ${it.configType} → listener ${it.listener} → conditional save. Source SHA-256 ${it.sha256}.")
            })
    }
}
