package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.modporter.mapping.LegacyMembers
import com.modporter.mapping.TargetMembers

/**
 * Wave 5 generic, fail-closed Mixin target and descriptor migrations for Forge 1.20.1 -> NeoForge 1.21.1.
 *
 * Every rule operates purely on platform bytecode facts (`TargetMembers` / `LegacyMembers`) and
 * JavaParser AST structure; unrelated symbols and ambiguous targets are left untouched.
 */
internal fun StructuralRefactorPass.applyWave5MixinMigrations(source: String): String {
    if (!source.contains("@Mixin")) return source
    var result = source
    result = migrateMixinLegacyInternalDescriptors(result)
    result = deduplicateMixinMethodSelectorArrays(result)
    result = migrateNodeEvaluatorGetBlockPathTypeMixins(result)
    result = migrateBlockIsBedMixinParameter(result)
    result = migrateBlockUseMixinToUseItemOn(result)
    result = migrateItemLegacyFoodMixins(result)
    result = migrateLivingEntityRendererSetupRotationsMixin(result)
    result = disambiguateBareMixinInjectorSelectors(result)
    return result
}

private const val W5_MIXIN = "org.spongepowered.asm.mixin.Mixin"
private const val W5_AT = "org.spongepowered.asm.mixin.injection.At"
private const val W5_INJECT = "org.spongepowered.asm.mixin.injection.Inject"
private const val W5_LOCAL = "com.llamalad7.mixinextras.sugar.Local"
private const val W5_CALLBACK_INFO = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
private const val W5_CALLBACK_INFO_RETURNABLE = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
private const val W5_NODE_EVALUATOR = "net.minecraft.world.level.pathfinder.NodeEvaluator"
private const val W5_BLOCK_EXT = "net.neoforged.neoforge.common.extensions.IBlockExtension"
private const val W5_ITEM = "net.minecraft.world.item.Item"
private const val W5_LIVING_ENTITY_RENDERER = "net.minecraft.client.renderer.entity.LivingEntityRenderer"

private val W5_MIXIN_DESCRIPTOR_ANNOTATIONS = setOf(
    "At", "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
    "ModifyConstant", "ModifyReturnValue", "ModifyExpressionValue", "ModifyReceiver",
    "WrapOperation", "WrapWithCondition", "WrapMethod"
)

private val W5_INJECTOR_ANNOTATIONS = setOf(
    "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
    "ModifyConstant", "ModifyReturnValue", "ModifyExpressionValue", "ModifyReceiver",
    "WrapOperation", "WrapWithCondition", "WrapMethod"
)

private val W5_LEGACY_CONFIG_SPEC_DESC = Regex("""Lnet/(?:neoforged/neoforge|minecraftforge)/common/ForgeConfigSpec(?=[$;])""")
private const val W5_LEGACY_PATH_TYPES_DESC = "Lnet/minecraft/world/level/pathfinder/BlockPathTypes;"
private const val W5_NATIVE_PATH_TYPE_DESC = "Lnet/minecraft/world/level/pathfinder/PathType;"
private const val W5_NATIVE_PATH_TYPE_METHOD =
    "getPathType(Lnet/minecraft/world/level/pathfinder/PathfindingContext;III)Lnet/minecraft/world/level/pathfinder/PathType;"
private const val W5_LEGACY_BLOCK_PATH_TYPE_PREFIX =
    "getBlockPathType(Lnet/minecraft/world/level/BlockGetter;IIILnet/minecraft/world/entity/Mob;)"
private const val W5_LEGACY_IS_BED_DESC =
    "isBed(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)Z"
private const val W5_NATIVE_IS_BED_DESC =
    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/LivingEntity;)Z"
private const val W5_LEGACY_BLOCK_USE_DESC =
    "use(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"
private const val W5_NATIVE_BLOCK_USE_ITEM_ON_DESC =
    "useItemOn(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/ItemInteractionResult;"
private const val W5_LEGACY_SETUP_ROTATIONS_DESC =
    "(Lnet/minecraft/world/entity/LivingEntity;Lcom/mojang/blaze3d/vertex/PoseStack;FFF)V"
private const val W5_NATIVE_SETUP_ROTATIONS_DESC =
    "(Lnet/minecraft/world/entity/LivingEntity;Lcom/mojang/blaze3d/vertex/PoseStack;FFFF)V"

private val W5_PRIMITIVE_DESCS = mapOf(
    PrimitiveType.Primitive.BOOLEAN to "Z",
    PrimitiveType.Primitive.BYTE to "B",
    PrimitiveType.Primitive.CHAR to "C",
    PrimitiveType.Primitive.SHORT to "S",
    PrimitiveType.Primitive.INT to "I",
    PrimitiveType.Primitive.LONG to "J",
    PrimitiveType.Primitive.FLOAT to "F",
    PrimitiveType.Primitive.DOUBLE to "D"
)

private val W5_BOXED_TO_PRIMITIVE_DESC = mapOf(
    "java.lang.Boolean" to "Z",
    "java.lang.Byte" to "B",
    "java.lang.Character" to "C",
    "java.lang.Short" to "S",
    "java.lang.Integer" to "I",
    "java.lang.Long" to "J",
    "java.lang.Float" to "F",
    "java.lang.Double" to "D"
)

