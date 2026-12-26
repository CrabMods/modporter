// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Transports 1.21.1 `Ingredient.Value` / `Ingredient.ItemValue` / `Ingredient.TagValue` APIs, `@Mixin(Ingredient.class)`
 * value-accessor interfaces, and `@Mixin(Ingredient.TagValue.class)` `getItems` HEAD hooks to `LegacyIngredientValues`
 * (zero reflection, pure vanilla 26.1.2 `net.minecraft.*`, extracted outside any source mixin package).
 *
 * Unrelated untyped `Object instanceof Ingredient.TagValue` probes and escaping `Ingredient.fromValues(stream)` calls
 * remain excluded and continue to fail closed in `Neo2612ItemRecipeContracts.ingredientValues`.
 */
internal class Neo2612LegacyIngredientValues(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val helperPackage: String,
    private val mixins: Neo2612GeneratedMixins
) {
    private val helperFqn get() = "$helperPackage.LegacyIngredientValues"
    private val hookClassName = "LegacyIngredientTagHook"
    private val hookFqn get() = "$helperPackage.$hookClassName"
    private var used = false
    private val generatedExtras = linkedMapOf<Path, String>()
    private var tagItemsHookCall: String = ""

    private data class AccessorBinding(
        val ifaceFqn: String,
        val simpleName: String,
        val getValuesMethod: String?,
        val callFromValuesMethod: String?,
        val setItemStacksMethod: String?
    )

    private val accessorBindings = mutableMapOf<String, AccessorBinding>()
    private val accessorUnits = Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    private val tagValueMixinUnits = Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    private val handledValueTypes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())

    init {
        discoverContracts()
    }

    fun ownsType(type: ClassOrInterfaceType): Boolean = type in handledValueTypes

    private fun discoverContracts() {
        for (unit in units) {
            for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixin = decl.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
                val targets = mixinTargets(mixin)
                if (decl.isInterface && targets == listOf(INGREDIENT)) {
                    var getValues: String? = null
                    var fromValues: String? = null
                    var setStacks: String? = null
                    var allRecognized = decl.methods.isNotEmpty()
                    for (m in decl.methods) {
                        val acc = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Accessor" }
                        val inv = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" }
                        val targetName = (acc ?: inv)?.let(::singleStringMember)
                        when {
                            acc != null && targetName == "values" && m.parameters.isEmpty() -> getValues = m.nameAsString
                            acc != null && targetName == "itemStacks" && m.parameters.size == 1 -> setStacks = m.nameAsString
                            inv != null && targetName == "fromValues" && m.isStatic && m.parameters.size == 1 -> fromValues = m.nameAsString
                            else -> allRecognized = false
                        }
                    }
                    if (allRecognized && (getValues != null || fromValues != null || setStacks != null)) {
                        val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
                        accessorBindings[fqn] = AccessorBinding(fqn, decl.nameAsString, getValues, fromValues, setStacks)
                        accessorUnits += unit
                        used = true
                    }
                } else if (!decl.isInterface && targets == listOf("$INGREDIENT.TagValue")) {
                    val shadowTag = decl.fields.singleOrNull { f ->
                        f.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } &&
                            f.variables.singleOrNull()?.nameAsString == "tag"
                    }
                    val injectMethod = decl.methods.singleOrNull { m ->
                        m.annotations.any { a ->
                            a.nameAsString.substringAfterLast('.') == "Inject" &&
                                a.toString().contains("\"getItems\"") && a.toString().contains("\"HEAD\"") &&
                                a.toString().contains("cancellable = true")
                        } && m.parameters.size == 1 && m.body.isPresent
                    }
                    if (shadowTag != null && injectMethod != null && decl.methods.size == 1 && decl.fields.size == 1) {
                        tagValueMixinUnits += unit
                        used = true
                    }
                }
            }
        }
    }

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>, late: MutableList<() -> Unit>) {
        // 1. Retire @Mixin(Ingredient.class) accessor interfaces (e.g. AccessIngredient).
        if (unit in accessorUnits) {
            val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
            val fqn = decl?.fullyQualifiedName?.orElse(null)
            if (decl != null && fqn != null && fqn in accessorBindings) {
                mixins.retireMainRegistration(project, fqn)
                decl.findAll(ClassOrInterfaceType::class.java).forEach { t ->
                    if (t.nameAsString in VALUE_NAMES) handledValueTypes += t
                }
                actions += {
                    decl.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Mixin" }
                    decl.members.clear()
                    unit.imports.clear()
                }
            }
        }

        // 2. Rewrite call sites of retired @Mixin(Ingredient.class) accessors to LegacyIngredientValues.
        if (accessorBindings.isNotEmpty()) {
            val bySimple = accessorBindings.values.associateBy { it.simpleName }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null) ?: continue
                // Static invoker: AccessIngredient.crafttweaker$callFromValues(stream)
                if (scope is NameExpr && scope.nameAsString in bySimple) {
                    val binding = bySimple.getValue(scope.nameAsString)
                    if (call.nameAsString == binding.callFromValuesMethod && call.arguments.size == 1) {
                        used = true
                        actions += {
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "fromValues", NodeList(call.getArgument(0).clone()))
                            check(call.replace(replacement))
                        }
                        continue
                    }
                }
                // Cast receiver: ((AccessIngredient) (Object) ingredient).crafttweaker$getValues() / setItemStacks(null)
                val unwrapped = unwrapCast(scope, bySimple.keys) ?: continue
                val (ifaceName, innerExpr) = unwrapped
                val binding = bySimple.getValue(ifaceName)
                when {
                    call.nameAsString == binding.getValuesMethod && call.arguments.isEmpty() -> {
                        used = true
                        actions += {
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "valuesOf", NodeList(innerExpr.clone()))
                            check(call.replace(replacement))
                        }
                    }
                    call.nameAsString == binding.setItemStacksMethod && call.arguments.size == 1 -> {
                        used = true
                        actions += {
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helperFqn), "clearCache", NodeList(innerExpr.clone()))
                            check(call.replace(replacement))
                        }
                    }
                }
            }
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in accessorBindings) {
                    actions += { imp.remove() }
                }
            }
        }

        // 3. Retire @Mixin(Ingredient.TagValue.class) and extract its HEAD getItems hook outside any mixin package.
        if (unit in tagValueMixinUnits) {
            val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
            val fqn = decl?.fullyQualifiedName?.orElse(null)
            val injectMethod = decl?.methods?.singleOrNull()
            if (decl != null && fqn != null && injectMethod != null && injectMethod.body.isPresent) {
                mixins.retireMainRegistration(project, fqn)
                decl.findAll(ClassOrInterfaceType::class.java).forEach { t ->
                    if (t.nameAsString in VALUE_NAMES) handledValueTypes += t
                }
                val cirParamName = injectMethod.getParameter(0).nameAsString
                val methodName = injectMethod.nameAsString
                tagItemsHookCall = """
                    |            var modporterCir = new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Collection<ItemStack>>("getItems", true);
                    |            $hookFqn.$methodName(this.tag, modporterCir);
                    |            if (modporterCir.isCancelled()) {
                    |                return modporterCir.getReturnValue();
                    |            }
                """.trimMargin() + "\n"
                // Run extraction in late so api-types.json renames inside the body are already applied.
                late += {
                    val bodyClone = injectMethod.body.orElseThrow().clone()
                    bodyClone.findAll(FieldAccessExpr::class.java).forEach { fa ->
                        if (fa.scope is ThisExpr && fa.nameAsString == "tag") {
                            fa.replace(NameExpr("modporterTag"))
                        }
                    }
                    val retiredImports = setOf(
                        "org.spongepowered.asm.mixin.Final",
                        "org.spongepowered.asm.mixin.Mixin",
                        "org.spongepowered.asm.mixin.Shadow",
                        "org.spongepowered.asm.mixin.injection.At",
                        "org.spongepowered.asm.mixin.injection.Inject",
                        INGREDIENT
                    )
                    val keptImports = unit.imports.filter { !it.isAsterisk && it.nameAsString !in retiredImports }
                        .map { it.toString().trim() }
                    val hookSource = buildString {
                        appendLine("// SPDX-License-Identifier: Apache-2.0")
                        appendLine("package $helperPackage;")
                        keptImports.forEach { appendLine(it) }
                        appendLine("public final class $hookClassName {")
                        appendLine("    private $hookClassName() {}")
                        appendLine("    public static void $methodName(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> modporterTag, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.Collection<net.minecraft.world.item.ItemStack>> $cirParamName) $bodyClone")
                        appendLine("}")
                    }
                    generatedExtras[project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$hookClassName.java")] = hookSource
                    decl.annotations.clear()
                    decl.members.clear()
                    decl.addMember(StaticJavaParser.parseBodyDeclaration("private ${decl.nameAsString}() {}"))
                    unit.imports.clear()
                }
            }
        }

        // 4. Rewrite typed Ingredient.Value / ItemValue / TagValue APIs (methods declaring Ingredient.Value or
        //    operating on Ingredient.Value — never untyped `Object instanceof TagValue` or `Ingredient.fromValues`).
        val hasDirectIngredientFromValues = unit.findAll(MethodCallExpr::class.java).any { call ->
            call.nameAsString == "fromValues" && call.arguments.size == 1 &&
                runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == INGREDIENT
        }
        if (hasDirectIngredientFromValues || unit in accessorUnits || unit in tagValueMixinUnits) return

        val valueTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
            t.nameAsString in VALUE_NAMES &&
                runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() in VALUE_FQNS
        }
        if (valueTypes.isEmpty()) return

        // Require at least one typed Ingredient.Value signature or constructor reference (not just `Object instanceof TagValue`).
        val hasTypedValueApi = valueTypes.any { t ->
            val qualified = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
            when {
                qualified == "$INGREDIENT.Value" -> true
                qualified == "$INGREDIENT.ItemValue" && (t.parentNode.orElse(null) is TypeExpr && t.parentNode.get().parentNode.orElse(null) is MethodReferenceExpr) -> true
                else -> false
            }
        }
        if (!hasTypedValueApi) return

        used = true
        for (type in valueTypes) {
            handledValueTypes += type
            val simple = type.nameAsString
            actions += {
                val target = StaticJavaParser.parseClassOrInterfaceType("$helperFqn.$simple")
                check(type.replace(target))
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyIngredientValues.java.template")
        ) { "Missing LegacyIngredientValues template" }
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", helperPackage)
            .replace("@TAG_ITEMS_HOOK@", tagItemsHookCall)
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyIngredientValues.java") to source) + generatedExtras
    }

    private fun unwrapCast(expr: Expression, ifaceNames: Set<String>): Pair<String, Expression>? {
        var cur: Expression = expr
        while (cur is EnclosedExpr) cur = cur.inner
        val cast = cur as? CastExpr ?: return null
        val ifaceName = cast.type.asString().substringAfterLast('.')
        if (ifaceName !in ifaceNames) return null
        var inner = cast.expression
        while (inner is EnclosedExpr) inner = inner.inner
        if (inner is CastExpr && inner.type.asString() in setOf("Object", "java.lang.Object")) {
            inner = inner.expression
            while (inner is EnclosedExpr) inner = inner.inner
        }
        return ifaceName to inner
    }

    private fun mixinTargets(annotation: AnnotationExpr): List<String> {
        val expr = when (annotation) {
            is SingleMemberAnnotationExpr -> annotation.memberValue
            is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return emptyList()
        val list = if (expr is ArrayInitializerExpr) expr.values.toList() else listOf(expr)
        return list.mapNotNull { (it as? ClassExpr)?.let { c -> runCatching { c.type.resolve().describe() }.getOrNull() } }
    }

    private fun singleStringMember(annotation: AnnotationExpr): String? {
        val expr = when (annotation) {
            is SingleMemberAnnotationExpr -> annotation.memberValue
            is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        }
        return (expr as? StringLiteralExpr)?.value
    }

    private companion object {
        const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        val VALUE_NAMES = setOf("Value", "ItemValue", "TagValue")
        val VALUE_FQNS = setOf("$INGREDIENT.Value", "$INGREDIENT.ItemValue", "$INGREDIENT.TagValue")
    }
}
