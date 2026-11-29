package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Carry the source deployer's unpositioned entity action and pre-damage harvest tool. */
internal class Neo2612CreateDeployerHandler(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private val helper get() = "$pkg.LegacyDeployerInteraction"
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.fullyQualifiedName.orElse("") != "com.simibubi.create.content.kinetics.deployer.DeployerHandler") return emptyList()
        val world = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "ItemUseWorld" }
        val underlying = world.getMethodsByName("getLevel").single().body.orElseThrow()
            .statements.single().asReturnStmt().expression.orElseThrow().asCastExpr()
        require(world.getMethodsByName("getCurrentDifficultyAt").isEmpty() &&
            underlying.type.asString() == "ServerLevel" && underlying.expression.toString() == "level")
        val interact = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "interact" && it.scope.orElse(null)?.toString() == "entity" &&
                it.arguments.map(Any::toString) == listOf("player", "hand")
        }
        val harvest = owner.getMethodsByName("tryHarvestBlock").single()
        val destroy = harvest.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "onDestroyedByPlayer" && it.scope.orElse(null)?.toString() == "blockstate"
        }
        val tool = harvest.findAll(VariableDeclarator::class.java).single { it.nameAsString == "heldItem" }
        require(destroy.arguments.map(Any::toString) ==
            listOf("world", "pos", "player", "canHarvest", "world.getFluidState(pos)") &&
            tool.typeAsString == "ItemStack" && tool.initializer.orElseThrow().toString() == "prevHeldItem.copy()")
        used = true
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyDeployerNoHitMixin", template("LegacyDeployerNoHitMixin").replace("@HELPER@", helper),
            "net.minecraft.world.entity.Entity", "net/minecraft/world/entity/Entity.java",
            "c5873ee0ae7b40b137a415299ce2988059064df9332d0f8877544213ec8c608b", family = "Create deployer no-hit interaction"
        ))
        return listOf({
            val entity = interact.scope.orElseThrow()
            interact.setScope(StaticJavaParser.parseExpression(helper))
            interact.arguments.addFirst(entity)
            destroy.arguments.add(3, NameExpr("heldItem"))
            world.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public net.minecraft.world.DifficultyInstance getCurrentDifficultyAt(BlockPos target) {
                    return getLevel().getCurrentDifficultyAt(target);
                }
            """.trimIndent()))
        })
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            template("LegacyDeployerInteraction").replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private fun template(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
}
