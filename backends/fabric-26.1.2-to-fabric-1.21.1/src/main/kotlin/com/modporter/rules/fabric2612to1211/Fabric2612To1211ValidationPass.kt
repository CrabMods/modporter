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
import com.modporter.core.pipeline.RuleExecution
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
        "fabric.b2612.validate-target-sdk-types",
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
        "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper",
        "me.shedaniel.autoconfig.AutoConfigClient",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612To1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.runStage(this, projectDir, write, last = true) { root ->
            val info = Fabric2612To1211ProjectLayout.inspect(root, sdk::readText)
            val execution = RuleExecution()
            // Fail closed if the project contains Kotlin source files (.kt) under src/ (Java AST pass cannot migrate Kotlin MC APIs)
            val srcDir = root.resolve("src")
            if (java.nio.file.Files.isDirectory(srcDir)) {
                val ktFiles = java.nio.file.Files.walk(srcDir).use { s ->
                    s.filter { java.nio.file.Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }.sorted().toList()
                }
                for (kt in ktFiles) {
                    execution.match("fabric.b2612.validate-no-2612-only-apis", kt, 1).refuse(
                        "[UNSUPPORTED_LOADER_API] Kotlin mod source '${root.relativize(kt)}' is unsupported by the Java AST backport pass."
                    )
                }
                if (ktFiles.isNotEmpty()) {
                    return@runStage execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
                }
            }
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            )

            val parsed = linkedMapOf<Path, CompilationUnit>()
            for (file in info.allJavaFiles) {
                val result = parser.parse(sdk.readText(file))
            if (!result.isSuccessful || result.result.isEmpty) {
                execution.match("fabric.b2612.validate-no-2612-only-apis", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java 21 AST during validation."
                )
                continue
            }
            parsed[file] = result.result.get()
        }
        val allTypes = Fabric2612To1211AstResolver.collectProjectTypes(parsed)
        val knownValidationTypes = forbiddenImports + setOf("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry")
        val targetClasses = sdk.mappingTable.targetClasses

        var hadFailure = false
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
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    execution.match("fabric.b2612.validate-no-2612-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 26.1.2-only import remains after backport: $fqn"
                    )
                } else if (targetClasses.isNotEmpty() &&
                    (fqn.startsWith("net.minecraft.") || fqn.startsWith("com.mojang.blaze3d.")) &&
                    fqn !in targetClasses
                ) {
                    hadFailure = true
                    execution.match("fabric.b2612.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Mapped Minecraft/Blaze3D type '$fqn' does not exist in target Fabric 1.21.1 Yarn SDK."
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    val line = t.begin.map { it.line }.orElse(1)
                    execution.match("fabric.b2612.validate-no-2612-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 26.1.2-only qualified type reference remains after backport: $fqn"
                    )
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    val line = fa.begin.map { it.line }.orElse(1)
                    execution.match("fabric.b2612.validate-no-2612-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 26.1.2-only qualified static reference remains after backport: $fqn"
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "clientboundPlay" && mc.nameAsString != "serverboundPlay") continue
                val scopeFqn = mc.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry") {
                    hadFailure = true
                    val line = mc.begin.map { it.line }.orElse(1)
                    execution.match("fabric.b2612.validate-no-2612-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 26.1.2-only Fabric API PayloadTypeRegistry.${mc.nameAsString}() call remains."
                    )
                }
            }
        }
        val notes = if (!hadFailure && parsed.size == info.allJavaFiles.size) {
            execution.match("fabric.b2612.validate-no-2612-only-apis", root, 1).accept()
            if (targetClasses.isNotEmpty()) {
                execution.match("fabric.b2612.validate-target-sdk-types", root, 1).accept()
            }
            listOf(ReportNote("Validation", "Verified zero 26.1.2-only imports, qualified refs, or missing target 1.21.1 SDK types across ${info.allJavaFiles.size} Java files."))
        } else emptyList()
        execution.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
    }
}
