// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Carries the rules of a fresh client world across the removal of rules from LevelSettings. */
internal class Neo2612FreshWorldRules(private val mixins: Neo2612GeneratedMixins?) {
    private val usage = mutableMapOf<Path, String>()

    fun plan(project: Path, rules: ObjectCreationExpr, types: TypeSolver,
             actions: MutableList<Pair<Node, () -> Unit>>): Boolean {
        if (rules.arguments.isNotEmpty() || rules.anonymousClassBody.isPresent) return false
        val ruleUses = localUses(rules)
        val settings = (ruleUses ?: listOf(rules)).mapNotNull { use ->
            val constructor = use.parentNode.orElse(null) as? ObjectCreationExpr ?: return@mapNotNull null
            constructor.takeIf { it.arguments.size == OLD_SETTINGS.size && it.getArgument(5) === use }
        }.singleOrNull() ?: return false
        val signature = runCatching {
            val constructor = settings.resolve()
            constructor.declaringType().qualifiedName to
                (0 until constructor.numberOfParams).map { constructor.getParam(it).type.describe() }
        }.getOrNull()
        if (signature != (LEVEL_SETTINGS to OLD_SETTINGS) || settings.anonymousClassBody.isPresent) return false
        val config = settings.getArgument(6) as? FieldAccessExpr ?: return false
        if (config.nameAsString != "DEFAULT" || runCatching {
                config.resolve().asField().declaringType().qualifiedName
            }.getOrNull() != WORLD_CONFIG) return false
        if (ruleUses?.any { use ->
                use.parentNode.orElse(null) !== settings && (use.parentNode.orElse(null) as? MethodCallExpr)?.let {
                    it.scope.orElse(null) === use && it.nameAsString in RULE_ACCESS
                } != true
            } == true) return false

        val settingsLocal = settings.parentNode.orElse(null) as? VariableDeclarator
        val settingsUse = if (settingsLocal == null) settings else localUses(settings)?.singleOrNull() ?: return false
        val open = settingsUse.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (open.nameAsString != "createFreshLevel" || open.scope.isEmpty ||
            open.arguments.size != 5 || open.getArgument(1) !== settingsUse) return false
        if (runCatching { Neo2612Resolution.method(open, types).declaringType().qualifiedName }
                .getOrNull() != FLOW) return false

        val helper = usage.getOrPut(project.toAbsolutePath().normalize()) {
            val qualified = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gamerules.LegacyFreshWorldRules"
            requireNotNull(mixins) { "Fresh worlds with explicit rule sets need a client mixin" }.register(project,
                Neo2612GeneratedMixins.Mixin("LegacyFreshWorldRulesMixin", template("LegacyFreshWorldRulesMixin").replace("@HELPER@", qualified),
                    FLOW, "net/minecraft/client/gui/screens/worldselection/WorldOpenFlows.java",
                    "fec604778baa2d3fe2b5939e4a7838b30017b60dea74d83d16fe695342e76cb6",
                    side = Neo2612GeneratedMixins.Side.CLIENT, family = "fresh world game rules"))
            qualified
        }
        actions += rules to {
            rules.setType("net.minecraft.world.level.gamerules.GameRules")
            rules.addArgument("net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS")
        }
        actions += settings to {
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "settings")
            settings.arguments.forEach { replacement.addArgument(it.clone()) }
            check(settings.replace(replacement))
            settingsLocal?.setType("$helper.Settings")
        }
        actions += open to {
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "create")
                .addArgument(open.scope.orElseThrow().clone())
            open.arguments.forEach { replacement.addArgument(it.clone()) }
            check(open.replace(replacement))
        }
        return true
    }

    private fun localUses(expression: Expression): List<NameExpr>? {
        val local = expression.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return emptyList()
        val scope = declaration.findAncestor(BlockStmt::class.java).orElse(null) ?: return emptyList()
        return scope.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString }
    }

    fun generated(project: Path): Map<Path, String> {
        val qualified = usage[project.toAbsolutePath().normalize()] ?: return emptyMap()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to
            template("LegacyFreshWorldRules").replace("@PACKAGE@", qualified.substringBeforeLast('.')))
    }

    private fun template(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }

    private companion object {
        const val FLOW = "net.minecraft.client.gui.screens.worldselection.WorldOpenFlows"
        const val LEVEL_SETTINGS = "net.minecraft.world.level.LevelSettings"
        const val WORLD_CONFIG = "net.minecraft.world.level.WorldDataConfiguration"
        val OLD_SETTINGS = listOf("java.lang.String", "net.minecraft.world.level.GameType", "boolean",
            "net.minecraft.world.Difficulty", "boolean", "net.minecraft.world.level.GameRules", WORLD_CONFIG)
        val RULE_ACCESS = setOf("getRule", "getBoolean", "getInt")
    }
}
