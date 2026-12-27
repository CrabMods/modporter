package com.modporter.rules.neoforge2612tofabric2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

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
        if (info.modsTomlParseError != null) {
            exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, root, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE, info.modsTomlParseError,
            )
            val failed = exec.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)).safeDecisions(root)
            state.recordBlocking(failed)
            if (commitToDisk) state.commitStagedToDisk()
            return failed
        }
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
            val sourceText = state.readEffectiveText(file)
            if (sourceText == null) {
                exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE, "Missing migrated Java source during validation.",
                )
                continue
            }
            val res = parser.parse(sourceText)
            if (!res.isSuccessful || res.result.isEmpty) {
                exec.match(NeoToFabric2612RuleIds.VALIDATE_NO_NEOFORGE_APIS, file, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Failed to parse migrated Java AST (${res.problems.size} problems).",
                )
                continue
            }
            parsed[file] = res.result.get()
        }

        val allTypes = NeoToFabric2612AstResolver.collectProjectTypes(parsed)
        val targetSolver = sdk.createTargetSolver(info)
        var anyResidualError = parsed.size != effectiveJavaFiles.size
        var mixinCount = 0
        for (config in info.mixinDeclarations) {
            for (member in config.commonMixins + config.clientMixins + config.serverMixins) {
                val key = "${config.packageName}.$member".replace('$', '.')
                if (allTypes[key]?.annotations?.none { it.nameAsString.substringAfterLast('.') == "Mixin" } != false) {
                    exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, config.configPath, 1).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE, "Mixin configuration member '$key' is missing or unproven.",
                    )
                    anyResidualError = true
                }
            }
        }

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
                    } else {
                        val bytecode = if (target in allTypes) null else sdk.targetBytecode(target)
                        if (bytecode == null) {
                            exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "@Mixin '${td.nameAsString}' has no verified Fabric bytecode for target '$target'.",
                            )
                            mixinOk = false
                            anyResidualError = true
                            continue
                        }
                        for (ann in td.findAll(AnnotationExpr::class.java)) {
                            val simple = ann.nameAsString.substringAfterLast('.')
                            val fields = (ann as? NormalAnnotationExpr)?.pairs.orEmpty()
                            if (simple !in MIXIN_INJECTOR_ANNS && fields.none { it.nameAsString in setOf("method", "at") }) continue
                            if (MixinProof.verify(ann, bytecode)) continue
                            val selector = fields.firstOrNull { it.nameAsString == "method" }?.value
                            val site = fields.firstOrNull { it.nameAsString == "at" }?.value
                            val detail = if (simple == "Inject") "$selector at $site" else "$site"
                            exec.match(NeoToFabric2612RuleIds.VALIDATE_PORTABLE_MIXINS, file, ann.begin.map { it.line }.orElse(line)).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Unproven @$simple selector, injection site or multiplicity for '$target' ($detail).",
                            )
                            mixinOk = false
                            anyResidualError = true
                        }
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
            .safeDecisions(root)
        if (commitToDisk) {
            state.recordBlocking(result)
            state.commitStagedToDisk()
        }
        return result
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
            fqn.startsWith("net.neoforged.neoforge.common.world.BiomeModifier")

    companion object {
        private val MIXIN_INJECTOR_ANNS = setOf(
            "Group", "Overwrite", "Shadow", "Accessor", "Invoker", "ModifyReceiver",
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
    }
}
