package com.modporter.core.transforms.text

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Carries the source callback into 1.21.1's native, data-registered post-attack effect. */
internal object LegacyEnchantmentPostHurt {
    const val RULE_ID = "legacy-enchantment-post-hurt"

    data class Transport(val source: String, val component: String, val fallbackReason: String?)

    private val definitionMethods = setOf(
        "canEnchant", "getMinCost", "getMaxCost", "getMinLevel", "getMaxLevel", "getDamageBonus", "checkCompatibility",
        "isTreasureOnly", "isCurse", "isTradeable", "isDiscoverable", "isAllowedOnBooks"
    )
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val LIVING = "net.minecraft.world.entity.LivingEntity"

    fun plan(file: Path, source: String, className: String, modId: String, enchantmentId: String): Transport {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "cannot parse the callback owner in $file" }
        val unit = parsed.result.orElseThrow()
        val simpleName = className.substringAfterLast('.')
        val owner = unit.getClassByName(simpleName).orElseThrow { IllegalArgumentException("callback owner is not a top-level class") }
        require(unit.types.size == 1 && owner.typeParameters.isEmpty() && owner.implementedTypes.isEmpty() &&
            owner.fields.isEmpty() && owner.members.none { it.isInitializerDeclaration } && owner.annotations.isEmpty() &&
            owner.constructors.size == 1 && owner.constructors.single().body.statements.singleOrNull()?.isExplicitConstructorInvocationStmt == true
        ) { "callback owner has state, initializer, inheritance obligations or constructor work" }
        val callback = owner.getMethodsByName("doPostHurt").singleOrNull()
            ?: throw IllegalArgumentException("expected one legacy doPostHurt declaration")
        fun identifies(type: String, expected: String) = type == expected || type == expected.substringAfterLast('.') &&
            unit.imports.any { !it.isStatic && (it.nameAsString == expected || it.isAsterisk && it.nameAsString == expected.substringBeforeLast('.')) }
        require(!callback.isStatic && callback.type.isVoidType && callback.parameters.size == 3 &&
            identifies(callback.getParameter(0).typeAsString, LIVING) && identifies(callback.getParameter(1).typeAsString, ENTITY) &&
            callback.getParameter(2).typeAsString == "int") { "callback does not have the legacy LivingEntity, Entity, int signature" }

        val attacker = callback.getParameter(1).nameAsString
        val wearer = callback.getParameter(0).nameAsString
        val statements = callback.body.orElseThrow().statements
        val guard = statements.lastOrNull() as? IfStmt
        val preservesAbsentAttacker = guard != null && guard.elseStmt.isEmpty && excludesMissingAttacker(guard.condition, attacker) &&
            statements.dropLast(1).all {
                it.isExpressionStmt && it.asExpressionStmt().expression.isVariableDeclarationExpr &&
                    it.asExpressionStmt().expression.asVariableDeclarationExpr().variables.all { variable ->
                        val initializer = variable.initializer.orElse(null)
                        initializer?.isLiteralExpr == true ||
                            initializer is MethodCallExpr && initializer.nameAsString == "getRandom" && initializer.arguments.isEmpty() &&
                            initializer.scope.orElse(null)?.toString() == wearer
                    }
            }

        val methods = owner.methods.filter { it.nameAsString !in definitionMethods }
        val localNames = methods.mapTo(mutableSetOf()) { it.nameAsString }
        for (method in methods) {
            require(method.body.isPresent && method.findAll(SuperExpr::class.java).isEmpty() &&
                (method === callback || method.annotations.none { it.nameAsString == "Override" }) &&
                method.findAll(MethodCallExpr::class.java).none { call ->
                    (call.scope.isEmpty || call.scope.orElseThrow().isThisExpr) && call.nameAsString !in localNames
                }) { "${method.nameAsString} depends on an untransported superclass method or callback" }
        }
        require(owner.members.all { member -> member.isConstructorDeclaration || member.isMethodDeclaration ||
            member is ClassOrInterfaceDeclaration && member.isInterface }) { "callback owner has unsupported member declarations" }