private val W5_INTERACTION_RESULT_CONSTANTS = mapOf(
    "SUCCESS" to "net.minecraft.world.ItemInteractionResult.SUCCESS",
    "CONSUME" to "net.minecraft.world.ItemInteractionResult.CONSUME",
    "CONSUME_PARTIAL" to "net.minecraft.world.ItemInteractionResult.CONSUME_PARTIAL",
    "FAIL" to "net.minecraft.world.ItemInteractionResult.FAIL",
    "PASS" to "net.minecraft.world.ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION"
)

private val W5_BEHAVIOR_SIGNATURES = mapOf(
    "checkExtraStartConditions" to (2 to "Z"),
    "canStillUse" to (2 to "Z"),
    "start" to (3 to "V"),
    "tick" to (3 to "V"),
    "stop" to (3 to "V"),
    "tryStart" to (3 to "Z")
)

private data class W5Edit(val start: Int, val endExclusive: Int, val replacement: String)

private class W5Source(val source: String, val unit: CompilationUnit) {
    val packageName: String = unit.packageDeclaration.map { it.nameAsString }.orElse("")
    private val lineStarts: List<Int> = buildList {
        add(0)
        source.forEachIndexed { idx, ch -> if (ch == '\n') add(idx + 1) }
    }

    fun range(node: Node): IntRange? = node.range.map {
        (lineStarts[it.begin.line - 1] + it.begin.column - 1)..(lineStarts[it.end.line - 1] + it.end.column - 1)
    }.orElse(null)

    fun text(node: Node): String? = range(node)?.let { source.substring(it.first, it.last + 1) }

    fun replace(node: Node, replacement: String): W5Edit? =
        range(node)?.let { W5Edit(it.first, it.last + 1, replacement) }

    fun insertBefore(node: Node, text: String): W5Edit? =
        range(node)?.let { W5Edit(it.first, it.first, text) }

    fun isAnnotation(ann: AnnotationExpr, fqn: String): Boolean {
        val name = ann.nameAsString
        if (name == fqn) return true
        val simple = fqn.substringAfterLast('.')
        if (name != simple) return false
        return unit.imports.any {
            !it.isStatic && (it.nameAsString == fqn || (it.isAsterisk && it.nameAsString == fqn.substringBeforeLast('.')))
        }
    }

    fun isType(name: String, fqn: String): Boolean {
        if (name == fqn) return true
        val resolved = canonical(name) ?: return false
        return resolved == fqn
    }

    fun canonical(name: String): String? {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return null
        val outer = cleaned.substringBefore('.')
        val nested = cleaned.removePrefix(outer)
        if (outer.first().isLowerCase() && '.' in cleaned) return cleaned
        unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == outer }
            ?.let { return it.nameAsString + nested }
        unit.findAll(TypeDeclaration::class.java).firstOrNull { it.nameAsString == outer }
            ?.fullyQualifiedName?.orElse(null)?.let { return it + nested }
        // Wildcard imports: check only when TargetMembers knows the class unambiguously
        val wildcardMatches = unit.imports.filter { !it.isStatic && it.isAsterisk }
            .map { "${it.nameAsString}.$cleaned" }
            .filter { TargetMembers.hasClass(w5BinaryName(it)) }
            .distinct()
        if (wildcardMatches.size == 1) return wildcardMatches.single()
        val samePkg = if (packageName.isEmpty()) cleaned else "$packageName.$cleaned"
        if (TargetMembers.hasClass(w5BinaryName(samePkg))) return samePkg
        val javaLang = "java.lang.$cleaned"
        if (cleaned in setOf("Object", "String", "Boolean", "Byte", "Character", "Short", "Integer", "Long", "Float", "Double", "Void", "Class", "Number", "Throwable", "Exception", "Error")) {
            return javaLang
        }
        // Check if a class with this simple name exists in java.lang? Otherwise fall back to same package only if not a common JDK name
        return samePkg.takeIf { packageName.isNotEmpty() && !cleaned.contains('.') }
    }

    fun descriptor(type: Type, unboxForCallbackReturn: Boolean = false): String? {
        return when {
            type.isPrimitiveType -> W5_PRIMITIVE_DESCS[type.asPrimitiveType().type]
            type.isVoidType -> "V"
            type.isArrayType -> descriptor(type.asArrayType().componentType, false)?.let { "[$it" }
            type.isClassOrInterfaceType -> {
                val fqn = canonical(type.asClassOrInterfaceType().nameWithScope) ?: return null
                if (unboxForCallbackReturn) {
                    W5_BOXED_TO_PRIMITIVE_DESC[fqn]?.let { return it }
                }
                "L" + w5BinaryName(fqn).replace('.', '/') + ";"
            }
            else -> null
        }
    }

    fun mixinClassTargets(type: ClassOrInterfaceDeclaration): List<String>? {
        val mixin = type.annotations.singleOrNull { isAnnotation(it, W5_MIXIN) } ?: return null
        if (mixin.w5Member("targets") != null) return null
        val raw = mixin.w5Member("value") ?: return null
        val exprs = when (raw) {
            is ClassExpr -> listOf(raw)
            is ArrayInitializerExpr -> raw.values.map { it as? ClassExpr ?: return null }
            else -> return null
        }
        if (exprs.isEmpty()) return null
        return exprs.map { expr ->
            val ct = expr.type as? ClassOrInterfaceType ?: return null
            w5BinaryName(canonical(ct.nameWithScope) ?: return null)
        }
    }

    fun isCallbackInfo(type: Type): Boolean {
        val ct = type as? ClassOrInterfaceType ?: return false
        return isType(ct.nameWithScope, W5_CALLBACK_INFO)
    }

    fun isCallbackInfoReturnable(type: Type): Boolean {
        val ct = type as? ClassOrInterfaceType ?: return false
        return isType(ct.nameWithScope, W5_CALLBACK_INFO_RETURNABLE)
    }

    fun callbackReturnDescriptor(type: Type): String? {
        if (isCallbackInfo(type)) return "V"
        if (!isCallbackInfoReturnable(type)) return null
        val ct = type as ClassOrInterfaceType
        val arg = ct.typeArguments.orElse(null)?.singleOrNull() ?: return null
        return descriptor(arg, unboxForCallbackReturn = true)
    }

    fun isAtHead(inject: AnnotationExpr): Boolean {
        val at = singleAt(inject) ?: return false
        return w5StringValue(at.w5Member("value")) == "HEAD"
    }

    fun singleAt(inject: AnnotationExpr): AnnotationExpr? {
        val expr = when (val value = inject.w5Member("at")) {
            is AnnotationExpr -> value
            is ArrayInitializerExpr -> value.values.singleOrNull() as? AnnotationExpr
            else -> null
        } ?: return null
        return expr.takeIf { isAnnotation(it, W5_AT) }
    }
}

