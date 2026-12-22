package com.modporter.rules.forge1192to1201

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.FileRewriteContext
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_CAPABILITIES
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_CLASS_RENAMES
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_CONTAINER_AND_ITEMS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_ENTITY_1201_APIS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_GUI_GRAPHICS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_MIXIN_DESCRIPTORS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_RENDER_AND_SPRITES
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.isSubtypeOf
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.resolveExprType
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.resolveTypeName
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.typeFqn

internal object Forge1192EntityAndApiRewriters {
    private val MIXIN_ANNOTATION_NAMES = setOf(
        "Inject",
        "Redirect",
        "ModifyArg",
        "ModifyArgs",
        "ModifyVariable",
        "ModifyConstant",
        "ModifyExpressionValue",
        "WrapOperation",
        "Overwrite",
        "Shadow",
        "Accessor",
        "Invoker",
    )

    private val DESCRIPTOR_CLASS_REGEX = Regex("""L[a-zA-Z0-9_$/]+;""")
    private val INVOKE_TARGET_REGEX = Regex("""^L([^;]+);([^(:]+)(\([^)]*\).+)$""")

    private val CAPABILITY_FIELD_MAP = mapOf(
        ("CapabilityItemHandler" to "ITEM_HANDLER_CAPABILITY") to "ITEM_HANDLER",
        ("CapabilityEnergy" to "ENERGY") to "ENERGY",
        ("CapabilityFluidHandler" to "FLUID_HANDLER_CAPABILITY") to "FLUID_HANDLER",
        ("CapabilityFluidHandler" to "FLUID_HANDLER_ITEM_CAPABILITY") to "FLUID_HANDLER_ITEM",
    )

    private val CAPABILITY_IMPORTS = listOf(
        "net.minecraftforge.items.CapabilityItemHandler",
        "net.minecraftforge.energy.CapabilityEnergy",
        "net.minecraftforge.fluids.capability.CapabilityFluidHandler",
    )

    private const val MODEL_EVENT_FQN = "net.minecraftforge.client.event.ModelEvent"
    private const val MODEL_EVENT_BAKING_COMPLETED_FQN = "net.minecraftforge.client.event.ModelEvent.BakingCompleted"
    private const val MODEL_EVENT_MODIFY_BAKING_RESULT_FQN = "net.minecraftforge.client.event.ModelEvent.ModifyBakingResult"
    private val MAP_MUTATING_METHODS = setOf(
        "put",
        "putAll",
        "putIfAbsent",
        "replace",
        "replaceAll",
        "compute",
        "computeIfAbsent",
        "computeIfPresent",
        "merge",
        "remove",
        "clear",
    )

