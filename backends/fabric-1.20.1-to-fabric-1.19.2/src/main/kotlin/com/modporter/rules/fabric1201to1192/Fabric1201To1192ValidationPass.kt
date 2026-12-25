package com.modporter.rules.fabric1201to1192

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
import java.nio.file.Files
import java.nio.file.Path

internal class Fabric1201To1192ValidationPass(
    private val sdk: Fabric1201To1192SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.19.2 Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        "fabric.b1201.validate-no-1201-only-apis",
        "fabric.b1201.validate-target-sdk-types",
    )

    private val forbiddenImports = setOf(
        "net.minecraft.registry.Registries",
        "net.minecraft.registry.RegistryKeys",
        "net.minecraft.client.gui.DrawContext",
        "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
        "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
        "net.minecraft.entity.damage.DamageTypes",
        "net.minecraft.entity.damage.DamageType",
        "net.minecraft.entity.damage.DamageSources",
        "net.minecraft.block.BlockSetType",
        "net.minecraft.loot.context.LootContextParameterSet",
        "net.minecraft.registry.RegistryWrapper",
        "net.minecraft.registry.RegistryEntryLookup",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201To1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201To1192ProjectLayout.inspect(root)
        val execution = RuleExecution()

        val srcDir = root.resolve("src")
        if (Files.isDirectory(srcDir)) {
            val ktFiles = Files.walk(srcDir).use { s ->
                s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }.sorted().toList()
            }
            for (kt in ktFiles) {
                execution.match("fabric.b1201.validate-no-1201-only-apis", kt, 1).refuse(
                    "[UNSUPPORTED_LOADER_API] Kotlin mod source '${root.relativize(kt)}' is unsupported by the Java AST backport pass."
                )
            }
            if (ktFiles.isNotEmpty()) {
                return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
            }
        }

        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )
        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                execution.match("fabric.b1201.validate-no-1201-only-apis", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java 17 AST during validation."
                )
                continue
            }
            parsed[file] = result.result.get()
        }
        val allTypes = Fabric1201To1192AstResolver.collectProjectTypes(parsed)
        val targetClasses = sdk.mappingTable.targetClasses
        val deletedMovedImports = sdk.classRenames.keys

        var hadFailure = false
        for ((file, cu) in parsed) {
            val resolver = Fabric1201To1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric1201To1192AstResolver.YARN_1201_METHOD_RETURNS,
                knownFieldTypes = Fabric1201To1192AstResolver.YARN_1201_FIELD_TYPES,
                hierarchyParents = Fabric1201To1192AstResolver.YARN_1201_HIERARCHY,
                symbolSolverActive = false,
                knownTypeFqns = forbiddenImports + deletedMovedImports,
            )
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (imp.isAsterisk) {
                    if (fqn == "net.minecraft.item.trim" || fqn == "net.minecraft.resource.featuretoggle" ||
                        fqn in forbiddenImports || fqn in deletedMovedImports
                    ) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] 1.20.1-only or unmigrated wildcard import remains after backport: $fqn.*"
                        )
                    }
                    continue
                }
                if (imp.isStatic) {
                    val owner = fqn.substringBeforeLast('.', "")
                    if (owner in forbiddenImports || owner in deletedMovedImports ||
                        owner.startsWith("net.minecraft.item.trim.") || owner.startsWith("net.minecraft.resource.featuretoggle.")
                    ) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] 1.20.1-only or unmigrated static import remains after backport: $fqn"
                        )
                    }
                    continue
                }
                if (fqn in forbiddenImports || fqn in deletedMovedImports || fqn.startsWith("net.minecraft.item.trim.") || fqn.startsWith("net.minecraft.resource.featuretoggle.")) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.20.1-only or unmigrated import remains after backport: $fqn"
                    )
                } else if (targetClasses.isNotEmpty() &&
                    (fqn.startsWith("net.minecraft.") || fqn.startsWith("com.mojang.blaze3d.") || fqn.startsWith("net.fabricmc.fabric.")) &&
                    fqn !in targetClasses
                ) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Mapped Minecraft/Fabric type '$fqn' does not exist in target Fabric 1.19.2 Yarn SDK."
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports || fqn in deletedMovedImports) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-no-1201-only-apis", file, t.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.20.1-only qualified type reference remains after backport: $fqn"
                    )
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (fqn in forbiddenImports) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-no-1201-only-apis", file, fa.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.20.1-only qualified static reference remains after backport: $fqn"
                    )
                }
            }
        }
        val notes = if (!hadFailure && parsed.size == info.allJavaFiles.size) {
            execution.match("fabric.b1201.validate-no-1201-only-apis", root, 1).accept()
            if (targetClasses.isNotEmpty()) {
                execution.match("fabric.b1201.validate-target-sdk-types", root, 1).accept()
            }
            listOf(ReportNote("Validation", "Verified zero 1.20.1-only imports, qualified refs, or missing target 1.19.2 SDK types across ${info.allJavaFiles.size} Java files."))
        } else emptyList()
        return execution.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
    }
}