private fun parseW5Source(source: String): W5Source? {
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return null
    return W5Source(source, unit)
}

private fun applyW5Edits(source: String, edits: List<W5Edit>): String? {
    if (edits.isEmpty()) return source
    val ordered = edits.distinct().sortedWith(compareBy<W5Edit> { it.start }.thenBy { it.endExclusive })
    if (ordered.any { it.start < 0 || it.endExclusive < it.start || it.endExclusive > source.length } ||
        ordered.zipWithNext().any { (l, r) -> l.endExclusive > r.start }
    ) {
        return null
    }
    var result = source
    for (edit in ordered.asReversed()) {
        result = result.substring(0, edit.start) + edit.replacement + result.substring(edit.endExclusive)
    }
    return result
}

private fun AnnotationExpr.w5Member(name: String): Expression? = when {
    isSingleMemberAnnotationExpr && name == "value" -> asSingleMemberAnnotationExpr().memberValue
    isNormalAnnotationExpr -> asNormalAnnotationExpr().pairs.singleOrNull { it.nameAsString == name }?.value
    else -> null
}

private fun w5StringValue(expr: Expression?): String? = when (expr) {
    is StringLiteralExpr -> expr.value
    is EnclosedExpr -> w5StringValue(expr.inner)
    is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
        val l = w5StringValue(expr.left)
        val r = w5StringValue(expr.right)
        if (l != null && r != null) l + r else null
    } else null
    else -> null
}

private fun w5BinaryName(canonical: String): String {
    val parts = canonical.split('.')
    val firstType = parts.indexOfFirst { it.firstOrNull()?.isUpperCase() == true }
    if (firstType <= 0) return canonical
    return parts.take(firstType).joinToString(".") + "." + parts.drop(firstType).joinToString("$")
}

private fun w5JavaString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

private fun w5Assigns(node: Node, name: String): Boolean =
    node.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name } ||
        node.findAll(UnaryExpr::class.java).any { unary ->
            unary.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT
            ) && (unary.expression as? NameExpr)?.nameAsString == name
        }

private fun w5UniqueLocal(base: String, taken: Set<String>): String {
    if (base !in taken) return base
    var i = 1
    while ("$base$i" in taken) i++
    return "$base$i"
}

// ---------------------------------------------------------------------------------------------
// 1. Legacy internal descriptors inside Mixin annotations (ForgeConfigSpec -> ModConfigSpec,
//    BlockPathTypes -> PathType).

internal fun migrateMixinLegacyInternalDescriptors(source: String): String {
    if (!source.contains("@Mixin") ||
        (!source.contains("ForgeConfigSpec") && !source.contains("BlockPathTypes"))
    ) {
        return source
    }
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (ann in parsed.unit.findAll(AnnotationExpr::class.java)) {
        val simple = ann.nameAsString.substringAfterLast('.')
        if (simple !in W5_MIXIN_DESCRIPTOR_ANNOTATIONS) continue
        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
            val old = lit.value
            val updated = W5_LEGACY_CONFIG_SPEC_DESC.replace(old, "Lnet/neoforged/neoforge/common/ModConfigSpec")
                .replace(W5_LEGACY_PATH_TYPES_DESC, W5_NATIVE_PATH_TYPE_DESC)
            if (updated != old) {
                edits += parsed.replace(lit, w5JavaString(updated)) ?: return source
            }
        }
    }
    return applyW5Edits(source, edits) ?: source
}

// ---------------------------------------------------------------------------------------------
// 2. Deduplicate identical entries inside Mixin injector `method = { ... }` arrays produced
//    when paired Mojang + SRG selectors remap to the same string.