    fun rewriteMixinAnnotationDescriptors(ctx: FileRewriteContext) {
        val mappings = ctx.sdkContext.mappings
        val targetIndex = ctx.sdkContext.targetIndex
        val remapRecipeTooltip = targetIndex != null &&
            targetIndex.findMethodByArity("net.minecraft.client.gui.screens.Screen", "renderComponentTooltip", 5).isEmpty() &&
            targetIndex.findMethod(
                "net.minecraft.client.gui.GuiGraphics",
                "renderComponentTooltip",
                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)",
            ) != null
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isMixinClass = td.annotations.any { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }
            if (!isMixinClass) continue
            for (ann in td.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)) {
                val simple = ann.nameAsString.substringAfterLast('.')
                if (simple !in MIXIN_ANNOTATION_NAMES) continue
                for (strLit in ann.findAll(StringLiteralExpr::class.java)) {
                    val before = strLit.value
                    if (remapRecipeTooltip && before == OLD_SCREEN_RENDER_COMPONENT_TOOLTIP_TARGET) {
                        strLit.setString(NEW_GUI_GRAPHICS_RENDER_COMPONENT_TOOLTIP_TARGET)
                        ctx.record(
                            ctx.lineOf(strLit),
                            "Remap Screen#renderComponentTooltip Mixin target to GuiGraphics#renderComponentTooltip",
                            before,
                            NEW_GUI_GRAPHICS_RENDER_COMPONENT_TOOLTIP_TARGET,
                            RULE_MIXIN_DESCRIPTORS,
                        )
                        continue
                    }
                    if (!DESCRIPTOR_CLASS_REGEX.containsMatchIn(before)) continue
                    var after = Forge1192ToForge1201GradleBuildPass.remapJvmDescriptor(before, mappings, targetIndex)
                    // Universal target-SDK-backed PoseStack -> GuiGraphics Mixin target descriptor remap
                    if (targetIndex != null && "Lcom/mojang/blaze3d/vertex/PoseStack;" in after) {
                        val m = INVOKE_TARGET_REGEX.matchEntire(after)
                        if (m != null) {
                            val (ownerInternal, methodName, methodDesc) = m.destructured
                            val ownerFqn = targetIndex.resolveBinaryName(ownerInternal.replace('/', '.'))
                            val oldParams = methodDesc.substring(0, methodDesc.indexOf(')') + 1)
                            val newParams = oldParams.replace(
                                "Lcom/mojang/blaze3d/vertex/PoseStack;",
                                "Lnet/minecraft/client/gui/GuiGraphics;",
                            )
                            if (ownerFqn != null &&
                                targetIndex.findMethod(ownerFqn, methodName, oldParams) == null &&
                                targetIndex.findMethod(ownerFqn, methodName, newParams) != null
                            ) {
                                after = "L$ownerInternal;$methodName$newParams${methodDesc.substring(oldParams.length)}"
                            }
                        }
                    }
                    if (after != before) {
                        strLit.setString(after)
                        ctx.record(ctx.lineOf(strLit), "Remap JVM descriptor inside @$simple Mixin annotation", before, after, RULE_MIXIN_DESCRIPTORS)
                    }
                }
            }
            remapModifyVariableInvokeAssignSlots(td, ctx, targetIndex)
            remapMixinForwardingOverloads(td, ctx, targetIndex)
            alignMixinInjectDroppedParams(td, ctx, targetIndex)
            rewritePulledUpMixinHeadInjects(td, ctx, targetIndex)
        }
    }

    /**
     * Converts a `@Inject(at = @At("HEAD"), method = "<name>", cancellable = true)` on a Mixin class into an
     * `@Override` method calling `super.<name>(...)` when paired SDK bytecode proves `<name>` was declared on the
     * target class in 1.19.2 but pulled up to a superclass (no longer declared on the target class) in 1.20.1.
     */
    private fun rewritePulledUpMixinHeadInjects(
        td: ClassOrInterfaceDeclaration,
        ctx: FileRewriteContext,
        targetIndex: Forge1192SdkIndex?,
    ) {
        val sourceIndex = ctx.sdkContext.sourceIndex ?: return
        if (targetIndex == null) return
        if (td.extendedTypes.isEmpty()) return
        val mixinAnn = td.annotations.firstOrNull {
            val s = it.nameAsString.substringAfterLast('.')
            s == "Mixin"
        } ?: return
        val classExprs = when (mixinAnn) {
            is SingleMemberAnnotationExpr -> listOf(mixinAnn.memberValue)
            is NormalAnnotationExpr -> mixinAnn.pairs.firstOrNull { it.nameAsString == "value" }?.let { listOf(it.value) }.orEmpty()
            else -> emptyList()
        }.flatMap { expr ->
            when (expr) {
                is ClassExpr -> listOf(expr)
                is ArrayInitializerExpr -> expr.values.filterIsInstance<ClassExpr>()
                else -> emptyList()
            }
        }
        val targetClassExpr = classExprs.singleOrNull() ?: return
        val rawTarget = resolveTypeName(targetClassExpr.type.asString(), ctx) ?: return
        val srcTargetFqn = sourceIndex.resolveBinaryName(rawTarget) ?: return
        val dstTargetFqn = targetIndex.resolveBinaryName(rawTarget) ?: return

        var changedAny = false
        for (md in td.methods.toList()) {
            if (!md.type.isVoidType) continue
            val injectAnn = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr ?: continue
            val methodExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
            val targetName = methodExpr.value.trim()
            if (targetName.isEmpty() || '(' in targetName || ';' in targetName || '*' in targetName) continue
            val atExpr = injectAnn.pairs.firstOrNull { it.nameAsString == "at" }?.value ?: continue
            val isPlainHead = when (atExpr) {
                is SingleMemberAnnotationExpr -> atExpr.nameAsString.substringAfterLast('.') == "At" &&
                    (atExpr.memberValue as? StringLiteralExpr)?.value == "HEAD"
                is NormalAnnotationExpr -> atExpr.nameAsString.substringAfterLast('.') == "At" &&
                    atExpr.pairs.size == 1 &&
                    atExpr.pairs[0].nameAsString == "value" &&
                    (atExpr.pairs[0].value as? StringLiteralExpr)?.value == "HEAD"
                else -> false
            }
            if (!isPlainHead) continue
            val params = md.parameters
            if (params.isEmpty()) continue
            val ciParam = params.last()
            if (ciParam.type.asString().substringAfterLast('.') != "CallbackInfo") continue
            val body = md.body.orElse(null) ?: continue
            val ciName = ciParam.nameAsString

            // Ensure CallbackInfo is used exclusively as standalone `<ci>.cancel();` statements
            val ciRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == ciName }
            val cancelStmts = mutableListOf<ExpressionStmt>()
            var invalidCiUse = false
            for (ref in ciRefs) {
                val parent = ref.parentNode.orElse(null) as? MethodCallExpr
                val grand = parent?.parentNode?.orElse(null) as? ExpressionStmt
                if (parent != null && grand != null &&
                    parent.scope.orElse(null) === ref &&
                    parent.nameAsString == "cancel" &&
                    parent.arguments.isEmpty()
                ) {
                    cancelStmts += grand
                } else {
                    invalidCiUse = true
                    break
                }
            }
            if (invalidCiUse) continue

            val arity = params.size - 1
            val srcDeclared = sourceIndex.declaredMethods(srcTargetFqn).filter { it.name == targetName && it.arity == arity }
            if (srcDeclared.isEmpty()) continue
            val dstDeclared = targetIndex.declaredMethods(dstTargetFqn).filter { it.name == targetName && it.arity == arity }
            if (dstDeclared.isNotEmpty()) continue
            val inherited = targetIndex.findMethodByArity(dstTargetFqn, targetName, arity).singleOrNull() ?: continue
            if (inherited.returnType != "V" || inherited.isFinal || inherited.isStatic || !inherited.isVisible) continue

            val beforeSig = md.declarationAsString
            injectAnn.remove()
            if (md.annotations.none { it.nameAsString == "Override" }) {
                md.addAnnotation("Override")
            }
            md.setName(targetName)
            md.removeModifier(Modifier.Keyword.PRIVATE, Modifier.Keyword.PROTECTED, Modifier.Keyword.PUBLIC)
            md.addModifier(if (inherited.isPublic) Modifier.Keyword.PUBLIC else Modifier.Keyword.PROTECTED)
            val keptParamNames = params.dropLast(1).map { it.nameAsString }
            md.parameters.removeAt(params.lastIndex)
            for (st in cancelStmts) {
                st.replace(StaticJavaParser.parseStatement("return;"))
            }
            val superArgs = keptParamNames.joinToString(", ")
            body.addStatement(StaticJavaParser.parseStatement("super.$targetName($superArgs);"))
            changedAny = true
            ctx.record(
                ctx.lineOf(md),
                "Convert pulled-up Mixin @Inject(HEAD) on $rawTarget#$targetName to @Override calling super.$targetName",
                beforeSig,
                md.declarationAsString,
                RULE_MIXIN_DESCRIPTORS,
            )
        }
        if (changedAny) {
            if (ctx.cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).none { it.nameAsString.substringAfterLast('.') == "Inject" }) {
                ctx.removeImport("org.spongepowered.asm.mixin.injection.Inject")
            }
            if (ctx.cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).none { it.nameAsString.substringAfterLast('.') == "At" }) {
                ctx.removeImport("org.spongepowered.asm.mixin.injection.At")
            }
            if (ctx.cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString.substringAfterLast('.') == "CallbackInfo" }) {
                ctx.removeImport("org.spongepowered.asm.mixin.injection.callback.CallbackInfo")
            }
        }
    }

    private val JAVA_LANG_SIMPLE_TYPES = setOf(
        "Object", "String", "Boolean", "Byte", "Character", "Short", "Integer",
        "Long", "Float", "Double", "Number", "CharSequence", "Class", "Throwable",
        "Exception", "RuntimeException", "Enum", "Comparable", "Iterable", "Void", "StringBuilder",
    )

    private fun typeToJvmDescriptor(
        type: com.github.javaparser.ast.type.Type,
        ctx: FileRewriteContext,
        primaryIdx: Forge1192SdkIndex,
        fallbackIdx: Forge1192SdkIndex? = null,
    ): String? {
        if (type.isPrimitiveType) {
            return when (type.asPrimitiveType().type.name) {
                "BOOLEAN" -> "Z"
                "BYTE" -> "B"
                "CHAR" -> "C"
                "SHORT" -> "S"
                "INT" -> "I"
                "LONG" -> "J"
                "FLOAT" -> "F"
                "DOUBLE" -> "D"
                else -> null
            }
        }
        if (type.isArrayType) {
            val comp = typeToJvmDescriptor(type.asArrayType().componentType, ctx, primaryIdx, fallbackIdx) ?: return null
            return "[$comp"
        }
        if (!type.isClassOrInterfaceType) return null
        val raw = type.asClassOrInterfaceType().nameWithScope.substringBefore('<')
        val fqn = if ('.' !in raw && raw !in ctx.impMap && raw in JAVA_LANG_SIMPLE_TYPES) {
            "java.lang.$raw"
        } else {
            resolveTypeName(raw, ctx)
                ?: runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: return null
        }
        val bin = primaryIdx.resolveBinaryName(fqn) ?: fallbackIdx?.resolveBinaryName(fqn) ?: fqn
        return "L${bin.replace('.', '/')};"
    }

    private fun findUniqueDroppedIndices(
        handlerDescs: List<String>,
        targetDescs: List<String>,
    ): List<Int>? {
        if (handlerDescs.size <= targetDescs.size || handlerDescs.size > 16) return null
        val keptMatches = mutableListOf<List<Int>>()
        val current = mutableListOf<Int>()
        fun search(hIdx: Int, tIdx: Int) {
            if (keptMatches.size > 1) return
            if (tIdx == targetDescs.size) {
                keptMatches += current.toList()
                return
            }
            if (handlerDescs.size - hIdx < targetDescs.size - tIdx) return
            if (handlerDescs[hIdx] == targetDescs[tIdx]) {
                current += hIdx
                search(hIdx + 1, tIdx + 1)
                current.removeAt(current.size - 1)
            }
            search(hIdx + 1, tIdx)
        }
        search(0, 0)
        val kept = keptMatches.singleOrNull()?.toSet() ?: return null
        return handlerDescs.indices.filter { it !in kept }
    }

    private fun alignMixinInjectDroppedParams(
        td: ClassOrInterfaceDeclaration,
        ctx: FileRewriteContext,
        targetIndex: Forge1192SdkIndex?,
    ) {
        if (targetIndex == null) return
        val sourceIndex = ctx.sdkContext.sourceIndex ?: return
        val targetFqn = extractSingleMixinTarget(td, ctx) ?: return
        val targetBinary = targetIndex.resolveBinaryName(targetFqn) ?: return
        val sourceBinary = sourceIndex.resolveBinaryName(targetFqn) ?: targetBinary

        for (md in td.methods) {
            val ann = md.annotations.firstOrNull {
                it is NormalAnnotationExpr && it.nameAsString.substringAfterLast('.') == "Inject"
            } as? NormalAnnotationExpr ?: continue
            if (ann.pairs.any { it.nameAsString == "locals" }) continue

            val methodExpr = ann.pairs.firstOrNull { it.nameAsString == "method" }?.value ?: continue
            val methodSpec = when (methodExpr) {
                is StringLiteralExpr -> methodExpr.value
                is ArrayInitializerExpr -> (methodExpr.values.singleOrNull() as? StringLiteralExpr)?.value
                else -> null
            } ?: continue
            if ('(' in methodSpec || '*' in methodSpec) continue

            val targetMatches = targetIndex.declaredMethods(targetBinary).filter { it.name == methodSpec }
            if (targetMatches.size != 1) continue
            val targetParams = Forge1192SdkIndex.parseParamDescriptors(targetMatches.single().desc) ?: continue

            val cbIdx = md.parameters.indexOfFirst { p ->
                val ts = p.type.asString().substringBefore('<').substringAfterLast('.')
                ts == "CallbackInfo" || ts == "CallbackInfoReturnable"
            }
            if (cbIdx <= targetParams.size) continue

            val handlerParams = md.parameters.subList(0, cbIdx)
            val handlerDescs = handlerParams.mapNotNull { p ->
                typeToJvmDescriptor(p.type, ctx, targetIndex, sourceIndex)
            }
            if (handlerDescs.size != handlerParams.size) continue

            val sourceMatches = sourceIndex.declaredMethods(sourceBinary).filter { it.name == methodSpec }
            val hasPairedSourceMatch = sourceMatches.any { sm ->
                Forge1192SdkIndex.parseParamDescriptors(sm.desc) == handlerDescs
            }
            if (!hasPairedSourceMatch) continue

            val droppedIndices = findUniqueDroppedIndices(handlerDescs, targetParams) ?: continue
            val body = md.body.orElse(null) ?: continue
            val anyDroppedUsed = droppedIndices.any { dIdx ->
                val pName = md.parameters[dIdx].nameAsString
                body.findAll(NameExpr::class.java).any inner@{ ne ->
                    if (ne.nameAsString != pName) return@inner false
                    val parent = ne.parentNode.orElse(null)
                    if (parent is FieldAccessExpr && parent.nameAsString == pName) return@inner false
                    if (parent is MethodCallExpr && parent.nameAsString == pName && parent.scope.isEmpty) return@inner false
                    true
                }
            }
            if (anyDroppedUsed) continue

            val beforeSig = md.declarationAsString
            for (dIdx in droppedIndices.sortedDescending()) {
                md.parameters.removeAt(dIdx)
            }
            ctx.record(
                ctx.lineOf(md),
                "Remove unused Mixin @Inject parameter(s) dropped from $targetFqn#$methodSpec in target SDK",
                beforeSig,
                md.declarationAsString,
                RULE_MIXIN_DESCRIPTORS,
            )
        }
    }

    private fun descriptorToJavaType(desc: String, ctx: FileRewriteContext): String? {
        if (desc.startsWith('[')) return null
        return when (desc) {
            "Z" -> "boolean"
            "B" -> "byte"
            "C" -> "char"
            "S" -> "short"
            "I" -> "int"
            "J" -> "long"
            "F" -> "float"
            "D" -> "double"
            else -> {
                if (!desc.startsWith('L') || !desc.endsWith(';') || '$' in desc) return null
                val fqn = desc.substring(1, desc.length - 1).replace('/', '.')
                ctx.addImport(fqn)
                fqn.substringAfterLast('.')
            }
        }
    }

    private fun remapMixinForwardingOverloads(
        td: ClassOrInterfaceDeclaration,
        ctx: FileRewriteContext,
        targetIndex: Forge1192SdkIndex?,
    ) {
        val targetJars = ctx.sdkContext.targetJars()
        if (targetJars.isEmpty()) return
        val targetFqn = extractSingleMixinTarget(td, ctx) ?: return
        val targetBinary = targetIndex?.resolveBinaryName(targetFqn) ?: targetFqn

        for (md in td.methods) {
            val ann = md.annotations.firstOrNull {
                it is NormalAnnotationExpr && it.nameAsString.substringAfterLast('.') == "Inject"
            } as? NormalAnnotationExpr ?: continue
            if (ann.pairs.any { it.nameAsString == "locals" }) continue

            val methodExpr = ann.pairs.firstOrNull { it.nameAsString == "method" }?.value ?: continue
            val methodLit = when (methodExpr) {
                is StringLiteralExpr -> methodExpr
                is ArrayInitializerExpr -> methodExpr.values.singleOrNull() as? StringLiteralExpr
                else -> null
            } ?: continue
            val methodSpec = methodLit.value
            if ('(' !in methodSpec || ')' !in methodSpec) continue

            val atAnn = ann.pairs.firstOrNull { it.nameAsString == "at" }?.value as? NormalAnnotationExpr ?: continue
            val atVal = (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value ?: continue
            if (atVal != "INVOKE" && atVal != "INVOKE_ASSIGN") continue
            val targetStr = (atAnn.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.value ?: continue
            val match = INVOKE_TARGET_REGEX.matchEntire(targetStr) ?: continue
            val (invOwner, invName, invDesc) = match.destructured

            val fwd = Forge1192SdkIndex.resolveForwardingInvokeOverload(
                targetJars,
                targetBinary,
                methodSpec,
                invOwner,
                invName,
                invDesc,
            ) ?: continue

            val cbIdx = md.parameters.indexOfFirst { p ->
                val ts = p.type.asString().substringBefore('<').substringAfterLast('.')
                ts == "CallbackInfo" || ts == "CallbackInfoReturnable"
            }
            if (cbIdx < 0) continue

            val origParams = Forge1192SdkIndex.parseParamDescriptors(methodSpec.substring(methodSpec.indexOf('(')))
                ?: continue
            val newMethodSpec = "${methodSpec.substringBefore('(')}${fwd.newDescriptor}"
            if (cbIdx == origParams.size) {
                val addedJavaTypes = fwd.addedParamDescriptors.mapNotNull { descriptorToJavaType(it, ctx) }
                    .takeIf { it.size == fwd.addedParamDescriptors.size } ?: continue
                for ((idx, jType) in addedJavaTypes.withIndex()) {
                    md.parameters.add(cbIdx + idx, Parameter(StaticJavaParser.parseType(jType), "_mpExtra$idx"))
                }
            } else if (!(cbIdx == 0 && origParams.isNotEmpty())) {
                continue
            }

            methodLit.setString(newMethodSpec)
            ctx.record(
                ctx.lineOf(methodLit),
                "Remap @Inject target across pure forwarding overload $methodSpec -> $newMethodSpec",
                methodSpec,
                newMethodSpec,
                RULE_MIXIN_DESCRIPTORS,
            )
        }
    }

    private fun extractSingleMixinTarget(td: ClassOrInterfaceDeclaration, ctx: FileRewriteContext): String? {
        val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }
            ?: return null
        val expr = when (mixinAnn) {
            is SingleMemberAnnotationExpr -> mixinAnn.memberValue
            is NormalAnnotationExpr -> mixinAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return null
        val classExpr = when (expr) {
            is ClassExpr -> expr
            is ArrayInitializerExpr -> expr.values.singleOrNull() as? ClassExpr
            else -> null
        } ?: return null
        return resolveTypeName(classExpr.type.asString(), ctx)
    }

    private fun remapModifyVariableInvokeAssignSlots(
        td: ClassOrInterfaceDeclaration,
        ctx: FileRewriteContext,
        targetIndex: Forge1192SdkIndex?,
    ) {
        val targetJars = ctx.sdkContext.targetJars()
        if (targetJars.isEmpty()) return
        val targetFqn = extractSingleMixinTarget(td, ctx) ?: return
        val targetBinary = targetIndex?.resolveBinaryName(targetFqn) ?: targetFqn
        for (ann in td.findAll(NormalAnnotationExpr::class.java)) {
            if (ann.nameAsString.substringAfterLast('.') != "ModifyVariable") continue
            val argsOnly = ann.pairs.firstOrNull { it.nameAsString == "argsOnly" }?.value as? BooleanLiteralExpr
            if (argsOnly?.value == true) continue
            val methodExpr = ann.pairs.firstOrNull { it.nameAsString == "method" }?.value ?: continue
            val methodSpec = when (methodExpr) {
                is StringLiteralExpr -> methodExpr.value
                is ArrayInitializerExpr -> (methodExpr.values.singleOrNull() as? StringLiteralExpr)?.value
                else -> null
            } ?: continue
            val indexPair = ann.pairs.firstOrNull { it.nameAsString == "index" } ?: continue
            val indexLit = indexPair.value as? IntegerLiteralExpr ?: continue
            val currentIndex = indexLit.value.toIntOrNull() ?: continue
            val atAnn = ann.pairs.firstOrNull { it.nameAsString == "at" }?.value as? NormalAnnotationExpr ?: continue
            if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
            val atValue = (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.value
                ?: continue
            if (atValue != "INVOKE_ASSIGN") continue
            if (atAnn.pairs.any { it.nameAsString == "ordinal" || it.nameAsString == "shift" }) continue
            val targetStr = (atAnn.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.value
                ?: continue
            val m = INVOKE_TARGET_REGEX.matchEntire(targetStr) ?: continue
            val (invokeOwner, invokeName, invokeDesc) = m.destructured
            val resolvedSlot = Forge1192SdkIndex.resolveInvokeAssignSlot(
                jars = targetJars,
                targetClassBinaryName = targetBinary,
                methodSpec = methodSpec,
                invokeOwnerInternal = invokeOwner,
                invokeName = invokeName,
                invokeDesc = invokeDesc,
            ) ?: continue
            if (resolvedSlot != currentIndex) {
                val before = "index = $currentIndex"
                val after = "index = $resolvedSlot"
                indexPair.setValue(IntegerLiteralExpr(resolvedSlot.toString()))
                ctx.record(
                    ctx.lineOf(indexPair),
                    "Remap @ModifyVariable INVOKE_ASSIGN local slot for $targetBinary#$methodSpec",
                    before,
                    after,
                    RULE_MIXIN_DESCRIPTORS,
                )
            }
        }
    }

    fun rewriteRemovedRenderSystemCalls(ctx: FileRewriteContext) {
        for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
            val mc = stmt.expression as? MethodCallExpr ?: continue
            if (mc.arguments.isNotEmpty()) continue
            if (mc.nameAsString != "disableTexture" && mc.nameAsString != "enableTexture") continue
            val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
            if (scopeStr != "RenderSystem" && scopeStr != "com.mojang.blaze3d.systems.RenderSystem") continue
            val before = stmt.toString().trim()
            stmt.remove()
            ctx.record(ctx.lineOf(stmt), "Remove deleted 1.20.1 RenderSystem.${mc.nameAsString}() call", before, "", RULE_GUI_GRAPHICS)
        }
    }

    fun rewriteEntity1201Apis(ctx: FileRewriteContext) {
        // 1. Entity#maxUpStep and Entity#onGround field assignments -> setMaxUpStep(...) / setOnGround(...)
        for (assign in ctx.cu.findAll(AssignExpr::class.java).toList()) {
            if (assign.operator != AssignExpr.Operator.ASSIGN) continue
            val setter = when (val target = assign.target) {
                is FieldAccessExpr -> {
                    val prop = target.nameAsString
                    if (prop != "maxUpStep" && prop != "onGround") continue
                    val scopeType = resolveExprType(target.scope, ctx) ?: continue
                    if (!isSubtypeOf(scopeType, "net.minecraft.world.entity.Entity", ctx)) continue
                    val mName = if (prop == "maxUpStep") "setMaxUpStep" else "setOnGround"
                    MethodCallExpr(target.scope.clone(), mName, NodeList.nodeList(assign.value.clone()))
                }
                is NameExpr -> {
                    val prop = target.nameAsString
                    if (prop != "maxUpStep" && prop != "onGround") continue
                    val td = target.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    if (!isSubtypeOf(typeFqn(ctx.cu, td), "net.minecraft.world.entity.Entity", ctx)) continue
                    if (td.fields.any { f -> f.variables.any { it.nameAsString == prop } }) continue
                    val mName = if (prop == "maxUpStep") "setMaxUpStep" else "setOnGround"
                    MethodCallExpr(null, mName, NodeList.nodeList(assign.value.clone()))
                }
                else -> null
            } ?: continue
            val before = assign.toString()
            assign.replace(setter)
            ctx.record(ctx.lineOf(setter), "Migrate private 1.20.1 Entity field assignment to ${setter.nameAsString}(...)", before, setter.toString(), RULE_ENTITY_1201_APIS)
        }

        // Remaining reads of Entity#maxUpStep or Entity#onGround -> maxUpStep() / onGround()
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val prop = fa.nameAsString
            if (prop != "maxUpStep" && prop != "onGround") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) continue
            if (parent is MethodCallExpr && parent.nameAsString == prop && parent.arguments.isEmpty()) continue
            val scopeType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(scopeType, "net.minecraft.world.entity.Entity", ctx)) continue
            val before = fa.toString()
            val call = MethodCallExpr(fa.scope.clone(), prop)
            fa.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate private 1.20.1 Entity#$prop read to $prop()", before, call.toString(), RULE_ENTITY_1201_APIS)
        }

        // 2. Entity#getAddEntityPacket() returning Packet<?> -> Packet<ClientGamePacketListener>
        //    and Entity#positionRider(Entity) -> protected void positionRider(Entity, Entity.MoveFunction)
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(ctx.cu, td)
            if (!isSubtypeOf(fqn, "net.minecraft.world.entity.Entity", ctx)) continue
            for (md in td.methods) {
                if (md.nameAsString == "getAddEntityPacket" && md.parameters.isEmpty()) {
                    val retType = md.type.asString().replace(" ", "")
                    if (retType == "Packet<?>" || retType == "net.minecraft.network.protocol.Packet<?>") {
                        val before = md.type.toString()
                        ctx.addImport("net.minecraft.network.protocol.game.ClientGamePacketListener")
                        md.setType(StaticJavaParser.parseType("Packet<ClientGamePacketListener>"))
                        ctx.record(ctx.lineOf(md), "Update Entity#getAddEntityPacket() return type to Packet<ClientGamePacketListener>", before, "Packet<ClientGamePacketListener>", RULE_ENTITY_1201_APIS)
                    }
                } else if (md.nameAsString == "positionRider" && md.parameters.size == 1) {
                    val p0Type = resolveTypeName(md.parameters[0].type.asString(), ctx) ?: md.parameters[0].type.asString()
                    if (p0Type == "net.minecraft.world.entity.Entity" || p0Type.substringAfterLast('.') == "Entity") {
                        val beforeSig = md.declarationAsString
                        val pName = md.parameters[0].nameAsString
                        if (md.modifiers.any { it.keyword == Modifier.Keyword.PUBLIC }) {
                            md.removeModifier(Modifier.Keyword.PUBLIC)
                            md.addModifier(Modifier.Keyword.PROTECTED)
                        }
                        md.addParameter(Parameter(StaticJavaParser.parseType("Entity.MoveFunction"), "moveFunction"))
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java)) {
                                if (sc.nameAsString == "positionRider" && sc.arguments.size == 1 && sc.scope.orElse(null)?.toString() == "super") {
                                    sc.addArgument(NameExpr("moveFunction"))
                                }
                            }
                        }
                        ctx.record(ctx.lineOf(md), "Migrate final 1.20.1 Entity#positionRider($pName) override to positionRider(Entity, Entity.MoveFunction)", beforeSig, md.declarationAsString, RULE_ENTITY_1201_APIS)
                    }
                }
            }
        }

        // 3. new ClientboundSetEntityDataPacket(id, entityData, sendAll) -> new ClientboundSetEntityDataPacket(id, Objects.requireNonNullElse(..., List.of()))
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "ClientboundSetEntityDataPacket" || oce.arguments.size != 3 || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket") continue
            val idExpr = oce.arguments[0]
            val dataExpr = oce.arguments[1]
            val sendAllExpr = oce.arguments[2]
            val listExpr = when (sendAllExpr) {
                is BooleanLiteralExpr -> if (sendAllExpr.value) "$dataExpr.getNonDefaultValues()" else "$dataExpr.packDirty()"
                else -> "($sendAllExpr ? $dataExpr.getNonDefaultValues() : $dataExpr.packDirty())"
            }
            val before = oce.toString()
            ctx.addImport("java.util.Objects")
            ctx.addImport("java.util.List")
            val repl = StaticJavaParser.parseExpression<Expression>(
                "new ClientboundSetEntityDataPacket($idExpr, Objects.requireNonNullElse($listExpr, List.of()))"
            )
            oce.replace(repl)
            ctx.record(ctx.lineOf(repl), "Migrate 1.19.2 ClientboundSetEntityDataPacket 3-arg constructor for 1.20.1", before, repl.toString(), RULE_ENTITY_1201_APIS)
        }
        // 4. Cat#getCatVariant() -> Cat#getVariant()
        //    Rabbit#getRabbitType() -> getVariant().id()
        //    MushroomCow#getMushroomType() -> getVariant()
        //    Llama/Parrot#getVariant() used as int -> getVariant().getId()
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val recv = mc.scope.orElse(null) ?: continue
            val recvType = resolveExprType(recv, ctx) ?: continue
            when {
                mc.nameAsString == "getCatVariant" && isSubtypeOf(recvType, "net.minecraft.world.entity.animal.Cat", ctx) -> {
                    val before = mc.toString()
                    mc.setName("getVariant")
                    ctx.record(ctx.lineOf(mc), "Migrate Cat#getCatVariant() to 1.20.1 Cat#getVariant()", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
                mc.nameAsString == "getRabbitType" && isSubtypeOf(recvType, "net.minecraft.world.entity.animal.Rabbit", ctx) -> {
                    val before = mc.toString()
                    val repl = MethodCallExpr(MethodCallExpr(recv.clone(), "getVariant"), "id")
                    mc.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Rabbit#getRabbitType() to getVariant().id()", before, repl.toString(), RULE_ENTITY_1201_APIS)
                }
                mc.nameAsString == "getMushroomType" && isSubtypeOf(recvType, "net.minecraft.world.entity.animal.MushroomCow", ctx) -> {
                    val before = mc.toString()
                    mc.setName("getVariant")
                    ctx.record(ctx.lineOf(mc), "Migrate MushroomCow#getMushroomType() to getVariant()", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
                mc.nameAsString == "getVariant" && (
                    isSubtypeOf(recvType, "net.minecraft.world.entity.animal.horse.Llama", ctx) ||
                        isSubtypeOf(recvType, "net.minecraft.world.entity.animal.Parrot", ctx)
                    ) -> {
                    val p = mc.parentNode.orElse(null)
                    val expectsInt = (p is VariableDeclarator && p.type.asString() == "int") ||
                        (p is AssignExpr && resolveExprType(p.target, ctx) == "int") ||
                        (p is com.github.javaparser.ast.expr.BinaryExpr &&
                            (resolveExprType(if (p.left === mc) p.right else p.left, ctx) == "int" ||
                                (if (p.left === mc) p.right else p.left) is com.github.javaparser.ast.expr.IntegerLiteralExpr))
                    if (expectsInt) {
                        val before = mc.toString()
                        val repl = MethodCallExpr(MethodCallExpr(recv.clone(), "getVariant"), "getId")
                        mc.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate VariantHolder#getVariant() int usage to getVariant().getId()", before, repl.toString(), RULE_ENTITY_1201_APIS)
                    }
                }
            }
        }

        // 5. Player#flyingSpeed field access -> getAbilities().getFlyingSpeed() / setFlyingSpeed(...)
        for (assign in ctx.cu.findAll(AssignExpr::class.java).toList()) {
            if (assign.operator != AssignExpr.Operator.ASSIGN) continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString != "flyingSpeed") continue
            val recvType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.world.entity.player.Player", ctx)) continue
            val before = assign.toString()
            val call = MethodCallExpr(MethodCallExpr(fa.scope.clone(), "getAbilities"), "setFlyingSpeed", NodeList.nodeList(assign.value.clone()))
            assign.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate Player#flyingSpeed write to getAbilities().setFlyingSpeed(...)", before, call.toString(), RULE_ENTITY_1201_APIS)
        }
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "flyingSpeed") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) continue
            val recvType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.world.entity.player.Player", ctx)) continue
            val before = fa.toString()
            val call = MethodCallExpr(MethodCallExpr(fa.scope.clone(), "getAbilities"), "getFlyingSpeed")
            fa.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate Player#flyingSpeed read to getAbilities().getFlyingSpeed()", before, call.toString(), RULE_ENTITY_1201_APIS)
        }
    }

    fun rewriteContainerRecipeCapabilitiesAndBlockPos(ctx: FileRewriteContext) {
        // 1. class Foo extends CraftingContainer -> extends TransientCraftingContainer (CraftingContainer is an interface in 1.20.1)
        val hasCraftingImport = ctx.impMap["CraftingContainer"] == "net.minecraft.world.inventory.CraftingContainer"
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            for (ext in td.extendedTypes.toList()) {
                val resolved = resolveTypeName(ext.nameWithScope, ctx)
                if (ext.nameAsString == "CraftingContainer" && (resolved == null || resolved == "net.minecraft.world.inventory.CraftingContainer")) {
                    val before = ext.toString()
                    ext.setName("TransientCraftingContainer")
                    ctx.addImport("net.minecraft.world.inventory.TransientCraftingContainer")
                    ctx.record(ctx.lineOf(ext), "Migrate extends CraftingContainer to TransientCraftingContainer", before, ext.toString(), RULE_CONTAINER_AND_ITEMS)
                }
            }
        }
        // 1b. new CraftingContainer(...) -> new TransientCraftingContainer(...)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "CraftingContainer" || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.world.inventory.CraftingContainer") continue
            val before = oce.toString()
            oce.setType("TransientCraftingContainer")
            ctx.addImport("net.minecraft.world.inventory.TransientCraftingContainer")
            ctx.record(ctx.lineOf(oce), "Migrate new CraftingContainer(...) to TransientCraftingContainer", before, oce.toString(), RULE_CONTAINER_AND_ITEMS)
        }
        if (hasCraftingImport) {
            val remainingRefs = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CraftingContainer" } ||
                ctx.cu.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == "CraftingContainer" }
            if (!remainingRefs) {
                ctx.removeImport("net.minecraft.world.inventory.CraftingContainer")
            }
        }

        // 2. new MenuType<>(factory) -> IForgeMenuType.create(factory) if IContainerFactory, else new MenuType<>(factory, FeatureFlags.DEFAULT_FLAGS)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "MenuType" || oce.arguments.size != 1 || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.world.inventory.MenuType") continue
            val arg = oce.arguments[0]
            val argType = resolveExprType(arg, ctx)
            val isForgeFactory = argType != null && ("IContainerFactory" in argType)
            val before = oce.toString()
            if (isForgeFactory) {
                ctx.addImport("net.minecraftforge.common.extensions.IForgeMenuType")
                val repl = MethodCallExpr(NameExpr("IForgeMenuType"), "create", NodeList.nodeList(arg.clone()))
                oce.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate new MenuType<>(IContainerFactory) to IForgeMenuType.create(...)", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            } else {
                ctx.addImport("net.minecraft.world.flag.FeatureFlags")
                oce.addArgument(StaticJavaParser.parseExpression("FeatureFlags.DEFAULT_FLAGS"))
                ctx.record(ctx.lineOf(oce), "Add FeatureFlags.DEFAULT_FLAGS to 1-arg MenuType constructor", before, oce.toString(), RULE_CONTAINER_AND_ITEMS)
            }
        }

        // 3. ItemStack#sameItem(other) / sameItemStackIgnoreDurability(other) -> ItemStack.isSameItem(a, b) & ItemStack.tagMatches(a, b) -> null-safe tag+caps check
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if ((mc.nameAsString == "sameItem" || mc.nameAsString == "sameItemStackIgnoreDurability") && mc.arguments.size == 1) {
                val recv = mc.scope.orElse(null) ?: continue
                val recvType = resolveExprType(recv, ctx)
                if (recvType != null && !isSubtypeOf(recvType, "net.minecraft.world.item.ItemStack", ctx)) continue
                if (recvType == null && ctx.impMap["ItemStack"] == null) continue
                val before = mc.toString()
                val repl = MethodCallExpr(NameExpr("ItemStack"), "isSameItem", NodeList.nodeList(recv.clone(), mc.arguments[0].clone()))
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate ItemStack#${mc.nameAsString}(other) to ItemStack.isSameItem(a, b)", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            } else if (mc.nameAsString == "clamp" && mc.arguments.size == 3) {
                val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
                if (scopeStr != "Mth" && scopeStr != "net.minecraft.util.Mth") continue
                val v = mc.arguments[0]
                if (resolveExprType(v, ctx) !in setOf("long", "java.lang.Long")) continue
                val lo = mc.arguments[1]
                val hi = mc.arguments[2]
                val before = mc.toString()
                val repl = StaticJavaParser.parseExpression<Expression>("Math.max((long) ($lo), Math.min((long) ($hi), $v))")
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate removed 1.20.1 Mth.clamp(long, ...) to Math.max/min", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            } else if (mc.nameAsString == "tagMatches" && mc.arguments.size == 2) {
                val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
                if (scopeStr != "ItemStack" && scopeStr != "net.minecraft.world.item.ItemStack") continue
                val a = mc.arguments[0]
                val b = mc.arguments[1]
                val before = mc.toString()
                ctx.addImport("java.util.Objects")
                val repl = StaticJavaParser.parseExpression<Expression>(
                    "((($a).isEmpty() && ($b).isEmpty()) || (!($a).isEmpty() && !($b).isEmpty() && Objects.equals(($a).getTag(), ($b).getTag()) && ($a).areCapsCompatible($b)))"
                )
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate ItemStack.tagMatches(a, b) to 1.20.1 tag and capability check", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            }
        }

        // 4. Recipe#assemble(container) -> Recipe#assemble(container, level.registryAccess())
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "assemble" || mc.arguments.size != 1) continue
            val recv = mc.scope.orElse(null) ?: continue
            val recvType = resolveExprType(recv, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.world.item.crafting.Recipe", ctx)) continue
            val accessExpr = inferRegistryAccessExpr(mc, ctx) ?: continue
            val before = mc.toString()
            mc.addArgument(accessExpr)
            ctx.record(ctx.lineOf(mc), "Add RegistryAccess argument to 1.20.1 Recipe#assemble(...)", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // 5. CapabilityItemHandler / CapabilityEnergy / CapabilityFluidHandler -> ForgeCapabilities.*
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val mapped = CAPABILITY_FIELD_MAP[fa.scope.toString().substringAfterLast('.') to fa.nameAsString] ?: continue
            val before = fa.toString()
            val repl = FieldAccessExpr(NameExpr("ForgeCapabilities"), mapped)
            fa.replace(repl)
            ctx.addImport("net.minecraftforge.common.capabilities.ForgeCapabilities")
            ctx.record(ctx.lineOf(repl), "Migrate deleted Capability* field to ForgeCapabilities.$mapped", before, repl.toString(), RULE_CAPABILITIES)
        }
        for (capImp in CAPABILITY_IMPORTS) {
            val simple = capImp.substringAfterLast('.')
            if (ctx.impMap[simple] == capImp) {
                val stillUsed = ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().substringAfterLast('.') == simple } ||
                    ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
                if (!stillUsed) ctx.removeImport(capImp)
            }
        }

        // 6. new BlockPos(double x, double y, double z) / new BlockPos(Vec3) -> BlockPos.containing(...)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "BlockPos" || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.core.BlockPos") continue
            if (oce.arguments.size == 3 && oce.arguments.any { isFloatingPointExpr(it, ctx) }) {
                val before = oce.toString()
                val call = MethodCallExpr(NameExpr("BlockPos"), "containing", NodeList(oce.arguments.map { it.clone() }))
                oce.replace(call)
                ctx.record(ctx.lineOf(call), "Migrate removed new BlockPos(double, double, double) to BlockPos.containing(...)", before, call.toString(), RULE_CONTAINER_AND_ITEMS)
            } else if (oce.arguments.size == 1) {
                val argType = resolveExprType(oce.arguments[0], ctx)
                if (argType != null && (argType.endsWith(".Vec3") || argType.endsWith(".Position"))) {
                    val before = oce.toString()
                    val call = MethodCallExpr(NameExpr("BlockPos"), "containing", NodeList.nodeList(oce.arguments[0].clone()))
                    oce.replace(call)
                    ctx.record(ctx.lineOf(call), "Migrate removed new BlockPos(Position/Vec3) to BlockPos.containing(...)", before, call.toString(), RULE_CONTAINER_AND_ITEMS)
                }
            }
        }
    }

    fun rewriteRenderAndSpriteApis(ctx: FileRewriteContext) {
        // 1. ItemTransforms.TransformType -> ItemDisplayContext
        val hasItemTransforms = ctx.impMap["ItemTransforms"] == "net.minecraft.client.renderer.block.model.ItemTransforms" ||
            "ItemTransforms.TransformType" in ctx.cu.toString()
        if (hasItemTransforms) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                val s = fa.scope.toString()
                if (s == "ItemTransforms.TransformType" || s == "TransformType" || s.endsWith(".ItemTransforms.TransformType")) {
                    val before = fa.toString()
                    val repl = FieldAccessExpr(NameExpr("ItemDisplayContext"), fa.nameAsString)
                    fa.replace(repl)
                    ctx.addImport("net.minecraft.world.item.ItemDisplayContext")
                    ctx.record(ctx.lineOf(repl), "Migrate ItemTransforms.TransformType.${fa.nameAsString} to ItemDisplayContext", before, repl.toString(), RULE_RENDER_AND_SPRITES)
                }
            }
            for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                val scopeStr = t.scope.map { it.asString() }.orElse("")
                if (t.nameAsString == "TransformType" && (scopeStr.isEmpty() || scopeStr.endsWith("ItemTransforms"))) {
                    val before = t.toString()
                    t.removeScope()
                    t.setName("ItemDisplayContext")
                    ctx.addImport("net.minecraft.world.item.ItemDisplayContext")
                    ctx.record(ctx.lineOf(t), "Migrate ItemTransforms.TransformType type reference to ItemDisplayContext", before, "ItemDisplayContext", RULE_RENDER_AND_SPRITES)
                }
            }
            if (ctx.impMap["ItemTransforms"] == "net.minecraft.client.renderer.block.model.ItemTransforms") {
                val stillUsed = ctx.cu.findAll(FieldAccessExpr::class.java).any { "ItemTransforms" in it.scope.toString() } ||
                    ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemTransforms" }
                if (!stillUsed) ctx.removeImport("net.minecraft.client.renderer.block.model.ItemTransforms")
            }
            if (ctx.cu.imports.any { it.nameAsString == "net.minecraft.client.renderer.block.model.ItemTransforms.TransformType" }) {
                val stillUsesTransformType = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "TransformType" } ||
                    ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().endsWith("TransformType") }
                if (!stillUsesTransformType) ctx.removeImport("net.minecraft.client.renderer.block.model.ItemTransforms.TransformType")
            }
        }

        // 2. ItemRenderer#renderStatic 7-arg (stack, ctx, packedLight, packedOverlay, pose, buf, seed) -> insert null Level before seed
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "renderStatic" || mc.arguments.size != 7) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeType = resolveExprType(scope, ctx)
            val looksLikeItemRenderer = (scopeType != null && isSubtypeOf(scopeType, "net.minecraft.client.renderer.entity.ItemRenderer", ctx)) ||
                "getItemRenderer()" in scope.toString() ||
                scope.toString().substringAfterLast('.') == "itemRenderer"
            if (!looksLikeItemRenderer) continue
            val before = mc.toString()
            val args = mc.arguments.map { it.clone() }.toMutableList()
            val seed = args.removeAt(args.lastIndex)
            args.add(StaticJavaParser.parseExpression("null"))
            args.add(seed)
            mc.setArguments(NodeList(args))
            ctx.record(ctx.lineOf(mc), "Add 1.20.1 Level parameter to 7-arg ItemRenderer#renderStatic(...)", before, mc.toString(), RULE_RENDER_AND_SPRITES)
        }

        // 3. new HumanoidArmorLayer<>(parent, inner, outer) -> add 4th arg Minecraft.getInstance().getModelManager()
        val armorCtors = ctx.sdkContext.targetIndex
            ?.constructors("net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer")
            .orEmpty()
        if (armorCtors.isEmpty() || (armorCtors.none { it.arity == 3 } && armorCtors.any { it.arity == 4 })) {
            for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.type.nameAsString != "HumanoidArmorLayer" || oce.arguments.size != 3 || oce.anonymousClassBody.isPresent) continue
                val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
                if (resolved != null && resolved != "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer") continue
                val before = oce.toString()
                ctx.addImport("net.minecraft.client.Minecraft")
                oce.addArgument(StaticJavaParser.parseExpression("Minecraft.getInstance().getModelManager()"))
                ctx.record(ctx.lineOf(oce), "Add 1.20.1 ModelManager parameter to HumanoidArmorLayer constructor", before, oce.toString(), RULE_RENDER_AND_SPRITES)
            }
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) }
                if (directSuper != "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer") continue
                for (eci in td.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).toList()) {
                    if (eci.isThis || eci.arguments.size != 3) continue
                    val before = eci.toString().trim()
                    ctx.addImport("net.minecraft.client.Minecraft")
                    eci.addArgument(StaticJavaParser.parseExpression("Minecraft.getInstance().getModelManager()"))
                    ctx.record(ctx.lineOf(eci), "Add 1.20.1 ModelManager parameter to HumanoidArmorLayer super(...) call", before, eci.toString().trim(), RULE_RENDER_AND_SPRITES)
                }
            }
        }

        // 4. TextureAtlasSprite#atlas().location() -> atlasLocation() and TextureAtlas local inline, plus getWidth()/getHeight()
        for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
            val vde = stmt.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
            if (vde.variables.size != 1) continue
            val vd = vde.variables[0]
            if (vd.type.asString().substringAfterLast('.') != "TextureAtlas") continue
            val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (init.nameAsString != "atlas" || init.arguments.isNotEmpty()) continue
            val spriteExpr = init.scope.orElse(null) ?: continue
            val sType = resolveExprType(spriteExpr, ctx) ?: continue
            if (!isSubtypeOf(sType, "net.minecraft.client.renderer.texture.TextureAtlasSprite", ctx)) continue
            val block = stmt.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: continue
            val uses = block.findAll(NameExpr::class.java).filter { it.nameAsString == vd.nameAsString && !it.isAncestorOf(vd) && it !== vd.nameAsExpression }
            val allLocCalls = uses.isNotEmpty() && uses.all { u ->
                val p = u.parentNode.orElse(null)
                p is MethodCallExpr && p.scope.orElse(null) === u && p.nameAsString == "location" && p.arguments.isEmpty()
            }
            if (!allLocCalls) continue
            for (u in uses) {
                val locCall = u.parentNode.get() as MethodCallExpr
                val beforeCall = locCall.toString()
                val repl = MethodCallExpr(spriteExpr.clone(), "atlasLocation")
                locCall.replace(repl)
                ctx.record(ctx.lineOf(repl), "Inline TextureAtlas#location() to TextureAtlasSprite#atlasLocation()", beforeCall, repl.toString(), RULE_RENDER_AND_SPRITES)
            }
            val beforeStmt = stmt.toString().trim()
            stmt.remove()
            ctx.record(ctx.lineOf(stmt), "Remove unused TextureAtlas local after atlasLocation() inline", beforeStmt, "", RULE_RENDER_AND_SPRITES)
        }
        if (ctx.impMap["TextureAtlas"] == "net.minecraft.client.renderer.texture.TextureAtlas") {
            val stillUsesAtlas = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "TextureAtlas" } ||
                ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().substringAfterLast('.') == "TextureAtlas" } ||
                ctx.cu.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString()?.substringAfterLast('.') == "TextureAtlas" }
            if (!stillUsesAtlas) ctx.removeImport("net.minecraft.client.renderer.texture.TextureAtlas")
        }
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "location" && mc.arguments.isEmpty()) {
                val atlasCall = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (atlasCall.nameAsString != "atlas" || atlasCall.arguments.isNotEmpty()) continue
                val spriteRecv = atlasCall.scope.orElse(null) ?: continue
                val rType = resolveExprType(spriteRecv, ctx)
                val looksLikeSprite = (rType != null && isSubtypeOf(rType, "net.minecraft.client.renderer.texture.TextureAtlasSprite", ctx)) ||
                    "getBackSprite()" in spriteRecv.toString() || "Sprite" in spriteRecv.toString()
                if (!looksLikeSprite) continue
                val before = mc.toString()
                val repl = MethodCallExpr(spriteRecv.clone(), "atlasLocation")
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate TextureAtlasSprite#atlas().location() to atlasLocation()", before, repl.toString(), RULE_RENDER_AND_SPRITES)
            } else if ((mc.nameAsString == "getWidth" || mc.nameAsString == "getHeight") && mc.arguments.isEmpty()) {
                val spriteRecv = mc.scope.orElse(null) ?: continue
                val rType = resolveExprType(spriteRecv, ctx) ?: continue
                if (!isSubtypeOf(rType, "net.minecraft.client.renderer.texture.TextureAtlasSprite", ctx)) continue
                val before = mc.toString()
                val targetName = if (mc.nameAsString == "getWidth") "width" else "height"
                val repl = MethodCallExpr(MethodCallExpr(spriteRecv.clone(), "contents"), targetName)
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate TextureAtlasSprite#${mc.nameAsString}() to contents().$targetName()", before, repl.toString(), RULE_RENDER_AND_SPRITES)
            }
        }
    }

    private fun unwrapEnclosed(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) {
            cur = cur.inner
        }
        return cur
    }

    private fun isEventGetModelsCall(expr: Expression, evName: String): Boolean {
        val call = unwrapEnclosed(expr) as? MethodCallExpr ?: return false
        if (call.nameAsString != "getModels" || call.arguments.isNotEmpty()) return false
        val scope = call.scope.orElse(null)?.let(::unwrapEnclosed) as? NameExpr ?: return false
        return scope.nameAsString == evName
    }

    private fun isModelEventBakingCompleted(type: ClassOrInterfaceType, ctx: FileRewriteContext): Boolean {
        val resolved = resolveTypeName(type.asString(), ctx)
        if (resolved == MODEL_EVENT_BAKING_COMPLETED_FQN) return true
        if (resolved != null) return false
        if (type.nameAsString != "BakingCompleted") return false
        val scope = type.scope.orElse(null) ?: return false
        if (scope.asString() != "ModelEvent") return false
        val explicitModelEvent = ctx.impMap["ModelEvent"]
        if (explicitModelEvent != null && explicitModelEvent != MODEL_EVENT_FQN) return false
        val hasLocalModelEvent = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { it.nameAsString == "ModelEvent" } ||
            ctx.cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java).any { it.nameAsString == "ModelEvent" }
        if (hasLocalModelEvent) return false
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val samePkgModelEvent = if (pkg.isNotEmpty()) "$pkg.ModelEvent" else "ModelEvent"
        if (samePkgModelEvent in ctx.sourceClassFqns) return false
        return ctx.cu.imports.any { it.isAsterisk && !it.isStatic && it.nameAsString == "net.minecraftforge.client.event" }
    }

    private fun bodyMutatesEventModelsWithoutModelManager(
        body: com.github.javaparser.ast.Node,
        evName: String,
    ): Boolean {
        val usesModelManager = body.findAll(MethodCallExpr::class.java).any { mc ->
            mc.nameAsString == "getModelManager" &&
                mc.arguments.isEmpty() &&
                (mc.scope.orElse(null)?.let(::unwrapEnclosed) as? NameExpr)?.nameAsString == evName
        }
        if (usesModelManager) return false

        val localModelVars = linkedSetOf<String>()
        for (vd in body.findAll(VariableDeclarator::class.java)) {
            val init = vd.initializer.orElse(null) ?: continue
            if (isEventGetModelsCall(init, evName)) {
                localModelVars += vd.nameAsString
            }
        }

        return body.findAll(MethodCallExpr::class.java).any { mc ->
            if (mc.nameAsString !in MAP_MUTATING_METHODS) return@any false
            val scope = mc.scope.orElse(null)?.let(::unwrapEnclosed) ?: return@any false
            isEventGetModelsCall(scope, evName) ||
                (scope is NameExpr && scope.nameAsString in localModelVars)
        }
    }

    fun rewriteModelEventBakingCompleted(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        if (!targetIndex.hasSourceOrBinary(MODEL_EVENT_MODIFY_BAKING_RESULT_FQN)) return

        val rewrittenMethodNames = linkedSetOf<String>()
        val rewrittenLambdas = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<LambdaExpr, Boolean>())
        var rewroteDirectImport = false

        for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
            val body = md.body.orElse(null) ?: continue
            for (param in md.parameters) {
                val pType = param.type as? ClassOrInterfaceType ?: continue
                if (!isModelEventBakingCompleted(pType, ctx)) continue
                if (!bodyMutatesEventModelsWithoutModelManager(body, param.nameAsString)) continue
                val before = pType.toString()
                val isDirect = !pType.scope.isPresent
                pType.setName("ModifyBakingResult")
                if (isDirect) {
                    rewroteDirectImport = true
                    ctx.addImport(MODEL_EVENT_MODIFY_BAKING_RESULT_FQN)
                }
                rewrittenMethodNames += md.nameAsString
                ctx.record(
                    ctx.lineOf(pType),
                    "Migrate mutating ModelEvent.BakingCompleted listener to ModelEvent.ModifyBakingResult",
                    before,
                    pType.toString(),
                    RULE_RENDER_AND_SPRITES,
                )
            }
        }

        for (lambda in ctx.cu.findAll(LambdaExpr::class.java)) {
            for (param in lambda.parameters) {
                val pType = param.type as? ClassOrInterfaceType ?: continue
                if (!isModelEventBakingCompleted(pType, ctx)) continue
                if (!bodyMutatesEventModelsWithoutModelManager(lambda.body, param.nameAsString)) continue
                val before = pType.toString()
                val isDirect = !pType.scope.isPresent
                pType.setName("ModifyBakingResult")
                if (isDirect) {
                    rewroteDirectImport = true
                    ctx.addImport(MODEL_EVENT_MODIFY_BAKING_RESULT_FQN)
                }
                rewrittenLambdas += lambda
                ctx.record(
                    ctx.lineOf(pType),
                    "Migrate mutating ModelEvent.BakingCompleted lambda listener to ModelEvent.ModifyBakingResult",
                    before,
                    pType.toString(),
                    RULE_RENDER_AND_SPRITES,
                )
            }
        }

        if (rewrittenMethodNames.isNotEmpty() || rewrittenLambdas.isNotEmpty()) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "addListener" || mc.arguments.size < 2) continue
                val matchesRewrittenHandler = mc.arguments.any { arg ->
                    (arg is MethodReferenceExpr && arg.identifier in rewrittenMethodNames) ||
                        (arg is LambdaExpr && arg in rewrittenLambdas)
                }
                if (!matchesRewrittenHandler) continue
                for (arg in mc.arguments) {
                    val ce = arg as? ClassExpr ?: continue
                    val ct = ce.type as? ClassOrInterfaceType ?: continue
                    if (!isModelEventBakingCompleted(ct, ctx)) continue
                    val before = ce.toString()
                    val isDirect = !ct.scope.isPresent
                    ct.setName("ModifyBakingResult")
                    if (isDirect) {
                        rewroteDirectImport = true
                        ctx.addImport(MODEL_EVENT_MODIFY_BAKING_RESULT_FQN)
                    }
                    ctx.record(
                        ctx.lineOf(ce),
                        "Update addListener event class literal to ModifyBakingResult.class",
                        before,
                        ce.toString(),
                        RULE_RENDER_AND_SPRITES,
                    )
                }
            }
        }

        if (rewroteDirectImport) {
            val stillUsed = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BakingCompleted" }
            if (!stillUsed) {
                ctx.removeImport(MODEL_EVENT_BAKING_COMPLETED_FQN)
            }
        }
    }

    fun rewriteIndirectDamageSource(ctx: FileRewriteContext) {
        val indirectFqn = "net.minecraft.world.damagesource.IndirectEntityDamageSource"
        val entityDsFqn = "net.minecraft.world.damagesource.EntityDamageSource"
        val damageSourceFqn = "net.minecraft.world.damagesource.DamageSource"
        val damageTypeFqn = "net.minecraft.world.damagesource.DamageType"
        val targetIndex = ctx.sdkContext.targetIndex
        val canRewriteToDamageSource = targetIndex == null ||
            (!targetIndex.has(indirectFqn) && targetIndex.has(damageTypeFqn))
        val hasIndirectImport = ctx.impMap["IndirectEntityDamageSource"] == indirectFqn ||
            ctx.cu.imports.any { it.nameAsString == indirectFqn }
        val hasEntityDsImport = ctx.impMap["EntityDamageSource"] == entityDsFqn ||
            ctx.cu.imports.any { it.nameAsString == entityDsFqn }

        for (ioe in ctx.cu.findAll(InstanceOfExpr::class.java).toList()) {
            if (ioe.type.asString().substringAfterLast('.') != "IndirectEntityDamageSource") continue
            val before = ioe.toString()
            val expr = ioe.expression
            val repl = StaticJavaParser.parseExpression<Expression>("($expr != null && $expr.isIndirect())")
            ioe.replace(repl)
            ctx.record(ctx.lineOf(repl), "Migrate instanceof IndirectEntityDamageSource to DamageSource#isIndirect()", before, repl.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
        }

        if (canRewriteToDamageSource && (hasIndirectImport || hasEntityDsImport ||
                "IndirectEntityDamageSource" in ctx.cu.toString() || "EntityDamageSource" in ctx.cu.toString())
        ) {
            for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.anonymousClassBody.isPresent) continue
                val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
                    ?: oce.type.nameWithScope
                when {
                    (resolved == indirectFqn || (resolved == "IndirectEntityDamageSource" && hasIndirectImport)) && oce.arguments.size == 3 -> {
                        val before = oce.toString()
                        val msg = oce.arguments[0].clone()
                        val direct = oce.arguments[1].clone()
                        val cause = oce.arguments[2].clone()
                        val repl = ObjectCreationExpr(
                            null,
                            StaticJavaParser.parseClassOrInterfaceType("DamageSource"),
                            NodeList.nodeList(
                                StaticJavaParser.parseExpression("Holder.direct(new DamageType($msg, 0.1F))"),
                                direct,
                                cause,
                            ),
                        )
                        oce.replace(repl)
                        ctx.addImport("net.minecraft.core.Holder")
                        ctx.addImport(damageSourceFqn)
                        ctx.addImport(damageTypeFqn)
                        ctx.record(ctx.lineOf(repl), "Migrate new IndirectEntityDamageSource(...) to 1.20.1 DamageSource(Holder.direct(new DamageType(...)), direct, cause)", before, repl.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
                    }
                    (resolved == entityDsFqn || (resolved == "EntityDamageSource" && hasEntityDsImport)) && oce.arguments.size == 2 -> {
                        val before = oce.toString()
                        val msg = oce.arguments[0].clone()
                        val ent = oce.arguments[1].clone()
                        val repl = ObjectCreationExpr(
                            null,
                            StaticJavaParser.parseClassOrInterfaceType("DamageSource"),
                            NodeList.nodeList(
                                StaticJavaParser.parseExpression("Holder.direct(new DamageType($msg, 0.1F))"),
                                ent,
                            ),
                        )
                        oce.replace(repl)
                        ctx.addImport("net.minecraft.core.Holder")
                        ctx.addImport(damageSourceFqn)
                        ctx.addImport(damageTypeFqn)
                        ctx.record(ctx.lineOf(repl), "Migrate new EntityDamageSource(...) to 1.20.1 DamageSource(Holder.direct(new DamageType(...)), entity)", before, repl.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
                    }
                }
            }

            for (cast in ctx.cu.findAll(com.github.javaparser.ast.expr.CastExpr::class.java).toList()) {
                val resolved = resolveTypeName(cast.type.asString(), ctx) ?: cast.type.asString()
                if ((resolved == indirectFqn || (resolved == "IndirectEntityDamageSource" && hasIndirectImport)) ||
                    (resolved == entityDsFqn || (resolved == "EntityDamageSource" && hasEntityDsImport))
                ) {
                    val before = cast.toString()
                    val inner = cast.expression.clone()
                    cast.replace(inner)
                    ctx.record(ctx.lineOf(inner), "Remove redundant cast to removed $resolved", before, inner.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
                }
            }

            for (cit in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                val parent = cit.parentNode.orElse(null)
                if (parent is ClassOrInterfaceDeclaration && cit in parent.extendedTypes) continue
                val raw = cit.nameWithScope
                val resolved = resolveTypeName(raw, ctx) ?: raw
                if ((resolved == indirectFqn || (resolved == "IndirectEntityDamageSource" && hasIndirectImport)) ||
                    (resolved == entityDsFqn || (resolved == "EntityDamageSource" && hasEntityDsImport))
                ) {
                    val before = cit.toString()
                    cit.setScope(null)
                    cit.setName("DamageSource")
                    ctx.addImport(damageSourceFqn)
                    ctx.record(ctx.lineOf(cit), "Migrate removed $before type reference to DamageSource", before, "DamageSource", Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
                }
            }
        }

        if (hasIndirectImport) {
            val stillUsed = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IndirectEntityDamageSource" }
            if (!stillUsed) ctx.removeImport(indirectFqn)
        }
        if (hasEntityDsImport) {
            val stillUsed = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "EntityDamageSource" }
            if (!stillUsed) ctx.removeImport(entityDsFqn)
        }
    }

    internal fun inferRegistryAccessExpr(node: MethodCallExpr, ctx: FileRewriteContext): Expression? {
        val method = node.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (method != null) {
            for (p in method.parameters) {
                val pt = resolveTypeName(p.type.asString(), ctx) ?: continue
                when {
                    isSubtypeOf(pt, "net.minecraft.core.RegistryAccess", ctx) ->
                        return StaticJavaParser.parseExpression(p.nameAsString)
                    isSubtypeOf(pt, "net.minecraft.world.level.Level", ctx) ||
                        isSubtypeOf(pt, "net.minecraft.world.level.LevelAccessor", ctx) ||
                        isSubtypeOf(pt, "net.minecraft.server.MinecraftServer", ctx) ->
                        return StaticJavaParser.parseExpression("${p.nameAsString}.registryAccess()")
                    isSubtypeOf(pt, "net.minecraft.world.entity.Entity", ctx) ->
                        return StaticJavaParser.parseExpression("${p.nameAsString}.level().registryAccess()")
                    isSubtypeOf(pt, "net.minecraftforge.event.server.ServerLifecycleEvent", ctx) ->
                        return StaticJavaParser.parseExpression("${p.nameAsString}.getServer().registryAccess()")
                }
            }
            val line = ctx.lineOf(node)
            for (v in method.findAll(VariableDeclarator::class.java)) {
                if (ctx.lineOf(v) > line) continue
                val vt = resolveTypeName(v.type.asString(), ctx) ?: continue
                if (isSubtypeOf(vt, "net.minecraft.world.level.Level", ctx) ||
                    isSubtypeOf(vt, "net.minecraft.world.level.LevelAccessor", ctx) ||
                    isSubtypeOf(vt, "net.minecraft.server.MinecraftServer", ctx)
                ) {
                    return StaticJavaParser.parseExpression("${v.nameAsString}.registryAccess()")
                }
            }
        }
        val isStaticMethod = method?.isStatic == true
        if (!isStaticMethod) {
            val td = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (td != null) {
                val clsFqn = typeFqn(ctx.cu, td)
                if (isSubtypeOf(clsFqn, "net.minecraft.world.entity.Entity", ctx)) {
                    return StaticJavaParser.parseExpression("this.level().registryAccess()")
                }
                if (isSubtypeOf(clsFqn, "net.minecraft.world.level.block.entity.BlockEntity", ctx)) {
                    return StaticJavaParser.parseExpression("this.level.registryAccess()")
                }
                for (f in td.fields) {
                    if (f.isStatic) continue
                    val ft = resolveTypeName(f.commonType.asString(), ctx) ?: continue
                    if (isSubtypeOf(ft, "net.minecraft.world.level.Level", ctx)) {
                        val fn = f.variables.firstOrNull()?.nameAsString ?: continue
                        return StaticJavaParser.parseExpression("this.$fn.registryAccess()")
                    }
                }
            }
        }
        ctx.addImport("net.minecraft.core.RegistryAccess")
        return StaticJavaParser.parseExpression("RegistryAccess.EMPTY")
    }

    fun rewriteWave4Core1201Apis(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val hasWalkAnim = targetIndex.findField("net.minecraft.world.entity.LivingEntity", "walkAnimation") != null
        val hasBlockReach = targetIndex.findField("net.minecraftforge.common.ForgeMod", "BLOCK_REACH") != null &&
            targetIndex.findField("net.minecraftforge.common.ForgeMod", "REACH_DISTANCE") == null
        val hasRegistryStructure = targetIndex.findField("net.minecraft.core.registries.Registries", "STRUCTURE") != null &&
            targetIndex.findField("net.minecraft.core.registries.BuiltInRegistries", "STRUCTURES") == null
        val hasButtonDefaultNarration = targetIndex.findField("net.minecraft.client.gui.components.Button", "DEFAULT_NARRATION") != null
        val hasKeyboardRepeats = targetIndex.findMethodByArity("net.minecraft.client.KeyboardHandler", "setSendRepeatsToGui", 1).isNotEmpty()
        val hasItemAllowedIn = targetIndex.findMethodByArity("net.minecraft.world.item.Item", "allowedIn", 1).isNotEmpty()
        val hasItemEntityGetThrower = targetIndex.findMethodByArity("net.minecraft.world.entity.item.ItemEntity", "getThrower", 0).isNotEmpty()
        val hasDataResultStringError = targetIndex.findMethodByArity("com.mojang.serialization.DataResult", "error", 1).any {
            it.params.startsWith("(Ljava/lang/String;)")
        }
        val hasCommandSendSuccessComponent = targetIndex.findMethodByArity("net.minecraft.commands.CommandSourceStack", "sendSuccess", 2).any {
            it.params.startsWith("(Lnet/minecraft/network/chat/Component;")
        }
        val hasBufReadCodec1 = targetIndex.findMethodByArity("net.minecraft.network.FriendlyByteBuf", "readWithCodec", 1).isNotEmpty()
        val hasBufWriteCodec2 = targetIndex.findMethodByArity("net.minecraft.network.FriendlyByteBuf", "writeWithCodec", 2).isNotEmpty()
        val hasShapedBookCat = targetIndex.findMethodByArity("net.minecraft.world.item.crafting.ShapedRecipe", "<init>", 7).isNotEmpty()
        val hasShapelessBookCat = targetIndex.findMethodByArity("net.minecraft.world.item.crafting.ShapelessRecipe", "<init>", 5).isNotEmpty()

        // 1. LivingEntity.animationPosition / animationSpeed -> walkAnimation.position() / speed()
        if (hasWalkAnim) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                val fn = fa.nameAsString
                if (fn != "animationPosition" && fn != "animationSpeed") continue
                val scopeType = resolveExprType(fa.scope, ctx) ?: continue
                if (!isSubtypeOf(scopeType, "net.minecraft.world.entity.LivingEntity", ctx)) continue
                val parent = fa.parentNode.orElse(null)
                if (parent is AssignExpr && parent.target === fa) continue
                val methodName = if (fn == "animationPosition") "position" else "speed"
                val before = fa.toString()
                val repl = MethodCallExpr(FieldAccessExpr(fa.scope.clone(), "walkAnimation"), methodName)
                fa.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate LivingEntity.$fn to walkAnimation.$methodName()", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 2. ForgeMod.REACH_DISTANCE -> ForgeMod.BLOCK_REACH
        if (hasBlockReach) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "REACH_DISTANCE") continue
                val scopeStr = fa.scope.toString()
                val isForgeMod = scopeStr == "net.minecraftforge.common.ForgeMod" ||
                    (scopeStr == "ForgeMod" && ctx.impMap["ForgeMod"] == "net.minecraftforge.common.ForgeMod")
                if (!isForgeMod) continue
                val before = fa.toString()
                fa.setName("BLOCK_REACH")
                ctx.record(ctx.lineOf(fa), "Migrate ForgeMod.REACH_DISTANCE to ForgeMod.BLOCK_REACH", before, fa.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 3. BuiltinRegistries.STRUCTURES / BuiltInRegistries.STRUCTURES -> <level>.registryAccess().registryOrThrow(Registries.STRUCTURE)
        if (hasRegistryStructure) {
            var replacedStructures = false
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "STRUCTURES") continue
                val scopeStr = fa.scope.toString()
                val isBir = scopeStr in setOf(
                    "net.minecraft.data.BuiltinRegistries",
                    "net.minecraft.core.registries.BuiltInRegistries",
                ) || (scopeStr in setOf("BuiltinRegistries", "BuiltInRegistries") && (
                    ctx.impMap["BuiltinRegistries"] == "net.minecraft.data.BuiltinRegistries" ||
                        ctx.impMap["BuiltInRegistries"] == "net.minecraft.core.registries.BuiltInRegistries"
                    ))
                if (!isBir) continue
                val parentCall = fa.parentNode.orElse(null) as? MethodCallExpr ?: continue
                if (parentCall.scope.orElse(null) !== fa) continue
                val regAccess = inferRegistryAccessExpr(parentCall, ctx) ?: continue
                val before = fa.toString()
                ctx.addImport("net.minecraft.core.registries.Registries")
                val repl = MethodCallExpr(regAccess, "registryOrThrow", NodeList.nodeList(FieldAccessExpr(NameExpr("Registries"), "STRUCTURE")))
                fa.replace(repl)
                replacedStructures = true
                ctx.record(ctx.lineOf(repl), "Migrate BuiltinRegistries.STRUCTURES to registryAccess().registryOrThrow(Registries.STRUCTURE)", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
            if (replacedStructures) {
                val stillUsesBuiltin = ctx.cu.findAll(NameExpr::class.java).any { it.nameAsString in setOf("BuiltinRegistries", "BuiltInRegistries") } ||
                    ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in setOf("BuiltinRegistries", "BuiltInRegistries") }
                if (!stillUsesBuiltin) {
                    ctx.removeImport("net.minecraft.data.BuiltinRegistries")
                    ctx.removeImport("net.minecraft.core.registries.BuiltInRegistries")
                }
            }
        }

        // 4. Remove deleted KeyboardHandler#setSendRepeatsToGui(boolean) statements
        if (!hasKeyboardRepeats) {
            for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
                val mc = stmt.expression as? MethodCallExpr ?: continue
                if (mc.nameAsString != "setSendRepeatsToGui" || mc.arguments.size != 1) continue
                val scope = mc.scope.orElse(null) ?: continue
                val scopeType = resolveExprType(scope, ctx)
                val looksLikeKeyboard = scopeType == "net.minecraft.client.KeyboardHandler" ||
                    scope.toString().endsWith("keyboardHandler")
                if (!looksLikeKeyboard) continue
                val before = stmt.toString().trim()
                stmt.remove()
                ctx.record(ctx.lineOf(stmt), "Remove deleted 1.20.1 KeyboardHandler#setSendRepeatsToGui call", before, "", RULE_GUI_GRAPHICS)
            }
        }

        // 5. JOML Vector3f#setX/setY/setZ(v) -> v.x = ... and Quaternionf#conj() -> conjugate()
        val hasJomlSetX = targetIndex.findMethodByArity("org.joml.Vector3f", "setX", 1).isNotEmpty()
        val hasJomlConj = targetIndex.findMethodByArity("org.joml.Quaternionf", "conj", 0).isNotEmpty()
        val hasJomlConjugate = targetIndex.findMethodByArity("org.joml.Quaternionf", "conjugate", 0).isNotEmpty()
        val hasWidgetRenderButton = targetIndex.findMethodByArity("net.minecraft.client.gui.components.AbstractWidget", "renderButton", 4).isNotEmpty()
        val hasWidgetRenderToolTip = targetIndex.findMethodByArity("net.minecraft.client.gui.components.AbstractWidget", "renderToolTip", 3).isNotEmpty()
        val hasButtonInit6 = targetIndex.findMethodByArity("net.minecraft.client.gui.components.Button", "<init>", 6).isNotEmpty()
        val hasCalcEntityAnim2 = targetIndex.findMethodByArity("net.minecraft.world.entity.LivingEntity", "calculateEntityAnimation", 2).isNotEmpty()
        val hasCalcEntityAnim1 = targetIndex.findMethodByArity("net.minecraft.world.entity.LivingEntity", "calculateEntityAnimation", 1).isNotEmpty()
        val hasLlamaSetVariantInt = targetIndex.findMethod("net.minecraft.world.entity.animal.horse.Llama", "setVariant", "(I)") != null
        val hasBlockPosOffsetDDD = targetIndex.findMethod("net.minecraft.core.BlockPos", "offset", "(DDD)") != null
        val hasLivingFlyingSpeed = targetIndex.findField("net.minecraft.world.entity.LivingEntity", "flyingSpeed") != null
        val hasExplosionGetSourceMob = targetIndex.visibleMethod("net.minecraft.world.level.Explosion", "getSourceMob", "()") != null
        val hasExplosionGetIndirectSource = targetIndex.visibleMethod("net.minecraft.world.level.Explosion", "getIndirectSourceEntity", "()") != null
        if (!hasLivingFlyingSpeed) {
            for (assign in ctx.cu.findAll(AssignExpr::class.java).toList()) {
                if (assign.operator != AssignExpr.Operator.ASSIGN) continue
                val fa = assign.target as? FieldAccessExpr ?: continue
                if (fa.nameAsString != "flyingSpeed") continue
                val recvType = resolveExprType(fa.scope, ctx) ?: continue
                if (isSubtypeOf(recvType, "net.minecraft.world.entity.player.Player", ctx)) continue
                if (!isSubtypeOf(recvType, "net.minecraft.world.entity.LivingEntity", ctx)) continue
                val before = assign.toString()
                val call = MethodCallExpr(fa.scope.clone(), "setSpeed", NodeList.nodeList(assign.value.clone()))
                assign.replace(call)
                ctx.record(ctx.lineOf(call), "Migrate removed non-Player LivingEntity#flyingSpeed write to setSpeed(...)", before, call.toString(), RULE_ENTITY_1201_APIS)
            }
        }
        val hasArmorGetSlot = targetIndex.visibleMethod("net.minecraft.world.item.ArmorItem", "getSlot", "()") != null
        val hasArmorGetEquipmentSlot = targetIndex.visibleMethod("net.minecraft.world.item.ArmorItem", "getEquipmentSlot", "()") != null
        val hasWalkEval5 = targetIndex.findMethodByArity("net.minecraft.world.level.pathfinder.WalkNodeEvaluator", "evaluateBlockPathType", 5).isNotEmpty()
        val hasWalkEval3 = targetIndex.findMethodByArity("net.minecraft.world.level.pathfinder.WalkNodeEvaluator", "evaluateBlockPathType", 3).isNotEmpty()
        if (!hasWalkEval5 && hasWalkEval3) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                if (!isSubtypeOf(typeFqn(ctx.cu, td), "net.minecraft.world.level.pathfinder.WalkNodeEvaluator", ctx)) continue
                for (md in td.methods) {
                    if (md.nameAsString == "evaluateBlockPathType" && md.parameters.size == 5) {
                        val beforeSig = md.declarationAsString
                        val p0 = md.parameters[0].clone()
                        val p3 = md.parameters[3].clone()
                        val p4 = md.parameters[4].clone()
                        md.setParameters(NodeList.nodeList(p0, p3, p4))
                        md.body.ifPresent { body ->
                            for (mc in body.findAll(MethodCallExpr::class.java)) {
                                if (mc.nameAsString == "evaluateBlockPathType" && mc.arguments.size == 5) {
                                    mc.setArguments(NodeList.nodeList(mc.arguments[0].clone(), mc.arguments[3].clone(), mc.arguments[4].clone()))
                                }
                            }
                        }
                        ctx.record(ctx.lineOf(md), "Migrate WalkNodeEvaluator#evaluateBlockPathType 5-arg to 1.20.1 3-arg", beforeSig, md.declarationAsString, RULE_ENTITY_1201_APIS)
                    }
                }
            }
        }
        val hasLivingHurtDir = targetIndex.findField("net.minecraft.world.entity.LivingEntity", "hurtDir") != null
        val hasIndicateDamage = targetIndex.findMethod("net.minecraft.world.entity.LivingEntity", "indicateDamage", "(DD)") != null
        val hasEntityPredComposite = targetIndex.has("net.minecraft.advancements.critereon.EntityPredicate\$Composite")
        val hasContextAwarePred = targetIndex.has("net.minecraft.advancements.critereon.ContextAwarePredicate")
        val hasRunIf = targetIndex.has("net.minecraft.world.entity.ai.behavior.RunIf")
        val hasBehaviorBuilder = targetIndex.has("net.minecraft.world.entity.ai.behavior.declarative.BehaviorBuilder")
        val hasEwmIEnchantCap = targetIndex.has("baguchan.enchantwithmob.api.IEnchantCap") &&
            targetIndex.findField("baguchan.enchantwithmob.EnchantWithMob", "MOB_ENCHANT_CAP") == null

        // EntityPredicate.Composite -> ContextAwarePredicate (1.20.1)
        if (!hasEntityPredComposite && hasContextAwarePred && "EntityPredicate.Composite" in ctx.cu.toString()) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null)?.toString() ?: continue
                if (!sc.endsWith("EntityPredicate.Composite")) continue
                if (mc.nameAsString == "wrap" && mc.arguments.size == 1) {
                    val before = mc.toString()
                    mc.setScope(NameExpr("EntityPredicate"))
                    ctx.addImport("net.minecraft.advancements.critereon.EntityPredicate")
                    ctx.record(ctx.lineOf(mc), "Migrate EntityPredicate.Composite.wrap to EntityPredicate.wrap", before, mc.toString(), RULE_ENTITY_1201_APIS)
                } else if (mc.nameAsString == "create") {
                    val before = mc.toString()
                    mc.setScope(NameExpr("ContextAwarePredicate"))
                    ctx.addImport("net.minecraft.advancements.critereon.ContextAwarePredicate")
                    ctx.record(ctx.lineOf(mc), "Migrate EntityPredicate.Composite.create to ContextAwarePredicate.create", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            }
            for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.nameAsString == "Composite" && t.scope.map { it.nameAsString }.orElse("") == "EntityPredicate") {
                    val before = t.toString()
                    t.removeScope()
                    t.setName("ContextAwarePredicate")
                    ctx.addImport("net.minecraft.advancements.critereon.ContextAwarePredicate")
                    ctx.record(ctx.lineOf(t), "Migrate EntityPredicate.Composite type to ContextAwarePredicate", before, "ContextAwarePredicate", RULE_ENTITY_1201_APIS)
                }
            }
        }

        // RunIf -> BehaviorBuilder.triggerIf, BackUpIfTooClose ctor -> create(...), Brain Behavior -> BehaviorControl (1.20.1)
        if (!hasRunIf && hasBehaviorBuilder) {
            val hasRunIfImp = ctx.cu.imports.any { it.nameAsString == "net.minecraft.world.entity.ai.behavior.RunIf" }
            if (hasRunIfImp || "RunIf<" in ctx.cu.toString() || "RunIf(" in ctx.cu.toString()) {
                for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.type.nameAsString != "RunIf" || oce.arguments.size != 2) continue
                    val before = oce.toString()
                    val rawArg1 = oce.arguments[1].clone()
                    val arg1: Expression = if (rawArg1 is ObjectCreationExpr && rawArg1.type.nameAsString == "BackUpIfTooClose") {
                        MethodCallExpr(NameExpr("BackUpIfTooClose"), "create", NodeList(rawArg1.arguments.map { it.clone() }))
                    } else {
                        rawArg1
                    }
                    val call = MethodCallExpr(
                        NameExpr("BehaviorBuilder"),
                        "triggerIf",
                        NodeList.nodeList(oce.arguments[0].clone(), arg1),
                    )
                    oce.replace(call)
                    ctx.addImport("net.minecraft.world.entity.ai.behavior.declarative.BehaviorBuilder")
                    ctx.record(ctx.lineOf(call), "Migrate removed RunIf to BehaviorBuilder.triggerIf", before, call.toString(), RULE_ENTITY_1201_APIS)
                }
                ctx.removeImport("net.minecraft.world.entity.ai.behavior.RunIf")
            }
            val needsBehaviorControl = "availableBehaviorsByPriority" in ctx.cu.toString() ||
                "AvailableBehaviorsByPriority" in ctx.cu.toString() ||
                "BehaviorBuilder.triggerIf" in ctx.cu.toString() ||
                "addPrioritizedBehaviors" in ctx.cu.toString() ||
                "createPriorityPairs" in ctx.cu.toString()
            if (needsBehaviorControl) {
                var replaced = false
                for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.nameAsString != "Behavior") continue
                    val parent = t.parentNode.orElse(null)
                    if (parent is ClassOrInterfaceDeclaration && parent.extendedTypes.any { it === t }) continue
                    t.setName("BehaviorControl")
                    ctx.addImport("net.minecraft.world.entity.ai.behavior.BehaviorControl")
                    replaced = true
                }
                if (replaced) {
                    val stillExtendsBehavior = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Behavior" }
                    if (!stillExtendsBehavior) ctx.removeImport("net.minecraft.world.entity.ai.behavior.Behavior")
                    ctx.record(1, "Widen Brain Behavior references to 1.20.1 BehaviorControl", "Behavior", "BehaviorControl", RULE_ENTITY_1201_APIS)
                }
            }
        }

        // EnchantWithMob 11.0.1 API migration (MOB_ENCHANT_REGISTRY -> getRegistry().get(), MOB_ENCHANT_CAP -> IEnchantCap)
        if (hasEwmIEnchantCap && ("MOB_ENCHANT_REGISTRY" in ctx.cu.toString() || "MOB_ENCHANT_CAP" in ctx.cu.toString())) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "create" && mc.arguments.size == 2 &&
                    mc.scope.map { it.toString().substringAfterLast('.') }.orElse("") == "DeferredRegister" &&
                    mc.arguments[0].toString().endsWith("MOB_ENCHANT_REGISTRY")
                ) {
                    val before = mc.toString()
                    mc.setArgument(0, StaticJavaParser.parseExpression("new ResourceLocation(\"enchantwithmob\", \"mob_enchant\")"))
                    ctx.addImport("net.minecraft.resources.ResourceLocation")
                    ctx.record(ctx.lineOf(mc), "Migrate DeferredRegister.create(MobEnchants.MOB_ENCHANT_REGISTRY, ...) to ResourceLocation", before, mc.toString(), RULE_ENTITY_1201_APIS)
                } else if (mc.nameAsString == "orElse" && mc.arguments.size == 1) {
                    val sc = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (sc.nameAsString == "getCapability" && sc.arguments.size == 1 && sc.arguments[0].toString().endsWith("MOB_ENCHANT_CAP")) {
                        val entity = sc.scope.orElse(null) ?: continue
                        val before = mc.toString()
                        val repl = StaticJavaParser.parseExpression<Expression>("($entity instanceof IEnchantCap ? ((IEnchantCap) $entity).getEnchantCap() : ${mc.arguments[0]})")
                        mc.replace(repl)
                        ctx.addImport("baguchan.enchantwithmob.api.IEnchantCap")
                        ctx.record(ctx.lineOf(repl), "Migrate EnchantWithMob.MOB_ENCHANT_CAP.orElse to IEnchantCap", before, repl.toString(), RULE_ENTITY_1201_APIS)
                    }
                } else if (mc.nameAsString == "isPresent" && mc.arguments.isEmpty()) {
                    val sc = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (sc.nameAsString == "getCapability" && sc.arguments.size == 1 && sc.arguments[0].toString().endsWith("MOB_ENCHANT_CAP")) {
                        val entity = sc.scope.orElse(null) ?: continue
                        val before = mc.toString()
                        val repl = StaticJavaParser.parseExpression<Expression>("($entity instanceof IEnchantCap)")
                        mc.replace(repl)
                        ctx.addImport("baguchan.enchantwithmob.api.IEnchantCap")
                        ctx.record(ctx.lineOf(repl), "Migrate EnchantWithMob.MOB_ENCHANT_CAP.isPresent to instanceof IEnchantCap", before, repl.toString(), RULE_ENTITY_1201_APIS)
                    }
                } else if (mc.nameAsString == "get" && mc.arguments.isEmpty()) {
                    val res = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (res.nameAsString != "resolve" || res.arguments.isNotEmpty()) continue
                    val sc = res.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (sc.nameAsString == "getCapability" && sc.arguments.size == 1 && sc.arguments[0].toString().endsWith("MOB_ENCHANT_CAP")) {
                        val entity = sc.scope.orElse(null) ?: continue
                        val before = mc.toString()
                        val repl = StaticJavaParser.parseExpression<Expression>("((IEnchantCap) $entity).getEnchantCap()")
                        mc.replace(repl)
                        ctx.addImport("baguchan.enchantwithmob.api.IEnchantCap")
                        ctx.record(ctx.lineOf(repl), "Migrate EnchantWithMob.MOB_ENCHANT_CAP.resolve().get() to IEnchantCap#getEnchantCap()", before, repl.toString(), RULE_ENTITY_1201_APIS)
                    }
                } else if (mc.nameAsString == "ifPresent" && mc.arguments.size == 1) {
                    val sc = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (sc.nameAsString == "getCapability" && sc.arguments.size == 1 && sc.arguments[0].toString().endsWith("MOB_ENCHANT_CAP")) {
                        val lam = mc.arguments[0] as? com.github.javaparser.ast.expr.LambdaExpr ?: continue
                        val pName = lam.parameters.singleOrNull()?.nameAsString ?: continue
                        val stmt = mc.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null) ?: continue
                        val entity = sc.scope.orElse(null) ?: continue
                        val before = stmt.toString().trim()
                        val bodyStmts = (lam.body as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.joinToString(" ") { it.toString() } ?: lam.body.toString()
                        val ifStmt = StaticJavaParser.parseStatement("if ($entity instanceof IEnchantCap) { MobEnchantCapability $pName = ((IEnchantCap) $entity).getEnchantCap(); $bodyStmts }")
                        ctx.addImport("baguchan.enchantwithmob.api.IEnchantCap")
                        ctx.addImport("baguchan.enchantwithmob.capability.MobEnchantCapability")
                        stmt.replace(ifStmt)
                        ctx.record(ctx.lineOf(ifStmt), "Migrate EnchantWithMob.MOB_ENCHANT_CAP.ifPresent to instanceof IEnchantCap", before, ifStmt.toString(), RULE_ENTITY_1201_APIS)
                    }
                }
            }
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "MOB_ENCHANT_REGISTRY" && fa.scope.toString().endsWith("MobEnchants")) {
                    val before = fa.toString()
                    val repl = StaticJavaParser.parseExpression<Expression>("MobEnchants.getRegistry().get()")
                    fa.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate MobEnchants.MOB_ENCHANT_REGISTRY to MobEnchants.getRegistry().get()", before, repl.toString(), RULE_ENTITY_1201_APIS)
                }
            }
            if ("EnchantWithMob." !in ctx.cu.toString()) {
                ctx.removeImport("baguchan.enchantwithmob.EnchantWithMob")
            }
        }
        if (!hasLivingHurtDir && hasIndicateDamage) {
            for (assign in ctx.cu.findAll(AssignExpr::class.java).toList()) {
                val target = assign.target as? FieldAccessExpr ?: continue
                if (target.nameAsString != "hurtDir") continue
                val recvType = resolveExprType(target.scope, ctx) ?: continue
                if (!isSubtypeOf(recvType, "net.minecraft.world.entity.LivingEntity", ctx)) continue
                val atanCall = assign.value.findFirst(MethodCallExpr::class.java) { it.nameAsString == "atan2" && it.arguments.size == 2 }.orElse(null) ?: continue
                val before = assign.toString()
                val zArg = atanCall.arguments[0].clone()
                val xArg = atanCall.arguments[1].clone()
                val call = MethodCallExpr(target.scope.clone(), "indicateDamage", NodeList.nodeList(xArg, zArg))
                assign.replace(call)
                ctx.record(ctx.lineOf(call), "Migrate LivingEntity#hurtDir = atan2(...) to indicateDamage(x, z)", before, call.toString(), RULE_ENTITY_1201_APIS)
            }
        }
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val mName = mc.nameAsString
            if (mName == "getSourceMob" && mc.arguments.isEmpty() && !hasExplosionGetSourceMob && hasExplosionGetIndirectSource) {
                val rType = resolveExprType(scope, ctx)
                if (rType == null || isSubtypeOf(rType, "net.minecraft.world.level.Explosion", ctx)) {
                    val before = mc.toString()
                    mc.setName("getIndirectSourceEntity")
                    ctx.record(ctx.lineOf(mc), "Migrate Explosion#getSourceMob() to getIndirectSourceEntity()", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "consumer" && mc.arguments.size == 1) {
                val rType = resolveExprType(scope, ctx)
                if (rType?.contains("SimpleChannel") == true || scope.toString().contains("messageBuilder(")) {
                    val before = mc.toString()
                    mc.setName("consumerMainThread")
                    ctx.record(ctx.lineOf(mc), "Migrate SimpleChannel.MessageBuilder#consumer to consumerMainThread", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "getSlot" && mc.arguments.isEmpty() && !hasArmorGetSlot && hasArmorGetEquipmentSlot) {
                val rType = resolveExprType(scope, ctx)
                if (rType != null && isSubtypeOf(rType, "net.minecraft.world.item.ArmorItem", ctx)) {
                    val before = mc.toString()
                    mc.setName("getEquipmentSlot")
                    ctx.record(ctx.lineOf(mc), "Migrate ArmorItem#getSlot() to getEquipmentSlot()", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "calculateEntityAnimation" && mc.arguments.size == 2 && !hasCalcEntityAnim2 && hasCalcEntityAnim1) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.world.entity.LivingEntity", ctx)) {
                    val before = mc.toString()
                    mc.remove(mc.arguments[0])
                    ctx.record(ctx.lineOf(mc), "Migrate 2-arg LivingEntity#calculateEntityAnimation(self, b) to 1-arg calculateEntityAnimation(b)", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "setVariant" && mc.arguments.size == 1 && !hasLlamaSetVariantInt) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.world.entity.animal.horse.Llama", ctx)) {
                    val arg0Type = resolveExprType(mc.arguments[0], ctx)
                    if (arg0Type == null || arg0Type == "int") {
                        val before = mc.toString()
                        val arg0 = mc.arguments[0].clone()
                        ctx.addImport("net.minecraft.world.entity.animal.horse.Llama")
                        mc.setArgument(0, StaticJavaParser.parseExpression("Llama.Variant.byId($arg0)"))
                        ctx.record(ctx.lineOf(mc), "Migrate Llama#setVariant(int) to Llama.Variant.byId(int)", before, mc.toString(), RULE_ENTITY_1201_APIS)
                    }
                }
            } else if (mName == "offset" && mc.arguments.size == 3 && !hasBlockPosOffsetDDD) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.core.BlockPos", ctx)) {
                    val anyDouble = mc.arguments.any { a ->
                        val at = resolveExprType(a, ctx)
                        at == "double" || at == "float" || a.toString().contains(".x") || a.toString().contains(".y") || a.toString().contains(".z")
                    }
                    if (anyDouble) {
                        val before = mc.toString()
                        val containing = MethodCallExpr(NameExpr("BlockPos"), "containing", NodeList.nodeList(mc.arguments[0].clone(), mc.arguments[1].clone(), mc.arguments[2].clone()))
                        mc.setArguments(NodeList.nodeList(containing))
                        ctx.addImport("net.minecraft.core.BlockPos")
                        ctx.record(ctx.lineOf(mc), "Migrate BlockPos#offset(double, double, double) to offset(BlockPos.containing(...))", before, mc.toString(), RULE_ENTITY_1201_APIS)
                    }
                }
            } else if (mName in setOf("setX", "setY", "setZ") && mc.arguments.size == 1 && !hasJomlSetX) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (rType == "org.joml.Vector3f" || rType == "com.mojang.math.Vector3f") {
                    val field = mName.removePrefix("set").lowercase()
                    val before = mc.toString()
                    val assign = AssignExpr(FieldAccessExpr(scope.clone(), field), mc.arguments[0].clone(), AssignExpr.Operator.ASSIGN)
                    mc.replace(assign)
                    ctx.record(ctx.lineOf(assign), "Migrate Vector3f#$mName(v) to JOML field assignment .$field = v", before, assign.toString(), RULE_CLASS_RENAMES)
                }
            } else if (mName == "conj" && mc.arguments.isEmpty() && !hasJomlConj && hasJomlConjugate) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (rType == "org.joml.Quaternionf" || rType == "com.mojang.math.Quaternion") {
                    val before = mc.toString()
                    mc.setName("conjugate")
                    ctx.record(ctx.lineOf(mc), "Migrate Quaternionf#conj() to JOML conjugate()", before, mc.toString(), RULE_CLASS_RENAMES)
                }
            } else if (mName == "getThrower" && mc.arguments.isEmpty() && !hasItemEntityGetThrower) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.world.entity.item.ItemEntity", ctx)) {
                    val before = mc.toString()
                    val repl = StaticJavaParser.parseExpression<Expression>("($scope.getOwner() != null ? $scope.getOwner().getUUID() : null)")
                    mc.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate deleted ItemEntity#getThrower() to getOwner().getUUID()", before, repl.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "error" && mc.arguments.size == 1 && !hasDataResultStringError) {
                val scopeStr = scope.toString()
                val isDataResult = scopeStr == "com.mojang.serialization.DataResult" ||
                    (scopeStr == "DataResult" && ctx.impMap["DataResult"] == "com.mojang.serialization.DataResult")
                if (isDataResult && mc.arguments[0] !is LambdaExpr && mc.arguments[0] !is MethodReferenceExpr) {
                    val before = mc.toString()
                    val msgExpr = mc.arguments[0].clone()
                    mc.setArgument(0, LambdaExpr(NodeList(), msgExpr))
                    ctx.record(ctx.lineOf(mc), "Migrate DFU DataResult.error(String) to error(() -> String)", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "sendSuccess" && mc.arguments.size == 2 && !hasCommandSendSuccessComponent) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.commands.CommandSourceStack", ctx) &&
                    mc.arguments[0] !is LambdaExpr && mc.arguments[0] !is MethodReferenceExpr
                ) {
                    val before = mc.toString()
                    val msgExpr = mc.arguments[0].clone()
                    mc.setArgument(0, LambdaExpr(NodeList(), msgExpr))
                    ctx.record(ctx.lineOf(mc), "Migrate CommandSourceStack#sendSuccess(Component, boolean) to Supplier<Component>", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "readWithCodec" && mc.arguments.size == 1 && !hasBufReadCodec1) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.network.FriendlyByteBuf", ctx)) {
                    val before = mc.toString()
                    ctx.addImport("net.minecraft.nbt.NbtOps")
                    mc.arguments.add(0, StaticJavaParser.parseExpression("NbtOps.INSTANCE"))
                    ctx.record(ctx.lineOf(mc), "Add NbtOps.INSTANCE to FriendlyByteBuf#readWithCodec", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "writeWithCodec" && mc.arguments.size == 2 && !hasBufWriteCodec2) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.network.FriendlyByteBuf", ctx)) {
                    val before = mc.toString()
                    ctx.addImport("net.minecraft.nbt.NbtOps")
                    mc.arguments.add(0, StaticJavaParser.parseExpression("NbtOps.INSTANCE"))
                    ctx.record(ctx.lineOf(mc), "Add NbtOps.INSTANCE to FriendlyByteBuf#writeWithCodec", before, mc.toString(), RULE_ENTITY_1201_APIS)
                }
            } else if (mName == "renderButton" && mc.arguments.size == 4 && !hasWidgetRenderButton) {
                val rType = resolveExprType(scope, ctx) ?: continue
                if (isSubtypeOf(rType, "net.minecraft.client.gui.components.AbstractWidget", ctx)) {
                    val before = mc.toString()
                    mc.setName("renderWidget")
                    ctx.record(ctx.lineOf(mc), "Migrate AbstractWidget#renderButton(...) call to renderWidget(...)", before, mc.toString(), RULE_GUI_GRAPHICS)
                }
            }
        }

        // 6. Remove deleted Button#renderToolTip(...) statement calls (1.20.1 AbstractWidget#render draws Tooltip automatically)
        if (!hasWidgetRenderToolTip) {
            for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
                val mc = stmt.expression as? MethodCallExpr ?: continue
                if (mc.nameAsString != "renderToolTip" || mc.arguments.size != 3) continue
                val scope = mc.scope.orElse(null) ?: continue
                val rType = resolveExprType(scope, ctx) ?: continue
                if (!isSubtypeOf(rType, "net.minecraft.client.gui.components.AbstractWidget", ctx)) continue
                val before = stmt.toString().trim()
                stmt.remove()
                ctx.record(ctx.lineOf(stmt), "Remove deleted 1.20.1 AbstractWidget#renderToolTip call", before, "", RULE_GUI_GRAPHICS)
            }
        }

        // 7. Recipe::getResultItem method reference -> r -> r.getResultItem(registryAccess)
        for (mr in ctx.cu.findAll(MethodReferenceExpr::class.java).toList()) {
            if (mr.identifier != "getResultItem") continue
            val scopeType = resolveTypeName(mr.scope.toString(), ctx) ?: continue
            if (!isSubtypeOf(scopeType, "net.minecraft.world.item.crafting.Recipe", ctx)) continue
            val enclosingCall = mr.findAncestor(MethodCallExpr::class.java).orElse(null) ?: continue
            val regAccess = inferRegistryAccessExpr(enclosingCall, ctx) ?: continue
            val before = mr.toString()
            val repl = LambdaExpr(
                NodeList.nodeList(Parameter(com.github.javaparser.ast.type.UnknownType(), "recipe")),
                MethodCallExpr(NameExpr("recipe"), "getResultItem", NodeList.nodeList(regAccess)),
            )
            mr.replace(repl)
            ctx.record(ctx.lineOf(repl), "Migrate Recipe::getResultItem method ref to lambda with RegistryAccess", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // 8. ShapedRecipe / ShapelessRecipe super(...) missing CraftingBookCategory (direct subclasses only)
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(ctx.cu, td)
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) }
            val isDirectShaped = hasShapedBookCat && directSuper == "net.minecraft.world.item.crafting.ShapedRecipe"
            val isDirectShapeless = hasShapelessBookCat && directSuper == "net.minecraft.world.item.crafting.ShapelessRecipe"
            if (isDirectShaped || isDirectShapeless) {
                for (ctor in td.constructors) {
                    val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null) ?: continue
                    if (superCall.isThis) continue
                    val expectedOldArgs = if (isDirectShaped) 6 else 4
                    if (superCall.arguments.size == expectedOldArgs) {
                        val before = superCall.toString().trim()
                        ctx.addImport("net.minecraft.world.item.crafting.CraftingBookCategory")
                        superCall.arguments.add(2, StaticJavaParser.parseExpression("CraftingBookCategory.MISC"))
                        ctx.record(ctx.lineOf(superCall), "Add CraftingBookCategory.MISC to ${if (isDirectShaped) "ShapedRecipe" else "ShapelessRecipe"} super(...)", before, superCall.toString().trim(), RULE_CONTAINER_AND_ITEMS)
                    }
                }
            }

            // 9. Direct Button subclass super(x, y, w, h, title, onPress[, onTooltip]) -> pass DEFAULT_NARRATION
            if (hasButtonDefaultNarration && !hasButtonInit6 && directSuper == "net.minecraft.client.gui.components.Button") {
                for (ctor in td.constructors) {
                    val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null) ?: continue
                    if (superCall.isThis) continue
                    if (superCall.arguments.size == 6) {
                        val before = superCall.toString().trim()
                        superCall.addArgument(StaticJavaParser.parseExpression("Button.DEFAULT_NARRATION"))
                        ctx.record(ctx.lineOf(superCall), "Append Button.DEFAULT_NARRATION to Button subclass super(...)", before, superCall.toString().trim(), RULE_GUI_GRAPHICS)
                    } else if (superCall.arguments.size == 7) {
                        val lastArg = superCall.arguments[6]
                        val lastStr = lastArg.toString()
                        val alreadyNarration = "DEFAULT_NARRATION" in lastStr || "CreateNarration" in lastStr
                        if (!alreadyNarration && (lastArg is LambdaExpr || lastArg is com.github.javaparser.ast.expr.ConditionalExpr)) {
                            val before = superCall.toString().trim()
                            superCall.setArgument(6, StaticJavaParser.parseExpression("Button.DEFAULT_NARRATION"))
                            ctx.record(ctx.lineOf(superCall), "Replace legacy Button OnTooltip super argument with Button.DEFAULT_NARRATION", before, superCall.toString().trim(), RULE_GUI_GRAPHICS)
                        }
                    }
                }
            }

            // 10. Remove deleted Item#fillItemCategory(CreativeModeTab, NonNullList<ItemStack>) override
            if (!hasItemAllowedIn && isSubtypeOf(fqn, "net.minecraft.world.item.Item", ctx)) {
                for (md in td.methods.toList()) {
                    if (md.nameAsString == "fillItemCategory" && md.parameters.size == 2 &&
                        md.parameters[0].type.asString().substringAfterLast('.') == "CreativeModeTab"
                    ) {
                        val before = md.declarationAsString
                        md.remove()
                        ctx.record(ctx.lineOf(td), "Remove deleted 1.20.1 Item#fillItemCategory override", before, "", Forge1192SemanticRewriters.RULE_CREATIVE_TABS)
                    }
                }
            }
        }
    }

    private const val LIVING_SET_ATTACK_TARGET_FQN = "net.minecraftforge.event.entity.living.LivingSetAttackTargetEvent"
    private const val LIVING_CHANGE_TARGET_FQN = "net.minecraftforge.event.entity.living.LivingChangeTargetEvent"

    fun rewriteLivingSetAttackTargetEvent(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        if (targetIndex.has(LIVING_SET_ATTACK_TARGET_FQN)) return
        if (!targetIndex.has(LIVING_CHANGE_TARGET_FQN)) return

        val hasDirectImport = ctx.cu.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == LIVING_SET_ATTACK_TARGET_FQN }
        val hasWildcardImport = ctx.cu.imports.any { it.isAsterisk && !it.isStatic && it.nameAsString == "net.minecraftforge.event.entity.living" }
        val shadowedLocal = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { it.nameAsString == "LivingSetAttackTargetEvent" }
        val explicitlyOtherImport = ctx.impMap["LivingSetAttackTargetEvent"]?.let { it != LIVING_SET_ATTACK_TARGET_FQN } == true
        val canResolveSimple = hasDirectImport || (hasWildcardImport && !shadowedLocal && !explicitlyOtherImport)

        fun isOldEventType(type: com.github.javaparser.ast.type.Type): Boolean {
            val ct = type as? ClassOrInterfaceType ?: return false
            return when (ct.nameWithScope) {
                LIVING_SET_ATTACK_TARGET_FQN -> true
                "LivingSetAttackTargetEvent" -> canResolveSimple
                else -> false
            }
        }

        var replacedAny = false
        for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
            val eventParam = md.parameters.firstOrNull { isOldEventType(it.type) } ?: continue
            val pName = eventParam.nameAsString
            val beforeType = eventParam.type.toString()
            val newTypeStr = if (eventParam.type.asString() == LIVING_SET_ATTACK_TARGET_FQN) LIVING_CHANGE_TARGET_FQN else "LivingChangeTargetEvent"
            eventParam.setType(newTypeStr)
            replacedAny = true
            ctx.record(ctx.lineOf(eventParam), "Migrate deleted LivingSetAttackTargetEvent to LivingChangeTargetEvent", beforeType, newTypeStr, RULE_ENTITY_1201_APIS)

            val body = md.body.orElse(null) ?: continue
            for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                val scope = call.scope.orElse(null) ?: continue
                if (call.nameAsString == "getTarget" && call.arguments.isEmpty() && scope.toString() == pName) {
                    val before = call.toString()
                    call.setName("getNewTarget")
                    ctx.record(ctx.lineOf(call), "Migrate LivingSetAttackTargetEvent#getTarget() to LivingChangeTargetEvent#getNewTarget()", before, call.toString(), RULE_ENTITY_1201_APIS)
                } else if (call.nameAsString == "setTarget" && call.arguments.size == 1 && isCastOfEventEntity(scope, pName)) {
                    val before = call.toString()
                    val repl = MethodCallExpr(NameExpr(pName), "setNewTarget", NodeList.nodeList(call.arguments[0].clone()))
                    call.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Mob#setTarget(...) inside LivingChangeTargetEvent to event.setNewTarget(...) to prevent recursion", before, repl.toString(), RULE_ENTITY_1201_APIS)
                }
            }
        }

        // Also update any remaining field/local/cast references of exact old type
        for (ct in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (!isOldEventType(ct)) continue
            val before = ct.toString()
            val newTypeStr = if (ct.nameWithScope == LIVING_SET_ATTACK_TARGET_FQN) LIVING_CHANGE_TARGET_FQN else "LivingChangeTargetEvent"
            ct.replace(StaticJavaParser.parseClassOrInterfaceType(newTypeStr))
            replacedAny = true
            ctx.record(ctx.lineOf(ct), "Migrate LivingSetAttackTargetEvent type reference to LivingChangeTargetEvent", before, newTypeStr, RULE_ENTITY_1201_APIS)
        }

        if (replacedAny && hasDirectImport) {
            ctx.removeImport(LIVING_SET_ATTACK_TARGET_FQN)
            ctx.addImport(LIVING_CHANGE_TARGET_FQN)
        }
    }

    private const val OLD_SCREEN_RENDER_COMPONENT_TOOLTIP_TARGET =
        "Lnet/minecraft/client/gui/screens/Screen;renderComponentTooltip(Lcom/mojang/blaze3d/vertex/PoseStack;Ljava/util/List;IILnet/minecraft/world/item/ItemStack;)V"
    private const val NEW_GUI_GRAPHICS_RENDER_COMPONENT_TOOLTIP_TARGET =
        "Lnet/minecraft/client/gui/GuiGraphics;renderComponentTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V"

    private const val GUI_COMPONENT_FQN = "net.minecraft.client.gui.GuiComponent"
    private const val GUI_FQN = "net.minecraft.client.gui.Gui"
    private const val ABSTRACT_SELECTION_LIST_ENTRY_FQN = "net.minecraft.client.gui.components.AbstractSelectionList\$Entry"
    private const val BUTTON_FQN = "net.minecraft.client.gui.components.Button"
    private const val BUTTON_ON_TOOLTIP_FQN = "net.minecraft.client.gui.components.Button\$OnTooltip"
    private const val TOOLTIP_ACCESSOR_FQN = "net.minecraft.client.gui.components.TooltipAccessor"
    private const val CREATIVE_SCREEN_FQN = "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen"

    fun rewriteWave4BGuiCompatAndMixins(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val compatPkg = ctx.sdkContext.compatPackage(ctx.project)
        val compatRelDir = compatPkg.replace('.', '/')

        // 1. AccessTransformer for AbstractSelectionList$Entry (became protected in 1.20.1)
        if (targetIndex.has(ABSTRACT_SELECTION_LIST_ENTRY_FQN)) {
            val refsSelectionEntry = ctx.cu.imports.any {
                val n = it.nameAsString
                n == "net.minecraft.client.gui.components.AbstractSelectionList.Entry" ||
                    n == "net.minecraft.client.gui.components.ObjectSelectionList.Entry" ||
                    n == "net.minecraft.client.gui.components.ContainerObjectSelectionList.Entry"
            } || ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).any { td ->
                td.extendedTypes.any { ext ->
                    val name = ext.nameWithScope
                    name.endsWith("AbstractSelectionList.Entry") ||
                        name.endsWith("ObjectSelectionList.Entry") ||
                        name.endsWith("ContainerObjectSelectionList.Entry") ||
                        (name == "Item" && td.findAncestor(ClassOrInterfaceDeclaration::class.java).map { p ->
                            val pfqn = typeFqn(ctx.cu, p)
                            isSubtypeOf(pfqn, "net.minecraft.client.gui.components.AbstractSelectionList", ctx)
                        }.orElse(false))
                }
            }
            if (refsSelectionEntry) {
                ctx.sdkContext.recordAtEntry(ctx.project, "public $ABSTRACT_SELECTION_LIST_ENTRY_FQN")
            }
        }

        // 2. Deleted GuiComponent base class, GUI_ICONS_LOCATION, and standalone draw calls
        val hasGuiComponent = targetIndex.has(GUI_COMPONENT_FQN)
        if (!hasGuiComponent) {
            val hasGuiIcons = targetIndex.findField(GUI_FQN, "GUI_ICONS_LOCATION") != null
            if (hasGuiIcons) {
                for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "GUI_ICONS_LOCATION") continue
                    val scopeStr = fa.scope.toString()
                    val isGuiComp = scopeStr == GUI_COMPONENT_FQN ||
                        (scopeStr == "GuiComponent" && ctx.impMap["GuiComponent"] == GUI_COMPONENT_FQN)
                    if (!isGuiComp) continue
                    val before = fa.toString()
                    ctx.addImport(GUI_FQN)
                    fa.setScope(NameExpr("Gui"))
                    ctx.sdkContext.mappings.srgField(GUI_FQN, "GUI_ICONS_LOCATION", targetIndex)?.let { srg ->
                        ctx.sdkContext.recordAtEntry(ctx.project, "public $GUI_FQN $srg")
                    }
                    ctx.record(ctx.lineOf(fa), "Migrate GuiComponent.GUI_ICONS_LOCATION to Gui.GUI_ICONS_LOCATION", before, fa.toString(), RULE_GUI_GRAPHICS)
                }
            }

            // 2b. Remove direct `extends GuiComponent` when no non-Object super.* calls remain
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val guiExt = td.extendedTypes.firstOrNull { ext ->
                    val raw = ext.nameWithScope
                    raw == GUI_COMPONENT_FQN || (raw == "GuiComponent" && ctx.impMap["GuiComponent"] == GUI_COMPONENT_FQN)
                } ?: continue
                val hasSuperCall = td.findAll(MethodCallExpr::class.java).any { mc ->
                    mc.scope.orElse(null)?.toString() == "super" &&
                        mc.nameAsString !in setOf("equals", "hashCode", "toString", "getClass", "clone", "finalize")
                }
                if (hasSuperCall) continue
                val before = guiExt.toString()
                td.extendedTypes.remove(guiExt)
                ctx.record(ctx.lineOf(td), "Remove deleted 1.20.1 extends GuiComponent superclass", before, "", RULE_GUI_GRAPHICS)
            }

            // 2c. Standalone statement calls GuiComponent.<draw>(new PoseStack(), ...) or Screen.<draw>(new PoseStack(), ...)
            //     and local PoseStack p = new PoseStack() used with Screen/GuiComponent static draw calls -> GuiGraphics + flush()
            val canWrapGuiGraphics = targetIndex.findMethodByArity("net.minecraft.client.gui.GuiGraphics", "<init>", 2).isNotEmpty() &&
                targetIndex.findMethodByArity("net.minecraft.client.gui.GuiGraphics", "flush", 0).isNotEmpty()
            if (canWrapGuiGraphics) {
                val drawMethods = setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine")
                fun isGuiOrScreenStaticScope(scopeStr: String): Boolean =
                    scopeStr == GUI_COMPONENT_FQN ||
                        (scopeStr == "GuiComponent" && ctx.impMap["GuiComponent"] == GUI_COMPONENT_FQN) ||
                        scopeStr == "net.minecraft.client.gui.screens.Screen" ||
                        (scopeStr == "Screen" && ctx.impMap["Screen"] == "net.minecraft.client.gui.screens.Screen")

                for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    if (mc.nameAsString !in drawMethods || mc.arguments.isEmpty()) continue
                    val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
                    if (!isGuiOrScreenStaticScope(scopeStr)) continue
                    val arg0 = mc.arguments[0] as? ObjectCreationExpr ?: continue
                    val arg0Type = arg0.type.nameAsString
                    if (arg0Type != "PoseStack" && arg0.type.nameWithScope != "com.mojang.blaze3d.vertex.PoseStack") continue
                    val parentBlock = stmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                    val before = stmt.toString().trim()
                    val remainingArgs = mc.arguments.drop(1).map { it.clone() }.toMutableList()
                    if (mc.nameAsString == "blit" && remainingArgs.size in setOf(6, 8, 9, 10)) {
                        val md = stmt.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val td = stmt.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        Forge1192SemanticRewriters.findPrecedingShaderTexture(parentBlock, mc, md, td, ctx)?.let { tex ->
                            remainingArgs.add(0, tex.clone())
                        }
                    }
                    ctx.addImport("net.minecraft.client.Minecraft")
                    ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                    val gfxInit = StaticJavaParser.parseStatement(
                        "GuiGraphics _mpGfx = new GuiGraphics(Minecraft.getInstance(), Minecraft.getInstance().renderBuffers().bufferSource());",
                    )
                    val drawCall = ExpressionStmt(MethodCallExpr(NameExpr("_mpGfx"), mc.nameAsString, NodeList(remainingArgs)))
                    val flushStmt = StaticJavaParser.parseStatement("_mpGfx.flush();")
                    val wrapper = com.github.javaparser.ast.stmt.BlockStmt(NodeList.nodeList(gfxInit, drawCall, flushStmt))
                    stmt.replace(wrapper)
                    ctx.record(ctx.lineOf(wrapper), "Wrap standalone $scopeStr.${mc.nameAsString}(new PoseStack(), ...) in GuiGraphics + flush()", before, wrapper.toString().trim(), RULE_GUI_GRAPHICS)
                }

                // Local PoseStack p = new PoseStack(); passed to Screen/GuiComponent static draw calls
                for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
                    val td = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    for (vd in md.findAll(VariableDeclarator::class.java).toList()) {
                        if (vd.type.asString().substringAfterLast('.') != "PoseStack") continue
                        val init = vd.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                        val initType = init.type.nameAsString
                        if (initType != "PoseStack" && init.type.nameWithScope != "com.mojang.blaze3d.vertex.PoseStack") continue
                        val varStmt = vd.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                        val enclosingBlock = varStmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                        val vName = vd.nameAsString
                        val usedWithGuiDraw = enclosingBlock.findAll(MethodCallExpr::class.java).any { call ->
                            if (call.nameAsString !in drawMethods || call.arguments.firstOrNull()?.toString() != vName) return@any false
                            val sc = call.scope.orElse(null)?.toString() ?: return@any false
                            isGuiOrScreenStaticScope(sc)
                        }
                        if (!usedWithGuiDraw) continue
                        val before = vd.toString()
                        ctx.addImport("net.minecraft.client.Minecraft")
                        ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                        vd.setType("GuiGraphics")
                        vd.setInitializer(StaticJavaParser.parseExpression("new GuiGraphics(Minecraft.getInstance(), Minecraft.getInstance().renderBuffers().bufferSource())"))
                        Forge1192SemanticRewriters.rewriteGuiGraphicsBodyCalls(enclosingBlock, vName, td, md, ctx)
                        enclosingBlock.addStatement(StaticJavaParser.parseStatement("$vName.flush();"))
                        ctx.record(ctx.lineOf(vd), "Migrate local PoseStack $vName = new PoseStack() used for GUI drawing to GuiGraphics + flush()", before, vd.toString(), RULE_GUI_GRAPHICS)
                    }
                }

                // InventoryScreen.renderEntityInInventory(x, y, scale, mx, my, entity) -> renderEntityInInventoryFollowsMouse(gfx, ...)
                val invScreenFqn = "net.minecraft.client.gui.screens.inventory.InventoryScreen"
                if (targetIndex.findMethodByArity(invScreenFqn, "renderEntityInInventory", 6).isEmpty() &&
                    targetIndex.findMethodByArity(invScreenFqn, "renderEntityInInventoryFollowsMouse", 7).isNotEmpty()
                ) {
                    for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
                        val mc = stmt.expression as? MethodCallExpr ?: continue
                        if (mc.nameAsString != "renderEntityInInventory" || mc.arguments.size != 6) continue
                        val sc = mc.scope.orElse(null)?.toString() ?: continue
                        if (sc != "InventoryScreen" && sc != invScreenFqn) continue
                        val before = stmt.toString().trim()
                        ctx.addImport("net.minecraft.client.Minecraft")
                        ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                        val gfxInit = StaticJavaParser.parseStatement(
                            "GuiGraphics _mpGfx = new GuiGraphics(Minecraft.getInstance(), Minecraft.getInstance().renderBuffers().bufferSource());",
                        )
                        val newArgs = listOf(NameExpr("_mpGfx")) + mc.arguments.map { it.clone() }
                        val newCall = ExpressionStmt(MethodCallExpr(mc.scope.get().clone(), "renderEntityInInventoryFollowsMouse", NodeList(newArgs)))
                        val flushStmt = StaticJavaParser.parseStatement("_mpGfx.flush();")
                        val wrapper = com.github.javaparser.ast.stmt.BlockStmt(NodeList.nodeList(gfxInit, newCall, flushStmt))
                        stmt.replace(wrapper)
                        ctx.record(ctx.lineOf(wrapper), "Migrate 6-arg InventoryScreen.renderEntityInInventory to renderEntityInInventoryFollowsMouse with GuiGraphics", before, wrapper.toString().trim(), RULE_GUI_GRAPHICS)
                    }
                }
            }

            // Clean up GuiComponent import ONLY after all references are gone
            if (ctx.impMap["GuiComponent"] == GUI_COMPONENT_FQN) {
                val stillUsed = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "GuiComponent" } ||
                    ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().endsWith("GuiComponent") } ||
                    ctx.cu.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString()?.endsWith("GuiComponent") == true }
                if (!stillUsed) {
                    ctx.removeImport(GUI_COMPONENT_FQN)
                }
            }
        }

        // 3. Deleted Button.OnTooltip / Button.NO_TOOLTIP -> per-mod <compatPkg>.LegacyButtonOnTooltip
        if (!targetIndex.has(BUTTON_ON_TOOLTIP_FQN) && targetIndex.has(BUTTON_FQN)) {
            rewriteLegacyButtonOnTooltip(ctx, compatPkg, compatRelDir)
        }

        // 4. Deleted TooltipAccessor -> per-mod <compatPkg>.LegacyTooltipAccessor
        if (!targetIndex.has(TOOLTIP_ACCESSOR_FQN)) {
            rewriteLegacyTooltipAccessor(ctx, compatPkg, compatRelDir)
        }

        // 5. Deleted CreativeModeInventoryScreen @Accessor("tabPage") mixin
        if (targetIndex.findField(CREATIVE_SCREEN_FQN, "tabPage") == null &&
            targetIndex.findField(CREATIVE_SCREEN_FQN, "pages") != null
        ) {
            pruneCreativeTabPageAccessor(ctx)
        }

        // 6. CycleButton.Builder#withTooltip(value -> listOfFormattedCharSequences) -> LegacyTooltipUtil.fromLines(...)
        if (targetIndex.has("net.minecraft.client.gui.components.Tooltip")) {
            rewriteCycleButtonTooltipLines(ctx, compatPkg, compatRelDir)
        }

        // 7. Deleted LivingSpawnEvent.{CheckSpawn,SpecialSpawn} -> MobSpawnEvent.{PositionCheck,FinalizeSpawn}
        rewriteLivingSpawnEvents(ctx)

        // 8. Deleted net.minecraft.world.item.Wearable -> net.minecraft.world.item.Equipable
        rewriteWearableToEquipable(ctx)
    }

    private const val LIVING_SPAWN_EVENT_FQN = "net.minecraftforge.event.entity.living.LivingSpawnEvent"
    private const val MOB_SPAWN_EVENT_FQN = "net.minecraftforge.event.entity.living.MobSpawnEvent"
    private const val WEARABLE_FQN = "net.minecraft.world.item.Wearable"
    private const val EQUIPABLE_FQN = "net.minecraft.world.item.Equipable"

    private fun rewriteLivingSpawnEvents(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        if (targetIndex.has(LIVING_SPAWN_EVENT_FQN)) return
        if (!targetIndex.has("$MOB_SPAWN_EVENT_FQN\$PositionCheck") ||
            !targetIndex.has("$MOB_SPAWN_EVENT_FQN\$FinalizeSpawn")
        ) {
            return
        }
        val hasImport = ctx.cu.imports.any { !it.isStatic && it.nameAsString == LIVING_SPAWN_EVENT_FQN }
        if (!hasImport && LIVING_SPAWN_EVENT_FQN !in ctx.cu.toString()) return

        var replacedAny = false
        val mappedParams = linkedMapOf<String, String>()
        for (ct in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val raw = ct.nameWithScope
            val targetName = when (raw) {
                "LivingSpawnEvent.CheckSpawn", "$LIVING_SPAWN_EVENT_FQN.CheckSpawn" ->
                    if (raw.startsWith("net.")) "$MOB_SPAWN_EVENT_FQN.PositionCheck" else "MobSpawnEvent.PositionCheck"
                "LivingSpawnEvent.SpecialSpawn", "$LIVING_SPAWN_EVENT_FQN.SpecialSpawn" ->
                    if (raw.startsWith("net.")) "$MOB_SPAWN_EVENT_FQN.FinalizeSpawn" else "MobSpawnEvent.FinalizeSpawn"
                else -> null
            } ?: continue
            val before = ct.toString()
            ct.replace(StaticJavaParser.parseClassOrInterfaceType(targetName))
            replacedAny = true
            (ct.parentNode.orElse(null) as? Parameter)?.let { p ->
                mappedParams[p.nameAsString] = targetName
            }
            ctx.record(ctx.lineOf(ct), "Migrate deleted $raw to $targetName", before, targetName, RULE_ENTITY_1201_APIS)
        }
        for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
            for (p in md.parameters) {
                val pType = p.type.asString()
                val isPosCheck = pType.endsWith("MobSpawnEvent.PositionCheck")
                val isFinalize = pType.endsWith("MobSpawnEvent.FinalizeSpawn")
                if (!isPosCheck && !isFinalize) continue
                val body = md.body.orElse(null) ?: continue
                for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.scope.orElse(null)?.toString() != p.nameAsString) continue
                    if (call.nameAsString == "getSpawnReason" && call.arguments.isEmpty()) {
                        val before = call.toString()
                        call.setName("getSpawnType")
                        ctx.record(ctx.lineOf(call), "Migrate LivingSpawnEvent#getSpawnReason() to MobSpawnEvent#getSpawnType()", before, call.toString(), RULE_ENTITY_1201_APIS)
                    } else if (isFinalize && call.nameAsString == "setCanceled" && call.arguments.size == 1 &&
                        call.arguments[0] is BooleanLiteralExpr && (call.arguments[0] as BooleanLiteralExpr).value
                    ) {
                        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                        val block = stmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                        val idx = block.statements.indexOf(stmt)
                        if (idx >= 0 && block.statements.none { "setSpawnCancelled" in it.toString() }) {
                            block.statements.add(idx, StaticJavaParser.parseStatement("${p.nameAsString}.setSpawnCancelled(true);"))
                            ctx.record(ctx.lineOf(stmt), "Call setSpawnCancelled(true) alongside FinalizeSpawn#setCanceled(true)", stmt.toString().trim(), "${p.nameAsString}.setSpawnCancelled(true);", RULE_ENTITY_1201_APIS)
                        }
                    }
                }
            }
        }
        if (replacedAny) {
            ctx.removeImport(LIVING_SPAWN_EVENT_FQN)
            ctx.addImport(MOB_SPAWN_EVENT_FQN)
        }
    }

    private fun rewriteWearableToEquipable(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        if (targetIndex.has(WEARABLE_FQN) || !targetIndex.has(EQUIPABLE_FQN)) return
        val hasImport = ctx.cu.imports.any { !it.isStatic && it.nameAsString == WEARABLE_FQN }
        if (!hasImport && WEARABLE_FQN !in ctx.cu.toString()) return

        var replacedAny = false
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val wearableImpl = td.implementedTypes.firstOrNull {
                val raw = it.nameWithScope
                raw == WEARABLE_FQN || (raw == "Wearable" && hasImport)
            } ?: continue
            val before = wearableImpl.toString()
            wearableImpl.replace(StaticJavaParser.parseClassOrInterfaceType("Equipable"))
            replacedAny = true
            ctx.record(ctx.lineOf(td), "Migrate deleted Wearable interface to Equipable", before, "Equipable", RULE_CLASS_RENAMES)

            val hasZeroArg = td.methods.any { it.nameAsString == "getEquipmentSlot" && it.parameters.isEmpty() }
            if (!hasZeroArg) {
                val oneArg = td.methods.firstOrNull {
                    it.nameAsString == "getEquipmentSlot" && it.parameters.size == 1 &&
                        it.parameters[0].type.asString().substringAfterLast('.') == "ItemStack"
                }
                val pName = oneArg?.parameters?.firstOrNull()?.nameAsString
                val retExpr = oneArg?.body?.orElse(null)?.statements?.singleOrNull()
                    ?.let { (it as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null) }
                if (retExpr != null && (pName == null || retExpr.findAll(NameExpr::class.java).none { it.nameAsString == pName })) {
                    val added = StaticJavaParser.parseMethodDeclaration(
                        """
                        @Override
                        public EquipmentSlot getEquipmentSlot() {
                            return $retExpr;
                        }
                        """.trimIndent(),
                    )
                    ctx.addImport("net.minecraft.world.entity.EquipmentSlot")
                    td.addMember(added)
                    ctx.record(ctx.lineOf(added), "Add Equipable#getEquipmentSlot() delegating constant slot from ItemStack overload", "", added.declarationAsString, RULE_CONTAINER_AND_ITEMS)
                }
            }
        }
        if (replacedAny) {
            ctx.removeImport(WEARABLE_FQN)
            ctx.addImport(EQUIPABLE_FQN)
        }
    }

    private fun rewriteCycleButtonTooltipLines(ctx: FileRewriteContext, compatPkg: String, compatRelDir: String) {
        var used = false
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "withTooltip" || mc.arguments.size != 1) continue
            val sc = mc.scope.orElse(null) ?: continue
            if ("CycleButton" !in sc.toString()) continue
            val lam = mc.arguments[0] as? LambdaExpr ?: continue
            val exprBody = (lam.body as? ExpressionStmt)?.expression ?: continue
            val exprType = resolveExprType(exprBody, ctx) ?: continue
            val isCharSeqList = "FormattedCharSequence" in exprType ||
                exprType == "java.util.List" ||
                exprType.startsWith("java.util.List<") ||
                exprType == "List" ||
                exprType.startsWith("List<")
            if (!isCharSeqList) continue
            val before = exprBody.toString()
            val wrapped = MethodCallExpr(
                NameExpr("LegacyTooltipUtil"),
                "fromLines",
                NodeList.nodeList(exprBody.clone()),
            )
            lam.setBody(ExpressionStmt(wrapped))
            used = true
            ctx.record(ctx.lineOf(wrapped), "Wrap CycleButton.Builder#withTooltip List<FormattedCharSequence> via LegacyTooltipUtil.fromLines(...)", before, wrapped.toString(), RULE_GUI_GRAPHICS)
        }
        if (used) {
            ctx.addImport("$compatPkg.LegacyTooltipUtil")
            ctx.sdkContext.recordGeneratedJava(
                ctx.project,
                Forge1192SdkContext.JavaEmission(
                    relPath = "$compatRelDir/LegacyTooltipUtil.java",
                    javaSource = """
                        package $compatPkg;

                        import net.minecraft.client.gui.components.Tooltip;
                        import net.minecraft.network.chat.Component;
                        import net.minecraft.network.chat.MutableComponent;
                        import net.minecraft.util.FormattedCharSequence;
                        import java.util.List;

                        public final class LegacyTooltipUtil {
                            private LegacyTooltipUtil() {}

                            public static Tooltip fromLines(List<FormattedCharSequence> lines) {
                                if (lines == null || lines.isEmpty()) return null;
                                MutableComponent full = Component.empty();
                                for (int i = 0; i < lines.size(); i++) {
                                    if (i > 0) full.append(Component.literal("\n"));
                                    lines.get(i).accept((idx, style, codePoint) -> {
                                        full.append(Component.literal(new String(Character.toChars(codePoint))).withStyle(style));
                                        return true;
                                    });
                                }
                                return Tooltip.create(full);
                            }
                        }
                    """.trimIndent() + "\n",
                    description = "Emit per-mod LegacyTooltipUtil converting List<FormattedCharSequence> to 1.20.1 Tooltip",
                ),
            )
        }
    }

    private fun rewriteLegacyButtonOnTooltip(ctx: FileRewriteContext, compatPkg: String, compatRelDir: String) {
        val compatFqn = "$compatPkg.LegacyButtonOnTooltip"
        var usedCompat = false
        val hasButtonStaticNoTooltip = ctx.cu.imports.any {
            it.isStatic && it.nameAsString == "$BUTTON_FQN.NO_TOOLTIP"
        }
        val hasOnTooltipImport = ctx.cu.imports.any {
            !it.isStatic && (it.nameAsString == "$BUTTON_FQN.OnTooltip" || it.nameAsString == BUTTON_ON_TOOLTIP_FQN)
        }

        fun isInButtonSubclass(node: com.github.javaparser.ast.Node): Boolean {
            val td = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
            return isSubtypeOf(typeFqn(ctx.cu, td), BUTTON_FQN, ctx)
        }

        fun isOnTooltipType(ct: ClassOrInterfaceType): Boolean {
            val raw = ct.nameWithScope
            return raw == "$BUTTON_FQN.OnTooltip" ||
                raw == "Button.OnTooltip" ||
                (raw == "OnTooltip" && (hasOnTooltipImport || isInButtonSubclass(ct)))
        }

        // 3a. Replace type references Button.OnTooltip / OnTooltip -> LegacyButtonOnTooltip
        for (ct in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (!isOnTooltipType(ct)) continue
            val before = ct.toString()
            ct.replace(StaticJavaParser.parseClassOrInterfaceType("LegacyButtonOnTooltip"))
            usedCompat = true
            ctx.record(ctx.lineOf(ct), "Migrate deleted Button.OnTooltip to LegacyButtonOnTooltip", before, "LegacyButtonOnTooltip", RULE_GUI_GRAPHICS)
        }

        // 3b. Replace Button.NO_TOOLTIP and unqualified NO_TOOLTIP inside Button subclasses
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "NO_TOOLTIP") continue
            val sc = fa.scope.toString()
            if (sc != "Button" && sc != BUTTON_FQN) continue
            val before = fa.toString()
            val repl = FieldAccessExpr(NameExpr("LegacyButtonOnTooltip"), "NO_TOOLTIP")
            fa.replace(repl)
            usedCompat = true
            ctx.record(ctx.lineOf(repl), "Migrate deleted Button.NO_TOOLTIP to LegacyButtonOnTooltip.NO_TOOLTIP", before, repl.toString(), RULE_GUI_GRAPHICS)
        }
        for (ne in ctx.cu.findAll(NameExpr::class.java).toList()) {
            if (ne.nameAsString != "NO_TOOLTIP") continue
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.nameAsString == "NO_TOOLTIP") continue
            if (!hasButtonStaticNoTooltip && !isInButtonSubclass(ne)) continue
            val before = ne.toString()
            val repl = FieldAccessExpr(NameExpr("LegacyButtonOnTooltip"), "NO_TOOLTIP")
            ne.replace(repl)
            usedCompat = true
            ctx.record(ctx.lineOf(repl), "Migrate unqualified NO_TOOLTIP to LegacyButtonOnTooltip.NO_TOOLTIP", before, repl.toString(), RULE_GUI_GRAPHICS)
        }

        // 3c. Rewrite lambdas returned by methods returning LegacyButtonOnTooltip (e.g. createButtonTooltip)
        //     OR passed inline as a 4-arg lambda to a Button subclass constructor
        for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
            if (md.type.asString().substringAfterLast('.') != "LegacyButtonOnTooltip") continue
            val td = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            for (ret in md.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                val lam = ret.expression.orElse(null) as? LambdaExpr ?: continue
                if (lam.parameters.size != 4) continue
                val gfxParam = lam.parameters[1].nameAsString
                val bodyBlock = when (val b = lam.body) {
                    is com.github.javaparser.ast.stmt.BlockStmt -> b
                    else -> {
                        val nb = com.github.javaparser.ast.stmt.BlockStmt(NodeList.nodeList(b.clone()))
                        lam.setBody(nb)
                        nb
                    }
                }
                Forge1192SemanticRewriters.rewriteGuiGraphicsBodyCalls(bodyBlock, gfxParam, td, md, ctx)
            }
        }
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java)) {
            val lam = oce.arguments.lastOrNull() as? LambdaExpr ?: continue
            if (lam.parameters.size != 4) continue
            val createdType = resolveTypeName(oce.type.nameWithScope, ctx) ?: continue
            if (!isSubtypeOf(createdType, BUTTON_FQN, ctx)) continue
            val td = oce.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val gfxParam = lam.parameters[1].nameAsString
            val bodyBlock = when (val b = lam.body) {
                is com.github.javaparser.ast.stmt.BlockStmt -> b
                else -> {
                    val nb = com.github.javaparser.ast.stmt.BlockStmt(NodeList.nodeList(b.clone()))
                    lam.setBody(nb)
                    nb
                }
            }
            Forge1192SemanticRewriters.rewriteGuiGraphicsBodyCalls(bodyBlock, gfxParam, td, null, ctx)
        }

        // 3d. Direct Button subclasses passing LegacyButtonOnTooltip / NO_TOOLTIP as arg 6 of super(...)
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) }
            if (directSuper != BUTTON_FQN) continue
            var needsTooltipField = false
            for (ctor in td.constructors) {
                val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null) ?: continue
                if (superCall.isThis || superCall.arguments.size != 7) continue
                val arg6 = superCall.arguments[6]
                val arg6Str = arg6.toString()
                if ("DEFAULT_NARRATION" in arg6Str || "CreateNarration" in arg6Str) continue
                if (arg6Str == "LegacyButtonOnTooltip.NO_TOOLTIP") {
                    val before = superCall.toString().trim()
                    superCall.setArgument(6, StaticJavaParser.parseExpression("Button.DEFAULT_NARRATION"))
                    ctx.record(ctx.lineOf(superCall), "Replace LegacyButtonOnTooltip.NO_TOOLTIP super argument with Button.DEFAULT_NARRATION", before, superCall.toString().trim(), RULE_GUI_GRAPHICS)
                    continue
                }
                val isTooltipParam = arg6 is NameExpr && ctor.parameters.any { p ->
                    p.nameAsString == arg6.nameAsString && p.type.asString().substringAfterLast('.') == "LegacyButtonOnTooltip"
                }
                if (isTooltipParam || "LegacyButtonOnTooltip" in arg6Str) {
                    val before = superCall.toString().trim()
                    val tooltipExpr = arg6.clone()
                    superCall.setArgument(6, StaticJavaParser.parseExpression("Button.DEFAULT_NARRATION"))
                    ctor.body.addStatement(StaticJavaParser.parseStatement("this.modporterLegacyOnTooltip = $tooltipExpr;"))
                    needsTooltipField = true
                    usedCompat = true
                    ctx.record(ctx.lineOf(superCall), "Wire legacy Button tooltip parameter through modporterLegacyOnTooltip field", before, superCall.toString().trim(), RULE_GUI_GRAPHICS)
                }
            }
            if (needsTooltipField) {
                if (td.fields.none { f -> f.variables.any { it.nameAsString == "modporterLegacyOnTooltip" } }) {
                    val fd = td.addField("LegacyButtonOnTooltip", "modporterLegacyOnTooltip", Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL)
                    // Ensure field is valid in all constructors that chain via `this(...)` — drop final if another ctor skips it
                    val ctorsAssigning = td.constructors.count { c -> "modporterLegacyOnTooltip" in c.body.toString() }
                    val ctorsDelegatingThis = td.constructors.count { c ->
                        c.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).map { it.isThis }.orElse(false)
                    }
                    if (ctorsAssigning + ctorsDelegatingThis < td.constructors.size) {
                        fd.removeModifier(Modifier.Keyword.FINAL)
                    }
                }
                val renderMd = td.methods.firstOrNull {
                    it.nameAsString == "renderWidget" && it.parameters.size == 4
                }
                if (renderMd != null) {
                    val gfxName = renderMd.parameters[0].nameAsString
                    val mxName = renderMd.parameters[1].nameAsString
                    val myName = renderMd.parameters[2].nameAsString
                    renderMd.body.ifPresent { body ->
                        if ("modporterLegacyOnTooltip" !in body.toString()) {
                            body.addStatement(
                                StaticJavaParser.parseStatement(
                                    "if (this.isHoveredOrFocused() && this.modporterLegacyOnTooltip != null) { this.modporterLegacyOnTooltip.onTooltip(this, $gfxName, $mxName, $myName); }",
                                ),
                            )
                        }
                    }
                } else {
                    ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                    val added = StaticJavaParser.parseMethodDeclaration(
                        """
                        @Override
                        public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
                            super.renderWidget(guiGraphics, mouseX, mouseY, partialTick);
                            if (this.isHoveredOrFocused() && this.modporterLegacyOnTooltip != null) {
                                this.modporterLegacyOnTooltip.onTooltip(this, guiGraphics, mouseX, mouseY);
                            }
                        }
                        """.trimIndent(),
                    )
                    td.addMember(added)
                }
            }
        }

        if (usedCompat) {
            ctx.removeImport("$BUTTON_FQN.OnTooltip")
            ctx.removeImport("$BUTTON_FQN.NO_TOOLTIP")
            ctx.addImport(compatFqn)
            ctx.sdkContext.recordGeneratedJava(
                ctx.project,
                Forge1192SdkContext.JavaEmission(
                    relPath = "$compatRelDir/LegacyButtonOnTooltip.java",
                    javaSource = """
                        package $compatPkg;

                        import net.minecraft.client.gui.GuiGraphics;
                        import net.minecraft.client.gui.components.Button;

                        @FunctionalInterface
                        public interface LegacyButtonOnTooltip {
                            LegacyButtonOnTooltip NO_TOOLTIP = (button, guiGraphics, mouseX, mouseY) -> {};

                            void onTooltip(Button button, GuiGraphics guiGraphics, int mouseX, int mouseY);
                        }
                    """.trimIndent() + "\n",
                    description = "Emit per-mod LegacyButtonOnTooltip compat interface replacing deleted Button.OnTooltip",
                ),
            )
        }
    }

    private fun rewriteLegacyTooltipAccessor(ctx: FileRewriteContext, compatPkg: String, compatRelDir: String) {
        val compatFqn = "$compatPkg.LegacyTooltipAccessor"
        val hasImport = ctx.cu.imports.any { !it.isStatic && it.nameAsString == TOOLTIP_ACCESSOR_FQN }
        if (!hasImport && TOOLTIP_ACCESSOR_FQN !in ctx.cu.toString()) return

        var used = false
        for (pat in ctx.cu.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java)) {
            val raw = pat.type.asString()
            if (raw == TOOLTIP_ACCESSOR_FQN || (raw == "TooltipAccessor" && hasImport)) {
                val before = pat.type.toString()
                pat.setType(StaticJavaParser.parseClassOrInterfaceType("LegacyTooltipAccessor"))
                used = true
                ctx.record(ctx.lineOf(pat), "Migrate deleted TooltipAccessor pattern type to LegacyTooltipAccessor", before, "LegacyTooltipAccessor", RULE_GUI_GRAPHICS)
            }
        }
        for (ct in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val raw = ct.nameWithScope
            if (raw == TOOLTIP_ACCESSOR_FQN || (raw == "TooltipAccessor" && hasImport)) {
                val before = ct.toString()
                ct.replace(StaticJavaParser.parseClassOrInterfaceType("LegacyTooltipAccessor"))
                used = true
                ctx.record(ctx.lineOf(ct), "Migrate deleted TooltipAccessor to LegacyTooltipAccessor", before, "LegacyTooltipAccessor", RULE_GUI_GRAPHICS)
            }
        }

        // Rename List<FormattedCharSequence> getTooltip() in classes implementing LegacyTooltipAccessor
        val accessorVarNames = mutableSetOf<String>()
        for (pat in ctx.cu.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java)) {
            if (pat.type.asString().substringAfterLast('.') == "LegacyTooltipAccessor") {
                accessorVarNames += pat.nameAsString
            }
        }
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val implementsLegacy = td.implementedTypes.any { it.nameWithScope.substringAfterLast('.') == "LegacyTooltipAccessor" }
            if (!implementsLegacy) continue
            for (md in td.methods) {
                if (md.nameAsString == "getTooltip" && md.parameters.isEmpty() && "FormattedCharSequence" in md.type.asString()) {
                    val before = md.declarationAsString
                    md.setName("getLegacyTooltip")
                    used = true
                    ctx.record(ctx.lineOf(md), "Rename TooltipAccessor#getTooltip() to getLegacyTooltip() to avoid AbstractWidget#getTooltip() clash", before, md.declarationAsString, RULE_GUI_GRAPHICS)
                }
            }
        }

        // Rename .getTooltip() calls on LegacyTooltipAccessor receivers / pattern variables
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getTooltip" || mc.arguments.isNotEmpty()) continue
            val sc = mc.scope.orElse(null) ?: continue
            val scName = sc.toString()
            val scType = resolveExprType(sc, ctx)
            if (scName in accessorVarNames || scType?.endsWith(".LegacyTooltipAccessor") == true || scType == "LegacyTooltipAccessor") {
                val before = mc.toString()
                mc.setName("getLegacyTooltip")
                used = true
                ctx.record(ctx.lineOf(mc), "Migrate TooltipAccessor#getTooltip() call to getLegacyTooltip()", before, mc.toString(), RULE_GUI_GRAPHICS)
            }
        }

        if (used) {
            ctx.removeImport(TOOLTIP_ACCESSOR_FQN)
            ctx.addImport(compatFqn)
            ctx.sdkContext.recordGeneratedJava(
                ctx.project,
                Forge1192SdkContext.JavaEmission(
                    relPath = "$compatRelDir/LegacyTooltipAccessor.java",
                    javaSource = """
                        package $compatPkg;

                        import net.minecraft.util.FormattedCharSequence;
                        import java.util.List;

                        public interface LegacyTooltipAccessor {
                            List<FormattedCharSequence> getLegacyTooltip();
                        }
                    """.trimIndent() + "\n",
                    description = "Emit per-mod LegacyTooltipAccessor compat interface replacing deleted TooltipAccessor",
                ),
            )
        }
    }

    private fun pruneCreativeTabPageAccessor(ctx: FileRewriteContext) {
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!td.isInterface) continue
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") } ?: continue
            if ("CreativeModeInventoryScreen" !in mixinAnn.toString()) continue
            if (td.methods.isEmpty()) continue
            val allTabPageAccessors = td.methods.all { md ->
                md.annotations.any { ann ->
                    ann.nameAsString.substringAfterLast('.') == "Accessor" && "\"tabPage\"" in ann.toString()
                }
            }
            if (!allTabPageAccessors) continue
            val fqn = typeFqn(ctx.cu, td)
            mixinAnn.remove()
            for (md in td.methods) {
                md.annotations.filter { it.nameAsString.substringAfterLast('.') == "Accessor" }.forEach { it.remove() }
                if (md.isStatic) {
                    md.setBody(StaticJavaParser.parseBlock("{ return 0; }"))
                }
            }
            ctx.removeImport("org.spongepowered.asm.mixin.Mixin")
            ctx.removeImport("org.spongepowered.asm.mixin.gen.Accessor")
            ctx.sdkContext.recordPrunedMixin(ctx.project, fqn)
            ctx.record(
                ctx.lineOf(td),
                "Prune deleted CreativeModeInventoryScreen @Accessor(\"tabPage\") mixin",
                "@Mixin(CreativeModeInventoryScreen.class) $fqn",
                "public interface ${td.nameAsString} (pruned from mixins.json)",
                RULE_MIXIN_DESCRIPTORS,
            )
        }
    }

    fun rewriteWorldAndEntity1201Apis(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return

        // 1. Explosion.BlockInteraction -> Level.ExplosionInteraction for Level#explode / deleted constants
        if (targetIndex.has("net.minecraft.world.level.Level\$ExplosionInteraction") &&
            targetIndex.findMethodByArity("net.minecraft.world.level.Level", "explode", 6).all { "Level\$ExplosionInteraction" in it.params }
        ) {
            fun isInsideExplodeCall(node: com.github.javaparser.ast.Node): Boolean {
                var cur: com.github.javaparser.ast.Node? = node.parentNode.orElse(null)
                while (cur != null && cur !is com.github.javaparser.ast.stmt.Statement) {
                    if (cur is MethodCallExpr && cur.nameAsString == "explode") return true
                    cur = cur.parentNode.orElse(null)
                }
                return false
            }
            val explodeInteractionVars = ctx.cu.findAll(VariableDeclarator::class.java)
                .filter { vd ->
                    val ts = vd.type.asString()
                    (ts.endsWith("Explosion.BlockInteraction") || ts == "BlockInteraction") &&
                        ctx.cu.findAll(MethodCallExpr::class.java).any { mc ->
                            mc.nameAsString == "explode" && mc.arguments.any { it.toString() == vd.nameAsString }
                        }
                }
                .map { it.nameAsString }
                .toSet()
            for (vd in ctx.cu.findAll(VariableDeclarator::class.java).toList()) {
                if (vd.nameAsString !in explodeInteractionVars) continue
                val before = vd.toString()
                ctx.addImport("net.minecraft.world.level.Level")
                vd.setType("Level.ExplosionInteraction")
                ctx.record(ctx.lineOf(vd), "Migrate Explosion.BlockInteraction local variable passed to explode() to Level.ExplosionInteraction", before, vd.toString(), RULE_ENTITY_1201_APIS)
            }
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                val sc = fa.scope.toString()
                if (!sc.endsWith("Explosion.BlockInteraction") && sc != "BlockInteraction") continue
                if (sc == "BlockInteraction" && ctx.impMap["BlockInteraction"]?.endsWith("Explosion.BlockInteraction") != true &&
                    ctx.impMap["Explosion"] != "net.minecraft.world.level.Explosion"
                ) {
                    continue
                }
                val oldEnumRemoved = !targetIndex.has("net.minecraft.world.level.Explosion\$BlockInteraction")
                val usedInExplodeVar = fa.findAncestor(VariableDeclarator::class.java)
                    .map { it.nameAsString in explodeInteractionVars }.orElse(false)
                val shouldConvertToLevel = oldEnumRemoved || isInsideExplodeCall(fa) || usedInExplodeVar
                if (!shouldConvertToLevel) {
                    val renamedOnOld = when (fa.nameAsString) {
                        "NONE" -> if (targetIndex.findField("net.minecraft.world.level.Explosion\$BlockInteraction", "NONE") == null &&
                            targetIndex.findField("net.minecraft.world.level.Explosion\$BlockInteraction", "KEEP") != null
                        ) "KEEP" else null
                        "BREAK" -> if (targetIndex.findField("net.minecraft.world.level.Explosion\$BlockInteraction", "BREAK") == null &&
                            targetIndex.findField("net.minecraft.world.level.Explosion\$BlockInteraction", "DESTROY") != null
                        ) "DESTROY" else null
                        else -> null
                    }
                    if (renamedOnOld != null) {
                        val before = fa.toString()
                        fa.setName(renamedOnOld)
                        ctx.record(ctx.lineOf(fa), "Migrate deleted Explosion.BlockInteraction constant to $renamedOnOld", before, fa.toString(), RULE_ENTITY_1201_APIS)
                    }
                    continue
                }
                val mapped = when (fa.nameAsString) {
                    "DESTROY", "BREAK" -> "BLOCK"
                    "NONE", "KEEP" -> "NONE"
                    else -> continue
                }
                val before = fa.toString()
                ctx.addImport("net.minecraft.world.level.Level")
                val repl = StaticJavaParser.parseExpression<Expression>("Level.ExplosionInteraction.$mapped")
                fa.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate Explosion.BlockInteraction.${fa.nameAsString} to Level.ExplosionInteraction.$mapped", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 2. Font#drawInBatch(..., boolean seeThrough, int bgColor, int light) -> Font.DisplayMode
        if (targetIndex.has("net.minecraft.client.gui.Font\$DisplayMode") &&
            targetIndex.findMethodByArity("net.minecraft.client.gui.Font", "drawInBatch", 10).none {
                it.params.endsWith("ZII)")
            }
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "drawInBatch" || mc.arguments.size != 10) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scType = resolveExprType(sc, ctx)
                val isFont = scType == "net.minecraft.client.gui.Font" || sc.toString() == "font" || sc.toString().endsWith(".font")
                if (!isFont) continue
                val arg7 = mc.arguments[7]
                val arg7Type = resolveExprType(arg7, ctx)
                val isBool = arg7 is BooleanLiteralExpr || arg7Type == "boolean"
                if (!isBool) continue
                val before = arg7.toString()
                ctx.addImport("net.minecraft.client.gui.Font")
                val repl = when (arg7) {
                    is BooleanLiteralExpr -> StaticJavaParser.parseExpression<Expression>(
                        if (arg7.value) "Font.DisplayMode.SEE_THROUGH" else "Font.DisplayMode.NORMAL",
                    )
                    else -> StaticJavaParser.parseExpression<Expression>(
                        "($arg7 ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL)",
                    )
                }
                mc.setArgument(7, repl)
                ctx.record(ctx.lineOf(mc), "Migrate Font#drawInBatch boolean seeThrough arg to Font.DisplayMode", before, repl.toString(), RULE_GUI_GRAPHICS)
            }
        }

        // 3. Horse Variant.DARKBROWN -> Variant.DARK_BROWN
        val horseVariantFqn = "net.minecraft.world.entity.animal.horse.Variant"
        if (targetIndex.findField(horseVariantFqn, "DARKBROWN") == null &&
            targetIndex.findField(horseVariantFqn, "DARK_BROWN") != null
        ) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "DARKBROWN") continue
                val sc = fa.scope.toString()
                if (sc == horseVariantFqn || (sc == "Variant" && ctx.impMap["Variant"] == horseVariantFqn)) {
                    val before = fa.toString()
                    fa.setName("DARK_BROWN")
                    ctx.record(ctx.lineOf(fa), "Migrate horse Variant.DARKBROWN to Variant.DARK_BROWN", before, fa.toString(), RULE_CLASS_RENAMES)
                }
            }
        }

        // 4. BlockPathTypes.DAMAGE_CACTUS / DANGER_CACTUS -> DAMAGE_OTHER / DANGER_OTHER
        val bptFqn = "net.minecraft.world.level.pathfinder.BlockPathTypes"
        if (targetIndex.findField(bptFqn, "DAMAGE_CACTUS") == null &&
            targetIndex.findField(bptFqn, "DAMAGE_OTHER") != null
        ) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                val mapped = when (fa.nameAsString) {
                    "DAMAGE_CACTUS" -> "DAMAGE_OTHER"
                    "DANGER_CACTUS" -> "DANGER_OTHER"
                    else -> continue
                }
                val sc = fa.scope.toString()
                if (sc == bptFqn || (sc == "BlockPathTypes" && ctx.impMap["BlockPathTypes"] == bptFqn)) {
                    val before = fa.toString()
                    fa.setName(mapped)
                    ctx.record(ctx.lineOf(fa), "Migrate deleted BlockPathTypes.${fa.nameAsString} to $mapped", before, fa.toString(), RULE_ENTITY_1201_APIS)
                }
            }
        }

        // 5. Mth.lerp(pt, e.animationSpeedOld, e.animationSpeed | e.walkAnimation.speed()) -> e.walkAnimation.speed(pt)
        if (targetIndex.has("net.minecraft.world.entity.WalkAnimationState")) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "lerp" || mc.arguments.size != 3) continue
                val sc = mc.scope.orElse(null)?.toString() ?: continue
                if (sc != "Mth" && sc != "net.minecraft.util.Mth") continue
                val a1 = mc.arguments[1] as? FieldAccessExpr ?: continue
                if (a1.nameAsString != "animationSpeedOld") continue
                val a1Scope = a1.scope.toString()
                val matchesNewSpeed = when (val a2 = mc.arguments[2]) {
                    is FieldAccessExpr -> a2.nameAsString == "animationSpeed" && a2.scope.toString() == a1Scope
                    is MethodCallExpr -> a2.nameAsString == "speed" && a2.arguments.isEmpty() &&
                        (a2.scope.orElse(null) as? FieldAccessExpr)?.let { fa ->
                            fa.nameAsString == "walkAnimation" && fa.scope.toString() == a1Scope
                        } == true
                    else -> false
                }
                if (matchesNewSpeed) {
                    val before = mc.toString()
                    val repl = MethodCallExpr(
                        FieldAccessExpr(a1.scope.clone(), "walkAnimation"),
                        "speed",
                        NodeList.nodeList(mc.arguments[0].clone()),
                    )
                    mc.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Mth.lerp(pt, animationSpeedOld, animationSpeed) to walkAnimation.speed(pt)", before, repl.toString(), RULE_ENTITY_1201_APIS)
                }
            }
        }

        // 6. SoundEvents.<FIELD> that became Holder.Reference<SoundEvent> -> .value()
        val soundEventsFqn = "net.minecraft.sounds.SoundEvents"
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val sc = fa.scope.toString()
            if (sc != soundEventsFqn && (sc != "SoundEvents" || ctx.impMap["SoundEvents"] != soundEventsFqn)) continue
            val fInfo = targetIndex.findField(soundEventsFqn, fa.nameAsString) ?: continue
            if (fInfo.desc != "Lnet/minecraft/core/Holder\$Reference;") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.scope.orElse(null) === fa &&
                (parent.nameAsString == "value" || parent.nameAsString == "get")
            ) {
                continue
            }
            val before = fa.toString()
            val repl = MethodCallExpr(fa.clone(), "value")
            fa.replace(repl)
            ctx.record(ctx.lineOf(repl), "Unwrap Holder.Reference SoundEvents.${fa.nameAsString} with .value()", before, repl.toString(), RULE_ENTITY_1201_APIS)
        }

        // 7. Entity#isOnGround() -> onGround() (scoped and unscoped)
        if (targetIndex.findMethodByArity("net.minecraft.world.entity.Entity", "isOnGround", 0).isEmpty() &&
            targetIndex.findMethodByArity("net.minecraft.world.entity.Entity", "onGround", 0).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "isOnGround" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null)
                val isEntityCall = if (sc != null) {
                    val scType = resolveExprType(sc, ctx)
                    scType != null && isSubtypeOf(scType, "net.minecraft.world.entity.Entity", ctx)
                } else {
                    val td = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    td != null &&
                        isSubtypeOf(typeFqn(ctx.cu, td), "net.minecraft.world.entity.Entity", ctx) &&
                        td.methods.none { it.nameAsString == "isOnGround" && it.parameters.isEmpty() }
                }
                if (!isEntityCall) continue
                val before = mc.toString()
                mc.setName("onGround")
                ctx.record(ctx.lineOf(mc), "Migrate deleted Entity#isOnGround() to onGround()", before, mc.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 8. AbstractHorse generateRandomMaxHealth/JumpStrength/Speed -> static generateMaxHealth/JumpStrength/Speed
        val horseFqn = "net.minecraft.world.entity.animal.horse.AbstractHorse"
        if (targetIndex.findMethodByArity(horseFqn, "generateRandomMaxHealth", 1).isEmpty() &&
            targetIndex.findMethodByArity(horseFqn, "generateMaxHealth", 1).isNotEmpty()
        ) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!isSubtypeOf(typeFqn(ctx.cu, td), horseFqn, ctx)) continue
                for (md in td.methods) {
                    val staticTarget = when (md.nameAsString) {
                        "generateRandomMaxHealth" -> "generateMaxHealth" to "nextInt"
                        "generateRandomJumpStrength" -> "generateJumpStrength" to "nextDouble"
                        "generateRandomSpeed" -> "generateSpeed" to "nextDouble"
                        else -> continue
                    }
                    if (md.parameters.size != 1) continue
                    md.annotations.filter { it.nameAsString == "Override" }.forEach { it.remove() }
                    md.body.ifPresent { body ->
                        for (sc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (sc.nameAsString == md.nameAsString && sc.arguments.size == 1 &&
                                sc.scope.orElse(null)?.toString() == "super"
                            ) {
                                val rExpr = sc.arguments[0]
                                val before = sc.toString()
                                val repl = StaticJavaParser.parseExpression<Expression>(
                                    "${staticTarget.first}($rExpr::${staticTarget.second})",
                                )
                                sc.replace(repl)
                                ctx.record(ctx.lineOf(repl), "Migrate super.${md.nameAsString} to AbstractHorse.${staticTarget.first}", before, repl.toString(), RULE_ENTITY_1201_APIS)
                            }
                        }
                    }
                }
            }
        }

        // 9. Strip deleted DamageSource fluent flag calls (handles chained calls via live fixpoint loop)
        val deletedDamageFlags = setOf(
            "bypassArmor", "bypassMagic", "bypassInvul", "bypassEnchantments",
            "setProjectile", "setExplosion", "setIsFire", "setMagic",
            "setScalesWithDifficulty", "setNoAggro", "setIsFall", "setThorns",
        )
            .filter { targetIndex.findMethodByArity("net.minecraft.world.damagesource.DamageSource", it, 0).isEmpty() }
            .toSet()
        if (deletedDamageFlags.isNotEmpty()) {
            while (true) {
                val mc = ctx.cu.findAll(MethodCallExpr::class.java).firstOrNull { cand ->
                    if (cand.nameAsString !in deletedDamageFlags || cand.arguments.isNotEmpty()) return@firstOrNull false
                    val sc = cand.scope.orElse(null) ?: return@firstOrNull false
                    sc.toString().contains("damageSources()") ||
                        sc.toString().contains("DamageSource") ||
                        resolveExprType(sc, ctx)?.let { isSubtypeOf(it, "net.minecraft.world.damagesource.DamageSource", ctx) } == true
                } ?: break
                val sc = mc.scope.orElse(null) ?: break
                val before = mc.toString()
                val removedName = mc.nameAsString
                val repl = sc.clone()
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Remove deleted 1.20.1 DamageSource#$removedName() call", before, repl.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
            }
        }
    }

    fun rewriteWave4F1201Apis(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return

        // 1. ProjectileUtil.getHitResult(entity, pred) -> getHitResultOnMoveVector(entity, pred)
        val projUtilFqn = "net.minecraft.world.entity.projectile.ProjectileUtil"
        if (targetIndex.findMethodByArity(projUtilFqn, "getHitResult", 2).isEmpty() &&
            targetIndex.findMethodByArity(projUtilFqn, "getHitResultOnMoveVector", 2).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getHitResult" || mc.arguments.size != 2) continue
                val sc = mc.scope.orElse(null)?.toString() ?: continue
                if (sc != projUtilFqn && (sc != "ProjectileUtil" || ctx.impMap["ProjectileUtil"] != projUtilFqn)) continue
                val before = mc.toString()
                mc.setName("getHitResultOnMoveVector")
                ctx.record(ctx.lineOf(mc), "Migrate ProjectileUtil.getHitResult(entity, predicate) to getHitResultOnMoveVector", before, mc.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 2. EntityType#create(ServerLevel, CompoundTag, null, null, BlockPos, MobSpawnType, boolean, boolean) -> 7-arg
        val entityTypeFqn = "net.minecraft.world.entity.EntityType"
        if (targetIndex.findMethodByArity(entityTypeFqn, "create", 8).isEmpty() &&
            targetIndex.findMethodByArity(entityTypeFqn, "create", 7).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "create" || mc.arguments.size != 8) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scType = resolveExprType(sc, ctx)
                val isEntityType = (scType != null && isSubtypeOf(scType, entityTypeFqn, ctx)) ||
                    sc.toString().startsWith("EntityType.")
                if (!isEntityType) continue
                // Fail-closed if customName or player is non-null
                if (!mc.arguments[2].isNullLiteralExpr || !mc.arguments[3].isNullLiteralExpr) continue
                val before = mc.toString()
                mc.arguments.removeAt(2)
                ctx.record(ctx.lineOf(mc), "Migrate 8-arg EntityType#create(..., null, null, ...) to 7-arg create(..., null, ...)", before, mc.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 3. LocalPlayer#isRidingJumpable() -> jumpableVehicle() != null
        val localPlayerFqn = "net.minecraft.client.player.LocalPlayer"
        if (targetIndex.findMethodByArity(localPlayerFqn, "isRidingJumpable", 0).isEmpty() &&
            targetIndex.findMethodByArity(localPlayerFqn, "jumpableVehicle", 0).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "isRidingJumpable" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null)
                val isLocalPlayer = if (sc != null) {
                    val scType = resolveExprType(sc, ctx)
                    (scType != null && isSubtypeOf(scType, localPlayerFqn, ctx)) || sc.toString().endsWith(".player")
                } else {
                    val td = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    td != null && isSubtypeOf(typeFqn(ctx.cu, td), localPlayerFqn, ctx)
                }
                if (!isLocalPlayer) continue
                val before = mc.toString()
                val callStr = if (sc != null) "$sc.jumpableVehicle() != null" else "jumpableVehicle() != null"
                val repl = StaticJavaParser.parseExpression<Expression>("($callStr)")
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate LocalPlayer#isRidingJumpable() to jumpableVehicle() != null", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 4. RegisterParticleProvidersEvent#register(type, provider) -> registerSpecial / registerSpriteSet / registerSprite
        val regPartEventFqn = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
        if (targetIndex.findMethodByArity(regPartEventFqn, "register", 2).isEmpty() &&
            targetIndex.findMethodByArity(regPartEventFqn, "registerSpecial", 2).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolveExprType(sc, ctx) != regPartEventFqn) continue
                val prov = mc.arguments[1]
                val targetName = when {
                    prov is LambdaExpr || prov is MethodReferenceExpr -> "registerSpriteSet"
                    else -> {
                        val provType = resolveExprType(prov, ctx)
                            ?: (prov as? ObjectCreationExpr)?.let { resolveTypeName(it.type.nameWithScope, ctx) }
                        when {
                            provType != null && isSubtypeOf(provType, "net.minecraft.client.particle.ParticleEngine\$SpriteParticleRegistration", ctx) -> "registerSpriteSet"
                            provType != null && isSubtypeOf(provType, "net.minecraft.client.particle.ParticleProvider\$Sprite", ctx) -> "registerSprite"
                            provType != null && isSubtypeOf(provType, "net.minecraft.client.particle.ParticleProvider", ctx) -> "registerSpecial"
                            else -> null
                        }
                    }
                } ?: continue
                val before = mc.toString()
                mc.setName(targetName)
                ctx.record(ctx.lineOf(mc), "Migrate RegisterParticleProvidersEvent#register to $targetName", before, mc.toString(), RULE_RENDER_AND_SPRITES)
            }
        }

        // 5. Remaining Font#draw / Font#drawShadow(PoseStack, ...) outside GuiGraphics -> LegacyFontUtil
        val fontFqn = "net.minecraft.client.gui.Font"
        if (targetIndex.findMethodByArity(fontFqn, "drawShadow", 5).isEmpty() &&
            targetIndex.findMethodByArity(fontFqn, "drawInBatch", 10).isNotEmpty()
        ) {
            val compatPkg = ctx.sdkContext.compatPackage(ctx.project)
            val compatRelDir = compatPkg.replace('.', '/')
            var usedFontUtil = false
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if ((mc.nameAsString != "draw" && mc.nameAsString != "drawShadow") || mc.arguments.size != 5) continue
                val sc = mc.scope.orElse(null) ?: continue
                val isFont = resolveExprType(sc, ctx) == fontFqn || sc.toString() == "font" || sc.toString().endsWith(".font") || sc.toString().endsWith(".fontRenderer")
                if (!isFont) continue
                val psArg = mc.arguments[0]
                val psType = resolveExprType(psArg, ctx)
                val isPoseStack = psType == "com.mojang.blaze3d.vertex.PoseStack" || psArg.toString().endsWith(".poseStack") || psArg.toString() == "poseStack"
                if (!isPoseStack) continue
                val shadow = mc.nameAsString == "drawShadow"
                val before = mc.toString()
                val repl = StaticJavaParser.parseExpression<Expression>(
                    "LegacyFontUtil.draw($sc, $psArg, ${mc.arguments[1]}, ${mc.arguments[2]}, ${mc.arguments[3]}, ${mc.arguments[4]}, $shadow)",
                )
                mc.replace(repl)
                usedFontUtil = true
                ctx.record(ctx.lineOf(repl), "Route remaining Font#${mc.nameAsString}(PoseStack, ...) through LegacyFontUtil.draw(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
            }
            if (usedFontUtil) {
                ctx.addImport("$compatPkg.LegacyFontUtil")
                ctx.sdkContext.recordGeneratedJava(
                    ctx.project,
                    Forge1192SdkContext.JavaEmission(
                        relPath = "$compatRelDir/LegacyFontUtil.java",
                        javaSource = """
                            package $compatPkg;

                            import com.mojang.blaze3d.vertex.PoseStack;
                            import net.minecraft.client.Minecraft;
                            import net.minecraft.client.gui.Font;
                            import net.minecraft.client.renderer.MultiBufferSource;
                            import net.minecraft.network.chat.Component;
                            import net.minecraft.util.FormattedCharSequence;

                            public final class LegacyFontUtil {
                                private LegacyFontUtil() {}

                                public static int draw(Font font, PoseStack poseStack, String text, float x, float y, int color, boolean dropShadow) {
                                    MultiBufferSource.BufferSource buf = Minecraft.getInstance().renderBuffers().bufferSource();
                                    int r = font.drawInBatch(text, x, y, color, dropShadow, poseStack.last().pose(), buf, Font.DisplayMode.NORMAL, 0, 15728880);
                                    buf.endBatch();
                                    return r;
                                }

                                public static int draw(Font font, PoseStack poseStack, Component text, float x, float y, int color, boolean dropShadow) {
                                    MultiBufferSource.BufferSource buf = Minecraft.getInstance().renderBuffers().bufferSource();
                                    int r = font.drawInBatch(text, x, y, color, dropShadow, poseStack.last().pose(), buf, Font.DisplayMode.NORMAL, 0, 15728880);
                                    buf.endBatch();
                                    return r;
                                }

                                public static int draw(Font font, PoseStack poseStack, FormattedCharSequence text, float x, float y, int color, boolean dropShadow) {
                                    MultiBufferSource.BufferSource buf = Minecraft.getInstance().renderBuffers().bufferSource();
                                    int r = font.drawInBatch(text, x, y, color, dropShadow, poseStack.last().pose(), buf, Font.DisplayMode.NORMAL, 0, 15728880);
                                    buf.endBatch();
                                    return r;
                                }
                            }
                        """.trimIndent() + "\n",
                        description = "Emit per-mod LegacyFontUtil bridging Font.draw/drawShadow(PoseStack) to Font.drawInBatch",
                    ),
                )
            }
        }

        // 6. Removed Mob#canCutCorner(BlockPathTypes) @Override
        if (targetIndex.findMethodByArity("net.minecraft.world.entity.Mob", "canCutCorner", 1).isEmpty()) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!isSubtypeOf(typeFqn(ctx.cu, td), "net.minecraft.world.entity.Mob", ctx)) continue
                for (md in td.methods) {
                    if (md.nameAsString != "canCutCorner" || md.parameters.size != 1) continue
                    val ov = md.annotations.firstOrNull { it.nameAsString == "Override" } ?: continue
                    val decl = md.declarationAsString
                    ov.remove()
                    ctx.record(ctx.lineOf(md), "Remove @Override from deleted 1.20.1 Mob#canCutCorner", "@Override $decl", decl, RULE_ENTITY_1201_APIS)
                }
            }
        }

        // 7. LevelEntityGetter#get(EntityTypeTest, [AABB,] Consumer) -> AbortableIterationConsumer.forConsumer(...)
        val legFqn = "net.minecraft.world.level.entity.LevelEntityGetter"
        if (targetIndex.has("net.minecraft.util.AbortableIterationConsumer") &&
            targetIndex.findMethod(legFqn, "get", "(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)") != null
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "get" || (mc.arguments.size != 2 && mc.arguments.size != 3)) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scType = resolveExprType(sc, ctx) ?: continue
                if (!isSubtypeOf(scType, legFqn, ctx)) continue
                val lastIdx = mc.arguments.size - 1
                val lam = mc.arguments[lastIdx] as? LambdaExpr ?: continue
                if (lam.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).isNotEmpty()) continue
                val before = lam.toString()
                ctx.addImport("net.minecraft.util.AbortableIterationConsumer")
                val wrapped = MethodCallExpr(NameExpr("AbortableIterationConsumer"), "forConsumer", NodeList.nodeList(lam.clone()))
                mc.setArgument(lastIdx, wrapped)
                ctx.record(ctx.lineOf(wrapped), "Wrap LevelEntityGetter#get Consumer lambda in AbortableIterationConsumer.forConsumer(...)", before, wrapped.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 8. AddPackFindersEvent#addRepositorySource((consumer, ctor) -> ...) + Pack.create + PathPackResources
        if (targetIndex.findMethod("net.minecraft.server.packs.repository.RepositorySource", "loadPacks", "(Ljava/util/function/Consumer;)") != null) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "addRepositorySource" || mc.arguments.size != 1) continue
                val evExpr = mc.scope.orElse(null) ?: continue
                val evType = resolveExprType(evExpr, ctx)
                if (evType != "net.minecraftforge.event.AddPackFindersEvent") continue
                val lam = mc.arguments[0] as? LambdaExpr ?: continue
                if (lam.parameters.size != 2) continue
                val ctorParamName = lam.parameters[1].nameAsString
                val beforeLam = lam.toString()
                lam.parameters.removeAt(1)
                val body = lam.body
                for (pCall in body.findAll(MethodCallExpr::class.java).toList()) {
                    if (pCall.nameAsString != "create" || pCall.arguments.size != 6) continue
                    val pSc = pCall.scope.orElse(null)?.toString() ?: continue
                    if (pSc != "Pack" && pSc != "net.minecraft.server.packs.repository.Pack") continue
                    if (pCall.arguments[3].toString() != ctorParamName) continue
                    val idArg = pCall.arguments[0].clone()
                    val requiredArg = pCall.arguments[1].clone()
                    val supLam = pCall.arguments[2] as? LambdaExpr ?: continue
                    if (supLam.parameters.isNotEmpty()) continue
                    val posArg = pCall.arguments[4].clone()
                    val srcArg = pCall.arguments[5].clone()
                    val newParam = Parameter(StaticJavaParser.parseType("String"), "_mpPackId")
                    val newSup: LambdaExpr = when (val sb = supLam.body) {
                        is com.github.javaparser.ast.stmt.BlockStmt -> LambdaExpr(NodeList.nodeList(newParam), sb.clone())
                        is ExpressionStmt -> LambdaExpr(NodeList.nodeList(newParam), sb.expression.clone())
                        else -> continue
                    }
                    ctx.addImport("net.minecraft.network.chat.Component")
                    val repl = MethodCallExpr(
                        NameExpr("Pack"),
                        "readMetaAndCreate",
                        NodeList.nodeList<Expression>(
                            idArg,
                            MethodCallExpr(NameExpr("Component"), "literal", NodeList.nodeList<Expression>(pCall.arguments[0].clone())),
                            requiredArg,
                            newSup,
                            MethodCallExpr(evExpr.clone(), "getPackType"),
                            posArg,
                            srcArg,
                        ),
                    )
                    pCall.replace(repl)
                }
                for (oce in body.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.type.nameAsString != "PathPackResources" || oce.arguments.size != 2 || oce.anonymousClassBody.isPresent) continue
                    val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
                    when (resolved) {
                        "net.minecraftforge.resource.PathPackResources" -> {
                            val nameA = oce.arguments[0].clone()
                            val pathA = oce.arguments[1].clone()
                            oce.setArguments(NodeList.nodeList(nameA, BooleanLiteralExpr(true), pathA))
                        }
                        "net.minecraft.server.packs.PathPackResources" -> {
                            oce.addArgument(BooleanLiteralExpr(true))
                        }
                    }
                }
                ctx.record(ctx.lineOf(lam), "Migrate AddPackFindersEvent RepositorySource, Pack.create, and PathPackResources for 1.20.1", beforeLam, lam.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 9. DyeColor#getMaterialColor() -> getMapColor()
        val dyeColorFqn = "net.minecraft.world.item.DyeColor"
        if (targetIndex.findMethodByArity(dyeColorFqn, "getMaterialColor", 0).isEmpty() &&
            targetIndex.findMethodByArity(dyeColorFqn, "getMapColor", 0).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getMaterialColor" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolveExprType(sc, ctx) != dyeColorFqn) continue
                val before = mc.toString()
                mc.setName("getMapColor")
                ctx.record(ctx.lineOf(mc), "Migrate DyeColor#getMaterialColor() to getMapColor()", before, mc.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 10. StructureTemplate.StructureBlockInfo became a record (.pos/.state/.nbt -> .pos()/.state()/.nbt())
        val sbiFqn = "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate\$StructureBlockInfo"
        if (targetIndex.findField(sbiFqn, "pos")?.isPrivate == true &&
            targetIndex.findMethodByArity(sbiFqn, "pos", 0).isNotEmpty()
        ) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString !in setOf("pos", "state", "nbt")) continue
                val scType = resolveExprType(fa.scope, ctx) ?: continue
                if (scType.replace('$', '.') != sbiFqn.replace('$', '.')) continue
                val before = fa.toString()
                val repl = MethodCallExpr(fa.scope.clone(), fa.nameAsString)
                fa.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate StructureBlockInfo.${fa.nameAsString} field to record accessor ${fa.nameAsString}()", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 11. ForgeMod.ATTACK_RANGE -> ForgeMod.ENTITY_REACH
        val forgeModFqn = "net.minecraftforge.common.ForgeMod"
        if (targetIndex.findField(forgeModFqn, "ATTACK_RANGE") == null &&
            targetIndex.findField(forgeModFqn, "ENTITY_REACH") != null
        ) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "ATTACK_RANGE") continue
                val sc = fa.scope.toString()
                if (sc == forgeModFqn || (sc == "ForgeMod" && ctx.impMap["ForgeMod"] == forgeModFqn)) {
                    val before = fa.toString()
                    fa.setName("ENTITY_REACH")
                    ctx.record(ctx.lineOf(fa), "Migrate ForgeMod.ATTACK_RANGE to ForgeMod.ENTITY_REACH", before, fa.toString(), RULE_ENTITY_1201_APIS)
                }
            }
        }

        // 12. ItemStack.isSameIgnoreDurability(a, b) -> ItemStack.isSameItem(a, b)
        val itemStackFqn = "net.minecraft.world.item.ItemStack"
        if (targetIndex.findMethodByArity(itemStackFqn, "isSameIgnoreDurability", 2).isEmpty() &&
            targetIndex.findMethodByArity(itemStackFqn, "isSameItem", 2).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "isSameIgnoreDurability" || mc.arguments.size != 2) continue
                val sc = mc.scope.orElse(null)?.toString() ?: continue
                if (sc != itemStackFqn && (sc != "ItemStack" || ctx.impMap["ItemStack"] != itemStackFqn)) continue
                val before = mc.toString()
                mc.setName("isSameItem")
                ctx.record(ctx.lineOf(mc), "Migrate ItemStack.isSameIgnoreDurability to ItemStack.isSameItem", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
            }
        }

        // 13. AbstractTreeGrower#getConfiguredFeature: Holder -> ResourceKey
        val growerFqn = "net.minecraft.world.level.block.grower.AbstractTreeGrower"
        if (targetIndex.findMethodByArity(growerFqn, "getConfiguredFeature", 2).singleOrNull()?.returnType == "Lnet/minecraft/resources/ResourceKey;") {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!isSubtypeOf(typeFqn(ctx.cu, td), growerFqn, ctx)) continue
                for (md in td.methods) {
                    if (md.nameAsString != "getConfiguredFeature" || md.parameters.size != 2) continue
                    if (!md.type.asString().startsWith("Holder")) continue
                    val body = md.body.orElse(null) ?: continue
                    val holderDirect = body.findAll(MethodCallExpr::class.java).singleOrNull {
                        it.nameAsString == "direct" && it.scope.orElse(null)?.toString()?.endsWith("Holder") == true && it.arguments.size == 1
                    } ?: continue
                    val getCall = body.findAll(MethodCallExpr::class.java).singleOrNull {
                        it.nameAsString == "get" && it.arguments.size == 1 &&
                            it.scope.orElse(null)?.toString()?.contains("CONFIGURED_FEATURE") == true
                    } ?: continue
                    val rlExpr = getCall.arguments[0].clone()
                    val beforeSig = md.declarationAsString
                    ctx.addImport("net.minecraft.resources.ResourceKey")
                    ctx.addImport("net.minecraft.core.registries.Registries")
                    md.setType(StaticJavaParser.parseType("ResourceKey<ConfiguredFeature<?, ?>>"))
                    val newBody = StaticJavaParser.parseBlock("{ return ResourceKey.create(Registries.CONFIGURED_FEATURE, $rlExpr); }")
                    md.setBody(newBody)
                    ctx.record(ctx.lineOf(md), "Migrate AbstractTreeGrower#getConfiguredFeature from Holder to ResourceKey", beforeSig, md.declarationAsString, RULE_ENTITY_1201_APIS)
                    // Suppress unused holderDirect warning
                    holderDirect.hashCode()
                }
            }
        }

        // 14. RenderLevelLastEvent -> RenderLevelStageEvent (AFTER_TRANSLUCENT_BLOCKS)
        val oldRenderLastFqn = "net.minecraftforge.client.event.RenderLevelLastEvent"
        val newRenderStageFqn = "net.minecraftforge.client.event.RenderLevelStageEvent"
        if (!targetIndex.has(oldRenderLastFqn) && targetIndex.has(newRenderStageFqn)) {
            var replacedAnyRenderLast = false
            for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
                val evParam = md.parameters.firstOrNull { p ->
                    resolveTypeName(p.type.asString(), ctx) == oldRenderLastFqn
                } ?: continue
                val pName = evParam.nameAsString
                val beforeSig = md.declarationAsString
                evParam.setType("RenderLevelStageEvent")
                ctx.addImport(newRenderStageFqn)
                replacedAnyRenderLast = true
                md.body.ifPresent { body ->
                    val alreadyChecksStage = body.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "getStage" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == pName
                    }
                    if (!alreadyChecksStage) {
                        val guard = StaticJavaParser.parseStatement(
                            "if ($pName.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;"
                        )
                        body.addStatement(0, guard)
                    }
                }
                ctx.record(
                    ctx.lineOf(md),
                    "Migrate RenderLevelLastEvent handler to RenderLevelStageEvent (AFTER_TRANSLUCENT_BLOCKS)",
                    beforeSig,
                    md.declarationAsString,
                    RULE_RENDER_AND_SPRITES,
                )
            }
            for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                val raw = t.nameWithScope.substringBefore('<')
                if (raw == "RenderLevelLastEvent" || raw == oldRenderLastFqn) {
                    if (resolveTypeName(raw, ctx) == oldRenderLastFqn) {
                        val before = t.toString()
                        ctx.addImport(newRenderStageFqn)
                        t.replace(StaticJavaParser.parseClassOrInterfaceType("RenderLevelStageEvent"))
                        replacedAnyRenderLast = true
                        ctx.record(ctx.lineOf(t), "Migrate RenderLevelLastEvent type to RenderLevelStageEvent", before, "RenderLevelStageEvent", RULE_RENDER_AND_SPRITES)
                    }
                }
            }
            if (replacedAnyRenderLast) {
                ctx.removeImport(oldRenderLastFqn)
            }
        }

        // 15. Removed IndirectEntityDamageSource / EntityDamageSource subclasses -> DamageSource
        val indirectDsFqn = "net.minecraft.world.damagesource.IndirectEntityDamageSource"
        val entityDsFqn = "net.minecraft.world.damagesource.EntityDamageSource"
        val damageSourceFqn = "net.minecraft.world.damagesource.DamageSource"
        val damageTypeFqn = "net.minecraft.world.damagesource.DamageType"
        val holderFqn = "net.minecraft.core.Holder"
        if (!targetIndex.has(indirectDsFqn) &&
            targetIndex.has(damageSourceFqn) &&
            targetIndex.has(damageTypeFqn) &&
            targetIndex.has(holderFqn)
        ) {
            val removedParents = setOf(indirectDsFqn, entityDsFqn)
            val removedImports = linkedSetOf<String>()
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                val ext = td.extendedTypes.firstOrNull() ?: continue
                val directSuper = resolveTypeName(ext.nameWithScope, ctx) ?: continue
                if (directSuper !in removedParents) continue
                val beforeExt = ext.toString()
                ctx.addImport(damageSourceFqn)
                ext.replace(StaticJavaParser.parseClassOrInterfaceType("DamageSource"))
                removedImports += directSuper
                ctx.record(ctx.lineOf(td), "Migrate removed ${directSuper.substringAfterLast('.')} superclass to DamageSource", beforeExt, "DamageSource", Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)

                for (ctor in td.constructors) {
                    for (eci in ctor.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)) {
                        if (eci.isThis || eci.arguments.size !in 2..3) continue
                        val arg0 = eci.arguments[0]
                        val isStringArg = arg0 is StringLiteralExpr ||
                            resolveExprType(arg0, ctx) == "java.lang.String" ||
                            (arg0 is NameExpr && ctor.parameters.any { p ->
                                p.nameAsString == arg0.nameAsString && p.type.asString().substringAfterLast('.') == "String"
                            })
                        if (!isStringArg) continue
                        val beforeEci = eci.toString()
                        ctx.addImport(holderFqn)
                        ctx.addImport(damageTypeFqn)
                        val wrapped = StaticJavaParser.parseExpression<Expression>("Holder.direct(new DamageType($arg0, 0.1F))")
                        eci.setArgument(0, wrapped)
                        ctx.record(ctx.lineOf(eci), "Wrap String damage id in Holder.direct(new DamageType(..., 0.1F)) for 1.20.1 DamageSource", beforeEci, eci.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
                    }
                }

                val ownFields = td.fields.flatMap { fd -> fd.variables.map { it.nameAsString } }.toSet()
                for (fa in td.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.scope !is com.github.javaparser.ast.expr.ThisExpr) continue
                    val fname = fa.nameAsString
                    if (fname in ownFields) continue
                    val getter = when (fname) {
                        "entity" -> "getDirectEntity"
                        "msgId" -> "getMsgId"
                        else -> null
                    } ?: continue
                    val beforeFa = fa.toString()
                    val repl = MethodCallExpr(fa.scope.clone(), getter)
                    fa.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate removed DamageSource field this.$fname to this.$getter()", beforeFa, repl.toString(), Forge1192SemanticRewriters.RULE_DAMAGE_SOURCES)
                }
            }
            for (oldImp in removedImports) {
                val simple = oldImp.substringAfterLast('.')
                val stillUsed = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
                if (!stillUsed) ctx.removeImport(oldImp)
            }
        }

        // 16. RenderStateShard.NEW_ENTITY_SHADER -> RENDERTYPE_ENTITY_TRANSLUCENT_SHADER
        val rssFqn = "net.minecraft.client.renderer.RenderStateShard"
        if (targetIndex.findField(rssFqn, "NEW_ENTITY_SHADER") == null &&
            targetIndex.findField(rssFqn, "RENDERTYPE_ENTITY_TRANSLUCENT_SHADER") != null
        ) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "NEW_ENTITY_SHADER") continue
                val sc = fa.scope.toString()
                if (sc == rssFqn || (sc == "RenderStateShard" && ctx.impMap["RenderStateShard"] == rssFqn)) {
                    val before = fa.toString()
                    fa.setName("RENDERTYPE_ENTITY_TRANSLUCENT_SHADER")
                    ctx.record(ctx.lineOf(fa), "Migrate deleted RenderStateShard.NEW_ENTITY_SHADER to RENDERTYPE_ENTITY_TRANSLUCENT_SHADER", before, fa.toString(), RULE_RENDER_AND_SPRITES)
                }
            }
            for (ne in ctx.cu.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString != "NEW_ENTITY_SHADER") continue
                val parent = ne.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.nameAsString == "NEW_ENTITY_SHADER") continue
                val enclosing = ne.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                if (!isSubtypeOf(typeFqn(ctx.cu, enclosing), rssFqn, ctx)) continue
                val before = ne.toString()
                ne.setName("RENDERTYPE_ENTITY_TRANSLUCENT_SHADER")
                ctx.record(ctx.lineOf(ne), "Migrate unqualified NEW_ENTITY_SHADER to RENDERTYPE_ENTITY_TRANSLUCENT_SHADER", before, ne.toString(), RULE_RENDER_AND_SPRITES)
            }
        }

        // 17. ParticleEngine#register(type, 8-param lambda) -> event.registerSpecial(...) inside RegisterParticleProvidersEvent
        val partEngineFqn = "net.minecraft.client.particle.ParticleEngine"
        val regPartEvFqn = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
        if (targetIndex.findMethodByArity(partEngineFqn, "register", 2).size >= 3 &&
            targetIndex.findMethodByArity(regPartEvFqn, "registerSpecial", 2).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolveExprType(sc, ctx) != partEngineFqn) continue
                val lam = mc.arguments[1] as? LambdaExpr ?: continue
                if (lam.parameters.size != 8) continue
                val md = mc.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val evParam = md.parameters.firstOrNull { resolveTypeName(it.type.asString(), ctx) == regPartEvFqn } ?: continue
                val before = mc.toString()
                val repl = MethodCallExpr(
                    NameExpr(evParam.nameAsString),
                    "registerSpecial",
                    NodeList.nodeList(mc.arguments[0].clone(), lam.clone()),
                )
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate ambiguous ParticleEngine#register(type, 8-arg lambda) to ${evParam.nameAsString}.registerSpecial", before, repl.toString(), RULE_RENDER_AND_SPRITES)
            }
        }

        // 18. Mth.cube(x) / Mth::cube -> ((float) Math.pow((x), 3.0))
        val mthFqn = "net.minecraft.util.Mth"
        if (targetIndex.findMethodByArity(mthFqn, "cube", 1).isEmpty()) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "cube" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null)?.toString() ?: continue
                if (sc != mthFqn && (sc != "Mth" || ctx.impMap["Mth"] != mthFqn)) continue
                val before = mc.toString()
                val repl = StaticJavaParser.parseExpression<Expression>("((float) Math.pow((${mc.arguments[0]}), 3.0))")
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate removed Mth.cube(x) to ((float) Math.pow((x), 3.0))", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
            for (mr in ctx.cu.findAll(MethodReferenceExpr::class.java).toList()) {
                if (mr.identifier != "cube") continue
                val sc = mr.scope.toString()
                if (sc != mthFqn && (sc != "Mth" || ctx.impMap["Mth"] != mthFqn)) continue
                val before = mr.toString()
                val repl = StaticJavaParser.parseExpression<Expression>("_mpX -> ((float) Math.pow((_mpX), 3.0))")
                mr.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate removed Mth::cube method reference to lambda", before, repl.toString(), RULE_ENTITY_1201_APIS)
            }
        }

        // 19. new ModelResourceLocation("ns:path#variant") -> new ModelResourceLocation(ns, path, variant)
        val mrlFqn = "net.minecraft.client.resources.model.ModelResourceLocation"
        if (targetIndex.constructors(mrlFqn).none { it.arity == 1 } &&
            targetIndex.constructors(mrlFqn).any { it.params == "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)" }
        ) {
            for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 1 || oce.anonymousClassBody.isPresent) continue
                if (oce.type.nameAsString != "ModelResourceLocation") continue
                if (resolveTypeName(oce.type.nameWithScope, ctx) != mrlFqn) continue
                val lit = oce.arguments[0] as? StringLiteralExpr ?: continue
                val raw = lit.asString()
                if ('#' !in raw) continue
                val idPart = raw.substringBefore('#')
                val variant = raw.substringAfter('#')
                val ns = if (':' in idPart) idPart.substringBefore(':') else "minecraft"
                val path = if (':' in idPart) idPart.substringAfter(':') else idPart
                val before = oce.toString()
                oce.setArguments(NodeList.nodeList(StringLiteralExpr(ns), StringLiteralExpr(path), StringLiteralExpr(variant)))
                ctx.record(ctx.lineOf(oce), "Migrate 1-arg ModelResourceLocation(String) to 3-arg (namespace, path, variant)", before, oce.toString(), RULE_RENDER_AND_SPRITES)
            }
        }

        // 20. Deleted EntitySummonArgument -> ResourceLocationArgument
        val oldEntitySummonFqn = "net.minecraft.commands.arguments.EntitySummonArgument"
        val newResLocArgFqn = "net.minecraft.commands.arguments.ResourceLocationArgument"
        if (!targetIndex.has(oldEntitySummonFqn) && targetIndex.has(newResLocArgFqn)) {
            val hasImport = ctx.impMap["EntitySummonArgument"] == oldEntitySummonFqn ||
                ctx.cu.imports.any { it.nameAsString == oldEntitySummonFqn }
            val hasFqnRef = ctx.cu.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).any { it.toString() == oldEntitySummonFqn } ||
                ctx.cu.findAll(MethodCallExpr::class.java).any { it.scope.map { s -> s.toString() }.orElse("") == oldEntitySummonFqn }
            if (hasImport || hasFqnRef) {
                var rewrote = false
                for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.map { it.toString() }.orElse("")
                    if (sc != "EntitySummonArgument" && sc != oldEntitySummonFqn) continue
                    when {
                        mc.nameAsString == "getSummonableEntity" && mc.arguments.size == 2 -> {
                            val before = mc.toString()
                            mc.setScope(NameExpr("ResourceLocationArgument"))
                            mc.setName("getId")
                            ctx.record(ctx.lineOf(mc), "Migrate EntitySummonArgument.getSummonableEntity to ResourceLocationArgument.getId", before, mc.toString(), RULE_ENTITY_1201_APIS)
                            rewrote = true
                        }
                        mc.nameAsString == "id" && mc.arguments.isEmpty() -> {
                            val before = mc.toString()
                            mc.setScope(NameExpr("ResourceLocationArgument"))
                            ctx.record(ctx.lineOf(mc), "Migrate EntitySummonArgument.id() to ResourceLocationArgument.id()", before, mc.toString(), RULE_ENTITY_1201_APIS)
                            rewrote = true
                        }
                    }
                }
                for (cit in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    val raw = cit.nameWithScope
                    if (raw == "EntitySummonArgument" || raw == oldEntitySummonFqn) {
                        val before = cit.toString()
                        cit.setScope(null)
                        cit.setName("ResourceLocationArgument")
                        ctx.record(ctx.lineOf(cit), "Migrate EntitySummonArgument type to ResourceLocationArgument", before, cit.toString(), RULE_ENTITY_1201_APIS)
                        rewrote = true
                    }
                }
                if (rewrote || hasImport) {
                    ctx.removeImport(oldEntitySummonFqn)
                    ctx.addImport(newResLocArgFqn)
                }
            }
        }
    }

    private fun isCastOfEventEntity(expr: Expression, eventParamName: String): Boolean {
        val unwrapped = when (expr) {
            is EnclosedExpr -> expr.inner
            else -> expr
        }
        val cast = unwrapped as? com.github.javaparser.ast.expr.CastExpr ?: return false
        val targetSimple = cast.type.asString().substringAfterLast('.')
        if (targetSimple != "Mob" && targetSimple != "LivingEntity") return false
        val innerCall = cast.expression as? MethodCallExpr ?: return false
        return innerCall.nameAsString == "getEntity" &&
            innerCall.arguments.isEmpty() &&
            innerCall.scope.orElse(null)?.toString() == eventParamName
    }

    private fun isFloatingPointExpr(expr: Expression, ctx: FileRewriteContext): Boolean {
        val resolved = resolveExprType(expr, ctx)
        if (resolved == "double" || resolved == "float" || resolved == "java.lang.Double" || resolved == "java.lang.Float") {
            return true
        }
        if (resolved == "int" || resolved == "java.lang.Integer") return false
        val s = expr.toString()
        if (Regex("""\d+\.\d*|\.\d+|[dDfF]\b""").containsMatchIn(s)) return true
        if ("getX()" in s || "getY()" in s || "getZ()" in s || "getEyeY()" in s) return true
        return false
    }
}
