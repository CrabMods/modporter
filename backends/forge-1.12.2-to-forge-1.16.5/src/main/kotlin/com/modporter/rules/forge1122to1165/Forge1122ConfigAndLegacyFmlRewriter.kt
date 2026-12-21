package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.isRegularFile

/**
 * Generic 1.12.2 -> 1.16.5 rewriter for legacy `net.minecraftforge.common.config.*` Configuration,
 * `DefaultGuiFactory`/`GuiConfig` mod config screens, legacy `FMLCommonHandler`/`FMLClientHandler`
 * /`FMLPreInitializationEvent` environment lookups, deprecated server-unsafe `I18n.translateToLocal`,
 * `LootTableList`, and `GameRegistry.addSmelting`/`OreDictionary.registerOre` datagen extraction.
 */
internal object Forge1122ConfigAndLegacyFmlRewriter {

    private val prettyJson = Json { prettyPrint = true }

    data class SmeltingRecipeSpec(
        val inputItemId: String,
        val outputItemId: String,
        val xp: Double,
    )

    data class Collected(
        val needsLegacyConfig: Boolean,
        val smeltingRecipes: List<SmeltingRecipeSpec>,
        val oreDictTags: Map<String, Map<String, Boolean>>,
        val needsLegacyLoader: Boolean = false,
        val needsAsmDataTable: Boolean = false,
        val needsLaunchCoremod: Boolean = false,
        val needsLegacyDataFixer: Boolean = false,
        val needsGuiConfig: Boolean = false,
        val needsLegacyBlockEnums: Boolean = false,
        val needsVersioningBridge: Boolean = false,
        val eventBusRegisteredKeys: MutableSet<String> = linkedSetOf(),
    )