        owner.extendedTypes.clear()
        owner.setFinal(true)
        owner.constructors.single().remove()
        owner.methods.filter { it.nameAsString in definitionMethods }.forEach { it.remove() }
        callback.annotations.removeIf { it.nameAsString == "Override" }
        require(owner.getMembers().none { "ModPorterPostHurt" in it.toString() || "modporterRegisterPostHurt" in it.toString() }) {
            "callback owner already defines a generated member name"
        }
        val effect = "modporter/post_hurt/$enchantmentId"
        // FML 4.0.42 and 11.0.15 route RegisterEvent to the mod bus via IModBusEvent.
        owner.addAnnotation(StaticJavaParser.parseAnnotation("@net.neoforged.fml.common.EventBusSubscriber(modid = \"$modId\")"))
        val registration = parser.parseBodyDeclaration<MethodDeclaration>("""
            @net.neoforged.bus.api.SubscribeEvent
            public static void modporterRegisterPostHurt(net.neoforged.neoforge.registries.RegisterEvent event) {
                event.register(net.minecraft.core.registries.Registries.ENCHANTMENT_ENTITY_EFFECT_TYPE,
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("$modId", "$effect"), () -> ModPorterPostHurt.CODEC);
            }
        """.trimIndent())
        val adapter = parser.parseBodyDeclaration<ClassOrInterfaceDeclaration>("""
            public static final class ModPorterPostHurt implements net.minecraft.world.item.enchantment.effects.EnchantmentEntityEffect {
                private static final com.mojang.serialization.MapCodec<ModPorterPostHurt> CODEC =
                    com.mojang.serialization.MapCodec.unit(new ModPorterPostHurt());
                private static final $simpleName CALLBACK = new $simpleName();

                @Override
                public void apply(net.minecraft.server.level.ServerLevel level, int enchantmentLevel,
                                  net.minecraft.world.item.enchantment.EnchantedItemInUse item,
                                  net.minecraft.world.entity.Entity attacker, net.minecraft.world.phys.Vec3 origin) {
                    CALLBACK.doPostHurt(java.util.Objects.requireNonNull(item.owner()), attacker, enchantmentLevel);
                }

                @Override
                public com.mojang.serialization.MapCodec<ModPorterPostHurt> codec() { return CODEC; }
            }
        """.trimIndent())
        check(registration.isSuccessful && adapter.isSuccessful) { "generated callback adapter failed to parse" }
        owner.addMember(registration.result.orElseThrow())
        owner.addMember(adapter.result.orElseThrow())
        unit.imports.removeIf { it.nameAsString in setOf(
            "net.minecraft.world.item.enchantment.Enchantment", "net.minecraft.world.item.enchantment.EnchantmentCategory"
        ) }
        val fallback = if (preservesAbsentAttacker) null else
            "Use native attacker-targeted post-attack dispatch. The callback body is preserved, and hits without an attacker skip it."
        return Transport(unit.toString(), """{"affected":"attacker","enchanted":"victim","effect":{"type":"$modId:$effect"}}""", fallback)
    }

    private fun excludesMissingAttacker(expression: Expression, name: String): Boolean = when {
        expression.isEnclosedExpr -> excludesMissingAttacker(expression.asEnclosedExpr().inner, name)
        expression.isInstanceOfExpr -> expression.asInstanceOfExpr().expression.toString() == name
        expression.isBinaryExpr -> {
            val binary = expression.asBinaryExpr()
            when (binary.operator) {
                BinaryExpr.Operator.AND -> excludesMissingAttacker(binary.left, name)
                BinaryExpr.Operator.NOT_EQUALS -> binary.left.toString() == name && binary.right.isNullLiteralExpr
                else -> false
            }
        }
        else -> false
    }
}
