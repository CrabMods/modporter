package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/** The early-window dispatch moved out of Window.<init> into Window.createWindow.
 * Only the exact supplier forwarding shape can be retargeted without changing the
 * caller's normal branch, GLFW hints or conditional custom window creation. */
internal object Neo2612WindowRedirect {
    private const val HANDLER = "net.neoforged.fml.loading.ImmediateWindowHandler"
    private const val WINDOW = "com.mojang.blaze3d.platform.Window"
    private const val BACKEND = "com.mojang.blaze3d.systems.GpuBackend"
    private const val OLD = "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(" +
        "Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"
    private const val NEW = "Lcom/mojang/blaze3d/platform/Window;createGlfwWindow(IILjava/lang/String;JLcom/mojang/blaze3d/systems/GpuBackend;)J"

    private val inputHeads = mapOf(
        "InputConstants" to mapOf(
            "grabOrReleaseMouse" to listOf("long", "int", "double", "double", "CallbackInfo"),
            "isKeyDown" to listOf("long", "int", "CallbackInfoReturnable<Boolean>"),
            "updateRawMouseInput" to listOf("long", "boolean", "CallbackInfo")),
        "ClipboardManager" to mapOf(
            "getClipboard" to listOf("long", "GLFWErrorCallbackI", "CallbackInfoReturnable<String>"),
            "setClipboard" to listOf("long", "String", "CallbackInfo"))
    )

