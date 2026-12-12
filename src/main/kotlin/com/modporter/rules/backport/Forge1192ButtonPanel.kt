package com.modporter.rules.backport

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter

/** Recognize a closed grid, not an arbitrary Button builder or Tooltip value.
 * The press method is private and called only by this builder. The value it
 * receives really is the widget created here, including on an exceptional
 * hint replacement. No new press handler or server packet is synthesized. */
internal object Forge1192ButtonPanel {
    private const val button = "net.minecraft.client.gui.components.Button"
    private const val hint = "net.minecraft.client.gui.components.Tooltip"
    private const val game = "net.minecraft.client.Minecraft"
    private const val narration = "net.minecraft.client.gui.narration.NarrationElementOutput"
    private val required = setOf(button, hint, game)
    val owners = required + setOf(narration, "net.minecraft.client.gui.components.events.GuiEventListener",
        "net.minecraft.client.gui.narration.NarratedElementType", "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent",
        "net.minecraft.client.renderer.GameRenderer", "net.minecraft.client.renderer.MultiBufferSource",
        "net.minecraft.util.FormattedCharSequence", "net.minecraft.Util", "net.minecraft.util.Mth",
        "net.minecraftforge.client.ForgeHooksClient", "com.mojang.blaze3d.vertex.Tesselator",
        "com.mojang.blaze3d.systems.RenderSystem", "java.util.ArrayList", "java.util.List", "java.util.stream.Collectors",
        "java.lang.Math", "java.lang.Integer", "java.lang.Double", "java.lang.Override")
    private val bridgeNames = setOf("ModPortHint", "ModPortPending", "ModPortButton", "ModPortLayout")
    private val reserved = bridgeNames + setOf("java", "net", "com", "PoseStack", "GuiGraphics", "font", "title",
        "width", "height", "itemRenderer", "Component", "ItemStack", "Screen", "Button", "Tooltip", "Minecraft",
        "NarrationElementOutput", "Math", "Double", "Integer", "Override")
    private val callbacks = setOf("setFocused", "getFocused", "children", "mouseClicked", "mouseReleased", "keyReleased",
        "renderWithTooltip", "hasShiftDown", "fillGradient", "renderBackground", "addRenderableWidget", "getRectangle")

