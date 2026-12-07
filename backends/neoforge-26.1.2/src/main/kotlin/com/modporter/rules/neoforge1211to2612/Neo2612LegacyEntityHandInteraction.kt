package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Carry a legacy entity-interaction wrapper's unpositioned entity action and pre-damage harvest tool. */
internal class Neo2612LegacyEntityHandInteraction(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private val helper get() = "$pkg.LegacyEntityHandInteraction"
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.isInterface) return emptyList()

        val world = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull { decl ->
            val implementsServerAccessor = decl.implementedTypes.any {
                it.nameAsString == "ServerLevelAccessor" ||
                    runCatching { it.resolve().asReferenceType().qualifiedName == "net.minecraft.world.level.ServerLevelAccessor" }.getOrDefault(false)
            }
            val getLevel = decl.getMethodsByName("getLevel").singleOrNull()
            val cast = getLevel?.body?.orElse(null)?.statements?.singleOrNull()
                ?.let { (it as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null) as? com.github.javaparser.ast.expr.CastExpr }
            implementsServerAccessor && decl.getMethodsByName("getCurrentDifficultyAt").isEmpty() &&
                cast?.type?.asString() == "ServerLevel" && cast.expression.toString() == "level"
        } ?: return emptyList()

        fun isTypeOrSubtype(expr: com.github.javaparser.ast.expr.Expression, targetFqn: String): Boolean = runCatching {
            val ref = expr.calculateResolvedType().asReferenceType()
            ref.qualifiedName == targetFqn || ref.allAncestors.any { a -> a.qualifiedName == targetFqn }
        }.getOrDefault(false)

        val interact = owner.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "interact" && it.arguments.size == 2 &&
                it.scope.orElse(null)?.let { s -> isTypeOrSubtype(s, "net.minecraft.world.entity.Entity") } == true &&
                isTypeOrSubtype(it.getArgument(0), "net.minecraft.world.entity.player.Player") &&
                isTypeOrSubtype(it.getArgument(1), "net.minecraft.world.InteractionHand")
        } ?: return emptyList()

        val harvest = owner.getMethodsByName("tryHarvestBlock").singleOrNull() ?: return emptyList()
        val destroy = harvest.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "onDestroyedByPlayer" && it.arguments.size == 5
        } ?: return emptyList()
        val tool = harvest.findAll(VariableDeclarator::class.java).singleOrNull {
            it.nameAsString == "heldItem" && it.typeAsString == "ItemStack" &&
                it.initializer.map { init -> init.toString() == "prevHeldItem.copy()" }.orElse(false)
        } ?: return emptyList()
        if (destroy.arguments.map(Any::toString) !=
            listOf("world", "pos", "player", "canHarvest", "world.getFluidState(pos)")) {
            return emptyList()
        }

        used = true
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyEntityHandNoHitMixin", template("LegacyEntityHandNoHitMixin").replace("@HELPER@", helper),
            "net.minecraft.world.entity.Entity", "net/minecraft/world/entity/Entity.java",
            "c5873ee0ae7b40b137a415299ce2988059064df9332d0f8877544213ec8c608b",
            family = "Legacy entity hand no-hit interaction"
        ))
        val entityExpr = interact.scope.orElseThrow().clone()
        val playerArg = interact.getArgument(0).clone()
        val handArg = interact.getArgument(1).clone()
        return listOf({
            interact.setScope(StaticJavaParser.parseExpression(helper)).setName("interact")
                .setArguments(com.github.javaparser.ast.NodeList(entityExpr, playerArg, handArg))
            destroy.arguments.add(3, NameExpr(tool.nameAsString))
            world.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public net.minecraft.world.DifficultyInstance getCurrentDifficultyAt(BlockPos target) {
                    return getLevel().getCurrentDifficultyAt(target);
                }
            """.trimIndent()))
        })
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            template("LegacyEntityHandInteraction").replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private fun template(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
}
