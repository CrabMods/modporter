package com.modporter.rules.neoforge2612tofabric2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Final strict fail-closed AST validation pass for `neoforge@26.1.2 -> fabric@26.1.2`.
 * Refuses any remaining `net.neoforged.*` imports/references, NeoForge internals, or non-portable
 * `@Mixin` targets (including missing target classes when `--sdk-lock` is provided).
 */
internal class NeoToFabric2612ValidationPass(
    private val sdk: NeoToFabric2612SdkContext,
) : Pass {
    override val name = "NeoForge 26.1.2 -> Fabric 26.1.2 Strict Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS,
        NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS,
    )

    override fun isApplicable(projectDir: Path): Boolean = true

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@26.1.2" && context.target.platform == "fabric@26.1.2"

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, commitToDisk = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, commitToDisk = true)

    private fun execute(projectDir: Path, commitToDisk: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoToFabric2612ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val exec = RuleExecution()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        // Build virtual post-migration view of Java files (combining disk + stagedWrites - stagedDeletes)
        val effectiveJavaFiles = linkedSetOf<Path>()
        for (f in info.allJavaFiles) {
            val norm = f.toAbsolutePath().normalize()
            if (norm !in state.stagedDeletes) effectiveJavaFiles.add(norm)
        }
        for (f in state.stagedWrites.keys) {
            val norm = f.toAbsolutePath().normalize()
            if (norm.fileName.toString().endsWith(".java") && norm !in state.stagedDeletes) {
                effectiveJavaFiles.add(norm)
            }
        }

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in effectiveJavaFiles.sortedBy { it.toString() }) {
            val sourceText = state.stagedWrites[file] ?: if (file.isRegularFile()) file.readText() else continue
            val res = parser.parse(sourceText)
            if (!res.isSuccessful || res.result.isEmpty) {
                exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Failed to parse migrated Java AST: ${res.problems.joinToString("; ") { it.message }}",
                )
                continue
            }
            parsed[file] = res.result.get()
        }

        val allTypes = NeoToFabric2612AstResolver.collectProjectTypes(parsed)
        val targetSolver = sdk.createTargetSolver(info)
        var anyResidualError = false
        var mixinCount = 0

        for ((file, cu) in parsed) {
            val resolver = NeoToFabric2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                symbolSolverActive = false,
                typeSolver = targetSolver,
            )

            // 1. No residual net.neoforged.* imports
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                if (fqn == "net.neoforged" || fqn.startsWith("net.neoforged.")) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    val kind = if (isNeoForgeExclusiveApi(fqn)) "NeoForge-only API" else "Unmigrated NeoForge loader/API import"
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "$kind remains after migration: $fqn",
                    )
                    anyResidualError = true
                }
            }

            // 2. No residual qualified net.neoforged.* type references
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val chain = resolver.extractTypeNameChain(t)
                if (chain.startsWith("net.neoforged.")) {
                    val line = t.begin.map { it.line }.orElse(1)
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmigrated qualified NeoForge type reference remains: $chain",
                    )
                    anyResidualError = true
                }
            }

            // 3. No residual qualified net.neoforged.* static accesses
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val chain = resolver.extractQualifiedNameChain(fa) ?: continue
                if (chain.startsWith("net.neoforged.")) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmigrated qualified NeoForge reference remains: $chain",
                    )
                    anyResidualError = true
                }
            }

            // 3b. No residual qualified @net.neoforged.* annotations
            for (ann in cu.findAll(AnnotationExpr::class.java)) {
                val annName = ann.nameAsString
                if (annName == "net.neoforged" || annName.startsWith("net.neoforged.")) {
                    val line = ann.begin.map { it.line }.orElse(1)
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmigrated qualified NeoForge annotation remains: @$annName",
                    )
                    anyResidualError = true
                }
            }

            // 4. Verify @Mixin portability & target Fabric 26.1.2 SDK existence
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val hasMixinAnn = td.annotations.any {
                    it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                }
                if (!hasMixinAnn) continue
                mixinCount++
                val line = td.begin.map { it.line }.orElse(1)
                val targets = resolver.resolveExactMixinTargets(td)
                if (targets == null || targets.isEmpty()) {
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "@Mixin on '${td.nameAsString}' has unresolvable or dynamic targets that cannot be verified for Fabric 26.1.2.",
                    )
                    anyResidualError = true
                    continue
                }
                var mixinOk = true
                for (target in targets) {
                    if (target.startsWith("net.neoforged.")) {
                        exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "@Mixin '${td.nameAsString}' targets NeoForge class '$target' which does not exist on Fabric 26.1.2.",
                        )
                        mixinOk = false
                        anyResidualError = true
                    } else if (sdk.hasTargetSdk() && target !in allTypes && !sdk.targetHasClass(target)) {
                        exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "@Mixin '${td.nameAsString}' target '$target' was not found in the pinned Fabric 26.1.2 SDK.",
                        )
                        mixinOk = false
                        anyResidualError = true
                    }
                }
                if (mixinOk && sdk.hasTargetSdk()) {
                    if (!validateMixinMemberTargetsAgainstSdk(td, targets, allTypes, file, exec)) {
                        mixinOk = false
                        anyResidualError = true
                    }
                }
                if (mixinOk) {
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).accept()
                }
            }
        }

        val notes = mutableListOf<ReportNote>()
        if (!anyResidualError) {
            val anchor = effectiveJavaFiles.firstOrNull() ?: root
            exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, anchor, 1).accept()
            notes.add(
                ReportNote(
                    "Validation",
                    "Verified zero residual net.neoforged.* imports/references/annotations across ${effectiveJavaFiles.size} Java files ($mixinCount Mixin classes checked).",
                )
            )
        }
        val result = exec.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
        if (commitToDisk) {
            state.recordBlocking(result)
            state.commitStagedToDisk()
        }
        return result
    }

    private fun validateMixinMemberTargetsAgainstSdk(
        td: TypeDeclaration<*>,
        targets: Set<String>,
        allTypes: Map<String, TypeDeclaration<*>>,
        file: Path,
        exec: RuleExecution,
    ): Boolean {
        var ok = true
        for (ann in td.findAll(AnnotationExpr::class.java)) {
            val simple = ann.nameAsString.substringAfterLast('.')
            val annLine = ann.begin.map { it.line }.orElse(1)
            if (ann is NormalAnnotationExpr && simple in MIXIN_INJECTOR_ANNS) {
                val methodExpr = ann.pairs.firstOrNull { it.nameAsString == "method" }?.value
                if (methodExpr != null) {
                    for (raw in extractStringLiterals(methodExpr)) {
                        val cleaned = raw.trim()
                        if (cleaned.isEmpty() || '*' in cleaned || cleaned.startsWith("<clinit>")) continue
                        val explicitMatch = EXPLICIT_OWNER_METHOD_RX.matchEntire(cleaned)
                        if (explicitMatch != null) {
                            val ownerDot = explicitMatch.groupValues[1].replace('/', '.')
                            val mName = explicitMatch.groupValues[2]
                            val mDesc = explicitMatch.groupValues[3]
                            if (ownerDot !in allTypes && sdk.targetHasMemberInHierarchy(ownerDot, mName, mDesc, isMethod = true) == false) {
                                exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, annLine).refuse(
                                    RefusalCategory.MISSING_TARGET_SDK,
                                    "@Mixin '${td.nameAsString}' injector method target '$cleaned' does not exist in pinned Fabric 26.1.2 SDK.",
                                )
                                ok = false
                            }
                        } else if ('(' in cleaned) {
                            val idx = cleaned.indexOf('(')
                            val mName = cleaned.substring(0, idx)
                            val mDesc = cleaned.substring(idx)
                            if (mName.isNotEmpty() && mDesc.startsWith("(") && ')' in mDesc && mDesc.indexOf(')') < mDesc.lastIndex) {
                                val anySdkTargetHas = targets.any { t ->
                                    t in allTypes || sdk.targetClassMembers(t)?.methods?.contains(mName to mDesc) != false
                                }
                                if (!anySdkTargetHas) {
                                    exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, annLine).refuse(
                                        RefusalCategory.MISSING_TARGET_SDK,
                                        "@Mixin '${td.nameAsString}' injector method '$cleaned' was not found in pinned Fabric 26.1.2 SDK target(s) ${targets.joinToString(", ")}.",
                                    )
                                    ok = false
                                }
                            }
                        } else if (SIMPLE_METHOD_NAME_RX.matches(cleaned)) {
                            val anySdkTargetHas = targets.any { t ->
                                t in allTypes || sdk.targetClassMembers(t)?.methods?.any { it.first == cleaned } != false
                            }
                            if (!anySdkTargetHas) {
                                exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, annLine).refuse(
                                    RefusalCategory.MISSING_TARGET_SDK,
                                    "@Mixin '${td.nameAsString}' injector method '$cleaned' was not found in pinned Fabric 26.1.2 SDK target(s) ${targets.joinToString(", ")} (possible NeoForge-patched method).",
                                )
                                ok = false
                            }
                        }
                    }
                }
            }
            if (ann is NormalAnnotationExpr && simple == "At") {
                val targetExpr = ann.pairs.firstOrNull { it.nameAsString == "target" }?.value ?: continue
                for (raw in extractStringLiterals(targetExpr)) {
                    val cleaned = raw.trim()
                    if (cleaned.isEmpty() || '*' in cleaned) continue
                    val methodRef = EXPLICIT_OWNER_METHOD_RX.matchEntire(cleaned)
                    if (methodRef != null) {
                        val ownerDot = methodRef.groupValues[1].replace('/', '.')
                        val mName = methodRef.groupValues[2]
                        val mDesc = methodRef.groupValues[3]
                        if (ownerDot !in allTypes && sdk.targetHasMemberInHierarchy(ownerDot, mName, mDesc, isMethod = true) == false) {
                            exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, annLine).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "@Mixin '${td.nameAsString}' @At target method '$cleaned' does not exist in pinned Fabric 26.1.2 SDK (possible NeoForge-patched signature).",
                            )
                            ok = false
                        }
                        continue
                    }
                    val fieldRef = EXPLICIT_OWNER_FIELD_RX.matchEntire(cleaned)
                    if (fieldRef != null) {
                        val ownerDot = fieldRef.groupValues[1].replace('/', '.')
                        val fName = fieldRef.groupValues[2]
                        val fDesc = fieldRef.groupValues[3]
                        if (ownerDot !in allTypes && sdk.targetHasMemberInHierarchy(ownerDot, fName, fDesc, isMethod = false) == false) {
                            exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, annLine).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "@Mixin '${td.nameAsString}' @At target field '$cleaned' does not exist in pinned Fabric 26.1.2 SDK (possible NeoForge-patched field).",
                            )
                            ok = false
                        }
                    }
                }
            }
        }
        return ok
    }

    private fun extractStringLiterals(expr: Expression): List<String> = when (expr) {
        is StringLiteralExpr -> listOf(expr.value)
        is ArrayInitializerExpr -> expr.values.flatMap { extractStringLiterals(it) }
        else -> emptyList()
    }

    private fun isNeoForgeExclusiveApi(fqn: String): Boolean =
        fqn.startsWith("net.neoforged.neoforge.capabilities.") ||
            fqn.startsWith("net.neoforged.neoforge.attachment.") ||
            fqn.startsWith("net.neoforged.neoforge.registries.datamaps.") ||
            fqn.startsWith("net.neoforged.neoforge.transfer.") ||
            fqn.startsWith("net.neoforged.neoforge.entity.PartEntity") ||
            fqn.startsWith("net.neoforged.neoforge.common.loot.") ||
            fqn.startsWith("net.neoforged.neoforge.common.brewing.") ||
            fqn.startsWith("net.neoforged.neoforge.fluids.") ||
            fqn.startsWith("net.neoforged.neoforge.client.extensions.") ||
            fqn.startsWith("net.neoforged.neoforge.client.gui.ConfigurationScreen") ||
            fqn.startsWith("net.neoforged.neoforge.client.gui.IConfigScreenFactory") ||
            fqn.startsWith("net.neoforged.neoforge.client.renderstate.") ||
            fqn.startsWith("net.neoforged.neoforge.common.ModConfigSpec") ||
            fqn.startsWith("net.neoforged.neoforge.common.world.BiomeModifier")

    companion object {
        private val MIXIN_INJECTOR_ANNS = setOf(
            "Inject",
            "ModifyArg",
            "ModifyArgs",
            "ModifyVariable",
            "ModifyConstant",
            "Redirect",
            "ModifyReturnValue",
            "ModifyExpressionValue",
            "WrapOperation",
            "WrapWithCondition",
            "WrapMethod",
        )
        private val EXPLICIT_OWNER_METHOD_RX = Regex("""^L([A-Za-z0-9_/$]+);([A-Za-z0-9_$<>]+)(\([^)]*\).+)$""")
        private val EXPLICIT_OWNER_FIELD_RX = Regex("""^L([A-Za-z0-9_/$]+);([A-Za-z0-9_$]+):(.+)$""")
        private val SIMPLE_METHOD_NAME_RX = Regex("""^[A-Za-z_][A-Za-z0-9_$]*$""")
    }
}
