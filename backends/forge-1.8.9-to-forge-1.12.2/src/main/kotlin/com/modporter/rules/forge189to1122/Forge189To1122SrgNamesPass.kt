package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Deobfuscates 1.8.9 SRG member identifiers (func_*, field_*) using 1.8.9 MCP mappings before typed migration.
 * String literals remain untouched so coremod/ASM descriptors retain SRG semantics until remapped explicitly.
 */
internal class Forge189To1122SrgNamesPass : ProjectScopedPass {
    override val name = "Forge 1.8.9 SRG source names"
    override val order = 116

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        for (file in Forge189JavaLayout.javaFiles(project)) {
            val source = Files.readString(file)
            if (!srgId.containsMatchIn(source)) continue
            val relative = project.relativize(file)
            val parsed = parser.parse(source)
            val cu = parsed.result.orElse(null)
            if (!parsed.isSuccessful || cu == null) {
                errors += "$relative: Java source does not parse: ${parsed.problems.firstOrNull()?.message}"
                continue
            }
            LexicalPreservingPrinter.setup(cu)
            for (name in cu.findAll(SimpleName::class.java)) {
                val mcp = names[name.identifier] ?: continue
                changes += Change(relative, name.begin.map { it.line }.orElse(1),
                    "Deobfuscate 1.8.9 SRG id to MCP name", name.identifier, mcp, Confidence.HIGH, "forge189-srg-source-name")
                name.setIdentifier(mcp)
            }
            for (reference in cu.findAll(MethodReferenceExpr::class.java)) {
                val mcp = names[reference.identifier] ?: continue
                changes += Change(relative, reference.begin.map { it.line }.orElse(1),
                    "Deobfuscate 1.8.9 SRG method reference to MCP name", reference.identifier, mcp, Confidence.HIGH, "forge189-srg-source-name")
                reference.setIdentifier(mcp)
            }
            val after = LexicalPreservingPrinter.print(cu)
            if (after != source) writes[file] = after
        }
        if (apply && errors.isEmpty()) writes.forEach { (file, text) -> Files.writeString(file, text, StandardCharsets.UTF_8) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }

    companion object {
        private val srgId = Regex("""\b(?:func|field)_\d+_[A-Za-z_]+\b""")

        private val names: Map<String, String> by lazy {
            val text = requireNotNull(Forge189To1122SrgNamesPass::class.java.getResourceAsStream("/routes/forge189to1122/forge189-mcp-names.tsv")) {
                "Missing 1.8.9 MCP names table"
            }.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
            text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
                val (srg, mcp) = line.split('\t')
                srg to mcp
            }
        }
    }
}
