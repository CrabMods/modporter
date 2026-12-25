package com.modporter.rules.fabric2612to1211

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

internal class Fabric2612To1211ValidationPass(
    private val sdk: Fabric2612To1211SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> 1.21.1 Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.b2612.validate-no-2612-only-apis",
    )

    private val forbiddenImports = setOf(
        "net.minecraft.resources.Identifier",
        "net.minecraft.client.gui.GuiGraphicsExtractor",
        "org.joml.Matrix3x2fStack",
        "net.minecraft.world.level.gamerules.GameRules",
        "net.minecraft.client.renderer.RenderPipelines",
        "net.minecraft.TracingExecutor",
        "net.minecraft.server.level.progress.LevelLoadListener",
        "net.minecraft.world.item.component.Consumable",
        "net.minecraft.world.item.component.TooltipDisplay",
        "net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry",
        "me.shedaniel.autoconfig.AutoConfigClient",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612To1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612To1211ProjectLayout.inspect(root)
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                refusals.add(RuleRefusal("fabric.b2612.validate-no-2612-only-apis", file, 1, "Failed to parse Java AST during validation."))
                continue
            }
            parsed[file] = result.result.get()
        }
        val allTypes = Fabric2612To1211AstResolver.collectProjectTypes(parsed)
        val knownValidationTypes = forbiddenImports + setOf("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry")

        for ((file, cu) in parsed) {
            val resolver = Fabric2612To1211AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric2612To1211AstResolver.OFFICIAL_METHOD_RETURNS,
                knownFieldTypes = Fabric2612To1211AstResolver.OFFICIAL_FIELD_TYPES,
                hierarchyParents = Fabric2612To1211AstResolver.OFFICIAL_HIERARCHY,
                symbolSolverActive = false,
                knownTypeFqns = knownValidationTypes,
            )
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in forbiddenImports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.b2612.validate-no-2612-only-apis", file, line, "26.1.2-only import remains after backport: ${imp.nameAsString}"))
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    val line = t.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.b2612.validate-no-2612-only-apis", file, line, "26.1.2-only qualified type reference remains after backport: $fqn"))
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.b2612.validate-no-2612-only-apis", file, line, "26.1.2-only qualified static reference remains after backport: $fqn"))
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "clientboundPlay" && mc.nameAsString != "serverboundPlay") continue
                val scopeFqn = mc.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry") {
                    val line = mc.begin.map { it.line }.orElse(1)
                    refusals.add(RuleRefusal("fabric.b2612.validate-no-2612-only-apis", file, line, "26.1.2-only Fabric API PayloadTypeRegistry.${mc.nameAsString}() call remains."))
                }
            }
        }
        val notes = if (refusals.isEmpty()) {
            accepted.add("fabric.b2612.validate-no-2612-only-apis")
            listOf(ReportNote("Validation", "Verified zero 26.1.2-only imports, qualified refs, or removed Fabric API calls across ${info.allJavaFiles.size} Java files."))
        } else emptyList()
        return PassResult(name, emptyList(), notes = notes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}
