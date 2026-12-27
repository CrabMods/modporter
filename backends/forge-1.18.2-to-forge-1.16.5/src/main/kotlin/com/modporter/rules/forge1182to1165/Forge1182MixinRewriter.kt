package com.modporter.rules.forge1182to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/**
 * Paired-SDK SpongePowered Mixin verifier and lossless 1.18.2 (Mojang) -> 1.16.5 (MCP/SRG) rewriter.
 *
 * Verifies every @Mixin target class, @Accessor field, @Shadow field/method, @Invoker method/ctor,
 * injector (@Inject/@Redirect/@Modify*) target method, and @At(target=...) member descriptor against
 * BOTH sourceIndex (1.18.2) and targetIndex (1.16.5) bytecode.
 *
 * Policy: strictly fail-closed — emits explicit [MISSING_TARGET_SDK], [AMBIGUOUS_TARGET], or
 * [NON_LOSSLESS_FEATURE] refusals whenever a target class, member, or erased signature cannot be
 * losslessly proven in the 1.16.5 MCP SDK.
 */
internal object Forge1182MixinRewriter {
    const val RULE_MIXIN_ACCESSOR = "forge1182-1165.mixin.accessor-remap"
    const val RULE_MIXIN_SHADOW = "forge1182-1165.mixin.shadow-remap"
    const val RULE_MIXIN_INJECT = "forge1182-1165.mixin.inject-remap"
    const val RULE_MIXIN_INVOKER = "forge1182-1165.mixin.invoker-verify"
    const val RULE_MIXIN_OVERWRITE = "forge1182-1165.mixin.overwrite-remap"

    private val INJECTOR_ANNOTATIONS = setOf(
        "Inject",
        "Redirect",
        "ModifyArg",
        "ModifyArgs",
        "ModifyVariable",
        "ModifyConstant",
    )

    private val CALLBACK_SIMPLE_NAMES = setOf("CallbackInfo", "CallbackInfoReturnable")

    private val STDLIB_IMPLICIT_TYPES = mapOf(
        "Object" to "java.lang.Object",
        "String" to "java.lang.String",
        "Class" to "java.lang.Class",
        "Boolean" to "java.lang.Boolean",
        "Byte" to "java.lang.Byte",
        "Character" to "java.lang.Character",
        "Short" to "java.lang.Short",
        "Integer" to "java.lang.Integer",
        "Long" to "java.lang.Long",
        "Float" to "java.lang.Float",
        "Double" to "java.lang.Double",
        "Number" to "java.lang.Number",
        "CharSequence" to "java.lang.CharSequence",
        "Comparable" to "java.lang.Comparable",
        "Runnable" to "java.lang.Runnable",
        "Throwable" to "java.lang.Throwable",
        "Exception" to "java.lang.Exception",
        "RuntimeException" to "java.lang.RuntimeException",
        "Iterable" to "java.lang.Iterable",
    )

    internal data class PlannedMixinEdit(
        val line: Int,
        val description: String,
        val before: String,
        val after: String,
        val ruleId: String,
        val applyAction: () -> Unit,
    )

    private data class ResolvedMixinTarget(
        val src1182: String,
        val tgt1165: String,
    )

    private data class ParsedSelector(
        val ownerInternal: String?,
        val name: String,
        val desc: String?,
        val isField: Boolean,
        val ownerUsesDotSep: Boolean = false,
    )