    private fun platformHooks(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        fun imported(name: String) = unit.imports.any { it.nameAsString == name && !it.isStatic }
        if (!imported("org.spongepowered.asm.mixin.Mixin")) return
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = type.getAnnotationByName("Mixin").orElse(null)?.toString() ?: continue
            if (mixin == "@Mixin(Listener.class)" && imported("com.mojang.blaze3d.audio.Listener") &&
                imported("org.lwjgl.openal.AL10") && imported("org.spongepowered.asm.mixin.injection.Redirect")) {
                listenerGain(type, actions)
            }
            val platform = inputHeads.keys.singleOrNull { mixin == "@Mixin($it.class)" } ?: continue
            if (!imported("com.mojang.blaze3d.platform.$platform") || !imported("org.spongepowered.asm.mixin.injection.Inject")) continue
            for (method in type.methods) {
                val inject = method.getAnnotationByName("Inject").orElse(null) as? NormalAnnotationExpr ?: continue
                val selector = inject.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                val signature = inputHeads.getValue(platform)[selector.asString()] ?: continue
                if (!method.type.isVoidType || method.isStatic != (platform == "InputConstants") ||
                    method.parameters.map { it.typeAsString } != signature) continue
                val body = method.body.orElse(null) ?: continue
                val first = method.getParameter(0)
                val name = first.nameAsString
                val snapshot = body.findAll(NameExpr::class.java).any { it.nameAsString == name }
                val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
                val parameter = generateSequence("modporterWindow") { it + "_" }.first { it !in names }
                actions += {
                    first.setType(WINDOW)
                    if (snapshot) {
                        first.setName(parameter)
                        body.addStatement(0, StaticJavaParser.parseStatement("long $name = $parameter.handle();"))
                    }
                }
            }
        }
    }

    /** The engine now scales sources individually. Its Listener.reset still runs once
     * after each audio context is opened. Only move a conditional mute that left
     * all ordinary gain values intact. Leave normal audio entirely to the engine. */
    private fun listenerGain(type: ClassOrInterfaceDeclaration, actions: MutableList<() -> Unit>) {
        for (method in type.methods) {
            val old = method.getAnnotationByName("Redirect").orElse(null) as? NormalAnnotationExpr ?: continue
            if (method.isStatic || !method.type.isVoidType || method.parameters.map { it.typeAsString } != listOf("int", "float") ||
                old.pairs.singleOrNull { it.nameAsString == "method" }?.value?.toString() != "\"setGain\"" ||
                old.findAll(StringLiteralExpr::class.java).none { it.asString() == "Lorg/lwjgl/openal/AL10;alListenerf(IF)V" }) continue
            val body = method.body.orElse(null) ?: continue
            if (body.statements.size != 3) continue
            val variable = (body.statements[0] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
            val condition = variable.variables.singleOrNull() ?: continue
            val enabled = condition.initializer.orElse(null) as? MethodCallExpr ?: continue
            val invoke = (body.statements[1] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr ?: continue
            val branch = body.statements[2] as? IfStmt ?: continue
            val gain = invoke.arguments.getOrNull(1) as? ConditionalExpr ?: continue
            val quiet = condition.nameAsString
            if (condition.typeAsString != "boolean" || enabled.arguments.isNotEmpty() || invoke.scope.orElse(null)?.toString() != "AL10" ||
                invoke.nameAsString != "alListenerf" || invoke.arguments.size != 2 ||
                invoke.getArgument(0).toString() != method.getParameter(0).nameAsString || gain.condition.toString() != quiet ||
                (gain.thenExpr as? DoubleLiteralExpr)?.asDouble() != 0.0 || gain.elseExpr.toString() != method.getParameter(1).nameAsString ||
                branch.condition.toString() != quiet || branch.elseStmt.isPresent || !branch.thenStmt.isBlockStmt ||
                body.findAll(NameExpr::class.java).any { it.nameAsString in method.parameters.map { p -> p.nameAsString } && !invoke.isAncestorOf(it) }) continue
            actions += {
                val api = "org.spongepowered.asm.mixin.injection"
                old.replace(StaticJavaParser.parseAnnotation("@$api.Inject(method = \"reset\", at = @$api.At(\"TAIL\"))"))
                method.parameters.clear()
                method.addParameter("$api.callback.CallbackInfo", "modporterCallback")
                body.statements.removeAt(1)
                branch.thenStmt.asBlockStmt().addStatement(0, StaticJavaParser.parseStatement("AL10.alListenerf(AL10.AL_GAIN, 0.0F);"))
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        fun imported(name: String) = unit.imports.any { !it.isStatic && it.nameAsString == name }
        val actions = mutableListOf<() -> Unit>()
        platformHooks(unit, actions)
        if (!imported(HANDLER) || !imported(WINDOW) || !imported("org.spongepowered.asm.mixin.injection.Redirect")) return actions
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (owner.getAnnotationByName("Mixin").orElse(null)?.toString() != "@Mixin(Window.class)") continue
            for (method in owner.methods) {
                val redirect = method.getAnnotationByName("Redirect").orElse(null) as? NormalAnnotationExpr ?: continue
                val selector = redirect.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                val target = redirect.findAll(StringLiteralExpr::class.java).singleOrNull { it.asString() == OLD } ?: continue
                if (selector.asString() != "<init>" || method.isStatic || method.parameters.map { it.type.asString() } !=
                    listOf("IntSupplier", "IntSupplier", "Supplier<String>", "LongSupplier")) continue
                val body = method.body.orElseThrow()
                val condition = body.statements.firstOrNull() as? IfStmt ?: continue
                val forward = (condition.thenStmt as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: continue
                if (condition.elseStmt.isPresent || forward.scope.orElse(null)?.toString() != "ImmediateWindowHandler" ||
                    forward.nameAsString != "setupMinecraftWindow" || forward.arguments.map { it.toString() } !=
                    method.parameters.map { it.nameAsString }) continue
                val names = method.parameters.map { it.nameAsString }
                val reads = mutableListOf<Pair<MethodCallExpr, NameExpr>>()
                for (ref in body.findAll(NameExpr::class.java).filter { it.nameAsString in names }) {
                    if (ref.parentNode.orElse(null) === forward) continue
                    val call = ref.parentNode.orElse(null) as? MethodCallExpr
                    val expected = listOf("getAsInt", "getAsInt", "get", "getAsLong")[names.indexOf(ref.nameAsString)]
                    require(call != null && call.scope.orElse(null) === ref && call.arguments.isEmpty() && call.nameAsString == expected) {
                        "Cannot preserve unbound window supplier use $ref"
                    }
                    reads += call to ref
                }
                var backend = "modporterBackend"
                while (body.toString().contains(backend) || backend in names) backend += "_"
                actions += {
                    selector.setString("createWindow")
                    target.setString(NEW)
                    method.parameters.forEachIndexed { index, p -> p.setType(listOf("int", "int", "String", "long")[index]) }
                    method.addParameter(BACKEND, backend)
                    method.addThrownException(StaticJavaParser.parseClassOrInterfaceType("com.mojang.blaze3d.systems.BackendCreationException"))
                    forward.setScope(NameExpr("Window"))
                    forward.setName("createGlfwWindow")
                    forward.addArgument(NameExpr(backend))
                    reads.forEach { (call, name) -> check(call.replace(name.clone())) }
                    body.addStatement(1, StaticJavaParser.parseStatement("$backend.setWindowHints();"))
                }
            }
        }
        return actions
    }
}
