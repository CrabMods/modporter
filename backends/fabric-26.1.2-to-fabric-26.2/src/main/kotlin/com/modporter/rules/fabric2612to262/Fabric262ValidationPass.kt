package com.modporter.rules.fabric2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Post-migration AST verification pass confirming zero deleted/relocated 26.1.2 types
 * remain imported or statically referenced after Fabric 26.1.2 -> 26.2 migration.
 */
internal class Fabric262ValidationPass(
    private val sdk: Fabric262SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> 26.2 Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        RULE_VALIDATE_NO_DELETED_APIS,
    )

    companion object {
        const val RULE_VALIDATE_NO_DELETED_APIS = "fabric-26.1.2-to-fabric-26.2.validate.no-deleted-apis"

        val REMOVED_NON_LOSSLESS_TYPES: Set<String> = setOf(
            "com.mojang.blaze3d.vertex.Tesselator",
            "com.mojang.blaze3d.vertex.VertexMultiConsumer",
            "com.mojang.blaze3d.textures.TextureFormat",
            "com.mojang.blaze3d.platform.DestFactor",
            "com.mojang.blaze3d.platform.SourceFactor",
            "net.minecraft.client.renderer.MultiBufferSource",
            "net.minecraft.client.renderer.OutlineBufferSource",
            "net.minecraft.client.renderer.ShapeRenderer",
            "net.minecraft.client.gui.render.pip.GuiSignRenderer",
            "net.minecraft.client.gui.screens.ShareToLanScreen",
            "net.minecraft.network.protocol.game.ServerboundSpectateEntityPacket",
            "net.minecraft.util.Tuple",
            "net.minecraft.world.entity.animal.FlyingAnimal",
            "net.minecraft.world.level.block.entity.BedBlockEntity",
            "net.minecraft.client.renderer.blockentity.BedRenderer",
            "net.minecraft.commands.arguments.ColorArgument",
            "net.minecraft.advancements.CriterionTrigger.Listener",
            "net.minecraft.advancements.criterion.EntityPredicate.LocationWrapper",
            "net.minecraft.advancements.criterion.SlimePredicate",
            "net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder",
            "net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider.FabricIntrinsicHolderTagsProvider",
            "net.fabricmc.fabric.api.client.renderer.v1.render.FabricSubmitNodeCollection",
        )
    }

    private val forbiddenTypes: Set<String> by lazy {
        Fabric262RuleTables.classRenames.keys + REMOVED_NON_LOSSLESS_TYPES
    }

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
        val exec = RuleExecution()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                exec.match(RULE_VALIDATE_NO_DELETED_APIS, file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java AST during validation."
                )
                continue
            }
            parsed[file] = result.result.get()
        }

        val allTypes = Fabric262AstResolver.collectProjectTypes(parsed)
        var foundViolation = false

        for ((file, cu) in parsed) {
            val resolver = Fabric262AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownTypeFqns = forbiddenTypes,
            )
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in forbiddenTypes) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    exec.match(RULE_VALIDATE_NO_DELETED_APIS, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Removed/relocated 26.1.2 import remains after migration: ${imp.nameAsString}"
                    )
                    foundViolation = true
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in forbiddenTypes) {
                    val line = t.begin.map { it.line }.orElse(1)
                    exec.match(RULE_VALIDATE_NO_DELETED_APIS, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Removed/relocated 26.1.2 qualified type reference remains after migration: $fqn"
                    )
                    foundViolation = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (fqn in forbiddenTypes) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    exec.match(RULE_VALIDATE_NO_DELETED_APIS, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Removed/relocated 26.1.2 static type reference remains after migration: $fqn"
                    )
                    foundViolation = true
                }
            }
        }

        val notes = if (!foundViolation && parsed.size == info.allJavaFiles.size) {
            exec.match(RULE_VALIDATE_NO_DELETED_APIS, root, 1).accept()
            listOf(
                ReportNote(
                    "Validation",
                    "Verified zero deleted/relocated 26.1.2 imports or qualified references across ${info.allJavaFiles.size} Java files (sdkPairPresent=${sdk.sdkPair != null})."
                )
            )
        } else emptyList()

        return exec.recordIn(
            PassResult(
                name,
                emptyList(),
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
    }
}