    private fun normalizedEventListenerKey(cu: CompilationUnit, call: MethodCallExpr, arg: Expression): String? {
        val unwrapped = unwrapExpr(arg)
        val enclosingFqn = enclosingTypeFqn(cu, call)
        return when (unwrapped) {
            is ObjectCreationExpr -> if (unwrapped.arguments.isEmpty() && unwrapped.anonymousClassBody.isEmpty) {
                "new:${Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, unwrapped.type)}"
            } else {
                null
            }
            is com.github.javaparser.ast.expr.ClassExpr -> {
                val t = unwrapped.type as? ClassOrInterfaceType ?: return null
                "cls:${Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, t)}"
            }
            is ThisExpr -> "this:$enclosingFqn"
            is FieldAccessExpr -> "field:${unwrapped.scope.toString().substringAfterLast('.')}.${unwrapped.nameAsString}"
            is NameExpr -> {
                val name = unwrapped.nameAsString
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val ctor = if (method == null) call.findAncestor(ConstructorDeclaration::class.java).orElse(null) else null
                val callableNode: Node? = method ?: ctor
                val callableName = method?.nameAsString ?: ctor?.nameAsString ?: "<init>"
                val params = method?.parameters ?: ctor?.parameters
                if (callableNode != null) {
                    val varDecl = callableNode.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == name }
                    if (varDecl != null) {
                        val init = varDecl.initializer.orElse(null)?.let(::unwrapExpr)
                        if (init is ObjectCreationExpr && init.arguments.isEmpty() && init.anonymousClassBody.isEmpty) {
                            return "new:${Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, init.type)}"
                        }
                        return "local:$enclosingFqn#$callableName:$name"
                    }
                    if (params?.any { it.nameAsString == name } == true) {
                        return "local:$enclosingFqn#$callableName:$name"
                    }
                }
                "field:$enclosingFqn.$name"
            }
            else -> null
        }
    }

    private data class RegHelperSig(
        val targetParamIdx: Int,
        val nameParamIdx: Int,
        val itemParamIdx: Int? = null,
        val passesNullItem: Boolean = false,
    )

    private data class CtorRegSig(val nameParamIdx: Int)

    private data class ResolvedItemId(val id: String, val proven: Boolean)

    private fun enclosingTypeFqn(cu: CompilationUnit, node: Node): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val parts = mutableListOf<String>()
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is ClassOrInterfaceDeclaration -> parts.add(0, cur.nameAsString)
                is EnumDeclaration -> parts.add(0, cur.nameAsString)
            }
            cur = cur.parentNode.orElse(null)
        }
        val nested = parts.joinToString(".")
        return when {
            pkg.isEmpty() -> nested
            nested.isEmpty() -> pkg
            else -> "$pkg.$nested"
        }
    }

    private fun unwrapExpr(expr: Expression): Expression {
        var cur = expr
        while (true) {
            cur = when (cur) {
                is EnclosedExpr -> cur.inner
                is CastExpr -> cur.expression
                else -> return cur
            }
        }
    }

    private fun rootScopeExpr(expr: Expression): Expression {
        var cur = unwrapExpr(expr)
        while (cur is MethodCallExpr && cur.scope.isPresent) {
            cur = unwrapExpr(cur.scope.get())
        }
        return cur
    }

    private fun extractFieldKeys(expr: Expression): Pair<String?, String?> = when (val unwrapped = unwrapExpr(expr)) {
        is FieldAccessExpr -> "${unwrapped.scope.toString().substringAfterLast('.')}.${unwrapped.nameAsString}" to unwrapped.nameAsString
        is NameExpr -> null to unwrapped.nameAsString
        else -> null to null
    }

    private fun normalizeRegistryId(raw: String, defaultModId: String): String {
        val s = raw.trim().lowercase(Locale.ROOT)
        return if (':' in s) s else "$defaultModId:$s"
    }

    private fun collectSimpleStringConstants(units: List<Pair<Path, CompilationUnit>>): Map<String, String> {
        val rawExprs = LinkedHashMap<String, Triple<String, CompilationUnit, Expression>>()
        val simpleCounts = HashMap<String, Int>()
        val simpleToFqn = LinkedHashMap<String, String>()
        for ((_, cu) in units) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = enclosingTypeFqn(cu, cls)
                for (field in cls.fields) {
                    if (!(cls.isInterface || (field.isStatic && field.isFinal))) continue
                    val t = field.commonType.asString().substringAfterLast('.')
                    if (t != "String") continue
                    for (v in field.variables) {
                        val init = v.initializer.orElse(null) ?: continue
                        val fullKey = "$clsFqn.${v.nameAsString}"
                        rawExprs[fullKey] = Triple(clsFqn, cu, init)
                        val simpleKey = "${cls.nameAsString}.${v.nameAsString}"
                        simpleCounts[simpleKey] = (simpleCounts[simpleKey] ?: 0) + 1
                        simpleToFqn[simpleKey] = fullKey
                    }
                }
            }
        }
        val resolved = LinkedHashMap<String, String>()
        for (pass in 1..4) {
            var progressed = false
            for ((fullKey, entry) in rawExprs) {
                if (fullKey in resolved) continue
                val value = extractStaticString(entry.third, entry.first, resolved) ?: continue
                resolved[fullKey] = value
                progressed = true
            }
            for ((simpleKey, count) in simpleCounts) {
                if (count == 1) {
                    val fullKey = simpleToFqn[simpleKey] ?: continue
                    val value = resolved[fullKey] ?: continue
                    resolved.putIfAbsent(simpleKey, value)
                }
            }
            if (!progressed) break
        }
        return resolved
    }

    private fun extractStaticString(
        expr: Expression,
        enclosingFqn: String,
        stringConsts: Map<String, String>,
        depth: Int = 0,
    ): String? {
        if (depth > 8) return null
        return when (val e = unwrapExpr(expr)) {
            is StringLiteralExpr -> e.asString()
            is BinaryExpr -> if (e.operator == BinaryExpr.Operator.PLUS) {
                val left = extractStaticString(e.left, enclosingFqn, stringConsts, depth + 1) ?: return null
                val right = extractStaticString(e.right, enclosingFqn, stringConsts, depth + 1) ?: return null
                left + right
            } else {
                null
            }
            is NameExpr -> if (enclosingFqn.isNotEmpty()) stringConsts["$enclosingFqn.${e.nameAsString}"] else null
            is FieldAccessExpr -> {
                val full = "${e.scope}.${e.nameAsString}"
                stringConsts[full] ?: stringConsts["${e.scope.toString().substringAfterLast('.')}.${e.nameAsString}"]
            }
            else -> null
        }
    }

    private fun extractRegistryIdFromSetRegistryNameArgs(
        args: List<Expression>,
        defaultModId: String,
        enclosingFqn: String,
        stringConsts: Map<String, String>,
    ): String? {
        return when (args.size) {
            1 -> {
                when (val a = unwrapExpr(args[0])) {
                    is ObjectCreationExpr -> if (a.type.nameAsString.endsWith("ResourceLocation")) {
                        when (a.arguments.size) {
                            1 -> extractStaticString(a.getArgument(0), enclosingFqn, stringConsts)
                                ?.let { normalizeRegistryId(it, defaultModId) }
                            2 -> {
                                val path = extractStaticString(a.getArgument(1), enclosingFqn, stringConsts) ?: return null
                                val ns = extractStaticString(a.getArgument(0), enclosingFqn, stringConsts) ?: defaultModId
                                "${ns.lowercase(Locale.ROOT)}:${path.lowercase(Locale.ROOT)}"
                            }
                            else -> null
                        }
                    } else {
                        null
                    }
                    is MethodCallExpr -> if (a.nameAsString in setOf("of", "tryCreate")) {
                        when (a.arguments.size) {
                            1 -> extractStaticString(a.getArgument(0), enclosingFqn, stringConsts)
                                ?.let { normalizeRegistryId(it, defaultModId) }
                            2 -> {
                                val path = extractStaticString(a.getArgument(1), enclosingFqn, stringConsts) ?: return null
                                val ns = extractStaticString(a.getArgument(0), enclosingFqn, stringConsts) ?: defaultModId
                                "${ns.lowercase(Locale.ROOT)}:${path.lowercase(Locale.ROOT)}"
                            }
                            else -> null
                        }
                    } else {
                        null
                    }
                    else -> extractStaticString(a, enclosingFqn, stringConsts)
                        ?.let { normalizeRegistryId(it, defaultModId) }
                }
            }
            2 -> {
                val path = extractStaticString(args[1], enclosingFqn, stringConsts) ?: return null
                val ns = extractStaticString(args[0], enclosingFqn, stringConsts) ?: defaultModId
                "${ns.lowercase(Locale.ROOT)}:${path.lowercase(Locale.ROOT)}"
            }
            else -> null
        }
    }

    private fun endsWithColonExpr(expr: Expression): Boolean = when (val e = unwrapExpr(expr)) {
        is StringLiteralExpr -> e.asString().endsWith(":")
        is BinaryExpr -> e.operator == BinaryExpr.Operator.PLUS && endsWithColonExpr(e.right)
        else -> false
    }

    private fun paramIdxOfStringExpr(expr: Expression, paramIndexByName: Map<String, Int>): Int? =
        when (val e = unwrapExpr(expr)) {
            is NameExpr -> paramIndexByName[e.nameAsString]
            is MethodCallExpr -> if (e.scope.isPresent && e.nameAsString in setOf("toLowerCase", "trim")) {
                paramIdxOfStringExpr(e.scope.get(), paramIndexByName)
            } else {
                null
            }
            is BinaryExpr -> if (e.operator == BinaryExpr.Operator.PLUS && endsWithColonExpr(e.left)) {
                paramIdxOfStringExpr(e.right, paramIndexByName)
            } else {
                null
            }
            else -> null
        }

    private fun extractRegistryNameParamIndex(call: MethodCallExpr, paramIndexByName: Map<String, Int>): Int? {
        if (call.nameAsString != "setRegistryName") return null
        return when (call.arguments.size) {
            1 -> when (val a = unwrapExpr(call.getArgument(0))) {
                is ObjectCreationExpr -> if (a.type.nameAsString.endsWith("ResourceLocation") && a.arguments.isNotEmpty()) {
                    paramIdxOfStringExpr(a.arguments.last(), paramIndexByName)
                } else {
                    null
                }
                is MethodCallExpr -> if (a.nameAsString in setOf("of", "tryCreate") && a.arguments.isNotEmpty()) {
                    paramIdxOfStringExpr(a.arguments.last(), paramIndexByName)
                } else {
                    null
                }
                else -> paramIdxOfStringExpr(a, paramIndexByName)
            }
            2 -> paramIdxOfStringExpr(call.getArgument(1), paramIndexByName)
            else -> null
        }
    }

    private fun lookupHelperSig(
        helperSigsByOwner: Map<Triple<String, String, Int>, RegHelperSig>,
        helperSigsBySimpleOwner: Map<Triple<String, String, Int>, RegHelperSig>,
        unambiguousHelperSigs: Map<Pair<String, Int>, RegHelperSig>,
        enclosingFqn: String,
        call: MethodCallExpr,
    ): RegHelperSig? {
        val name = call.nameAsString
        val arity = call.arguments.size
        val scopeSimple = call.scope.orElse(null)?.let { rootScopeExpr(it).toString().substringAfterLast('.') }
        if (scopeSimple == null || scopeSimple == enclosingFqn.substringAfterLast('.')) {
            helperSigsByOwner[Triple(enclosingFqn, name, arity)]?.let { return it }
        }
        if (scopeSimple != null) {
            helperSigsBySimpleOwner[Triple(scopeSimple, name, arity)]?.let { return it }
        }
        return unambiguousHelperSigs[name to arity]
    }

    fun scanProject(
        units: List<Pair<Path, CompilationUnit>>,
        metadata: Forge1122ModMetadata,
    ): Collected {
        var needsConfig = false
        val stringConsts = collectSimpleStringConstants(units)
        val helperSigsByOwner = LinkedHashMap<Triple<String, String, Int>, RegHelperSig>()
        val helperSigsBySimpleOwner = LinkedHashMap<Triple<String, String, Int>, RegHelperSig>()
        val ctorSigsByOwner = LinkedHashMap<Pair<String, Int>, CtorRegSig>()
        val ctorSigsBySimpleOwner = LinkedHashMap<Pair<String, Int>, CtorRegSig>()

        fun rebuildSimpleAndUnambiguousHelpers(): Map<Pair<String, Int>, RegHelperSig> {
            helperSigsBySimpleOwner.clear()
            val bySimpleGrouped = helperSigsByOwner.entries.groupBy {
                Triple(it.key.first.substringAfterLast('.'), it.key.second, it.key.third)
            }
            for ((k, entries) in bySimpleGrouped) {
                val distinct = entries.map { it.value }.distinct()
                if (distinct.size == 1) helperSigsBySimpleOwner[k] = distinct.first()
            }
            val byNameArity = helperSigsByOwner.entries.groupBy { it.key.second to it.key.third }
            val unambiguous = LinkedHashMap<Pair<String, Int>, RegHelperSig>()
            for ((k, entries) in byNameArity) {
                val distinctCore = entries.map { it.value.targetParamIdx to it.value.nameParamIdx }.distinct()
                if (distinctCore.size == 1 && entries.map { it.value }.distinct().size == 1) {
                    unambiguous[k] = entries.first().value
                }
            }
            return unambiguous
        }

        fun rebuildSimpleCtors() {
            ctorSigsBySimpleOwner.clear()
            val grouped = ctorSigsByOwner.entries.groupBy { it.key.first.substringAfterLast('.') to it.key.second }
            for ((k, entries) in grouped) {
                val distinct = entries.map { it.value }.distinct()
                if (distinct.size == 1) ctorSigsBySimpleOwner[k] = distinct.first()
            }
        }

        // Phase A: discover direct & delegating block/item registration helper methods and constructors
        for ((_, cu) in units) {
            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val cls = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val clsFqn = enclosingTypeFqn(cu, cls)
                val paramIndexByName = method.parameters.mapIndexed { idx, p -> p.nameAsString to idx }.toMap()
                for (call in method.findAll(MethodCallExpr::class.java)) {
                    val scopeNode = call.scope.orElse(null) ?: continue
                    val rootScope = rootScopeExpr(scopeNode) as? NameExpr ?: continue
                    val targetIdx = paramIndexByName[rootScope.nameAsString] ?: continue
                    val nameIdx = extractRegistryNameParamIndex(call, paramIndexByName) ?: continue
                    val targetTypeSimple = method.parameters[targetIdx].typeAsString.substringAfterLast('.')
                    val itemIdx = if ("Block" in targetTypeSimple) {
                        method.parameters.indexOfFirst { idxParam ->
                            idxParam !== method.parameters[targetIdx] &&
                                "Item" in idxParam.typeAsString.substringAfterLast('.')
                        }.takeIf { it >= 0 }
                    } else null
                    helperSigsByOwner[Triple(clsFqn, method.nameAsString, method.parameters.size)] = RegHelperSig(
                        targetParamIdx = targetIdx,
                        nameParamIdx = nameIdx,
                        itemParamIdx = itemIdx,
                        passesNullItem = false,
                    )
                    break
                }
            }
            for (ctor in cu.findAll(ConstructorDeclaration::class.java)) {
                val cls = ctor.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val clsFqn = enclosingTypeFqn(cu, cls)
                val paramIndexByName = ctor.parameters.mapIndexed { idx, p -> p.nameAsString to idx }.toMap()
                for (call in ctor.findAll(MethodCallExpr::class.java)) {
                    val rootScope = call.scope.orElse(null)?.let { rootScopeExpr(it) }
                    if (rootScope != null && rootScope !is ThisExpr) continue
                    val nameIdx = extractRegistryNameParamIndex(call, paramIndexByName) ?: continue
                    ctorSigsByOwner[clsFqn to ctor.parameters.size] = CtorRegSig(nameIdx)
                    break
                }
            }
        }
        var unambiguousHelpers = rebuildSimpleAndUnambiguousHelpers()
        rebuildSimpleCtors()

        for (pass in 1..3) {
            var grew = false
            for ((_, cu) in units) {
                for (method in cu.findAll(MethodDeclaration::class.java)) {
                    val cls = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val clsFqn = enclosingTypeFqn(cu, cls)
                    val outerKey = Triple(clsFqn, method.nameAsString, method.parameters.size)
                    if (outerKey in helperSigsByOwner) continue
                    val paramIndexByName = method.parameters.mapIndexed { idx, p -> p.nameAsString to idx }.toMap()
                    for (call in method.findAll(MethodCallExpr::class.java)) {
                        val innerSig = lookupHelperSig(
                            helperSigsByOwner,
                            helperSigsBySimpleOwner,
                            unambiguousHelpers,
                            clsFqn,
                            call,
                        ) ?: continue
                        val targetArg = unwrapExpr(call.getArgument(innerSig.targetParamIdx)) as? NameExpr ?: continue
                        val nameArg = unwrapExpr(call.getArgument(innerSig.nameParamIdx)) as? NameExpr ?: continue
                        val targetIdx = paramIndexByName[targetArg.nameAsString] ?: continue
                        val nameIdx = paramIndexByName[nameArg.nameAsString] ?: continue
                        val delegatedItemArg = innerSig.itemParamIdx?.let { unwrapExpr(call.getArgument(it)) }
                        val passesNullItem = innerSig.passesNullItem || delegatedItemArg is NullLiteralExpr
                        val mappedItemIdx = if (!passesNullItem) {
                            (delegatedItemArg as? NameExpr)?.let { paramIndexByName[it.nameAsString] }
                                ?: if ("Block" in method.parameters[targetIdx].typeAsString.substringAfterLast('.')) {
                                    method.parameters.indexOfFirst { idxParam ->
                                        idxParam !== method.parameters[targetIdx] &&
                                            "Item" in idxParam.typeAsString.substringAfterLast('.')
                                    }.takeIf { it >= 0 }
                                } else null
                        } else null
                        helperSigsByOwner[outerKey] = RegHelperSig(
                            targetParamIdx = targetIdx,
                            nameParamIdx = nameIdx,
                            itemParamIdx = mappedItemIdx,
                            passesNullItem = passesNullItem,
                        )
                        grew = true
                        break
                    }
                }
                for (ctor in cu.findAll(ConstructorDeclaration::class.java)) {
                    val cls = ctor.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val clsFqn = enclosingTypeFqn(cu, cls)
                    val outerKey = clsFqn to ctor.parameters.size
                    if (outerKey in ctorSigsByOwner) continue
                    val paramIndexByName = ctor.parameters.mapIndexed { idx, p -> p.nameAsString to idx }.toMap()
                    for (ecis in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                        val arity = ecis.arguments.size
                        val innerCtor = if (ecis.isThis) {
                            ctorSigsByOwner[clsFqn to arity]
                        } else {
                            cls.extendedTypes.firstOrNull()?.nameAsString?.substringAfterLast('.')
                                ?.let { supSimple -> ctorSigsBySimpleOwner[supSimple to arity] }
                        } ?: continue
                        val nameArg = unwrapExpr(ecis.getArgument(innerCtor.nameParamIdx)) as? NameExpr ?: continue
                        val nameIdx = paramIndexByName[nameArg.nameAsString] ?: continue
                        ctorSigsByOwner[outerKey] = CtorRegSig(nameIdx)
                        grew = true
                        break
                    }
                }
            }
            if (!grew) break
            unambiguousHelpers = rebuildSimpleAndUnambiguousHelpers()
            rebuildSimpleCtors()
        }

        // Phase B: discover item/block field -> registry id bindings (constructors lower-priority, explicit registration higher-priority)
        val qualifiedFieldToItemId = LinkedHashMap<String, String>()
        val fieldToItemId = LinkedHashMap<String, String>()
        val blockOnlyQualifiedFields = HashSet<String>()
        val registeredItemIds = HashSet<String>()

        fun recordBinding(qualKey: String?, simpleKey: String?, id: String, isNullItemBlock: Boolean) {
            if (qualKey != null) qualifiedFieldToItemId[qualKey] = id
            if (simpleKey != null) fieldToItemId[simpleKey] = id
            if (isNullItemBlock) {
                if (qualKey != null) blockOnlyQualifiedFields += qualKey
            } else {
                registeredItemIds += id
                if (qualKey != null) blockOnlyQualifiedFields -= qualKey
            }
        }

        fun bindFromInitOrAssign(
            targetQualKey: String?,
            targetSimpleKey: String?,
            valueExpr: Expression,
            enclosingFqn: String,
        ) {
            val unwrapped = unwrapExpr(valueExpr)
            var cur: Expression? = unwrapped
            while (cur is MethodCallExpr) {
                if (cur.nameAsString == "setRegistryName") {
                    extractRegistryIdFromSetRegistryNameArgs(cur.arguments, metadata.modId, enclosingFqn, stringConsts)
                        ?.let { id ->
                            recordBinding(targetQualKey, targetSimpleKey, id, isNullItemBlock = false)
                            return
                        }
                }
                cur = cur.scope.orElse(null)?.let(::unwrapExpr)
            }
            val rootExpr = rootScopeExpr(unwrapped)
            if (rootExpr is ObjectCreationExpr) {
                val createdSimple = rootExpr.type.nameAsString.substringAfterLast('.')
                val ctorSig = ctorSigsBySimpleOwner[createdSimple to rootExpr.arguments.size]
                if (ctorSig != null) {
                    val rawName = extractStaticString(rootExpr.getArgument(ctorSig.nameParamIdx), enclosingFqn, stringConsts)
                    if (rawName != null) {
                        recordBinding(targetQualKey, targetSimpleKey, normalizeRegistryId(rawName, metadata.modId), isNullItemBlock = false)
                        return
                    }
                }
            }
            if (unwrapped is MethodCallExpr) {
                val sig = lookupHelperSig(helperSigsByOwner, helperSigsBySimpleOwner, unambiguousHelpers, enclosingFqn, unwrapped)
                if (sig != null) {
                    val rawName = extractStaticString(unwrapped.getArgument(sig.nameParamIdx), enclosingFqn, stringConsts)
                    if (rawName != null) {
                        val isNullItem = sig.passesNullItem || (sig.itemParamIdx != null && unwrapped.getArgument(sig.itemParamIdx) is NullLiteralExpr)
                        recordBinding(targetQualKey, targetSimpleKey, normalizeRegistryId(rawName, metadata.modId), isNullItem)
                        return
                    }
                }
                if (unwrapped.arguments.size >= 2) {
                    val second = unwrapped.getArgument(1)
                    if (second.isStringLiteralExpr && "item" in unwrapped.nameAsString.lowercase()) {
                        val id = "${metadata.modId}:${second.asStringLiteralExpr().value.lowercase()}"
                        recordBinding(targetQualKey, targetSimpleKey, id, isNullItemBlock = false)
                    }
                }
            }
        }

        // Lower-priority pass: field initializers and assignments
        for ((_, cu) in units) {
            for (field in cu.findAll(FieldDeclaration::class.java)) {
                val clsFqn = field.findAncestor(ClassOrInterfaceDeclaration::class.java)
                    .map { enclosingTypeFqn(cu, it) }
                    .orElse("")
                val ownerSimple = clsFqn.substringAfterLast('.')
                for (v in field.variables) {
                    val init = v.initializer.orElse(null) ?: continue
                    val qualKey = if (ownerSimple.isNotEmpty()) "$ownerSimple.${v.nameAsString}" else null
                    bindFromInitOrAssign(qualKey, v.nameAsString, init, clsFqn)
                }
            }
            for (assign in cu.findAll(AssignExpr::class.java)) {
                val (qualKey, simpleKey) = extractFieldKeys(assign.target)
                if (simpleKey == null) continue
                val clsFqn = assign.findAncestor(ClassOrInterfaceDeclaration::class.java)
                    .map { enclosingTypeFqn(cu, it) }
                    .orElse("")
                bindFromInitOrAssign(qualKey, simpleKey, assign.value, clsFqn)
            }
        }

        // Higher-priority pass: explicit setRegistryName calls and discovered registration helper calls
        for ((_, cu) in units) {
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val clsFqn = call.findAncestor(ClassOrInterfaceDeclaration::class.java)
                    .map { enclosingTypeFqn(cu, it) }
                    .orElse("")
                val enclosingCallableParams = (call.findAncestor(MethodDeclaration::class.java).orElse(null)?.parameters
                    ?: call.findAncestor(ConstructorDeclaration::class.java).orElse(null)?.parameters)
                    ?.map { it.nameAsString }
                    ?.toSet()
                    .orEmpty()
                if (call.nameAsString == "setRegistryName" && call.scope.isPresent) {
                    val root = rootScopeExpr(call.scope.get())
                    if (root is NameExpr && root.nameAsString in enclosingCallableParams) continue
                    val (qualKey, simpleKey) = extractFieldKeys(root)
                    if (simpleKey != null) {
                        extractRegistryIdFromSetRegistryNameArgs(call.arguments, metadata.modId, clsFqn, stringConsts)
                            ?.let { id -> recordBinding(qualKey, simpleKey, id, isNullItemBlock = false) }
                    }
                    continue
                }
                val sig = lookupHelperSig(helperSigsByOwner, helperSigsBySimpleOwner, unambiguousHelpers, clsFqn, call) ?: continue
                val targetArg = unwrapExpr(call.getArgument(sig.targetParamIdx))
                if (targetArg is NameExpr && targetArg.nameAsString in enclosingCallableParams) continue
                val (qualKey, simpleKey) = extractFieldKeys(targetArg)
                if (simpleKey == null) continue
                val rawName = extractStaticString(call.getArgument(sig.nameParamIdx), clsFqn, stringConsts) ?: continue
                val isNullItem = sig.passesNullItem || (sig.itemParamIdx != null && unwrapExpr(call.getArgument(sig.itemParamIdx)) is NullLiteralExpr)
                recordBinding(qualKey, simpleKey, normalizeRegistryId(rawName, metadata.modId), isNullItem)
            }
        }

        for ((_, cu) in units) {
            val importedStaticItemOwners = cu.imports
                .filter { it.isStatic && it.isAsterisk }
                .map { it.nameAsString }
            if (importedStaticItemOwners.isNotEmpty() && cu.imports.any {
                    it.nameAsString.startsWith("net.minecraftforge.common.config.") ||
                        it.nameAsString.startsWith("net.minecraftforge.fml.client.event.ConfigChangedEvent")
                }
            ) {
                needsConfig = true
            }
        }

        val smelting = mutableListOf<SmeltingRecipeSpec>()
        val oreTags = LinkedHashMap<String, LinkedHashMap<String, Boolean>>()
        val eventBusRegisteredKeys = linkedSetOf<String>()

        for ((_, cu) in units) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val subAnn = cls.annotations.firstOrNull {
                    val n = it.nameAsString
                    n == "EventBusSubscriber" || n == "Mod.EventBusSubscriber" || n.endsWith(".Mod.EventBusSubscriber")
                } ?: continue
                if ("Bus.MOD" !in subAnn.toString()) {
                    eventBusRegisteredKeys += "cls:${enclosingTypeFqn(cu, cls)}"
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "register" || call.arguments.size != 1) continue
                val scopeFa = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                if (scopeFa.nameAsString == "EVENT_BUS" && scopeFa.scope.toString().substringAfterLast('.') == "MinecraftForge") {
                    normalizedEventListenerKey(cu, call, call.getArgument(0))?.let(eventBusRegisteredKeys::add)
                }
            }
        }

        var needsLegacyLoader = false
        var needsAsmDataTable = false
        var needsLaunchCoremod = false
        var needsLegacyDataFixer = false
        var needsGuiConfig = false
        var needsLegacyBlockEnums = false
        var needsVersioningBridge = false

        for ((_, cu) in units) {
            val isFactoryCu = cu.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                cls.extendedTypes.any { it.nameAsString == "DefaultGuiFactory" } ||
                    cls.implementedTypes.any { it.nameAsString == "IModGuiFactory" }
            }
            val cuText = cu.toString()
            if ("BlockLog.EnumAxis" in cuText ||
                "BlockLever.EnumOrientation" in cuText ||
                "BlockChest.Type" in cuText ||
                "ChestBlock.Type" in cuText ||
                cu.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "EnumAxis" }
            ) {
                needsLegacyBlockEnums = true
            }
            if ("LoaderState" in cuText) {
                needsLegacyLoader = true
            }
            for (imp in cu.imports) {
                val n = imp.nameAsString
                when {
                    n.startsWith("net.minecraftforge.fml.common.versioning.") -> needsVersioningBridge = true
                    n == "net.minecraftforge.fml.common.Loader" ||
                        n == "net.minecraftforge.fml.common.LoaderState" ||
                        n.startsWith("net.minecraftforge.fml.common.LoaderState.") ||
                        n == "net.minecraftforge.fml.common.DummyModContainer" ||
                        n == "net.minecraftforge.fml.common.LoadController" ||
                        n == "net.minecraftforge.fml.common.ModMetadata" ||
                        n == "net.minecraftforge.fml.common.API" ||
                        n == "net.minecraftforge.fml.common.event.FMLConstructionEvent" ||
                        n == "net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent" ||
                        n == "net.minecraftforge.fml.client.FMLClientHandler" ||
                        n == "net.minecraftforge.fml.client.FMLFolderResourcePack" ||
                        n == "net.minecraft.client.resources.LegacyV2Adapter" ||
                        n == "net.minecraftforge.common.DimensionManager" -> needsLegacyLoader = true
                    n.startsWith("net.minecraftforge.fml.common.discovery.") -> needsAsmDataTable = true
                    n.startsWith("net.minecraft.launchwrapper.") ||
                        n.startsWith("net.minecraftforge.fml.relauncher.IFMLLoadingPlugin") ||
                        n == "net.minecraftforge.fml.relauncher.IFMLCallHook" ||
                        n == "net.minecraftforge.fml.relauncher.CoreModManager" ||
                        n == "net.minecraftforge.fml.common.launcher.FMLInjectionAndSortingTweaker" ||
                        n.startsWith("net.minecraftforge.fml.common.asm.") -> needsLaunchCoremod = true
                    n.startsWith("net.minecraft.util.datafix.") ||
                        n == "net.minecraftforge.common.util.CompoundDataFixer" ||
                        n == "net.minecraftforge.common.util.ModFixs" -> needsLegacyDataFixer = true
                    (n.startsWith("net.minecraftforge.fml.client.config.") || n == "net.minecraftforge.common.config.ConfigElement" || n == "net.minecraft.client.gui.GuiButton") && !isFactoryCu -> needsGuiConfig = true
                    n.startsWith("net.minecraftforge.common.config.") ||
                        n.startsWith("net.minecraftforge.fml.client.event.ConfigChangedEvent") -> needsConfig = true
                }
            }
            if ("ForgeChunkManager.getConfig" in cuText) {
                needsConfig = true
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                when (call.nameAsString) {
                    "getAsmData", "getASMHarvestedData" -> needsAsmDataTable = true
                    "getDataFixer" -> needsLegacyDataFixer = true
                    "callFuture", "registerReloadListener", "isDimensionRegistered",
                    "getModMetadata", "registerDimension", "getRegisteredDimensions" -> needsLegacyLoader = true
                }
            }
            if (!needsLegacyLoader && cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == "FMLFingerprintViolationEvent"
                }
            ) {
                needsLegacyLoader = true
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val scopeName = call.scope.orElse(null)?.toString()?.substringAfterLast('.')
                if (call.nameAsString == "addSmelting" && scopeName == "GameRegistry" && call.arguments.size >= 3) {
                    val inRes = resolveItemId(
                        call.getArgument(0),
                        metadata.modId,
                        qualifiedFieldToItemId,
                        fieldToItemId,
                        blockOnlyQualifiedFields,
                        registeredItemIds,
                        forItemTag = false,
                    )
                    val outRes = resolveItemId(
                        call.getArgument(1),
                        metadata.modId,
                        qualifiedFieldToItemId,
                        fieldToItemId,
                        blockOnlyQualifiedFields,
                        registeredItemIds,
                        forItemTag = false,
                    )
                    val xp = call.getArgument(2).toString().trimEnd('f', 'F', 'd', 'D').toDoubleOrNull() ?: 0.35
                    if (inRes != null && outRes != null && inRes.proven && outRes.proven) {
                        smelting += SmeltingRecipeSpec(inRes.id, outRes.id, xp)
                    }
                } else if (call.nameAsString == "registerOre" && scopeName == "OreDictionary" && call.arguments.size == 2) {
                    val tagArg = call.getArgument(0)
                    val itemArg = call.getArgument(1)
                    if (tagArg.isStringLiteralExpr) {
                        val resolved = resolveItemId(
                            itemArg,
                            metadata.modId,
                            qualifiedFieldToItemId,
                            fieldToItemId,
                            blockOnlyQualifiedFields,
                            registeredItemIds,
                            forItemTag = true,
                        )
                        if (resolved != null) {
                            val tagId = oreDictNameToForgeTag(tagArg.asStringLiteralExpr().value)
                            oreTags.getOrPut(tagId) { linkedMapOf() }.merge(resolved.id, resolved.proven) { a, b -> a || b }
                        }
                    }
                }
            }
        }

        return Collected(
            needsLegacyConfig = needsConfig,
            smeltingRecipes = smelting,
            oreDictTags = oreTags,
            needsLegacyLoader = needsLegacyLoader,
            needsAsmDataTable = needsAsmDataTable,
            needsLaunchCoremod = needsLaunchCoremod,
            needsLegacyDataFixer = needsLegacyDataFixer,
            needsGuiConfig = needsGuiConfig,
            needsLegacyBlockEnums = needsLegacyBlockEnums,
            needsVersioningBridge = needsVersioningBridge,
            eventBusRegisteredKeys = eventBusRegisteredKeys,
        )
    }

    fun helperPackage(metadata: Forge1122ModMetadata): String =
        metadata.mainModClassFqn?.substringBeforeLast('.', "")?.ifEmpty { null } ?: metadata.group

    private fun resolveBridgePackage(sdkContext: Forge1122SdkContext?, simple: String, localPkg: String): String =
        sdkContext?.bridgePackage(simple, localPkg) ?: localPkg

    fun rewriteUnit(
        cu: CompilationUnit,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        sdkContext: Forge1122SdkContext? = null,
    ): Boolean {
        var changed = false
        val helperPkg = helperPackage(metadata)
        fun pkgOf(simple: String): String = resolveBridgePackage(sdkContext, simple, helperPkg)
        val helperFqn = "${pkgOf("ModporterLegacyConfiguration")}.ModporterLegacyConfiguration"

        // 1. Strip or rewrite DefaultGuiFactory / IModGuiFactory config screen classes
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val isGuiFactory = cls.extendedTypes.any { it.nameAsString == "DefaultGuiFactory" } ||
                cls.implementedTypes.any { it.nameAsString == "IModGuiFactory" }
            if (isGuiFactory) {
                rewriteLegacyGuiFactoryClass(cu, cls)
                changed = true
            }
        }

        // 2. Rewrite net.minecraftforge.common.config.* and ConfigChangedEvent references
        val importsLegacyConfig = cu.imports.any {
            it.nameAsString.startsWith("net.minecraftforge.common.config.") ||
                it.nameAsString.startsWith("net.minecraftforge.fml.client.event.ConfigChangedEvent")
        }
        val usesBlockIProperty = cu.imports.any {
            it.nameAsString == "net.minecraft.block.properties.IProperty" || it.nameAsString == "net.minecraft.state.Property"
        }
        val usesUnqualifiedLegacyConfig = importsLegacyConfig || (
            !usesBlockIProperty && cu.findAll(ClassOrInterfaceType::class.java).any {
                it.nameAsString in setOf("Configuration", "ConfigCategory")
            }
            )
        if (usesUnqualifiedLegacyConfig && collected.needsLegacyConfig) {
            val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val configSubAnnotations = setOf(
                "Comment", "Name", "LangKey", "RangeInt", "RangeDouble",
                "RequiresMcRestart", "RequiresWorldRestart", "Ignore", "SlidingOption",
            )
            val importedConfigSubs = cu.imports.mapNotNull { imp ->
                when {
                    imp.isAsterisk && imp.nameAsString == "net.minecraftforge.common.config.Config" -> "*"
                    imp.nameAsString.startsWith("net.minecraftforge.common.config.Config.") ->
                        imp.nameAsString.removePrefix("net.minecraftforge.common.config.Config.")
                    else -> null
                }
            }.toSet()
            val importsForgeConfigAnnotation = cu.imports.any { imp ->
                !imp.isStatic && (
                    imp.nameAsString == "net.minecraftforge.common.config.Config" ||
                        imp.nameAsString.startsWith("net.minecraftforge.common.config.Config.") ||
                        (imp.isAsterisk && imp.nameAsString == "net.minecraftforge.common.config")
                    )
            }
            for (ann in cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).toList()) {
                val n = ann.nameAsString
                val mappedAnn = when {
                    (n == "Config" && importsForgeConfigAnnotation) || n == "net.minecraftforge.common.config.Config" ->
                        "ModporterLegacyConfiguration.Config"
                    n.startsWith("Config.") && importsForgeConfigAnnotation ->
                        "ModporterLegacyConfiguration.$n"
                    n.startsWith("net.minecraftforge.common.config.Config.") ->
                        "ModporterLegacyConfiguration.Config." + n.removePrefix("net.minecraftforge.common.config.Config.")
                    n in configSubAnnotations && (n in importedConfigSubs || "*" in importedConfigSubs) ->
                        "ModporterLegacyConfiguration.Config.$n"
                    else -> null
                }
                if (mappedAnn != null && mappedAnn != n) {
                    ann.setName(StaticJavaParser.parseName(mappedAnn))
                    changed = true
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                val n = t.nameWithScope
                val replacement = when (n) {
                    "Configuration", "net.minecraftforge.common.config.Configuration" -> "ModporterLegacyConfiguration"
                    "net.minecraftforge.common.config.Config" -> "ModporterLegacyConfiguration.Config"
                    "Config" -> if (importsForgeConfigAnnotation) "ModporterLegacyConfiguration.Config" else null
                    "net.minecraftforge.common.config.Config.Type" -> "ModporterLegacyConfiguration.Config.Type"
                    "Config.Type" -> if (importsForgeConfigAnnotation) "ModporterLegacyConfiguration.Config.Type" else null
                    "ConfigManager", "net.minecraftforge.common.config.ConfigManager" -> "ModporterLegacyConfiguration.ConfigManager"
                    "ConfigCategory", "net.minecraftforge.common.config.ConfigCategory" -> "ModporterLegacyConfiguration.ConfigCategory"
                    "Property", "net.minecraftforge.common.config.Property" -> "ModporterLegacyConfiguration.Property"
                    "Property.Type", "net.minecraftforge.common.config.Property.Type" -> "ModporterLegacyConfiguration.Property.Type"
                    "Type" -> when {
                        "Type" in importedConfigSubs || "*" in importedConfigSubs -> "ModporterLegacyConfiguration.Config.Type"
                        importsLegacyConfig -> "ModporterLegacyConfiguration.Property.Type"
                        else -> null
                    }
                    "ConfigChangedEvent", "net.minecraftforge.fml.client.event.ConfigChangedEvent" ->
                        "ModporterLegacyConfiguration.ConfigChangedEvent"
                    "OnConfigChangedEvent",
                    "ConfigChangedEvent.OnConfigChangedEvent",
                    "net.minecraftforge.fml.client.event.ConfigChangedEvent.OnConfigChangedEvent" ->
                        "ModporterLegacyConfiguration.ConfigChangedEvent.OnConfigChangedEvent"
                    "PostConfigChangedEvent",
                    "ConfigChangedEvent.PostConfigChangedEvent",
                    "net.minecraftforge.fml.client.event.ConfigChangedEvent.PostConfigChangedEvent" ->
                        "ModporterLegacyConfiguration.ConfigChangedEvent.PostConfigChangedEvent"
                    else -> null
                }
                if (replacement != null) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(replacement))
                    changed = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val s = fa.scope.toString()
                if (s == "Property.Type" || s == "net.minecraftforge.common.config.Property.Type") {
                    fa.setScope(StaticJavaParser.parseExpression("ModporterLegacyConfiguration.Property.Type"))
                    changed = true
                } else if (s == "Config.Type" || s == "net.minecraftforge.common.config.Config.Type") {
                    fa.setScope(StaticJavaParser.parseExpression("ModporterLegacyConfiguration.Config.Type"))
                    changed = true
                } else if (s == "Type" && ("Type" in importedConfigSubs || "*" in importedConfigSubs)) {
                    fa.setScope(StaticJavaParser.parseExpression("ModporterLegacyConfiguration.Config.Type"))
                    changed = true
                } else if (s == "Configuration" || s == "net.minecraftforge.common.config.Configuration") {
                    fa.setScope(StaticJavaParser.parseExpression("ModporterLegacyConfiguration"))
                    changed = true
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val s = call.scope.orElse(null)?.toString() ?: continue
                if (s == "ConfigManager" || s == "net.minecraftforge.common.config.ConfigManager") {
                    call.setScope(StaticJavaParser.parseExpression("ModporterLegacyConfiguration.ConfigManager"))
                    changed = true
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.type.nameWithScope == "Configuration" ||
                    oce.type.nameWithScope == "net.minecraftforge.common.config.Configuration"
                ) {
                    oce.setType(StaticJavaParser.parseClassOrInterfaceType("ModporterLegacyConfiguration"))
                    changed = true
                }
            }
            if (cuPkg != pkgOf("ModporterLegacyConfiguration")) {
                cu.addImport(helperFqn)
            }
            cu.imports.removeIf { imp ->
                (imp.nameAsString.startsWith("net.minecraftforge.common.config.") &&
                    imp.nameAsString != "net.minecraftforge.common.config.ConfigElement") ||
                    imp.nameAsString.startsWith("net.minecraftforge.fml.client.event.ConfigChangedEvent")
            }
            changed = true
        }
        if (collected.needsLegacyConfig) {
            val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val s = call.scope.orElse(null)?.toString() ?: continue
                if (call.nameAsString == "getConfig" && call.arguments.isEmpty() &&
                    s.substringAfterLast('.') == "ForgeChunkManager"
                ) {
                    if (cuPkg != pkgOf("ModporterLegacyConfiguration")) {
                        cu.addImport(helperFqn)
                    }
                    call.replace(StaticJavaParser.parseExpression("new $helperFqn((java.io.File) null)"))
                    changed = true
                }
            }
        }

        // 3. Rewrite deprecated server-unsafe `net.minecraft.util.text.translation.I18n`
        val hasLegacyI18n = cu.imports.any { it.nameAsString == "net.minecraft.util.text.translation.I18n" }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = call.scope.orElse(null)?.toString()
            val matchesLegacyI18n = (hasLegacyI18n && scope == "I18n") || scope == "net.minecraft.util.text.translation.I18n"
            if (!matchesLegacyI18n) continue
            if (call.nameAsString in setOf("translateToLocal", "translateToLocalFormatted", "translateToFallback") &&
                call.arguments.isNotEmpty()
            ) {
                val argsText = call.arguments.joinToString(", ") { it.toString() }
                call.replace(StaticJavaParser.parseExpression("(new net.minecraft.util.text.TranslationTextComponent($argsText).getString())"))
                changed = true
            } else if (call.nameAsString == "canTranslate" && call.arguments.size == 1) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.util.text.LanguageMap.getInstance().func_230506_b_(${call.getArgument(0)})"))
                changed = true
            }
        }
        if (hasLegacyI18n) {
            cu.imports.removeIf { it.nameAsString == "net.minecraft.util.text.translation.I18n" }
            changed = true
        }

        // 3b. Rewrite client I18n.format(...) inside non-client packages to server-safe TranslationTextComponent
        val curPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val isClientPkg = curPkg == "client" || curPkg.startsWith("client.") || ".client." in ".$curPkg."
        if (!isClientPkg && cu.imports.any { it.nameAsString == "net.minecraft.client.resources.I18n" }) {
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = call.scope.orElse(null)?.toString()
                if ((scope == "I18n" || scope == "net.minecraft.client.resources.I18n") &&
                    call.nameAsString == "format" &&
                    call.arguments.isNotEmpty()
                ) {
                    val argsText = call.arguments.joinToString(", ") { it.toString() }
                    call.replace(StaticJavaParser.parseExpression("(new net.minecraft.util.text.TranslationTextComponent($argsText).getString())"))
                    changed = true
                }
            }
            val remainingTxt = cu.types.joinToString("\n") { it.toString() }
            if (!Regex("""\bI18n\b""").containsMatchIn(remainingTxt)) {
                cu.imports.removeIf { it.nameAsString == "net.minecraft.client.resources.I18n" }
            }
        }

        // 4. Rewrite legacy FML helpers, Minecraft.getMinecraft(), renderEngine/effectRenderer, LootTableList, GameRegistry/OreDict (bottom-up so inner lambda calls rewrite before outer callFuture/wrappers)
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scopeStr = call.scope.orElse(null)?.toString()
                ?.replace("net.minecraftforge.fml.common.FMLCommonHandler", "FMLCommonHandler")
                ?.replace("net.minecraftforge.fml.client.FMLClientHandler", "FMLClientHandler")
                ?.replace("net.minecraftforge.fml.server.FMLServerHandler", "FMLServerHandler")
            when {
                call.nameAsString == "getModConfigurationDirectory" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile()"))
                    changed = true
                }
                call.nameAsString == "getSuggestedConfigurationFile" && call.arguments.isEmpty() -> {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "new java.io.File(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile(), \"${metadata.modId}.cfg\")"
                        )
                    )
                    changed = true
                }
                (scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "getSide") ||
                    ((scopeStr == "FMLLaunchHandler" || scopeStr == "net.minecraftforge.fml.relauncher.FMLLaunchHandler") && call.nameAsString == "side" && call.arguments.isEmpty()) -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.loading.FMLEnvironment.dist"))
                    changed = true
                }
                scopeStr != null && call.nameAsString == "getSide" && call.arguments.isEmpty() -> {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                    val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val pType = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                    val isFmlEvent = (sType != null && (sType.startsWith("net.minecraftforge.fml.common.event.FML") || "FMLCommonSetupEvent" in sType || "FMLInitializationEvent" in sType)) ||
                        (pType != null && ("FML" in pType && "Event" in pType))
                    if (isFmlEvent) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.loading.FMLEnvironment.dist"))
                        changed = true
                    }
                }
                scopeStr != null && call.nameAsString == "getModMetadata" && call.arguments.isEmpty() && collected.needsLegacyLoader -> {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                    val encMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val pType = encMethod?.parameters?.firstOrNull { it.nameAsString == scopeStr.substringAfterLast('.') }?.typeAsString
                    val isFmlEvent = (sType != null && (sType.startsWith("net.minecraftforge.fml.common.event.FML") || "FMLCommonSetupEvent" in sType)) ||
                        (pType != null && ("FML" in pType && "Event" in pType))
                    if (isFmlEvent) {
                        call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.currentModMetadata()"))
                        changed = true
                    }
                }
                (scopeStr == "FMLCommonHandler.instance()" || scopeStr == "FMLCommonHandler" || scopeStr == "net.minecraftforge.fml.common.FMLCommonHandler") &&
                    call.nameAsString == "exitJava" && call.arguments.size == 2 -> {
                    call.replace(StaticJavaParser.parseExpression("System.exit(${call.getArgument(0)})"))
                    changed = true
                }
                scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "getEffectiveSide" -> {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "(net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT && net.minecraftforge.fml.common.thread.EffectiveSide.get().isClient() ? net.minecraftforge.api.distmarker.Dist.CLIENT : net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER)"
                        )
                    )
                    changed = true
                }
                (scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "getMinecraftServerInstance") -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer()"))
                    changed = true
                }
                (scopeStr == "FMLServerHandler.instance()" && call.nameAsString == "getServer") -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer()"))
                    changed = true
                }
                (scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "getWorldThread") && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("((net.minecraft.util.concurrent.ThreadTaskExecutor<?>) net.minecraftforge.fml.LogicalSidedProvider.WORKQUEUE.get(net.minecraftforge.fml.LogicalSide.SERVER))"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "getWorld" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.Loader.getDimensionWorld(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "setWorld" && call.arguments.size == 3 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.Loader.setDimensionWorld(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "getCurrentSaveRootDirectory" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.getCurrentSaveRootDirectory()"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "isDimensionRegistered" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.isDimensionRegistered(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "registerDimension" && call.arguments.size == 2 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.registerDimension(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "getRegisteredDimensions" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.getRegisteredDimensions()"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "unloadWorld" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.unloadWorld(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "unregisterDimension" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.unregisterDimension(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "unregisterProviderType" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.unregisterProviderType(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "getProviderType" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.getProviderType(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "DimensionManager" || scopeStr == "net.minecraftforge.common.DimensionManager") && call.nameAsString == "getNextFreeDimId" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.getNextFreeDimId()"))
                    changed = true
                }
                (scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "registerCrashCallable") && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.CrashReportExtender.registerCrashCallable(${call.getArgument(0)})"))
                    changed = true
                }
                (scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "getDataFixer") && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyDataFixer")}.ModporterLegacyDataFixer.CompoundDataFixer.INSTANCE"))
                    changed = true
                }
                (scopeStr == "DataFixesManager" || scopeStr == "net.minecraft.util.datafix.DataFixesManager") &&
                    call.nameAsString in setOf("processInventory", "processItemStack") -> {
                    call.setScope(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyDataFixer")}.ModporterLegacyDataFixer"))
                    changed = true
                }
                scopeStr == "FMLCommonHandler.instance()" && call.nameAsString == "bus" -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.MinecraftForge.EVENT_BUS"))
                    changed = true
                }
                (scopeStr == "FMLCommonHandler" || scopeStr == "FMLCommonHandler.instance()" || scopeStr == "net.minecraftforge.fml.common.FMLCommonHandler") &&
                    call.nameAsString == "callFuture" && call.arguments.size == 1 -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.callFuture(${call.getArgument(0)})"))
                    changed = true
                }
                call.nameAsString == "getResourceDomains" && call.arguments.isEmpty() && call.scope.isPresent -> {
                    val sc = call.scope.get()
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                    val sName = sc.toString().lowercase()
                    val isPack = sType?.contains("ResourcePack") == true || ("pack" in sName && "manager" !in sName)
                    if (isPack) {
                        call.replace(StaticJavaParser.parseExpression("$sc.getResourceNamespaces(net.minecraft.resources.ResourcePackType.CLIENT_RESOURCES)"))
                    } else {
                        call.setName("getResourceNamespaces")
                    }
                    changed = true
                }
                (call.nameAsString == "registerReloadListener" || call.nameAsString == "addReloadListener") &&
                    call.arguments.size == 1 && call.scope.isPresent && collected.needsLegacyLoader &&
                    ("reloadable" in scopeStr.orEmpty().lowercase() || "resourcemanager" in scopeStr.orEmpty().lowercase()) -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyLoader")}.ModporterLegacyLoader.registerReloadListener(${call.scope.get()}, ${call.getArgument(0)})"))
                    changed = true
                }
                (call.nameAsString == "getAsmData" || call.nameAsString == "getASMHarvestedData") && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("${pkgOf("ModporterLegacyAsmDataTable")}.ModporterLegacyAsmDataTable.current()"))
                    changed = true
                }
                (scopeStr == "Loader" || scopeStr == "net.minecraftforge.fml.common.Loader") && call.nameAsString == "isModLoaded" && call.arguments.size == 1 -> {
                    val arg = call.getArgument(0)
                    val expr = if (arg.isStringLiteralExpr) {
                        "(net.minecraftforge.fml.ModList.get() != null && net.minecraftforge.fml.ModList.get().getModFileById($arg) != null)"
                    } else {
                        "java.util.Optional.ofNullable($arg).map(modporterId -> net.minecraftforge.fml.ModList.get() != null && net.minecraftforge.fml.ModList.get().getModFileById(modporterId) != null).orElse(false)"
                    }
                    call.replace(StaticJavaParser.parseExpression(expr))
                    changed = true
                }
                scopeStr == "Loader.instance()" && call.nameAsString == "activeModContainer" && call.arguments.isEmpty() -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer()"))
                    changed = true
                }
                (scopeStr == "EnumHelper" || scopeStr == "net.minecraftforge.common.util.EnumHelper") &&
                    call.nameAsString == "setFailsafeFieldValue" && call.arguments.size == 3 -> {
                    val fExpr = call.getArgument(0)
                    val instExpr = call.getArgument(1)
                    val valExpr = call.getArgument(2)
                    call.replace(StaticJavaParser.parseExpression("$fExpr.set($instExpr, $valExpr)"))
                    changed = true
                }
                scopeStr == "FMLClientHandler.instance()" && call.nameAsString == "getClient" -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance()"))
                    changed = true
                }
                scopeStr == "FMLClientHandler.instance()" && call.nameAsString == "getWorldClient" -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().world"))
                    changed = true
                }
                scopeStr == "FMLClientHandler.instance()" && call.nameAsString == "getClientPlayerEntity" -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().player"))
                    changed = true
                }
                scopeStr == "FMLClientHandler.instance()" && call.nameAsString == "hasOptifine" -> {
                    call.replace(StaticJavaParser.parseExpression("(net.minecraftforge.fml.ModList.get() != null && net.minecraftforge.fml.ModList.get().getModFileById(\"optifine\") != null)"))
                    changed = true
                }
                (scopeStr == "Minecraft" || scopeStr == "net.minecraft.client.Minecraft") && call.nameAsString == "getMinecraft" -> {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance()"))
                    changed = true
                }
                (scopeStr == "LootTableList" || scopeStr == "net.minecraft.world.storage.loot.LootTableList") &&
                    call.nameAsString == "register" && call.arguments.size == 1 -> {
                    val parentStmt = call.parentNode.orElse(null) as? ExpressionStmt
                    val arg = call.getArgument(0).clone()
                    if (parentStmt != null && arg !is MethodCallExpr && arg !is com.github.javaparser.ast.expr.AssignExpr && arg !is ObjectCreationExpr) {
                        if (parentStmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                            parentStmt.remove()
                        } else {
                            parentStmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                        }
                    } else {
                        call.replace(arg)
                    }
                    changed = true
                }
                (scopeStr == "GameRegistry" || scopeStr == "net.minecraftforge.fml.common.registry.GameRegistry") &&
                    call.nameAsString == "addSmelting" -> {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null) {
                        stmt.remove()
                        changed = true
                    }
                }
                (scopeStr == "Log" && cu.imports.any { it.nameAsString == "jline.internal.Log" }) -> {
                    call.replace(StaticJavaParser.parseExpression("org.apache.logging.log4j.LogManager.getLogger()"))
                    changed = true
                }
            }
        }

        // Deduplicate TERRAIN_GEN_BUS / ORE_GEN_BUS registrations before folding both fields to EVENT_BUS
        val unregSeenByCallable = HashMap<Node, MutableSet<String>>()
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString !in setOf("register", "unregister") || call.arguments.size != 1) continue
            val scopeFa = call.scope.orElse(null) as? FieldAccessExpr ?: continue
            if (scopeFa.scope.toString().substringAfterLast('.') != "MinecraftForge") continue
            if (scopeFa.nameAsString !in setOf("TERRAIN_GEN_BUS", "ORE_GEN_BUS")) continue
            val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val key = normalizedEventListenerKey(cu, call, call.getArgument(0)) ?: continue
            if (call.nameAsString == "register") {
                if (key in collected.eventBusRegisteredKeys) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                    } else {
                        stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    }
                    changed = true
                } else {
                    collected.eventBusRegisteredKeys += key
                }
            } else {
                val callable = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    ?: call.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                    ?: continue
                val seenUnregs = unregSeenByCallable.getOrPut(callable) {
                    val s = linkedSetOf<String>()
                    for (other in callable.findAll(MethodCallExpr::class.java)) {
                        if (other.nameAsString != "unregister" || other.arguments.size != 1) continue
                        val otherScope = other.scope.orElse(null) as? FieldAccessExpr ?: continue
                        if (otherScope.nameAsString == "EVENT_BUS" && otherScope.scope.toString().substringAfterLast('.') == "MinecraftForge") {
                            normalizedEventListenerKey(cu, other, other.getArgument(0))?.let(s::add)
                        }
                    }
                    s
                }
                if (!seenUnregs.add(key)) {
                    if (stmt.parentNode.orElse(null) is com.github.javaparser.ast.stmt.BlockStmt) {
                        stmt.remove()
                    } else {
                        stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
                    }
                    changed = true
                }
            }
        }

        // Field accesses `mc.renderEngine` -> `mc.getTextureManager()` and `mc.effectRenderer` -> `mc.particles`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            when (fa.nameAsString) {
                "renderEngine" -> {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    val isDispatcher = sType?.endsWith("TileEntityRendererDispatcher") == true ||
                        "dispatcher" in fa.scope.toString().lowercase()
                    val rep = if (isDispatcher) "${fa.scope}.textureManager" else "${fa.scope}.getTextureManager()"
                    fa.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                }
                "effectRenderer" -> {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.particles"))
                    changed = true
                }
                "TERRAIN_GEN_BUS", "ORE_GEN_BUS" -> if (fa.scope.toString().substringAfterLast('.') == "MinecraftForge") {
                    fa.setName("EVENT_BUS")
                    changed = true
                }
                else -> if (fa.scope.toString() in setOf("LootTableList", "net.minecraft.world.storage.loot.LootTableList")) {
                    fa.replace(StaticJavaParser.parseExpression("net.minecraft.loot.LootTables.${fa.nameAsString}"))
                    changed = true
                }
            }
        }

        // 5. Map legacy Loader / ASMDataTable / LaunchWrapper / DataFixer / GuiConfig types to generated compatibility adapters
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val bridgeMap = linkedMapOf<String, String>()
        if (collected.needsLegacyLoader) {
            bridgeMap["net.minecraftforge.fml.common.Loader"] = "ModporterLegacyLoader.Loader"
            bridgeMap["net.minecraftforge.fml.common.LoaderState"] = "ModporterLegacyLoader.LoaderState"
            bridgeMap["net.minecraftforge.fml.common.LoaderState.ModState"] = "ModporterLegacyLoader.LoaderState.ModState"
            bridgeMap["LoaderState"] = "ModporterLegacyLoader.LoaderState"
            bridgeMap["LoaderState.ModState"] = "ModporterLegacyLoader.LoaderState.ModState"
            bridgeMap["net.minecraftforge.fml.common.DummyModContainer"] = "ModporterLegacyLoader.DummyModContainer"
            bridgeMap["net.minecraftforge.fml.common.LoadController"] = "ModporterLegacyLoader.LoadController"
            bridgeMap["net.minecraftforge.fml.common.ModMetadata"] = "ModporterLegacyLoader.ModMetadata"
            bridgeMap["net.minecraftforge.fml.common.API"] = "ModporterLegacyLoader.API"
            bridgeMap["net.minecraftforge.fml.common.event.FMLConstructionEvent"] = "ModporterLegacyLoader.FMLConstructionEvent"
            bridgeMap["net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent"] = "ModporterLegacyLoader.FMLFingerprintViolationEvent"
            bridgeMap["FMLFingerprintViolationEvent"] = "ModporterLegacyLoader.FMLFingerprintViolationEvent"
            bridgeMap["net.minecraft.client.resources.LegacyV2Adapter"] = "ModporterLegacyLoader.LegacyV2Adapter"
            bridgeMap["net.minecraftforge.fml.client.FMLFolderResourcePack"] = "ModporterLegacyLoader.FMLFolderResourcePack"
            if (cu.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { it.type.toString() in setOf("FMLClientHandler", "net.minecraftforge.fml.client.FMLClientHandler") } ||
                cu.findAll(MethodCallExpr::class.java).any {
                    it.scope.map { s -> s.toString() == "FMLClientHandler.instance()" || s.toString() == "FMLClientHandler" }.orElse(false)
                }
            ) {
                bridgeMap["net.minecraftforge.fml.client.FMLClientHandler"] = "ModporterLegacyLoader.FMLClientHandler"
            }
        }
        if (collected.needsAsmDataTable) {
            bridgeMap["net.minecraftforge.fml.common.discovery.ASMDataTable"] = "ModporterLegacyAsmDataTable"
            bridgeMap["net.minecraftforge.fml.common.discovery.ASMDataTable.ASMData"] = "ModporterLegacyAsmDataTable.ASMData"
            bridgeMap["net.minecraftforge.fml.common.discovery.ModCandidate"] = "ModporterLegacyAsmDataTable.ModCandidate"
        }
        if (collected.needsLaunchCoremod) {
            bridgeMap["net.minecraftforge.fml.relauncher.IFMLLoadingPlugin"] = "ModporterLegacyCoremodStubs.IFMLLoadingPlugin"
            bridgeMap["net.minecraftforge.fml.relauncher.IFMLLoadingPlugin.SortingIndex"] = "ModporterLegacyCoremodStubs.IFMLLoadingPlugin.SortingIndex"
            bridgeMap["net.minecraftforge.fml.relauncher.IFMLLoadingPlugin.TransformerExclusions"] = "ModporterLegacyCoremodStubs.IFMLLoadingPlugin.TransformerExclusions"
            bridgeMap["net.minecraftforge.fml.relauncher.IFMLLoadingPlugin.MCVersion"] = "ModporterLegacyCoremodStubs.IFMLLoadingPlugin.MCVersion"
            bridgeMap["net.minecraftforge.fml.relauncher.IFMLLoadingPlugin.Name"] = "ModporterLegacyCoremodStubs.IFMLLoadingPlugin.Name"
            bridgeMap["net.minecraftforge.fml.relauncher.IFMLCallHook"] = "ModporterLegacyCoremodStubs.IFMLCallHook"
            bridgeMap["net.minecraftforge.fml.relauncher.CoreModManager"] = "ModporterLegacyCoremodStubs.CoreModManager"
            bridgeMap["net.minecraftforge.fml.common.launcher.FMLInjectionAndSortingTweaker"] = "ModporterLegacyCoremodStubs.FMLInjectionAndSortingTweaker"
            bridgeMap["net.minecraft.launchwrapper.ITweaker"] = "ModporterLegacyCoremodStubs.ITweaker"
            bridgeMap["net.minecraft.launchwrapper.IClassTransformer"] = "ModporterLegacyCoremodStubs.IClassTransformer"
            bridgeMap["net.minecraft.launchwrapper.Launch"] = "ModporterLegacyCoremodStubs.Launch"
            bridgeMap["net.minecraft.launchwrapper.LaunchClassLoader"] = "ModporterLegacyCoremodStubs.LaunchClassLoader"
            bridgeMap["net.minecraftforge.fml.common.asm.transformers.AccessTransformer"] = "ModporterLegacyCoremodStubs.AccessTransformer"
            bridgeMap["net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper"] = "ModporterLegacyCoremodStubs.FMLDeobfuscatingRemapper"
        }
        if (collected.needsLegacyBlockEnums) {
            bridgeMap["net.minecraft.block.BlockLog.EnumAxis"] = "ModporterLegacyBlockEnums.BlockLogEnumAxis"
            bridgeMap["BlockLog.EnumAxis"] = "ModporterLegacyBlockEnums.BlockLogEnumAxis"
            bridgeMap["net.minecraft.block.BlockLever.EnumOrientation"] = "ModporterLegacyBlockEnums.BlockLeverEnumOrientation"
            bridgeMap["BlockLever.EnumOrientation"] = "ModporterLegacyBlockEnums.BlockLeverEnumOrientation"
            bridgeMap["net.minecraft.block.BlockChest.Type"] = "ModporterLegacyBlockEnums.LegacyChestType"
            bridgeMap["net.minecraft.block.ChestBlock.Type"] = "ModporterLegacyBlockEnums.LegacyChestType"
            bridgeMap["BlockChest.Type"] = "ModporterLegacyBlockEnums.LegacyChestType"
            bridgeMap["ChestBlock.Type"] = "ModporterLegacyBlockEnums.LegacyChestType"
        }
        if (collected.needsVersioningBridge) {
            bridgeMap["net.minecraftforge.fml.common.versioning.ArtifactVersion"] = "ModporterLegacyVersioning.ArtifactVersion"
            bridgeMap["net.minecraftforge.fml.common.versioning.DefaultArtifactVersion"] = "ModporterLegacyVersioning.DefaultArtifactVersion"
            bridgeMap["net.minecraftforge.fml.common.versioning.VersionRange"] = "ModporterLegacyVersioning.VersionRange"
            bridgeMap["net.minecraftforge.fml.common.versioning.InvalidVersionSpecificationException"] = "ModporterLegacyVersioning.InvalidVersionSpecificationException"
        }
        if (collected.needsLegacyDataFixer) {
            bridgeMap["net.minecraft.util.datafix.IDataFixer"] = "ModporterLegacyDataFixer.IDataFixer"
            bridgeMap["net.minecraft.util.datafix.DataFixer"] = "ModporterLegacyDataFixer.DataFixer"
            bridgeMap["net.minecraftforge.common.util.CompoundDataFixer"] = "ModporterLegacyDataFixer.CompoundDataFixer"
            bridgeMap["net.minecraftforge.common.util.ModFixs"] = "ModporterLegacyDataFixer.ModFixs"
            bridgeMap["net.minecraft.util.datafix.IDataWalker"] = "ModporterLegacyDataFixer.IDataWalker"
            bridgeMap["net.minecraft.util.datafix.IFixableData"] = "ModporterLegacyDataFixer.IFixableData"
            bridgeMap["net.minecraft.util.datafix.FixTypes"] = "ModporterLegacyDataFixer.FixTypes"
            bridgeMap["net.minecraft.util.datafix.walkers.ItemStackDataLists"] = "ModporterLegacyDataFixer.ItemStackDataLists"
            bridgeMap["net.minecraft.util.datafix.walkers.ItemStackData"] = "ModporterLegacyDataFixer.ItemStackData"
        }
        if (collected.needsGuiConfig) {
            bridgeMap["net.minecraftforge.fml.client.config.GuiConfig"] = "ModporterLegacyGuiConfig.GuiConfig"
            bridgeMap["net.minecraftforge.fml.client.config.GuiConfigEntries"] = "ModporterLegacyGuiConfig.GuiConfigEntries"
            bridgeMap["net.minecraftforge.fml.client.config.GuiConfigEntries.CategoryEntry"] = "ModporterLegacyGuiConfig.GuiConfigEntries.CategoryEntry"
            bridgeMap["net.minecraftforge.fml.client.config.GuiConfigEntries.IConfigEntry"] = "ModporterLegacyGuiConfig.GuiConfigEntries.IConfigEntry"
            bridgeMap["net.minecraftforge.fml.client.config.IConfigElement"] = "ModporterLegacyGuiConfig.IConfigElement"
            bridgeMap["net.minecraftforge.fml.client.config.ConfigGuiType"] = "ModporterLegacyGuiConfig.ConfigGuiType"
            bridgeMap["net.minecraftforge.fml.client.config.DummyConfigElement"] = "ModporterLegacyGuiConfig.DummyConfigElement"
            bridgeMap["net.minecraftforge.fml.client.config.DummyConfigElement.DummyCategoryElement"] = "ModporterLegacyGuiConfig.DummyConfigElement.DummyCategoryElement"
            bridgeMap["net.minecraftforge.fml.client.config.DummyConfigElement.DummyListElement"] = "ModporterLegacyGuiConfig.DummyConfigElement.DummyListElement"
            bridgeMap["net.minecraftforge.fml.client.config.ConfigElement"] = "ModporterLegacyGuiConfig.ConfigElement"
            bridgeMap["net.minecraftforge.common.config.ConfigElement"] = "ModporterLegacyGuiConfig.ConfigElement"
            bridgeMap["net.minecraftforge.fml.client.config.GuiButtonExt"] = "ModporterLegacyGuiConfig.GuiButtonExt"
            bridgeMap["net.minecraftforge.fml.client.config.GuiCheckBox"] = "ModporterLegacyGuiConfig.GuiCheckBox"
            bridgeMap["net.minecraftforge.fml.client.config.GuiSlider"] = "ModporterLegacyGuiConfig.GuiSlider"
            bridgeMap["net.minecraftforge.fml.client.config.GuiSlider.ISlider"] = "ModporterLegacyGuiConfig.GuiSlider.ISlider"
            bridgeMap["net.minecraftforge.fml.client.config.GuiEditArray"] = "ModporterLegacyGuiConfig.GuiEditArray"
        }

        if (bridgeMap.isNotEmpty()) {
            val replacedSimple = LinkedHashMap<String, String>()
            val neededHelpers = LinkedHashSet<String>()
            for (imp in cu.imports.toList()) {
                val mapped = bridgeMap[imp.nameAsString] ?: continue
                val bridgeSimple = mapped.substringBefore('.')
                replacedSimple[imp.name.identifier] = mapped
                neededHelpers += "${pkgOf(bridgeSimple)}.$bridgeSimple"
                imp.remove()
                changed = true
            }
            fun resolveBridgeTarget(raw: String): String? {
                bridgeMap[raw]?.let { return it }
                replacedSimple[raw]?.let { return it }
                if ('.' in raw) {
                    val head = raw.substringBefore('.')
                    val tail = raw.substringAfter('.')
                    replacedSimple[head]?.let { return "$it.$tail" }
                }
                return null
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.findCompilationUnit().isEmpty) continue
                val mapped = bridgeMap[t.nameWithScope] ?: if (!t.scope.isPresent) replacedSimple[t.nameAsString] else resolveBridgeTarget(t.nameWithScope)
                if (mapped != null && t.nameWithScope != mapped) {
                    val bridgeSimple = mapped.substringBefore('.')
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(mapped))
                    neededHelpers += "${pkgOf(bridgeSimple)}.$bridgeSimple"
                    changed = true
                }
            }
            for (ann in cu.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).toList()) {
                if (ann.findCompilationUnit().isEmpty) continue
                val n = ann.nameAsString
                val mapped = resolveBridgeTarget(n)
                if (mapped != null && mapped != n) {
                    val bridgeSimple = mapped.substringBefore('.')
                    ann.setName(StaticJavaParser.parseName(mapped))
                    neededHelpers += "${pkgOf(bridgeSimple)}.$bridgeSimple"
                    changed = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val s = fa.scope.toString()
                val mapped = resolveBridgeTarget(s)
                if (mapped != null && mapped != s) {
                    val bridgeSimple = mapped.substringBefore('.')
                    fa.setScope(StaticJavaParser.parseExpression(mapped))
                    neededHelpers += "${pkgOf(bridgeSimple)}.$bridgeSimple"
                    changed = true
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val s = call.scope.orElse(null)?.toString() ?: continue
                val mapped = resolveBridgeTarget(s)
                if (mapped != null && mapped != s) {
                    val bridgeSimple = mapped.substringBefore('.')
                    call.setScope(StaticJavaParser.parseExpression(mapped))
                    neededHelpers += "${pkgOf(bridgeSimple)}.$bridgeSimple"
                    changed = true
                }
            }
            for (helper in neededHelpers) {
                if (cuPkg != helper.substringBeforeLast('.')) cu.addImport(helper)
            }
        }

        // Strip obsolete 1.12 imports replaced above
        cu.imports.removeIf { imp ->
            imp.nameAsString in setOf(
                "net.minecraftforge.fml.common.FMLCommonHandler",
                "net.minecraftforge.fml.relauncher.FMLLaunchHandler",
                "net.minecraftforge.fml.client.FMLClientHandler",
                "net.minecraftforge.fml.server.FMLServerHandler",
                "net.minecraftforge.common.DimensionManager",
                "net.minecraftforge.common.util.EnumHelper",
                "net.minecraft.world.storage.loot.LootTableList",
                "net.minecraft.client.renderer.block.model.ModelBakery",
                "jline.internal.Log",
            )
        }

        return changed
    }

    private fun rewriteLegacyGuiFactoryClass(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration) {
        cls.extendedTypes.clear()
        cls.implementedTypes.clear()
        cls.constructors.toList().forEach { it.remove() }
        cls.methods.toList().forEach { it.remove() }
        cls.fields.toList().forEach { it.remove() }

        val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
        ctor.body = StaticJavaParser.parseBlock("{}")

        val m = cls.addMethod("createConfigScreen", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
        m.setType("net.minecraft.client.gui.screen.Screen")
        m.addParameter("net.minecraft.client.gui.screen.Screen", "parent")
        m.setBody(StaticJavaParser.parseBlock("{ return parent; }"))

        cu.imports.removeIf { imp ->
            val n = imp.nameAsString
            n.startsWith("net.minecraftforge.fml.client.") ||
                n.startsWith("net.minecraftforge.common.config.") ||
                n.startsWith("net.minecraft.client.gui.") ||
                n.startsWith("org.apache.commons.lang3.text.") ||
                n.startsWith("com.google.common.")
        }
    }

    fun emitArtifactsIfNeeded(
        modDir: Path,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        apply: Boolean,
        sdkContext: Forge1122SdkContext? = null,
        dynamicDimensions: Boolean = false,
    ): List<Pair<Path, String>> {
        val emitted = mutableListOf<Pair<Path, String>>()

        val pkg = helperPackage(metadata)
        val pkgDir = modDir.resolve("src/main/java/${pkg.replace('.', '/')}")

        if (collected.needsLegacyConfig && sdkContext?.isProvidedByCatalog("ModporterLegacyConfiguration") != true) {
            val path = pkgDir.resolve("ModporterLegacyConfiguration.java")
            val code = renderLegacyConfigClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsLegacyLoader && sdkContext?.isProvidedByCatalog("ModporterLegacyLoader") != true) {
            val path = pkgDir.resolve("ModporterLegacyLoader.java")
            val asmPkg = sdkContext?.bridgePackage("ModporterLegacyAsmDataTable", pkg) ?: pkg
            val code = renderLegacyLoaderClass(pkg, collected.needsAsmDataTable, asmPkg, dynamicDimensions)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsAsmDataTable && sdkContext?.isProvidedByCatalog("ModporterLegacyAsmDataTable") != true) {
            val path = pkgDir.resolve("ModporterLegacyAsmDataTable.java")
            val code = renderLegacyAsmDataTableClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsLaunchCoremod && sdkContext?.isProvidedByCatalog("ModporterLegacyCoremodStubs") != true) {
            val path = pkgDir.resolve("ModporterLegacyCoremodStubs.java")
            val code = renderLegacyCoremodStubsClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsLegacyDataFixer && sdkContext?.isProvidedByCatalog("ModporterLegacyDataFixer") != true) {
            val path = pkgDir.resolve("ModporterLegacyDataFixer.java")
            val code = renderLegacyDataFixerClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsGuiConfig && sdkContext?.isProvidedByCatalog("ModporterLegacyGuiConfig") != true) {
            val path = pkgDir.resolve("ModporterLegacyGuiConfig.java")
            val code = renderLegacyGuiConfigClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsLegacyBlockEnums && sdkContext?.isProvidedByCatalog("ModporterLegacyBlockEnums") != true) {
            val path = pkgDir.resolve("ModporterLegacyBlockEnums.java")
            val code = renderLegacyBlockEnumsClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsVersioningBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyVersioning") != true) {
            val path = pkgDir.resolve("ModporterLegacyVersioning.java")
            val code = renderLegacyVersioningClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }

        val usedRecipeNames = HashSet<String>()
        for (rec in collected.smeltingRecipes) {
            val baseName = "smelting_${rec.outputItemId.substringAfter(':').replace(':', '_')}"
            var unique = baseName
            var idx = 2
            while (!usedRecipeNames.add(unique)) {
                unique = "${baseName}_$idx"
                idx++
            }
            val recipePath = modDir.resolve("src/main/resources/data/${metadata.modId}/recipes/$unique.json")
            if (!recipePath.isRegularFile()) {
                val json = buildJsonObject {
                    put("type", "minecraft:smelting")
                    put("ingredient", buildJsonObject { put("item", rec.inputItemId) })
                    put("result", rec.outputItemId)
                    put("experience", rec.xp)
                    put("cookingtime", 200)
                }
                val body = prettyJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json) + "\n"
                if (apply) {
                    Files.createDirectories(recipePath.parent)
                    Files.writeString(recipePath, body, UTF_8)
                }
                emitted += recipePath to body
            }
        }

        for ((tagId, items) in collected.oreDictTags) {
            if (items.isEmpty()) continue
            val ns = tagId.substringBefore(':')
            val rel = tagId.substringAfter(':')
            val tagPath = modDir.resolve("src/main/resources/data/$ns/tags/items/$rel.json")
            if (!tagPath.isRegularFile()) {
                val json = buildJsonObject {
                    put("replace", false)
                    put(
                        "values",
                        buildJsonArray {
                            for ((itemId, proven) in items.entries.sortedBy { it.key }) {
                                if (proven) {
                                    add(JsonPrimitive(itemId))
                                } else {
                                    add(
                                        buildJsonObject {
                                            put("id", itemId)
                                            put("required", false)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
                val body = prettyJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json) + "\n"
                if (apply) {
                    Files.createDirectories(tagPath.parent)
                    Files.writeString(tagPath, body, UTF_8)
                }
                emitted += tagPath to body
            }
        }

        return emitted
    }

    private fun resolveItemId(
        expr: Expression,
        defaultModId: String,
        qualifiedFieldToItemId: Map<String, String>,
        fieldToItemId: Map<String, String>,
        blockOnlyQualifiedFields: Set<String>,
        registeredItemIds: Set<String>,
        forItemTag: Boolean,
        damage: Int? = null,
    ): ResolvedItemId? {
        val unwrapped = unwrapExpr(expr)
        if (unwrapped is ObjectCreationExpr && unwrapped.type.nameAsString.substringAfterLast('.') == "ItemStack" && unwrapped.arguments.isNotEmpty()) {
            val dmg = if (unwrapped.arguments.size >= 3) {
                unwrapExpr(unwrapped.getArgument(2)).toString().trim().toIntOrNull()
            } else {
                damage
            }
            return resolveItemId(
                unwrapped.getArgument(0),
                defaultModId,
                qualifiedFieldToItemId,
                fieldToItemId,
                blockOnlyQualifiedFields,
                registeredItemIds,
                forItemTag,
                dmg,
            )
        }
        if (unwrapped is MethodCallExpr && unwrapped.nameAsString == "getItemFromBlock" && unwrapped.arguments.size == 1 &&
            unwrapped.scope.orElse(null)?.toString()?.substringAfterLast('.') == "Item"
        ) {
            return resolveItemId(
                unwrapped.getArgument(0),
                defaultModId,
                qualifiedFieldToItemId,
                fieldToItemId,
                blockOnlyQualifiedFields,
                registeredItemIds,
                forItemTag,
                damage,
            )
        }
        val (qualKey, simpleField) = extractFieldKeys(unwrapped)
        if (simpleField == null) return null
        val ownerSimple = (unwrapped as? FieldAccessExpr)?.scope?.toString()?.substringAfterLast('.')
        if (ownerSimple == "Items" || ownerSimple == "Blocks") {
            return ResolvedItemId(
                Forge1122To1165ResourcesAndDatapackPass.flattenLegacyVanillaItemId(
                    "minecraft:${simpleField.lowercase(Locale.ROOT)}",
                    damage,
                ),
                proven = true,
            )
        }
        if (qualKey != null) {
            qualifiedFieldToItemId[qualKey]?.let { boundId ->
                if (forItemTag && qualKey in blockOnlyQualifiedFields && boundId !in registeredItemIds) {
                    return null
                }
                return ResolvedItemId(boundId, proven = true)
            }
        }
        fieldToItemId[simpleField]?.let { boundId ->
            return ResolvedItemId(boundId, proven = true)
        }
        return ResolvedItemId("$defaultModId:${simpleField.lowercase(Locale.ROOT)}", proven = false)
    }

    private fun oreDictNameToForgeTag(ore: String): String =
        Forge1122To1165ResourcesAndDatapackPass.resolveOreDictTag(ore)

    private fun renderLegacyConfigClass(pkg: String): String = """package $pkg;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import net.minecraftforge.eventbus.api.Event;

/**
 * Reflection-free, file-backed compatibility adapter for Forge 1.12.2 Configuration calls.
 */
public class ModporterLegacyConfiguration {
    private final File configFile;
    private final Properties props = new Properties();
    private final Map<String, ConfigCategory> categories = new LinkedHashMap<>();
    private boolean changed = false;

    public ModporterLegacyConfiguration() {
        this.configFile = null;
    }

    public ModporterLegacyConfiguration(File file) {
        this.configFile = file;
        load();
    }

    public ModporterLegacyConfiguration(File file, String configVersion) {
        this(file);
    }

    public void load() {
        if (configFile == null || !configFile.isFile()) return;
        try (FileInputStream in = new FileInputStream(configFile);
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException ignored) {
        }
    }

    public void save() {
        if (configFile == null) return;
        File parent = configFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(configFile);
             OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            props.store(writer, "ModPorter 1.16.5 configuration");
            changed = false;
        } catch (IOException ignored) {
        }
    }

    public static final String CATEGORY_GENERAL = "general";
    public static final String CATEGORY_CLIENT = "client";

    public boolean hasChanged() {
        return changed;
    }

    public String getDefinedConfigVersion() {
        return "1";
    }

    public boolean hasCategory(String categoryName) {
        return categoryName != null && (categories.containsKey(categoryName) || categories.containsKey(categoryName.toLowerCase(java.util.Locale.ROOT)));
    }

    public static final class FieldWrapper {
        private FieldWrapper() {}
        public static boolean hasWrapperFor(@javax.annotation.Nullable Object f) { return false; }
    }

    public File getConfigFile() {
        return configFile;
    }

    public List<String> getCategoryNames() {
        return Collections.unmodifiableList(new ArrayList<>(categories.keySet()));
    }

    public ConfigCategory getCategory(String name) {
        return categories.computeIfAbsent(name, ConfigCategory::new);
    }

    public void removeCategory(ConfigCategory category) {
        if (category != null) categories.remove(category.getName());
    }

    public void addCustomCategoryComment(String category, String comment) {
        getCategory(category).setComment(comment);
    }

    public void setCategoryComment(String category, String comment) {
        addCustomCategoryComment(category, comment);
    }

    public boolean hasKey(String category, String key) {
        return props.containsKey(category + "." + key);
    }

    public boolean getBoolean(String name, String category, boolean defaultValue, String comment) {
        Property p = get(category, name, defaultValue, comment);
        return p.getBoolean(defaultValue);
    }

    public int getInt(String name, String category, int defaultValue, int minValue, int maxValue, String comment) {
        Property p = get(category, name, defaultValue, comment);
        int v = p.getInt(defaultValue);
        return Math.max(minValue, Math.min(maxValue, v));
    }

    public float getFloat(String name, String category, float defaultValue, float minValue, float maxValue, String comment) {
        String key = category + "." + name;
        String raw = props.getProperty(key);
        if (raw == null) {
            props.setProperty(key, Float.toString(defaultValue));
            changed = true;
            getCategory(category).put(name, new Property(Float.toString(defaultValue)));
            return defaultValue;
        }
        try {
            float v = Float.parseFloat(raw.trim());
            return Math.max(minValue, Math.min(maxValue, v));
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public String getString(String name, String category, String defaultValue, String comment) {
        return get(category, name, defaultValue, comment).getString();
    }

    public String getString(String name, String category, String defaultValue, String comment, String[] validValues) {
        return getString(name, category, defaultValue, comment);
    }

    public String[] getStringList(String name, String category, String[] defaultValues, String comment) {
        String key = category + "." + name;
        String raw = props.getProperty(key);
        if (raw == null) {
            String joined = String.join(",", defaultValues);
            props.setProperty(key, joined);
            changed = true;
            return defaultValues;
        }
        if (raw.trim().isEmpty()) return new String[0];
        return raw.split(",");
    }

    public Property get(String category, String key, boolean defaultValue) {
        return get(category, key, defaultValue, "");
    }

    public Property get(String category, String key, boolean defaultValue, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            val = Boolean.toString(defaultValue);
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, int defaultValue) {
        return get(category, key, defaultValue, "");
    }

    public Property get(String category, String key, int defaultValue, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            val = Integer.toString(defaultValue);
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, int defaultValue, String comment, int minValue, int maxValue) {
        Property p = get(category, key, defaultValue, comment);
        int clamped = Math.max(minValue, Math.min(maxValue, p.getInt(defaultValue)));
        Property out = new Property(Integer.toString(clamped));
        getCategory(category).put(key, out);
        return out;
    }

    public Property get(String category, String key, double defaultValue) {
        return get(category, key, defaultValue, "");
    }

    public Property get(String category, String key, double defaultValue, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            val = Double.toString(defaultValue);
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, double defaultValue, String comment, double minValue, double maxValue) {
        Property p = get(category, key, defaultValue, comment);
        double clamped = Math.max(minValue, Math.min(maxValue, p.getDouble(defaultValue)));
        Property out = new Property(Double.toString(clamped));
        getCategory(category).put(key, out);
        return out;
    }

    public Property get(String category, String key, int[] defaultValues) {
        return get(category, key, defaultValues, "");
    }

    public Property get(String category, String key, int[] defaultValues, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            StringBuilder sb = new StringBuilder();
            if (defaultValues != null) {
                for (int i = 0; i < defaultValues.length; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(defaultValues[i]);
                }
            }
            val = sb.toString();
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val, true);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, boolean[] defaultValues) {
        return get(category, key, defaultValues, "");
    }

    public Property get(String category, String key, boolean[] defaultValues, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            StringBuilder sb = new StringBuilder();
            if (defaultValues != null) {
                for (int i = 0; i < defaultValues.length; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(defaultValues[i]);
                }
            }
            val = sb.toString();
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val, true);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, double[] defaultValues) {
        return get(category, key, defaultValues, "");
    }

    public Property get(String category, String key, double[] defaultValues, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            StringBuilder sb = new StringBuilder();
            if (defaultValues != null) {
                for (int i = 0; i < defaultValues.length; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(defaultValues[i]);
                }
            }
            val = sb.toString();
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val, true);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, String defaultValue) {
        return get(category, key, defaultValue, "");
    }

    public Property get(String category, String key, String defaultValue, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            val = defaultValue != null ? defaultValue : "";
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val, false);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, String defaultValue, String comment, Property.Type type) {
        return get(category, key, defaultValue, comment);
    }

    public Property get(String category, String key, String defaultValue, String comment, String[] validValues) {
        return get(category, key, defaultValue, comment);
    }

    public Property get(String category, String key, String[] defaultValues) {
        return get(category, key, defaultValues, "");
    }

    public Property get(String category, String key, String[] defaultValues, String comment) {
        String fullKey = category + "." + key;
        String val = props.getProperty(fullKey);
        if (val == null) {
            val = defaultValues != null ? String.join("\n", defaultValues) : "";
            props.setProperty(fullKey, val);
            changed = true;
        }
        Property p = new Property(val, true);
        getCategory(category).put(key, p);
        return p;
    }

    public Property get(String category, String key, String[] defaultValues, String comment, Property.Type type) {
        return get(category, key, defaultValues, comment);
    }

    public static class Property {
        private String propName = "";
        private String value;
        private final boolean list;
        private String comment = "";
        public enum Type { STRING, INTEGER, BOOLEAN, DOUBLE, COLOR, MOD_ID }

        public Property(String value) { this(value, false); }
        public Property(String value, boolean list) { this.value = value; this.list = list; }
        public String getName() { return propName != null ? propName : ""; }
        public void setName(String name) { this.propName = name != null ? name : ""; }
        public Property setComment(String comment) { this.comment = comment != null ? comment : ""; return this; }
        public String getComment() { return comment; }
        public String getString() { return value != null ? value : ""; }
        public String[] getStringList() { return value == null || value.isEmpty() ? new String[0] : value.split("\\r?\\n"); }
        public boolean isList() { return list; }
        public boolean wasRead() { return true; }
        public Type getType() {
            if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) return Type.BOOLEAN;
            try { Integer.parseInt(value.trim()); return Type.INTEGER; } catch (Exception ignored) {}
            try { Double.parseDouble(value.trim()); return Type.DOUBLE; } catch (Exception ignored) {}
            return Type.STRING;
        }
        public boolean isBooleanValue() { return getType() == Type.BOOLEAN; }
        public boolean getBoolean() { return Boolean.parseBoolean(value); }
        public boolean getBoolean(boolean def) { return value != null ? Boolean.parseBoolean(value.trim()) : def; }
        public int getInt() { return getInt(0); }
        public int getInt(int def) {
            try { return Integer.parseInt(value.trim()); } catch (Exception e) { return def; }
        }
        public long getLong() { return getLong(0L); }
        public long getLong(long def) {
            try { return value != null ? Long.parseLong(value.trim()) : def; } catch (Exception e) { return def; }
        }
        public double getDouble() { return getDouble(0.0D); }
        public double getDouble(double def) {
            try { return Double.parseDouble(value.trim()); } catch (Exception e) { return def; }
        }
        public int[] getIntList() {
            String[] parts = getStringList();
            int[] out = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                try { out[i] = Integer.parseInt(parts[i].trim()); } catch (Exception e) { out[i] = 0; }
            }
            return out;
        }
        public boolean[] getBooleanList() {
            String[] parts = getStringList();
            boolean[] out = new boolean[parts.length];
            for (int i = 0; i < parts.length; i++) out[i] = Boolean.parseBoolean(parts[i].trim());
            return out;
        }
        public double[] getDoubleList() {
            String[] parts = getStringList();
            double[] out = new double[parts.length];
            for (int i = 0; i < parts.length; i++) {
                try { out[i] = Double.parseDouble(parts[i].trim()); } catch (Exception e) { out[i] = 0.0D; }
            }
            return out;
        }
        public void setShowInGui(boolean v) {}
        public void setLanguageKey(String k) {}
        public void setRequiresMcRestart(boolean v) {}
        public void setRequiresWorldRestart(boolean v) {}
        public void set(String v) { this.value = v; }
        public void set(boolean v) { this.value = Boolean.toString(v); }
        public void set(int v) { this.value = Integer.toString(v); }
        public void set(double v) { this.value = Double.toString(v); }
        public void set(String[] v) { this.value = v != null ? String.join("\n", v) : ""; }
    }

    public static class ConfigCategory {
        private final String name;
        private final Map<String, Property> values = new LinkedHashMap<>();
        private String comment = "";
        public ConfigCategory(String name) { this.name = name; }
        public String getName() { return name; }
        public String getQualifiedName() { return name; }
        public java.util.List<Property> getOrderedValues() { return new ArrayList<>(values.values()); }
        public java.util.Set<ConfigCategory> getChildren() { return Collections.emptySet(); }
        public void setComment(String c) { this.comment = c; }
        public String getComment() { return comment; }
        public ConfigCategory setLanguageKey(String k) { return this; }
        public Map<String, Property> getValues() { return values; }
        public void put(String k, Property p) { if (p != null) { p.setName(k); values.put(k, p); } }
        public boolean containsKey(String k) { return values.containsKey(k); }
        public Property get(String k) { return values.get(k); }
    }

    public static class ConfigChangedEvent extends Event {
        private final String modId;
        private final boolean isWorldRunning;
        public ConfigChangedEvent(String modId, String configID, boolean isWorldRunning, boolean requiresMcRestart) {
            this.modId = modId;
            this.isWorldRunning = isWorldRunning;
        }
        public String getModID() { return modId; }
        public boolean isWorldRunning() { return isWorldRunning; }

        public static class OnConfigChangedEvent extends ConfigChangedEvent {
            public OnConfigChangedEvent(String modId) { this(modId, null, false, false); }
            public OnConfigChangedEvent(String modId, String configID, boolean isWorldRunning, boolean requiresMcRestart) {
                super(modId, configID, isWorldRunning, requiresMcRestart);
            }
        }

        public static class PostConfigChangedEvent extends ConfigChangedEvent {
            public PostConfigChangedEvent(String modId, String configID, boolean isWorldRunning, boolean requiresMcRestart) {
                super(modId, configID, isWorldRunning, requiresMcRestart);
            }
        }
    }

    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Config {
        String modid();
        String name() default "";
        Type type() default Type.INSTANCE;
        String category() default "general";

        enum Type { INSTANCE }

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface Comment { String[] value(); }

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface Name { String value(); }

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface LangKey { String value(); }

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface RangeInt {
            int min() default Integer.MIN_VALUE;
            int max() default Integer.MAX_VALUE;
        }

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface RangeDouble {
            double min() default -Double.MAX_VALUE;
            double max() default Double.MAX_VALUE;
        }

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface RequiresMcRestart {}

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface RequiresWorldRestart {}

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface Ignore {}

        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        @interface SlidingOption {}
    }

    public static final class ConfigManager {
        private ConfigManager() {}
        public static void sync(String modid, Config.Type type) {}
    }
}
"""

    private fun renderLegacyLoaderClass(pkg: String, includeAsmDataTable: Boolean = false, asmPkg: String = pkg, dynamicDimensions: Boolean = false): String = """package $pkg;

import com.google.common.eventbus.EventBus;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;

/**
 * Zero-reflection compatibility wrapper around Forge 1.16.5 ModList and ModLoadingContext.
 */
public final class ModporterLegacyLoader {
    private ModporterLegacyLoader() {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PACKAGE)
    public @interface API {
        String owner();
        String apiVersion();
        String provides();
    }

    public enum LoaderState {
        NOINIT, LOADING, CONSTRUCTING, PREINITIALIZATION, INITIALIZATION, POSTINITIALIZATION, AVAILABLE, SERVER_ABOUT_TO_START, SERVER_STARTING, SERVER_STARTED, SERVER_STOPPING, SERVER_STOPPED, ERRORED;
        public enum ModState {
            UNLOADED, LOADED, CONSTRUCTED, PREINITIALIZED, INITIALIZED, POSTINITIALIZED, AVAILABLE, DISABLED, ERRORED
        }
    }

    public static final class Loader {
        private static final Loader INSTANCE = new Loader();
        private volatile LoaderState currentState = LoaderState.AVAILABLE;
        public static Loader instance() { return INSTANCE; }
        public LoaderState getLoaderState() {
            String active = System.getProperty("modporter.1165.loaderState");
            if (active != null && !active.isEmpty()) {
                try {
                    return LoaderState.valueOf(active);
                } catch (IllegalArgumentException ignored) {}
            }
            return currentState;
        }
        public boolean isInState(LoaderState state) { return getLoaderState() == state; }
        public boolean hasReachedState(LoaderState state) { return state != null && getLoaderState().ordinal() >= state.ordinal(); }

        public java.io.File getConfigDir() {
            return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile();
        }
        public static boolean isModLoaded(String modid) {
            net.minecraftforge.fml.ModList ml = ModList.get();
            return ml != null && modid != null && ml.getModFileById(modid) != null;
        }

        public ModContainer activeModContainer() {
            return ModLoadingContext.get().getActiveContainer();
        }

        public void setActiveModContainer(@javax.annotation.Nullable ModContainer container) {}

        public Map<String, ModContainer> getIndexedModList() {
            Map<String, ModContainer> map = new LinkedHashMap<>();
            ModList.get().forEachModContainer(map::put);
            return Collections.unmodifiableMap(map);
        }

        public List<ModContainer> getModList() {
            return Collections.unmodifiableList(new ArrayList<>(getIndexedModList().values()));
        }

        @javax.annotation.Nullable
        public ModContainer getMinecraftModContainer() {
            return ModList.get().getModContainerById("minecraft").orElse(null);
        }

        @javax.annotation.Nullable
        public static net.minecraft.world.server.ServerWorld getDimensionWorld(int dimId) {
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) return null;
            if (dimId == 0) return srv.func_241755_D_();
            if (dimId == -1) return srv.getWorld(net.minecraft.world.World.THE_NETHER);
            if (dimId == 1) return srv.getWorld(net.minecraft.world.World.THE_END);
            // DimensionManager.getWorld is a nullable lookup. Tick listeners can
            // legitimately poll for a custom dimension before it has been loaded.
            ${if (dynamicDimensions) "return ModporterDimensions.loaded(srv, dimId);" else "return null;"}
        }
        public static void setDimensionWorld(int dimId, net.minecraft.world.server.ServerWorld world, net.minecraft.server.MinecraftServer srv) {}
    }

    public static class LoadController {}

    public static class ModMetadata {
        public String modId = "";
        public String name = "";
        public String version = "";
        public List<String> authorList = new ArrayList<>();
        public String url = "";
        public String description = "";
        public String parent = "";
        public String credits = "";
        public String updateJSON = "";
        public String[] screenshots = new String[0];
        public String logoFile = "";
    }

    public static class FMLFingerprintViolationEvent extends net.minecraftforge.eventbus.api.Event {
        public java.io.File getSource() { return new java.io.File("."); }
        public String getExpectedFingerprint() { return ""; }
        public com.google.common.collect.ImmutableSet<String> getFingerprints() { return com.google.common.collect.ImmutableSet.of(); }
        public boolean isDirectory() { return false; }
    }

    public static class DummyModContainer {
        private final ModMetadata metadata;
        public DummyModContainer(ModMetadata metadata) { this.metadata = metadata; }
        public DummyModContainer() { this(new ModMetadata()); }
        public ModMetadata getMetadata() { return metadata; }
        public boolean registerBus(EventBus bus, LoadController controller) { return false; }
    }

    public static <V> V callFuture(java.util.concurrent.FutureTask<V> task) {
        if (task == null) return null;
        task.run();
        try {
            return task.get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void registerReloadListener(net.minecraft.resources.IReloadableResourceManager mgr, net.minecraft.resources.IFutureReloadListener listener) {
        if (mgr == null || listener == null) return;
        mgr.addReloadListener(listener);
        if (!mgr.getResourceNamespaces().isEmpty() && listener instanceof net.minecraft.resources.IResourceManagerReloadListener) {
            ((net.minecraft.resources.IResourceManagerReloadListener) listener).onResourceManagerReload(mgr);
        }
    }

    public static void registerReloadListener(net.minecraft.resources.IReloadableResourceManager mgr, java.util.function.Consumer<net.minecraft.resources.IResourceManager> listener) {
        if (mgr == null || listener == null) return;
        net.minecraft.resources.IResourceManagerReloadListener adapted = listener::accept;
        registerReloadListener(mgr, (net.minecraft.resources.IFutureReloadListener) adapted);
    }

    public static void registerReloadListener(net.minecraft.resources.IReloadableResourceManager mgr, @javax.annotation.Nullable Object listener) {
        if (mgr != null && listener instanceof net.minecraft.resources.IFutureReloadListener) {
            registerReloadListener(mgr, (net.minecraft.resources.IFutureReloadListener) listener);
        }
    }

    public static boolean isDimensionRegistered(int dim) { return ${if (dynamicDimensions) "ModporterDimensions.registered(dim)" else "dim == 0 || dim == -1 || dim == 1"}; }

    public static void registerDimension(int id, @javax.annotation.Nullable net.minecraft.world.DimensionType type) {${if (dynamicDimensions) " ModporterDimensions.register(id, type); " else ""}}

    public static void unloadWorld(int id) {${if (dynamicDimensions) " ModporterDimensions.unload(id); " else ""}}

    public static void unregisterDimension(int id) {${if (dynamicDimensions) " ModporterDimensions.unregister(id); " else ""}}

    public static void unregisterProviderType(int id) {${if (dynamicDimensions) " ModporterDimensions.forgetType(id); " else ""}}

    @javax.annotation.Nullable
    public static net.minecraft.world.DimensionType getProviderType(int id) { return ${if (dynamicDimensions) "ModporterDimensions.type(id)" else "null"}; }

    private static final java.util.concurrent.atomic.AtomicInteger NEXT_FREE_DIM_ID = new java.util.concurrent.atomic.AtomicInteger(2);
    public static int getNextFreeDimId() {
        int id;
        do { id = NEXT_FREE_DIM_ID.getAndIncrement(); } while (isDimensionRegistered(id));
        return id;
    }

    public static java.util.Map<net.minecraft.world.DimensionType, java.util.BitSet> getRegisteredDimensions() {
        return ${if (dynamicDimensions) "ModporterDimensions.registeredIds()" else "java.util.Collections.emptyMap()"};
    }

    public static ModMetadata currentModMetadata() {
        return new ModMetadata();
    }

    public static class FMLFolderResourcePack extends net.minecraft.resources.FolderPack {
        private final String modId;
        public FMLFolderResourcePack(java.io.File file, String modId) {
            super(file);
            this.modId = modId != null ? modId : "";
        }
        public FMLFolderResourcePack(java.io.File file) {
            this(file, "");
        }
        public ModIdContainer getFMLContainer() {
            return new ModIdContainer(modId);
        }
        public static final class ModIdContainer {
            private final String modId;
            public ModIdContainer(String modId) { this.modId = modId; }
            public String getModId() { return modId; }
        }
    }

    public static class FMLClientHandler {
        private static final FMLClientHandler INSTANCE = new FMLClientHandler();
        public final List<net.minecraft.resources.IResourcePack> resourcePackList = new ArrayList<>();
        public static synchronized FMLClientHandler instance() {
            if (INSTANCE.resourcePackList.isEmpty() && ModList.get() != null) {
                try {
                    for (net.minecraftforge.fml.loading.moddiscovery.ModFileInfo mfi : ModList.get().getModFiles()) {
                        if (mfi == null || mfi.getFile() == null || mfi.getFile().getFilePath() == null) continue;
                        java.nio.file.Path p = mfi.getFile().getFilePath();
                        String modId = (mfi.getMods() != null && !mfi.getMods().isEmpty()) ? mfi.getMods().get(0).getModId() : "";
                        if (java.nio.file.Files.isRegularFile(p)) {
                            net.minecraft.resources.FilePack fp = new net.minecraft.resources.FilePack(p.toFile());
                            fp.getResourceNamespaces(net.minecraft.resources.ResourcePackType.CLIENT_RESOURCES);
                            INSTANCE.resourcePackList.add(fp);
                        } else if (java.nio.file.Files.isDirectory(p)) {
                            INSTANCE.resourcePackList.add(new FMLFolderResourcePack(p.toFile(), modId));
                        }
                    }
                } catch (Throwable ignored) {}
            }
            return INSTANCE;
        }
        @javax.annotation.Nullable
        public net.minecraft.resources.IResourcePack getResourcePackFor(String modId) { return null; }
        public void refreshResources(Object... types) {}
    }

    public static java.io.File getCurrentSaveRootDirectory() {
        net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        if (srv != null) {
            java.io.File f = srv.func_240776_a_(net.minecraft.world.storage.FolderName.DOT).toFile();
            if (f != null) return f;
        }
        return new java.io.File(".");
    }

    public static class LegacyV2Adapter implements net.minecraft.resources.IResourcePack {
        public net.minecraft.resources.IResourcePack pack;
        @Override public java.io.InputStream getRootResourceStream(String fileName) throws java.io.IOException { return pack != null ? pack.getRootResourceStream(fileName) : null; }
        @Override public java.io.InputStream getResourceStream(net.minecraft.resources.ResourcePackType type, net.minecraft.util.ResourceLocation location) throws java.io.IOException { return pack.getResourceStream(type, location); }
        @Override public java.util.Collection<net.minecraft.util.ResourceLocation> getAllResourceLocations(net.minecraft.resources.ResourcePackType type, String namespaceIn, String pathIn, int maxDepthIn, java.util.function.Predicate<String> filterIn) { return java.util.Collections.emptyList(); }
        @Override public boolean resourceExists(net.minecraft.resources.ResourcePackType type, net.minecraft.util.ResourceLocation location) { return pack != null && pack.resourceExists(type, location); }
        @Override public java.util.Set<String> getResourceNamespaces(net.minecraft.resources.ResourcePackType type) { return pack != null ? pack.getResourceNamespaces(type) : java.util.Collections.emptySet(); }
        @Override public <T> T getMetadata(net.minecraft.resources.data.IMetadataSectionSerializer<T> deserializer) throws java.io.IOException { return pack != null ? pack.getMetadata(deserializer) : null; }
        @Override public String getName() { return pack != null ? pack.getName() : "legacy"; }
        @Override public void close() {}
    }

    public static class FMLConstructionEvent {${if (includeAsmDataTable) "\n        public $asmPkg.ModporterLegacyAsmDataTable getASMHarvestedData() {\n            return $asmPkg.ModporterLegacyAsmDataTable.current();\n        }" else ""}
    }
}
"""

    private fun renderLegacyAsmDataTableClass(pkg: String): String = """package $pkg;

import java.io.File;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.loading.moddiscovery.ModFile;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import net.minecraftforge.forgespi.language.IModFileInfo;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.forgespi.language.ModFileScanData;

/**
 * Zero-reflection adapter backing Forge 1.12.2 ASMDataTable with ModFileScanData from ModList.get().
 */
public final class ModporterLegacyAsmDataTable {
    public static final class ModCandidate {
        private final String modId;
        private final Set<String> classList = new LinkedHashSet<>();

        public ModCandidate(String modId) { this.modId = modId; }

        public File getModContainer() {
            try {
                if (modId != null) {
                    ModFileInfo info = ModList.get().getModFileById(modId);
                    if (info != null && info.getFile() != null && info.getFile().getFilePath() != null) {
                        return info.getFile().getFilePath().toFile();
                    }
                }
            } catch (Throwable ignored) {}
            return new File(".");
        }

        public List<ModContainer> getContainedMods() {
            ModContainer mc = modId != null ? ModList.get().getModContainerById(modId).orElse(null) : null;
            if (mc == null) mc = ModLoadingContext.get().getActiveContainer();
            return mc != null ? Collections.singletonList(mc) : Collections.emptyList();
        }

        public Set<String> getClassList() {
            return Collections.unmodifiableSet(classList);
        }

        void addClass(String clsName) {
            if (clsName != null && !clsName.isEmpty()) {
                classList.add(clsName);
            }
        }
    }

    public static final class ASMData {
        private final String annotationName;
        private final String className;
        private final String objectName;
        private final Map<String, Object> annotationInfo;
        private final ModCandidate candidate;

        public ASMData(ModCandidate candidate, String annotationName, String className, String objectName, Map<String, Object> annotationInfo) {
            this.candidate = candidate;
            this.annotationName = annotationName;
            this.className = className;
            this.objectName = objectName;
            this.annotationInfo = annotationInfo != null ? annotationInfo : Collections.emptyMap();
        }

        public ModCandidate getCandidate() { return candidate; }
        public String getAnnotationName() { return annotationName; }
        public String getClassName() { return className; }
        public String getObjectName() { return objectName; }
        public Map<String, Object> getAnnotationInfo() { return annotationInfo; }
    }

    private final Map<String, Set<ASMData>> byAnnotation = new LinkedHashMap<>();
    private final Map<String, Set<ModCandidate>> byPackage = new LinkedHashMap<>();

    private void indexClassForCandidate(String clsName, ModCandidate cand) {
        if (clsName == null || clsName.isEmpty()) return;
        cand.addClass(clsName);
        int dot = clsName.lastIndexOf('.');
        if (dot > 0) {
            byPackage.computeIfAbsent(clsName.substring(0, dot), k -> new LinkedHashSet<>()).add(cand);
        }
    }

    private ModporterLegacyAsmDataTable() {
        for (ModFileScanData scan : ModList.get().getAllScanData()) {
            String modId = null;
            for (IModFileInfo fileInfo : scan.getIModInfoData()) {
                for (IModInfo info : fileInfo.getMods()) {
                    if (info.getModId() != null) { modId = info.getModId(); break; }
                }
                if (modId != null) break;
            }
            ModCandidate cand = new ModCandidate(modId);
            for (IModFileInfo fileInfo : scan.getIModInfoData()) {
                if (fileInfo instanceof ModFileInfo) {
                    try {
                        ModFile mf = ((ModFileInfo) fileInfo).getFile();
                        if (mf != null) {
                            Path root = mf.findResource("");
                            mf.scanFile(p -> {
                                String raw = p.toString();
                                if (raw.endsWith(".class")) {
                                    String rel = root != null ? root.relativize(p).toString() : raw;
                                    String norm = rel.replace('\\', '/');
                                    while (norm.startsWith("/")) norm = norm.substring(1);
                                    if (norm.endsWith(".class")) {
                                        indexClassForCandidate(norm.substring(0, norm.length() - 6).replace('/', '.'), cand);
                                    }
                                }
                            });
                        }
                    } catch (Throwable ignored) {}
                }
            }
            for (ModFileScanData.AnnotationData ad : scan.getAnnotations()) {
                String annName = ad.getAnnotationType().getClassName();
                String clsName = ad.getClassType().getClassName();
                String objName = ad.getMemberName() != null ? ad.getMemberName() : clsName;
                indexClassForCandidate(clsName, cand);
                byAnnotation.computeIfAbsent(annName, k -> new LinkedHashSet<>())
                    .add(new ASMData(cand, annName, clsName, objName, ad.getAnnotationData()));
            }
        }
    }

    public static ModporterLegacyAsmDataTable current() {
        return new ModporterLegacyAsmDataTable();
    }

    public Set<ASMData> getAll(String annotation) {
        return byAnnotation.getOrDefault(annotation, Collections.emptySet());
    }

    public Set<ModCandidate> getCandidatesFor(String pkg) {
        return byPackage.getOrDefault(pkg, Collections.emptySet());
    }
}
"""

    private fun renderLegacyCoremodStubsClass(pkg: String): String = """package $pkg;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Compilation-preserving 1.16.5 compatibility stubs for LaunchWrapper/IFMLLoadingPlugin symbols.
 */
public final class ModporterLegacyCoremodStubs {
    private ModporterLegacyCoremodStubs() {}

    public interface IClassTransformer {
        byte[] transform(String name, String transformedName, byte[] basicClass);
    }

    public interface IFMLCallHook {
        Void call() throws Exception;
        default void injectData(Map<String, Object> data) {}
    }

    public interface IFMLLoadingPlugin {
        String[] getASMTransformerClass();
        String getModContainerClass();
        String getSetupClass();
        void injectData(Map<String, Object> data);
        String getAccessTransformerClass();

        @Retention(RetentionPolicy.RUNTIME)
        @interface SortingIndex { int value() default 0; }
        @Retention(RetentionPolicy.RUNTIME)
        @interface TransformerExclusions { String[] value() default {}; }
        @Retention(RetentionPolicy.RUNTIME)
        @interface MCVersion { String value() default ""; }
        @Retention(RetentionPolicy.RUNTIME)
        @interface Name { String value() default ""; }
    }

    public static final class LaunchClassLoader extends ClassLoader {
        public LaunchClassLoader(ClassLoader parent) { super(parent); }
        public void addURL(java.net.URL url) {}
        public void registerTransformer(String transformerClassName) {}
    }

    public interface ITweaker {
        void acceptOptions(java.util.List<String> args, java.io.File gameDir, java.io.File assetsDir, String profile);
        void injectIntoClassLoader(LaunchClassLoader classLoader);
        String getLaunchTarget();
        String[] getLaunchArguments();
    }

    public static class FMLInjectionAndSortingTweaker implements ITweaker {
        @Override public void acceptOptions(java.util.List<String> args, java.io.File gameDir, java.io.File assetsDir, String profile) {}
        @Override public void injectIntoClassLoader(LaunchClassLoader classLoader) {}
        @Override public String getLaunchTarget() { return ""; }
        @Override public String[] getLaunchArguments() { return new String[0]; }
    }

    public static final class CoreModManager {
        public static final Map<String, Integer> tweakSorting = new ConcurrentHashMap<>();
        private static final java.util.List<String> IGNORED_MODS = new java.util.concurrent.CopyOnWriteArrayList<>();
        private static final java.util.List<String> REPARSEABLE_COREMODS = new java.util.concurrent.CopyOnWriteArrayList<>();
        public static java.util.List<String> getIgnoredMods() { return IGNORED_MODS; }
        public static java.util.List<String> getReparseableCoremods() { return REPARSEABLE_COREMODS; }
    }

    public static final class Launch {
        public static final Map<String, Object> blackboard = new ConcurrentHashMap<>();
        public static LaunchClassLoader classLoader;
        public static java.io.File minecraftHome = new java.io.File(".");
        static {
            try {
                java.nio.file.Path gd = net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get();
                if (gd != null) minecraftHome = gd.toFile();
            } catch (Throwable ignored) {}
            boolean packagedJar = false;
            try {
                java.security.CodeSource cs = ModporterLegacyCoremodStubs.class.getProtectionDomain().getCodeSource();
                if (cs != null && cs.getLocation() != null) {
                    String loc = cs.getLocation().getPath();
                    packagedJar = loc != null && loc.endsWith(".jar");
                }
            } catch (Throwable ignored) {}
            blackboard.put("fml.deobfuscatedEnvironment", Boolean.valueOf(!packagedJar && !net.minecraftforge.fml.loading.FMLEnvironment.production));
            blackboard.put("Tweaks", new java.util.concurrent.CopyOnWriteArrayList<ITweaker>());
        }
    }

    public static final class FMLDeobfuscatingRemapper {
        public static final FMLDeobfuscatingRemapper INSTANCE = new FMLDeobfuscatingRemapper();
        public String unmap(String typeName) { return typeName; }
        public String mapMethodName(String owner, String name, String desc) { return name; }
        public String mapFieldName(String owner, String name, String desc) { return name; }
    }

    public static class AccessTransformer {
        public AccessTransformer() {}
        public AccessTransformer(String file) throws java.io.IOException {}
    }
}

"""

    private fun renderLegacyBlockEnumsClass(pkg: String): String = """package $pkg;

import net.minecraft.util.Direction;
import net.minecraft.util.IStringSerializable;

/**
 * Compatibility holders for legacy flattened BlockLog.EnumAxis and BlockLever.EnumOrientation enums.
 */
public final class ModporterLegacyBlockEnums {
    private ModporterLegacyBlockEnums() {}

    public enum BlockLogEnumAxis implements IStringSerializable {
        X("x"),
        Y("y"),
        Z("z"),
        NONE("none");

        private final String name;
        BlockLogEnumAxis(String name) { this.name = name; }

        @Override
        public String getString() { return this.name; }

        public static BlockLogEnumAxis fromFacingAxis(Direction.Axis axis) {
            switch (axis) {
                case X: return X;
                case Y: return Y;
                case Z: return Z;
                default: return NONE;
            }
        }

        public Direction.Axis toAxis() {
            switch (this) {
                case X: return Direction.Axis.X;
                case Z: return Direction.Axis.Z;
                default: return Direction.Axis.Y;
            }
        }
    }

    public enum BlockLeverEnumOrientation implements IStringSerializable {
        DOWN_X(0, "down_x", Direction.DOWN),
        EAST(1, "east", Direction.EAST),
        WEST(2, "west", Direction.WEST),
        SOUTH(3, "south", Direction.SOUTH),
        NORTH(4, "north", Direction.NORTH),
        UP_Z(5, "up_z", Direction.UP),
        UP_X(6, "up_x", Direction.UP),
        DOWN_Z(7, "down_z", Direction.DOWN);

        private final int meta;
        private final String name;
        private final Direction facing;

        BlockLeverEnumOrientation(int meta, String name, Direction facing) {
            this.meta = meta;
            this.name = name;
            this.facing = facing;
        }

        public int getMetadata() { return this.meta; }
        public Direction getFacing() { return this.facing; }
        @Override
        public String getString() { return this.name; }

        public static BlockLeverEnumOrientation forFacings(Direction clickedSide, Direction entityFacing) {
            switch (clickedSide) {
                case DOWN: return entityFacing.getAxis() == Direction.Axis.X ? DOWN_X : DOWN_Z;
                case UP: return entityFacing.getAxis() == Direction.Axis.X ? UP_X : UP_Z;
                case NORTH: return NORTH;
                case SOUTH: return SOUTH;
                case WEST: return WEST;
                case EAST: return EAST;
                default: return NORTH;
            }
        }

        public static net.minecraft.block.BlockState withLeverOrientation(net.minecraft.block.BlockState state, @javax.annotation.Nullable BlockLeverEnumOrientation ori) {
            if (state == null || ori == null) return state;
            net.minecraft.state.properties.AttachFace face;
            Direction dir;
            switch (ori) {
                case DOWN_X: face = net.minecraft.state.properties.AttachFace.CEILING; dir = Direction.EAST; break;
                case DOWN_Z: face = net.minecraft.state.properties.AttachFace.CEILING; dir = Direction.SOUTH; break;
                case UP_X: face = net.minecraft.state.properties.AttachFace.FLOOR; dir = Direction.EAST; break;
                case UP_Z: face = net.minecraft.state.properties.AttachFace.FLOOR; dir = Direction.SOUTH; break;
                default: face = net.minecraft.state.properties.AttachFace.WALL; dir = ori.getFacing().getAxis().isHorizontal() ? ori.getFacing() : Direction.NORTH; break;
            }
            if (state.hasProperty(net.minecraft.block.LeverBlock.FACE)) {
                state = state.with(net.minecraft.block.LeverBlock.FACE, face);
            }
            if (state.hasProperty(net.minecraft.block.LeverBlock.HORIZONTAL_FACING)) {
                state = state.with(net.minecraft.block.LeverBlock.HORIZONTAL_FACING, dir);
            }
            return state;
        }
    }

    public static final class LegacyChestType {
        public static final LegacyChestType BASIC = new LegacyChestType("BASIC");
        public static final LegacyChestType TRAP = new LegacyChestType("TRAP");
        private static final java.util.Map<String, LegacyChestType> EXTRA = new java.util.concurrent.ConcurrentHashMap<>();
        private final String name;
        private LegacyChestType(String name) { this.name = name; }
        public String name() { return this.name; }
        @Override public String toString() { return this.name; }
        public static LegacyChestType create(String name, Object... args) {
            if (name == null) return BASIC;
            if ("BASIC".equalsIgnoreCase(name)) return BASIC;
            if ("TRAP".equalsIgnoreCase(name)) return TRAP;
            return EXTRA.computeIfAbsent(name, LegacyChestType::new);
        }
    }

    private static final java.util.Map<net.minecraft.block.Block, LegacyChestType> CHEST_TYPES = new java.util.concurrent.ConcurrentHashMap<>();

    public static void registerChestType(@javax.annotation.Nullable net.minecraft.block.Block block, @javax.annotation.Nullable LegacyChestType type) {
        if (block != null && type != null) CHEST_TYPES.put(block, type);
    }

    public static LegacyChestType getChestType(@javax.annotation.Nullable net.minecraft.tileentity.TileEntity te) {
        if (te != null && te.hasWorld() && te.getBlockState() != null) {
            LegacyChestType t = CHEST_TYPES.get(te.getBlockState().getBlock());
            if (t != null) return t;
        }
        return LegacyChestType.BASIC;
    }
}
"""

    private fun renderLegacyDataFixerClass(pkg: String): String = """package $pkg;

import net.minecraft.nbt.CompoundNBT;

/**
 * Compatibility bridge for 1.12.2 IDataFixer / IDataWalker / FixTypes types.
 */
public final class ModporterLegacyDataFixer {
    private ModporterLegacyDataFixer() {}

    public interface IDataFixer {
        CompoundNBT process(FixTypes type, CompoundNBT compound, int versionIn);
        default CompoundNBT process(FixTypes type, CompoundNBT compound) {
            return process(type, compound, 0);
        }
    }

    public interface IDataWalker {
        CompoundNBT process(IDataFixer fixer, CompoundNBT compound, int version);
    }

    public interface IFixableData {
        int getFixVersion();
        CompoundNBT fixTagCompound(CompoundNBT compound);
    }

    public enum FixTypes {
        LEVEL, PLAYER, CHUNK, BLOCK_ENTITY, ENTITY, ITEM_INSTANCE, OPTIONS, STRUCTURE
    }

    public static CompoundNBT processInventory(IDataFixer fixer, CompoundNBT compound, int version, String key) {
        return compound;
    }

    public static CompoundNBT processItemStack(IDataFixer fixer, CompoundNBT compound, int version, String key) {
        return compound;
    }

    public static class DataFixer implements IDataFixer {
        @Override
        public CompoundNBT process(FixTypes type, CompoundNBT compound, int versionIn) {
            return compound;
        }
        public void registerWalker(FixTypes type, IDataWalker walker) {}
        public void registerFix(FixTypes type, IFixableData fixable) {}
    }

    public static class ModFixs {
        public void registerFix(FixTypes type, IFixableData fixable) {}
        public void registerFix(Object type, Object fixable) {}
    }

    public static class CompoundDataFixer extends DataFixer {
        public static final CompoundDataFixer INSTANCE = new CompoundDataFixer();
        public ModFixs init(String modId, int version) { return new ModFixs(); }
    }

    public static class ItemStackDataLists implements IDataWalker {
        public ItemStackDataLists(Class<?> cls, String... keys) {}
        @Override
        public CompoundNBT process(IDataFixer fixer, CompoundNBT compound, int version) {
            return compound;
        }
    }

    public static class ItemStackData extends ItemStackDataLists {
        public ItemStackData(Class<?> cls, String... keys) { super(cls, keys); }
    }
}
"""

    private fun renderLegacyGuiConfigClass(pkg: String): String = """package $pkg;

import java.util.List;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.util.text.StringTextComponent;

/**
 * Compatibility bridge for 1.12.2 GuiConfig screens onto 1.16.5 Screen.
 */
public final class ModporterLegacyGuiConfig {
    private ModporterLegacyGuiConfig() {}

    public enum ConfigGuiType {
        STRING, INTEGER, BOOLEAN, DOUBLE, COLOR, MOD_ID, CONFIG_CATEGORY
    }

    public interface IConfigElement {
        String getName();
        default String getComment() { return null; }
        default List<IConfigElement> getChildElements() { return java.util.Collections.emptyList(); }
        default boolean requiresWorldRestart() { return false; }
        default boolean requiresMcRestart() { return false; }
        default Object[] getDefaults() { return new Object[0]; }
        default Object[] getList() { return getDefaults(); }
        default void set(Object value) {}
        default void set(Object[] aVal) {}
    }

    public static class ConfigElement implements IConfigElement {
        private final String name;
        public ConfigElement(Object propertyOrCategory) {
            this.name = propertyOrCategory != null ? propertyOrCategory.toString() : "";
        }
        @Override
        public String getName() { return name; }
    }

    public static final class DummyConfigElement {
        public static class DummyCategoryElement implements IConfigElement {
            private final String name;
            public DummyCategoryElement(String name, String langKey, Class<? extends GuiConfigEntries.IConfigEntry> entryClass) {
                this.name = name;
            }
            public DummyCategoryElement(String name, String langKey, List<IConfigElement> childElements) {
                this.name = name;
            }
            public DummyCategoryElement(String name, String langKey, List<IConfigElement> childElements, Class<? extends GuiConfigEntries.IConfigEntry> entryClass) {
                this.name = name;
            }
            @Override
            public String getName() { return name; }
        }

        public static class DummyListElement implements IConfigElement {
            private final String name;
            private Object[] defaults;
            private Object[] values;
            public DummyListElement(String name, Object[] defaultValues, ConfigGuiType type, String langKey) {
                this.name = name;
                this.defaults = defaultValues != null ? defaultValues.clone() : new Object[0];
                this.values = defaultValues != null ? defaultValues.clone() : new Object[0];
            }
            public DummyListElement(String name, Object[] defaultValues, ConfigGuiType type, String langKey, boolean isListFixedLength) {
                this(name, defaultValues, type, langKey);
            }
            public DummyListElement(String name, Object[] defaultValues, ConfigGuiType type, String langKey, boolean isListFixedLength, int maxListLength, java.util.regex.Pattern validStringPattern, Object minValue, Object maxValue) {
                this(name, defaultValues, type, langKey);
            }
            @Override public String getName() { return name; }
            @Override public Object[] getDefaults() { return defaults; }
            @Override public Object[] getList() { return values; }
            @Override public void set(Object[] aVal) {
                Object[] copy = aVal != null ? aVal.clone() : new Object[0];
                this.values = copy;
                this.defaults = copy;
            }
            @Override public void set(Object value) {
                if (value instanceof Object[]) set((Object[]) value);
            }
        }
    }

    private static final java.util.Map<net.minecraft.client.gui.widget.Widget, Integer> WIDGET_IDS =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static <W extends net.minecraft.client.gui.widget.Widget> W registerWidgetId(W widget, int id) {
        if (widget != null) WIDGET_IDS.put(widget, id);
        return widget;
    }

    public static int getWidgetId(net.minecraft.client.gui.widget.Widget widget) {
        Integer id = widget != null ? WIDGET_IDS.get(widget) : null;
        return id != null ? id : -1;
    }

    public static class GuiButtonExt extends net.minecraft.client.gui.widget.button.Button {
        public int id;
        public GuiButtonExt(int id, int xPos, int yPos, String displayString) {
            this(id, xPos, yPos, 200, 20, displayString, b -> {});
        }
        public GuiButtonExt(int id, int xPos, int yPos, String displayString, net.minecraft.client.gui.widget.button.Button.IPressable onPress) {
            this(id, xPos, yPos, 200, 20, displayString, onPress);
        }
        public GuiButtonExt(int id, int xPos, int yPos, int width, int height, String displayString) {
            this(id, xPos, yPos, width, height, displayString, b -> {});
        }
        public GuiButtonExt(int id, int xPos, int yPos, int width, int height, String displayString, net.minecraft.client.gui.widget.button.Button.IPressable onPress) {
            super(xPos, yPos, width, height, new StringTextComponent(displayString != null ? displayString : ""), onPress != null ? onPress : b -> {});
            this.id = id;
            registerWidgetId(this, id);
        }
        public boolean isMouseOver() { return this.isHovered(); }
    }

    public static class GuiCheckBox extends net.minecraft.client.gui.widget.button.Button {
        public int id;
        private boolean isChecked;
        private final String labelText;
        public GuiCheckBox(int id, int xPos, int yPos, String displayString, boolean isChecked) {
            this(id, xPos, yPos, displayString, isChecked, b -> {});
        }
        public GuiCheckBox(int id, int xPos, int yPos, String displayString, boolean isChecked, net.minecraft.client.gui.widget.button.Button.IPressable onPress) {
            super(xPos, yPos, 16 + (displayString != null ? displayString.length() * 6 : 0), 11,
                new StringTextComponent((isChecked ? "[x] " : "[ ] ") + (displayString != null ? displayString : "")),
                onPress != null ? onPress : b -> {});
            this.id = id;
            registerWidgetId(this, id);
            this.isChecked = isChecked;
            this.labelText = displayString != null ? displayString : "";
        }
        private void updateLabel() {
            this.setMessage(new StringTextComponent((this.isChecked ? "[x] " : "[ ] ") + this.labelText));
        }
        @Override
        public void onPress() {
            this.isChecked = !this.isChecked;
            updateLabel();
            super.onPress();
        }
        public boolean isChecked() { return this.isChecked; }
        public void setIsChecked(boolean isChecked) {
            this.isChecked = isChecked;
            updateLabel();
        }
        public boolean isMouseOver() { return this.isHovered(); }
    }

    public static class GuiSlider extends net.minecraft.client.gui.widget.button.Button {
        public interface ISlider {
            void onChangeSliderValue(GuiSlider slider);
        }
        public int id;
        public double sliderValue = 1.0D;
        public String dispString = "";
        public boolean dragging = false;
        public boolean showDecimal = true;
        public double minValue = 0.0D;
        public double maxValue = 5.0D;
        public int precision = 1;
        public ISlider parent = null;
        public String suffix = "";
        public boolean drawString = true;

        public GuiSlider(int id, int xPos, int yPos, int width, int height, String prefix, String suf, double minVal, double maxVal, double currentVal, boolean showDec, boolean drawStr) {
            this(id, xPos, yPos, width, height, prefix, suf, minVal, maxVal, currentVal, showDec, drawStr, null, b -> {});
        }
        public GuiSlider(int id, int xPos, int yPos, int width, int height, String prefix, String suf, double minVal, double maxVal, double currentVal, boolean showDec, boolean drawStr, net.minecraft.client.gui.widget.button.Button.IPressable onPress) {
            this(id, xPos, yPos, width, height, prefix, suf, minVal, maxVal, currentVal, showDec, drawStr, null, onPress);
        }
        public GuiSlider(int id, int xPos, int yPos, String prefix, double minVal, double maxVal, double currentVal, ISlider par) {
            this(id, xPos, yPos, 150, 20, prefix, "", minVal, maxVal, currentVal, true, true, par, b -> {});
        }
        public GuiSlider(int id, int xPos, int yPos, String prefix, double minVal, double maxVal, double currentVal, ISlider par, net.minecraft.client.gui.widget.button.Button.IPressable onPress) {
            this(id, xPos, yPos, 150, 20, prefix, "", minVal, maxVal, currentVal, true, true, par, onPress);
        }
        public GuiSlider(int id, int xPos, int yPos, int width, int height, String prefix, String suf, double minVal, double maxVal, double currentVal, boolean showDec, boolean drawStr, ISlider par) {
            this(id, xPos, yPos, width, height, prefix, suf, minVal, maxVal, currentVal, showDec, drawStr, par, b -> {});
        }
        public GuiSlider(int id, int xPos, int yPos, int width, int height, String prefix, String suf, double minVal, double maxVal, double currentVal, boolean showDec, boolean drawStr, ISlider par, net.minecraft.client.gui.widget.button.Button.IPressable onPress) {
            super(xPos, yPos, width, height, StringTextComponent.EMPTY, onPress != null ? onPress : b -> {});
            this.id = id;
            registerWidgetId(this, id);
            this.minValue = minVal;
            this.maxValue = maxVal;
            this.sliderValue = (maxVal > minVal) ? Math.max(0.0D, Math.min(1.0D, (currentVal - minVal) / (maxVal - minVal))) : 0.0D;
            this.dispString = prefix != null ? prefix : "";
            this.parent = par;
            this.suffix = suf != null ? suf : "";
            this.showDecimal = showDec;
            this.drawString = drawStr;
            updateSlider();
        }
        public int getValueInt() { return (int) Math.round(getValue()); }
        public double getValue() { return this.sliderValue * (this.maxValue - this.minValue) + this.minValue; }
        public void setValue(double d) {
            this.sliderValue = (this.maxValue > this.minValue) ? Math.max(0.0D, Math.min(1.0D, (d - this.minValue) / (this.maxValue - this.minValue))) : 0.0D;
            updateSlider();
        }
        public void updateSlider() {
            if (this.sliderValue < 0.0D) this.sliderValue = 0.0D;
            if (this.sliderValue > 1.0D) this.sliderValue = 1.0D;
            String val = this.showDecimal ? String.format(java.util.Locale.ROOT, "%." + this.precision + "f", getValue()) : Integer.toString(getValueInt());
            this.setMessage(this.drawString ? new StringTextComponent(this.dispString + val + this.suffix) : StringTextComponent.EMPTY);
            if (this.parent != null) this.parent.onChangeSliderValue(this);
        }
        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (super.mouseClicked(mouseX, mouseY, button)) {
                this.sliderValue = (double) (mouseX - (this.x + 4)) / (double) (this.width - 8);
                updateSlider();
                this.dragging = true;
                return true;
            }
            return false;
        }
        @Override
        protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) {
            if (this.visible && this.active && this.dragging) {
                this.sliderValue = (double) (mouseX - (this.x + 4)) / (double) (this.width - 8);
                updateSlider();
            }
        }
        @Override
        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            this.dragging = false;
            return super.mouseReleased(mouseX, mouseY, button);
        }
        public boolean isMouseOver() { return this.isHovered(); }
    }

    public static class GuiEditArray extends Screen {
        protected final Screen parentScreen;
        protected final IConfigElement configElement;
        protected final int slotIndex;
        protected final Object[] currentValues;
        protected final boolean enabled;
        public GuiEditArray(Screen parentScreen, IConfigElement configElement, int slotIndex, Object[] currentValues, boolean enabled) {
            super(new StringTextComponent(configElement != null && configElement.getName() != null ? configElement.getName() : "Edit List"));
            this.parentScreen = parentScreen;
            this.configElement = configElement;
            this.slotIndex = slotIndex;
            this.currentValues = currentValues != null ? currentValues.clone() : new Object[0];
            this.enabled = enabled;
        }
        @Override
        protected void init() {
            super.init();
            this.addButton(new net.minecraft.client.gui.widget.button.Button(this.width / 2 - 50, this.height - 28, 100, 20, new StringTextComponent("Done"), b -> onClose()));
        }
        @Override
        public void onClose() {
            if (this.configElement != null && this.enabled) {
                this.configElement.set(this.currentValues);
            }
            if (this.minecraft != null) {
                this.minecraft.displayGuiScreen(this.parentScreen);
            }
        }
    }

    public static class GuiConfigEntries {
        public interface IConfigEntry {}
        public static class CategoryEntry implements IConfigEntry {
            protected final GuiConfig owningScreen;
            protected final GuiConfigEntries owningEntryList;
            protected final IConfigElement configElement;
            public CategoryEntry(GuiConfig owningScreen, GuiConfigEntries owningEntryList, IConfigElement configElement) {
                this.owningScreen = owningScreen;
                this.owningEntryList = owningEntryList;
                this.configElement = configElement;
            }
            protected Screen buildChildScreen() { return owningScreen; }
        }
    }

    public static class GuiConfig extends Screen {
        public final Screen parentScreen;
        public final String modID;
        public final boolean allRequireWorldRestart;
        public final boolean allRequireMcRestart;
        public final String title;
        public GuiConfig(Screen parentScreen, List<IConfigElement> configElements, String modID, boolean allRequireWorldRestart, boolean allRequireMcRestart, String title) {
            super(new StringTextComponent(title != null ? title : modID));
            this.parentScreen = parentScreen;
            this.modID = modID;
            this.allRequireWorldRestart = allRequireWorldRestart;
            this.allRequireMcRestart = allRequireMcRestart;
            this.title = title;
        }
        public GuiConfig(Screen parentScreen, List<IConfigElement> configElements, String modID, boolean allRequireWorldRestart, boolean allRequireMcRestart, String title, String titleLine2) {
            this(parentScreen, configElements, modID, allRequireWorldRestart, allRequireMcRestart, title);
        }
        public GuiConfig(Screen parentScreen, List<IConfigElement> configElements, String modID, String configID, boolean allRequireWorldRestart, boolean allRequireMcRestart, String title) {
            this(parentScreen, configElements, modID, allRequireWorldRestart, allRequireMcRestart, title);
        }
        public static String getAbridgedConfigPath(String path) { return path != null ? path : ""; }
        public void drawToolTip(List<String> stringList, int x, int y) {
            if (stringList == null || stringList.isEmpty()) return;
            List<net.minecraft.util.text.ITextComponent> comps = new java.util.ArrayList<>(stringList.size());
            for (String s : stringList) comps.add(new StringTextComponent(s != null ? s : ""));
            this.func_243308_b(new com.mojang.blaze3d.matrix.MatrixStack(), comps, x, y);
        }
    }
}
"""

    private fun renderLegacyVersioningClass(pkg: String): String = """package $pkg;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

/**
 * Zero-reflection 1.16.5 compatibility bridge for legacy FML version range parsing.
 */
public final class ModporterLegacyVersioning {
    private ModporterLegacyVersioning() {}

    public static class InvalidVersionSpecificationException extends Exception {
        public InvalidVersionSpecificationException(String msg) { super(msg); }
        public InvalidVersionSpecificationException(String msg, Throwable cause) { super(msg, cause); }
    }

    public interface ArtifactVersion extends Comparable<ArtifactVersion> {
        String getLabel();
        String getVersionString();
        boolean containsVersion(ArtifactVersion version);
        String getRangeString();
    }

    public static class DefaultArtifactVersion implements ArtifactVersion {
        private final String label;
        private final String version;
        private final VersionRange range;

        public DefaultArtifactVersion(String versionNumber) {
            this.label = null;
            this.version = versionNumber != null ? versionNumber.trim() : "0";
            this.range = null;
        }

        public DefaultArtifactVersion(String label, VersionRange range) {
            this.label = label;
            this.range = range;
            this.version = range != null ? range.toString() : "0";
        }

        public DefaultArtifactVersion(String label, String versionNumber) {
            this.label = label;
            this.version = versionNumber != null ? versionNumber.trim() : "0";
            this.range = null;
        }

        @Override public String getLabel() { return this.label; }
        @Override public String getVersionString() { return this.version; }
        @Override public String getRangeString() { return this.range != null ? this.range.toString() : this.version; }

        @Override
        public boolean containsVersion(ArtifactVersion other) {
            if (other == null) return false;
            if (this.range != null) return this.range.containsVersion(other);
            return this.compareTo(other) == 0;
        }

        @Override
        public int compareTo(ArtifactVersion o) {
            if (o == null) return 1;
            return compareVersions(this.version, o.getVersionString());
        }

        @Override public String toString() { return this.version; }
        @Override public boolean equals(Object obj) {
            return obj instanceof ArtifactVersion && this.compareTo((ArtifactVersion) obj) == 0;
        }
        @Override public int hashCode() { return this.version.hashCode(); }
    }

    public static final class Restriction {
        public static final Restriction EVERYTHING = new Restriction(null, false, null, false);
        @Nullable private final ArtifactVersion lowerBound;
        private final boolean lowerInclusive;
        @Nullable private final ArtifactVersion upperBound;
        private final boolean upperInclusive;

        public Restriction(@Nullable ArtifactVersion lower, boolean lowerInc, @Nullable ArtifactVersion upper, boolean upperInc) {
            this.lowerBound = lower;
            this.lowerInclusive = lowerInc;
            this.upperBound = upper;
            this.upperInclusive = upperInc;
        }

        public boolean containsVersion(ArtifactVersion version) {
            if (version == null) return false;
            if (lowerBound != null) {
                int cmp = version.compareTo(lowerBound);
                if (lowerInclusive ? cmp < 0 : cmp <= 0) return false;
            }
            if (upperBound != null) {
                int cmp = version.compareTo(upperBound);
                if (upperInclusive ? cmp > 0 : cmp >= 0) return false;
            }
            return true;
        }

        @Nullable public ArtifactVersion getLowerBound() { return lowerBound; }
        public boolean isLowerBoundInclusive() { return lowerInclusive; }
        @Nullable public ArtifactVersion getUpperBound() { return upperBound; }
        public boolean isUpperBoundInclusive() { return upperInclusive; }
    }

    public static final class VersionRange {
        @Nullable private final ArtifactVersion recommendedVersion;
        private final List<Restriction> restrictions;

        private VersionRange(@Nullable ArtifactVersion rec, List<Restriction> restrictions) {
            this.recommendedVersion = rec;
            this.restrictions = restrictions;
        }

        public static VersionRange createFromVersionSpec(@Nullable String spec) throws InvalidVersionSpecificationException {
            if (spec == null || spec.trim().isEmpty()) return new VersionRange(null, java.util.Collections.singletonList(Restriction.EVERYTHING));
            String s = spec.trim();
            List<Restriction> list = new ArrayList<>();
            int idx = 0;
            ArtifactVersion rec = null;
            if (!s.startsWith("[") && !s.startsWith("(")) {
                ArtifactVersion exact = new DefaultArtifactVersion(s);
                list.add(new Restriction(exact, true, exact, true));
                return new VersionRange(exact, list);
            }
            while (idx < s.length()) {
                char open = s.charAt(idx);
                if (open != '[' && open != '(') {
                    throw new InvalidVersionSpecificationException("Invalid version range: " + spec);
                }
                int closeIdx = -1;
                for (int k = idx + 1; k < s.length(); k++) {
                    char c = s.charAt(k);
                    if (c == ']' || c == ')') { closeIdx = k; break; }
                }
                if (closeIdx < 0) throw new InvalidVersionSpecificationException("Unclosed version range: " + spec);
                char close = s.charAt(closeIdx);
                String inner = s.substring(idx + 1, closeIdx).trim();
                boolean lowerInc = open == '[';
                boolean upperInc = close == ']';
                int comma = inner.indexOf(',');
                if (comma < 0) {
                    if (!lowerInc || !upperInc || inner.isEmpty()) {
                        throw new InvalidVersionSpecificationException("Invalid single version range: " + spec);
                    }
                    ArtifactVersion v = new DefaultArtifactVersion(inner);
                    if (rec == null) rec = v;
                    list.add(new Restriction(v, true, v, true));
                } else {
                    String lo = inner.substring(0, comma).trim();
                    String hi = inner.substring(comma + 1).trim();
                    ArtifactVersion loV = lo.isEmpty() ? null : new DefaultArtifactVersion(lo);
                    ArtifactVersion hiV = hi.isEmpty() ? null : new DefaultArtifactVersion(hi);
                    list.add(new Restriction(loV, lowerInc, hiV, upperInc));
                }
                idx = closeIdx + 1;
                while (idx < s.length() && (s.charAt(idx) == ',' || Character.isWhitespace(s.charAt(idx)))) idx++;
            }
            return new VersionRange(rec, list);
        }

        public static VersionRange createFromVersion(String version, @Nullable ArtifactVersion existing) {
            ArtifactVersion v = existing != null ? existing : new DefaultArtifactVersion(version);
            return new VersionRange(v, java.util.Collections.singletonList(new Restriction(v, true, v, true)));
        }

        public boolean containsVersion(@Nullable ArtifactVersion version) {
            if (version == null) return false;
            for (Restriction r : restrictions) {
                if (r.containsVersion(version)) return true;
            }
            return false;
        }

        @Nullable public ArtifactVersion getRecommendedVersion() { return recommendedVersion; }
        public List<Restriction> getRestrictions() { return restrictions; }
        public boolean isUnboundedAbove() {
            for (Restriction r : restrictions) {
                if (r.getUpperBound() == null) return true;
            }
            return false;
        }
        public boolean hasRestrictions() { return !restrictions.isEmpty(); }
    }

    public static int compareVersions(@Nullable String a, @Nullable String b) {
        String sa = a != null ? a.trim() : "";
        String sb = b != null ? b.trim() : "";
        String[] pa = sa.split("[._-]");
        String[] pb = sb.split("[._-]");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            String xa = i < pa.length ? pa[i] : "0";
            String xb = i < pb.length ? pb[i] : "0";
            try {
                int ia = Integer.parseInt(xa);
                int ib = Integer.parseInt(xb);
                if (ia != ib) return Integer.compare(ia, ib);
            } catch (NumberFormatException e) {
                int c = xa.compareTo(xb);
                if (c != 0) return c;
            }
        }
        return 0;
    }
}
"""
}
