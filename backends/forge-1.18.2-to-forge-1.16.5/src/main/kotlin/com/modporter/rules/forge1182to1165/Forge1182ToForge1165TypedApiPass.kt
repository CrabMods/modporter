package com.modporter.rules.forge1182to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SwitchExpr
import com.github.javaparser.ast.expr.TextBlockLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * SDK-backed Java 17 (1.18.2 Mojang) -> Java 8 (1.16.5 MCP/SRG) AST migration pass.
 *
 * Guarantees:
 * - Strictly checks reverse mapping uniqueness and target SDK presence before rewriting.
 * - Leaves unrelated symbols untouched.
 * - Explicitly refuses Java 9-17 syntax that cannot be safely emitted as Java 8 (records,
 *   sealed classes/interfaces, pattern matching instanceof, switch expressions, unresolved `var`).
 * - Explicitly refuses ambiguous reverse mappings and 1.17/1.18-only Minecraft/Forge APIs.
 */
internal class Forge1182ToForge1165TypedApiPass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 Typed AST & Java 8 backport"
    override val order = 30
    override val registeredRuleIds = setOf(
        RULE_CLASS_RENAME,
        RULE_FIELD_RENAME,
        RULE_METHOD_RENAME,
        RULE_JAVA17_TEXT_BLOCK,
        RULE_JAVA17_VAR,
        RULE_REFUSAL_JAVA17_SYNTAX,
        RULE_REFUSAL_AMBIGUOUS,
        RULE_REFUSAL_UNSUPPORTED_FEATURE,
    )

    companion object {
        const val RULE_CLASS_RENAME = "forge1182-1165.class-rename"
        const val RULE_FIELD_RENAME = "forge1182-1165.field-rename"
        const val RULE_METHOD_RENAME = "forge1182-1165.method-rename"
        const val RULE_JAVA17_TEXT_BLOCK = "forge1182-1165.java17-text-block"
        const val RULE_JAVA17_VAR = "forge1182-1165.java17-var-downlevel"
        const val RULE_REFUSAL_JAVA17_SYNTAX = "forge1182-1165.refusal-java17-syntax"
        const val RULE_REFUSAL_AMBIGUOUS = "forge1182-1165.refusal-ambiguous-reverse"
        const val RULE_REFUSAL_UNSUPPORTED_FEATURE = "forge1182-1165.refusal-unsupported-feature"

        private val MIN_BUILD_HEIGHT_METHODS = setOf("getMinBuildHeight", "getHeight", "getMaxBuildHeight", "getSectionsCount", "getMinSection", "getMaxSection")
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val sourceIndex = sdkContext.sourceIndex
        val targetIndex = sdkContext.targetIndex
        if (sourceIndex == null || targetIndex == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.18.2 -> 1.16.5 Typed AST pass requires --sdk-lock with source and target SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val solver = sdkContext.createSourceSolver(project)
        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .apply {
                if (solver != null) setSymbolResolver(JavaSymbolSolver(solver))
            }
        val parser = JavaParser(parserConfig)
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        for (file in Forge1182BackportJavaLayout.javaFiles(project, includeTests = false)) {
            val rel = project.relativize(file)
            val original = Forge1182BackportJavaLayout.readUtf8(file)
            val parseResult = parser.parse(original)
            val cu = parseResult.result.orElse(null)
            if (cu == null) {
                errors += "$rel: failed to parse Java 17 source: ${parseResult.problems.joinToString("; ") { it.verboseMessage }}"
                continue
            }

            val fileChanges = mutableListOf<Change>()
            val fileErrors = mutableListOf<String>()
            transformCompilationUnit(cu, rel, sourceIndex, targetIndex, fileChanges, fileErrors)
            errors += fileErrors

            // Only emit rewritten file when this file had clean AST edits and zero refusals.
            if (fileChanges.isNotEmpty() && fileErrors.isEmpty()) {
                changes += fileChanges
                if (apply) {
                    Files.writeString(file, cu.toString(), UTF_8)
                }
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    internal fun transformCompilationUnit(
        cu: CompilationUnit,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val mappings = sdkContext.mappings

        // 1. Detect unsupported Java 9-17 syntax that cannot be losslessly downleveled to Java 8
        for (rec in cu.findAll(RecordDeclaration::class.java)) {
            val line = rec.begin.map { it.line }.orElse(1)
            errors += "$rel:$line: Java 16+ record '${rec.nameAsString}' cannot be losslessly auto-backported to Java 8"
        }
        for (mod in cu.findAll(Modifier::class.java)) {
            if (mod.keyword == Modifier.Keyword.SEALED || mod.keyword == Modifier.Keyword.NON_SEALED) {
                val line = mod.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: Java 17 sealed class/interface modifier cannot be backported to Java 8"
            }
        }
        for (inst in cu.findAll(InstanceOfExpr::class.java)) {
            if (inst.pattern.isPresent) {
                val line = inst.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: Java 16+ pattern-matching instanceof '${inst.pattern.get()}' cannot be auto-backported to Java 8"
            }
        }
        for (sw in cu.findAll(SwitchExpr::class.java)) {
            val line = sw.begin.map { it.line }.orElse(1)
            errors += "$rel:$line: Java 14+ switch expression cannot be auto-backported to Java 8"
        }
        for (entry in cu.findAll(SwitchEntry::class.java)) {
            if (entry.type != SwitchEntry.Type.STATEMENT_GROUP) {
                val line = entry.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: Java 14+ arrow switch entry cannot be auto-backported to Java 8"
            }
        }

        // 2. Collect original 1.18.2 imports BEFORE mutating AST so symbol solver resolves source types cleanly.
        val simpleToOldFqn = LinkedHashMap<String, String>()
        val simpleToNewFqn = LinkedHashMap<String, String>()
        for (imp in cu.imports) {
            if (imp.isAsterisk || imp.isStatic) continue
            val fqn = imp.nameAsString
            simpleToOldFqn[fqn.substringAfterLast('.')] = fqn
        }

        // 3. SDK-verified reverse field renames (planned against intact 1.18.2 AST before import/type mutations)
        val fieldEdits = mutableListOf<Triple<FieldAccessExpr, String, String>>()
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val owner1182 = resolveOwnerType(fa.scope, simpleToOldFqn, sourceIndex) ?: continue
            val fieldName = fa.nameAsString
            val mappedField = mappings.mapField(owner1182, fieldName, sourceIndex, targetIndex)
            if (mappedField != null && mappedField != fieldName) {
                fieldEdits += Triple(fa, mappedField, owner1182)
            }
        }

        // 4. SDK-verified reverse method renames + explicit negative-height & conflict refusals
        val methodEdits = mutableListOf<Triple<MethodCallExpr, String, String>>()
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val line = mc.begin.map { it.line }.orElse(1)
            val scopeExpr = mc.scope.orElse(null)
            val owner1182 = if (scopeExpr != null) resolveOwnerType(scopeExpr, simpleToOldFqn, sourceIndex) else null
            if (owner1182 == null) continue
            val methodName = mc.nameAsString
            val arity = mc.arguments.size

            // Explicit refusal for 1.17/1.18 variable/negative world height API
            if (methodName in MIN_BUILD_HEIGHT_METHODS && (owner1182 == "net.minecraft.world.level.LevelHeightAccessor" || sourceIndex.isSubtype(owner1182, "net.minecraft.world.level.LevelHeightAccessor"))) {
                if (methodName == "getMinBuildHeight" || methodName == "getMinSection" || methodName == "getMaxSection") {
                    errors += "$rel:$line: 1.17/1.18 variable world height method '$owner1182#$methodName' has no equivalent in 1.16.5 (fixed y in [0, 256))"
                    continue
                }
            }

            // Explicit refusal for known ambiguous method reverse mappings
            val matchingExcl = sourceIndex.findMethodByArity(owner1182, methodName, arity)
                .firstNotNullOfOrNull { m -> mappings.methodExclusion(m.owner, m.name, m.desc) }
            if (matchingExcl != null) {
                errors += "$rel:$line: ambiguous reverse method mapping for '$owner1182#$methodName' (${matchingExcl.candidates})"
                continue
            }

            val mappedMethod = mappings.mapMethodByArity(owner1182, methodName, arity, sourceIndex, targetIndex)
            if (mappedMethod != null && mappedMethod != methodName) {
                methodEdits += Triple(mc, mappedMethod, owner1182)
            }
        }

        // 5. Java 10 `var` local variable type inference (resolved against intact 1.18.2 AST)
        val varEdits = mutableListOf<Pair<VariableDeclarationExpr, String>>()
        for (vde in cu.findAll(VariableDeclarationExpr::class.java)) {
            if (vde.elementType !is VarType) continue
            val line = vde.begin.map { it.line }.orElse(1)
            val init = vde.variables.singleOrNull()?.initializer?.orElse(null)
            if (init == null) {
                errors += "$rel:$line: Java 10 'var' declaration without single initializer cannot be backported to Java 8"
                continue
            }
            val resolvedType = runCatching { init.calculateResolvedType() }.getOrNull()
            if (resolvedType == null || !resolvedType.isReferenceType && !resolvedType.isPrimitive) {
                errors += "$rel:$line: Java 10 'var' type for '${vde.variables.firstOrNull()?.nameAsString}' could not be unambiguously resolved for Java 8"
                continue
            }
            val typeDesc = resolvedType.describe()
            val mappedDesc = if (resolvedType is ResolvedReferenceType) {
                val mappedRaw = mappings.mapClassName(resolvedType.qualifiedName, targetIndex, dotInner = true)
                if (mappedRaw != null) mappedRaw.substringAfterLast('.') else resolvedType.qualifiedName.substringAfterLast('.')
            } else {
                typeDesc
            }
            varEdits += vde to mappedDesc
        }

        // 6. Apply planned field, method, `var`, and deterministic Java 15 text block edits
        for ((fa, mappedField, owner1182) in fieldEdits) {
            val line = fa.begin.map { it.line }.orElse(1)
            val oldName = fa.nameAsString
            fa.setName(mappedField)
            changes += Change(rel, line, "Reverse-map field $owner1182#$oldName -> $mappedField", oldName, mappedField, Confidence.HIGH, RULE_FIELD_RENAME)
        }
        for ((mc, mappedMethod, owner1182) in methodEdits) {
            val line = mc.begin.map { it.line }.orElse(1)
            val oldName = mc.nameAsString
            val arity = mc.arguments.size
            mc.setName(mappedMethod)
            changes += Change(rel, line, "Reverse-map method $owner1182#$oldName/$arity -> $mappedMethod", oldName, mappedMethod, Confidence.HIGH, RULE_METHOD_RENAME)
        }
        for ((vde, mappedDesc) in varEdits) {
            val line = vde.begin.map { it.line }.orElse(1)
            vde.variables.forEach { it.setType(mappedDesc) }
            changes += Change(rel, line, "Downlevel Java 10 'var' to explicit Java 8 type '$mappedDesc'", "var", mappedDesc, Confidence.MEDIUM, RULE_JAVA17_VAR)
        }
        for (tb in cu.findAll(TextBlockLiteralExpr::class.java)) {
            val line = tb.begin.map { it.line }.orElse(1)
            val unescaped = tb.stripIndent()
            val literal = StringLiteralExpr()
            literal.setString(unescaped)
            tb.replace(literal)
            changes += Change(rel, line, "Downlevel Java 15 text block to Java 8 string literal", "\"\"\"...\"\"\"", "\"...\"", Confidence.HIGH, RULE_JAVA17_TEXT_BLOCK)
        }

        // 7. Inspect and rewrite imports (refuse unsupported/ambiguous 1.18.2 classes)
        for (imp in cu.imports.toList()) {
            if (imp.isAsterisk) continue
            val fqn = imp.nameAsString
            val line = imp.begin.map { it.line }.orElse(1)

            // Check 1.17/1.18-only unsupported feature
            val unsupportedReason = mappings.unsupportedFeatureReason(fqn)
            if (unsupportedReason != null) {
                errors += "$rel:$line: unsupported 1.17/1.18 API '$fqn': $unsupportedReason"
                continue
            }
            // Check explicit ambiguous/semantic exclusion ledger
            val classExcl = mappings.classExclusion(fqn)
            if (classExcl != null) {
                errors += "$rel:$line: ambiguous or semantic-only reverse mapping for '$fqn' (${classExcl.kind}: ${classExcl.reason}; candidates: ${classExcl.candidates})"
                continue
            }
            // Check static import of member
            if (imp.isStatic) {
                val owner = fqn.substringBeforeLast('.', "")
                val member = fqn.substringAfterLast('.')
                val ownerUnsupported = mappings.unsupportedFeatureReason(owner)
                if (ownerUnsupported != null) {
                    errors += "$rel:$line: unsupported 1.17/1.18 static import from '$owner': $ownerUnsupported"
                    continue
                }
                val mappedOwner = mappings.mapClassName(owner, targetIndex, dotInner = true)
                val mappedField = mappings.mapField(owner, member, sourceIndex, targetIndex)
                if (mappedOwner != null) {
                    val newMember = mappedField ?: member
                    val newFqn = "$mappedOwner.$newMember"
                    if (newFqn != fqn) {
                        imp.setName(newFqn)
                        changes += Change(rel, line, "Reverse-map static import $fqn -> $newFqn", fqn, newFqn, Confidence.HIGH, RULE_CLASS_RENAME)
                    }
                }
                continue
            }

            // Regular class import
            val oldSimple = fqn.substringAfterLast('.')
            val mapped = mappings.mapClassName(fqn, targetIndex, dotInner = true)
            if (mapped != null && mapped != fqn) {
                imp.setName(mapped)
                simpleToNewFqn[oldSimple] = mapped
                changes += Change(rel, line, "Reverse-map class import $fqn -> $mapped", fqn, mapped, Confidence.HIGH, RULE_CLASS_RENAME)
            }
        }

        // 8. Rewrite simple & qualified type references matching renamed imports (never touching unrelated types)
        for (cit in cu.findAll(ClassOrInterfaceType::class.java)) {
            val simple = cit.nameAsString
            val scopeStr = cit.scope.map { it.toString() }.orElse(null)
            val fullName = if (scopeStr != null) "$scopeStr.$simple" else simpleToOldFqn[simple] ?: continue
            val line = cit.begin.map { it.line }.orElse(1)

            val citUnsupported = mappings.unsupportedFeatureReason(fullName)
            if (citUnsupported != null) {
                if (scopeStr != null) errors += "$rel:$line: unsupported 1.17/1.18 API '$fullName': $citUnsupported"
                continue
            }
            val citExcl = mappings.classExclusion(fullName)
            if (citExcl != null) {
                if (scopeStr != null) errors += "$rel:$line: ambiguous reverse mapping for '$fullName' (${citExcl.reason})"
                continue
            }

            val mapped = mappings.mapClassName(fullName, targetIndex, dotInner = true) ?: continue
            if (mapped != fullName) {
                val mappedSimple = mapped.substringAfterLast('.')
                if (scopeStr != null) {
                    cit.setScope(null)
                    cit.setName(mapped)
                    changes += Change(rel, line, "Reverse-map qualified type $fullName -> $mapped", fullName, mapped, Confidence.HIGH, RULE_CLASS_RENAME)
                } else if (mappedSimple != simple) {
                    cit.setName(mappedSimple)
                    changes += Change(rel, line, "Reverse-map type reference $simple -> $mappedSimple", simple, mappedSimple, Confidence.HIGH, RULE_CLASS_RENAME)
                }
            }
        }

        // 9. Rewrite static qualifier references (e.g. Blocks.STONE, Level.OVERWORLD) when imported
        for (ne in cu.findAll(NameExpr::class.java)) {
            if (ne.nameAsString !in simpleToOldFqn) continue
            val newFqn = simpleToNewFqn[ne.nameAsString] ?: continue
            val newSimple = newFqn.substringAfterLast('.')
            if (newSimple != ne.nameAsString) {
                val line = ne.begin.map { it.line }.orElse(1)
                val oldSimple = ne.nameAsString
                ne.setName(newSimple)
                changes += Change(rel, line, "Reverse-map type qualifier $oldSimple -> $newSimple", oldSimple, newSimple, Confidence.HIGH, RULE_CLASS_RENAME)
            }
        }
    }

    private fun resolveOwnerType(
        expr: com.github.javaparser.ast.expr.Expression,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
    ): String? {
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
        if (resolved is ResolvedReferenceType) {
            val qn = resolved.qualifiedName
            sourceIndex.resolveBinaryName(qn)?.let { return it }
            return qn
        }
        if (expr is NameExpr) {
            val mapped = simpleToOldFqn[expr.nameAsString]
            if (mapped != null) {
                return sourceIndex.resolveBinaryName(mapped) ?: mapped
            }
        }
        return null
    }
}
