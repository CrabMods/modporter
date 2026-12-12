package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.*
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** A closed action row, not a package-wide Button or GuiGraphics substitution.
 * A temporary list owns fresh controls until each has its final geometry. Keep
 * all callbacks, enabled-state reads, iteration and widget publication in place. */
internal object Forge1192MenuRows : Pass {
    override val name = "Forge 1.19.2 variable-width menu action rows"
    override val order = 45
    private const val ID = "forge1192-menu-action-rows"
    override val registeredRuleIds = setOf(ID)
    private const val GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val GUI = "net.minecraft.client.gui.GuiComponent"
    private const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
    private const val BUTTON = "net.minecraft.client.gui.components.Button"
    private const val GAME = "net.minecraft.client.Minecraft"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val LINE = "net.minecraft.util.FormattedCharSequence"
    private val required = setOf(GRAPHICS, SCREEN, BUTTON, GAME, COMPONENT, "java.util.ArrayList", "java.util.List")
    private val owners = Forge1192SettingsPanel.owners + setOf(POSE, GUI, LINE, "java.lang.Runnable", "java.lang.Boolean")
    private val virtual = setOf("Screen", "Button", "AbstractButton", "GuiGraphics", "GuiComponent", "AbstractWidget",
        "GuiEventListener", "ContainerEventHandler", "AbstractContainerEventHandler", "Minecraft", "Renderable")
    private val bridge = setOf("ModPortButton", "ModPortLayout", "Tile", "modporterButton", "modporterFocus")
    private val reserved = owners.map { it.substringAfterLast('.') }.toSet() + setOf("net", "com", "java",
        "title", "font", "width", "height", "itemRenderer") + bridge
    private val renderCalls = setOf("render", "renderWithTooltip")
    private val widgetCalls = setOf("addRenderableWidget", "builder", "setX", "setY", "setWidth", "build")
    private val forbidden = setOf("getClass", "addWidget", "addRenderableOnly", "clearWidgets", "removeWidget",
        "setFocused", "getFocused", "keyPressed", "keyReleased", "mouseClicked", "mouseReleased", "children",
        "getChildAt", "setTooltip", "tooltip", "renderWithTooltip", "setInitialFocus", "hasShiftDown", "isFocused")
    private val externalWrites = setOf("setWidth", "setHeight", "setSize", "setX", "setY", "setPosition",
        "setRectangle", "setTabOrderGroup", "setTooltip", "setTooltipDelay")
    private val arithmetic = setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS, BinaryExpr.Operator.MULTIPLY,
        BinaryExpr.Operator.DIVIDE)
    private val escape = Regex("""\\u+([a-fA-F0-9]{4})""")
    private data class Edit(val node: Node, val replacement: String)
    private data class Plan(val source: String, val owner: String, val factory: String, val line: Int)

    private fun unsupported(): Nothing = throw IllegalArgumentException("unresolved menu row")
    private fun Node.raw() = tokenRange.orElseThrow().toString()
    private fun Node.parent() = parentNode.orElse(null)
    private fun Expression.name(n: String) = this is NameExpr && nameAsString == n
    private fun Expression.call(n: String, args: Int): MethodCallExpr {
        val method = this as? MethodCallExpr ?: unsupported()
        require(method.nameAsString == n && method.arguments.size == args && !method.typeArguments.isPresent)
        return method
    }
    private fun Statement.expr() = (this as? ExpressionStmt)?.expression ?: unsupported()
    private fun Statement.variable(): VariableDeclarator =
        (expr() as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: unsupported()
    private fun MethodDeclaration.statements() = body.orElse(null)?.statements ?: unsupported()
    private fun MethodDeclaration.exact(types: List<String>) =
        !isStatic && type.isVoidType && parameters.map { it.typeAsString } == types &&
            annotations.singleOrNull()?.toString() == "@Override"

    // Java expands escapes before tokenization. Accept visible non-ASCII glyphs
    // only inside ordinary strings; never allow encoded punctuation or names.
    internal fun stringsOnly(unit: CompilationUnit, body: String): Boolean {
        if (body.any(Character::isIdentifierIgnorable)) return false
        if ("\\u" !in body) return true
        val codes = escape.findAll(body).toList()
        if ("\\u" in escape.replace(body, "") || codes.any {
                val c = it.groupValues[1].toInt(16).toChar()
                c.code < 160 || Character.isIdentifierIgnorable(c) || c.isWhitespace() || c.isSurrogate()
            }) return false
        return codes.size == unit.findAll(StringLiteralExpr::class.java).sumOf { escape.findAll(it.raw()).count() }
    }

    fun claims(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): Boolean =
        unit.imports.map { it.nameAsString }.containsAll(setOf(SCREEN, GRAPHICS)) &&
            type.findAll(ForEachStmt::class.java).any { it.variable.variables.singleOrNull()?.typeAsString == "Button" } &&
            type.findAll(MethodCallExpr::class.java).any { it.nameAsString == "builder" }

    private fun coordinate(expr: Expression, names: Set<String>, list: String? = null): Boolean = when (expr) {
        is IntegerLiteralExpr -> true
        is NameExpr -> expr.nameAsString in names
        is FieldAccessExpr -> expr.scope is ThisExpr && expr.nameAsString in setOf("height", "width")
        is EnclosedExpr -> coordinate(expr.inner, names, list)
        is BinaryExpr -> expr.operator in arithmetic && coordinate(expr.left, names, list) && coordinate(expr.right, names, list)
        is UnaryExpr -> expr.operator in setOf(UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS) &&
            coordinate(expr.expression, names, list)
        is MethodCallExpr -> list != null && expr.nameAsString == "size" && !expr.typeArguments.isPresent &&
            expr.arguments.isEmpty() && expr.scope.orElse(null)?.name(list) == true
        else -> false
    }

    private class Menu(private val unit: CompilationUnit, private val type: ClassOrInterfaceDeclaration) {
        private val changes = mutableListOf<Edit>()
        private val trusted = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        private val fields = type.fields.map { it.variables.singleOrNull() ?: unsupported() }
        private val ints = fields.filter { it.typeAsString == "int" }.map { it.nameAsString }.toSet()
        private val heights = type.fields.filter { it.isPrivate && it.isStatic && it.isFinal }.flatMap { it.variables }
            .filter { it.typeAsString == "int" && it.initializer.orElse(null)?.raw() == "20" }.map { it.nameAsString }
        private val imports = unit.imports.associate { it.name.identifier to it.nameAsString }
        private val all = type.findAll(MethodCallExpr::class.java)

        private fun allow(node: Node) { require(trusted.add(node)) }

        private fun add(call: MethodCallExpr) {
            require(!call.call("addRenderableWidget", 1).scope.isPresent)
            allow(call)
        }

        private fun widget(build: MethodCallExpr, list: String? = null, rowY: String? = null) {
            val method = build.findAncestor(MethodDeclaration::class.java).orElse(null) ?: unsupported()
            require(method.isPrivate && !method.isStatic || method.nameAsString == "init")
            require(!build.findAncestor(LambdaExpr::class.java).isPresent)
            val bounds = build.call("build", 0).scope.orElse(null)?.call("bounds", 4) ?: unsupported()
            val builder = bounds.scope.orElse(null)?.call("builder", 2) ?: unsupported()
            val owner = builder.scope.orElse(null) as? NameExpr ?: unsupported()
            require(owner.nameAsString == "Button")
            allow(owner.name)
            allow(builder)
            allow(build)
            val label = builder.arguments[0]
            when (label) {
                is NameExpr -> require((method.parameters.filter { it.typeAsString == "Component" }.map { it.nameAsString } +
                    method.findAll(VariableDeclarator::class.java).filter { it.typeAsString == "Component" }.map { it.nameAsString })
                    .count { it == label.nameAsString } == 1)
                is MethodCallExpr -> require(label.nameAsString in setOf("translatable", "literal") &&
                    !label.typeArguments.isPresent && label.scope.orElse(null)?.name("Component") == true &&
                    label.arguments.singleOrNull() is StringLiteralExpr)
                else -> unsupported()
            }
            val action = builder.arguments[1] as? LambdaExpr ?: unsupported()
            val argument = action.parameters.singleOrNull() ?: unsupported()
            require(argument.type.isUnknownType && action.expressionBody.orElse(null) is MethodCallExpr &&
                action.body.findAll(SimpleName::class.java).none { it.identifier == argument.nameAsString })
            val args = bounds.arguments
            val numbers = ints + method.parameters.filter { it.typeAsString == "int" }.map { it.nameAsString } +
                method.findAll(VariableDeclarator::class.java).filter { it.typeAsString == "int" }.map { it.nameAsString }
            require(args.take(3).all { coordinate(it, numbers) })
            val normal = args[3].raw() == "20" || heights.any { args[3].name(it) }
            require(normal || args[3].raw() == "16" && args[2].raw() == "16")
            if (list != null) {
                require(normal && args[0].raw() == "0" && args[2].raw() == "0" && args[1].name(rowY ?: unsupported()))
            } else single(build, method)
            val parts = builder.arguments + args
            require(build.tokenRange.orElseThrow().filter { it.category.isComment } ==
                parts.flatMap { it.tokenRange.orElseThrow().filter { token -> token.category.isComment } })
            changes += Edit(build, "modporterButton(" + parts.joinToString(", ") { it.raw() } + ")")
        }

        // A single control can be enabled either before or just after registration.
        // Neither an alias nor an externally supplied Button is a fresh control.
        private fun single(build: MethodCallExpr, method: MethodDeclaration) {
            val registered = build.parent() as? MethodCallExpr
            if (registered != null) {
                add(registered)
                if (registered.parent() is ExpressionStmt) return
            }
            val variable = (registered ?: build).parent() as? VariableDeclarator ?: unsupported()
            require(variable.typeAsString == "Button")
            allow(variable.type.asClassOrInterfaceType().name)
            val decl = variable.parent() as? VariableDeclarationExpr ?: unsupported()
            require(decl.variables.size == 1)
            val statement = decl.parent() as? ExpressionStmt ?: unsupported()
            val block = statement.parent() as? BlockStmt ?: unsupported()
            val index = block.statements.indexOfFirst { it === statement }
            val active = block.statements.getOrNull(index + 1)?.expr() as? AssignExpr ?: unsupported()
            val field = active.target as? FieldAccessExpr ?: unsupported()
            val id = variable.nameAsString
            require(active.operator == AssignExpr.Operator.ASSIGN && field.scope.name(id) && field.nameAsString == "active")
            val publish = if (registered != null) null else
                (block.statements.getOrNull(index + 2)?.expr()?.call("addRenderableWidget", 1) ?: unsupported())
            if (publish != null) {
                add(publish)
                require(publish.arguments[0].name(id))
            }
            require(method.findAll(SimpleName::class.java).filter { it.identifier == id }.size == if (registered == null) 3 else 2)
        }

        private fun row(loop: ForEachStmt) {
            val method = loop.findAncestor(MethodDeclaration::class.java).orElse(null) ?: unsupported()
            require(method.isPrivate && !method.isStatic && method.type.isVoidType)
            val args = method.parameters
            val rowY = args.singleOrNull { it.typeAsString == "int" }?.nameAsString ?: unsupported()
            val flags = args.filter { it.typeAsString == "boolean" }.map { it.nameAsString }
            val stmts = method.statements()
            require(stmts.lastOrNull() === loop)
            val local = stmts.first().variable()
            val id = local.nameAsString
            val allocated = local.initializer.orElse(null) as? ObjectCreationExpr ?: unsupported()
            require(local.typeAsString == "List<Button>" && allocated.toString() == "new ArrayList<>()" &&
                loop.iterable.name(id) && loop.variable.variables.singleOrNull()?.typeAsString == "Button" &&
                (local.parent() as VariableDeclarationExpr).variables.size == 1)
            allow(local.type.asClassOrInterfaceType().typeArguments.orElseThrow().single().asClassOrInterfaceType().name)
            val control = loop.variable.variables.single()
            allow(control.type.asClassOrInterfaceType().name)
            val button = control.nameAsString
            val buttons = stmts.drop(1).takeWhile { it is IfStmt && it.condition is NameExpr }
            require(buttons.isNotEmpty())
            for (statement in buttons) {
                val branch = statement as IfStmt
                require(!branch.elseStmt.isPresent && flags.any { branch.condition.name(it) })
                val item = (branch.thenStmt as? BlockStmt)?.statements?.singleOrNull() ?: unsupported()
                val insert = item.expr().call("add", 1)
                require(insert.scope.orElse(null)?.name(id) == true)
                widget(insert.arguments[0].call("build", 0), id, rowY)
            }
            val guard = stmts.getOrNull(1 + buttons.size) as? IfStmt ?: unsupported()
            val check = guard.condition.call("isEmpty", 0)
            require(check.scope.orElse(null)?.name(id) == true && !guard.elseStmt.isPresent)
            val early = (guard.thenStmt as? BlockStmt)?.statements?.singleOrNull() as? ReturnStmt ?: unsupported()
            require(!early.expression.isPresent)
            val numbers = (ints + rowY).toMutableSet()
            val locals = mutableSetOf<String>()
            for (stmt in stmts.drop(buttons.size + 2).dropLast(1)) {
                val v = stmt.variable()
                require(v.typeAsString == "int" && (v.parent() as VariableDeclarationExpr).variables.size == 1 &&
                    coordinate(v.initializer.orElse(null) ?: unsupported(), numbers, id) && numbers.add(v.nameAsString))
                locals.add(v.nameAsString)
            }
            val body = (loop.body as? BlockStmt)?.statements ?: unsupported()
            require(body.size == 5)
            val setters = listOf("setX", "setY", "setWidth").mapIndexed { index, name ->
                val setter = body[index].expr().call(name, 1)
                require(setter.scope.orElse(null)?.name(button) == true &&
                    setter.tokenRange.orElseThrow().none { it.category.isComment })
                allow(setter)
                val arg = setter.arguments.single() as? NameExpr ?: unsupported()
                if (index == 1) require(arg.name(rowY)) else require(arg.nameAsString in locals)
                if (index < 2) {
                    val field = if (index == 0) "x" else "y"
                    changes += Edit(setter, "$button.$field = ${arg.raw()}")
                }
                arg.nameAsString
            }
            val publish = body[3].expr().call("addRenderableWidget", 1)
            require(publish.arguments[0].name(button))
            add(publish)
            val advance = body[4].expr() as? AssignExpr ?: unsupported()
            require(advance.operator == AssignExpr.Operator.PLUS && advance.target.name(setters[0]) &&
                coordinate(advance.value, locals))
        }

        private fun frame(render: MethodDeclaration) {
            require(render.isPublic && render.exact(listOf("GuiGraphics", "int", "int", "float")))
            val args = render.parameters.map { it.nameAsString }
            val graphics = args.first()
            val statements = render.statements()
            val last = statements.lastOrNull()?.expr()?.call("render", 4) ?: unsupported()
            val base = last.scope.orElse(null) as? SuperExpr ?: unsupported()
            require(!base.typeName.isPresent && last.arguments.indices.all { last.arguments[it].name(args[it]) })
            allow(last)
            val numbers = ints.toMutableSet()
            var captions = 0
            fun lower(call: MethodCallExpr, line: String? = null) {
                val owner = call.scope.orElse(null) as? NameExpr ?: unsupported()
                require(owner.name(graphics) && call.arguments.size == 5 && !call.typeArguments.isPresent)
                changes += Edit(owner, GUI)
                val parts = call.arguments
                val first = parts[0]
                changes += Edit(first, "$graphics, " + first.raw())
                if (call.nameAsString == "fill") {
                    require(line == null && parts.all { coordinate(it, numbers) })
                } else {
                    require(call.nameAsString == "drawCenteredString" && first.toString() == "this.font" &&
                        (if (line == null) parts[1].toString() == "this.title" else parts[1].name(line)) &&
                        parts.drop(2).all { coordinate(it, numbers) })
                    captions++
                }
            }
            for (stmt in statements.dropLast(1)) {
                if (stmt is ForEachStmt) {
                    val field = fields.singleOrNull { stmt.iterable.name(it.nameAsString) } ?: unsupported()
                    require(field.typeAsString == "List<FormattedCharSequence>" && imports["FormattedCharSequence"] == LINE)
                    val item = stmt.variable.variables.singleOrNull() ?: unsupported()
                    require(item.typeAsString == "FormattedCharSequence")
                    val body = (stmt.body as? BlockStmt)?.statements ?: unsupported()
                    require(body.size == 2)
                    lower(body[0].expr().call("drawCenteredString", 5), item.nameAsString)
                    val move = body[1].expr() as? AssignExpr ?: unsupported()
                    require(move.operator == AssignExpr.Operator.PLUS && move.target is NameExpr &&
                        move.target.asNameExpr().nameAsString in numbers && move.value is IntegerLiteralExpr)
                } else if (stmt.expr() is VariableDeclarationExpr) {
                    val local = stmt.variable()
                    require(local.typeAsString == "int" && (local.parent() as VariableDeclarationExpr).variables.size == 1 &&
                        coordinate(local.initializer.orElse(null) ?: unsupported(), numbers) && numbers.add(local.nameAsString))
                } else lower(stmt.expr() as? MethodCallExpr ?: unsupported())
            }
            require(captions > 0)
            changes += Edit(unit.imports.single { it.nameAsString == GRAPHICS }.name, POSE)
            changes += Edit(render.parameters.first().type, "PoseStack")
        }

        private fun entry(): String {
            val make = type.methods.singleOrNull { it.isPublic && it.isStatic } ?: unsupported()
            val arg = make.parameters.singleOrNull() ?: unsupported()
            val ctor = type.constructors.singleOrNull() ?: unsupported()
            require(ctor.isPublic && ctor.parameters.singleOrNull()?.typeAsString == arg.typeAsString &&
                ctor.annotations.isEmpty() && make.annotations.isEmpty() && make.type.isVoidType)
            val install = make.statements().singleOrNull()?.expr()?.call("setScreen", 1) ?: unsupported()
            val game = install.scope.orElse(null)?.call("getInstance", 0) ?: unsupported()
            val instance = install.arguments[0] as? ObjectCreationExpr ?: unsupported()
            require(game.scope.orElse(null)?.name("Minecraft") == true && instance.typeAsString == type.nameAsString &&
                !instance.anonymousClassBody.isPresent && instance.arguments.singleOrNull()?.name(arg.nameAsString) == true)
            return make.nameAsString
        }

        fun inspect(body: String): Plan {
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: unsupported()
            require(unit.types.singleOrNull() === type && type.isPublic && !type.isAbstract && !type.isInterface &&
                type.extendedTypes.singleOrNull()?.asString() == "Screen" && type.implementedTypes.isEmpty() &&
                type.annotations.isEmpty() && type.nameAsString !in reserved && type.constructors.size == 1 &&
                type.members.size == type.methods.size + type.fields.size + 1 && type.fields.all { it.isPrivate } &&
                unit.findAll(TypeDeclaration::class.java).size == 1 && unit.findAll(TypeParameter::class.java).isEmpty() &&
                unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent } &&
                unit.findAll(MethodReferenceExpr::class.java).isEmpty() &&
                imports.size == unit.imports.size && imports.values.containsAll(required) &&
                unit.imports.none { it.isStatic || it.isAsterisk } &&
                imports.none { (n, owner) -> n in reserved && owner !in required && owner != LINE } &&
                unit.findAll(SimpleName::class.java).none { it.identifier in bridge } &&
                unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "GuiGraphics" } == 1)
            require(type.methods.map { it.nameAsString }.distinct().size == type.methods.size &&
                type.methods.none { it.nameAsString in forbidden + widgetCalls || it.nameAsString in imports ||
                    it.isNative || it.isAbstract || it.isSynchronized || it.thrownExceptions.isNotEmpty() } &&
                all.none { it.nameAsString in forbidden || it.nameAsString in externalWrites - widgetCalls })
            // A local int of the same name would change a 20px constant into a
            // dynamic height and invalidate the two supported texture branches.
            require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in reserved + imports.keys ||
                it.nameAsString in heights && it.parent() !is FieldDeclaration } &&
                unit.findAll(Parameter::class.java).none { it.nameAsString in reserved + imports.keys + heights ||
                    it.annotations.isNotEmpty() || it.isVarArgs })
            val factory = entry()
            val draw = type.getMethodsByName("render").singleOrNull() ?: unsupported()
            val init = type.getMethodsByName("init").singleOrNull() ?: unsupported()
            require(init.isProtected && init.exact(emptyList()))
            for (method in type.methods) {
                if (method === draw || method === init || method.nameAsString == factory) continue
                if (method.nameAsString == "shouldCloseOnEsc") {
                    require(method.isPublic && method.typeAsString == "boolean" && method.parameters.isEmpty() &&
                        method.annotations.singleOrNull()?.toString() == "@Override")
                } else require(method.isPrivate && method.annotations.isEmpty())
            }
            frame(draw)
            val rows = type.findAll(ForEachStmt::class.java).filter { it.variable.variables.singleOrNull()?.typeAsString == "Button" }
            require(rows.isNotEmpty())
            for (loop in rows) row(loop)
            for (call in all) if (call.nameAsString == "build" && call !in trusted) widget(call)
            require(type.findAll(SimpleName::class.java).none { it.identifier == "Button" && it !in trusted } &&
                all.none { it.nameAsString in widgetCalls + renderCalls && it !in trusted })
            val nl = if ("\r\n" in body) "\r\n" else "\n"
            val insert = Forge1192ButtonPanelBridge.rows.prependIndent("    ").trimStart().replace("\n", nl)
            val annotation = draw.annotations.single()
            changes += Edit(annotation, insert + nl + nl + "    " + annotation.raw())
            val lines = listOf(0) + body.indices.filter { body[it] == '\n' }.map { it + 1 }
            var limit = body.length
            val out = StringBuilder(body)
            for ((node, text) in changes.sortedByDescending { it.node.begin.orElseThrow() }) {
                val range = node.range.orElse(null) ?: unsupported()
                val start = (lines.getOrNull(range.begin.line - 1) ?: unsupported()) + range.begin.column - 1
                val end = (lines.getOrNull(range.end.line - 1) ?: unsupported()) + range.end.column
                require(start in 0 until end && end <= limit && body.substring(start, end) == node.raw())
                out.replace(start, end, text)
                limit = start
            }
            return Plan(out.toString(), "$pkg.${type.nameAsString}", factory, draw.begin.orElseThrow().line)
        }
    }

    // Analyze sees the authored list before this pass has replaced setX and
    // setY. Reuse the same fresh-control proof rather than assuming every
    // setWidth in a foreach loop is independent of a neighbouring screen.
    internal fun ownsFreshGeometry(unit: CompilationUnit, code: String): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!claims(unit, type) || !stringsOnly(unit, code)) return false
        return try {
            Menu(unit, type).inspect(code)
            true
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    // A tooltip setter on a different screen's newly registered local is not
    // an alias for one of our controls. Require an uninterrupted declaration,
    // optional enabled write, then the call itself; inferred receivers stay open.
    private fun unrelatedHint(unit: CompilationUnit, call: MethodCallExpr): Boolean {
        if (call.nameAsString != "setTooltip" || call.arguments.size != 1 || call.typeArguments.isPresent) return false
        val owner = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val statement = call.parent() as? ExpressionStmt ?: return false
        val block = statement.parent() as? BlockStmt ?: return false
        val at = block.statements.indexOfFirst { it === statement }
        if (at <= 0) return false
        val screen = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val init = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (init.nameAsString != "init" || init.parent() !== screen || !init.exact(emptyList()) ||
            screen.extendedTypes.singleOrNull()?.asString() != "Screen" ||
            screen.methods.any { it.nameAsString == "addRenderableWidget" } ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            !unit.imports.map { it.nameAsString }.containsAll(setOf(BUTTON, SCREEN))) return false
        val earlier = block.statements[at - 1] as? ExpressionStmt ?: return false
        val declaration = if (earlier.expression is AssignExpr) {
            val write = earlier.expression.asAssignExpr()
            val field = write.target as? FieldAccessExpr ?: return false
            if (!field.scope.name(owner) || field.nameAsString != "active" ||
                write.operator != AssignExpr.Operator.ASSIGN ||
                write.value.findAll(SimpleName::class.java).any { it.identifier == owner }) return false
            block.statements.getOrNull(at - 2) as? ExpressionStmt ?: return false
        } else earlier
        val variable = (declaration.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: return false
        if (variable.nameAsString != owner || variable.typeAsString != "Button") return false
        val register = variable.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (register.scope.isPresent || register.nameAsString != "addRenderableWidget") return false
        val build = register.arguments.singleOrNull() as? MethodCallExpr ?: return false
        val bounds = build.scope.orElse(null) as? MethodCallExpr ?: return false
        val builder = bounds.scope.orElse(null) as? MethodCallExpr ?: return false
        return build.nameAsString == "build" && build.arguments.isEmpty() && bounds.nameAsString == "bounds" &&
            bounds.arguments.size == 4 && builder.nameAsString == "builder" && builder.arguments.size == 2 &&
            builder.scope.orElse(null)?.name("Button") == true
    }

    /** Peers may install, identify and exercise the menu through the native
     * Button base type. No subclassing, direct render invocation or observation
     * of a concrete widget class is part of this graph. */
    private fun peer(unit: CompilationUnit, plans: List<Plan>): Boolean {
        val names = plans.associateBy { it.owner.substringAfterLast('.') }
        if (!independent(unit, names.keys) { unrelatedHint(unit, it) }) return false
        if (unit.imports.any { it.name.identifier in names &&
                (it.nameAsString != names.getValue(it.name.identifier).owner || it.isStatic || it.isAsterisk) }) return false
        for (token in unit.findAll(SimpleName::class.java)) {
            val plan = names[token.identifier] ?: continue
            if (unit.imports.none { it.nameAsString == plan.owner } &&
                unit.packageDeclaration.orElse(null)?.nameAsString != plan.owner.substringBeforeLast('.')) return false
            when (val parent = token.parent()) {
                is ClassOrInterfaceType -> when (val use = parent.parent()) {
                    is InstanceOfExpr -> if (use.pattern.isPresent) return false
                    is ObjectCreationExpr -> {
                        val install = use.parent() as? MethodCallExpr ?: return false
                        if (use.anonymousClassBody.isPresent || use.scope.isPresent || use.arguments.size != 1 ||
                            install.nameAsString != "setScreen" || install.arguments.singleOrNull() !== use) return false
                    }
                    else -> return false
                }
                is NameExpr -> {
                    val call = parent.parent() as? MethodCallExpr ?: return false
                    if (call.scope.orElse(null) !== parent || call.nameAsString != plan.factory ||
                        call.arguments.size != 1 || call.typeArguments.isPresent) return false
                }
                else -> return false
            }
        }
        return true
    }

    // Shared closure over native widget dispatch. Each profile separately
    // proves why an observed write cannot touch one of its own controls.
    internal fun independent(unit: CompilationUnit, screens: Set<String>, local: (MethodCallExpr) -> Boolean): Boolean {
        val roots = virtual + screens
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in roots }) return false
        for (annotation in unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "Mixin" }) {
            val target = when (annotation) {
                is SingleMemberAnnotationExpr -> annotation.memberValue
                is NormalAnnotationExpr -> {
                    if (annotation.pairs.any { it.nameAsString !in setOf("value", "remap", "priority") }) return false
                    annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
                }
                else -> null
            } as? ClassExpr ?: return false
            if (target.typeAsString.substringAfterLast('.') in roots) return false
        }
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in renderCalls + externalWrites || it.identifier == "getClass" })
            return false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString in renderCalls && call.arguments.size == 4 && call.scope.orElse(null) !is SuperExpr)
                return false
            if (call.nameAsString in externalWrites && !local(call)) return false
            if (call.nameAsString != "getClass") continue
            val name = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
            if (call.findAncestor(CatchClause::class.java).orElse(null)?.parameter?.nameAsString == name) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            val arg = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
            val native = when (arg.typeAsString) {
                "Screen" -> SCREEN
                "Entity" -> "net.minecraft.world.entity.Entity"
                else -> return false
            }
            if (unit.imports.none { it.nameAsString == native && !it.isStatic && !it.isAsterisk }) return false
        }
        return true
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult {
        val main = root.resolve("src/main/java")
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { "GuiGraphics" in it && "Button" in it && "builder" in it && "Screen" in it }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        fun parsed(code: String) = parser.parse(code).takeIf { it.isSuccessful }?.result?.orElse(null)
        fun hold(path: Path, reason: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, 1, reason)))
        val changes = linkedMapOf<Path, Plan>()
        for ((path, code) in candidates) {
            val unit = parsed(code) ?: return hold(path, "Unparsed menu callback")
            val type = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                .singleOrNull { it.extendedTypes.singleOrNull()?.asString() == "Screen" } ?: continue
            if (!claims(unit, type)) continue
            if (!stringsOnly(unit, code)) return hold(path, "Unproved encoded menu source")
            val plan = try {
                Menu(unit, type).inspect(code)
            } catch (_: IllegalArgumentException) {
                return hold(path, "Keep fresh controls, actions, geometry, activation and publication order together")
            }
            if (path != main.resolve(plan.owner.replace('.', '/') + ".java") || parsed(plan.source) == null)
                return hold(path, "Unproved menu owner or postimage")
            changes[path] = plan
        }
        if (changes.isEmpty()) return PassResult(name, emptyList())
        val first = changes.keys.first()
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold(first, "Open menu source graph")
        val plans = changes.values.toList()
        if (graph.filterKeys { it.startsWith(main) } != input ||
            plans.map { it.owner.substringAfterLast('.') }.distinct().size != changes.size)
            return hold(first, "Ambiguous or changed menu graph")
        for ((file, source) in graph) if (file !in changes) {
            val unit = parsed(source) ?: return hold(file, "Unparsed menu peer")
            if (!stringsOnly(unit, source) || !peer(unit, plans))
                return hold(file, "Unproved menu consumer, renderer, subclass or mixin")
        }
        val extra = owners.filter { it.startsWith("java.lang.") }.map { it.substringAfterLast('.') }
        val packages = plans.map { it.owner.substringBeforeLast('.') }.distinct()
        val declarations = owners + packages.flatMap { pkg -> extra.map { "$pkg.$it" } }
        Forge1192NativeOwnerCensus.conflict(root, declarations)?.let { return hold(first, it) }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, changes.mapValues { it.value.source }))
            return hold(first, "Menu sources changed during publication")
        return PassResult(name, changes.map { (path, plan) ->
            Change(path, plan.line, "Preserve action rows, ready states, geometry and visual-order captions",
                input.getValue(path), plan.source, Confidence.HIGH, ID)
        })
    }
}
