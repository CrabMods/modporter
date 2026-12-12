package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

/**
 * Source decompiled from a reobfuscated release still spells SDK members by their SRG ids. ForgeGradle deobfuscates
 * such code with the mappings of the development SDK, so the source SDK's own MCP names replace every SRG id they
 * name before the typed migration resolves the code. String literals keep their SRG ids: reflection helpers look
 * members up by those names in the obfuscated runtime.
 */
internal class Forge1710SrgNamesPass : Pass {
    override val name = "Legacy Forge SRG source names"
    override val order = 116

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        for (file in Forge1710To189JavaLayout.javaFiles(project)) {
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
                changes += change(relative, name.begin.map { it.line }.orElse(1), name.identifier, mcp)
                name.setIdentifier(mcp)
            }
            for (reference in cu.findAll(MethodReferenceExpr::class.java)) {
                val mcp = names[reference.identifier] ?: continue
                changes += change(relative, reference.begin.map { it.line }.orElse(1), reference.identifier, mcp)
                reference.setIdentifier(mcp)
            }
            val after = LexicalPreservingPrinter.print(cu)
            if (after != source) writes[file] = after
        }
        if (apply && errors.isEmpty()) writes.forEach { (file, text) -> Files.writeString(file, text) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }

    private fun change(file: Path, line: Int, before: String, after: String) =
        Change(file, line, "Deobfuscate an SRG id with the source SDK mappings", before, after,
            Confidence.HIGH, "forge1710-srg-source-name")

    companion object {
        private val srgId = Regex("""\b(?:func|field)_\d+_[A-Za-z_]+\b""")

        private val names: Map<String, String> by lazy {
            val text = requireNotNull(Forge1710SrgNamesPass::class.java.getResourceAsStream("/routes/legacy/forge1710-mcp-names.tsv")) {
                "Missing legacy SRG names"
            }.use { String(it.readAllBytes(), Charsets.UTF_8) }
            text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
                val (srg, mcp) = line.split('\t')
                srg to mcp
            }
        }
    }
}
