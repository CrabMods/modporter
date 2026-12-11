package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.modporter.core.pipeline.ReportNote
import java.util.Collections
import java.util.IdentityHashMap
import java.nio.file.Path

/** Bind legacy GUI scalar 1.21.1 callbacks to their 26.1.2 events. */
internal class Neo2612LegacyScreenInput(private val enabled: Boolean = true, private val project: Path? = null,
                                        private val mixins: Neo2612GeneratedMixins? = null) {
    private var carriesModifiers = false
    private var needsCharacterHelper = false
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
        val characterEventName: String,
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

    fun plan(unit: CompilationUnit, types: TypeSolver, onCharacterMatch: (Node) -> Unit = {}): Plan {
        if (!enabled || Neo2612LegacyAddresses.isAddressEditBox(unit) || Neo2612LegacyWrenchMenu.isWrenchMenu(unit)) {
            return Plan(emptySet(), emptySet(), emptyList())
        }
        val handlers = IdentityHashMap<MethodDeclaration, Handler>()
        val calls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        val characterModifiers = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        val modifierLocals = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val input = CALLBACKS[method.nameAsString] ?: continue
            if (method.body.isEmpty || method.parameters.map { it.typeAsString } != input.parameters) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (!belongsToListener(resolved, input)) continue
            if (input == Input.CHARACTER) onCharacterMatch(method)
            val names = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
            val event = unusedName(names, "modporterInput")
            val doubleClick = unusedName(names, "modporterDoubleClick")
            val characterEvent = unusedName(names, "modporterCharacterEvent")
            val reassigned = method.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
                method.findAll(UnaryExpr::class.java).filter { it.operator in UPDATE }
                    .mapNotNull { (it.expression as? NameExpr)?.nameAsString }
            handlers[method] = Handler(method, input, method.parameters.toList(), event, doubleClick, characterEvent, reassigned)
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val input = CALLBACKS[call.nameAsString] ?: continue
            if (call.arguments.size != input.parameters.size) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!belongsToListener(resolved, input) || (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } != input.parameters) continue
            val handler = handlers[call.findAncestor(MethodDeclaration::class.java).orElse(null)]
            val forwards = handler?.forwards(call.arguments, input) == true
            if (input == Input.CHARACTER) {
                onCharacterMatch(call)
                val modifier = call.getArgument(1)
                if (forwards) characterModifiers += modifier.asNameExpr()
                else {
                    // The synthetic event retains every argument and evaluates them in source order.
                    needsCharacterHelper = true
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
                needsCharacterHelper = true
                val modifierName = handler.parameters[1].nameAsString
                if (method.findAll(NameExpr::class.java).any { it.nameAsString == modifierName && it !in characterModifiers }) {
                    carryModifiers()
                    modifierLocals += method
                }
            }
            actions += {
                val modifier = if (method in modifierLocals) {
                    "$modifierHelper.modifiers(${handler.eventName})"
                } else null
                adaptHandler(handler, modifier)
            }
        }
        if (Neo2612LegacyClipboard.isClipboardScreen(unit)) {
            actions += bindClipboardEditing(unit, handlers)
        }
        return Plan(handlers.keys, calls, actions)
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

    fun generated(): Map<Path, String> = if (!needsCharacterHelper) emptyMap() else mapOf(
        requireNotNull(project).resolve("src/main/java/${modifierHelper.replace('.', '/')}.java") to
            modifierTemplate("LegacyCharacterModifiers").replace("@PACKAGE@", modifierHelper.substringBeforeLast('.')))

    fun notes(): List<ReportNote> = if (carriesModifiers) listOf(ReportNote(
        "Runtime Fallbacks", "`$CHARACTER_RULE_ID` delivers captured or explicit flags and uses a zero modifier mask " +
            "for characters that arrive without a modifier payload."
    )) else emptyList()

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

    private fun adaptHandler(handler: Handler, modifier: String?) {
        val input = handler.input
        val method = handler.method
        val eventParameter = if (input == Input.CHARACTER) handler.characterEventName else handler.eventName
        val parameters = NodeList(StaticJavaParser.parseParameter("${input.eventType} $eventParameter"))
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
            val value = "${handler.eventName}.$accessor()"
            val expression = if (input == Input.CHARACTER) "(char) $value" else value
            body.addStatement(0, StaticJavaParser.parseStatement("${old.typeAsString} ${old.nameAsString} = $expression;"))
        }
        if (input == Input.CHARACTER) {
            val wrapper = StaticJavaParser.parseBlock("""
                { return $modifierHelper.dispatch(${handler.characterEventName}, ${handler.eventName} -> {}); }
            """.trimIndent())
            method.setBody(wrapper)
            wrapper.findFirst(LambdaExpr::class.java).orElseThrow().setBody(body)
        }
    }

    private fun syntheticEvent(input: Input, old: List<Expression>): Expression {
        if (input == Input.CHARACTER) {
            return MethodCallExpr(StaticJavaParser.parseExpression(modifierHelper), "event",
                NodeList(old[0].clone(), old[1].clone()))
        }
        val arguments = when (input) {
            Input.CLICK, Input.RELEASE, Input.DRAG -> listOf(old[0].clone(), old[1].clone(),
                newEvent("net.minecraft.client.input.MouseButtonInfo", listOf(old[2].clone(), IntegerLiteralExpr("0"))))
            Input.WIDGET_CLICK, Input.WIDGET_DRAG -> listOf(old[0].clone(), old[1].clone(),
                newEvent("net.minecraft.client.input.MouseButtonInfo", listOf(IntegerLiteralExpr("0"), IntegerLiteralExpr("0"))))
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

    companion object {
        const val CHARACTER_RULE_ID = "neo2612-legacy-character-input"
        fun isTransportedCharacterInput(node: Node, unit: CompilationUnit): Boolean =
            node.findCompilationUnit().orElse(null) === unit && when (node) {
                is MethodDeclaration -> node.parameters.singleOrNull()?.typeAsString == Input.CHARACTER.eventType
                is MethodCallExpr -> node.arguments.size == 1
                else -> false
            }

        private const val LISTENER = "net.minecraft.client.gui.components.events.GuiEventListener"
        private const val ABSTRACT_WIDGET = "net.minecraft.client.gui.components.AbstractWidget"
        private val MOUSE = listOf("double", "double", "int")
        private val MOUSE_ACCESSORS = listOf("x", "y", "button")
        private val KEY = listOf("int", "int", "int")
        private val KEY_ACCESSORS = listOf("key", "scancode", "modifiers")
        private val CALLBACKS = Input.entries.associateBy { it.callback }
        private val UPDATE = setOf(UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT,
            UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT)
    }
}