internal fun deduplicateMixinMethodSelectorArrays(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("method")) return source
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (ann in parsed.unit.findAll(AnnotationExpr::class.java)) {
        val simple = ann.nameAsString.substringAfterLast('.')
        if (simple !in W5_INJECTOR_ANNOTATIONS) continue
        val array = ann.w5Member("method") as? ArrayInitializerExpr ?: continue
        val values = array.values.map { w5StringValue(it) }
        if (values.any { it == null }) continue
        val deduped = values.filterNotNull().distinct()
        if (deduped.size == values.size) continue
        val replacement = if (deduped.size == 1) {
            w5JavaString(deduped.single())
        } else {
            "{" + deduped.joinToString(", ") { w5JavaString(it) } + "}"
        }
        edits += parsed.replace(array, replacement) ?: return source
    }
    return applyW5Edits(source, edits) ?: source
}

// ---------------------------------------------------------------------------------------------
// 3. NodeEvaluator subclasses: getBlockPathType(BlockGetter, int, int, int, Mob) ->
//    getPathType(PathfindingContext, int, int, int) using ctx.level() and @Shadow mob.

internal fun migrateNodeEvaluatorGetBlockPathTypeMixins(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("getBlockPathType")) return source
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (type in parsed.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val targets = parsed.mixinClassTargets(type) ?: continue
        val allValid = targets.all { target ->
            TargetMembers.hasClass(target) &&
                TargetMembers.inheritsFrom(target, W5_NODE_EVALUATOR) &&
                TargetMembers.methodDescriptors(target, "getBlockPathType").isEmpty() &&
                W5_NATIVE_PATH_TYPE_METHOD.removePrefix("getPathType") in TargetMembers.methodDescriptors(target, "getPathType")
        }
        if (!allValid) continue
        var touchedType = false
        for (method in type.methods) {
            val inject = method.annotations.singleOrNull { parsed.isAnnotation(it, W5_INJECT) } ?: continue
            val methodExpr = inject.w5Member("method") ?: continue
            val selector = when (methodExpr) {
                is ArrayInitializerExpr -> methodExpr.values.singleOrNull()?.let(::w5StringValue)
                else -> w5StringValue(methodExpr)
            } ?: continue
            if (selector != "getBlockPathType" && !selector.startsWith(W5_LEGACY_BLOCK_PATH_TYPE_PREFIX)) continue
            val params = method.parameters
            if (params.size != 6 || params.any { it.isVarArgs }) continue
            if (parsed.descriptor(params[0].type) != "Lnet/minecraft/world/level/BlockGetter;" ||
                parsed.descriptor(params[1].type) != "I" ||
                parsed.descriptor(params[2].type) != "I" ||
                parsed.descriptor(params[3].type) != "I" ||
                parsed.descriptor(params[4].type) != "Lnet/minecraft/world/entity/Mob;" ||
                !parsed.isCallbackInfoReturnable(params[5].type) ||
                parsed.callbackReturnDescriptor(params[5].type) != W5_NATIVE_PATH_TYPE_DESC
            ) {
                continue
            }
            val body = method.body.orElse(null) ?: continue
            val openBrace = parsed.range(body)?.first ?: continue
            val levelName = params[0].nameAsString
            val xName = params[1].nameAsString
            val yName = params[2].nameAsString
            val zName = params[3].nameAsString
            val mobName = params[4].nameAsString
            val cirText = parsed.text(params[5]) ?: continue
            val taken = (params.map { it.nameAsString } + body.findAll(NameExpr::class.java).map { it.nameAsString }).toSet()
            val ctxName = w5UniqueLocal("modporterPathCtx", taken)
            val paramSpan = W5Edit(
                parsed.range(params.first())?.first ?: continue,
                (parsed.range(params.last())?.last ?: continue) + 1,
                "net.minecraft.world.level.pathfinder.PathfindingContext $ctxName, int $xName, int $yName, int $zName, $cirText"
            )
            val nl = if (source.contains("\r\n")) "\r\n" else "\n"
            val injectedLocals = "$nl        net.minecraft.world.level.BlockGetter $levelName = $ctxName.level();$nl" +
                "        net.minecraft.world.entity.Mob $mobName = this.mob;"
            edits += parsed.replace(methodExpr, w5JavaString(W5_NATIVE_PATH_TYPE_METHOD)) ?: continue
            edits += paramSpan
            edits += W5Edit(openBrace + 1, openBrace + 1, injectedLocals)
            touchedType = true
        }
        if (touchedType && type.fields.none { f -> f.variables.any { it.nameAsString == "mob" } }) {
            if (targets.none { it == W5_NODE_EVALUATOR }) {
                if (type.extendedTypes.isEmpty() && type.isAbstract) {
                    val nameEnd = parsed.range(type.name)?.last ?: continue
                    edits += W5Edit(nameEnd + 1, nameEnd + 1, " extends net.minecraft.world.level.pathfinder.NodeEvaluator")
                }
            } else if (targets == listOf(W5_NODE_EVALUATOR)) {
                val firstMember = type.members.firstOrNull() ?: continue
                val nl = if (source.contains("\r\n")) "\r\n" else "\n"
                val shadow = "@org.spongepowered.asm.mixin.Shadow$nl    protected net.minecraft.world.entity.Mob mob;$nl$nl    "
                edits += parsed.insertBefore(firstMember, shadow) ?: continue
            }
        }
    }
    return applyW5Edits(source, edits) ?: source
}

