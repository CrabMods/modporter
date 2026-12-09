package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import java.util.Collections
import java.util.IdentityHashMap
import java.nio.file.Path

/** Bind legacy GUI scalar 1.21.1 callbacks to their 26.1.2 events. */
internal class Neo2612LegacyScreenInput(private val enabled: Boolean = true, private val project: Path? = null,
                                        private val mixins: Neo2612GeneratedMixins? = null) {
    private var carriesModifiers = false
    private val modifierHelper by lazy {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(requireNotNull(project))) {
            "Character modifier transport needs a mod id or Gradle project name"
        }
        "com.modporter.generated.$owner.v2612.client.input.LegacyCharacterModifiers"
    }
    internal data class Plan(
        val handlers: Set<MethodDeclaration>,
        val calls: Set<MethodCallExpr>,
        val actions: List<() -> Unit>
    )

    private enum class Input(
        val callback: String,
        val parameters: List<String>,
        val event: String,
        val accessors: List<String>,
        val ownerType: String = LISTENER,
        val isVoid: Boolean = false
    ) {
        CLICK("mouseClicked", MOUSE, "MouseButtonEvent", MOUSE_ACCESSORS),
        RELEASE("mouseReleased", MOUSE, "MouseButtonEvent", MOUSE_ACCESSORS),
        DRAG("mouseDragged", MOUSE + listOf("double", "double"), "MouseButtonEvent", MOUSE_ACCESSORS),
        KEY_DOWN("keyPressed", KEY, "KeyEvent", KEY_ACCESSORS),
        KEY_UP("keyReleased", KEY, "KeyEvent", KEY_ACCESSORS),
        CHARACTER("charTyped", listOf("char", "int"), "CharacterEvent", listOf("codepoint")),
        WIDGET_CLICK("onClick", listOf("double", "double"), "MouseButtonEvent", listOf("x", "y"), ABSTRACT_WIDGET, true),
        WIDGET_DRAG("onDrag", listOf("double", "double", "double", "double"), "MouseButtonEvent", listOf("x", "y"), ABSTRACT_WIDGET, true);

        val eventType get() = "net.minecraft.client.input.$event"
    }

    private data class Handler(
        val method: MethodDeclaration,
        val input: Input,
        val parameters: List<Parameter>,
        val eventName: String,
        val doubleClickName: String,
        val reassigned: Set<String>
    ) {
        fun forwards(arguments: List<Expression>, requested: Input): Boolean {
            if (input != requested) return false
            val leading = if (input == Input.CHARACTER) 2 else input.accessors.size
            return (0 until leading).all { index ->
                val name = parameters[index].nameAsString
                (arguments[index] as? NameExpr)?.nameAsString == name && name !in reassigned
            }
        }
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): Plan {
        if (!enabled || Neo2612LegacyAddresses.isAddressEditBox(unit) || Neo2612LegacyWrenchMenu.isWrenchMenu(unit)) {
            return Plan(emptySet(), emptySet(), emptyList())
        }
        val handlers = IdentityHashMap<MethodDeclaration, Handler>()
        val calls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        val characterModifiers = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        val zeroModifierLocals = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val syntheticModifierLocals = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val charCastUses = IdentityHashMap<Handler, List<NameExpr>>()
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val input = CALLBACKS[method.nameAsString] ?: continue
            if (method.body.isEmpty || method.parameters.map { it.typeAsString } != input.parameters) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (!belongsToListener(resolved, input)) continue
            val names = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
            val event = unusedName(names, "modporterInput")
            val doubleClick = unusedName(names, "modporterDoubleClick")
            val reassigned = method.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
                method.findAll(UnaryExpr::class.java).filter { it.operator in UPDATE }
                    .mapNotNull { (it.expression as? NameExpr)?.nameAsString }
            handlers[method] = Handler(method, input, method.parameters.toList(), event, doubleClick, reassigned)
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val input = CALLBACKS[call.nameAsString] ?: continue
            if (call.arguments.size != input.parameters.size) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!belongsToListener(resolved, input) || (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } != input.parameters) continue
            val handler = handlers[call.findAncestor(MethodDeclaration::class.java).orElse(null)]
            val forwards = handler?.forwards(call.arguments, input) == true
            if (input == Input.CHARACTER) {
                val modifier = call.getArgument(1)
                if (forwards) characterModifiers += modifier.asNameExpr()
                else {
                    require(modifier is IntegerLiteralExpr || modifier is NameExpr ||
                        modifier is com.github.javaparser.ast.expr.FieldAccessExpr) {
                        "Legacy character input has a modifier expression with potential side effects: $call"
                    }
                    if (modifier is NameExpr && handler?.input == Input.CHARACTER &&
                        modifier.nameAsString == handler.parameters[1].nameAsString) {
                        characterModifiers += modifier
                        syntheticModifierLocals += handler.method
                    }
                }
            }
            calls += call
            actions += {
                val old = call.arguments.toList()
                val event = if (forwards) NameExpr(requireNotNull(handler).eventName) else syntheticEvent(input, old)
                val replacement = NodeList<Expression>(event)
                if (input == Input.CLICK || input == Input.WIDGET_CLICK) replacement.add(
                    if (forwards) NameExpr(requireNotNull(handler).doubleClickName) else BooleanLiteralExpr(false)
                )
                if (input == Input.DRAG) old.drop(3).forEach { replacement.add(it.clone()) }
                else if (input == Input.WIDGET_DRAG) old.drop(2).forEach { replacement.add(it.clone()) }
                call.setArguments(replacement)
            }
        }

        for (handler in handlers.values) {
            val method = handler.method
            if (handler.input == Input.CHARACTER) {
                val modifierName = handler.parameters[1].nameAsString
                val extraUses = method.findAll(NameExpr::class.java)
                    .filter { it.nameAsString == modifierName && it !in characterModifiers }
                if (extraUses.isNotEmpty()) {
                    val forwardingOnly = extraUses.all { use ->
                        val call = use.parentNode.orElse(null) as? MethodCallExpr
                        call != null && call.nameAsString == "charTyped" && call.arguments.any { it === use }
                    }
                    require(forwardingOnly || extraUses.all(::rejectsShortcutModifiers)) {
                        "Legacy character handler reads a modifier outside native forwarding: ${method.declarationAsString}"
                    }
                    if (!forwardingOnly) carryModifiers()
                    zeroModifierLocals += method
                }
                if (handler.parameters[0].typeAsString == "char") {
                    val codePointName = handler.parameters[0].nameAsString
                    val castCandidates = method.findAll(NameExpr::class.java).filter { use ->
                        use.nameAsString == codePointName && needsCharCast(use, calls, types)
                    }
                    if (castCandidates.isNotEmpty()) {
                        charCastUses[handler] = castCandidates
                    }
                }
            }
            actions += {
                val modifier = if (carriesModifiers && (method in zeroModifierLocals || method in syntheticModifierLocals)) {
                    "$modifierHelper.modifiers(${handler.eventName})"
                } else if (method in zeroModifierLocals) "0" else null
                adaptHandler(handler, modifier, charCastUses[handler].orEmpty())
            }
        }
        if (Neo2612LegacyClipboard.isClipboardScreen(unit)) {
            actions += bindClipboardEditing(unit, handlers)
        }
        return Plan(handlers.keys, calls, actions)
    }

    /** Non-plain GLFW characters can stay outside the target callback when the legacy handler rejects these modifiers. */
    private fun rejectsShortcutModifiers(use: NameExpr): Boolean {
        val mask = use.parentNode.orElse(null) as? BinaryExpr ?: return false
        if (mask.operator != BinaryExpr.Operator.BINARY_AND || mask.left !== use) return false
        fun constants(expression: Expression): Set<String>? = when (expression) {
            is EnclosedExpr -> constants(expression.inner)
            is BinaryExpr -> if (expression.operator == BinaryExpr.Operator.BINARY_OR) {
                val left = constants(expression.left)
                val right = constants(expression.right)
                if (left != null && right != null) left + right else null
            } else null
            is FieldAccessExpr -> runCatching { expression.resolve().asField().declaringType().qualifiedName }
                .getOrNull()?.takeIf { it == "org.lwjgl.glfw.GLFW" }?.let { setOf(expression.nameAsString) }
            else -> null
        }
        if (constants(mask.right) != setOf("GLFW_MOD_CONTROL", "GLFW_MOD_SUPER", "GLFW_MOD_ALT")) return false
        var branch: com.github.javaparser.ast.Node = mask
        while (branch.parentNode.orElse(null) is EnclosedExpr) branch = branch.parentNode.orElseThrow()
        val comparison = branch.parentNode.orElse(null) as? BinaryExpr ?: return false
        if (comparison.operator != BinaryExpr.Operator.NOT_EQUALS || comparison.left !== branch ||
            (comparison.right as? IntegerLiteralExpr)?.asNumber()?.toInt() != 0) return false
        branch = comparison
        while (true) {
            val parent = branch.parentNode.orElse(null)
            if (parent !is EnclosedExpr && (parent !is BinaryExpr || parent.operator != BinaryExpr.Operator.OR)) break
            branch = parent
        }
        val condition = branch.parentNode.orElse(null) as? IfStmt ?: return false
        if (condition.condition !== branch) return false
        val body = condition.thenStmt
        val exit = if (body is BlockStmt) body.statements.singleOrNull() else body
        return ((exit as? ReturnStmt)?.expression?.orElse(null) as? BooleanLiteralExpr)?.value == false
    }

    private fun carryModifiers() {
        if (carriesModifiers) return
        requireNotNull(mixins) { "Character modifiers need the pinned client keyboard hook" }.register(requireNotNull(project),
            Neo2612GeneratedMixins.Mixin("LegacyCharacterModifiersMixin", modifierTemplate("LegacyCharacterModifiersMixin")
                .replace("@HELPER@", modifierHelper), "net.minecraft.client.KeyboardHandler", "net/minecraft/client/KeyboardHandler.java",
                "5651ab3c5a0405318dea5daea3e86a45ac0116abc27a14a0ed11216fba2b1185",
                side = Neo2612GeneratedMixins.Side.CLIENT, family = "legacy character modifiers"))
        carriesModifiers = true
    }

    fun generated(): Map<Path, String> = if (!carriesModifiers) emptyMap() else mapOf(
        requireNotNull(project).resolve("src/main/java/${modifierHelper.replace('.', '/')}.java") to
            modifierTemplate("LegacyCharacterModifiers").replace("@PACKAGE@", modifierHelper.substringBeforeLast('.')))

    private fun modifierTemplate(name: String) =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }

    private fun bindClipboardEditing(unit: CompilationUnit, handlers: Map<MethodDeclaration, Handler>): () -> Unit {
        val screen = unit.primaryType.orElseThrow()
        val entry = screen.getMethodsByName("keyPressed").single()
        val handler = handlers.getValue(entry)
        val editor = screen.getMethodsByName("keyPressedWhileEditing").single()
        val dispatch = entry.findAll(MethodCallExpr::class.java).single { it.nameAsString == editor.nameAsString }
        require(editor.isPrivate && editor.parameters.map { it.typeAsString } == KEY && handler.forwards(dispatch.arguments, Input.KEY_DOWN))
        val code = editor.getParameter(0).nameAsString
        val redundant = editor.parameters.drop(1).map { it.nameAsString }.toSet()
        require(editor.findAll(NameExpr::class.java).none { it.nameAsString in redundant })
        val methods = setOf("isSelectAll", "isCopy", "isPaste", "isCut")
        val shortcuts = editor.findAll(MethodCallExpr::class.java).filter { it.nameAsString in methods }
        require(shortcuts.size == 4 && shortcuts.map { it.nameAsString }.toSet() == methods && shortcuts.all { shortcut ->
            shortcut.arguments.map(Any::toString) == listOf(code) &&
                shortcut.resolve().declaringType().qualifiedName == "net.minecraft.client.gui.screens.Screen"
        }) { "Legacy clipboard shortcuts no longer use the source Screen key tests" }
        val event = unusedName(editor.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }, "modporterKey")
        return {
            dispatch.setArguments(NodeList<Expression>(NameExpr(handler.eventName)))
            editor.setParameters(NodeList(StaticJavaParser.parseParameter("${Input.KEY_DOWN.eventType} $event")))
            editor.body.orElseThrow().addStatement(0, StaticJavaParser.parseStatement("int $code = $event.key();"))
            for (shortcut in shortcuts) {
                shortcut.setScope(NameExpr(event))
                shortcut.arguments.clear()
            }
            val locals = entry.body.orElseThrow().statements
            val oldParams = handler.parameters.drop(1)
            val oldNames = oldParams.map { it.nameAsString }.toSet()
            check(entry.findAll(NameExpr::class.java).none { it.nameAsString in oldNames })
            val oldForwarders = oldParams.zip(Input.KEY_DOWN.accessors.drop(1)).map { (param, accessor) ->
                "int ${param.nameAsString} = ${handler.eventName}.$accessor();"
            }
            val obsolete = locals.filter { it.toString() in oldForwarders }
            check(obsolete.size == oldForwarders.size)
            obsolete.forEach { check(it.remove()) }
        }
    }

    private fun needsCharCast(
        use: NameExpr,
        convertedCalls: Set<MethodCallExpr>,
        types: TypeSolver
    ): Boolean {
        return when (val parent = use.parentNode.orElse(null)) {
            is MethodCallExpr -> {
                if (parent in convertedCalls) return false
                val idx = parent.arguments.indexOfFirst { it === use }
                if (idx < 0) return false
                val resolved = runCatching { Neo2612Resolution.method(parent, types) }.getOrNull()
                if (resolved != null) {
                    val owner = resolved.declaringType().qualifiedName
                    if (owner == "java.lang.Character" && resolved.name in CHAR_OR_CODEPOINT_METHODS) return false
                    resolved.getParam(idx).type.describe() == "char"
                } else {
                    parent.nameAsString == "charTyped" && parent.arguments.size == 2 && idx == 0
                }
            }
            is AssignExpr -> {
                parent.value === use &&
                    runCatching { Neo2612Resolution.type(parent.target, types).describe() }.getOrNull() == "char"
            }
            is VariableDeclarator -> {
                parent.initializer.orElse(null) === use && parent.typeAsString == "char"
            }
            else -> false
        }
    }

    private fun adaptHandler(
        handler: Handler,
        modifier: String? = null,
        charCasts: List<NameExpr> = emptyList()
    ) {
        val input = handler.input
        val method = handler.method
        for (use in charCasts) {
            if (use.findAncestor(MethodDeclaration::class.java).orElse(null) === method) {
                use.replace(CastExpr(com.github.javaparser.ast.type.PrimitiveType.charType(), use.clone()))
            }
        }
        val parameters = NodeList(StaticJavaParser.parseParameter("${input.eventType} ${handler.eventName}"))
        if (input == Input.CLICK || input == Input.WIDGET_CLICK) parameters.add(StaticJavaParser.parseParameter("boolean ${handler.doubleClickName}"))
        if (input == Input.DRAG) handler.parameters.drop(3).forEach { parameters.add(it.clone()) }
        else if (input == Input.WIDGET_DRAG) handler.parameters.drop(2).forEach { parameters.add(it.clone()) }
        method.setParameters(parameters)
        val body = method.body.orElseThrow()
        if (input == Input.CHARACTER && modifier != null) {
            body.addStatement(0, StaticJavaParser.parseStatement("int ${handler.parameters[1].nameAsString} = $modifier;"))
        }
        for ((index, accessor) in input.accessors.withIndex().reversed()) {
            val old = handler.parameters[index]
            val type = if (input == Input.CHARACTER) "int" else old.typeAsString
            body.addStatement(0, StaticJavaParser.parseStatement("$type ${old.nameAsString} = ${handler.eventName}.$accessor();"))
        }
    }

    private fun syntheticEvent(input: Input, old: List<Expression>): Expression {
        if (input == Input.CHARACTER && carriesModifiers) {
            return MethodCallExpr(StaticJavaParser.parseExpression(modifierHelper), "event",
                NodeList(old[0].clone(), old[1].clone()))
        }
        val arguments = when (input) {
            Input.CLICK, Input.RELEASE, Input.DRAG -> listOf(old[0].clone(), old[1].clone(),
                newEvent("net.minecraft.client.input.MouseButtonInfo", listOf(old[2].clone(), IntegerLiteralExpr("0"))))
            Input.WIDGET_CLICK, Input.WIDGET_DRAG -> listOf(old[0].clone(), old[1].clone(),
                newEvent("net.minecraft.client.input.MouseButtonInfo", listOf(IntegerLiteralExpr("0"), IntegerLiteralExpr("0"))))
            Input.CHARACTER -> listOf(old[0].clone())
            else -> old.map { it.clone() }
        }
        return newEvent(input.eventType, arguments)
    }

    private fun belongsToListener(method: ResolvedMethodDeclaration, input: Input): Boolean {
        if (method.isStatic) return false
        val returnMatches = if (input.isVoid) method.returnType.isVoid else method.returnType.describe() == "boolean"
        if (!returnMatches) return false
        val owner = method.declaringType()
        return owner.qualifiedName == input.ownerType || runCatching { owner.allAncestors.any { it.qualifiedName == input.ownerType } }.getOrDefault(false)
    }

    private fun newEvent(type: String, arguments: List<Expression>) =
        ObjectCreationExpr().setType(StaticJavaParser.parseClassOrInterfaceType(type)).setArguments(NodeList(arguments))

    private fun unusedName(names: MutableSet<String>, base: String): String {
        var candidate = base
        while (!names.add(candidate)) candidate += "_"
        return candidate
    }

    private companion object {
        const val LISTENER = "net.minecraft.client.gui.components.events.GuiEventListener"
        const val ABSTRACT_WIDGET = "net.minecraft.client.gui.components.AbstractWidget"
        private val CHAR_OR_CODEPOINT_METHODS = setOf(
            "toString", "isDigit", "isLetter", "isLetterOrDigit", "isWhitespace", "isSpaceChar",
            "isUpperCase", "isLowerCase", "toLowerCase", "toUpperCase", "isAlphabetic", "isIdeographic", "getType"
        )
        val MOUSE = listOf("double", "double", "int")
        val MOUSE_ACCESSORS = listOf("x", "y", "button")
        val KEY = listOf("int", "int", "int")
        val KEY_ACCESSORS = listOf("key", "scancode", "modifiers")
        val CALLBACKS = Input.entries.associateBy { it.callback }
        val UPDATE = setOf(UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT,
            UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT)
    }
}
