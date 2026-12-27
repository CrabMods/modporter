package com.modporter.rules.fabric262toneoforge262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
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
 * Final strict fail-closed AST validation pass for `fabric@26.2 -> neoforge@26.2`.
 * Refuses any remaining `net.fabricmc.*` imports/references, Fabric internals, or non-portable
 * `@Mixin` targets (including missing target classes when `--sdk-lock` is provided).
 */
internal class FabricToNeo262ValidationPass(
    private val sdk: FabricToNeo262SdkContext,
) : Pass {
    override val name = "Fabric 26.2 -> NeoForge 26.2 Strict Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS,
        FabricToNeo262RuleIds.VALIDATE_PORTABLE_MIXINS,
    )

    override fun isApplicable(projectDir: Path): Boolean = true

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.2" && context.target.platform == "neoforge@26.2"

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeo262ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val exec = RuleExecution()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        )

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            if (file.toAbsolutePath().normalize() in state.removedDatagenFiles) continue
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, file, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Failed to parse migrated Java AST: ${res.problems.joinToString("; ") { it.message }}",
                )
                continue
            }
            parsed[file] = res.result.get()
        }

        val allTypes = FabricToNeo262AstResolver.collectProjectTypes(parsed)
        val targetSolver = sdk.createTargetSolver(info)
        var anyResidualError = parsed.size != info.allJavaFiles.size
        var mixinCount = 0

        for ((file, cu) in parsed) {
            val resolver = FabricToNeo262AstResolver(
                cu = cu,
                allTypes = allTypes,
                symbolSolverActive = false,
                typeSolver = targetSolver,
            )

            // 1. No residual net.fabricmc.* imports
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                if (sdk.hasTargetSdk() && !imp.isStatic && !imp.isAsterisk && fqn.startsWith("net.neoforged.") &&
                    !sdk.targetHasClass(fqn)) {
                    exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, file, imp.begin.map { it.line }.orElse(1)).refuse(
                        RefusalCategory.MISSING_TARGET_SDK, "Missing NeoForge 26.2 SDK owner $fqn.",
                    )
                    anyResidualError = true
                }
                if (fqn == "net.fabricmc" || fqn.startsWith("net.fabricmc.")) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    val kind = if (isFabricInternal(fqn)) "Fabric-only internal API" else "Unmigrated Fabric loader/API import"
                    exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "$kind remains after migration: $fqn",
                    )
                    anyResidualError = true
                }
            }

            for (annotation in cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)) {
                if (annotation.nameAsString.startsWith("net.fabricmc.")) {
                    exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, file, annotation.begin.map { it.line }.orElse(1)).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API, "Unmigrated annotation ${annotation.nameAsString}.",
                    )
                    anyResidualError = true
                }
            }

            // 2. No residual qualified net.fabricmc.* type references
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val chain = resolver.extractTypeNameChain(t)
                if (chain.startsWith("net.fabricmc.")) {
                    val line = t.begin.map { it.line }.orElse(1)
                    exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmigrated qualified Fabric type reference remains: $chain",
                    )
                    anyResidualError = true
                }
            }

            // 3. No residual qualified net.fabricmc.* static accesses
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val chain = resolver.extractQualifiedNameChain(fa) ?: continue
                if (chain.startsWith("net.fabricmc.")) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, file, line).refuse(
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmigrated qualified Fabric reference remains: $chain",
                    )
                    anyResidualError = true
                }
            }

            // 4. Verify @Mixin portability & target SDK existence
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val hasMixinAnn = td.annotations.any {
                    it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                }
                if (!hasMixinAnn) continue
                mixinCount++
                val line = td.begin.map { it.line }.orElse(1)
                val targets = resolver.resolveExactMixinTargets(td)
                if (targets == null || targets.isEmpty()) {
                    exec.match(FabricToNeo262RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "@Mixin on '${td.nameAsString}' has unresolvable or dynamic targets that cannot be verified for NeoForge 26.2.",
                    )
                    anyResidualError = true
                    continue
                }
                var mixinOk = true
                for (target in targets) {
                    if (target.startsWith("net.fabricmc.")) {
                        exec.match(FabricToNeo262RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "@Mixin '${td.nameAsString}' targets Fabric class '$target' which does not exist on NeoForge 26.2.",
                        )
                        mixinOk = false
                        anyResidualError = true
                    } else if (sdk.hasTargetSdk() && target !in allTypes && !sdk.targetHasClass(target)) {
                        exec.match(FabricToNeo262RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "@Mixin '${td.nameAsString}' target '$target' was not found in the pinned NeoForge 26.2 SDK.",
                        )
                        mixinOk = false
                        anyResidualError = true
                    }
                }
                if (mixinOk) {
                    exec.match(FabricToNeo262RuleIds.VALIDATE_PORTABLE_MIXINS, file, line).accept()
                }
            }
        }

        val notes = mutableListOf<ReportNote>()
        if (!anyResidualError) {
            val anchor = info.allJavaFiles.firstOrNull() ?: root
            exec.match(FabricToNeo262RuleIds.VALIDATE_NO_FABRIC_APIS, anchor, 1).accept()
            notes.add(
                ReportNote(
                    "Validation",
                    "Verified zero residual net.fabricmc.* imports/references across ${info.allJavaFiles.size} Java files ($mixinCount Mixin classes checked).",
                )
            )
        }
        return exec.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
    }

    private fun isFabricInternal(fqn: String): Boolean =
        fqn.startsWith("net.fabricmc.loader.impl.") ||
            fqn.startsWith("net.fabricmc.fabric.impl.") ||
            fqn.startsWith("net.fabricmc.fabric.mixin.")
}