// ---------------------------------------------------------------------------------------------
// 4. IBlockExtension#isBed: 4th parameter narrowed from Entity to LivingEntity in NeoForge 1.21.1.

internal fun migrateBlockIsBedMixinParameter(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("\"isBed")) return source
    if (W5_NATIVE_IS_BED_DESC !in TargetMembers.methodDescriptors(W5_BLOCK_EXT, "isBed")) return source
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (type in parsed.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        if (type.annotations.none { parsed.isAnnotation(it, W5_MIXIN) }) continue
        for (method in type.methods) {
            val inject = method.annotations.singleOrNull { parsed.isAnnotation(it, W5_INJECT) } ?: continue
            val methodExpr = inject.w5Member("method") ?: continue
            val selector = when (methodExpr) {
                is ArrayInitializerExpr -> methodExpr.values.singleOrNull()?.let(::w5StringValue)
                else -> w5StringValue(methodExpr)
            } ?: continue
            if (selector != "isBed" && selector != W5_LEGACY_IS_BED_DESC) continue
            val params = method.parameters
            if (params.size != 5 || params.any { it.isVarArgs }) continue
            if (parsed.descriptor(params[0].type) != "Lnet/minecraft/world/level/block/state/BlockState;" ||
                parsed.descriptor(params[1].type) != "Lnet/minecraft/world/level/BlockGetter;" ||
                parsed.descriptor(params[2].type) != "Lnet/minecraft/core/BlockPos;" ||
                parsed.descriptor(params[3].type) != "Lnet/minecraft/world/entity/Entity;" ||
                parsed.callbackReturnDescriptor(params[4].type) != "Z"
            ) {
                continue
            }
            val body = method.body.orElse(null) ?: continue
            if (w5Assigns(body, params[3].nameAsString)) continue
            edits += parsed.replace(params[3].type, "net.minecraft.world.entity.LivingEntity") ?: continue
            if (selector == W5_LEGACY_IS_BED_DESC) {
                edits += parsed.replace(methodExpr, w5JavaString("isBed$W5_NATIVE_IS_BED_DESC")) ?: continue
            }
        }
    }
    return applyW5Edits(source, edits) ?: source
}

// ---------------------------------------------------------------------------------------------
// 5. BlockBehaviour#use -> useItemOn for item-aware HEAD injectors whose CallbackInfoReturnable
//    only receives mapped InteractionResult constants or sidedSuccess(...).

internal fun migrateBlockUseMixinToUseItemOn(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("\"use")) return source
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (type in parsed.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val targets = parsed.mixinClassTargets(type)
        if (targets != null) {
            val platformMismatch = targets.any { target ->
                TargetMembers.hasClass(target) &&
                    (TargetMembers.methodDescriptors(target, "use").isNotEmpty() ||
                        TargetMembers.methodDescriptors(target, "useItemOn").isEmpty())
            }
            if (platformMismatch) continue
        }
        for (method in type.methods) {
            val inject = method.annotations.singleOrNull { parsed.isAnnotation(it, W5_INJECT) } ?: continue
            if (!parsed.isAtHead(inject)) continue
            val methodExpr = inject.w5Member("method") ?: continue
            val selector = when (methodExpr) {
                is ArrayInitializerExpr -> methodExpr.values.singleOrNull()?.let(::w5StringValue)
                else -> w5StringValue(methodExpr)
            } ?: continue
            if (selector != "use" && selector != W5_LEGACY_BLOCK_USE_DESC) continue
            val params = method.parameters
            if (params.size != 7 || params.any { it.isVarArgs }) continue
            if (parsed.descriptor(params[0].type) != "Lnet/minecraft/world/level/block/state/BlockState;" ||
                parsed.descriptor(params[1].type) != "Lnet/minecraft/world/level/Level;" ||
                parsed.descriptor(params[2].type) != "Lnet/minecraft/core/BlockPos;" ||
                parsed.descriptor(params[3].type) != "Lnet/minecraft/world/entity/player/Player;" ||
                parsed.descriptor(params[4].type) != "Lnet/minecraft/world/InteractionHand;" ||
                parsed.descriptor(params[5].type) != "Lnet/minecraft/world/phys/BlockHitResult;" ||
                !parsed.isCallbackInfoReturnable(params[6].type) ||
                parsed.callbackReturnDescriptor(params[6].type) != "Lnet/minecraft/world/InteractionResult;"
            ) {
                continue
            }
            val body = method.body.orElse(null) ?: continue
            val handName = params[4].nameAsString
            if (body.findAll(NameExpr::class.java).none { it.nameAsString == handName }) continue
            val cirName = params[6].nameAsString
            val cirUses = body.findAll(NameExpr::class.java).filter { it.nameAsString == cirName }
            val resultEdits = mutableListOf<W5Edit>()
            var safe = true
            for (use in cirUses) {
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                if (call == null || call.scope.orElse(null) !== use || call.nameAsString != "setReturnValue" || call.arguments.size != 1) {
                    safe = false
                    break
                }
                val arg = call.arguments.single()
                val mapped = mapInteractionResultExpr(parsed, arg)
                if (mapped == null) {
                    safe = false
                    break
                }
                val edit = parsed.replace(arg, mapped)
                if (edit == null) {
                    safe = false
                    break
                }
                resultEdits += edit
            }
            if (!safe) continue
            val cirType = params[6].type as ClassOrInterfaceType
            val cirTypeArg = cirType.typeArguments.orElse(null)?.singleOrNull() ?: continue
            val newSelector = if (selector == W5_LEGACY_BLOCK_USE_DESC) W5_NATIVE_BLOCK_USE_ITEM_ON_DESC else "useItemOn"
            val taken = (params.map { it.nameAsString } + body.findAll(NameExpr::class.java).map { it.nameAsString }).toSet()
            val stackName = w5UniqueLocal("modporterUseStack", taken)
            edits += parsed.replace(methodExpr, w5JavaString(newSelector)) ?: continue
            edits += parsed.insertBefore(params[0], "net.minecraft.world.item.ItemStack $stackName, ") ?: continue
            edits += parsed.replace(cirTypeArg, "net.minecraft.world.ItemInteractionResult") ?: continue
            edits += resultEdits
        }
    }
    return applyW5Edits(source, edits) ?: source
}

