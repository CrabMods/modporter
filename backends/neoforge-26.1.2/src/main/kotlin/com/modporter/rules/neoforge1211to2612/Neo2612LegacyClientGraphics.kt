package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** Source-bound client operations whose native 26.1.2 replacement needs more than a rename. */
internal class Neo2612LegacyClientGraphics(private val project: Path) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client" }
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver,
             ownsScreenInit: (MethodCallExpr) -> Boolean = { false }): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        actions += windowRedirects(unit)
        actions += initialCycleValues(unit, types)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if ((call.nameAsString to call.arguments.size) !in candidates) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = method.declaringType().qualifiedName
            val parameters = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }
            if (owner == SCREEN && method.name == "init" && parameters == listOf(MINECRAFT, "int", "int")) {
                if (ownsScreenInit(call)) continue
                val receiver = call.scope.orElse(null)
                val client = call.getArgument(0)
                val ownMinecraft = when (client) {
                    is NameExpr -> client.nameAsString == "minecraft" &&
                        runCatching { client.resolve().asField().declaringType().qualifiedName }.getOrNull() == SCREEN
                    is FieldAccessExpr -> client.nameAsString == "minecraft" && client.scope is ThisExpr &&
                        runCatching { client.resolve().asField().declaringType().qualifiedName }.getOrNull() == SCREEN
                    else -> false
                }
                if ((receiver == null || receiver is ThisExpr || receiver is SuperExpr) && ownMinecraft) {
                    actions += { call.arguments.removeAt(0) }
                }
                continue
            }
            val target = when {
                owner == SCREENSHOT && method.name == "takeScreenshot" && method.isStatic && parameters == listOf(RENDER_TARGET) -> "takeScreenshot"
                owner == MINECRAFT && method.name == "resizeDisplay" && !method.isStatic && parameters.isEmpty() -> "resizeDisplay"
                owner == TEXTURE_MANAGER && method.name == "register" && !method.isStatic &&
                    parameters == listOf("java.lang.String", DYNAMIC_TEXTURE) -> "registerTexture"
                else -> continue
            }
            val sourceScope = call.scope.orElse(null)
            if (method.isStatic && sourceScope != null) {
                val context = JavaParserFactory.getContext(sourceScope, types)
                val qualifier = sourceScope.toString()
                val sourceType = context.solveType(qualifier)
                require(!context.solveSymbol(qualifier.substringBefore('.')).isSolved &&
                    sourceType.isSolved && sourceType.correspondingDeclaration.qualifiedName == owner) {
                    "The static screenshot receiver has its own evaluation: $call"
                }
            }
            require(sourceScope !is SuperExpr) { "Legacy client graphics call uses superclass dispatch: $call" }
            require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                "Legacy client graphics target package is shadowed by a source value: $call"
            }
            used = true
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyClientGraphics"), target)
                val args = call.arguments.toList()
                val receiver = if (method.isStatic) null else call.scope.orElseGet(::ThisExpr)
                check(call.replace(replacement)) { "Legacy client graphics call was detached: $call" }
                receiver?.let { replacement.addArgument(it) }
                args.forEach { replacement.addArgument(it) }
            }
        }
        return actions
    }

    /** Move a selected member of an unchanged local choice list into the native builder's initial-value argument. */
    private fun initialCycleValues(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (initial in unit.findAll(MethodCallExpr::class.java)) {
            if (initial.nameAsString != "withInitialValue" || initial.arguments.size != 1) continue
            val create = initial.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (create.scope.orElse(null) !== initial || create.nameAsString != "create") continue
            val chain = generateSequence(initial.scope.orElse(null) as? MethodCallExpr) { call ->
                call.scope.orElse(null) as? MethodCallExpr
            }.toList()
            val builder = chain.lastOrNull() ?: continue
            if (builder.nameAsString != "builder" || builder.arguments.size != 1 ||
                runCatching { Neo2612Resolution.method(builder, types).declaringType().qualifiedName }.getOrNull() != CYCLE_BUTTON) continue
            val choices = chain.dropLast(1).singleOrNull { it.nameAsString == "withValues" && it.arguments.size == 1 } ?: continue
            if (chain.dropLast(1).any { it !== choices && (it.nameAsString != "displayOnlyValue" || it.arguments.isNotEmpty()) }) continue
            val values = local(choices.getArgument(0)) ?: continue
            val value = local(initial.getArgument(0)) ?: continue
            if ((value.parentNode.orElse(null) as? VariableDeclarationExpr)?.isFinal != true) continue
            val selected = local(value.initializer.orElse(null)) ?: value
            val entry = selected.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (local(entry.scope.orElse(null)) !== values || entry.nameAsString != "get" ||
                entry.arguments.singleOrNull()?.toString() != "0") continue
            val enclosing = initial.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val writes = enclosing.findAll(AssignExpr::class.java)
            if (writes.any { local(it.target) === values }) continue
            if (writes.filter { local(it.target) === selected }.any { assign ->
                    val loop = assign.findAncestor(ForEachStmt::class.java).orElse(null)
                    assign.operator != AssignExpr.Operator.ASSIGN || loop == null ||
                        local(loop.iterable) !== values || local(assign.value) !== loop.variable.variables.singleOrNull()
                }) continue
            if (enclosing.findAll(NameExpr::class.java).filter { it.nameAsString == values.nameAsString && local(it) === values }.any { read ->
                    when (val parent = read.parentNode.orElse(null)) {
                        is ForEachStmt -> parent.iterable !== read
                        is MethodCallExpr -> !(parent === choices && parent.getArgument(0) === read ||
                            parent.scope.orElse(null) === read && parent.nameAsString in setOf("get", "size", "isEmpty"))
                        else -> true
                    }
                }) continue
            actions += {
                builder.addArgument(initial.getArgument(0).clone())
                check(initial.replace(initial.scope.orElseThrow())) { "Cycle button initial value was detached: $initial" }
            }
        }
        return actions
    }

    private fun local(expression: Expression?): VariableDeclarator? {
        val name = expression as? NameExpr ?: return null
        val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()
        return when (declaration) {
            is VariableDeclarator -> declaration
            is VariableDeclarationExpr -> declaration.variables.singleOrNull { it.nameAsString == name.nameAsString }
            is ForEachStmt -> declaration.variable.variables.singleOrNull { it.nameAsString == name.nameAsString }
            else -> null
        }?.takeIf { it.parentNode.orElse(null) is VariableDeclarationExpr }
    }

    /** Keep the source redirect's hidden-window branch and use the current native factory for its normal branch. */
    private fun windowRedirects(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (unit.imports.none { it.nameAsString == IMMEDIATE_WINDOW }) return actions
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val redirect = method.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                it.name.identifier == "Redirect" && it.pairs.any { pair ->
                    pair.nameAsString == "method" && (pair.value as? StringLiteralExpr)?.asString() == "<init>"
                }
            } ?: continue
            val target = redirect.pairs.firstOrNull { it.nameAsString == "at" }?.value as? NormalAnnotationExpr ?: continue
            val selector = target.pairs.firstOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr ?: continue
            if (selector.asString() != OLD_WINDOW_SELECTOR) continue
            val owner = method.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: continue
            require(owner.annotations.any { annotation -> annotation.name.identifier == "Mixin" &&
                annotation.findAll(ClassExpr::class.java).any { literal ->
                    runCatching { literal.type.resolve().describe() }.getOrNull() == WINDOW
                } }) { "Immediate window redirect needs the source Window mixin target: ${method.nameAsString}" }
            require(!method.isStatic && method.typeAsString == "long" && method.parameters.map {
                runCatching { it.type.resolve().erasure().describe() }.getOrNull()
            } == listOf("java.util.function.IntSupplier", "java.util.function.IntSupplier", "java.util.function.Supplier", "java.util.function.LongSupplier")) {
                "Immediate window redirect does not have the legacy factory arguments: ${method.declarationAsString}"
            }
            val body = method.body.orElseThrow()
            val names = method.parameters.map { it.nameAsString }
            val native = body.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "setupMinecraftWindow" &&
                it.arguments.map { argument -> (argument as? NameExpr)?.nameAsString } == names &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == IMMEDIATE_WINDOW }
                ?: throw IllegalArgumentException("Immediate window redirect must retain one exact original branch: ${method.nameAsString}")
            val hidden = body.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "glfwCreateWindow" &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "org.lwjgl.glfw.GLFW" }
                ?: throw IllegalArgumentException("Immediate window redirect has no exact GLFW creation: ${method.nameAsString}")
            val getters = names.take(3).zip(listOf("getAsInt", "getAsInt", "get")).map { (name, getter) ->
                hidden.arguments.singleOrNull { argument ->
                    argument is MethodCallExpr && argument.nameAsString == getter && argument.arguments.isEmpty() &&
                        (argument.scope.orElse(null) as? NameExpr)?.nameAsString == name
                } ?: throw IllegalArgumentException("Window redirect supplier $name is not read once by GLFW: ${method.nameAsString}")
            }
            require(hidden.arguments.take(3) == getters && hidden.arguments.size == 5 && hidden.arguments.drop(3).all { it.toString() in setOf("0", "0L") } &&
                body.findAll(NameExpr::class.java).filter { it.nameAsString in names }.all { read ->
                    val use = read.parentNode.orElse(null)
                    use === native || getters.any { it === use }
                }) { "Window redirect suppliers escape the initial hidden window call: ${method.nameAsString}" }
            val firstHint = body.statements.firstOrNull { statement ->
                (statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression.let { it is MethodCallExpr && it.nameAsString == "glfwWindowHint" }
            } ?: throw IllegalArgumentException("Immediate window redirect has no hidden GLFW hints: ${method.nameAsString}")
            val taken = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + names
            val backend = generateSequence("modporterBackend") { "${it}_" }.first { it !in taken }
            val receiver = generateSequence("modporterWindow") { "${it}_" }.first { it !in taken }
            actions += {
                body.addStatement(body.statements.indexOfFirst { it === firstHint }, StaticJavaParser.parseStatement("$backend.setWindowHints();"))
                native.replace(StaticJavaParser.parseExpression("$WINDOW.createGlfwWindow(${names.joinToString(", ")}, $backend)"))
                getters.forEachIndexed { index, getter -> getter.replace(NameExpr(names[index])) }
                method.setParameters(NodeList(
                    StaticJavaParser.parseParameter("$WINDOW $receiver"),
                    StaticJavaParser.parseParameter("com.mojang.blaze3d.systems.GpuBackend $backend"),
                    StaticJavaParser.parseParameter("int ${names[0]}"), StaticJavaParser.parseParameter("int ${names[1]}"),
                    StaticJavaParser.parseParameter("java.lang.String ${names[2]}"), StaticJavaParser.parseParameter("long ${names[3]}")
                ))
                method.addThrownException(StaticJavaParser.parseClassOrInterfaceType("com.mojang.blaze3d.systems.BackendCreationException"))
                selector.setValue(NEW_WINDOW_SELECTOR)
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "ImmediateWindowHandler" }) {
                    unit.imports.removeIf { it.nameAsString == IMMEDIATE_WINDOW }
                }
            }
        }
        return actions
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyClientGraphics.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyClientGraphics.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    )

    companion object {
        const val SCREENSHOT = "net.minecraft.client.Screenshot"
        const val MINECRAFT = "net.minecraft.client.Minecraft"
        const val TEXTURE_MANAGER = "net.minecraft.client.renderer.texture.TextureManager"
        const val SCREEN = "net.minecraft.client.gui.screens.Screen"
        private const val WINDOW = "com.mojang.blaze3d.platform.Window"
        const val IMMEDIATE_WINDOW = "net.neoforged.fml.loading.ImmediateWindowHandler"
        const val CYCLE_BUTTON = "net.minecraft.client.gui.components.CycleButton"
        private const val OLD_WINDOW_SELECTOR =
            "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"
        private const val NEW_WINDOW_SELECTOR =
            "Lcom/mojang/blaze3d/platform/Window;createWindow(Lcom/mojang/blaze3d/systems/GpuBackend;IILjava/lang/String;J)J"
        private const val RENDER_TARGET = "com.mojang.blaze3d.pipeline.RenderTarget"
        private const val DYNAMIC_TEXTURE = "net.minecraft.client.renderer.texture.DynamicTexture"
        private val candidates = setOf("takeScreenshot" to 1, "resizeDisplay" to 0, "register" to 2, "init" to 3)
    }
}
