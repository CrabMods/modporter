package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Preserve Create's projectile registry payloads, including values Minecraft must bind after registry decoding. */
internal class Neo2612ProjectileFoodCodecs(private val project: Path) {
    private val snapshot = Neo2612CreateSourceSnapshot()

    class Plan(val replacedCodec: VariableDeclarator?, val edits: List<() -> Unit>)

    fun plan(unit: CompilationUnit): Plan? {
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner !in setOf(CODECS, HIT_ACTIONS, TYPES, HELPER, PROJECTILE_TYPE) || !snapshot.matches(project)) return null
        return when (owner) {
            CODECS -> codec(unit)
            HIT_ACTIONS -> Plan(null, hitActions(unit) + defaultFoods(unit))
            TYPES -> Plan(null, defaultFoods(unit))
            PROJECTILE_TYPE -> Plan(null, listOf(dropTemplate(unit)))
            HELPER -> Plan(null, listOf(replaceHelper(unit)))
            else -> null
        }
    }

    private fun dropTemplate(unit: CompilationUnit): () -> Unit {
        val type = unit.primaryType.orElseThrow().asRecordDeclaration()
        val drop = type.parameters.single { it.nameAsString == "dropStack" }
        val codec = type.findAll(MethodCallExpr::class.java).single {
            it.toString() == "ItemStack.CODEC.optionalFieldOf(\"drop_stack\", ItemStack.EMPTY)"
        }
        val getter = (codec.parentNode.orElseThrow() as MethodCallExpr).getArgument(0).asMethodReferenceExpr()
        val copy = type.getMethodsByName("dropStack").single()
        require(drop.typeAsString == "ItemStack" && getter.toString() == "PotatoCannonProjectileType::dropStack" &&
            copy.body.orElseThrow().statements.single().toString() == "return dropStack.copy();")
        val template = "net.minecraft.world.item.ItemStackTemplate"
        val arguments = type.parameters.joinToString(", ") { parameter ->
            if (parameter === drop) "dropStack.isEmpty() ? Optional.empty() : Optional.of($template.fromNonEmptyStack(dropStack))"
            else parameter.nameAsString
        }
        val oldConstructor = StaticJavaParser.parseBodyDeclaration("""
            public PotatoCannonProjectileType(${type.parameters.joinToString(", ")}) {
                this($arguments);
            }
        """.trimIndent())
        return {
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

    private fun codec(unit: CompilationUnit): Plan {
        val field = unit.findAll(VariableDeclarator::class.java).single { it.nameAsString == "FOOD_PROPERTIES" }
        val initial = field.initializer.orElseThrow()
        require(initial.isMethodCallExpr && initial.asMethodCallExpr().nameAsString == "xmap") {
            "Create projectile food codec lost its two source data formats"
        }
        return Plan(field, listOf({
            field.setType("Codec<$FOOD>")
            field.setInitializer(StaticJavaParser.parseExpression("$HELPER.codec(FoodEffect.CODEC.codec())"))
            unit.imports.filter { it.nameAsString == "net.minecraft.world.food.FoodProperties" }.forEach { it.remove() }
        }))
    }

    private fun hitActions(unit: CompilationUnit): List<() -> Unit> {
        val action = unit.findAll(RecordDeclaration::class.java).single { it.nameAsString == "FoodEffects" }
        val food = action.parameters.single { it.nameAsString == "foodProperty" }
        val effects = action.getMethodsByName("execute").single().findAll(ClassOrInterfaceType::class.java)
            .single { it.nameAsString == "PossibleEffect" }
        return listOf({
            food.setType(FOOD)
            effects.replace(StaticJavaParser.parseClassOrInterfaceType("$CODECS.FoodEffect"))
            unit.imports.filter { it.nameAsString == "net.minecraft.world.food.FoodProperties" }.forEach { it.remove() }
        })
    }

    private fun defaultFoods(unit: CompilationUnit): List<() -> Unit> =
        unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "FoodEffects" }.map { creation ->
            val argument = creation.getArgument(0).asFieldAccessExpr()
            val name = argument.nameAsString
            require(argument.scope.toString() == "Foods" && name in VANILLA) { "Unknown Create projectile food: $argument" }
            val replacement = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                "$HELPER.vanilla(Foods.$name, net.minecraft.world.item.component.Consumables.$name)")
            val action: () -> Unit = { check(argument.replace(replacement)) }
            action
        }

    private fun replaceHelper(unit: CompilationUnit): () -> Unit {
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/CreateProjectileFoodCodec.java.template"))
            .bufferedReader().use { it.readText() }
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(source)
        require(parsed.isSuccessful) { "Create projectile food helper could not be parsed: ${parsed.problems}" }
        val target = parsed.result.orElseThrow()
        return {
            unit.setImports(target.imports)
            unit.getType(0).setMembers(target.getType(0).members)
        }
    }

    private companion object {
        const val PROJECTILES = "com.simibubi.create.content.equipment.potatoCannon"
        const val CODECS = "com.simibubi.create.foundation.utility.CreateCodecs"
        const val HIT_ACTIONS = "$PROJECTILES.AllPotatoProjectileEntityHitActions"
        const val TYPES = "$PROJECTILES.AllPotatoProjectileTypes"
        const val PROJECTILE_TYPE = "com.simibubi.create.api.equipment.potatoCannon.PotatoCannonProjectileType"
        const val HELPER = "com.modporter.generated.create.compat.LegacyFoodPropertiesCodec"
        const val FOOD = "$HELPER.ProjectileFood"
        val VANILLA = setOf("GOLDEN_APPLE", "ENCHANTED_GOLDEN_APPLE", "PUFFERFISH")
    }
}