    fun planMixinRewrites(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        isLocallyShadowed: (NameExpr, String) -> Boolean,
        errors: MutableList<String>,
    ): List<PlannedMixinEdit> {
        val edits = mutableListOf<PlannedMixinEdit>()
        for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = findAnnotation(td.annotations, "Mixin") ?: continue
            val targets = extractAndVerifyMixinTargets(
                mixinAnn = mixinAnn,
                rel = rel,
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                resolveTypeFqn = resolveTypeFqn,
                edits = edits,
                errors = errors,
            )
            if (targets.isEmpty()) continue

            // 1. @Accessor & @Invoker methods (interfaces or abstract methods)
            for (md in td.methods) {
                val accessorAnn = findAnnotation(md.annotations, "Accessor")
                if (accessorAnn != null) {
                    planAccessor(
                        md = md,
                        ann = accessorAnn,
                        targets = targets,
                        rel = rel,
                        simpleToOldFqn = simpleToOldFqn,
                        pkg = pkg,
                        sourceClassFqns = sourceClassFqns,
                        sourceIndex = sourceIndex,
                        targetIndex = targetIndex,
                        mappings = mappings,
                        resolveTypeFqn = resolveTypeFqn,
                        edits = edits,
                        errors = errors,
                    )
                }
                val invokerAnn = findAnnotation(md.annotations, "Invoker")
                if (invokerAnn != null) {
                    planInvoker(
                        md = md,
                        ann = invokerAnn,
                        targets = targets,
                        rel = rel,
                        simpleToOldFqn = simpleToOldFqn,
                        pkg = pkg,
                        sourceClassFqns = sourceClassFqns,
                        sourceIndex = sourceIndex,
                        targetIndex = targetIndex,
                        mappings = mappings,
                        resolveTypeFqn = resolveTypeFqn,
                        edits = edits,
                        errors = errors,
                    )
                }
            }

            // 2. @Shadow fields
            for (fd in td.fields) {
                val shadowAnn = findAnnotation(fd.annotations, "Shadow") ?: continue
                planShadowField(
                    mixinType = td,
                    fd = fd,
                    ann = shadowAnn,
                    targets = targets,
                    rel = rel,
                    simpleToOldFqn = simpleToOldFqn,
                    pkg = pkg,
                    sourceClassFqns = sourceClassFqns,
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    mappings = mappings,
                    resolveTypeFqn = resolveTypeFqn,
                    isLocallyShadowed = isLocallyShadowed,
                    edits = edits,
                    errors = errors,
                )
            }

            // 3. @Shadow methods & Injector annotations (@Inject, @Redirect, @Modify*)
            for (md in td.methods) {
                val shadowAnn = findAnnotation(md.annotations, "Shadow")
                if (shadowAnn != null) {
                    planShadowMethod(
                        mixinType = td,
                        md = md,
                        ann = shadowAnn,
                        targets = targets,
                        rel = rel,
                        sourceIndex = sourceIndex,
                        targetIndex = targetIndex,
                        mappings = mappings,
                        resolveTypeFqn = resolveTypeFqn,
                        edits = edits,
                        errors = errors,
                    )
                }
                val overwriteAnn = findAnnotation(md.annotations, "Overwrite")
                if (overwriteAnn != null) {
                    planOverwriteMethod(
                        mixinType = td,
                        md = md,
                        targets = targets,
                        rel = rel,
                        sourceIndex = sourceIndex,
                        targetIndex = targetIndex,
                        mappings = mappings,
                        resolveTypeFqn = resolveTypeFqn,
                        edits = edits,
                        errors = errors,
                    )
                }
                for (ann in md.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple in INJECTOR_ANNOTATIONS) {
                        planInjectorAnnotation(
                            md = md,
                            ann = ann,
                            annSimple = annSimple,
                            targets = targets,
                            rel = rel,
                            sourceIndex = sourceIndex,
                            targetIndex = targetIndex,
                            mappings = mappings,
                            resolveTypeFqn = resolveTypeFqn,
                            edits = edits,
                            errors = errors,
                        )
                    }
                }
            }
        }
        return edits
    }

    private fun extractAndVerifyMixinTargets(
        mixinAnn: AnnotationExpr,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ): List<ResolvedMixinTarget> {
        val out = mutableListOf<ResolvedMixinTarget>()
        val line = mixinAnn.begin.map { it.line }.orElse(1)

        fun collectClassExprs(expr: Expression): List<ClassExpr> = when (expr) {
            is ClassExpr -> listOf(expr)
            is ArrayInitializerExpr -> expr.values.filterIsInstance<ClassExpr>()
            else -> emptyList()
        }

        fun collectStringLiterals(expr: Expression): List<StringLiteralExpr> = when (expr) {
            is StringLiteralExpr -> listOf(expr)
            is ArrayInitializerExpr -> expr.values.filterIsInstance<StringLiteralExpr>()
            else -> emptyList()
        }

        val classExprs = mutableListOf<ClassExpr>()
        val targetStrings = mutableListOf<StringLiteralExpr>()
        when (mixinAnn) {
            is SingleMemberAnnotationExpr -> classExprs += collectClassExprs(mixinAnn.memberValue)
            is NormalAnnotationExpr -> {
                for (pair in mixinAnn.pairs) {
                    when (pair.nameAsString) {
                        "value" -> classExprs += collectClassExprs(pair.value)
                        "targets" -> targetStrings += collectStringLiterals(pair.value)
                    }
                }
            }
        }

        for (ce in classExprs) {
            val fqn1182 = resolveTypeFqn(ce.type as? ClassOrInterfaceType) ?: continue
            val bin1182 = sourceIndex.resolveBinaryName(fqn1182) ?: fqn1182
            resolveAndRecordTarget(bin1182, null, line, rel, sourceIndex, targetIndex, mappings, out, edits, errors)
        }
        for (lit in targetStrings) {
            val raw = lit.value.trim()
            val normalized = raw.removePrefix("L").removeSuffix(";").replace('/', '.')
            val bin1182 = sourceIndex.resolveBinaryName(normalized) ?: normalized
            resolveAndRecordTarget(bin1182, lit, lit.begin.map { it.line }.orElse(line), rel, sourceIndex, targetIndex, mappings, out, edits, errors)
        }
        return out
    }

    private fun resolveAndRecordTarget(
        bin1182: String,
        targetLiteral: StringLiteralExpr?,
        line: Int,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        out: MutableList<ResolvedMixinTarget>,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val isSdkOwned = sourceIndex.has(bin1182) || isMinecraftOrForgeClass(bin1182)
        if (!isSdkOwned) return

        val unsupported = mappings.unsupportedFeatureReason(bin1182)
        if (unsupported != null) {
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] @Mixin target '$bin1182' is 1.17/1.18-only: $unsupported"
            return
        }
        val excl = mappings.classExclusion(bin1182)
        if (excl != null) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Mixin target '$bin1182' has ambiguous reverse mapping (${excl.reason}; candidates: ${excl.candidates})"
            return
        }
        val tgt1165 = mappings.mapClassName(bin1182, targetIndex, dotInner = false)
            ?: bin1182.takeIf { targetIndex.has(it) }
        if (tgt1165 == null) {
            errors += "$rel:$line: [MISSING_TARGET_SDK] @Mixin target class '$bin1182' has no verified equivalent in 1.16.5 target SDK"
            return
        }
        if (targetLiteral != null) {
            val oldVal = targetLiteral.value
            val usesSlash = '/' in oldVal && '.' !in oldVal
            val formatted = if (usesSlash) tgt1165.replace('.', '/') else tgt1165
            if (formatted != oldVal) {
                edits += PlannedMixinEdit(
                    line = line,
                    description = "Reverse-map @Mixin targets literal '$oldVal' -> '$formatted'",
                    before = oldVal,
                    after = formatted,
                    ruleId = Forge1182ToForge1165TypedApiPass.RULE_CLASS_RENAME,
                    applyAction = { targetLiteral.setString(formatted) },
                )
            }
        }
        out += ResolvedMixinTarget(bin1182, tgt1165)
    }

    private fun planAccessor(
        md: MethodDeclaration,
        ann: AnnotationExpr,
        targets: List<ResolvedMixinTarget>,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val line = md.begin.map { it.line }.orElse(1)
        val explicitVal = extractAnnotationString(ann, "value")
        val isGetter = md.parameters.isEmpty() && !md.type.isVoidType
        val isSetter = md.parameters.size == 1 && md.type.isVoidType
        if (!isGetter && !isSetter) {
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] @Accessor method '${md.nameAsString}' does not match getter (0 args) or setter (1 arg, void) shape"
            return
        }
        val expectedAstType = if (isGetter) md.type else md.parameters[0].type

        val inferredName = inferAccessorFieldName(md.nameAsString, targets.first().src1182, sourceIndex)
        val srcFieldName = explicitVal ?: inferredName
        if (srcFieldName == null) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Accessor method '${md.nameAsString}' has no explicit field name and does not match get/is/set naming"
            return
        }

        val resolvedNames = LinkedHashSet<String>()
        for (target in targets) {
            val mapped = verifyAndMapField(
                target = target,
                fieldName = srcFieldName,
                expectedAstType = expectedAstType,
                mode = if (isGetter) FieldCheckMode.ACCESSOR_GETTER else FieldCheckMode.ACCESSOR_SETTER,
                rel = rel,
                line = line,
                contextLabel = "@Accessor '${md.nameAsString}'",
                simpleToOldFqn = simpleToOldFqn,
                pkg = pkg,
                sourceClassFqns = sourceClassFqns,
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                resolveTypeFqn = resolveTypeFqn,
                errors = errors,
            ) ?: return
            resolvedNames += mapped
        }
        if (resolvedNames.size != 1) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Accessor '${md.nameAsString}' maps to conflicting field names across @Mixin targets: $resolvedNames"
            return
        }
        val tgtField = resolvedNames.single()
        val needsExplicitAnnotation = if (explicitVal != null) {
            tgtField != explicitVal
        } else {
            tgtField != inferredName
        }
        if (needsExplicitAnnotation) {
            val beforeText = ann.toString()
            val afterDesc = "@Accessor(\"$tgtField\")"
            edits += PlannedMixinEdit(
                line = line,
                description = "Remap @Accessor '${md.nameAsString}' field '$srcFieldName' -> '$tgtField'",
                before = beforeText,
                after = afterDesc,
                ruleId = RULE_MIXIN_ACCESSOR,
                applyAction = { setAnnotationValue(ann, tgtField) },
            )
        }
    }

    private fun planShadowField(
        mixinType: ClassOrInterfaceDeclaration,
        fd: FieldDeclaration,
        ann: AnnotationExpr,
        targets: List<ResolvedMixinTarget>,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        isLocallyShadowed: (NameExpr, String) -> Boolean,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val prefix = extractAnnotationString(ann, "prefix") ?: "shadow\$"
        for (v in fd.variables) {
            val line = v.begin.map { it.line }.orElse(1)
            val rawVarName = v.nameAsString
            val hasPrefix = prefix.isNotEmpty() && rawVarName.startsWith(prefix)
            val srcFieldName = if (hasPrefix) rawVarName.removePrefix(prefix) else rawVarName

            val resolvedNames = LinkedHashSet<String>()
            for (target in targets) {
                val mapped = verifyAndMapField(
                    target = target,
                    fieldName = srcFieldName,
                    expectedAstType = v.type,
                    mode = FieldCheckMode.SHADOW_EXACT,
                    rel = rel,
                    line = line,
                    contextLabel = "@Shadow field '$rawVarName'",
                    simpleToOldFqn = simpleToOldFqn,
                    pkg = pkg,
                    sourceClassFqns = sourceClassFqns,
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    mappings = mappings,
                    resolveTypeFqn = resolveTypeFqn,
                    errors = errors,
                ) ?: return
                resolvedNames += mapped
            }
            if (resolvedNames.size != 1) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] @Shadow field '$rawVarName' maps to conflicting field names across @Mixin targets: $resolvedNames"
                return
            }
            val tgtField = resolvedNames.single()
            if (tgtField != srcFieldName) {
                val newVarName = if (hasPrefix) "$prefix$tgtField" else tgtField
                edits += PlannedMixinEdit(
                    line = line,
                    description = "Remap @Shadow field '$rawVarName' -> '$newVarName' (target ${targets.first().tgt1165})",
                    before = rawVarName,
                    after = newVarName,
                    ruleId = RULE_MIXIN_SHADOW,
                    applyAction = {
                        v.setName(newVarName)
                        renameShadowFieldUsages(mixinType, rawVarName, newVarName, isLocallyShadowed)
                    },
                )
            }
        }
    }

    private fun planShadowMethod(
        mixinType: ClassOrInterfaceDeclaration,
        md: MethodDeclaration,
        ann: AnnotationExpr,
        targets: List<ResolvedMixinTarget>,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val line = md.begin.map { it.line }.orElse(1)
        val prefix = extractAnnotationString(ann, "prefix") ?: "shadow\$"
        val rawMethodName = md.nameAsString
        val hasPrefix = prefix.isNotEmpty() && rawMethodName.startsWith(prefix)
        val srcMethodName = if (hasPrefix) rawMethodName.removePrefix(prefix) else rawMethodName
        val arity = md.parameters.size
        val paramHints = md.parameters.map { astTypeToHint(it.type, resolveTypeFqn) }

        val resolvedNames = LinkedHashSet<String>()
        for (target in targets) {
            val mapped = verifyAndMapMethodByArity(
                target = target,
                methodName = srcMethodName,
                arity = arity,
                paramHints = paramHints,
                allowAnyArityFallback = false,
                rel = rel,
                line = line,
                contextLabel = "@Shadow method '$rawMethodName'",
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                errors = errors,
            ) ?: return
            resolvedNames += mapped
        }
        if (resolvedNames.size != 1) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Shadow method '$rawMethodName' maps to conflicting method names across @Mixin targets: $resolvedNames"
            return
        }
        val tgtMethod = resolvedNames.single()
        if (tgtMethod != srcMethodName) {
            val newMethodName = if (hasPrefix) "$prefix$tgtMethod" else tgtMethod
            edits += PlannedMixinEdit(
                line = line,
                description = "Remap @Shadow method '$rawMethodName' -> '$newMethodName' (target ${targets.first().tgt1165})",
                before = rawMethodName,
                after = newMethodName,
                ruleId = RULE_MIXIN_SHADOW,
                applyAction = {
                    md.setName(newMethodName)
                    renameShadowMethodUsages(mixinType, rawMethodName, newMethodName, arity)
                },
            )
        }
    }

    private fun planOverwriteMethod(
        mixinType: ClassOrInterfaceDeclaration,
        md: MethodDeclaration,
        targets: List<ResolvedMixinTarget>,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val line = md.begin.map { it.line }.orElse(1)
        val srcMethodName = md.nameAsString
        val arity = md.parameters.size
        val paramHints = md.parameters.map { astTypeToHint(it.type, resolveTypeFqn) }

        val resolvedNames = LinkedHashSet<String>()
        for (target in targets) {
            val mapped = verifyAndMapMethodByArity(
                target = target,
                methodName = srcMethodName,
                arity = arity,
                paramHints = paramHints,
                allowAnyArityFallback = false,
                rel = rel,
                line = line,
                contextLabel = "@Overwrite method '$srcMethodName'",
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                errors = errors,
            ) ?: return
            resolvedNames += mapped
        }
        if (resolvedNames.size != 1) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Overwrite method '$srcMethodName' maps to conflicting method names across @Mixin targets: $resolvedNames"
            return
        }
        val tgtMethod = resolvedNames.single()
        if (tgtMethod != srcMethodName) {
            edits += PlannedMixinEdit(
                line = line,
                description = "Remap @Overwrite method '$srcMethodName' -> '$tgtMethod' (target ${targets.first().tgt1165})",
                before = srcMethodName,
                after = tgtMethod,
                ruleId = RULE_MIXIN_OVERWRITE,
                applyAction = {
                    md.setName(tgtMethod)
                    renameShadowMethodUsages(mixinType, srcMethodName, tgtMethod, arity)
                },
            )
        }
    }

    private fun planInvoker(
        md: MethodDeclaration,
        ann: AnnotationExpr,
        targets: List<ResolvedMixinTarget>,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val line = md.begin.map { it.line }.orElse(1)
        val explicitVal = extractAnnotationString(ann, "value")
        val inferredName = inferInvokerMethodName(md.nameAsString)
        val srcMethodName = explicitVal ?: inferredName
        if (srcMethodName == null) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Invoker method '${md.nameAsString}' has no explicit target and does not match call/invoke naming"
            return
        }
        val arity = md.parameters.size
        if (srcMethodName == "<init>") {
            val expectedParamDescs = md.parameters.map { p ->
                astTypeToTargetErasedDesc(p.type, simpleToOldFqn, pkg, sourceClassFqns, targetIndex, mappings, resolveTypeFqn)
            }
            val expectedParamsStr = if (expectedParamDescs.all { it != null }) {
                "(${expectedParamDescs.joinToString("")})"
            } else {
                null
            }
            for (target in targets) {
                val ctors = targetIndex.declaredMethods(target.tgt1165).filter {
                    it.name == "<init>" && it.arity == arity && (expectedParamsStr == null || it.params == expectedParamsStr)
                }
                if (ctors.isEmpty()) {
                    errors += "$rel:$line: [MISSING_TARGET_SDK] @Invoker(\"<init>\") with ${expectedParamsStr ?: "$arity parameter(s)"} has no matching constructor on 1.16.5 target '${target.tgt1165}'"
                    return
                }
            }
            return
        }

        val paramHints = md.parameters.map { astTypeToHint(it.type, resolveTypeFqn) }
        val resolvedNames = LinkedHashSet<String>()
        for (target in targets) {
            val mapped = verifyAndMapMethodByArity(
                target = target,
                methodName = srcMethodName,
                arity = arity,
                paramHints = paramHints,
                allowAnyArityFallback = false,
                rel = rel,
                line = line,
                contextLabel = "@Invoker '${md.nameAsString}'",
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                errors = errors,
            ) ?: return
            resolvedNames += mapped
        }
        if (resolvedNames.size != 1) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @Invoker '${md.nameAsString}' maps to conflicting method names across @Mixin targets: $resolvedNames"
            return
        }
        val tgtMethod = resolvedNames.single()
        val needsUpdate = if (explicitVal != null) tgtMethod != explicitVal else tgtMethod != inferredName
        if (needsUpdate) {
            val beforeText = ann.toString()
            edits += PlannedMixinEdit(
                line = line,
                description = "Remap @Invoker '${md.nameAsString}' target '$srcMethodName' -> '$tgtMethod'",
                before = beforeText,
                after = "@Invoker(\"$tgtMethod\")",
                ruleId = RULE_MIXIN_INVOKER,
                applyAction = { setAnnotationValue(ann, tgtMethod) },
            )
        }
    }

    private fun planInjectorAnnotation(
        md: MethodDeclaration,
        ann: AnnotationExpr,
        annSimple: String,
        targets: List<ResolvedMixinTarget>,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val normAnn = ann as? NormalAnnotationExpr ?: return
        val methodPair = normAnn.pairs.firstOrNull { it.nameAsString == "method" }
        val methodLiterals = methodPair?.value?.let { extractStringLiterals(it) }.orEmpty()

        // Extract handler parameter hints and callback type (CallbackInfo vs CallbackInfoReturnable) for @Inject
        val injectCallbackSimple: String? = if (annSimple == "Inject") {
            md.parameters
                .map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
                .firstOrNull { it in CALLBACK_SIMPLE_NAMES }
        } else {
            null
        }
        val injectParamHints: List<String?>? = if (annSimple == "Inject") {
            val beforeCi = mutableListOf<String?>()
            for (p in md.parameters) {
                val simple = p.typeAsString.substringBefore('<').substringAfterLast('.')
                if (simple in CALLBACK_SIMPLE_NAMES) break
                if (p.annotations.any { it.nameAsString.substringAfterLast('.') == "Local" }) break
                beforeCi += astTypeToHint(p.type, resolveTypeFqn)
            }
            beforeCi
        } else {
            null
        }

        for (lit in methodLiterals) {
            val raw = lit.value.trim()
            val line = lit.begin.map { it.line }.orElse(md.begin.map { it.line }.orElse(1))
            if (raw.isEmpty()) continue
            if ('*' in raw) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] @$annSimple wildcard target selector '$raw' cannot be statically verified on 1.16.5"
                continue
            }
            val parsed = parseSelector(raw)
            if (parsed.isField) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] @$annSimple method selector '$raw' uses unexpected field descriptor syntax"
                continue
            }

            val remappedSelectors = LinkedHashSet<String>()
            var failed = false
            for (target in targets) {
                val effectiveTarget = if (parsed.ownerInternal != null) {
                    val ownerFqn = parsed.ownerInternal.replace('/', '.')
                    val ownerBin = sourceIndex.resolveBinaryName(ownerFqn) ?: ownerFqn
                    val mappedOwner = mappings.mapClassName(ownerBin, targetIndex, dotInner = false)
                        ?: ownerBin.takeIf { targetIndex.has(it) }
                    if (mappedOwner == null) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] @$annSimple target owner '$ownerBin' in '$raw' has no verified 1.16.5 target"
                        failed = true
                        break
                    }
                    ResolvedMixinTarget(ownerBin, mappedOwner)
                } else {
                    target
                }

                val remapped = verifyAndMapInjectorMethod(
                    target = effectiveTarget,
                    parsed = parsed,
                    injectParamHints = injectParamHints,
                    rawSelector = raw,
                    annSimple = annSimple,
                    rel = rel,
                    line = line,
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    mappings = mappings,
                    errors = errors,
                )
                if (remapped == null) {
                    failed = true
                    break
                }
                if (annSimple == "Inject" && injectCallbackSimple != null) {
                    val remappedParsed = parseSelector(remapped)
                    val tgtMethods = if (remappedParsed.desc != null) {
                        targetIndex.findMethodsByName(effectiveTarget.tgt1165, remappedParsed.name)
                            .filter { it.desc == remappedParsed.desc }
                    } else if (injectParamHints != null) {
                        val byArity = targetIndex.findMethodByArity(effectiveTarget.tgt1165, remappedParsed.name, injectParamHints.size)
                        if (byArity.isNotEmpty()) byArity else targetIndex.findMethodsByName(effectiveTarget.tgt1165, remappedParsed.name)
                    } else {
                        targetIndex.findMethodsByName(effectiveTarget.tgt1165, remappedParsed.name)
                    }
                    if (tgtMethods.isNotEmpty()) {
                        if (injectCallbackSimple == "CallbackInfoReturnable" && tgtMethods.all { it.returnType == "V" }) {
                            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] @Inject handler uses CallbackInfoReturnable, but 1.16.5 target '${effectiveTarget.tgt1165}#${remappedParsed.name}' returns void"
                            failed = true
                            break
                        }
                        if (injectCallbackSimple == "CallbackInfo" && tgtMethods.all { it.returnType != "V" }) {
                            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] @Inject handler uses CallbackInfo (void), but 1.16.5 target '${effectiveTarget.tgt1165}#${remappedParsed.name}' returns non-void '${tgtMethods.first().returnType}'"
                            failed = true
                            break
                        }
                    }
                }
                remappedSelectors += remapped
            }
            if (failed) continue
            if (remappedSelectors.size != 1) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] @$annSimple target '$raw' maps to conflicting selectors across @Mixin targets: $remappedSelectors"
                continue
            }
            val newSelector = remappedSelectors.single()
            if (newSelector != raw) {
                edits += PlannedMixinEdit(
                    line = line,
                    description = "Remap @$annSimple target method '$raw' -> '$newSelector'",
                    before = raw,
                    after = newSelector,
                    ruleId = RULE_MIXIN_INJECT,
                    applyAction = { lit.setString(newSelector) },
                )
            }
        }

        // Also verify & remap every nested @At(target = "...") inside this injector annotation
        for (atAnn in normAnn.findAll(AnnotationExpr::class.java)) {
            if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
            val atNorm = atAnn as? NormalAnnotationExpr ?: continue
            val atTargetPair = atNorm.pairs.firstOrNull { it.nameAsString == "target" } ?: continue
            val targetLit = atTargetPair.value as? StringLiteralExpr ?: continue
            val atValue = extractAnnotationString(atNorm, "value")?.uppercase() ?: ""
            planAtTarget(
                targetLit = targetLit,
                atValue = atValue,
                rel = rel,
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                edits = edits,
                errors = errors,
            )
        }
    }

    private fun planAtTarget(
        targetLit: StringLiteralExpr,
        atValue: String,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        edits: MutableList<PlannedMixinEdit>,
        errors: MutableList<String>,
    ) {
        val raw = targetLit.value.trim()
        val line = targetLit.begin.map { it.line }.orElse(1)
        if (raw.isEmpty()) return

        // Class-only @At(value = "NEW", target = "Lnet/minecraft/...;") or "net/minecraft/..."
        if (atValue == "NEW" && '(' !in raw && ':' !in raw) {
            val isJvmWrapped = raw.startsWith("L") && raw.endsWith(";")
            val inner = if (isJvmWrapped) raw.substring(1, raw.length - 1) else raw
            val ownerFqn = inner.replace('/', '.')
            val ownerBin = sourceIndex.resolveBinaryName(ownerFqn) ?: ownerFqn
            if (!sourceIndex.has(ownerBin) && !isMinecraftOrForgeClass(ownerBin)) return
            val mappedOwner = mappings.mapClassName(ownerBin, targetIndex, dotInner = false)
                ?: ownerBin.takeIf { targetIndex.has(it) }
            if (mappedOwner == null) {
                errors += "$rel:$line: [MISSING_TARGET_SDK] @At(NEW) target class '$ownerBin' has no verified 1.16.5 target"
                return
            }
            val formatted = if (isJvmWrapped) "L${mappedOwner.replace('.', '/')};" else mappedOwner.replace('.', '/')
            if (formatted != raw) {
                edits += PlannedMixinEdit(
                    line = line,
                    description = "Remap @At(NEW) target '$raw' -> '$formatted'",
                    before = raw,
                    after = formatted,
                    ruleId = RULE_MIXIN_INJECT,
                    applyAction = { targetLit.setString(formatted) },
                )
            }
            return
        }

        val parsed = parseSelector(raw)
        val ownerInternal = parsed.ownerInternal ?: return
        val ownerFqn = ownerInternal.replace('/', '.')
        val ownerBin = sourceIndex.resolveBinaryName(ownerFqn) ?: ownerFqn
        if (!sourceIndex.has(ownerBin) && !isMinecraftOrForgeClass(ownerBin)) return

        val unsupported = mappings.unsupportedFeatureReason(ownerBin)
        if (unsupported != null) {
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] @At target owner '$ownerBin' is 1.17/1.18-only: $unsupported"
            return
        }
        val excl = mappings.classExclusion(ownerBin)
        if (excl != null) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] @At target owner '$ownerBin' has ambiguous reverse mapping (${excl.reason})"
            return
        }
        val tgtOwner = mappings.mapClassName(ownerBin, targetIndex, dotInner = false)
            ?: ownerBin.takeIf { targetIndex.has(it) }
        if (tgtOwner == null) {
            errors += "$rel:$line: [MISSING_TARGET_SDK] @At target owner '$ownerBin' in '$raw' has no verified 1.16.5 target"
            return
        }
        val targetPair = ResolvedMixinTarget(ownerBin, tgtOwner)

        if (parsed.isField) {
            val desc = parsed.desc ?: return
            val mappedDesc = mapJvmTypeDescriptor(desc, mappings, targetIndex, rel, line, "@At field '$raw'", errors) ?: return
            val tgtField = resolveFieldNameOnly(targetPair, parsed.name, rel, line, "@At target '$raw'", sourceIndex, targetIndex, mappings, errors) ?: return
            val tgtMember = targetIndex.findField(tgtOwner, tgtField)
            if (tgtMember == null || tgtMember.desc != mappedDesc) {
                errors += "$rel:$line: [MISSING_TARGET_SDK] @At field target '$raw' resolved to '$tgtOwner#$tgtField:$mappedDesc' which does not match 1.16.5 bytecode (${tgtMember?.desc ?: "missing"})"
                return
            }
            val ownerPrefix = if (parsed.ownerUsesDotSep) {
                "${tgtOwner.replace('.', '/')}."
            } else {
                "L${tgtOwner.replace('.', '/')};"
            }
            val newTarget = "$ownerPrefix$tgtField:$mappedDesc"
            if (newTarget != raw) {
                edits += PlannedMixinEdit(
                    line = line,
                    description = "Remap @At field target '$raw' -> '$newTarget'",
                    before = raw,
                    after = newTarget,
                    ruleId = RULE_MIXIN_INJECT,
                    applyAction = { targetLit.setString(newTarget) },
                )
            }
        } else {
            val remapped = verifyAndMapInjectorMethod(
                target = targetPair,
                parsed = parsed,
                injectParamHints = null,
                rawSelector = raw,
                annSimple = "At",
                rel = rel,
                line = line,
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                errors = errors,
            ) ?: return
            if (remapped != raw) {
                edits += PlannedMixinEdit(
                    line = line,
                    description = "Remap @At method target '$raw' -> '$remapped'",
                    before = raw,
                    after = remapped,
                    ruleId = RULE_MIXIN_INJECT,
                    applyAction = { targetLit.setString(remapped) },
                )
            }
        }
    }

    private fun verifyAndMapInjectorMethod(
        target: ResolvedMixinTarget,
        parsed: ParsedSelector,
        injectParamHints: List<String?>?,
        rawSelector: String,
        annSimple: String,
        rel: Path,
        line: Int,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        errors: MutableList<String>,
    ): String? {
        val ownerPrefix = when {
            parsed.ownerInternal == null -> ""
            parsed.ownerUsesDotSep -> "${target.tgt1165.replace('.', '/')}."
            else -> "L${target.tgt1165.replace('.', '/')};"
        }
        val methodName = parsed.name
        val desc1182 = parsed.desc

        // Constructor / static initializer targets
        if (methodName == "<init>" || methodName == "<clinit>") {
            if (desc1182 != null) {
                val mappedDesc = mapJvmMethodDescriptor(desc1182, mappings, targetIndex, rel, line, "@$annSimple '$rawSelector'", errors)
                    ?: return null
                val mappedParams = mappedDesc.substring(0, mappedDesc.indexOf(')') + 1)
                val match = targetIndex.declaredMethods(target.tgt1165).firstOrNull { it.name == methodName && it.params == mappedParams }
                if (match == null) {
                    errors += "$rel:$line: [MISSING_TARGET_SDK] @$annSimple constructor '$methodName$mappedDesc' not found on 1.16.5 target '${target.tgt1165}'"
                    return null
                }
                return "$ownerPrefix$methodName$mappedDesc"
            }
            if (methodName == "<init>" && injectParamHints != null && injectParamHints.isNotEmpty()) {
                val match = targetIndex.declaredMethods(target.tgt1165).any { it.name == "<init>" && it.arity == injectParamHints.size }
                if (!match) {
                    errors += "$rel:$line: [MISSING_TARGET_SDK] @$annSimple constructor '<init>' with ${injectParamHints.size} arg(s) not found on 1.16.5 target '${target.tgt1165}'"
                    return null
                }
            } else if (targetIndex.declaredMethods(target.tgt1165).none { it.name == methodName }) {
                errors += "$rel:$line: [MISSING_TARGET_SDK] @$annSimple target '$methodName' not found on 1.16.5 target '${target.tgt1165}'"
                return null
            }
            return "$ownerPrefix$methodName"
        }

        // Exact JVM descriptor provided in selector (e.g. "swap(II)V")
        if (desc1182 != null) {
            val mappedDesc = mapJvmMethodDescriptor(desc1182, mappings, targetIndex, rel, line, "@$annSimple '$rawSelector'", errors)
                ?: return null
            val mappedParams = mappedDesc.substring(0, mappedDesc.indexOf(')') + 1)
            val arity = Forge1182BackportSdkIndex.descriptorArity(desc1182)
            val srcParams = desc1182.substring(0, desc1182.indexOf(')') + 1)
            val srcExists = sourceIndex.findMethod(target.src1182, methodName, srcParams) != null

            if (srcExists) {
                for (anc in sourceIndex.ancestors(target.src1182)) {
                    val excl = mappings.methodExclusion(anc, methodName, desc1182)
                    if (excl != null) {
                        errors += "$rel:$line: [AMBIGUOUS_TARGET] @$annSimple target '$rawSelector' is excluded due to ambiguity (${excl.candidates})"
                        return null
                    }
                    mappings.methodRenames[Forge1182ToForge1165Mappings.MethodKey(anc, methodName, desc1182)]?.let { rev ->
                        val tgtName = rev.mcpName.ifEmpty { rev.srgName }
                        val found = targetIndex.findMethod(target.tgt1165, tgtName, mappedParams)
                        if (found != null && found.desc == mappedDesc) {
                            return "$ownerPrefix$tgtName$mappedDesc"
                        }
                    }
                    Forge1182ToForge1165Mappings.FORGE_REVERSE_METHOD_RENAMES[Triple(anc, methodName, arity)]?.let { forgeName ->
                        val found = targetIndex.findMethod(target.tgt1165, forgeName, mappedParams)
                        if (found != null && found.desc == mappedDesc) {
                            return "$ownerPrefix$forgeName$mappedDesc"
                        }
                    }
                }
                val unchanged = targetIndex.findMethod(target.tgt1165, methodName, mappedParams)
                if (unchanged != null && unchanged.desc == mappedDesc) {
                    return "$ownerPrefix$methodName$mappedDesc"
                }
                errors += "$rel:$line: [MISSING_TARGET_SDK] @$annSimple target '$rawSelector' (mapped desc '$mappedDesc') has no matching method on 1.16.5 target '${target.tgt1165}'"
                return null
            } else {
                // Target-only match (e.g. explicit 1.16.5 MCP/SRG name)
                val direct = targetIndex.findMethod(target.tgt1165, methodName, mappedParams)
                if (direct != null && direct.desc == mappedDesc) {
                    return "$ownerPrefix$methodName$mappedDesc"
                }
                errors += "$rel:$line: [MISSING_TARGET_SDK] @$annSimple target '$rawSelector' not found on 1.18.2 '${target.src1182}' or 1.16.5 '${target.tgt1165}'"
                return null
            }
        }

        // Plain method name selector (no descriptor)
        val mappedName = if (injectParamHints != null) {
            val hasSourceOfArity = sourceIndex.findMethodByArity(target.src1182, methodName, injectParamHints.size).isNotEmpty()
            if (hasSourceOfArity) {
                verifyAndMapMethodByArity(
                    target = target,
                    methodName = methodName,
                    arity = injectParamHints.size,
                    paramHints = injectParamHints,
                    allowAnyArityFallback = false,
                    rel = rel,
                    line = line,
                    contextLabel = "@$annSimple target '$rawSelector'",
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    mappings = mappings,
                    errors = errors,
                )
            } else {
                verifyAndMapMethodByArity(
                    target = target,
                    methodName = methodName,
                    arity = injectParamHints.size,
                    paramHints = injectParamHints,
                    allowAnyArityFallback = injectParamHints.isEmpty(),
                    rel = rel,
                    line = line,
                    contextLabel = "@$annSimple target '$rawSelector'",
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    mappings = mappings,
                    errors = errors,
                )
            }
        } else {
            verifyAndMapMethodAnyArity(
                target = target,
                methodName = methodName,
                rel = rel,
                line = line,
                contextLabel = "@$annSimple target '$rawSelector'",
                sourceIndex = sourceIndex,
                targetIndex = targetIndex,
                mappings = mappings,
                errors = errors,
            )
        } ?: return null

        return "$ownerPrefix$mappedName"
    }

    private fun verifyAndMapMethodByArity(
        target: ResolvedMixinTarget,
        methodName: String,
        arity: Int,
        paramHints: List<String?>,
        allowAnyArityFallback: Boolean,
        rel: Path,
        line: Int,
        contextLabel: String,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        errors: MutableList<String>,
    ): String? {
        val srcMatches = sourceIndex.findMethodByArity(target.src1182, methodName, arity)
        if (srcMatches.isNotEmpty()) {
            val excl = srcMatches
                .filter { m -> mappings.descriptorMatchesHints(m.desc, paramHints, sourceIndex) }
                .firstNotNullOfOrNull { m -> mappings.methodExclusion(m.owner, m.name, m.desc) }
            if (excl != null) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] $contextLabel on '${target.src1182}#$methodName/$arity' has ambiguous reverse mapping (${excl.candidates})"
                return null
            }
            val mapped = mappings.mapMethodByArity(target.src1182, methodName, arity, sourceIndex, targetIndex, paramHints)
            if (mapped != null && targetIndex.findMethodByArity(target.tgt1165, mapped, arity).isNotEmpty()) {
                return mapped
            }
            // Check whether multiple conflicting overloads caused mapMethodByArity to return null vs missing in target
            if (targetIndex.findMethodByArity(target.tgt1165, methodName, arity).isNotEmpty()) {
                return methodName
            }
            errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel '${target.src1182}#$methodName/$arity' has no verified matching method on 1.16.5 target '${target.tgt1165}'"
            return null
        }

        if (allowAnyArityFallback && sourceIndex.findMethodsByName(target.src1182, methodName).isNotEmpty()) {
            return verifyAndMapMethodAnyArity(target, methodName, rel, line, contextLabel, sourceIndex, targetIndex, mappings, errors)
        }

        // Not present in 1.18.2 sourceIndex: accept ONLY if already verified on 1.16.5 targetIndex (e.g. explicit 1.16.5 MCP/SRG name)
        val tgtByArity = targetIndex.findMethodByArity(target.tgt1165, methodName, arity)
        if (tgtByArity.isNotEmpty()) return methodName
        if (allowAnyArityFallback && targetIndex.findMethodsByName(target.tgt1165, methodName).isNotEmpty()) return methodName

        errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel method '$methodName' not found on 1.18.2 '${target.src1182}' or 1.16.5 '${target.tgt1165}'"
        return null
    }

    private fun verifyAndMapMethodAnyArity(
        target: ResolvedMixinTarget,
        methodName: String,
        rel: Path,
        line: Int,
        contextLabel: String,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        errors: MutableList<String>,
    ): String? {
        val srcMethods = sourceIndex.findMethodsByName(target.src1182, methodName)
        if (srcMethods.isNotEmpty()) {
            val excl = srcMethods.firstNotNullOfOrNull { m -> mappings.methodExclusion(m.owner, m.name, m.desc) }
            if (excl != null) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] $contextLabel on '${target.src1182}#$methodName' has ambiguous reverse mapping (${excl.candidates})"
                return null
            }
            val mapped = mappings.mapMethodAnyArity(target.src1182, methodName, sourceIndex, targetIndex)
            if (mapped != null && targetIndex.findMethodsByName(target.tgt1165, mapped).isNotEmpty()) {
                return mapped
            }
            // If all source overloads are unchanged on target
            val anyRenamed = sourceIndex.ancestors(target.src1182).any { anc ->
                mappings.methodsByOwnerName[anc to methodName].orEmpty().isNotEmpty()
            }
            if (!anyRenamed && targetIndex.findMethodsByName(target.tgt1165, methodName).isNotEmpty()) {
                return methodName
            }
            errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel '${target.src1182}#$methodName' has no unique verified method on 1.16.5 target '${target.tgt1165}'"
            return null
        }

        if (targetIndex.findMethodsByName(target.tgt1165, methodName).isNotEmpty()) {
            return methodName
        }
        errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel method '$methodName' not found on 1.18.2 '${target.src1182}' or 1.16.5 '${target.tgt1165}'"
        return null
    }

    private enum class FieldCheckMode { ACCESSOR_GETTER, ACCESSOR_SETTER, SHADOW_EXACT }

    private fun verifyAndMapField(
        target: ResolvedMixinTarget,
        fieldName: String,
        expectedAstType: Type,
        mode: FieldCheckMode,
        rel: Path,
        line: Int,
        contextLabel: String,
        simpleToOldFqn: Map<String, String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        errors: MutableList<String>,
    ): String? {
        val tgtFieldName = resolveFieldNameOnly(target, fieldName, rel, line, contextLabel, sourceIndex, targetIndex, mappings, errors)
            ?: return null
        val tgtMember = targetIndex.findField(target.tgt1165, tgtFieldName)
        if (tgtMember == null) {
            errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel resolved field '${target.tgt1165}#$tgtFieldName' missing from 1.16.5 target SDK"
            return null
        }
        val expectedDesc = astTypeToTargetErasedDesc(
            astType = expectedAstType,
            simpleToOldFqn = simpleToOldFqn,
            pkg = pkg,
            sourceClassFqns = sourceClassFqns,
            targetIndex = targetIndex,
            mappings = mappings,
            resolveTypeFqn = resolveTypeFqn,
        )
        if (expectedDesc != null && !isFieldDescCompatible(expectedDesc, tgtMember.desc, mode, targetIndex)) {
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] $contextLabel expects type '$expectedDesc' but 1.16.5 field '${target.tgt1165}#$tgtFieldName' has incompatible descriptor '${tgtMember.desc}'"
            return null
        }
        return tgtFieldName
    }

    private fun resolveFieldNameOnly(
        target: ResolvedMixinTarget,
        fieldName: String,
        rel: Path,
        line: Int,
        contextLabel: String,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        errors: MutableList<String>,
    ): String? {
        for (anc in sourceIndex.ancestors(target.src1182)) {
            val excl = mappings.excludedEntries["$anc#$fieldName"]
            if (excl != null) {
                errors += "$rel:$line: [AMBIGUOUS_TARGET] $contextLabel field '$anc#$fieldName' has ambiguous reverse mapping (${excl.candidates})"
                return null
            }
        }
        val srcField = sourceIndex.findField(target.src1182, fieldName)
        if (srcField != null) {
            val mapped = mappings.mapField(target.src1182, fieldName, sourceIndex, targetIndex)
            if (mapped != null && targetIndex.findField(target.tgt1165, mapped) != null) {
                return mapped
            }
            if (targetIndex.findField(target.tgt1165, fieldName) != null) {
                return fieldName
            }
            errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel target field '${target.src1182}#$fieldName' has no verified field on 1.16.5 target '${target.tgt1165}'"
            return null
        }

        // Not found on 1.18.2 sourceIndex: accept only if already verified directly on 1.16.5 targetIndex
        if (targetIndex.findField(target.tgt1165, fieldName) != null) {
            return fieldName
        }
        errors += "$rel:$line: [MISSING_TARGET_SDK] $contextLabel target field '$fieldName' not found on 1.18.2 '${target.src1182}' or 1.16.5 '${target.tgt1165}'"
        return null
    }

    private fun isFieldDescCompatible(
        expectedDesc: String,
        actualDesc: String,
        mode: FieldCheckMode,
        targetIndex: Forge1182BackportSdkIndex,
    ): Boolean {
        if (expectedDesc == actualDesc) return true
        // Primitive vs non-primitive or mismatched primitives/array dimensions
        val expectedIsRef = expectedDesc.startsWith("L") && expectedDesc.endsWith(";")
        val actualIsRef = actualDesc.startsWith("L") && actualDesc.endsWith(";")
        if (!expectedIsRef || !actualIsRef) return false

        val expClass = expectedDesc.substring(1, expectedDesc.length - 1).replace('/', '.')
        val actClass = actualDesc.substring(1, actualDesc.length - 1).replace('/', '.')
        if (expClass == actClass) return true

        // Allow Object/type-erasure for Accessor getter/setter or verified subtype relationships
        if (mode == FieldCheckMode.ACCESSOR_GETTER && (expClass == "java.lang.Object" || targetIndex.isSubtype(actClass, expClass))) {
            return true
        }
        if (mode == FieldCheckMode.ACCESSOR_SETTER && (actClass == "java.lang.Object" || targetIndex.isSubtype(expClass, actClass))) {
            return true
        }
        return false
    }

    private fun astTypeToTargetErasedDesc(
        astType: Type,
        simpleToOldFqn: Map<String, String>,
        pkg: String,
        sourceClassFqns: Set<String>,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
    ): String? {
        return when (astType) {
            is PrimitiveType -> when (astType.type) {
                PrimitiveType.Primitive.BOOLEAN -> "Z"
                PrimitiveType.Primitive.BYTE -> "B"
                PrimitiveType.Primitive.CHAR -> "C"
                PrimitiveType.Primitive.SHORT -> "S"
                PrimitiveType.Primitive.INT -> "I"
                PrimitiveType.Primitive.LONG -> "J"
                PrimitiveType.Primitive.FLOAT -> "F"
                PrimitiveType.Primitive.DOUBLE -> "D"
                else -> null
            }
            is ArrayType -> {
                val comp = astTypeToTargetErasedDesc(
                    astType.componentType, simpleToOldFqn, pkg, sourceClassFqns, targetIndex, mappings, resolveTypeFqn
                ) ?: return null
                "[$comp"
            }
            is ClassOrInterfaceType -> {
                val rawFqn = resolveTypeFqn(astType) ?: run {
                    val simple = astType.nameAsString
                    STDLIB_IMPLICIT_TYPES[simple]
                        ?: simpleToOldFqn[simple]
                        ?: if (pkg.isNotEmpty() && "$pkg.$simple" in sourceClassFqns) "$pkg.$simple" else null
                } ?: return null
                val mapped = mappings.mapClassName(rawFqn, targetIndex, dotInner = false) ?: rawFqn
                "L${mapped.replace('.', '/')};"
            }
            else -> null
        }
    }

    private fun astTypeToHint(
        astType: Type,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
    ): String? = when (astType) {
        is PrimitiveType -> astType.asString()
        is ArrayType -> astTypeToHint(astType.componentType, resolveTypeFqn)?.let { "$it[]" }
        is ClassOrInterfaceType -> resolveTypeFqn(astType) ?: astType.nameAsString
        else -> null
    }

    private fun mapJvmMethodDescriptor(
        desc: String,
        mappings: Forge1182ToForge1165Mappings,
        targetIndex: Forge1182BackportSdkIndex,
        rel: Path,
        line: Int,
        label: String,
        errors: MutableList<String>,
    ): String? {
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) {
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] malformed JVM method descriptor '$desc' in $label"
            return null
        }
        val sb = StringBuilder()
        var i = 0
        while (i < desc.length) {
            val ch = desc[i]
            if (ch == 'L') {
                val semi = desc.indexOf(';', i)
                if (semi < 0) return null
                val mappedToken = mapJvmClassToken(desc.substring(i, semi + 1), mappings, targetIndex, rel, line, label, errors)
                    ?: return null
                sb.append(mappedToken)
                i = semi + 1
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun mapJvmTypeDescriptor(
        desc: String,
        mappings: Forge1182ToForge1165Mappings,
        targetIndex: Forge1182BackportSdkIndex,
        rel: Path,
        line: Int,
        label: String,
        errors: MutableList<String>,
    ): String? {
        var dims = 0
        while (dims < desc.length && desc[dims] == '[') dims++
        val base = desc.substring(dims)
        if (!base.startsWith("L") || !base.endsWith(";")) return desc
        val mapped = mapJvmClassToken(base, mappings, targetIndex, rel, line, label, errors) ?: return null
        return "[".repeat(dims) + mapped
    }

    private fun mapJvmClassToken(
        token: String,
        mappings: Forge1182ToForge1165Mappings,
        targetIndex: Forge1182BackportSdkIndex,
        rel: Path,
        line: Int,
        label: String,
        errors: MutableList<String>,
    ): String? {
        val internal = token.substring(1, token.length - 1)
        val fqn1182 = internal.replace('/', '.')
        val unsupported = mappings.unsupportedFeatureReason(fqn1182)
        if (unsupported != null) {
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] $label references 1.17/1.18-only class '$fqn1182': $unsupported"
            return null
        }
        val excl = mappings.classExclusion(fqn1182)
        if (excl != null) {
            errors += "$rel:$line: [AMBIGUOUS_TARGET] $label references ambiguous class '$fqn1182' (${excl.reason})"
            return null
        }
        val mapped = mappings.mapClassName(fqn1182, targetIndex, dotInner = false)
        if (mapped != null) return "L${mapped.replace('.', '/')};"
        if (targetIndex.has(fqn1182) || !isMinecraftOrForgeClass(fqn1182)) return token
        errors += "$rel:$line: [MISSING_TARGET_SDK] $label references class '$fqn1182' missing from 1.16.5 target SDK"
        return null
    }

    private fun parseSelector(raw: String): ParsedSelector {
        var head = raw.trim()
        var desc: String? = null
        var isField = false

        val paren = head.indexOf('(')
        val colon = if (paren >= 0) -1 else head.indexOf(':')
        if (paren >= 0) {
            desc = head.substring(paren).trim()
            head = head.substring(0, paren).trim()
        } else if (colon >= 0) {
            desc = head.substring(colon + 1).trim()
            head = head.substring(0, colon).trim()
            isField = true
        }

        var owner: String? = null
        var ownerUsesDotSep = false
        var name = head
        if (head.startsWith("L") && ';' in head) {
            val semi = head.indexOf(';')
            owner = head.substring(1, semi).trim()
            name = head.substring(semi + 1).trim()
        } else if ('.' in head) {
            val dot = head.lastIndexOf('.')
            val candidateOwner = head.substring(0, dot).trim()
            val candidateName = head.substring(dot + 1).trim()
            if (candidateOwner.isNotEmpty() && candidateName.isNotEmpty()) {
                owner = candidateOwner.replace('.', '/')
                name = candidateName
                ownerUsesDotSep = true
            }
        }
        return ParsedSelector(owner, name, desc, isField, ownerUsesDotSep)
    }

    private fun inferAccessorFieldName(
        methodName: String,
        srcTarget1182: String,
        sourceIndex: Forge1182BackportSdkIndex,
    ): String? {
        val match = Regex("""^(?:get|is|set)([A-Z_].*)$""").matchEntire(methodName) ?: return null
        val rest = match.groupValues[1]
        if (rest.all { it.isUpperCase() || it.isDigit() || it == '_' } && sourceIndex.findField(srcTarget1182, rest) != null) {
            return rest
        }
        return rest.replaceFirstChar { it.lowercaseChar() }
    }

    private fun inferInvokerMethodName(methodName: String): String? {
        val match = Regex("""^(?:call|invoke)([A-Z_].*)$""").matchEntire(methodName) ?: return null
        return match.groupValues[1].replaceFirstChar { it.lowercaseChar() }
    }

    private fun renameShadowFieldUsages(
        mixinType: ClassOrInterfaceDeclaration,
        oldName: String,
        newName: String,
        isLocallyShadowed: (NameExpr, String) -> Boolean,
    ) {
        for (fa in mixinType.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString != oldName) continue
            val scope = fa.scope
            if (scope is ThisExpr && belongsToMixinType(scope, mixinType)) {
                fa.setName(newName)
            }
        }
        for (ne in mixinType.findAll(NameExpr::class.java)) {
            if (ne.nameAsString != oldName) continue
            if (isLocallyShadowed(ne, oldName)) continue
            if (!belongsToMixinType(ne, mixinType)) continue
            ne.setName(newName)
        }
    }

    private fun renameShadowMethodUsages(
        mixinType: ClassOrInterfaceDeclaration,
        oldName: String,
        newName: String,
        arity: Int,
    ) {
        for (mc in mixinType.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString != oldName || mc.arguments.size != arity) continue
            val scope = mc.scope.orElse(null)
            if (scope == null || (scope is ThisExpr && belongsToMixinType(scope, mixinType))) {
                if (belongsToMixinType(mc, mixinType)) {
                    mc.setName(newName)
                }
            }
        }
        for (mr in mixinType.findAll(MethodReferenceExpr::class.java)) {
            if (mr.identifier != oldName) continue
            val scope = mr.scope
            if (scope is ThisExpr && belongsToMixinType(scope, mixinType)) {
                mr.setIdentifier(newName)
            }
        }
    }

    private fun belongsToMixinType(node: Node, mixinType: ClassOrInterfaceDeclaration): Boolean {
        if (node is ThisExpr && node.typeName.isPresent) {
            return node.typeName.get().asString() == mixinType.nameAsString
        }
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur === mixinType) return true
            if (cur is TypeDeclaration<*>) return false
            if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent) return false
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun findAnnotation(annotations: NodeList<AnnotationExpr>, simpleName: String): AnnotationExpr? =
        annotations.firstOrNull { it.nameAsString == simpleName || it.nameAsString.endsWith(".$simpleName") }

    private fun extractAnnotationString(ann: AnnotationExpr, key: String): String? = when (ann) {
        is SingleMemberAnnotationExpr -> if (key == "value") (ann.memberValue as? StringLiteralExpr)?.value else null
        is NormalAnnotationExpr -> (ann.pairs.firstOrNull { it.nameAsString == key }?.value as? StringLiteralExpr)?.value
        else -> null
    }

    private fun extractStringLiterals(expr: Expression): List<StringLiteralExpr> = when (expr) {
        is StringLiteralExpr -> listOf(expr)
        is ArrayInitializerExpr -> expr.values.filterIsInstance<StringLiteralExpr>()
        else -> emptyList()
    }

    private fun setAnnotationValue(ann: AnnotationExpr, newValue: String) {
        when (ann) {
            is MarkerAnnotationExpr -> {
                ann.replace(SingleMemberAnnotationExpr(ann.name.clone(), StringLiteralExpr(newValue)))
            }
            is SingleMemberAnnotationExpr -> {
                ann.setMemberValue(StringLiteralExpr(newValue))
            }
            is NormalAnnotationExpr -> {
                val existing = ann.pairs.firstOrNull { it.nameAsString == "value" }
                if (existing != null) {
                    existing.setValue(StringLiteralExpr(newValue))
                } else {
                    ann.pairs.addFirst(MemberValuePair("value", StringLiteralExpr(newValue)))
                }
            }
        }
    }

    private fun isMinecraftOrForgeClass(fqn: String): Boolean =
        fqn.startsWith("net.minecraft.") || fqn.startsWith("net.minecraftforge.") || fqn.startsWith("com.mojang.")
}
