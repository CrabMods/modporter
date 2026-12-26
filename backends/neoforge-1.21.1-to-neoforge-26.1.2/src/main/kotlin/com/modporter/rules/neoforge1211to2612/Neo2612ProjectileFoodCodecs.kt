package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Preserve projectile food registry payloads, including values Minecraft must bind after registry decoding. */
internal class Neo2612ProjectileFoodCodecs(private val project: Path, units: List<CompilationUnit> = emptyList()) {
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) }
    private val compatPkg by lazy { modId?.let { "com.modporter.generated.$it.compat" } }
    private val helperFqn by lazy { compatPkg?.let { "$it.LegacyFoodPropertiesCodec" } }
    private val foodFqn by lazy { helperFqn?.let { "$it.ProjectileFood" } }
    private val codecsFqn: String? by lazy { findCodecsClass(units) }

    class Plan(
        val replacedCodec: VariableDeclarator?,
        val edits: List<() -> Unit>,
        val claimedPossibleEffects: Set<ClassOrInterfaceType> = emptySet()
    )

    private fun findCodecsClass(units: List<CompilationUnit>): String? {
        for (unit in units) {
            val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            val hasFoodEffect = owner.members.any {
                (it is RecordDeclaration || it is ClassOrInterfaceDeclaration) &&
                    (it as? com.github.javaparser.ast.body.TypeDeclaration<*>)?.nameAsString == "FoodEffect"
            }
            if (!hasFoodEffect) continue
            val hasFoodPropertiesCodec = unit.findAll(VariableDeclarator::class.java).any {
                it.nameAsString == "FOOD_PROPERTIES" &&
                    it.initializer.map { init -> init is MethodCallExpr && init.nameAsString == "xmap" }.orElse(false)
            }
            if (hasFoodPropertiesCodec) return owner.fullyQualifiedName.orElse(null)
        }
        return null
    }

    fun plan(unit: CompilationUnit): Plan? {
        val helper = helperFqn ?: return null
        val food = foodFqn ?: return null
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val edits = mutableListOf<() -> Unit>()
        var replacedCodec: VariableDeclarator? = null

        val hasDropStackRecord = unit.findAll(RecordDeclaration::class.java).any { type ->
            type.parameters.any { it.nameAsString == "dropStack" && it.typeAsString == "ItemStack" } &&
                type.findAll(MethodCallExpr::class.java).any {
                    it.toString() == "ItemStack.CODEC.optionalFieldOf(\"drop_stack\", ItemStack.EMPTY)"
                }
        }
        if (hasDropStackRecord) {
            edits += dropTemplate(unit)
        }

        val isCodecsUnit = (codecsFqn != null && owner == codecsFqn) ||
            (codecsFqn == null && (unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration)?.let { decl ->
                decl.members.any { (it as? com.github.javaparser.ast.body.TypeDeclaration<*>)?.nameAsString == "FoodEffect" } &&
                    unit.findAll(VariableDeclarator::class.java).any {
                        it.nameAsString == "FOOD_PROPERTIES" &&
                            it.initializer.map { init -> init is MethodCallExpr && init.nameAsString == "xmap" }.orElse(false)
                    }
            } == true)
        if (isCodecsUnit) {
            val plan = codec(unit, helper, food)
            replacedCodec = plan.replacedCodec
            edits += plan.edits
        }

        val foodEffectOwner = codecsFqn ?: owner ?: ""
        val claimedPossibleEffects = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val hasFoodEffectsRecord = unit.findAll(RecordDeclaration::class.java).any { r ->
            r.nameAsString == "FoodEffects" &&
                r.parameters.any { it.nameAsString == "foodProperty" } &&
                r.getMethodsByName("execute").isNotEmpty()
        }
        if (hasFoodEffectsRecord) {
            val (hitEdits, hitEffects) = hitActions(unit, food, "$foodEffectOwner.FoodEffect")
            edits += hitEdits
            claimedPossibleEffects.addAll(hitEffects)
        }

        val defaultFoodEdits = defaultFoods(unit, helper)
        edits += defaultFoodEdits

        if (owner == helper) {
            val effectFqn = codecsFqn?.let { "$it.FoodEffect" }
            if (effectFqn != null) edits += replaceHelper(unit, effectFqn)
        }

        return if (replacedCodec != null || edits.isNotEmpty()) Plan(replacedCodec, edits, claimedPossibleEffects) else null
    }

    private fun dropTemplate(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(RecordDeclaration::class.java)) {
            val drop = type.parameters.singleOrNull { it.nameAsString == "dropStack" } ?: continue
            val codec = type.findAll(MethodCallExpr::class.java).singleOrNull {
                it.toString() == "ItemStack.CODEC.optionalFieldOf(\"drop_stack\", ItemStack.EMPTY)"
            } ?: continue
            val getter = (codec.parentNode.orElseThrow() as MethodCallExpr).getArgument(0).asMethodReferenceExpr()
            val copy = type.getMethodsByName("dropStack").single()
            require(drop.typeAsString == "ItemStack" && getter.toString() == "${type.nameAsString}::dropStack" &&
                copy.body.orElseThrow().statements.single().toString() == "return dropStack.copy();")
            val template = "net.minecraft.world.item.ItemStackTemplate"
            val arguments = type.parameters.joinToString(", ") { parameter ->
                if (parameter === drop) "dropStack.isEmpty() ? Optional.empty() : Optional.of($template.fromNonEmptyStack(dropStack))"
                else parameter.nameAsString
            }
            val oldConstructor = StaticJavaParser.parseBodyDeclaration("""
                public ${type.nameAsString}(${type.parameters.joinToString(", ")}) {
                    this($arguments);
                }
            """.trimIndent())
            actions += {
                // This registry decodes before item components bind. Build the stack when the projectile drops it.
                drop.setName("dropTemplate").setType("Optional<$template>")
                codec.setScope(StaticJavaParser.parseExpression("$template.CODEC"))
                codec.arguments.removeLast()
                getter.setIdentifier("dropTemplate")
                copy.body.orElseThrow().setStatement(0, StaticJavaParser.parseStatement(
                    "return dropTemplate.map($template::create).orElse(ItemStack.EMPTY);"
                ))
                type.addMember(oldConstructor)
            }
        }
        return actions
    }

    private fun codec(unit: CompilationUnit, helper: String, food: String): Plan {
        val field = unit.findAll(VariableDeclarator::class.java).single { it.nameAsString == "FOOD_PROPERTIES" }
        val initial = field.initializer.orElseThrow()
        require(initial.isMethodCallExpr && initial.asMethodCallExpr().nameAsString == "xmap") {
            "Legacy projectile food codec lost its two source data formats"
        }
        return Plan(field, listOf({
            field.setType("Codec<$food>")
            field.setInitializer(StaticJavaParser.parseExpression("$helper.codec(FoodEffect.CODEC.codec())"))
            unit.imports.filter { it.nameAsString == "net.minecraft.world.food.FoodProperties" }.forEach { it.remove() }
        }))
    }

    private fun hitActions(unit: CompilationUnit, foodType: String, foodEffectType: String): Pair<List<() -> Unit>, Set<ClassOrInterfaceType>> {
        val action = unit.findAll(RecordDeclaration::class.java).single { it.nameAsString == "FoodEffects" }
        val food = action.parameters.single { it.nameAsString == "foodProperty" }
        val effects = action.getMethodsByName("execute").single().findAll(ClassOrInterfaceType::class.java)
            .singleOrNull { it.nameAsString == "PossibleEffect" } ?: return emptyList<() -> Unit>() to emptySet()
        return listOf<() -> Unit>({
            food.setType(foodType)
            effects.replace(StaticJavaParser.parseClassOrInterfaceType(foodEffectType))
            unit.imports.filter { it.nameAsString == "net.minecraft.world.food.FoodProperties" }.forEach { it.remove() }
        }) to setOf(effects)
    }

    private fun defaultFoods(unit: CompilationUnit, helper: String): List<() -> Unit> =
        unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "FoodEffects" }.mapNotNull { creation ->
            val argument = creation.arguments.firstOrNull()?.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr() ?: return@mapNotNull null
            val name = argument.nameAsString
            if (argument.scope.toString() != "Foods") return@mapNotNull null
            require(name in VANILLA) { "Unknown legacy projectile food: $argument" }
            val replacement = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                "$helper.vanilla(Foods.$name, net.minecraft.world.item.component.Consumables.$name)")
            val action: () -> Unit = { check(argument.replace(replacement)) }
            action
        }

    private fun replaceHelper(unit: CompilationUnit, foodEffectFqn: String): () -> Unit {
        val pkg = requireNotNull(compatPkg)
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFoodPropertiesCodec.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("@FOOD_EFFECT_FQN@", foodEffectFqn)
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(source)
        require(parsed.isSuccessful) { "Legacy projectile food helper could not be parsed: ${parsed.problems}" }
        val target = parsed.result.orElseThrow()
        return {
            unit.setImports(target.imports)
            unit.getType(0).setMembers(target.getType(0).members)
        }
    }

    private companion object {
        val VANILLA = setOf("GOLDEN_APPLE", "ENCHANTED_GOLDEN_APPLE", "PUFFERFISH")
    }
}
