package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Use the hand event's submit collector for native arms and items, while retaining the backtank's legacy sleeve mesh. */
internal class Neo2612CreateHandRenderers(project: Path, units: List<CompilationUnit>, private val renderPackage: () -> String) {
    val claims: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
    val nativeListeners: MutableSet<MethodDeclaration> = Collections.newSetFromMap(IdentityHashMap())
    private val actions = IdentityHashMap<CompilationUnit, () -> Unit>()
    private val failures = IdentityHashMap<CompilationUnit, String>()

    private companion object {
        const val CONTENT = "com.simibubi.create.content.equipment."
        const val EXTENDO = CONTENT + "extendoGrip.ExtendoGripRenderHandler"
        const val GADGET = CONTENT + "zapper.ShootableGadgetRenderHandler"
        const val BACKTANK = CONTENT + "armor.NetheriteBacktankFirstPersonRenderer"
        const val AVATAR = "net.minecraft.client.renderer.entity.player.AvatarRenderer<?>"
        const val COLLECTOR = "net.minecraft.client.renderer.SubmitNodeCollector"
        const val MODEL_PART = "net.minecraft.world.entity.player.PlayerModelPart"
    }

    init {
        val snapshot = Neo2612CreateSourceSnapshot()
        for (unit in units) {
            val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            val name = type.fullyQualifiedName.orElse(null)
            if (name !in setOf(EXTENDO, GADGET, BACKTANK) || !snapshot.matches(project)) continue
            try {
                val method = type.getMethodsByName("onRenderPlayerHand").single()
                val lookup = method.findAll(MethodCallExpr::class.java).single {
                    it.nameAsString == "getRenderer" && it.arguments.singleOrNull()?.toString() == "player" &&
                        it.scope.orElse(null)?.toString() == "mc.getEntityRenderDispatcher()"
                }
                actions[unit] = if (name == BACKTANK) backtank(unit, method, lookup) else nativeHand(unit, method, lookup, name == EXTENDO)
                claims += lookup
            } catch (failure: RuntimeException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return listOfNotNull(actions[unit])
    }

    private fun nativeHand(unit: CompilationUnit, method: MethodDeclaration, lookup: MethodCallExpr, extendo: Boolean): () -> Unit {
        val cast = lookup.parentNode.orElseThrow() as CastExpr
        val renderer = cast.findAncestor(VariableDeclarator::class.java).orElseThrow()
        require(renderer.nameAsString == "playerrenderer" && renderer.typeAsString == "PlayerRenderer")
        val calls = method.findAll(MethodCallExpr::class.java)
        val arms = calls.filter { it.nameAsString in setOf("renderRightHand", "renderLeftHand") }
        require(arms.size == 2 && arms.all { it.arguments.size == 4 && it.getArgument(3).toString() == "player" &&
            it.scope.orElse(null)?.toString() == renderer.nameAsString })
        val items = calls.filter { it.nameAsString == "renderItem" && it.scope.orElse(null)?.toString() == "firstPersonRenderer" }
        require(items.size == if (extendo) 2 else 1)
        require(items.all { it.arguments.size == 7 && it.getArgument(3).toString() == "!rightHand" })
        val bufferReads = calls.filter { it.nameAsString == "getMultiBufferSource" }
        require(bufferReads.all { it.scope.orElse(null)?.toString() == "event" && it.arguments.isEmpty() })
        val buffer = if (extendo) {
            require(bufferReads.size == arms.size + items.size && bufferReads.all { read ->
                (arms + items).any { use -> use.arguments.any { it === read } }
            })
            null
        } else {
            val local = bufferReads.single().findAncestor(VariableDeclarator::class.java).orElseThrow()
            require(local.nameAsString == "buffer" && local.typeAsString == "MultiBufferSource")
            local
        }
        val texture = calls.single { it.nameAsString == "setShaderTexture" && it.scope.orElse(null)?.toString() == "RenderSystem" }
        val shader = texture.parentNode.orElseThrow() as ExpressionStmt
        val redundantSkinPlayer = if (extendo) method.findAll(VariableDeclarator::class.java).single { it.nameAsString == "abstractclientplayerentity" }
            .findAncestor(ExpressionStmt::class.java).orElseThrow() else null
        claims += cast
        nativeListeners += method
        return {
            renderer.setType(AVATAR)
            cast.setType(AVATAR)
            buffer?.setType(COLLECTOR)
            bufferReads.forEach { it.setName("getSubmitNodeCollector") }
            for (arm in arms) {
                val sleeve = if (arm.nameAsString == "renderRightHand") "RIGHT_SLEEVE" else "LEFT_SLEEVE"
                arm.arguments.add(3, StaticJavaParser.parseExpression("player.getSkin().body().texturePath()"))
                arm.arguments.add(4, StaticJavaParser.parseExpression("player.isModelPartShown($MODEL_PART.$sleeve)"))
            }
            for (item in items) item.arguments.removeAt(3)
            check(shader.remove())
            redundantSkinPlayer?.let { check(it.remove()) }
            unit.imports.removeIf { it.nameAsString in setOf(
                "net.minecraft.client.renderer.entity.player.PlayerRenderer", "net.minecraft.client.renderer.MultiBufferSource",
                "com.mojang.blaze3d.systems.RenderSystem") || extendo && it.nameAsString == "net.minecraft.client.player.AbstractClientPlayer" }
        }
    }

    private fun backtank(unit: CompilationUnit, method: MethodDeclaration, lookup: MethodCallExpr): () -> Unit {
        val test = lookup.parentNode.orElseThrow() as InstanceOfExpr
        require(test.pattern.orElseThrow().toString() == "PlayerRenderer pr")
        val model = method.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getModel" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == "pr"
        }
        val local = model.findAncestor(VariableDeclarator::class.java).orElseThrow()
        require(local.nameAsString == "model" && local.typeAsString == "PlayerModel<AbstractClientPlayer>")
        claims += test
        claims += model
        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val expression = parser.parseExpression<Expression>("${test.expression} instanceof $AVATAR pr")
            check(expression.isSuccessful) { expression.problems.joinToString("\n") }
            check(test.replace(LexicalPreservingPrinter.setup(expression.result.orElseThrow())))
            local.setType("${renderPackage()}.LegacyPlayerModel<AbstractClientPlayer>")
            check(model.replace(StaticJavaParser.parseExpression("${renderPackage()}.LegacyVanillaLayers.firstPersonModel(pr)")))
            unit.imports.removeIf { it.nameAsString in setOf(
                "net.minecraft.client.model.PlayerModel", "net.minecraft.client.renderer.entity.player.PlayerRenderer") }
        }
    }
}
