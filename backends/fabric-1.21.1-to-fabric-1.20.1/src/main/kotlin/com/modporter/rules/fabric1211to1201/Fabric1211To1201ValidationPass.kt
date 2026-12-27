package com.modporter.rules.fabric1211to1201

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

internal class Fabric1211To1201ValidationPass(
    private val sdk: Fabric1211To1201SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> 1.20.1 Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.b1211.validate-no-1211-only-apis",
        "fabric.b1211.validate-target-sdk-types",
    )

    private val forbiddenImports = setOf(
        "net.minecraft.component.DataComponentTypes",
        "net.minecraft.component.ComponentType",
        "net.minecraft.component.ComponentMap",
        "net.minecraft.component.ComponentChanges",
        "net.minecraft.component.ComponentHolder",
        "net.minecraft.component.type.FoodComponent",
        "net.minecraft.item.tooltip.TooltipType",
        "net.minecraft.item.tooltip.TooltipData",
        "net.minecraft.network.packet.CustomPayload",
        "net.minecraft.network.codec.PacketCodec",
        "net.minecraft.network.codec.PacketCodecs",
        "net.minecraft.network.RegistryByteBuf",
        "net.minecraft.server.network.ConnectedClientData",
        "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry",
        "java.util.SequencedCollection",
        "java.util.SequencedSet",
        "java.util.SequencedMap",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric1211To1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.runStage(this, projectDir, write, last = true) { root ->
            val info = Fabric1211To1201ProjectLayout.inspect(root, sdk::readText)
            val execution = RuleExecution()
            // Fail closed if the project contains Kotlin source files (.kt) under src/
            val srcDir = root.resolve("src")
            if (java.nio.file.Files.isDirectory(srcDir)) {
                val ktFiles = java.nio.file.Files.walk(srcDir).use { s ->
                    s.filter { java.nio.file.Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }.sorted().toList()
                }
                for (kt in ktFiles) {
                    execution.match("fabric.b1211.validate-no-1211-only-apis", kt, 1).refuse(
                        "[UNSUPPORTED_LOADER_API] Kotlin mod source '${root.relativize(kt)}' is unsupported by the Java AST backport pass."
                    )
                }
                if (ktFiles.isNotEmpty()) {
                    return@runStage execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
                }
            }
            // Validate strict Java 17 parsability for Fabric 1.20.1 target!
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            )

            val parsed = linkedMapOf<Path, CompilationUnit>()
            for (file in info.allJavaFiles) {
                val result = parser.parse(sdk.readText(file))
            if (!result.isSuccessful || result.result.isEmpty) {
                val msg = result.problems.joinToString("; ") { it.message }
                execution.match("fabric.b1211.validate-no-1211-only-apis", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Output Java source is not valid Java 17 syntax: $msg"
                )
                continue
            }
            parsed[file] = result.result.get()
        }
        val allTypes = Fabric1211To1201AstResolver.collectProjectTypes(parsed)
        val targetClasses = sdk.mappingTable.targetClasses
        val knownValidationTypes = forbiddenImports + setOf("net.minecraft.util.Identifier", "net.minecraft.text.PlainTextContent")

        var hadFailure = false
        for ((file, cu) in parsed) {
            val resolver = Fabric1211To1201AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric1211To1201AstResolver.YARN_1211_METHOD_RETURNS,
                knownFieldTypes = Fabric1211To1201AstResolver.YARN_1211_FIELD_TYPES,
                hierarchyParents = Fabric1211To1201AstResolver.YARN_1211_HIERARCHY,
                symbolSolverActive = false,
                knownTypeFqns = knownValidationTypes,
            )
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    execution.match("fabric.b1211.validate-no-1211-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.21.1/Java 21-only import remains after backport: $fqn"
                    )
                } else if (targetClasses.isNotEmpty() &&
                    (fqn.startsWith("net.minecraft.") || fqn.startsWith("com.mojang.blaze3d.")) &&
                    fqn !in targetClasses
                ) {
                    hadFailure = true
                    execution.match("fabric.b1211.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Mapped Minecraft/Blaze3D type '$fqn' does not exist in target Fabric 1.20.1 Yarn SDK."
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    execution.match("fabric.b1211.validate-no-1211-only-apis", file, t.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.21.1-only qualified type reference remains after backport: $fqn"
                    )
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    execution.match("fabric.b1211.validate-no-1211-only-apis", file, fa.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.21.1-only qualified static reference remains after backport: $fqn"
                    )
                }
                if (fa.nameAsString == "EMPTY" && resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') == "net.minecraft.text.PlainTextContent") {
                    hadFailure = true
                    execution.match("fabric.b1211.validate-no-1211-only-apis", file, fa.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.21.1-only PlainTextContent.EMPTY remains after backport."
                    )
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "of" && mc.nameAsString != "ofVanilla") continue
                val scopeFqn = mc.scope.map { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn == "net.minecraft.util.Identifier") {
                    hadFailure = true
                    execution.match("fabric.b1211.validate-no-1211-only-apis", file, mc.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.21.1-only Identifier.${mc.nameAsString}() factory call remains after backport."
                    )
                }
            }
        }
        val notes = if (!hadFailure && parsed.size == info.allJavaFiles.size) {
            execution.match("fabric.b1211.validate-no-1211-only-apis", root, 1).accept()
            if (targetClasses.isNotEmpty()) {
                execution.match("fabric.b1211.validate-target-sdk-types", root, 1).accept()
            }
            listOf(ReportNote("Validation", "Verified valid Java 17 syntax and zero 1.21.1-only imports, factories, or missing target 1.20.1 SDK types across ${info.allJavaFiles.size} Java files."))
        } else emptyList()
        execution.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
    }
}
