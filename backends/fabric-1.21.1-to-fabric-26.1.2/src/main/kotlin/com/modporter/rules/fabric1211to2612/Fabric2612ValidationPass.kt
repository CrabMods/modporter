package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

internal class Fabric2612ValidationPass(
    private val sdk: Fabric2612SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> 26.1.2 Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        "fabric.h2.validate-no-deleted-apis",
    )

    private val forbiddenImports = setOf(
        "net.minecraft.client.gui.GuiGraphics",
        "net.minecraft.client.gui.DrawContext",
        "net.minecraft.resources.ResourceLocation",
        "net.minecraft.util.Identifier",
        "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry",
        "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612ProjectLayout.inspect(root, sdk)
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(sdk.readText(root, file))
            if (!result.isSuccessful || result.result.isEmpty) {
                refusals.add(RuleRefusal("fabric.h2.validate-no-deleted-apis", file, 1, "Failed to parse Java AST during validation."))
                continue
            }
            parsed[file] = result.result.get()
        }
        val allTypes = Fabric2612AstResolver.collectProjectTypes(parsed)
        val knownValidationTypes = forbiddenImports + setOf("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry")

        for ((file, cu) in parsed) {
            val resolver = Fabric2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric2612AstResolver.OFFICIAL_METHOD_RETURNS,
                knownFieldTypes = Fabric2612AstResolver.OFFICIAL_FIELD_TYPES,
                hierarchyParents = Fabric2612AstResolver.OFFICIAL_HIERARCHY,
                symbolSolverActive = false,
                knownTypeFqns = knownValidationTypes,
            )
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in forbiddenImports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.h2.validate-no-deleted-apis", file, line, "Deleted/obsolete 1.21.1 import remains after migration: ${imp.nameAsString}"))
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    val line = t.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.h2.validate-no-deleted-apis", file, line, "Deleted/obsolete 1.21.1 qualified type reference remains after migration: $fqn"))
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.h2.validate-no-deleted-apis", file, line, "Deleted/obsolete 1.21.1 qualified static reference remains after migration: $fqn"))
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "playS2C" && mc.nameAsString != "playC2S") continue
                val scopeFqn = mc.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry") {
                    val line = mc.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.h2.validate-no-deleted-apis", file, line, "Removed Fabric API PayloadTypeRegistry.${mc.nameAsString}() call remains."))
                }
            }
        }
        val notes = if (refusals.isEmpty()) {
            accepted.add("fabric.h2.validate-no-deleted-apis")
            listOf(ReportNote("Validation", "Verified zero obsolete 1.21.1 Yarn/Official imports, qualified refs, or removed Fabric API calls across ${info.allJavaFiles.size} Java files."))
        } else emptyList()
        sdk.flushOrDiscardAtValidation(root, refusals.isNotEmpty(), write)
        return PassResult(name, emptyList(), notes = notes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}