private fun mapInteractionResultExpr(parsed: W5Source, expr: Expression): String? {
    return when (expr) {
        is EnclosedExpr -> mapInteractionResultExpr(parsed, expr.inner)?.let { "($it)" }
        is FieldAccessExpr -> {
            val scope = expr.scope.toString()
            if (parsed.isType(scope, "net.minecraft.world.InteractionResult")) {
                W5_INTERACTION_RESULT_CONSTANTS[expr.nameAsString]
            } else null
        }
        is MethodCallExpr -> {
            val scope = expr.scope.orElse(null)?.toString()
            if (scope != null && parsed.isType(scope, "net.minecraft.world.InteractionResult") &&
                expr.nameAsString == "sidedSuccess" && expr.arguments.size == 1
            ) {
                val argText = parsed.text(expr.arguments.single()) ?: return null
                "net.minecraft.world.ItemInteractionResult.sidedSuccess($argText)"
            } else null
        }
        else -> null
    }
}

// ---------------------------------------------------------------------------------------------
// 6. @Mixin(Item.class) intercepting removed Item#getFoodProperties (and optionally Item#isEdible)
//    -> @Unique helpers + merged IItemExtension#getFoodProperties(ItemStack, LivingEntity) and
//    @Inject on Item#getUseAnimation(ItemStack) RETURN (never called during Bootstrap).

