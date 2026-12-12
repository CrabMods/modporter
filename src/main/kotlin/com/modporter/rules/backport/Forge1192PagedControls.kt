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

/** Paged lists may install a hint *after* publication and the enabled-state
 * write. Do not turn that sequence into a constructor argument. Only lower
 * hint presence checks in the matching, direct child-lookup graph. */
internal object Forge1192PagedControls : Pass {
    override val name = "Forge 1.19.2 paged controls and hint presence"
    override val order = 53
    private const val ID = "forge1192-paged-controls"
    override val registeredRuleIds = setOf(ID)
    private const val GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
    private const val BUTTON = "net.minecraft.client.gui.components.Button"
    private const val TIP = "net.minecraft.client.gui.components.Tooltip"
    private const val GAME = "net.minecraft.client.Minecraft"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val LIST = "java.util.List"
    private const val EVENT = "net.minecraft.client.gui.components.events.GuiEventListener"
    private val required = setOf(GRAPHICS, SCREEN, BUTTON, GAME, COMPONENT, TIP, LIST)
    private val owners = Forge1192SettingsPanel.owners + setOf("net.minecraft.client.gui.Font",
        "net.minecraft.client.renderer.RenderBuffers", "java.util.Objects", "java.lang.Boolean")
    private val bridge = setOf("ModPortButton", "ModPortLayout", "ModPortHint", "ModPortPending", "Tile")
    private val reserved = owners.map { it.substringAfterLast('.') }.toSet() +
        setOf("net", "com", "java", "title", "font", "height", "width", "itemRenderer") + bridge
    private val blocked = setOf("getClass", "addWidget", "addRenderableOnly", "removeWidget", "setFocused",
        "getFocused", "keyPressed", "keyReleased", "mouseClicked", "mouseReleased", "children", "getChildAt",
        "tooltip", "renderWithTooltip", "setInitialFocus", "hasShiftDown", "isFocused", "getTooltip", "fillGradient",
        "setTooltipDelay", "setTooltipForNextRenderPass", "getRectangle", "getTabOrderGroup")
    private val native = setOf("render", "renderBackground", "clearWidgets", "addRenderableWidget",
        "setTooltip", "create", "builder", "build", "drawCenteredString")
    private val arithmetic = setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS,
        BinaryExpr.Operator.MULTIPLY, BinaryExpr.Operator.DIVIDE)
    private data class Edit(val node: Node, val replacement: String)
    private data class Plan(val owner: String, val exports: Set<Pair<String, Int>>,
                            val factories: Set<String>, val labels: Set<String>, val edits: List<Edit>)

    private fun unsupported(): Nothing = throw IllegalArgumentException("unresolved paged control")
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

    private fun applyEdits(body: String, changes: List<Edit>): String {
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
        return out.toString()
    }

    internal fun claims(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): Boolean =
        unit.imports.map { it.nameAsString }.containsAll(setOf(SCREEN, GRAPHICS)) &&
            type.findAll(SimpleName::class.java).any { it.identifier == "Button" } &&
            type.getMethodsByName("init").any { init ->
                init.findAll(ForStmt::class.java).any { loop ->
                    loop.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setTooltip" }
                }
            }

    private fun IntegerLiteralExpr.decimal(): Int {
        require(value == "0" || value.isNotEmpty() && value.first() in '1'..'9' && value.all { it in '0'..'9' })
        return value.toIntOrNull() ?: unsupported()
    }

    private fun Expression.literalKeys(booleans: Set<String>): Set<String> {
        val label = call("translatable", 1)
        require(label.scope.orElse(null)?.name("Component") == true)
        val key = label.arguments.single()
        if (key is StringLiteralExpr) return setOf(key.value)
        val select = key as? ConditionalExpr ?: unsupported()
        require(select.condition is NameExpr && select.condition.asNameExpr().nameAsString in booleans)
        return setOf(select.thenExpr, select.elseExpr).map { (it as? StringLiteralExpr)?.value ?: unsupported() }.toSet()
    }

    private class Page(private val unit: CompilationUnit, private val type: ClassOrInterfaceDeclaration) {
        private val edits = mutableListOf<Edit>()
        private val trusted = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        private val fields = type.fields.map { it.variables.singleOrNull() ?: unsupported() }
        private val numbers = fields.filter { it.typeAsString == "int" }.map { it.nameAsString }.toMutableSet()
        private val booleans = mutableSetOf<String>()
        private val labels = mutableSetOf<String>()
        private val all = type.findAll(MethodCallExpr::class.java)
        private fun allow(node: Node) { require(trusted.add(node)) }
        private fun Expression.local(id: String): Boolean = when (this) {
            is EnclosedExpr -> inner.local(id)
            else -> name(id)
        }

        private fun coordinate(value: Expression): Boolean = when (value) {
            is IntegerLiteralExpr -> true
            is NameExpr -> value.nameAsString in numbers
            is FieldAccessExpr -> value.scope is ThisExpr && value.nameAsString in setOf("height", "width")
            is EnclosedExpr -> coordinate(value.inner)
            is BinaryExpr -> value.operator in arithmetic && coordinate(value.left) && coordinate(value.right)
            else -> false
        }

        // Follow the fresh local, not a reused field or a value returned by
        // an arbitrary builder. Its only uses must be the adjacent writes.
        private fun widget(local: VariableDeclarator, init: MethodDeclaration, widths: Map<String, Int>) {
            val declaration = local.parent() as? VariableDeclarationExpr ?: unsupported()
            val stmt = declaration.parent() as? ExpressionStmt ?: unsupported()
            val block = stmt.parent() as? BlockStmt ?: unsupported()
            val list = block.statements
            val index = list.indexOfFirst { it === stmt }
            require(index >= 0 && declaration.variables.singleOrNull() === local &&
                local.typeAsString == "Button" && !local.findAncestor(LambdaExpr::class.java).isPresent &&
                (block === init.body.orElse(null) || block.parent() is ForStmt))
            allow(local.type.asClassOrInterfaceType().name)
            val publish = local.initializer.orElse(null)?.call("addRenderableWidget", 1) ?: unsupported()
            require(!publish.scope.isPresent)
            allow(publish)
            val build = publish.arguments.single().call("build", 0)
            val bounds = build.scope.orElse(null)?.call("bounds", 4) ?: unsupported()
            val builder = bounds.scope.orElse(null)?.call("builder", 2) ?: unsupported()
            val owner = builder.scope.orElse(null) as? NameExpr ?: unsupported()
            require(owner.nameAsString == "Button")
            allow(owner.name)
            allow(builder)
            allow(build)
            val label = builder.arguments[0]
            val keys = if (label is NameExpr) {
                require(init.findAll(VariableDeclarator::class.java).count {
                    it.typeAsString == "Component" && it.nameAsString == label.nameAsString
                } == 1)
                emptySet()
            } else label.literalKeys(booleans)
            val action = builder.arguments[1] as? LambdaExpr ?: unsupported()
            val arg = action.parameters.singleOrNull() ?: unsupported()
            require(arg.type.isUnknownType && action.expressionBody.orElse(null) is MethodCallExpr &&
                action.body.findAll(SimpleName::class.java).none { it.identifier == arg.nameAsString })
            val args = bounds.arguments
            require(args.take(2).all { coordinate(it) } && args[3].raw() == "20")
            fun minimum(expr: Expression): Int = when (expr) {
                is IntegerLiteralExpr -> expr.decimal().takeIf { it in 1..4096 } ?: unsupported()
                is NameExpr -> widths[expr.nameAsString] ?: unsupported()
                is BinaryExpr -> {
                    require(expr.operator == BinaryExpr.Operator.MINUS && expr.right is IntegerLiteralExpr)
                    minimum(expr.left) - minimum(expr.right)
                }
                else -> unsupported()
            }
            require(minimum(args[2]) > 0)
            val parts = builder.arguments + args
            require(build.tokenRange.orElseThrow().filter { it.category.isComment } ==
                parts.flatMap { it.tokenRange.orElseThrow().filter { token -> token.category.isComment } })
            edits += Edit(build, "modporterButton(" + parts.joinToString(", ") { it.raw() } + ", null)")
            val name = local.nameAsString
            val active = list.getOrNull(index + 1)?.expr() as? AssignExpr ?: unsupported()
            val target = active.target as? FieldAccessExpr ?: unsupported()
            require(active.operator == AssignExpr.Operator.ASSIGN && target.nameAsString == "active" && target.scope.name(name))
            allow(target.scope)
            val set = (list.getOrNull(index + 2) as? ExpressionStmt)?.expression as? MethodCallExpr
            if (set?.nameAsString == "setTooltip") {
                require(keys.isNotEmpty() && keys.all { labels.add(it) })
                val scope = set.call("setTooltip", 1).scope.orElse(null) as? NameExpr ?: unsupported()
                require(scope.name(name))
                allow(scope)
                allow(set)
                val create = set.arguments.single().call("create", 1)
                val tooltip = create.scope.orElse(null) as? NameExpr ?: unsupported()
                require(tooltip.name("Tooltip"))
                create.arguments.single().literalKeys(booleans)
                allow(tooltip.name)
                allow(create)
                require(create.tokenRange.orElseThrow().none { it.category.isComment })
                edits += Edit(local.type, "ModPortButton")
                edits += Edit(set.name, "modporterHint")
                edits += Edit(create, "new ModPortHint(" + create.arguments.single().raw() + ")")
            }
            require(type.findAll(NameExpr::class.java).none { it.name(name) && it !in trusted })
        }

        private fun frame(draw: MethodDeclaration, data: String) {
            require(draw.isPublic && draw.exact(listOf("GuiGraphics", "int", "int", "float")))
            val args = draw.parameters.map { it.nameAsString }
            val graphics = args.first()
            val list = draw.statements()
            require(list.size in 3..4)
            val background = list[0].expr().call("renderBackground", 1)
            require(!background.scope.isPresent && background.arguments.single().name(graphics))
            allow(background)
            fun center(stmt: Statement, title: Boolean) {
                val call = stmt.expr().call("drawCenteredString", 5)
                val owner = call.scope.orElse(null) as? NameExpr ?: unsupported()
                val parts = call.arguments
                require(owner.name(graphics) && parts[0].toString() == "this.font" &&
                    parts.drop(2).all { coordinate(it) })
                if (title) require(parts[1].toString() == "this.title") else parts[1].literalKeys(emptySet())
                allow(call)
                edits += Edit(owner, "ModPortLayout")
                edits += Edit(call.name, "center")
                edits += Edit(parts[0], "$graphics, " + parts[0].raw())
                edits += Edit(parts[4], parts[4].raw() + ", Minecraft.getInstance().renderBuffers().bufferSource()")
            }
            center(list[1], true)
            if (list.size == 4) {
                val empty = list[2] as? IfStmt ?: unsupported()
                require(empty.condition.call("isEmpty", 0).scope.orElse(null)?.name(data) == true &&
                    !empty.elseStmt.isPresent)
                center((empty.thenStmt as? BlockStmt)?.statements?.singleOrNull() ?: unsupported(), false)
            }
            val last = list.last()
            val base = last.expr().call("render", 4)
            require((base.scope.orElse(null) as? SuperExpr)?.typeName?.isPresent == false &&
                args.indices.all { base.arguments[it].name(args[it]) })
            allow(base)
            edits += Edit(last, last.raw() + " modporterFlush(" + args.take(3).joinToString(", ") + ");")
            edits += Edit(unit.imports.single { it.nameAsString == GRAPHICS }.name, POSE)
            edits += Edit(draw.parameters.first().type, "PoseStack")
        }

        private fun controls(init: MethodDeclaration) {
            require(init.isProtected && init.exact(emptyList()))
            val clear = init.statements().firstOrNull()?.expr()?.call("clearWidgets", 0) ?: unsupported()
            require(!clear.scope.isPresent)
            allow(clear)
            val loops = init.findAll(ForStmt::class.java)
            require(loops.size == 1 && loops.single().parent() === init.body.orElse(null) &&
                loops.single().body is BlockStmt && init.findAll(ForEachStmt::class.java).isEmpty())
            val widths = mutableMapOf<String, Int>()
            val locals = init.findAll(VariableDeclarator::class.java)
            require(locals.map { it.nameAsString }.distinct().size == locals.size)
            for (local in locals) {
                val name = local.nameAsString
                require(name !in reserved - setOf("width", "height"))
                when (local.typeAsString) {
                    "boolean" -> booleans += name
                    "int" -> {
                        numbers += name
                        // A normal GUI has a minimum scaled width of 320.
                        // Only retain positive fixed or capped-and-inset spans.
                        val bound = local.initializer.orElse(null) as? MethodCallExpr ?: continue
                        if (bound.nameAsString != "min" || bound.scope.orElse(null)?.name("Math") != true ||
                            bound.arguments.firstOrNull() !is IntegerLiteralExpr) continue
                        val cap = bound.call("min", 2).arguments[0].asIntegerLiteralExpr().decimal()
                        val trim = bound.arguments[1] as? BinaryExpr ?: unsupported()
                        require(trim.left.toString() == "this.width" && trim.operator == BinaryExpr.Operator.MINUS &&
                            trim.right is IntegerLiteralExpr && init.findAll(AssignExpr::class.java).none { it.target.local(name) } &&
                            init.findAll(UnaryExpr::class.java).none { it.expression.local(name) })
                        val distance = trim.right.asIntegerLiteralExpr().decimal()
                        require(cap in 1..4096 && distance in 0..319)
                        widths[name] = minOf(cap, 320 - distance)
                    }
                }
            }
            for (local in locals.filter { it.typeAsString == "Button" }) widget(local, init, widths)
            require(labels.isNotEmpty() && loops.single().findAll(MethodCallExpr::class.java).any { it.nameAsString == "setTooltip" })
        }

        fun inspect(body: String): Plan {
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: unsupported()
            val imports = unit.imports.associate { it.name.identifier to it.nameAsString }
            val ctor = type.constructors.singleOrNull() ?: unsupported()
            require(unit.types.singleOrNull() === type && type.isPublic && !type.isAbstract && !type.isInterface &&
                (ctor.isPrivate || type.isFinal && !ctor.isPublic && !ctor.isProtected) &&
                type.extendedTypes.singleOrNull()?.asString() == "Screen" &&
                type.implementedTypes.isEmpty() && type.annotations.isEmpty() && type.nameAsString !in reserved &&
                type.members.size == type.methods.size + type.fields.size + 1 &&
                type.fields.all { it.isPrivate && it.variables.single().nameAsString !in reserved } &&
                unit.findAll(TypeDeclaration::class.java).size == 1 && unit.findAll(TypeParameter::class.java).isEmpty() &&
                unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent } &&
                unit.findAll(MethodReferenceExpr::class.java).isEmpty() && imports.size == unit.imports.size &&
                imports.values.containsAll(required) && unit.imports.none { it.isStatic || it.isAsterisk } &&
                imports.none { (key, owner) -> key in reserved && owner !in required } &&
                unit.findAll(SimpleName::class.java).none { it.identifier in bridge || it.identifier.startsWith("modporter") } &&
                unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "GuiGraphics" } == 1 &&
                unit.findAll(VariableDeclarator::class.java).none {
                    it.nameAsString in reserved - setOf("width", "height") + imports.keys
                } && unit.findAll(Parameter::class.java).none { it.nameAsString in reserved + imports.keys || it.isVarArgs } &&
                unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in reserved + imports.keys })
            require(type.findAll(ThisExpr::class.java).all { it.parent() is FieldAccessExpr && !it.typeName.isPresent })
            require(unit.findAll(AssignExpr::class.java).none {
                val field = it.target as? FieldAccessExpr
                field != null && field.nameAsString in setOf("width", "height", "font", "title", "x", "y", "screen")
            })
            val data = fields.singleOrNull { it.typeAsString.startsWith("List<") } ?: unsupported()
            require((data.parent() as FieldDeclaration).isFinal)
            val init = type.getMethodsByName("init").singleOrNull() ?: unsupported()
            val draw = type.getMethodsByName("render").singleOrNull() ?: unsupported()
            frame(draw, data.nameAsString)
            controls(init)
            val exports = mutableSetOf<Pair<String, Int>>()
            val factories = mutableSetOf<String>()
            for (method in type.methods) {
                val key = method.nameAsString
                require(key !in imports && key !in blocked && !method.isNative && !method.isAbstract &&
                    !method.isSynchronized && method.thrownExceptions.isEmpty())
                if (method === draw || method === init) continue
                require(key !in native + setOf("init", "rebuildWidgets"))
                when {
                    key == "onClose" -> require(method.isPublic && method.exact(emptyList()))
                    key == "shouldCloseOnEsc" -> require(method.isPublic && !method.isStatic && method.typeAsString == "boolean" &&
                        method.parameters.isEmpty() && method.annotations.singleOrNull()?.toString() == "@Override")
                    method.isPrivate -> require(method.annotations.isEmpty())
                    else -> {
                        require(method.isPublic && method.isStatic && method.type.isVoidType && method.annotations.isEmpty() &&
                            exports.add(key to method.parameters.size))
                        for (instance in method.findAll(ObjectCreationExpr::class.java).filter { it.typeAsString == type.nameAsString }) {
                            val install = instance.parent() as? MethodCallExpr ?: unsupported()
                            require(install.call("setScreen", 1).arguments.single() === instance)
                            val scope = install.scope.orElse(null) as? NameExpr ?: unsupported()
                            val local = method.findAll(VariableDeclarator::class.java).singleOrNull {
                                it.nameAsString == scope.nameAsString && it.typeAsString == "Minecraft"
                            } ?: unsupported()
                            require(local.initializer.orElse(null)?.toString() == "Minecraft.getInstance()")
                            allow(instance)
                            factories += key
                        }
                    }
                }
            }
            require(factories.size == 1 &&
                type.findAll(ObjectCreationExpr::class.java).none { it.typeAsString == type.nameAsString && it !in trusted } &&
                type.findAll(SimpleName::class.java).none { it.identifier in setOf("Button", "Tooltip") && it !in trusted } &&
                all.none { it.nameAsString in blocked || it.nameAsString in native && it !in trusted })
            val nl = if ("\r\n" in body) "\r\n" else "\n"
            val insert = Forge1192ButtonPanelBridge.pages.prependIndent("    ").trimStart().replace("\n", nl)
            val annotation = draw.annotations.single()
            edits += Edit(annotation, insert + nl + nl + "    " + annotation.raw())
            val hintImport = unit.imports.single { it.nameAsString == TIP }
            require(hintImport.tokenRange.orElseThrow().none { it.category.isComment })
            edits += Edit(hintImport, "")
            return Plan("$pkg.${type.nameAsString}", exports, factories, labels, edits)
        }
    }

    // A prior action-row conversion can have a single geometry write on a
    // fresh, unpublished local list. Do not exempt a name, a path or a cast.
    private fun localRow(unit: CompilationUnit, write: MethodCallExpr): Boolean {
        if (write.nameAsString != "setWidth" || write.arguments.size != 1 || write.typeArguments.isPresent) return false
        val loop = write.findAncestor(ForEachStmt::class.java).orElse(null) ?: return false
        val item = loop.variable.variables.singleOrNull() ?: return false
        if (item.typeAsString != "Button" || write.scope.orElse(null)?.name(item.nameAsString) != true) return false
        val rows = loop.iterable as? NameExpr ?: return false
        val method = loop.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val list = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == rows.nameAsString }
            ?: return false
        if (!method.isPrivate || loop.parent() !== method.body.orElse(null) || list.typeAsString != "List<Button>" ||
            list.initializer.orElse(null)?.toString() != "new ArrayList<>()" ||
            method.findAll(AssignExpr::class.java).any { it.target.name(item.nameAsString) || it.target.name(rows.nameAsString) } ||
            unit.imports.none { it.nameAsString == "java.util.ArrayList" } ||
            unit.imports.none { it.nameAsString == LIST } || unit.imports.none { it.nameAsString == BUTTON }) return false
        for (use in method.findAll(NameExpr::class.java).filter { it.name(rows.nameAsString) && it !== rows }) {
            val call = use.parent() as? MethodCallExpr ?: return false
            if (call.scope.orElse(null) !== use) return false
            if (call.nameAsString in setOf("size", "isEmpty") && call.arguments.isEmpty()) continue
            val make = call.arguments.singleOrNull() as? MethodCallExpr ?: return false
            if (call.nameAsString != "add" || make.nameAsString != "modporterButton" || make.scope.isPresent ||
                make.arguments.size != 6) return false
        }
        val owner = method.parent() as? ClassOrInterfaceDeclaration ?: return false
        return owner.getMethodsByName("modporterButton").size == 1 &&
            owner.raw().replace("\r\n", "\n").contains(Forge1192ButtonPanelBridge.rows.prependIndent("    "))
    }

    // Prove both legs of the lookup: resolve an expected String from the key,
    // then return only the matching Button pattern from this screen's children.
    private fun lookup(type: ClassOrInterfaceDeclaration, find: MethodCallExpr) {
        fun resolver(call: MethodCallExpr): MethodDeclaration {
            require(!call.scope.isPresent && call.arguments.size == 2 && !call.typeArguments.isPresent)
            val method = type.getMethodsByName(call.nameAsString).singleOrNull() ?: unsupported()
            require(method.isStatic && method.typeAsString == "Button" && method.typeParameters.isEmpty() &&
                method.parameters.map { it.typeAsString } == listOf("Screen", "String"))
            return method
        }
        val outer = resolver(find)
        val body = outer.statements()
        require(body.size == 2)
        val text = body[0].variable()
        val translated = text.initializer.orElse(null) as? MethodCallExpr ?: unsupported()
        val translator = type.getMethodsByName(translated.nameAsString).singleOrNull() ?: unsupported()
        require(text.typeAsString == "String" && !translated.scope.isPresent && !translated.typeArguments.isPresent &&
            translated.arguments.firstOrNull()?.name(outer.parameters[1].nameAsString) == true &&
            translator.isPrivate && translator.isStatic && translator.typeAsString == "String" &&
            translator.parameters.size == translated.arguments.size && translator.parameters.all { it.typeAsString == "String" } &&
            outer.findAll(AssignExpr::class.java).isEmpty())
        val pass = (body[1] as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: unsupported()
        val inner = resolver(pass)
        require(inner.isPrivate && pass.arguments[0].name(outer.parameters[0].nameAsString) && pass.arguments[1].name(text.nameAsString))
        val statements = inner.statements()
        require(statements.size == 3 && statements.last() is ThrowStmt)
        val children = statements[0].variable()
        require(children.typeAsString == "List<? extends GuiEventListener>" &&
            children.initializer.orElse(null)?.call("children", 0)?.scope?.orElse(null)?.name(inner.parameters[0].nameAsString) == true)
        val loop = statements[1] as? ForEachStmt ?: unsupported()
        val child = loop.variable.variables.singleOrNull() ?: unsupported()
        require(child.typeAsString == "GuiEventListener" && loop.iterable.name(children.nameAsString))
        val test = (loop.body as? BlockStmt)?.statements?.singleOrNull() as? IfStmt ?: unsupported()
        val and = test.condition as? BinaryExpr ?: unsupported()
        val match = and.left as? InstanceOfExpr ?: unsupported()
        val bound = match.pattern.orElse(null) as? TypePatternExpr ?: unsupported()
        require(!test.elseStmt.isPresent && and.operator == BinaryExpr.Operator.AND &&
            match.expression.name(child.nameAsString) && bound.typeAsString == "Button")
        val eq = and.right.call("equals", 1)
        require(eq.scope.orElse(null)?.name(inner.parameters[1].nameAsString) == true &&
            eq.arguments[0].call("getString", 0).scope.orElse(null)?.call("getMessage", 0)?.scope?.orElse(null)
                ?.name(bound.nameAsString) == true)
        val result = (test.thenStmt as? BlockStmt)?.statements?.singleOrNull() as? ReturnStmt ?: unsupported()
        require(result.expression.orElse(null)?.name(bound.nameAsString) == true)
    }

    private fun query(unit: CompilationUnit, call: MethodCallExpr, plan: Plan): Edit {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: unsupported()
        val screen = plan.owner.substringAfterLast('.')
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: unsupported()
        require(method.parent() === type && method.isStatic && !call.findAncestor(LambdaExpr::class.java).isPresent &&
            type.findAll(TypeDeclaration::class.java).size == 1 && type.findAll(TypeParameter::class.java).isEmpty() &&
            unit.imports.none { it.isStatic || it.isAsterisk } &&
            unit.imports.map { it.nameAsString }.containsAll(setOf(BUTTON, GAME, SCREEN, LIST, EVENT)) &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == screen } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString == screen })
        val receiver = call.call("getTooltip", 0).scope.orElse(null) as? NameExpr ?: unsupported()
        val check = call.parent() as? BinaryExpr ?: unsupported()
        require(check.operator == BinaryExpr.Operator.NOT_EQUALS && check.left === call && check.right is NullLiteralExpr &&
            check.tokenRange.orElseThrow().none { it.category.isComment })
        val use = check.parent()
        val argument = if (use is BinaryExpr) {
            val enabled = use.left as? FieldAccessExpr ?: unsupported()
            require(use.operator == BinaryExpr.Operator.AND && use.right === check &&
                enabled.scope.name(receiver.nameAsString) && enabled.nameAsString == "active")
            use
        } else check
        val test = argument.parent() as? MethodCallExpr ?: unsupported()
        val assertion = type.getMethodsByName(test.nameAsString).singleOrNull() ?: unsupported()
        require(test.arguments.firstOrNull() === argument && !test.scope.isPresent && !test.typeArguments.isPresent &&
            test.parent() is ExpressionStmt && test.parent()?.parent() === method.body.orElse(null) &&
            assertion.isPrivate && assertion.isStatic && assertion.type.isVoidType &&
            assertion.parameters.firstOrNull()?.typeAsString == "boolean")
        val variable = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == receiver.nameAsString }
            ?: unsupported()
        val find = variable.initializer.orElse(null) as? MethodCallExpr ?: unsupported()
        require(variable.typeAsString == "Button" && find.arguments.size == 2 &&
            (find.arguments[1] as? StringLiteralExpr)?.value in plan.labels)
        lookup(type, find)
        val current = find.arguments[0] as? FieldAccessExpr ?: unsupported()
        val game = method.parameters.singleOrNull { current.scope.name(it.nameAsString) } ?: unsupported()
        require(current.nameAsString == "screen" && game.typeAsString == "Minecraft")
        val body = method.statements()
        val location = body.indexOfFirst { it === variable.parent()?.parent() }
        require(location > 0 && body.getOrNull(location + 1)?.findAll(MethodCallExpr::class.java)?.any { it === call } == true &&
            method.findAll(AssignExpr::class.java).none {
                it.target.findAll(NameExpr::class.java).any { n -> n.name(receiver.nameAsString) || n.name(game.nameAsString) } ||
                    it.target.findAll(FieldAccessExpr::class.java).any { field -> field.nameAsString == "screen" }
            } && method.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf(
                "addWidget", "addRenderableWidget", "addRenderableOnly", "removeWidget", "clearWidgets", "setOverlay"
            ) } && method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "children" }.all {
                (it.parent() as? MethodCallExpr)?.nameAsString == "stream"
            })
        val switch = body.take(location).flatMap { it.findAll(MethodCallExpr::class.java) }.lastOrNull {
            it.nameAsString == "setScreen" || it.scope.orElse(null)?.name(screen) == true && it.nameAsString in plan.factories
        } ?: unsupported()
        require(switch.scope.orElse(null)?.name(screen) == true && switch.parent()?.parent() === method.body.orElse(null))
        return Edit(check, "$screen.modporterHasHint(" + receiver.raw() + ")")
    }

    private fun peer(unit: CompilationUnit, code: String, plan: Plan): List<Edit> {
        val screen = plan.owner.substringAfterLast('.')
        val authoredRows = Forge1192MenuRows.ownsFreshGeometry(unit, code)
        require(Forge1192MenuRows.independent(unit, setOf(screen)) {
                localRow(unit, it) || it.nameAsString in setOf("setX", "setY", "setWidth") && authoredRows
            } &&
            unit.findAll(SimpleName::class.java).none { it.identifier == "modporterHasHint" } &&
            unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in setOf("getTooltip", "tooltip") } &&
            unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "tooltip" })
        require(unit.imports.none { it.name.identifier == screen && (it.nameAsString != plan.owner || it.isStatic || it.isAsterisk) })
        for (token in unit.findAll(SimpleName::class.java).filter { it.identifier == screen }) {
            require(unit.imports.any { it.nameAsString == plan.owner } ||
                unit.packageDeclaration.orElse(null)?.nameAsString == plan.owner.substringBeforeLast('.'))
            when (val use = token.parent()) {
                is ClassOrInterfaceType -> require((use.parent() as? InstanceOfExpr)?.pattern?.isPresent == false)
                is NameExpr -> {
                    val call = use.parent() as? MethodCallExpr ?: unsupported()
                    require(call.scope.orElse(null) === use && !call.typeArguments.isPresent &&
                        (call.nameAsString to call.arguments.size) in plan.exports)
                }
                else -> unsupported()
            }
        }
        return unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getTooltip" }.map { query(unit, it, plan) }
    }

    private const val READER = """public static boolean modporterHasHint(Button control) {
        return java.util.Objects.requireNonNull(control) instanceof ModPortButton nativeControl && nativeControl.hint != null;
    }

    """

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult {
        val main = root.resolve("src/main/java")
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { "GuiGraphics" in it && "Button" in it && "setTooltip" in it && "Screen" in it }
        val none = PassResult(name, emptyList())
        if (candidates.isEmpty()) return none
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        fun parsed(code: String) = parser.parse(code).takeIf { it.isSuccessful }?.result?.orElse(null)
        fun hold(path: Path, reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, 1, reason)))
        val plans = linkedMapOf<Path, Plan>()
        for ((file, source) in candidates) {
            val unit = parsed(source) ?: return hold(file, "Unparsed paged control source")
            val type = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                .singleOrNull { it.extendedTypes.singleOrNull()?.asString() == "Screen" } ?: continue
            if (!claims(unit, type)) continue
            if (!Forge1192MenuRows.stringsOnly(unit, source)) return hold(file, "Unproved encoded control source")
            val plan = try {
                Page(unit, type).inspect(source)
            } catch (_: IllegalArgumentException) {
                return hold(file, "Keep eager hints, activation and every freshly published page control together")
            }
            if (file != main.resolve(plan.owner.replace('.', '/') + ".java")) return hold(file, "Unproved page owner")
            plans[file] = plan
        }
        val first = plans.keys.firstOrNull() ?: return none
        if (plans.size != 1) return hold(first, "Ambiguous paged lookup owner")
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold(first, "Open paged control graph")
        if (graph.filterKeys { it.startsWith(main) } != input) return hold(first, "Control graph changed during inspection")
        val page = plans.getValue(first)
        val edits = linkedMapOf<Path, List<Edit>>()
        for ((file, source) in graph) if (file != first) {
            val unit = parsed(source) ?: return hold(file, "Unparsed paged control peer")
            if (!Forge1192MenuRows.stringsOnly(unit, source)) return hold(file, "Unproved encoded control peer")
            val changes = try {
                peer(unit, source, page)
            } catch (_: IllegalArgumentException) {
                return hold(file, "Unproved paged control consumer, concrete dispatch, mutation or hint lookup")
            }
            if (changes.isNotEmpty()) {
                if (!file.startsWith(main)) return hold(file, "A paged hint lookup is outside main")
                edits[file] = changes
            }
        }
        val body = input.getValue(first)
        val newline = if ("\r\n" in body) "\r\n" else "\n"
        edits[first] = if (edits.isEmpty()) page.edits else page.edits.map {
            if (it.node is AnnotationExpr) Edit(it.node, READER.replace("\n", newline) + it.replacement) else it
        }
        val extra = owners.filter { it.startsWith("java.lang.") }.map { it.substringAfterLast('.') }
        val pkg = page.owner.substringBeforeLast('.')
        Forge1192NativeOwnerCensus.conflict(root, owners + extra.map { "$pkg.$it" })?.let { return hold(first, it) }
        val output = try {
            edits.mapValues { (path, list) -> applyEdits(input.getValue(path), list) }
        } catch (_: IllegalArgumentException) {
            return hold(first, "Unproved paged control span")
        }
        if (output.values.any { parsed(it) == null }) return hold(first, "Unparsed paged control postimage")
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, output))
            return hold(first, "Paged control sources changed during publication")
        return PassResult(name, output.map { (path, code) ->
            Change(path, edits.getValue(path).minOf { it.node.begin.orElseThrow().line },
                "Preserve paged actions, eager hint state, visual captions and observable hint presence",
                input.getValue(path), code, Confidence.HIGH, ID)
        })
    }
}
