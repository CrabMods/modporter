package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*

/**
 * 1.21.1 AbstractButton#onPress() became 26.1.2 AbstractButton#onPress(InputWithModifiers): AbstractButton#onClick and
 * #keyPressed pass their event where 1.21.1 called onPress().
 * - A 1.21.1 override takes the input parameter and keeps its body, which never had an input to read.
 * - `super.onPress()` inside it forwards the same input.
 * - Any other press goes through a Button receiver: 1.21.1 Button#onPress() ran `this.onPress.onPress(this)`, 26.1.2
 *   Button#onPress(InputWithModifiers) runs the same callback and ignores its input, no 26.1.2 vanilla Button subclass
 *   overrides it, and project overrides are ported as above, so a neutral input (unknown key, no modifiers) keeps the
 *   effect. A receiver typed above Button may dispatch to CycleButton, whose 1.21.1 press read the global shift state
 *   and whose 26.1.2 press reads the input; it fails closed.
 */
internal object Neo2612ButtonContracts {
    private const val ABSTRACT_WIDGET = "net.minecraft.client.gui.components.AbstractWidget"
    private const val ABSTRACT_BUTTON = "net.minecraft.client.gui.components.AbstractButton"
    private const val BUTTON = "net.minecraft.client.gui.components.Button"
    private const val INPUT = "modporter\$input"
    private const val NEUTRAL = "new net.minecraft.client.input.KeyEvent(-1, 0, 0)"