internal fun migrateItemLegacyFoodMixins(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("getFoodProperties")) return source
    if (TargetMembers.hasMethod(W5_ITEM, "isEdible") ||
        TargetMembers.hasMethod(W5_ITEM, "getFoodProperties") ||
        "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/food/FoodProperties;" !in
        TargetMembers.methodDescriptors("net.neoforged.neoforge.common.extensions.IItemExtension", "getFoodProperties") ||
        "(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/UseAnim;" !in
        TargetMembers.methodDescriptors(W5_ITEM, "getUseAnimation")
    ) {
        return source
    }
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (type in parsed.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val targets = parsed.mixinClassTargets(type) ?: continue
        if (targets != listOf(W5_ITEM)) continue
        var foodMethod: MethodDeclaration? = null
        var edibleMethod: MethodDeclaration? = null
        for (method in type.methods) {
            val inject = method.annotations.singleOrNull { parsed.isAnnotation(it, W5_INJECT) } ?: continue
            if (!parsed.isAtHead(inject)) continue
            if (inject.w5Member("cancellable")?.toString() != "true") continue
            if (method.parameters.size != 1) continue
            val sel = when (val me = inject.w5Member("method")) {
                is ArrayInitializerExpr -> me.values.singleOrNull()?.let(::w5StringValue)
                else -> w5StringValue(me)
            } ?: continue
            val retDesc = parsed.callbackReturnDescriptor(method.parameters[0].type) ?: continue
            when {
                (sel == "getFoodProperties" || sel.startsWith("getFoodProperties(")) &&
                    retDesc == "Lnet/minecraft/world/food/FoodProperties;" -> foodMethod = method
                (sel == "isEdible" || sel.startsWith("isEdible(")) &&
                    (retDesc == "Z" || retDesc == "Ljava/lang/Boolean;") -> edibleMethod = method
            }
        }
        val food = foodMethod ?: continue
        val foodHelperBody = rewriteCirOnlyReturnBody(parsed, food, "null") ?: continue
        val edibleHelperBody = if (edibleMethod != null) {
            rewriteCirOnlyReturnBody(parsed, edibleMethod, "null") ?: continue
        } else null
        val nl = if (source.contains("\r\n")) "\r\n" else "\n"
        val foodHelper = buildString {
            append("@org.spongepowered.asm.mixin.Unique").append(nl)
            append("    private net.minecraft.world.food.FoodProperties modporter\$legacyFoodProperties() ")
            append(foodHelperBody)
        }
        edits += parsed.replace(food, foodHelper) ?: continue
        if (edibleMethod != null && edibleHelperBody != null) {
            val edibleHelper = buildString {
                append("@org.spongepowered.asm.mixin.Unique").append(nl)
                append("    private Boolean modporter\$legacyIsEdible() ")
                append(edibleHelperBody)
            }
            edits += parsed.replace(edibleMethod, edibleHelper) ?: continue
        }
        val edibleFoodGuard = if (edibleMethod != null) {
            """
        if (Boolean.FALSE.equals(this.modporter${'$'}legacyIsEdible())) {
            return null;
        }"""
        } else ""
        val edibleAnimGuard = if (edibleMethod != null) {
            """
        if (Boolean.FALSE.equals(this.modporter${'$'}legacyIsEdible())) {
            if (base == net.minecraft.world.item.UseAnim.EAT) {
                cir.setReturnValue(net.minecraft.world.item.UseAnim.NONE);
            }
            return;
        }"""
        } else ""
        val bridgeBlock = buildString {
            append(nl).append(nl)
            append("    public net.minecraft.world.food.FoodProperties getFoodProperties(").append(nl)
            append("            net.minecraft.world.item.ItemStack stack,").append(nl)
            append("            net.minecraft.world.entity.LivingEntity entity) {")
            append(edibleFoodGuard.replace("\n", nl)).append(nl)
            append("        net.minecraft.world.food.FoodProperties food = this.modporter\$legacyFoodProperties();").append(nl)
            append("        if (food != null) {").append(nl)
            append("            return food;").append(nl)
            append("        }").append(nl)
            append("        return stack.get(net.minecraft.core.component.DataComponents.FOOD);").append(nl)
            append("    }").append(nl).append(nl)
            append("    @org.spongepowered.asm.mixin.injection.Inject(").append(nl)
            append("            method = \"getUseAnimation(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/UseAnim;\",").append(nl)
            append("            at = @org.spongepowered.asm.mixin.injection.At(\"RETURN\"),").append(nl)
            append("            cancellable = true)").append(nl)
            append("    private void modporter\$legacyFoodUseAnimation(").append(nl)
            append("            net.minecraft.world.item.ItemStack stack,").append(nl)
            append("            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.item.UseAnim> cir) {").append(nl)
            append("        net.minecraft.world.item.UseAnim base = cir.getReturnValue();")
            append(edibleAnimGuard.replace("\n", nl)).append(nl)
            append("        if (base == net.minecraft.world.item.UseAnim.NONE && this.modporter\$legacyFoodProperties() != null) {").append(nl)
            append("            cir.setReturnValue(net.minecraft.world.item.UseAnim.EAT);").append(nl)
            append("        }").append(nl)
            append("    }").append(nl)
        }
        val closeBrace = parsed.range(type)?.last ?: continue
        edits += W5Edit(closeBrace, closeBrace, bridgeBlock)
    }
    return applyW5Edits(source, edits) ?: source
}

private fun rewriteCirOnlyReturnBody(parsed: W5Source, method: MethodDeclaration, defaultReturn: String): String? {
    val body = method.body.orElse(null) ?: return null
    val cirName = method.parameters[0].nameAsString
    val bodyRange = parsed.range(body) ?: return null
    val localEdits = mutableListOf<W5Edit>()
    for (use in body.findAll(NameExpr::class.java)) {
        if (use.nameAsString != cirName) continue
        val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.orElse(null) !== use || call.nameAsString != "setReturnValue" || call.arguments.size != 1) {
            return null
        }
        val argText = parsed.text(call.arguments.single()) ?: return null
        val r = parsed.range(call) ?: return null
        localEdits += W5Edit(r.first - bodyRange.first, r.last + 1 - bodyRange.first, "return $argText")
    }
    for (ret in body.findAll(ReturnStmt::class.java)) {
        var parent: Node? = ret.parentNode.orElse(null)
        var own = true
        while (parent != null && parent !== method) {
            if (parent is TypeDeclaration<*> || parent is ObjectCreationExpr ||
                parent is com.github.javaparser.ast.expr.LambdaExpr
            ) {
                own = false
                break
            }
            parent = parent.parentNode.orElse(null)
        }
        if (!own) continue
        if (ret.expression.isEmpty) {
            val r = parsed.range(ret) ?: return null
            localEdits += W5Edit(r.first - bodyRange.first, r.last + 1 - bodyRange.first, "return $defaultReturn;")
        }
    }
    val rawBody = parsed.source.substring(bodyRange.first, bodyRange.last + 1)
    var rewritten = applyW5Edits(rawBody, localEdits) ?: return null
    val lastStmt = body.statements.lastOrNull()
    if (lastStmt !is ReturnStmt) {
        val insertPos = rewritten.lastIndexOf('}')
        if (insertPos < 0) return null
        val nl = if (parsed.source.contains("\r\n")) "\r\n" else "\n"
        rewritten = rewritten.substring(0, insertPos) + "    return $defaultReturn;$nl    " + rewritten.substring(insertPos)
    }
    return rewritten
}

// ---------------------------------------------------------------------------------------------
// 7. LivingEntityRenderer#setupRotations (and subclass/compatible renderers): 1.21.1 appended a
//    trailing `float scale` parameter.

