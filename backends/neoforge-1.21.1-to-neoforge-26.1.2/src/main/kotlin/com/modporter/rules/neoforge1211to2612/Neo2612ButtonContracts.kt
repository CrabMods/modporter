package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration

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
    private const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val GUI_GRAPHICS_EXTRACTOR = "net.minecraft.client.gui.GuiGraphicsExtractor"
    private const val INPUT = "modporter\$input"
    private const val NEUTRAL = "new net.minecraft.client.input.KeyEvent(-1, 0, 0)"
    private val INT_WIDENING = setOf("byte", "short", "char", "int", "java.lang.Byte", "java.lang.Short", "java.lang.Character", "java.lang.Integer")
    private val FLOAT_WIDENING = INT_WIDENING + setOf("long", "float", "java.lang.Long", "java.lang.Float")

    private enum class SuperCallMatch {
        WIDGET_RENDER,
        OTHER_OVERLOAD,
        UNPROVABLE
    }

    private fun isWidgetRenderDescriptor(params: List<String>): Boolean =
        params.size == 4 &&
            params[0] in setOf(GUI_GRAPHICS, GUI_GRAPHICS_EXTRACTOR) &&
            params.drop(1) == listOf("int", "int", "float")

    private fun isPureExpression(expr: Expression): Boolean = when (expr) {
        is NameExpr, is LiteralExpr, is ThisExpr -> true
        is EnclosedExpr -> isPureExpression(expr.inner)
        is UnaryExpr -> expr.operator in setOf(
            UnaryExpr.Operator.PLUS,
            UnaryExpr.Operator.MINUS,
            UnaryExpr.Operator.BITWISE_COMPLEMENT,
            UnaryExpr.Operator.LOGICAL_COMPLEMENT
        ) && isPureExpression(expr.expression)
        is CastExpr -> expr.type.isPrimitiveType && isPureExpression(expr.expression)
        is BinaryExpr -> expr.operator in setOf(
            BinaryExpr.Operator.PLUS,
            BinaryExpr.Operator.MINUS,
            BinaryExpr.Operator.MULTIPLY,
            BinaryExpr.Operator.BINARY_AND,
            BinaryExpr.Operator.BINARY_OR,
            BinaryExpr.Operator.XOR,
            BinaryExpr.Operator.LEFT_SHIFT,
            BinaryExpr.Operator.SIGNED_RIGHT_SHIFT,
            BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
        ) && isPureExpression(expr.left) && isPureExpression(expr.right)
        else -> false
    }

    private fun classifySuperWidgetCall(
        call: MethodCallExpr,
        supers: List<ResolvedReferenceTypeDeclaration>,
        types: com.github.javaparser.resolution.TypeSolver
    ): SuperCallMatch {
        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
        if (resolved != null && resolved.numberOfParams == 4) {
            val paramTypes = runCatching { (0..3).map { resolved.getParam(it).type.describe() } }.getOrNull()
            if (paramTypes != null) {
                return if (isWidgetRenderDescriptor(paramTypes)) SuperCallMatch.WIDGET_RENDER
                else SuperCallMatch.OTHER_OVERLOAD
            }
        }
        val argTypes = call.arguments.map { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
        if (argTypes.any { it == null }) return SuperCallMatch.UNPROVABLE
        val resolvedArgs = argTypes.filterNotNull()
        val matchesWidgetArgs = resolvedArgs[0] in setOf(GUI_GRAPHICS, GUI_GRAPHICS_EXTRACTOR) &&
            resolvedArgs[1] in INT_WIDENING &&
            resolvedArgs[2] in INT_WIDENING &&
            resolvedArgs[3] in FLOAT_WIDENING
        val otherOverloads = mutableListOf<List<String>>()
        for (sup in supers) {
            for (declared in sup.declaredMethods) {
                if (declared.isStatic || declared.name != call.nameAsString || declared.numberOfParams != 4) continue
                val dParams = runCatching { (0..3).map { declared.getParam(it).type.describe() } }.getOrNull()
                    ?: return SuperCallMatch.UNPROVABLE
                if (!isWidgetRenderDescriptor(dParams)) {
                    otherOverloads += dParams
                }
            }
        }
        if (!matchesWidgetArgs) {
            return if (otherOverloads.isNotEmpty()) SuperCallMatch.OTHER_OVERLOAD else SuperCallMatch.UNPROVABLE
        }
        if (otherOverloads.any { it == resolvedArgs }) return SuperCallMatch.OTHER_OVERLOAD
        return SuperCallMatch.WIDGET_RENDER
    }

    private sealed interface SuperChain {
        data object NotApplicable : SuperChain
        data class Proven(
            val memberMethods: List<MethodDeclaration>,
            val addMember: (MethodDeclaration) -> Unit,
            val supers: List<ResolvedReferenceTypeDeclaration>
        ) : SuperChain
        data class Unproven(val reason: String) : SuperChain
    }

    private fun walkSupers(first: ResolvedReferenceTypeDeclaration): List<ResolvedReferenceTypeDeclaration> {
        val chain = mutableListOf<ResolvedReferenceTypeDeclaration>()
        val seen = HashSet<String>()
        var cur: ResolvedReferenceTypeDeclaration? = first
        while (cur != null && cur.qualifiedName != "java.lang.Object") {
            if (!seen.add(cur.qualifiedName)) break
            chain += cur
            if (!cur.isClass) break
            val nextRef = cur.asClass().superClass
            cur = if (nextRef.isPresent) {
                nextRef.get().typeDeclaration.orElseThrow {
                    IllegalStateException("Unresolved superclass declaration for ${nextRef.get().qualifiedName}")
                }
            } else {
                null
            }
        }
        return chain
    }

    private fun resolveSuperChain(method: MethodDeclaration): SuperChain {
        val parent = method.parentNode.orElse(null)
        return when (parent) {
            is ClassOrInterfaceDeclaration -> {
                if (parent.isInterface) return SuperChain.NotApplicable
                val members = parent.methods
                val addMember: (MethodDeclaration) -> Unit = { parent.addMember(it) }
                if (parent.extendedTypes.isEmpty()) return SuperChain.Proven(members, addMember, emptyList())
                val superRef = parent.extendedTypes.single()
                val first = runCatching {
                    superRef.resolve().asReferenceType().typeDeclaration.orElseThrow()
                }.getOrElse {
                    return SuperChain.Unproven("Cannot resolve superclass $superRef of ${parent.nameAsString}: ${it.message}")
                }
                val supers = runCatching { walkSupers(first) }.getOrElse {
                    return SuperChain.Unproven("Cannot resolve ancestor chain of ${parent.nameAsString}: ${it.message}")
                }
                SuperChain.Proven(members, addMember, supers)
            }
            is ObjectCreationExpr -> {
                val body = parent.anonymousClassBody.orElse(null) ?: return SuperChain.NotApplicable
                val members = body.filterIsInstance<MethodDeclaration>()
                val addMember: (MethodDeclaration) -> Unit = { body.add(it) }
                val first = runCatching {
                    parent.type.resolve().asReferenceType().typeDeclaration.orElseThrow()
                }.getOrElse {
                    return SuperChain.Unproven("Cannot resolve anonymous superclass ${parent.type}: ${it.message}")
                }
                if (first.isInterface) return SuperChain.Proven(members, addMember, emptyList())
                val supers = runCatching { walkSupers(first) }.getOrElse {
                    return SuperChain.Unproven("Cannot resolve ancestor chain of anonymous ${parent.type}: ${it.message}")
                }
                SuperChain.Proven(members, addMember, supers)
            }
            else -> SuperChain.NotApplicable
        }
    }

    private fun isDirectInMethod(node: Node, method: MethodDeclaration): Boolean {
        var cur: Node? = node
        while (cur != null && cur !== method) {
            val parent = cur.parentNode.orElse(null) ?: return false
            if (parent === method) return true
            if (parent is MethodDeclaration || parent is ConstructorDeclaration || parent is ClassOrInterfaceDeclaration) return false
            if (parent is ObjectCreationExpr && parent.anonymousClassBody.map { body -> body.any { it === cur } }.orElse(false)) return false
            cur = parent
        }
        return cur === method
    }

    /**
     * Whether a concrete superclass strictly below [BUTTON]/[ABSTRACT_BUTTON] (for buttons) or strictly below
     * [ABSTRACT_WIDGET] (for non-button widgets) directly declares the 4-arg widget render implementation.
     * In 26.1.2, Button is abstract and leaves extractContents abstract (moved to Button.Plain), while concrete
     * subclasses such as ImageButton, LegacyImageButton, Checkbox, CycleButton, PlainTextButton, LockIconButton,
     * and custom mod button bases declare their own extractContents(GuiGraphicsExtractor, int, int, float).
     */
    private fun hasConcreteParentWidgetRender(
        supers: List<ResolvedReferenceTypeDeclaration>,
        isButton: Boolean
    ): Boolean {
        val stopAt = if (isButton) setOf(BUTTON, ABSTRACT_BUTTON, ABSTRACT_WIDGET) else setOf(ABSTRACT_WIDGET)
        val methodNames = if (isButton) setOf("renderWidget", "extractContents") else setOf("renderWidget", "extractWidgetRenderState")
        for (sup in supers) {
            if (sup.qualifiedName in stopAt) return false
            for (declared in sup.declaredMethods) {
                if (declared.isStatic || declared.name !in methodNames || declared.numberOfParams != 4) continue
                val sig = runCatching {
                    declared.returnType.isVoid &&
                        declared.getParam(0).type.describe() in setOf(GUI_GRAPHICS, GUI_GRAPHICS_EXTRACTOR) &&
                        (1..3).map { declared.getParam(it).type.describe() } == listOf("int", "int", "float")
                }.getOrElse {
                    throw IllegalArgumentException(
                        "Cannot prove superclass widget render signature ${sup.qualifiedName}#${declared.name}: ${it.message}"
                    )
                }
                if (sig && !declared.isAbstract) return true
            }
        }
        return false
    }

    private fun expandDefaultButtonRender(superCall: MethodCallExpr) {
        val gArg = superCall.getArgument(0) as NameExpr
        val stmt = superCall.parentNode.orElse(null) as ExpressionStmt
        val spriteStmt = StaticJavaParser.parseStatement("this.extractDefaultSprite($gArg);")
        val labelStmt = StaticJavaParser.parseStatement(
            "this.extractDefaultLabel($gArg.textRendererForWidget(this, net.minecraft.client.gui.GuiGraphicsExtractor.HoveredTextEffects.NONE));"
        )
        val parent = stmt.parentNode.orElse(null)
        if (parent is BlockStmt) {
            val idx = parent.statements.indexOf(stmt)
            require(idx >= 0) { "Cannot locate super render statement in block: $superCall" }
            parent.statements.set(idx, spriteStmt)
            parent.statements.add(idx + 1, labelStmt)
        } else {
            val replacement = BlockStmt().apply {
                addStatement(spriteStmt)
                addStatement(labelStmt)
            }
            require(stmt.replace(replacement)) { "Cannot replace single-statement super render call: $superCall" }
        }
    }

    private fun lineage(type: ResolvedReferenceTypeDeclaration): Set<String> =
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
        val handledWidgetSuperCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "renderWidget" || method.parameters.size != 4 || method.isStatic || !method.type.isVoidType) continue
            val pTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
            val tailMatches = pTypes.drop(1) == listOf("int", "int", "float")
            if (!tailMatches) continue
            if (pTypes[0] == null) {
                val simpleFirst = method.parameters[0].typeAsString.substringAfterLast('.')
                if (simpleFirst in setOf("GuiGraphics", "GuiGraphicsExtractor")) {
                    when (val probe = resolveSuperChain(method)) {
                        is SuperChain.Unproven -> throw IllegalArgumentException(
                            "Cannot prove widget/button hierarchy for ${method.declarationAsString}: ${probe.reason}"
                        )
                        is SuperChain.Proven -> require(probe.supers.none { it.qualifiedName in setOf(ABSTRACT_WIDGET, ABSTRACT_BUTTON) }) {
                            "Cannot resolve renderWidget parameter type ${method.parameters[0].type}: ${method.declarationAsString}"
                        }
                        SuperChain.NotApplicable -> Unit
                    }
                }
                continue
            }
            if (pTypes[0] !in setOf(GUI_GRAPHICS, GUI_GRAPHICS_EXTRACTOR)) continue
            val chain = when (val resolved = resolveSuperChain(method)) {
                SuperChain.NotApplicable -> continue
                is SuperChain.Unproven -> throw IllegalArgumentException(
                    "Cannot prove widget/button hierarchy for ${method.declarationAsString}: ${resolved.reason}"
                )
                is SuperChain.Proven -> resolved
            }
            val superNames = chain.supers.map { it.qualifiedName }.toSet()
            val isButton = ABSTRACT_BUTTON in superNames
            val isWidget = isButton || ABSTRACT_WIDGET in superNames
            if (!isWidget) continue

            val conflicts = chain.memberMethods.filter {
                it !== method && it.nameAsString in setOf("extractContents", "extractWidgetRenderState") &&
                    it.parameters.size == 4 && !it.isStatic
            }
            require(conflicts.isEmpty()) {
                "Conflicting widget render target already declared alongside ${method.declarationAsString}: ${conflicts.joinToString { it.declarationAsString }}"
            }

            val candidateSuperCalls = method.findAll(MethodCallExpr::class.java).filter { call ->
                // A 1.21 port may still call the final render dispatcher from its renderWidget override.
                // Treat that stale super call as the parent implementation, never as a fresh dispatch.
                call.nameAsString in setOf("renderWidget", "render") &&
                    call.arguments.size == 4 &&
                    call.scope.orElse(null) is SuperExpr &&
                    isDirectInMethod(call, method)
            }
            val superCalls = mutableListOf<MethodCallExpr>()
            for (superCall in candidateSuperCalls) {
                val superScope = superCall.scope.get() as SuperExpr
                if (superScope.typeName.isPresent) {
                    val match = classifySuperWidgetCall(superCall, chain.supers, types)
                    if (match != SuperCallMatch.OTHER_OVERLOAD) {
                        throw IllegalArgumentException("Qualified super widget render call is not supported: $superCall")
                    }
                    continue
                }
                when (classifySuperWidgetCall(superCall, chain.supers, types)) {
                    SuperCallMatch.WIDGET_RENDER -> superCalls += superCall
                    SuperCallMatch.OTHER_OVERLOAD -> Unit
                    SuperCallMatch.UNPROVABLE -> throw IllegalArgumentException(
                        "Cannot prove overload target of super widget render call: $superCall"
                    )
                }
            }
            val concreteParent = hasConcreteParentWidgetRender(chain.supers, isButton)
            handledWidgetSuperCalls.addAll(superCalls)

            if (!isButton) {
                if (superCalls.isNotEmpty()) {
                    require(concreteParent) {
                        "Cannot rewrite ${superCalls.first()} without a concrete superclass widget render implementation"
                    }
                }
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

            if (!concreteParent) {
                for (superCall in superCalls) {
                    require(superCall.getArgument(0) is NameExpr) {
                        "Cannot expand default button render with non-simple graphics argument: $superCall"
                    }
                    require(superCall.arguments.drop(1).all(::isPureExpression)) {
                        "Cannot expand default button render without dropping side-effecting arguments: $superCall"
                    }
                    require(superCall.parentNode.orElse(null) is ExpressionStmt) {
                        "Cannot expand default button render outside a statement: $superCall"
                    }
                }
            }

            // 1.21.1 AbstractButton.renderString uses the caller-supplied font,
            // alpha and RGB even for labels that need clipping and scrolling.
            val labels = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "renderString" && call.arguments.size == 3 &&
                    (call.scope.isEmpty || call.scope.get() is ThisExpr || call.scope.get() is SuperExpr) &&
                    isDirectInMethod(call, method) &&
                    runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == ABSTRACT_BUTTON
            }
            if (labels.isNotEmpty()) {
                require(chain.memberMethods.none { it.nameAsString == "modporterButtonLabel" }) { "Button label helper name already declared" }
                actions += {
                    labels.forEach { call -> call.setScope(ThisExpr()); call.setName("modporterButtonLabel") }
                    chain.addMember(StaticJavaParser.parseMethodDeclaration("""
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
                        if (concreteParent) {
                            superCall.setName("extractContents")
                        } else {
                            expandDefaultButtonRender(superCall)
                        }
                    }
                }
            }
        }
        // Fail closed on any remaining 4-arg super.renderWidget(...) call whose receiver is a widget/button or unprovable.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "renderWidget" || call.arguments.size != 4 || call in handledWidgetSuperCalls) continue
            val superScope = call.scope.orElse(null) as? SuperExpr ?: continue
            val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (enclosingMethod != null) {
                when (val resolved = resolveSuperChain(enclosingMethod)) {
                    SuperChain.NotApplicable -> Unit
                    is SuperChain.Unproven -> throw IllegalArgumentException(
                        "Cannot prove widget/button hierarchy for $call: ${resolved.reason}"
                    )
                    is SuperChain.Proven -> {
                        val superNames = resolved.supers.map { it.qualifiedName }.toSet()
                        if (ABSTRACT_WIDGET in superNames || ABSTRACT_BUTTON in superNames) {
                            val match = classifySuperWidgetCall(call, resolved.supers, types)
                            if (match != SuperCallMatch.OTHER_OVERLOAD) {
                                if (superScope.typeName.isPresent) {
                                    throw IllegalArgumentException("Qualified super.renderWidget(...) call is not supported: $call")
                                }
                                throw IllegalArgumentException(
                                    "super.renderWidget(...) outside renderWidget override cannot be rewritten safely: $call"
                                )
                            }
                        }
                    }
                }
            } else if (superScope.typeName.isPresent) {
                throw IllegalArgumentException("Qualified super.renderWidget(...) call is not supported: $call")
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
