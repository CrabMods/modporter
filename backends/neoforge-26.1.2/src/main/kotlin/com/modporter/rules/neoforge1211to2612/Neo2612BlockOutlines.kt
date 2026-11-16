package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Extract immutable line boxes on the game thread and submit them through the target outline callback. */
class Neo2612BlockOutlines {
    private var used = false
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.parameters.size == 1 }) {
            val parameter = method.getParameter(0)
            if (!parameter.type.isClassOrInterfaceType || parameter.type.asClassOrInterfaceType().nameAsString != "Block") continue
            if (parameter.type.resolve().describe() != "net.neoforged.neoforge.client.event.RenderHighlightEvent.Block") continue
            val event = parameter.nameAsString
            val body = method.body.orElseThrow()
            fun fromEvent(call: MethodCallExpr) = call.scope.orElse(null)?.let { it.isNameExpr && it.asNameExpr().nameAsString == event } == true
            val eventCalls = method.findAll(MethodCallExpr::class.java).filter(::fromEvent)
            require(eventCalls.all { it.nameAsString in setOf("getTarget", "getCamera", "getDeltaTracker", "getPoseStack", "getMultiBufferSource", "setCanceled") }) {
                "Block outline event escapes its extraction contract: $method"
            }
            require(method.findAll(NameExpr::class.java).filter { it.nameAsString == event }.all { use -> eventCalls.any { it.scope.orElse(null) === use } }) {
                "Block outline event is passed outside its extraction handler: $method"
            }
            fun local(factory: String): VariableDeclarator {
                val variable = method.findAll(VariableDeclarator::class.java).single { variable ->
                    (variable.initializer.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == factory && fromEvent(it) && it.arguments.isEmpty() } == true
                }
                require((variable.parentNode.orElseThrow() as? VariableDeclarationExpr)?.variables?.size == 1)
                return variable
            }
            val pose = local("getPoseStack")
            val buffers = local("getMultiBufferSource")
            val vertex = method.findAll(VariableDeclarator::class.java).single { variable ->
                (variable.initializer.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "getBuffer" &&
                    it.scope.orElse(null)?.toString() == buffers.nameAsString && it.arguments.size == 1 &&
                    it.getArgument(0).toString() == "RenderType.LINES" &&
                    it.getArgument(0).asFieldAccessExpr().resolve().asField().declaringType().qualifiedName == "net.minecraft.client.renderer.RenderType" &&
                    it.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.MultiBufferSource" } == true
            }
            val draws = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "renderLineBox" &&
                it.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.LevelRenderer" }
            require(draws.isNotEmpty() && draws.all { it.arguments.size == 7 && it.getArgument(0).toString() == pose.nameAsString && it.getArgument(1).toString() == vertex.nameAsString }) {
                "Block outline drawing needs explicit pose/buffer transport: $method"
            }
            require(draws.all { it.scope.orElse(null)?.toString() in setOf("LevelRenderer", "net.minecraft.client.renderer.LevelRenderer") }) {
                "Block outline draw receiver has evaluation effects: $method"
            }
            for ((variable, allowed) in listOf(pose to draws.map { it.getArgument(0) }, buffers to listOf((vertex.initializer.orElseThrow() as MethodCallExpr).scope.orElseThrow()), vertex to draws.map { it.getArgument(1) })) {
                require(method.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString }.all { use -> allowed.any { it === use } }) {
                    "Block outline drawing state is mutated or escapes: ${variable.nameAsString}"
                }
            }
            val cancel = eventCalls.single { it.nameAsString == "setCanceled" }
            require(cancel.arguments.size == 1 && cancel.getArgument(0).isBooleanLiteralExpr &&
                (body.statements.lastOrNull() as? ExpressionStmt)?.expression === cancel) {
                "Block outline cancellation must seal the extracted drawing snapshot: $method"
            }
            require(method.findAll(ReturnStmt::class.java).all { it.range.orElseThrow().end.isBefore(pose.range.orElseThrow().begin) }) {
                "Block outline has a partial-drawing return before its snapshot is submitted: $method"
            }
            val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.findAll(VariableDeclarator::class.java).map { it.nameAsString }
            var collector = "modporterOutline"
            while (collector in names) collector += "_"
            val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.render.LegacyBlockOutline"
            used = true
            actions += {
                parameter.setType("net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent")
                pose.findAncestor(ExpressionStmt::class.java).orElseThrow()
                    .replace(StaticJavaParser.parseStatement("$pkg $collector = new $pkg($event);"))
                buffers.findAncestor(ExpressionStmt::class.java).orElseThrow().remove()
                vertex.findAncestor(ExpressionStmt::class.java).orElseThrow().remove()
            }
            for (call in eventCalls) when (call.nameAsString) {
                "getTarget" -> actions += { call.setName("getHitResult") }
                "getDeltaTracker" -> actions += { call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()")) }
            }
            for (draw in draws) actions += {
                val replacement = MethodCallExpr(NameExpr(collector), "lineBox")
                draw.arguments.drop(2).forEach { replacement.addArgument(it.clone()) }
                draw.replace(replacement)
            }
            actions += { cancel.setScope(NameExpr(collector)); cancel.setName("submit") }
            actions += {
                val removed = setOf("com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.vertex.VertexConsumer", "net.minecraft.client.renderer.MultiBufferSource",
                    "net.minecraft.client.renderer.LevelRenderer", "net.minecraft.client.renderer.RenderType", "net.neoforged.neoforge.client.event.RenderHighlightEvent")
                for (imported in unit.imports.filter { it.nameAsString in removed }.toList()) {
                    val simple = imported.nameAsString.substringAfterLast('.')
                    if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple } && unit.findAll(NameExpr::class.java).none { it.nameAsString == simple }) imported.remove()
                }
            }
        }
        return actions
    }
    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.render"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockOutline.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyBlockOutline.java") to template)
    }
}