internal fun migrateLivingEntityRendererSetupRotationsMixin(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("\"setupRotations\"")) return source
    if (!LegacyMembers.declaresMethod(W5_LIVING_ENTITY_RENDERER, "setupRotations", W5_LEGACY_SETUP_ROTATIONS_DESC) ||
        W5_NATIVE_SETUP_ROTATIONS_DESC !in TargetMembers.methodDescriptors(W5_LIVING_ENTITY_RENDERER, "setupRotations")
    ) {
        return source
    }
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (type in parsed.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        if (type.annotations.none { parsed.isAnnotation(it, W5_MIXIN) }) continue
        for (method in type.methods) {
            val inject = method.annotations.singleOrNull { parsed.isAnnotation(it, W5_INJECT) } ?: continue
            val methodExpr = inject.w5Member("method") ?: continue
            val selector = when (methodExpr) {
                is ArrayInitializerExpr -> methodExpr.values.singleOrNull()?.let(::w5StringValue)
                else -> w5StringValue(methodExpr)
            } ?: continue
            if (selector != "setupRotations") continue
            val params = method.parameters
            if (params.size != 6 || params.any { it.isVarArgs }) continue
            if (parsed.descriptor(params[0].type) != "Lnet/minecraft/world/entity/LivingEntity;" ||
                parsed.descriptor(params[1].type) != "Lcom/mojang/blaze3d/vertex/PoseStack;" ||
                parsed.descriptor(params[2].type) != "F" ||
                parsed.descriptor(params[3].type) != "F" ||
                parsed.descriptor(params[4].type) != "F" ||
                !parsed.isCallbackInfo(params[5].type)
            ) {
                continue
            }
            val taken = params.map { it.nameAsString }.toSet()
            val scaleName = w5UniqueLocal("modporterScale", taken)
            edits += parsed.insertBefore(params[5], "float $scaleName, ") ?: continue
        }
    }
    return applyW5Edits(source, edits) ?: source
}

// ---------------------------------------------------------------------------------------------
// 8. Disambiguate bare `@Inject(method = "name")` selectors using handler parameter types:
//    - Case A: overloaded target method present in TargetMembers.
//    - Case B: generic Behavior<E> lifecycle/bridge methods on any target class.

internal fun disambiguateBareMixinInjectorSelectors(source: String): String {
    if (!source.contains("@Mixin") || !source.contains("@Inject")) return source
    val parsed = parseW5Source(source) ?: return source
    val edits = mutableListOf<W5Edit>()
    for (type in parsed.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val targets = parsed.mixinClassTargets(type) ?: continue
        for (method in type.methods) {
            val inject = method.annotations.singleOrNull { parsed.isAnnotation(it, W5_INJECT) } ?: continue
            val params = method.parameters
            if (params.any { it.isVarArgs }) continue
            if (params.any { p -> p.annotations.any { parsed.isAnnotation(it, W5_LOCAL) } }) continue
            val cbIdx = params.indexOfFirst { parsed.isCallbackInfo(it.type) || parsed.isCallbackInfoReturnable(it.type) }
            if (cbIdx <= 0) continue // Never guess for 0-param handlers
            val returnDesc = parsed.callbackReturnDescriptor(params[cbIdx].type) ?: continue
            val mirroredDescs = mutableListOf<String>()
            var allResolved = true
            for (p in params.take(cbIdx)) {
                val d = parsed.descriptor(p.type)
                if (d == null) { allResolved = false; break }
                mirroredDescs += d
            }
            if (!allResolved) continue
            val fullDesc = "(${mirroredDescs.joinToString("")})$returnDesc"
            val methodExpr = inject.w5Member("method") ?: continue
            val selectorNodes: List<Expression> = when (methodExpr) {
                is ArrayInitializerExpr -> methodExpr.values.toList()
                else -> listOf(methodExpr)
            }
            for (selNode in selectorNodes) {
                val bare = w5StringValue(selNode) ?: continue
                if ('(' in bare || ';' in bare) continue
                val qualifyByTargetMembers = targets.all { TargetMembers.hasClass(it) } &&
                    targets.any { TargetMembers.methodDescriptors(it, bare).size > 1 } &&
                    targets.all { fullDesc in TargetMembers.methodDescriptors(it, bare) }
                val qualifyByBehaviorBridge = !qualifyByTargetMembers &&
                    isBehaviorBridgeSignature(bare, mirroredDescs, returnDesc)
                if (qualifyByTargetMembers || qualifyByBehaviorBridge) {
                    edits += parsed.replace(selNode, w5JavaString("$bare$fullDesc")) ?: continue
                }
            }
        }
    }
    return applyW5Edits(source, edits) ?: source
}

private fun isBehaviorBridgeSignature(name: String, paramDescs: List<String>, returnDesc: String): Boolean {
    val (expectedCount, expectedRet) = W5_BEHAVIOR_SIGNATURES[name] ?: return false
    if (paramDescs.size != expectedCount || returnDesc != expectedRet) return false
    if (paramDescs[0] != "Lnet/minecraft/server/level/ServerLevel;") return false
    if (!paramDescs[1].startsWith("L") || !paramDescs[1].endsWith(";") || '/' !in paramDescs[1]) return false
    if (expectedCount == 3 && paramDescs[2] != "J") return false
    return true
}
