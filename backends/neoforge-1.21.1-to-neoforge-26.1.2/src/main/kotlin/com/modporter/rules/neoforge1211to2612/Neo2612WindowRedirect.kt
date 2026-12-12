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

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        fun imported(name: String) = unit.imports.any { !it.isStatic && it.nameAsString == name }
        if (!imported(HANDLER) || !imported(WINDOW) || !imported("org.spongepowered.asm.mixin.injection.Redirect")) return emptyList()
        val actions = mutableListOf<() -> Unit>()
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
