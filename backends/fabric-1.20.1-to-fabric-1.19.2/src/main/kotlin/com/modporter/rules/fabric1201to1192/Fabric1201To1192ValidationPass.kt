package com.modporter.rules.fabric1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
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
        "fabric.b1201.validate-mixin-targets",
    )

    private val validatedMixinAnns = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Overwrite", "Invoker",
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
        val table = sdk.mappingTable
        val targetClasses = table.targetClasses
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
                knownTypeFqns = forbiddenImports + deletedMovedImports + targetClasses,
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
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.')
                if (fqn != null && fqn in forbiddenImports) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-no-1201-only-apis", file, fa.begin.map { it.line }.orElse(1)).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.20.1-only qualified static reference remains after backport: $fqn"
                    )
                    continue
                }
                if (fqn != null) continue // Nested type reference, not a static field access
                if (table.targetFields.isNotEmpty()) {
                    val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    if ((ownerFqn.startsWith("net.minecraft.") || ownerFqn.startsWith("com.mojang.blaze3d.") || ownerFqn.startsWith("net.fabricmc.fabric.")) &&
                        ownerFqn in targetClasses &&
                        "$ownerFqn.${fa.nameAsString}" !in targetClasses &&
                        !table.hasTargetField(ownerFqn, fa.nameAsString)
                    ) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-target-sdk-types", file, fa.begin.map { it.line }.orElse(1)).refuse(
                            "[MISSING_TARGET_SDK] Static field '$ownerFqn.${fa.nameAsString}' does not exist in target Fabric 1.19.2 SDK bytecode."
                        )
                    }
                }
            }
            if (table.targetMethodDescriptors.isNotEmpty()) {
                if (validateMixinTargetsInCu(cu, file, resolver, table, execution)) {
                    hadFailure = true
                }
            }
        }
        val notes = if (!hadFailure && parsed.size == info.allJavaFiles.size) {
            execution.match("fabric.b1201.validate-no-1201-only-apis", root, 1).accept()
            if (targetClasses.isNotEmpty()) {
                execution.match("fabric.b1201.validate-target-sdk-types", root, 1).accept()
            }
            if (table.targetMethodDescriptors.isNotEmpty()) {
                execution.match("fabric.b1201.validate-mixin-targets", root, 1).accept()
            }
            listOf(ReportNote("Validation", "Verified zero 1.20.1-only imports, qualified refs, missing target 1.19.2 SDK types, or broken Mixin target signatures across ${info.allJavaFiles.size} Java files."))
        } else emptyList()
        return execution.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
    }

    private fun validateMixinTargetsInCu(
        cu: CompilationUnit,
        file: Path,
        resolver: Fabric1201To1192AstResolver,
        table: Fabric1201To1192MappingTable,
        execution: RuleExecution,
    ): Boolean {
        var failed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            if (mixinAnn is NormalAnnotationExpr && mixinAnn.pairs.any {
                    it.nameAsString == "remap" && (it.value as? BooleanLiteralExpr)?.value == false
                }
            ) continue
            val targets = resolver.resolveMixinTargets(td)
            if (targets.size != 1) continue
            val targetFqn = targets.single().replace('$', '.')
            if (targetFqn !in table.targetClasses) continue

            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                for (ann in md.annotations) {
                    val annName = ann.nameAsString.substringAfterLast('.')
                    if (annName !in validatedMixinAnns) continue
                    if (ann is NormalAnnotationExpr) {
                        val remapFalse = ann.pairs.any { it.nameAsString == "remap" && (it.value as? BooleanLiteralExpr)?.value == false }
                        val optionalReq = ann.pairs.any { it.nameAsString == "require" && it.value.toString().trim() == "0" }
                        if (remapFalse || optionalReq) continue
                    }
                    val selectors: List<String> = when (annName) {
                        "Overwrite" -> listOf(md.nameAsString)
                        "Invoker" -> when (ann) {
                            is SingleMemberAnnotationExpr -> listOfNotNull((ann.memberValue as? StringLiteralExpr)?.value)
                            is NormalAnnotationExpr -> listOfNotNull(
                                (ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value
                            )
                            else -> emptyList()
                        }
                        else -> {
                            val methodVal = (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "method" }?.value
                            when (methodVal) {
                                is StringLiteralExpr -> listOf(methodVal.value)
                                is ArrayInitializerExpr -> methodVal.values.mapNotNull { (it as? StringLiteralExpr)?.value }
                                else -> emptyList()
                            }
                        }
                    }
                    val line = md.begin.map { it.line }.orElse(1)
                    for (rawSel in selectors) {
                        val sel = rawSel.trim()
                        if (sel.isEmpty() || "*" in sel || "?" in sel || "lambda$" in sel) continue
                        var owner = targetFqn
                        var memberPart = sel
                        if (sel.startsWith("L") && ";" in sel) {
                            val semi = sel.indexOf(';')
                            owner = sel.substring(1, semi).replace('/', '.').replace('$', '.')
                            memberPart = sel.substring(semi + 1)
                            if (owner !in table.targetClasses) continue
                        }
                        val methodName = memberPart.substringBefore('(').substringAfterLast('.')
                        if (methodName.isEmpty() || methodName == "<clinit>") continue
                        val explicitDesc = if ('(' in memberPart) memberPart.substring(memberPart.indexOf('(')) else null
                        val avail = table.lookupTargetMethodDescriptors(owner, methodName, includeSupers = (annName == "Invoker"))
                        if (explicitDesc != null) {
                            if (explicitDesc !in avail) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @$annName target '${owner}.${methodName}${explicitDesc}' does not exist in Fabric 1.19.2 SDK bytecode (available: ${avail.ifEmpty { setOf("<none>") }})."
                                )
                            }
                        } else if (avail.isEmpty()) {
                            failed = true
                            execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                "[NON_LOSSLESS_FEATURE] Mixin @$annName target method '${owner}.${methodName}' does not exist in Fabric 1.19.2 SDK bytecode."
                            )
                        } else if (annName == "Inject") {
                            val ciIdx = md.parameters.indexOfFirst { p ->
                                val s = p.type.asString()
                                s == "CallbackInfo" || s.startsWith("CallbackInfoReturnable") ||
                                    s.endsWith(".CallbackInfo") || s.contains(".CallbackInfoReturnable")
                            }
                            if (ciIdx > 0 && avail.none { Fabric1201To1192MappingTable.countDescriptorParams(it) == ciIdx }) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @Inject handler '${md.nameAsString}' expects $ciIdx target parameter(s) on '${owner}.${methodName}', which matches no Fabric 1.19.2 SDK overload ($avail)."
                                )
                            }
                        }
                    }
                }
            }
        }
        return failed
    }
}
