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
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Use the hand event's submit collector for native arms and items, while retaining legacy first-person sleeve meshes. */
internal class Neo2612LegacyHandRenderers(project: Path, units: List<CompilationUnit>, private val renderPackage: () -> String) {
    val claims: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
    val nativeListeners: MutableSet<MethodDeclaration> = Collections.newSetFromMap(IdentityHashMap())
    private val actions = IdentityHashMap<CompilationUnit, () -> Unit>()
    private val failures = IdentityHashMap<CompilationUnit, String>()

    private companion object {
        const val RENDER_HAND_EVENT = "net.neoforged.neoforge.client.event.RenderHandEvent"
        const val ENTITY_RENDER_DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
        const val AVATAR = "net.minecraft.client.renderer.entity.player.AvatarRenderer<?>"
        const val COLLECTOR = "net.minecraft.client.renderer.SubmitNodeCollector"
        const val MODEL_PART = "net.minecraft.world.entity.player.PlayerModelPart"
    }

    init {
        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val eventParam = method.parameters.singleOrNull() ?: continue
                val eventType = runCatching { eventParam.type.resolve().describe() }.getOrNull()
                if (eventType != RENDER_HAND_EVENT) continue
                val lookup = method.findAll(MethodCallExpr::class.java).singleOrNull { call ->
                    call.nameAsString == "getRenderer" && call.arguments.size == 1 &&
                        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ENTITY_RENDER_DISPATCHER
                } ?: continue
                try {
                    val parent = lookup.parentNode.orElse(null)
                    val action = when (parent) {
                        is InstanceOfExpr -> backtank(unit, method, lookup, parent)
                        is CastExpr -> nativeHand(unit, method, lookup, parent, eventParam.nameAsString)
                        else -> continue
                    }
                    actions[unit] = action
                    claims += lookup
                } catch (failure: RuntimeException) {
                    failures[unit] = failure.message ?: failure.toString()
                }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return listOfNotNull(actions[unit])
    }

    private fun nativeHand(
        unit: CompilationUnit,
        method: MethodDeclaration,
        lookup: MethodCallExpr,
        cast: CastExpr,
        eventName: String
    ): () -> Unit {
        val renderer = cast.findAncestor(VariableDeclarator::class.java).orElseThrow()
        require(renderer.typeAsString == "PlayerRenderer")
        val playerName = lookup.getArgument(0).toString()
        val calls = method.findAll(MethodCallExpr::class.java)
        val arms = calls.filter { it.nameAsString in setOf("renderRightHand", "renderLeftHand") }
        require(arms.size == 2 && arms.all {
            it.arguments.size == 4 && it.getArgument(3).toString() == playerName &&
                it.scope.orElse(null)?.toString() == renderer.nameAsString
        })
        val items = calls.filter { it.nameAsString == "renderItem" && it.arguments.size == 7 }
        require(items.isNotEmpty() && items.all { it.arguments.size == 7 })
        val bufferReads = calls.filter { it.nameAsString == "getMultiBufferSource" }
        require(bufferReads.all { it.scope.orElse(null)?.toString() == eventName && it.arguments.isEmpty() })
        val buffer = if (bufferReads.size > 1 || bufferReads.all { read -> (arms + items).any { use -> use.arguments.any { it === read } } }) {
            null
        } else {
            val local = bufferReads.single().findAncestor(VariableDeclarator::class.java).orElseThrow()
            require(local.typeAsString == "MultiBufferSource")
            local
        }
        val shader = calls.single {
            it.nameAsString == "setShaderTexture" && it.scope.orElse(null)?.toString() == "RenderSystem"
        }.parentNode.orElseThrow() as ExpressionStmt
        val redundantPlayerVar = method.findAll(VariableDeclarator::class.java).singleOrNull { v ->
            v.typeAsString == "AbstractClientPlayer" && v.nameAsString != playerName &&
                method.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).count { it.nameAsString == v.nameAsString } == 1
        }?.findAncestor(ExpressionStmt::class.java)?.orElse(null)
        claims += cast
        nativeListeners += method
        return {
            renderer.setType(AVATAR)
            cast.setType(AVATAR)
            buffer?.setType(COLLECTOR)
            bufferReads.forEach { it.setName("getSubmitNodeCollector") }
            for (arm in arms) {
                val sleeve = if (arm.nameAsString == "renderRightHand") "RIGHT_SLEEVE" else "LEFT_SLEEVE"
                arm.arguments.add(3, StaticJavaParser.parseExpression("$playerName.getSkin().body().texturePath()"))
                arm.arguments.add(4, StaticJavaParser.parseExpression("$playerName.isModelPartShown($MODEL_PART.$sleeve)"))
            }
            for (item in items) item.arguments.removeAt(3)
            check(shader.remove())
            redundantPlayerVar?.let { check(it.remove()) }
            unit.imports.removeIf {
                it.nameAsString in setOf(
                    "net.minecraft.client.renderer.entity.player.PlayerRenderer",
                    "net.minecraft.client.renderer.MultiBufferSource",
                    "com.mojang.blaze3d.systems.RenderSystem"
                ) || (redundantPlayerVar != null && it.nameAsString == "net.minecraft.client.player.AbstractClientPlayer" &&
                    unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { t -> t.nameAsString == "AbstractClientPlayer" })
            }
        }
    }

    private fun backtank(
        unit: CompilationUnit,
        method: MethodDeclaration,
        lookup: MethodCallExpr,
        test: InstanceOfExpr
    ): () -> Unit {
        val pattern = test.pattern.orElseThrow() as com.github.javaparser.ast.expr.TypePatternExpr
        val patternVar = pattern.nameAsString
        val model = method.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getModel" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == patternVar
        }
        val local = model.findAncestor(VariableDeclarator::class.java).orElseThrow()
        require(local.typeAsString == "PlayerModel<AbstractClientPlayer>")
        claims += test
        claims += model
        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val expression = parser.parseExpression<Expression>("${test.expression} instanceof $AVATAR $patternVar")
            check(expression.isSuccessful) { expression.problems.joinToString("\n") }
            check(test.replace(LexicalPreservingPrinter.setup(expression.result.orElseThrow())))
            local.setType("${renderPackage()}.LegacyPlayerModel<AbstractClientPlayer>")
            check(model.replace(StaticJavaParser.parseExpression("${renderPackage()}.LegacyVanillaLayers.firstPersonModel($patternVar)")))
            unit.imports.removeIf {
                it.nameAsString in setOf(
                    "net.minecraft.client.model.PlayerModel",
                    "net.minecraft.client.renderer.entity.player.PlayerRenderer"
                )
            }
        }
    }
}