    private fun MethodCallExpr.local() = !scope.isPresent && !typeArguments.isPresent
    private fun MethodDeclaration.calls() = findAll(MethodCallExpr::class.java)
    private fun MethodDeclaration.statements() = body.orElse(null)?.statements.orEmpty()
    private fun MethodDeclaration.returning() =
        (statements().singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr

    data class Grid(val changes: List<Pair<Node, String>>)

    fun inspect(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): Grid? {
        val imports = unit.imports.associateBy { it.name.identifier }
        if (imports.size != unit.imports.size || required.any { imports[it.substringAfterLast('.')]?.nameAsString != it } ||
            imports.keys.any { it in bridgeNames || it in setOf("PoseStack", "Math", "Integer", "Double", "Override", "NarrationElementOutput") } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(SimpleName::class.java).any { it.identifier in bridgeNames || it.identifier.startsWith("modporter") } ||
            unit.findAll(TypeParameter::class.java).isNotEmpty() || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            type.methods.any { it.nameAsString in callbacks } || type.isAbstract || type.annotations.isNotEmpty() ||
            type.members.size != type.fields.size + type.methods.size + 1) return null
        val methods = type.methods
        fun method(name: String) = methods.singleOrNull { it.nameAsString == name }
        val frame = method("render") ?: return null
        val init = method("init") ?: return null
        val keys = method("keyPressed") ?: return null
        if (!init.isProtected || !init.type.isVoidType || init.parameters.isNotEmpty() ||
            !keys.isPublic || !keys.type.isPrimitiveType || keys.typeAsString != "boolean" ||
            keys.parameters.map { it.typeAsString } != listOf("int", "int", "int") ||
            methods.filterNot { it.isPrivate }.toSet() != setOf(init, frame, keys) ||
            listOf(init, keys).any { it.annotations.singleOrNull()?.toString() != "@Override" || it.isStatic }) return null
        val calls = type.findAll(MethodCallExpr::class.java)
        val parent = calls.singleOrNull { it.nameAsString == "keyPressed" } ?: return null
        if (parent.scope.orElse(null)?.isSuperExpr != true || parent.typeArguments.isPresent ||
            parent.parentNode.orElse(null) !is ReturnStmt || keys.calls().none { it === parent } ||
            parent.arguments.map { it.toString() } != keys.parameters.map { it.nameAsString }) return null
        val builder = calls.singleOrNull { it.nameAsString == "builder" } ?: return null
        if (builder.scope.orElse(null)?.toString() != "Button" || builder.arguments.size != 2 ||
            builder.typeArguments.isPresent) return null
        fun step(from: MethodCallExpr, name: String, args: Int): MethodCallExpr? {
            val next = from.parentNode.orElse(null) as? MethodCallExpr ?: return null
            return next.takeIf { it.scope.orElse(null) === from && it.nameAsString == name &&
                it.arguments.size == args && !it.typeArguments.isPresent }
        }
        val pos = step(builder, "pos", 2) ?: return null
        val size = step(pos, "size", 2) ?: return null
        val tip = step(size, "tooltip", 1) ?: return null
        val build = step(tip, "build", 0) ?: return null
        if (build.allContainedComments.isNotEmpty()) return null
        fun dimension(expr: Expression): Int? {
            if (expr is IntegerLiteralExpr) return expr.value.toIntOrNull()
            val id = (expr as? NameExpr)?.nameAsString ?: return null
            val field = type.fields.singleOrNull { it.variables.singleOrNull()?.nameAsString == id && it.isStatic && it.isFinal }
                ?: return null
            return (field.variables.single().initializer.orElse(null) as? IntegerLiteralExpr)?.value?.toIntOrNull()
        }
        if ((dimension(size.arguments[0]) ?: return null) !in 40..200 || dimension(size.arguments[1]) != 20) return null
        val widget = build.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val maker = widget.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val create = maker.statements()
        if (widget.typeAsString != "Button" || !maker.isPrivate || maker.isStatic || !maker.type.isVoidType ||
            create.size != 3 || widget.findAncestor(ExpressionStmt::class.java).orElse(null) !== create.first() ||
            calls.count { it.nameAsString == "addRenderableWidget" } != 1) return null
        val visible = (create[1] as? ExpressionStmt)?.expression as? AssignExpr ?: return null
        val add = (create[2] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (visible.operator != AssignExpr.Operator.ASSIGN || visible.target.toString() != widget.nameAsString + ".active" ||
            !add.local() || add.nameAsString != "addRenderableWidget" || add.arguments.singleOrNull()?.toString() != widget.nameAsString ||
            maker.findAll(NameExpr::class.java).count { it.nameAsString == widget.nameAsString } != 2 ||
            init.statements().isEmpty() || init.statements().any { statement ->
                val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr
                call == null || !call.local() || call.nameAsString != maker.nameAsString || call.arguments.size != maker.parameters.size
            }) return null
        val caption = builder.arguments[0] as? MethodCallExpr ?: return null
        val factory = tip.arguments[0] as? MethodCallExpr ?: return null
        val action = builder.arguments[1] as? LambdaExpr ?: return null
        val press = action.expressionBody.orElse(null) as? MethodCallExpr ?: return null
        val pressed = action.parameters.singleOrNull() ?: return null
        val key = factory.arguments.singleOrNull() as? NameExpr ?: return null
        val option = maker.parameters.singleOrNull { it.nameAsString == key.nameAsString } ?: return null
        if (!caption.local() || !factory.local() || !press.local() || !pressed.type.isUnknownType ||
            press.arguments.map { it.toString() } != listOf(pressed.nameAsString, key.nameAsString) ||
            caption.arguments.singleOrNull()?.toString() != key.nameAsString) return null
        val label = method(caption.nameAsString) ?: return null
        val tooltip = method(factory.nameAsString) ?: return null
        val click = method(press.nameAsString) ?: return null
        val kind = option.typeAsString
        if (!click.isPrivate || click.isStatic || !click.type.isVoidType ||
            click.parameters.map { it.typeAsString } != listOf("Button", kind) ||
            calls.count { it.nameAsString == click.nameAsString } != 1 ||
            label.typeAsString != "Component" || tooltip.typeAsString != "Tooltip" ||
            listOf(tooltip, label).any { !it.isPrivate || it.parameters.singleOrNull()?.typeAsString != kind } ||
            unit.findAll(MethodReferenceExpr::class.java).isNotEmpty()) return null
        val make = tooltip.returning() ?: return null
        val text = make.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (make.nameAsString != "create" || make.scope.orElse(null)?.toString() != "Tooltip" ||
            make.typeArguments.isPresent || text.scope.orElse(null)?.toString() != "Component" ||
            text.nameAsString !in setOf("literal", "translatable") || text.arguments.size != 1 ||
            type.findAll(NameExpr::class.java).count { it.nameAsString == "Tooltip" } != 1 ||
            type.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "Tooltip" } != 1 ||
            type.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "Button" } != 2) return null
        val last = click.statements().takeLast(2)
        if (last.size != 2 || click.findAll(NameExpr::class.java).count {
                it.nameAsString == click.parameters[0].nameAsString } != 2) return null
        val set = (last[1] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        for ((statement, name, helper) in listOf(Triple(last[0], "setMessage", label), Triple(last[1], "setTooltip", tooltip))) {
            val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            val arg = call.arguments.singleOrNull() as? MethodCallExpr ?: return null
            if (call.nameAsString != name || call.scope.orElse(null)?.toString() != click.parameters[0].nameAsString ||
                call.typeArguments.isPresent || !arg.local() || arg.nameAsString != helper.nameAsString ||
                arg.arguments.singleOrNull()?.toString() != click.parameters[1].nameAsString) return null
        }
        if (calls.count { it.nameAsString == "setTooltip" } != 1 ||
            calls.count { it.nameAsString == tooltip.nameAsString } != 2 ||
            calls.count { it.nameAsString == "tooltip" } != 1 ||
            calls.count { it.nameAsString == maker.nameAsString } != init.statements().size) return null
        val seq = builder.arguments + pos.arguments + size.arguments + tip.arguments
        val printed = seq.joinToString(", ") { it.toString() }
        val scope = set.scope.orElseThrow()
        val changes = listOf<Pair<Node, String>>(
            imports.getValue("Tooltip").name to narration,
            build to "modporterButton($printed)",
            set.name to "modporterHint",
            scope to "((ModPortButton) $scope)",
            tooltip.type to "ModPortHint",
            make to "new ModPortHint($text)",
            parent to "modporterKey(" + parent.arguments.joinToString(", ") + ")")
        return Grid(changes)
    }

    /** The only additional peer use admitted is an immediately installed,
     * non-anonymous screen (never a method reference or an inferred render). */
    fun installed(unit: CompilationUnit, owner: String): Boolean {
        val name = owner.substringAfterLast('.')
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val imported = unit.imports.filter { it.name.identifier == name }
        if (unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.imports.singleOrNull { it.name.identifier == "Minecraft" }?.nameAsString != game ||
            (if (imported.isEmpty()) pkg != owner.substringBeforeLast('.') else imported.singleOrNull()?.nameAsString != owner) ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "Minecraft" } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == "Minecraft" } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "Minecraft" } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == "Minecraft" }) return false
        val uses = unit.findAll(SimpleName::class.java).filter { it.identifier == name }
        if (uses.isEmpty()) return false
        return uses.all { token ->
            val type = token.parentNode.orElse(null) as? ClassOrInterfaceType ?: return@all false
            val ctor = type.parentNode.orElse(null) as? ObjectCreationExpr ?: return@all false
            val set = ctor.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            !type.scope.isPresent && ctor.arguments.size == 1 && !ctor.anonymousClassBody.isPresent &&
                set.nameAsString == "setScreen" && set.arguments.singleOrNull() === ctor &&
                set.scope.orElse(null)?.toString() == "Minecraft.getInstance()" && !set.typeArguments.isPresent &&
                set.parentNode.orElse(null) is ExpressionStmt
        }
    }
}