    private fun lineage(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Set<String> =
        runCatching { type.allAncestors.map { it.qualifiedName }.toSet() + type.qualifiedName }.getOrDefault(setOf(type.qualifiedName))

    /** The class declaring [method], or the anonymous class body around it. */
    private fun owner(method: MethodDeclaration): Set<String>? {
        val parent = method.parentNode.orElse(null)
        return when (parent) {
            is ClassOrInterfaceDeclaration -> runCatching { lineage(parent.resolve()) }.getOrNull()
            is ObjectCreationExpr -> runCatching { lineage(parent.type.resolve().asReferenceType().typeDeclaration.orElseThrow()) }.getOrNull()
            else -> null
        }
    }

    fun plan(unit: CompilationUnit, types: com.github.javaparser.resolution.TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val overrides = unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "onPress" && it.parameters.isEmpty() && !it.isStatic }
            .filter { method ->
                val lineage = owner(method)
                require(lineage != null || !method.isAnnotationPresent("Override")) { "Cannot resolve the button type overriding onPress(): ${method.declarationAsString}" }
                lineage != null && ABSTRACT_BUTTON in lineage
            }
        for (method in overrides) {
            val supers = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "onPress" && it.arguments.isEmpty() && it.scope.orElse(null) is SuperExpr }
            require(method.findAll(NameExpr::class.java).none { it.nameAsString == INPUT }) { "Button press input name is taken: ${method.declarationAsString}" }
            actions += {
                method.addParameter(StaticJavaParser.parseType("net.minecraft.client.input.InputWithModifiers"), INPUT)
                supers.forEach { it.addArgument(NameExpr(INPUT)) }
            }
        }
        // Node equality is structural; super presses already forwarded are matched by identity.
        val handled = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>()).apply {
            overrides.forEach { method -> addAll(method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr }) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "onPress" || call.arguments.isNotEmpty() || call in handled) continue
            // Receiver chains JavaParser cannot type (stream method references) take Neo2612Resolution's re-typing; a
            // press that still cannot be typed is left alone only when its receiver provably is no button.
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                require(Neo2612Resolution.cannotBeOwnedBy(call, setOf(ABSTRACT_BUTTON), types)) {
                    "Cannot type the receiver of the 1.21.1 press $call (${failure.message?.lineSequence()?.firstOrNull()}); whether it reaches " +
                        "AbstractButton#onPress, and which 26.1.2 input keeps its effect, is unproven"
                }
                continue
            }
            val declaring = runCatching { lineage(resolved.declaringType()) }.getOrNull() ?: throw IllegalArgumentException("Cannot type the owner of the button press $call")
            if (ABSTRACT_BUTTON !in declaring) continue
            val scope = call.scope.orElse(null)
            val receiver = if (scope == null || scope is ThisExpr) call.findAncestor(ClassOrInterfaceDeclaration::class.java).map { runCatching { lineage(it.resolve()) }.getOrNull() }.orElse(null)
                else runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().typeDeclaration.orElseThrow() }.getOrNull()?.let(::lineage)
            require(receiver != null && BUTTON in receiver) {
                "Button press through a receiver typed above Button may reach CycleButton, whose 26.1.2 press reads the input modifiers its 1.21.1 press read globally: $call"
            }
            actions += { call.addArgument(StaticJavaParser.parseExpression(NEUTRAL)) }
        }
        // Button::onPress (or <ButtonSubtype>::onPress) passed as Button.OnPress (expects void(Button), whereas 26.1.2 onPress takes InputWithModifiers).
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (ref.identifier != "onPress") continue
            val scope = ref.scope as? TypeExpr ?: continue
            val scopeType = runCatching { scope.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
            val scopeDecl = scopeType.typeDeclaration.orElse(null) ?: continue
            if (BUTTON !in lineage(scopeDecl)) continue
            val resolved = runCatching { ref.resolve() }.getOrNull()
            if (resolved != null && resolved.numberOfParams != 0) continue
            actions += {
                val param = "modporter\$btn"
                ref.replace(StaticJavaParser.parseExpression("$param -> $param.onPress($NEUTRAL)"))
            }
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "renderWidget" || method.parameters.size != 4 || method.isStatic || !method.type.isVoidType) continue
            val ownerClass = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (ownerClass.getMethodsByName("extractContents").isNotEmpty() || ownerClass.getMethodsByName("extractWidgetRenderState").isNotEmpty()) continue
            val lineage = owner(method) ?: continue
            val pTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
            if (pTypes[0] !in setOf("net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.gui.GuiGraphicsExtractor") ||
                pTypes.drop(1) != listOf("int", "int", "float")) continue
            val superCalls = method.findAll(MethodCallExpr::class.java).filter {
                // A 1.21 port may still call the final render dispatcher from its renderWidget override.
                // Treat that stale super call as the parent implementation, never as a fresh dispatch.
                it.nameAsString in setOf("renderWidget", "render") && it.arguments.size == 4 &&
                    it.scope.orElse(null) is SuperExpr && it.findAncestor(MethodDeclaration::class.java).orElse(null) === method
            }
            if (ABSTRACT_BUTTON !in lineage) {
                if (ABSTRACT_WIDGET !in lineage) continue
                actions += {
                    if (method.nameAsString == "renderWidget") {
                        method.setName("extractWidgetRenderState")
                        for (superCall in superCalls) {
                            superCall.setName("extractWidgetRenderState")
                        }
                    }
                }
                continue
            }
            // 1.21.1 AbstractButton.renderString uses the caller-supplied font,
            // alpha and RGB even for labels that need clipping and scrolling.
            val labels = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "renderString" && call.arguments.size == 3 &&
                    (call.scope.isEmpty || call.scope.get() is ThisExpr || call.scope.get() is SuperExpr) &&
                    call.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                    runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == ABSTRACT_BUTTON
            }
            if (labels.isNotEmpty()) {
                require(ownerClass.getMethodsByName("modporterButtonLabel").isEmpty()) { "Button label helper name already declared" }
                actions += {
                    labels.forEach { call -> call.setScope(ThisExpr()); call.setName("modporterButtonLabel") }
                    ownerClass.addMember(StaticJavaParser.parseMethodDeclaration("""
                        private void modporterButtonLabel(net.minecraft.client.gui.GuiGraphicsExtractor graphics,
                                net.minecraft.client.gui.Font font, int argb) {
                            int left = getX() + 2, right = getX() + getWidth() - 2;
                            int top = getY(), bottom = top + getHeight();
                            int baseline = (top + bottom - 9) / 2 + 1;
                            var label = getMessage();
                            int size = font.width(label);
                            int overflow = size - (right - left);
                            if (overflow <= 0) {
                                int center = Math.clamp((left + right) / 2, left + size / 2, right - size / 2);
                                graphics.centeredText(font, label, center, baseline, argb);
                                return;
                            }
                            double seconds = net.minecraft.util.Util.getMillis() / 1000.0;
                            double phase = seconds * (Math.PI * 2) / Math.max(3.0, overflow / 2.0);
                            double position = (Math.sin(Math.cos(phase) * (Math.PI / 2)) + 1.0) / 2.0;
                            graphics.enableScissor(left, top, right, bottom);
                            try {
                                graphics.text(font, label, left - (int) (overflow * position), baseline, argb);
                            } finally {
                                graphics.disableScissor();
                            }
                        }
                    """.trimIndent()))
                }
            }
            actions += {
                if (method.nameAsString == "renderWidget") {
                    method.setName("extractContents")
                    for (superCall in superCalls) {
                        val stmt = superCall.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
                        val block = stmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: continue
                        val idx = block.statements.indexOf(stmt)
                        if (idx >= 0) {
                            val gArg = superCall.getArgument(0).toString()
                            block.statements.set(idx, StaticJavaParser.parseStatement("this.extractDefaultSprite($gArg);"))
                            block.statements.add(idx + 1, StaticJavaParser.parseStatement(
                                "this.extractDefaultLabel($gArg.textRendererForWidget(this, net.minecraft.client.gui.GuiGraphicsExtractor.HoveredTextEffects.NONE));"))
                        }
                    }
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "setGuiScale" || call.arguments.size != 1) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != "com.mojang.blaze3d.platform.Window") continue
            val argType = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull() ?: continue
            if (argType in setOf("double", "float", "java.lang.Double", "java.lang.Float")) {
                actions += {
                    call.setArgument(0, StaticJavaParser.parseExpression("(int) Math.max(1L, Math.round(${call.getArgument(0)}))"))
                }
            }
        }
        return actions
    }
}
