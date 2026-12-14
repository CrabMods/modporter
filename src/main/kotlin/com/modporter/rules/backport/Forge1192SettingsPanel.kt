package com.modporter.rules.backport

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter

/** ConfigScreenFactory owns construction. Keep the caller's label, onPress,
 * persistence, close handler and draw order. Neither a tooltip nor an arbitrary
 * child fixes up safely by replacing the Button constructor. */
internal object Forge1192SettingsPanel {
    const val ID = "forge1192-settings-button-panel"
    private const val FACTORY = "net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory"
    private const val CONTEXT = "net.minecraftforge.fml.ModLoadingContext"
    private const val COMMON = "net.minecraft.network.chat.CommonComponents"
    private const val BUTTON = "net.minecraft.client.gui.components.Button"
    private const val GAME = "net.minecraft.client.Minecraft"
    private const val GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
    private const val GUI = "net.minecraft.client.gui.GuiComponent"
    val owners = Forge1192ButtonPanel.owners + setOf(FACTORY, CONTEXT, COMMON, GRAPHICS, SCREEN, COMPONENT,
        POSE, GUI, "java.lang.FunctionalInterface", "java.lang.String", "net.minecraft.client.gui.components.AbstractWidget",
        "net.minecraft.client.gui.components.AbstractButton")
    private val reserved = owners.map { it.substringAfterLast('.') }.toSet() + setOf("net", "com", "java",
        "width", "height", "title", "font", "minecraft", "ModPortButton", "ModPortLayout", "Tile", "modporterButton")
    private val nativeMethods = setOf("render", "renderWithTooltip", "renderBackground", "addRenderableWidget",
        "setFocused", "getFocused", "keyPressed", "children", "hasShiftDown", "init", "onClose", "modporterButton")
    private val arithmetic = setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS,
        BinaryExpr.Operator.MULTIPLY, BinaryExpr.Operator.DIVIDE)
    data class Plan(val source: String, val owner: String, val factory: String, val takesContext: Boolean)
    private data class Edit(val node: Node, val text: String)
    private fun Node.raw() = tokenRange.orElseThrow().toString()
    private fun Expression.name(id: String) = this is NameExpr && nameAsString == id
    private fun Expression.call(n: String, size: Int): MethodCallExpr? =
        (this as? MethodCallExpr)?.takeIf { it.nameAsString == n && !it.typeArguments.isPresent && it.arguments.size == size }
    private fun Expression.direct(n: String, size: Int) = call(n, size)?.takeIf { !it.scope.isPresent }
    private fun MethodDeclaration.statements() = body.orElse(null)?.statements.orEmpty()
    private fun Expression.literalLabel(): Boolean {
        val call = this as? MethodCallExpr ?: return false
        return call.nameAsString in setOf("literal", "translatable") && call.scope.orElse(null)?.name("Component") == true &&
            call.arguments.singleOrNull() is StringLiteralExpr && !call.typeArguments.isPresent
    }
    private fun Expression.coord(): Boolean = when (this) {
        is IntegerLiteralExpr -> true
        is NameExpr -> nameAsString in setOf("width", "height")
        is BinaryExpr -> operator in arithmetic && left.coord() && right.coord()
        is UnaryExpr -> operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) && expression.coord()
        is EnclosedExpr -> inner.coord()
        else -> false
    }
    private fun MethodDeclaration.overrideVoid(parameters: List<String> = emptyList()) =
        !isStatic && type.isVoidType && annotations.singleOrNull()?.nameAsString == "Override" &&
            this.parameters.map { it.typeAsString } == parameters && !isAbstract && !isNative

    // Only an already supplied Forge context. Do not acquire one, synthesize
    // constructor injection or move a registration into a different phase.
    private fun MethodDeclaration.contextName(): String? {
        val arg = parameters.singleOrNull() ?: return null
        if (!isStatic || !isPublic || !type.isVoidType || typeParameters.isNotEmpty() ||
            annotations.isNotEmpty() || receiverParameter.isPresent || arg.isVarArgs ||
            arg.annotations.isNotEmpty() || arg.nameAsString in reserved) return null
        if (arg.type.toString() != CONTEXT) {
            // A declaration in scope can hide even an exact single-type import.
            // Check the factory and each forwarding unit independently.
            val simple = CONTEXT.substringAfterLast('.')
            if (arg.type.toString() != simple) return null
            val unit = findCompilationUnit().orElse(null) ?: return null
            val decl = unit.imports.singleOrNull { it.name.identifier == simple } ?: return null
            if (decl.isStatic || decl.isAsterisk || decl.nameAsString != CONTEXT ||
                unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simple } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString == simple }) return null
        }
        return arg.nameAsString
    }

    private fun factory(method: MethodDeclaration, type: String): Boolean {
        if (!method.isPublic || !method.isStatic || !method.type.isVoidType ||
            method.annotations.isNotEmpty() || method.nameAsString in nativeMethods) return false
        val expr = (method.statements().singleOrNull() as? ExpressionStmt)?.expression ?: return false
        val register = expr.call("registerExtensionPoint", 2) ?: return false
        val receiver = register.scope.orElse(null) ?: return false
        if (method.parameters.isEmpty()) {
            val get = receiver.call("get", 0) ?: return false
            if (get.scope.orElse(null)?.toString() != CONTEXT) return false
        } else {
            val context = method.contextName() ?: return false
            if (context == type || !receiver.name(context)) return false
        }
        if ((register.arguments[0] as? ClassExpr)?.typeAsString != FACTORY) return false
        val provider = register.arguments[1] as? LambdaExpr ?: return false
        val install = provider.expressionBody.orElse(null) as? ObjectCreationExpr ?: return false
        val ref = install.arguments.singleOrNull() as? MethodReferenceExpr ?: return false
        return provider.parameters.isEmpty() && install.typeAsString == FACTORY &&
            !install.anonymousClassBody.isPresent && !install.scope.isPresent && !install.typeArguments.isPresent &&
            ref.identifier == "new" && ref.scope.toString() == type && !ref.typeArguments.isPresent
    }

    private fun caption(method: MethodDeclaration): Boolean {
        if (!method.isPrivate || !method.isStatic || method.typeAsString != "Component" ||
            method.annotations.isNotEmpty() || method.nameAsString in nativeMethods ||
            method.parameters.map { it.typeAsString } != listOf("String", "boolean")) return false
        val expr = (method.statements().singleOrNull() as? ReturnStmt)?.expression?.orElse(null) ?: return false
        val translatable = expr.call("translatable", 2) ?: return false
        val key = translatable.arguments[0] as? BinaryExpr ?: return false
        val state = translatable.arguments[1] as? ConditionalExpr ?: return false
        val options = setOf("CommonComponents.OPTION_ON", "CommonComponents.OPTION_OFF")
        return translatable.scope.orElse(null)?.name("Component") == true && key.operator == BinaryExpr.Operator.PLUS &&
            key.left is StringLiteralExpr && key.right.name(method.parameters[0].nameAsString) &&
            state.condition.name(method.parameters[1].nameAsString) && state.thenExpr.toString() in options &&
            state.elseExpr.toString() in options
    }

    /** An imported setting read may be re-evaluated by its own action. Never
     * substitute the first result, move the action or evaluate its initializer. */
    private fun value(expr: Expression, imports: Set<String>): Boolean {
        val field = expr as? FieldAccessExpr ?: return false
        val owner = field.scope as? NameExpr ?: return false
        return owner.nameAsString in imports && owner.nameAsString !in reserved
    }

    private fun label(expr: Expression, helper: String?, imports: Set<String>): Boolean {
        if (expr.literalLabel() || expr.toString() in setOf("CommonComponents.GUI_DONE", "CommonComponents.GUI_CANCEL"))
            return true
        val format = expr.direct(helper ?: return false, 2) ?: return false
        val read = format.arguments[1].call("get", 0) ?: return false
        return format.arguments[0] is StringLiteralExpr && value(read.scope.orElse(null) ?: return false, imports)
    }

    private fun press(action: LambdaExpr, helper: String?, imports: Set<String>): Boolean {
        val widget = action.parameters.singleOrNull() ?: return false
        if (!widget.type.isUnknownType || widget.nameAsString in imports || widget.nameAsString in reserved) return false
        val expression = action.expressionBody.orElse(null)
        if (expression != null) {
            if (expression.direct("onClose", 0) != null) return true
            // Same imported-field save as in the block below. Keep the lambda
            // intact so the field is read on press, not during widget creation.
            val save = expression.call("save", 0) ?: return false
            return value(save.scope.orElse(null) ?: return false, imports)
        }
        val body = action.body as? BlockStmt ?: return false
        if (body.statements.isEmpty()) return false
        for (stmt in body.statements) {
            val expr = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
            if (expr.typeArguments.isPresent) return false
            if (expr.direct("onClose", 0) != null) continue
            val target = expr.scope.orElse(null) ?: return false
            when {
                target.name(widget.nameAsString) -> {
                    if (expr.call("setMessage", 1) == null || !label(expr.arguments[0], helper, imports)) return false
                }
                value(target, imports) -> {
                    if (expr.call("save", 0) != null) continue
                    val toggle = expr.call("set", 1)?.arguments?.singleOrNull() as? UnaryExpr ?: return false
                    val get = toggle.expression.call("get", 0) ?: return false
                    if (toggle.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT ||
                        get.scope.orElse(null)?.toString() != target.toString()) return false
                }
                else -> return false
            }
        }
        return true
    }

    private fun widget(stmt: ExpressionStmt, helper: String?, imports: Set<String>): Edit? {
        val add = stmt.expression.direct("addRenderableWidget", 1) ?: return null
        val build = add.arguments[0].call("build", 0) ?: return null
        val bounds = build.scope.orElse(null)?.call("bounds", 4) ?: return null
        val builder = bounds.scope.orElse(null)?.call("builder", 2) ?: return null
        val args = bounds.arguments
        if (builder.scope.orElse(null)?.name("Button") != true || !args[0].coord() || !args[1].coord()) return null
        val width = (args[2] as? IntegerLiteralExpr)?.value?.toIntOrNull() ?: return null
        if (width !in 40..520 || width.toString() != args[2].raw() || args[3].raw() != "20") return null
        val action = builder.arguments[1] as? LambdaExpr ?: return null
        if (!label(builder.arguments[0], helper, imports) || !press(action, helper, imports)) return null
        val sequence = builder.arguments + args
        val comments = build.tokenRange.orElseThrow().filter { it.category.isComment }
        if (comments != sequence.flatMap { it.tokenRange.orElseThrow().filter { token -> token.category.isComment } }) return null
        return Edit(build, "modporterButton(" + sequence.joinToString(", ") { it.raw() } + ")")
    }

    fun inspect(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, body: String): Plan? {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val imports = unit.imports.associate { it.name.identifier to it.nameAsString }
        if (!type.isPublic || !type.isFinal || type.isInterface || type.isAbstract || type.typeParameters.isNotEmpty() ||
            unit.types.singleOrNull() !== type || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            type.annotations.isNotEmpty() || type.implementedTypes.isNotEmpty() || type.nameAsString in reserved ||
            type.extendedTypes.singleOrNull()?.asString() != "Screen" || type.members.size != type.methods.size + 2 ||
            imports.size != unit.imports.size || unit.imports.any { it.isAsterisk || it.isStatic } ||
            !imports.values.containsAll(setOf(GRAPHICS, SCREEN, COMPONENT, BUTTON)) ||
            imports.any { (id, name) -> id in reserved && name !in setOf(GRAPHICS, SCREEN, COMPONENT, BUTTON, COMMON, CONTEXT) } ||
            unit.findAll(TypeParameter::class.java).isNotEmpty() || unit.findAll(Parameter::class.java).any {
                it.nameAsString in reserved || it.nameAsString in imports || it.isVarArgs || it.annotations.isNotEmpty()
            } || unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "GuiGraphics" } != 1 ||
            unit.findAll(SimpleName::class.java).any { it.identifier.startsWith("modporter") } ||
            type.methods.any { it.thrownExceptions.isNotEmpty() || it.isNative || it.isAbstract || it.isSynchronized } ||
            type.methods.map { it.nameAsString }.toSet().size != type.methods.size ||
            "\\u" in body || body.any(Character::isIdentifierIgnorable)) return null
        if (unit.findAll(NameExpr::class.java).any { it.nameAsString == "CommonComponents" } &&
            imports["CommonComponents"] != COMMON) return null
        val parent = type.fields.singleOrNull() ?: return null
        val field = parent.variables.singleOrNull() ?: return null
        val ctor = type.constructors.singleOrNull() ?: return null
        val param = ctor.parameters.singleOrNull() ?: return null
        val sequence = ctor.body.statements
        if (!parent.isPrivate || !parent.isFinal || parent.isStatic || field.initializer.isPresent ||
            field.typeAsString != "Screen" || field.nameAsString in reserved || field.nameAsString in imports ||
            !ctor.isPublic || param.typeAsString != "Screen" || sequence.size != 2 ||
            ctor.annotations.isNotEmpty() || ctor.thrownExceptions.isNotEmpty()) return null
        val superCall = sequence[0] as? ExplicitConstructorInvocationStmt ?: return null
        val assign = (sequence[1] as? ExpressionStmt)?.expression as? AssignExpr ?: return null
        if (superCall.isThis || superCall.typeArguments.isPresent || superCall.expression.isPresent ||
            superCall.arguments.singleOrNull()?.literalLabel() != true || assign.operator != AssignExpr.Operator.ASSIGN ||
            assign.target.toString() != "this." + field.nameAsString || !assign.value.name(param.nameAsString)) return null
        val init = type.getMethodsByName("init").singleOrNull() ?: return null
        val close = type.getMethodsByName("onClose").singleOrNull() ?: return null
        val render = type.getMethodsByName("render").singleOrNull() ?: return null
        val register = type.methods.singleOrNull { factory(it, type.nameAsString) } ?: return null
        // Do not admit a new import on the legacy getter or on an unrelated method.
        if (CONTEXT in imports.values &&
            register.parameters.singleOrNull()?.typeAsString != CONTEXT.substringAfterLast('.')) return null
        val extra = type.methods.filterNot { it === init || it === close || it === render || it === register }
        if (extra.size > 1 || !extra.all(::caption)) return null
        val helper = extra.singleOrNull()?.nameAsString
        if (!init.isProtected || !init.overrideVoid() || !close.isPublic || !close.overrideVoid() ||
            !render.isPublic || !render.overrideVoid(listOf("GuiGraphics", "int", "int", "float"))) return null
        val leave = (close.statements().singleOrNull() as? ExpressionStmt)?.expression?.call("setScreen", 1) ?: return null
        if (leave.scope.orElse(null)?.name("minecraft") != true || !leave.arguments[0].name(field.nameAsString)) return null
        val newline = if ("\r\n" in body) "\r\n" else "\n"
        val changes = mutableListOf<Edit>()
        changes += Edit(unit.imports.single { it.nameAsString == GRAPHICS }.name, "$POSE;${newline}import $GAME")
        if (init.statements().isEmpty()) return null
        for (stmt in init.statements()) changes += widget(stmt as? ExpressionStmt ?: return null, helper, imports.keys) ?: return null
        val graphics = render.parameters[0]
        val args = render.parameters.map { it.nameAsString }
        if (args.toSet().size != 4) return null
        val statements = render.statements()
        if (statements.size < 3) return null
        val background = (statements[0] as? ExpressionStmt)?.expression?.direct("renderBackground", 1) ?: return null
        val widgets = (statements[1] as? ExpressionStmt)?.expression?.call("render", 4) ?: return null
        val base = widgets.scope.orElse(null) as? SuperExpr ?: return null
        if (!background.arguments[0].name(args[0]) || base.typeName.isPresent ||
            widgets.arguments.indices.any { !widgets.arguments[it].name(args[it]) }) return null
        changes += Edit(graphics.type, "PoseStack")
        for (stmt in statements.drop(2)) {
            val draw = (stmt as? ExpressionStmt)?.expression?.call("drawCenteredString", 5) ?: return null
            val receiver = draw.scope.orElse(null) as? NameExpr ?: return null
            val parts = draw.arguments
            if (!receiver.name(args[0]) || !parts[0].name("font") ||
                !(parts[1].name("title") || parts[1].literalLabel()) || !parts.drop(2).all { it.coord() }) return null
            changes += Edit(receiver, GUI)
            changes += Edit(parts[0], "${args[0]}, font")
        }
        val code = Forge1192ButtonPanelBridge.plain.prependIndent("    ").trimStart().replace("\n", newline)
        changes += Edit(render.annotations.single(), code + newline + newline + "    " + render.annotations.single().raw())
        val lines = listOf(0) + body.indices.filter { body[it] == '\n' }.map { it + 1 }
        var limit = body.length
        val out = StringBuilder(body)
        for ((node, text) in changes.sortedByDescending { it.node.begin.orElseThrow() }) {
            val range = node.range.orElse(null) ?: return null
            val start = (lines.getOrNull(range.begin.line - 1) ?: return null) + range.begin.column - 1
            val end = (lines.getOrNull(range.end.line - 1) ?: return null) + range.end.column
            if (start !in 0 until end || end > limit || body.substring(start, end) != node.raw()) return null
            out.replace(start, end, text)
            limit = start
        }
        return Plan(out.toString(), "$pkg.${type.nameAsString}", register.nameAsString, register.parameters.isNotEmpty())
    }

    private val virtual = setOf("Screen", "Button", "AbstractWidget", "AbstractButton", "GuiGraphics",
        "GuiComponent", "Renderable", "GuiEventListener", "ContainerEventHandler", "AbstractContainerEventHandler",
        "ConfigScreenFactory", "ConfigScreenHandler", "Minecraft")

    // Keep the value and its use together: no intermediate lookup, alias,
    // nested capture or previous statement that could rebind the parameter.
    private fun forwardsContext(unit: CompilationUnit, call: MethodCallExpr, first: String): Boolean {
        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
        val method = block.parentNode.orElse(null) as? MethodDeclaration ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (unit.types.singleOrNull() !== owner || owner.isInterface || owner.typeParameters.isNotEmpty() ||
            owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf(first, "net") } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "net" } ||
            method.body.orElse(null) !== block || block.statements.singleOrNull() !== stmt || stmt.expression !== call)
            return false
        val context = method.contextName() ?: return false
        return call.arguments.singleOrNull()?.name(context) == true
    }

    /** No subclass exposure, no inferred rendering of our changed callback, and
     * no project declaration or selector that could take over the native widget.
     * An unrelated mixin needs a resolved, literal target, never a string alias. */
    fun acceptsPeer(unit: CompilationUnit, plans: Collection<Plan>, witnessed: MutableSet<String>?): Boolean {
        val classes = plans.map { it.owner.substringAfterLast('.') }.toSet()
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in classes || it.nameAsString in virtual })
            return false
        for (annotation in unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "Mixin" }) {
            val target = when (annotation) {
                is SingleMemberAnnotationExpr -> annotation.memberValue
                is NormalAnnotationExpr -> {
                    if (annotation.pairs.any { it.nameAsString !in setOf("value", "remap", "priority") }) return false
                    annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
                }
                else -> null
            } as? ClassExpr ?: return false
            if (target.typeAsString.substringAfterLast('.') in virtual + classes) return false
        }
        val mentions = unit.findAll(SimpleName::class.java).filter { it.identifier in classes }
        val imports = unit.imports.filter { it.name.identifier in classes }
        // A single imported type can be used as a call receiver only.
        // Checking every SimpleName below also rejects a field or parameter
        // that would make the same spelling denote an instance instead.
        val imported = if (imports.isEmpty()) null else {
            val decl = imports.singleOrNull() ?: return false
            if (decl.isStatic || decl.isAsterisk || mentions.isEmpty()) return false
            plans.singleOrNull { it.takesContext && it.owner == decl.nameAsString } ?: return false
        }
        // An explicit static import stores a Name chain, not a SimpleName
        // owner. A different peer may still call that factory unqualified.
        for (decl in unit.imports) {
            if (!decl.isStatic || decl.isAsterisk) continue
            val method = decl.name.identifier
            if (plans.none { it.takesContext && it.factory == method && decl.nameAsString == it.owner + "." + method })
                continue
            if (unit.findAll(MethodCallExpr::class.java).any { !it.scope.isPresent && it.nameAsString == method })
                return false
        }
        for (token in mentions) {
            val owner = token.parentNode.orElse(null) as? Expression ?: return false
            val call = owner.parentNode.orElse(null) as? MethodCallExpr ?: return false
            val plan = if (imported == null) {
                if (owner !is FieldAccessExpr) return false
                plans.singleOrNull { it.owner == owner.toString() } ?: return false
            } else {
                if (owner !is NameExpr || owner.nameAsString != imported.owner.substringAfterLast('.')) return false
                imported
            }
            val first = plan.owner.substringBefore('.')
            if (call.scope.orElse(null) !== owner || call.nameAsString != plan.factory ||
                call.typeArguments.isPresent || call.parentNode.orElse(null) !is ExpressionStmt ||
                unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == first } ||
                unit.findAll(Parameter::class.java).any { it.nameAsString == first } ||
                unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first }) return false
            if (plan.takesContext) {
                if (!forwardsContext(unit, call, first)) return false
                witnessed?.add(plan.owner)
            } else if (call.arguments.isNotEmpty()) return false
        }
        return unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "render" || it.identifier == "renderWithTooltip" } &&
            unit.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf("render", "renderWithTooltip") && it.arguments.size == 4 }
    }
}
