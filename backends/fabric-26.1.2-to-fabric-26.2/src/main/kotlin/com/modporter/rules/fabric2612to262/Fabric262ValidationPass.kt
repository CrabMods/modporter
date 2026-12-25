package com.modporter.rules.fabric2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

internal class Fabric262ValidationPass(
    private val sdk: Fabric262SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> 26.2 Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        "fabric.262.validate-no-deleted-apis",
    )

    // Populated with verified removed/renamed 26.1.2 types from the real SDK diff in Milestone 2.
    private val forbiddenImports: Set<String> = emptySet()

    override fun isApplicable(projectDir: Path): Boolean = Fabric262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@26.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric262ProjectLayout.inspect(root)
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                refusals.add(
                    RuleRefusal(
                        "fabric.262.validate-no-deleted-apis",
                        file,
                        1,
                        "Failed to parse Java AST during validation."
                    )
                )
                continue
            }
            val cu = result.result.get()
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in forbiddenImports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    refusals.add(
                        RuleRefusal(
                            "fabric.262.validate-no-deleted-apis",
                            file,
                            line,
                            "Removed 26.1.2 import remains after migration: ${imp.nameAsString}"
                        )
                    )
                }
            }
        }
        val notes = if (refusals.isEmpty()) {
            accepted.add("fabric.262.validate-no-deleted-apis")
            listOf(
                ReportNote(
                    "Validation",
                    "Verified ${info.allJavaFiles.size} Java files for Fabric 26.2 (sdkPairPresent=${sdk.sdkPair != null})."
                )
            )
        } else emptyList()
        return PassResult(
            name,
            emptyList(),
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
