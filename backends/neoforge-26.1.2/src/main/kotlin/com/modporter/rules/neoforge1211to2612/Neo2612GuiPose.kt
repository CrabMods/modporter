package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.types.ResolvedType
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * The GUI pose. 1.21.1 `GuiGraphics#pose()` was a 3D `PoseStack` (GuiGraphics.java:112-114) whose z ordered GUI geometry by
 * depth: GUI render types test depth LEQUAL (RenderType.java:698-707 `gui`, the CompositeState default at :1336;
 * RenderStateShard.java:264-266, 424-436) and items draw 150 above their pose (GuiGraphics.java:824). 26.1.2
 * `GuiGraphicsExtractor#pose()` is a 2D `Matrix3x2fStack` (GuiGraphicsExtractor.java:139-141); GUI pipelines carry no depth
 * test (RenderPipelines.java:132-137) and an element is drawn above every earlier element it intersects
 * (GuiRenderState.java:97-140, nodes drawn bottom-up, :238-258).
 *
 * - `pushPose`/`popPose` are `pushMatrix`/`popMatrix` of the same 2D affine part.
 * - `translate(x, y, z)` with z provably 0 and `scale(x, y, z)` with z provably 1 leave every depth unchanged: their 2D
 *   part is `translate(x, y)`/`scale(x, y)` (a double overload's arguments are narrowed as 1.21.1 PoseStack did).
 * - `scale(x, y, z)` with z a positive constant, or the same read as x or y (a uniform factor), is `scale(x, y)` when only
 *   flat GUI quads and glyphs are drawn until the pose is popped in the same block: their only depth is the 0.03
 *   text-shadow offset (1.21.1 Font.java:36), whose order a positive factor keeps (a uniform run-time factor gets a
 *   platform note: vanilla 26.1.2 moved its own uniform GUI scale to 2D, SplashRenderer 1.21.1:30, 26.1.2:37).
 * - `mulPose(Axis.ZP/ZN.rotationDegrees(a) | rotation(a))` rotates in the screen plane: `rotate(radians)` with the radians
 *   Axis computes (Axis.java:12-13, :21-23); platform note for the sin/cos versus quaternion rounding, as vanilla moved its own GUI
 *   rotations (SplashRenderer 1.21.1:27, 26.1.2:36).
 * - An item overlay outside decorators (an item draw, then push, translate(x, y, 200), flat draws, pop) is the vanilla
 *   decoration raise over the item just drawn ([itemOverlays]).
 * - A local holding the pose (`PoseStack p = graphics.pose();`) is the same stack object: it becomes a Matrix3x2fStack
 *   local when every use is one of the operations above.
 * - A z raise is an ordering effect. Inside a NeoForge item decorator it is proven exact only as the vanilla decoration
 *   raise: [DECORATION_RAISE] (1.21.1 GuiGraphics.renderItemDecorations drew the stack count 200 above the slot pose,
 *   GuiGraphics.java:857-888, as the IItemDecorator javadoc states; the decorator runs right after it, :886, with the
 *   slot's pose). Such a decorator pushes, raises by exactly 200, draws only flat GUI quads and glyphs on the default GUI
 *   render types (directly or through private/static/final project helpers) and pops in the same block with no early
 *   exit: every pixel it draws then covers the item (a standard block item model, 0.625 scale rotated, reaches at most
 *   150 + 8.7), the vanilla bar and cooldown overlays (no depth write, `gui_overlay`, RenderType.java:708-718) and the
 *   count text (equal depth, LEQUAL, drawn earlier), exactly as 26.1.2 stacks the decorator's later-submitted elements
 *   above the vanilla decorations it now submits first (GuiGraphicsExtractor.java:874-883). A decorator draw outside such
 *   a raise was hidden behind the item in 1.21.1 and is drawn over it in 26.1.2: it fails closed.
 * - The decorator's `RenderSystem.enableDepthTest/disableDepthTest` toggled 1.21.1 global state only: each GuiGraphics
 *   fill/text flush re-enabled the depth test (GuiGraphics.java:120-124) and its render type set its own (RenderStateShard
 *   .java:428-437), and ItemDecoratorHandler restored the whole GL state after the decorators (1.21.1
 *   ItemDecoratorHandler.java:52-66, backupGlState/restoreGlState). 26.1.2 has neither the calls nor a GUI depth test,
 *   so the statements go.
 *
 * Platform (noted per decorator): relative to content drawn later in the frame and to item models reaching above the
 * raise, the decoration stacks as vanilla's own count text does, which 26.1.2 moved from depth to submission order.
 * Every other use of the GUI pose (other z values, out-of-plane rotations, `last()`, a pose passed on) fails closed with
 * the 1.21.1 depth effect it would lose.
 */
internal class Neo2612GuiPose(private val types: TypeSolver, private val fileOf: (CompilationUnit) -> String) {
    companion object {
        const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
        const val ITEM_DECORATOR = "net.neoforged.neoforge.client.IItemDecorator"
        const val REGISTER_DECORATIONS = "net.neoforged.neoforge.client.event.RegisterItemDecorationsEvent"
        const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private val DECORATOR_PARAMETERS = listOf(GUI_GRAPHICS, "net.minecraft.client.gui.Font", "net.minecraft.world.item.ItemStack", "int", "int")
        private val DEPTH_TOGGLES = setOf("enableDepthTest", "disableDepthTest")
        /** 1.21.1 GuiGraphics draws of flat quads or glyphs at the pose's own z, by their overloads without RenderType, z or blitOffset. */
        private val FLAT_SIGNATURES = mapOf(
            "hLine" to setOf("int,int,int,int"), "vLine" to setOf("int,int,int,int"),
            "fill" to setOf("int,int,int,int,int"), "fillGradient" to setOf("int,int,int,int,int,int"),
            "renderOutline" to setOf("int,int,int,int,int"),
            "drawString" to setOf("Font,String,int,int,int", "Font,String,int,int,int,boolean", "Font,String,float,float,int,boolean",
                "Font,FormattedCharSequence,int,int,int", "Font,FormattedCharSequence,int,int,int,boolean", "Font,FormattedCharSequence,float,float,int,boolean",
                "Font,Component,int,int,int", "Font,Component,int,int,int,boolean"),
            "drawCenteredString" to setOf("Font,String,int,int,int", "Font,Component,int,int,int", "Font,FormattedCharSequence,int,int,int"),
            "drawWordWrap" to setOf("Font,FormattedText,int,int,int,int"),
            "blitSprite" to setOf("ResourceLocation,int,int,int,int"),
            "blit" to setOf("ResourceLocation,int,int,int,int,int,int", "ResourceLocation,int,int,float,float,int,int,int,int",
                "ResourceLocation,int,int,int,int,float,float,int,int,int,int"))
        val FLAT_DRAWS = FLAT_SIGNATURES.keys
        /** 1.21.1 GuiGraphics reads that draw nothing (GuiGraphics.java:104-110). */
        val QUERIES = setOf("guiWidth", "guiHeight")
        const val DECORATION_RAISE = 200.0
        const val AXIS = "com.mojang.math.Axis"
        private const val FLYWHEEL_TRANSFORM = "dev.engine_room.flywheel.lib.transform."
        private const val CATNIP_ELEMENTS = "net.createmod.catnip.gui.element."
        /**
         * 1.21.1 GuiGraphics item draws at the pose's own depth (GuiGraphics.java:790-812: player, level and seed passed on,
         * the model 150 above the pose, :823); `renderItem(ItemStack, int, int, int, int)` adds a z `guiOffset` (:798, :823)
         * and is not among them.
         */
        private val ITEM_DRAWS = mapOf("renderItem" to setOf("ItemStack,int,int", "ItemStack,int,int,int", "LivingEntity,ItemStack,int,int,int"),
            "renderFakeItem" to setOf("ItemStack,int,int", "ItemStack,int,int,int"))
        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(GUI_GRAPHICS, ITEM_DECORATOR, REGISTER_DECORATIONS)
    }

    /** A proven decoration raise: `g.pose().pushPose(); g.pose().translate(x, y, 200); <inner> g.pose().popPose();`. */
    private class Region(val push: MethodCallExpr, val translate: MethodCallExpr, val pop: MethodCallExpr, val inner: List<Statement>)

    val notes = mutableListOf<ReportNote>()

    private fun line(node: Node) = node.range.map { it.begin.line }.orElse(0)

    private fun parseInteger(text: String): Double? {
        val value = text.replace("_", "").lowercase().removeSuffix("l")
        return runCatching {
            when {
                value.startsWith("0x") -> java.lang.Long.parseLong(value.substring(2), 16).toDouble()
                value.startsWith("0b") -> java.lang.Long.parseLong(value.substring(2), 2).toDouble()
                value.length > 1 && value.startsWith("0") -> java.lang.Long.parseLong(value.substring(1), 8).toDouble()
                else -> java.lang.Long.parseLong(value).toDouble()
            }
        }.getOrNull()
    }

    /** A source-constant number: literals, signs, casts and static final fields with constant initializers. */
    private fun numeric(expression: Expression, depth: Int = 0): Double? {
        if (depth > 8) return null
        return when (expression) {
            is IntegerLiteralExpr -> parseInteger(expression.value)
            is LongLiteralExpr -> parseInteger(expression.value)
            is DoubleLiteralExpr -> expression.value.replace("_", "").trimEnd('f', 'F', 'd', 'D').toDoubleOrNull()
            is EnclosedExpr -> numeric(expression.inner, depth + 1)
            is UnaryExpr -> when (expression.operator) {
                UnaryExpr.Operator.MINUS -> numeric(expression.expression, depth + 1)?.let { -it }
                UnaryExpr.Operator.PLUS -> numeric(expression.expression, depth + 1)
                else -> null
            }
            is CastExpr -> if (expression.type.isPrimitiveType && expression.type.asPrimitiveType().type in
                setOf(PrimitiveType.Primitive.FLOAT, PrimitiveType.Primitive.DOUBLE)) numeric(expression.expression, depth + 1) else null
            is NameExpr, is FieldAccessExpr -> {
                val declaration = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull()
                if (declaration == null || !declaration.isField || !declaration.asField().isStatic) return null
                val node = declaration.asField().toAst().orElse(null)
                val variable = (node as? FieldDeclaration)?.variables?.singleOrNull { it.nameAsString == declaration.name } ?: node as? VariableDeclarator
                val field = variable?.findAncestor(FieldDeclaration::class.java)?.orElse(null)
                if (field == null || !field.isFinal) null else variable.initializer.orElse(null)?.let { numeric(it, depth + 1) }
            }
            else -> null
        }
    }

    private fun lineage(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Set<String> =
        runCatching { type.allAncestors.map { it.qualifiedName }.toSet() + type.qualifiedName }.getOrDefault(setOf(type.qualifiedName))

    private fun qualifiedName(type: ResolvedType?): String? = type?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName

    /** The functional interface a lambda or method reference is converted to, where its context names it. */
    private fun target(expression: Expression): String? = runCatching {
        when (val parent = expression.parentNode.orElse(null)) {
            is VariableDeclarator -> if (parent.initializer.orElse(null) === expression) qualifiedName(parent.type.resolve()) else null
            is CastExpr -> qualifiedName(parent.type.resolve())
            is MethodCallExpr -> {
                val index = parent.arguments.indexOfFirst { it === expression }
                if (index < 0) null else {
                    val method = Neo2612Resolution.method(parent, types)
                    if (method.hasVariadicParameter() && index >= method.numberOfParams - 1) null else qualifiedName(method.getParam(index).type)
                }
            }
            is ObjectCreationExpr -> {
                val index = parent.arguments.indexOfFirst { it === expression }
                if (index < 0) null else qualifiedName(parent.resolve().getParam(index).type)
            }
            is AssignExpr -> if (parent.value === expression) qualifiedName(parent.target.calculateResolvedType()) else null
            else -> null
        }
    }.getOrNull()

    /** Whether [method] implements IItemDecorator#render; null when its class does not resolve but its shape is that method's. */
    private fun isDecoratorMethod(method: MethodDeclaration): Boolean? {
        if (method.nameAsString != "render" || method.parameters.size != 5 || method.isStatic || !method.body.isPresent) return false
        val owner = when (val parent = method.parentNode.orElse(null)) {
            is ClassOrInterfaceDeclaration -> runCatching { lineage(parent.resolve()) }.getOrNull()
            is ObjectCreationExpr -> runCatching { lineage(parent.type.resolve().asReferenceType().typeDeclaration.orElseThrow()) }.getOrNull()
            else -> null
        } ?: return if (method.parameters.map { it.type.asString().substringAfterLast('.') } == DECORATOR_PARAMETERS.map { it.substringAfterLast('.') }) null else false
        if (ITEM_DECORATOR !in owner) return false
        val parameters = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull()
        return parameters == DECORATOR_PARAMETERS
    }

    /**
     * A flat draw at the pose's own z on the default GUI render types (1.21.1 GuiGraphics.java:126-152, 187-251, 253-341,
     * 382-393, 490-560): an explicit RenderType may carry any depth function and a z or blitOffset argument adds depth of
     * its own, so only the overloads without either qualify.
     */
    private fun flatDraw(call: MethodCallExpr): Boolean {
        if (call.nameAsString !in FLAT_DRAWS) return false
        val parameters = runCatching {
            val resolved = Neo2612Resolution.method(call, types)
            if (resolved.declaringType().qualifiedName != GUI_GRAPHICS) return false
            (0 until resolved.numberOfParams).joinToString(",") { resolved.getParam(it).type.describe().substringAfterLast('.') }
        }.getOrNull() ?: return false
        return parameters in FLAT_SIGNATURES.getValue(call.nameAsString)
    }

    private fun usesAsGui(body: Node, name: String): Boolean = body.findAll(NameExpr::class.java).any { use ->
        use.nameAsString == name && (use.parentNode.orElse(null) as? MethodCallExpr)?.let { call ->
            call.scope.orElse(null) === use && (call.nameAsString == "pose" || call.nameAsString in FLAT_DRAWS)
        } == true
    }

    /** Statement `g.pose().<name>(...)` as its pose operation call, or null. */
    private fun poseStatement(statement: Statement, graphics: String, name: String): MethodCallExpr? {
        val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        val pose = call.scope.orElse(null) as? MethodCallExpr ?: return null
        val receiver = pose.scope.orElse(null) as? NameExpr ?: return null
        return call.takeIf { it.nameAsString == name && pose.nameAsString == "pose" && pose.arguments.isEmpty() && receiver.nameAsString == graphics }
    }

    /** Whether [node] sits in a lambda or anonymous class nested inside [owner] (a deferred use). */
    private fun deferred(node: Node, owner: Node): Boolean = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
        .takeWhile { it !== owner }.any { it is LambdaExpr || it is ObjectCreationExpr && it.anonymousClassBody.isPresent || it is ClassOrInterfaceDeclaration }

    /** Why the [index]th argument of [call] (a GUI graphics handed to a helper) may do more than flat draws, or null. */
    private fun helperRefusal(call: MethodCallExpr, index: Int, depth: Int, seen: MutableSet<String>): String? {
        if (depth > 6) return "`$call` nests GUI helpers deeper than this proof follows"
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return "`$call` does not resolve"
        val declaration = resolved.toAst().orElse(null) as? MethodDeclaration ?: return "`$call` hands the GUI graphics to a method outside the project"
        if (!(declaration.isStatic || declaration.isPrivate || declaration.isFinal)) return "`$call` hands the GUI graphics to an overridable method"
        if (!seen.add(resolved.qualifiedSignature)) return null
        val body = declaration.body.orElse(null) ?: return "`$call` hands the GUI graphics to a method without a body"
        if (index >= declaration.parameters.size || declaration.getParameter(index).isVarArgs) return "`$call` passes the GUI graphics through a variable arity parameter"
        val name = declaration.getParameter(index).nameAsString
        if (body.findAll(Parameter::class.java).any { it.nameAsString == name } || body.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }) return "`${declaration.nameAsString}` rebinds its GUI graphics parameter `$name`"
        for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
            if (deferred(use, body)) return "`${declaration.nameAsString}` captures its GUI graphics in a lambda or class"
            when (val parent = use.parentNode.orElse(null)) {
                is MethodCallExpr -> when {
                    parent.scope.orElse(null) === use && (parent.nameAsString in QUERIES || flatDraw(parent)) -> Unit
                    parent.scope.orElse(null) === use -> return "`$parent` in `${declaration.nameAsString}` is not a flat GUI draw"
                    else -> helperRefusal(parent, parent.arguments.indexOfFirst { it === use }, depth + 1, seen)?.let { return it }
                }
                else -> return "`${declaration.nameAsString}` uses its GUI graphics as `$parent`"
            }
        }
        return null
    }

    /**
     * The statements that may leave [inner] (statements of [block]) early: a return or throw, and a break, continue or
     * yield whose loop or switch is not itself inside them (a labeled one may target any statement and counts as leaving).
     */
    private fun exits(inner: List<Statement>, block: BlockStmt): List<Statement> = inner.flatMap { it.findAll(Statement::class.java) }.filter { exit ->
        exit is ReturnStmt || exit is ThrowStmt ||
            exit is BreakStmt && exit.label.isPresent || exit is ContinueStmt && exit.label.isPresent ||
            (exit is BreakStmt || exit is ContinueStmt || exit is YieldStmt) &&
            generateSequence(exit.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== block }
                .none { it is ForStmt || it is ForEachStmt || it is WhileStmt || it is DoStmt || it is SwitchStmt || it is SwitchExpr }
    }

    /** Whether [statement] is `RenderSystem.<name>()` as a statement. */
    private fun depthToggle(statement: Statement?, name: String): Boolean {
        val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        if (call.nameAsString != name || call.arguments.isNotEmpty()) return false
        return runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == RENDER_SYSTEM
    }

    /** Whether [statement] is a 1.21.1 GuiGraphics item draw at the pose's own depth through [graphics] ([ITEM_DRAWS]). */
    private fun itemDraw(statement: Statement, graphics: String): Boolean {
        val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != graphics || call.nameAsString !in ITEM_DRAWS) return false
        val parameters = runCatching {
            val resolved = Neo2612Resolution.method(call, types)
            if (resolved.declaringType().qualifiedName != GUI_GRAPHICS) return false
            (0 until resolved.numberOfParams).joinToString(",") { resolved.getParam(it).type.describe().substringAfterLast('.') }
        }.getOrNull() ?: return false
        return parameters in ITEM_DRAWS.getValue(call.nameAsString)
    }

    /**
     * Why the draws of a raised region (statements [inner], drawing through [graphics]) may be more than flat GUI quads and
     * glyphs at the raised depth, or null. Pose operations other than [allowed] fail: they would move the raise itself.
     */
    private fun flatRegion(inner: List<Statement>, graphics: String, allowed: List<MethodCallExpr>): String? {
        for (statement in inner) for (use in statement.findAll(NameExpr::class.java).filter { it.nameAsString == graphics }) {
            if (deferred(use, statement)) return "`${use.parentNode.orElse(use)}` at line ${line(use)} defers a GUI draw into a lambda or class"
            val parent = use.parentNode.orElse(null)
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "pose" && parent.arguments.isEmpty() -> {
                    val operation = (parent.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === parent }
                    if (operation == null || allowed.none { it === operation }) {
                        return "`${operation ?: parent.parentNode.orElse(parent)}` at line ${line(parent)} moves the GUI pose inside the raise"
                    }
                }
                parent is MethodCallExpr && parent.scope.orElse(null) === use && (parent.nameAsString in QUERIES || flatDraw(parent)) -> Unit
                parent is MethodCallExpr && parent.scope.orElse(null) === use ->
                    return "`$parent` at line ${line(parent)} is not a flat GUI draw (items, explicit render types and z or blitOffset arguments carry depth of their own)"
                parent is MethodCallExpr -> helperRefusal(parent, parent.arguments.indexOfFirst { it === use }, 0, mutableSetOf())?.let { return "$it (line ${line(parent)})" }
                else -> return "`$parent` at line ${line(use)} uses the GUI graphics beyond flat draws"
            }
        }
        return null
    }

    /**
     * Item overlays outside item decorators: `<item draw>; [RenderSystem.disableDepthTest();] g.pose().pushPose();
     * g.pose().translate(x, y, 200); <flat draws> g.pose().popPose(); [RenderSystem.enableDepthTest();]` in one block,
     * with no other use of `g` between the item draw and the push. This is the vanilla decoration raise (1.21.1
     * GuiGraphics.java:857-888) over an item the code has just drawn at the pose's own depth: the item's model lies 150
     * above the pose (GuiGraphics.java:823), within 8.66 of it for a block model in the GUI display transform (a unit cube
     * scaled 0.625 and rotated, times 16), so every flat quad and glyph raised by 200 covers it and everything else drawn
     * before it below that depth, exactly as 26.1.2 stacks the overlay's later elements above every earlier element they
     * intersect (GuiRenderState.java:97-140). The adjacent depth toggles were 1.21.1 global state that the default GUI
     * render types and each flush reset (RenderStateShard.java:424-436, GuiGraphics.java:120-124); 26.1.2 has no GUI depth.
     * Platform (noted): against content drawn later in the frame below z 200, and earlier above it, the overlay stacks by
     * submission as vanilla's own decorations do in 26.1.2.
     */
    private fun itemOverlays(unit: CompilationUnit, skip: List<Node>, file: String, regions: MutableList<Region>,
                             toggles: MutableList<ExpressionStmt>, failures: MutableList<String>) {
        for (statement in unit.findAll(ExpressionStmt::class.java)) {
            if (skip.any { it === statement || it.isAncestorOf(statement) }) continue
            val translate = statement.expression as? MethodCallExpr ?: continue
            if (translate.nameAsString != "translate" || translate.arguments.size != 3) continue
            val pose = translate.scope.orElse(null) as? MethodCallExpr ?: continue
            val graphics = (pose.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
            if (poseStatement(statement, graphics, "translate") == null || numeric(translate.getArgument(2)) != DECORATION_RAISE) continue
            if (runCatching { Neo2612Resolution.method(pose, types).declaringType().qualifiedName }.getOrNull() != GUI_GRAPHICS) continue
            val block = statement.parentNode.orElse(null) as? BlockStmt ?: continue
            val index = block.statements.indexOfFirst { it === statement }
            val push = if (index > 0) poseStatement(block.statements[index - 1], graphics, "pushPose") else null
            if (push == null) continue
            // The item draw this raise covers: back from the push, past one depth toggle and statements not using `g`.
            var before = index - 2
            val disable = block.statements.getOrNull(before)?.takeIf { depthToggle(it, "disableDepthTest") }
            if (disable != null) before--
            while (before >= 0 && !itemDraw(block.statements[before], graphics) &&
                block.statements[before].findAll(NameExpr::class.java).none { it.nameAsString == graphics }) before--
            if (before < 0 || !itemDraw(block.statements[before], graphics)) continue
            val where = "item overlay at $file:${line(translate)}"
            val popIndex = (index + 1 until block.statements.size).firstOrNull { poseStatement(block.statements[it], graphics, "popPose") != null }
            if (popIndex == null) { failures += "$where: the raise has no matching pop in its block"; continue }
            val inner = block.statements.subList(index + 1, popIndex).toList()
            val exit = exits(inner, block).firstOrNull()
            if (exit != null) { failures += "$where: the raise may be left early (`$exit`)"; continue }
            val refusal = flatRegion(inner, graphics, emptyList())
            if (refusal != null) { failures += "$where: $refusal"; continue }
            regions += Region(push, translate, poseStatement(block.statements[popIndex], graphics, "popPose")!!, inner)
            disable?.let { toggles += it as ExpressionStmt }
            block.statements.getOrNull(popIndex + 1)?.takeIf { depthToggle(it, "enableDepthTest") }?.let { toggles += it as ExpressionStmt }
            notes += ReportNote("GUI pose", "`$file:${line(translate)}` item overlay: flat draws raised by exactly the vanilla decoration raise (z 200, " +
                "1.21.1 GuiGraphics.java:857-888) over the item drawn just before at line ${line(block.statements[before])} (model within 150 + 8.66, " +
                "GuiGraphics.java:823) cover it as 26.1.2 stacks the later elements above it (GuiRenderState.java:97-140); the 2D part of the pose is kept" +
                (if (disable == null) "" else "; the adjacent RenderSystem depth toggles are removed (1.21.1 global state the GUI render types and each flush " +
                    "reset, GuiGraphics.java:120-124; 26.1.2 has no GUI depth test)") + ". Platform: against content drawn later in the frame below z 200, " +
                "and earlier above it, the overlay stacks by submission as vanilla's own decorations do in 26.1.2")
        }
    }

    /** The decoration raises of [body] and its removable depth toggles, or the reasons it is not provably exact. */
    private fun decorator(owner: Node, body: Node, graphics: String, file: String, regions: MutableList<Region>,
                          toggles: MutableList<ExpressionStmt>, failures: MutableList<String>) {
        val where = "item decorator at $file:${line(owner)}"
        if (body.findAll(Parameter::class.java).any { it.nameAsString == graphics } || body.findAll(VariableDeclarator::class.java).any { it.nameAsString == graphics }) {
            failures += "$where rebinds the name of its GUI graphics `$graphics`"; return
        }
        val own = mutableListOf<Region>()
        val local = mutableListOf<String>()
        for (statement in body.findAll(ExpressionStmt::class.java)) {
            val translate = poseStatement(statement, graphics, "translate") ?: continue
            val block = statement.parentNode.orElse(null) as? BlockStmt
            val index = block?.statements?.indexOfFirst { it === statement } ?: -1
            val push = if (block != null && index > 0) poseStatement(block.statements[index - 1], graphics, "pushPose") else null
            val raise = if (translate.arguments.size == 3) numeric(translate.getArgument(2)) else null
            if (push == null || raise != DECORATION_RAISE) {
                local += "`$translate` at line ${line(translate)} is not the vanilla decoration raise (a push followed by a z translation of exactly 200)"; continue
            }
            val popIndex = (index + 1 until block!!.statements.size).firstOrNull { poseStatement(block.statements[it], graphics, "popPose") != null }
            if (popIndex == null) { local += "the raise at line ${line(translate)} has no matching pop in its block"; continue }
            val inner = block.statements.subList(index + 1, popIndex).toList()
            val exits = exits(inner, block)
            if (exits.isNotEmpty()) { local += "the raise at line ${line(translate)} may be left early (`${exits.first()}`)"; continue }
            own += Region(push, translate, poseStatement(block.statements[popIndex], graphics, "popPose")!!, inner)
        }
        val regionOps = own.flatMap { listOf(it.push, it.translate, it.pop) }
        for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == graphics }) {
            if (deferred(use, body)) { local += "`${use.parentNode.orElse(use)}` at line ${line(use)} defers a GUI draw into a lambda or class"; continue }
            val parent = use.parentNode.orElse(null)
            val inRaise = own.any { region -> region.inner.any { it === use || it.isAncestorOf(use) } }
            val hidden = "draws outside a vanilla decoration raise: 1.21.1 hid it behind the item (depth LEQUAL below the item's z 150), 26.1.2 draws it over the item"
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "pose" && parent.arguments.isEmpty() -> {
                    val operation = (parent.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === parent }
                    if (operation == null || regionOps.none { it === operation }) {
                        local += "`${operation ?: parent.parentNode.orElse(parent)}` at line ${line(parent)} uses the GUI pose outside a vanilla decoration raise"
                    }
                }
                parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString in QUERIES -> Unit
                parent is MethodCallExpr && parent.scope.orElse(null) === use && flatDraw(parent) ->
                    if (!inRaise) local += "`$parent` at line ${line(parent)} $hidden"
                parent is MethodCallExpr && parent.scope.orElse(null) === use ->
                    local += "`$parent` at line ${line(parent)} is not a flat GUI draw whose depth relation is proven"
                parent is MethodCallExpr -> {
                    if (!inRaise) local += "`$parent` at line ${line(parent)} hands the GUI graphics to a helper that $hidden"
                    else helperRefusal(parent, parent.arguments.indexOfFirst { it === use }, 0, mutableSetOf())?.let { local += "$it (line ${line(parent)})" }
                }
                else -> local += "`$parent` at line ${line(use)} uses the decorator's GUI graphics beyond flat draws"
            }
        }
        for (call in body.findAll(MethodCallExpr::class.java).filter { it.nameAsString in DEPTH_TOGGLES && it.arguments.isEmpty() }) {
            val resolved = runCatching { call.resolve() }.getOrNull()
            if (resolved == null || resolved.declaringType().qualifiedName != RENDER_SYSTEM) continue
            val statement = call.parentNode.orElse(null) as? ExpressionStmt
            if (statement == null) local += "`${call.parentNode.orElse(call)}` at line ${line(call)} uses a depth toggle as a value" else toggles += statement
        }
        if (local.isNotEmpty()) { failures += "$where: ${local.joinToString("; ")}"; return }
        regions += own
        if (own.isNotEmpty() || toggles.isNotEmpty()) notes += ReportNote("GUI pose", "`$file:${line(owner)}` item decorator: ${own.size} draw block(s) raised by " +
            "exactly the vanilla decoration raise (z 200, 1.21.1 GuiGraphics.java:862, IItemDecorator javadoc) with flat draws only, so they cover the item, " +
            "the vanilla bar/cooldown overlays and the count text as 26.1.2 stacks the decorator's later elements above them (GuiGraphicsExtractor.java:874-883, " +
            "GuiRenderState.java:97-140); the 2D part of the pose is kept" + (if (toggles.isEmpty()) "" else "; ${toggles.size} RenderSystem depth toggle(s) " +
            "removed (1.21.1 global state that each GuiGraphics flush and render type reset, GuiGraphics.java:120-124, and ItemDecoratorHandler restored; " +
            "26.1.2 has no GUI depth test)") + ". Platform: against content drawn later in the frame and item models reaching above z 200 the decoration " +
            "stacks like vanilla's own count text, which 26.1.2 moved from depth to submission order")
    }

    fun plan(unit: CompilationUnit, reviewedPoseMethods: Set<MethodDeclaration> = emptySet()): List<() -> Unit> {
        val file = fileOf(unit)
        val failures = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        val regions = mutableListOf<Region>()
        val decoratorBodies = mutableListOf<Node>()
        // Item decorators: classes and anonymous classes implementing IItemDecorator, and lambdas converted to it.
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            when (isDecoratorMethod(method)) {
                false -> continue
                null -> {
                    failures += "`${method.declarationAsString}` at $file:${line(method)}: its class does not resolve, so whether it is an item " +
                        "decorator, whose drawing order 26.1.2 changed, is unproven"
                    continue
                }
                true -> Unit
            }
            val toggles = mutableListOf<ExpressionStmt>()
            decorator(method, method.body.get(), method.getParameter(0).nameAsString, file, regions, toggles, failures)
            decoratorBodies += method.body.get()
            toggles.forEach { statement -> actions += { statement.remove() } }
        }
        for (lambda in unit.findAll(LambdaExpr::class.java)) {
            if (lambda.parameters.size != 5) continue
            val target = target(lambda)
            if (target == null) {
                if (usesAsGui(lambda.body, lambda.getParameter(0).nameAsString)) {
                    failures += "lambda at $file:${line(lambda)} draws through its first parameter, but the interface it implements is not typed: " +
                        "whether it is an item decorator, whose drawing order 26.1.2 changed, is unproven"
                }
                continue
            }
            if (target != ITEM_DECORATOR) continue
            val toggles = mutableListOf<ExpressionStmt>()
            decorator(lambda, lambda.body, lambda.getParameter(0).nameAsString, file, regions, toggles, failures)
            decoratorBodies += lambda.body
            toggles.forEach { statement -> actions += { statement.remove() } }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (target(reference) == ITEM_DECORATOR) {
                failures += "`$reference` at $file:${line(reference)} is an item decorator method reference; its drawing order needs the decorator proof on its body"
            }
        }
        // Item overlays raised by the decoration raise outside decorators.
        val overlayToggles = mutableListOf<ExpressionStmt>()
        itemOverlays(unit, decoratorBodies, file, regions, overlayToggles, failures)
        overlayToggles.forEach { statement -> actions += { statement.remove() } }
        // 1.21.1 renderItem(ItemStack, int, int, int seed, int guiOffset) raised the model by guiOffset (GuiGraphics.java:798,
        // :823); 26.1.2 item/fakeItem take no depth (GuiGraphicsExtractor.java:832-868).
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "renderItem" && it.arguments.size == 5 }) {
            val parameters = runCatching {
                val resolved = Neo2612Resolution.method(call, types)
                if (resolved.declaringType().qualifiedName != GUI_GRAPHICS) null
                else (0 until resolved.numberOfParams).joinToString(",") { resolved.getParam(it).type.describe().substringAfterLast('.') }
            }.getOrNull()
            if (parameters == "ItemStack,int,int,int,int") failures += "`$call` at $file:${line(call)} raises the item model by its guiOffset in z " +
                "(1.21.1 GuiGraphics.java:798, :823); 26.1.2 GuiGraphicsExtractor#item takes no depth (GuiGraphicsExtractor.java:832-840) and stacks by submission"
        }
        val regionTranslates = IdentityHashMap<MethodCallExpr, Boolean>().apply { regions.forEach { put(it.translate, true) } }
        for (pose in unit.findAll(MethodCallExpr::class.java)) {
            if (pose.nameAsString != "pose" || pose.arguments.isNotEmpty() || !pose.scope.isPresent) continue
            if (reviewedPoseMethods.any { it.isAncestorOf(pose) }) continue
            // An untyped receiver is left alone: no 1.21.1 PoseStack member of the GUI pose compiles against 26.1.2
            // Matrix3x2fStack (no pushPose/popPose/mulPose/last, translate and scale take two floats), so the target
            // compiler rejects whatever this rule does not prove.
            val owner = runCatching { Neo2612Resolution.method(pose, types).declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner != GUI_GRAPHICS) continue
            // A decorator's pose operations were proven (or refused) with its body.
            val inDecorator = decoratorBodies.any { it === pose || it.isAncestorOf(pose) }
            val operation = (pose.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === pose }
            if (operation == null) {
                if (inDecorator) continue
                val declarator = (pose.parentNode.orElse(null) as? VariableDeclarator)?.takeIf { it.initializer.orElse(null) === pose }
                if (declarator != null && declarator.parentNode.orElse(null) is VariableDeclarationExpr) alias(declarator, file, actions, failures)
                else failures += "the 1.21.1 GUI PoseStack `$pose` at $file:${line(pose)} is used as `${pose.parentNode.orElse(pose)}`: a 3D pose " +
                    "kept, passed on or read has no proven 26.1.2 Matrix3x2fStack counterpart"
                continue
            }
            val (action, failure) = planOperation(operation, regionTranslates.containsKey(operation), file)
            action?.let { actions += it }
            // A decorator's refusals were reported with its body.
            if (failure != null && !inDecorator) failures += failure
        }
        for (draw in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" && it.arguments.size == 1 }) {
            if (catnipItemDraw(draw)) actions += { draw.setName("submit") }
        }
        require(failures.isEmpty()) { failures.joinToString("; ") }
        return actions
    }

    /** The 2D form of one 1.21.1 GUI PoseStack operation, or why it has none ([raised]: a proven decoration raise). */
    private fun planOperation(operation: MethodCallExpr, raised: Boolean, file: String): Pair<(() -> Unit)?, String?> {
        val where = "`$operation` at $file:${line(operation)}"
        return when {
            operation.nameAsString == "pushPose" && operation.arguments.isEmpty() -> ({ operation.setName("pushMatrix"); Unit } to null)
            operation.nameAsString == "popPose" && operation.arguments.isEmpty() -> ({ operation.setName("popMatrix"); Unit } to null)
            operation.nameAsString == "translate" && operation.arguments.size == 3 -> {
                val z = numeric(operation.getArgument(2))
                if (z == 0.0 || raised) planar(operation) to null
                else null to "$where raises GUI geometry by ${z ?: "a run-time"} in z: 1.21.1 ordered it by depth, 26.1.2 by submission, and no " +
                    "proof here shows both orders agree"
            }
            operation.nameAsString == "scale" && operation.arguments.size == 3 -> {
                val depth = operation.getArgument(2)
                val z = numeric(depth)
                // A uniform factor: the depth argument is the same effect-free read as the x or y factor.
                val uniform = z == null && effectFree(depth) &&
                    (depth.toString() == operation.getArgument(0).toString() || depth.toString() == operation.getArgument(1).toString())
                when {
                    z == 1.0 -> planar(operation) to null
                    z != null && z > 0.0 || uniform -> {
                        val refusal = depthScaleScope(operation)
                        if (refusal != null) null to "$where scales GUI depth by `$depth`: $refusal"
                        else {
                            notes += ReportNote("GUI pose", "`$file:${line(operation)}` `$operation`: 2D scale. Until the pose is popped only flat GUI quads " +
                                "and glyphs are drawn, whose only depth is the 0.03 text-shadow offset (1.21.1 Font.java:36, :194-198, :216-221); " +
                                if (uniform) "for a positive factor their order is unchanged. Platform: a non-positive run-time factor `$depth` would have " +
                                    "put 1.21.1 text behind its own shadow; vanilla 26.1.2 moved its own uniform GUI scale to the 2D matrix the same way " +
                                    "(SplashRenderer 1.21.1:30, 26.1.2:37)"
                                else "the positive factor $z keeps their order")
                            planar(operation) to null
                        }
                    }
                    else -> null to "$where scales GUI depth by ${z ?: "the run-time factor `$depth`"}, which is neither 1, a positive constant nor " +
                        "the uniform x/y factor: a non-positive depth factor reverses 1.21.1 depth order (text behind its shadow, Font.java:36), " +
                        "which 26.1.2 has no counterpart for"
                }
            }
            operation.nameAsString == "mulPose" && operation.arguments.size == 1 -> {
                val radians = zRotation(operation.getArgument(0))
                if (radians == null) null to "$where rotates the GUI pose by `${operation.getArgument(0)}`, which is not an Axis.ZP/ZN rotation in the " +
                    "screen plane: 26.1.2 GUI geometry is 2D (Matrix3x2fStack, GuiGraphicsExtractor.java:139-141) and has no out-of-plane or " +
                    "arbitrary-quaternion counterpart (3D content takes a picture-in-picture renderer)"
                else {
                    notes += ReportNote("GUI pose", "`$file:${line(operation)}` `$operation`: Matrix3x2fStack#rotate by the same radians 1.21.1 " +
                        "Axis#rotationDegrees/rotation computes (Axis.java:12-13, :21-23). Platform: the 2D rotation is built from sin/cos instead of the " +
                        "quaternion, a float rounding difference; vanilla 26.1.2 moved its own GUI rotations the same way (SplashRenderer 1.21.1:27, " +
                        "26.1.2:36; GuiGraphicsExtractor map decorations)")
                    ({ operation.setName("rotate"); operation.setArguments(NodeList(radians())); Unit } to null)
                }
            }
            operation.nameAsString == "last" && operation.arguments.isEmpty() ->
                null to "$where reads the GUI pose's 3D matrices (PoseStack#last) to place vertices directly: 26.1.2 has no 3D GUI pose and draws " +
                    "through GuiRenderState elements (GuiGraphicsExtractor.java:139-141), so the vertices have no exact counterpart"
            else -> null to "$where: PoseStack#${operation.nameAsString} of the GUI pose has no proven 2D (Matrix3x2fStack) counterpart"
        }
    }

    /** Reads, literals, `this` and field chains: dropping such an argument drops no evaluation effect. */
    private fun effectFree(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr, is LiteralExpr -> true
        is FieldAccessExpr -> effectFree(expression.scope)
        is EnclosedExpr -> effectFree(expression.inner)
        is CastExpr -> effectFree(expression.expression)
        is UnaryExpr -> expression.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) && effectFree(expression.expression)
        else -> false
    }

    /**
     * An `Axis.ZP`/`Axis.ZN` quaternion (`rotationDegrees(a)` or `rotation(a)`, 1.21.1 Axis.java:12-13, :21-23) as the builder of
     * the radians of the same rotation in the screen plane: `rotationDegrees` multiplies the float angle by
     * `(float) (Math.PI / 180.0)` and ZN negates it, as Axis does. Null for any other quaternion.
     */
    private fun zRotation(argument: Expression): (() -> Expression)? {
        val call = argument as? MethodCallExpr ?: return null
        if (call.nameAsString !in setOf("rotationDegrees", "rotation") || call.arguments.size != 1) return null
        if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != AXIS) return null
        val field = runCatching {
            when (val axis = call.scope.orElse(null)) {
                is FieldAccessExpr -> axis.resolve()
                is NameExpr -> axis.resolve()
                else -> null
            }
        }.getOrNull() ?: return null
        if (!field.isField || field.asField().declaringType().qualifiedName != AXIS || field.name !in setOf("ZP", "ZN")) return null
        val negative = field.name == "ZN"
        val degrees = call.nameAsString == "rotationDegrees"
        return {
            var radians: Expression = CastExpr(PrimitiveType.floatType(), EnclosedExpr(call.getArgument(0)))
            if (degrees) radians = BinaryExpr(EnclosedExpr(radians), StaticJavaParser.parseExpression("(float) (Math.PI / 180.0)"), BinaryExpr.Operator.MULTIPLY)
            if (negative) radians = UnaryExpr(EnclosedExpr(radians), UnaryExpr.Operator.MINUS)
            radians
        }
    }

    /** The graphics name and the local aliases of its pose for a pose operation `g.pose().op(...)` or `p.op(...)`, or null. */
    private fun poseReceivers(operation: MethodCallExpr): Pair<String, Set<String>>? {
        val root = generateSequence(operation.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is MethodDeclaration || it is LambdaExpr || it is com.github.javaparser.ast.body.ConstructorDeclaration || it is com.github.javaparser.ast.body.InitializerDeclaration }
            ?: return null
        fun graphicsOf(initializer: Expression?): String? = (initializer as? MethodCallExpr)?.takeIf { it.nameAsString == "pose" && it.arguments.isEmpty() }
            ?.scope?.orElse(null)?.let { it as? NameExpr }?.nameAsString
        val graphics = when (val scope = operation.scope.orElse(null)) {
            is MethodCallExpr -> graphicsOf(scope)
            is NameExpr -> root.findAll(VariableDeclarator::class.java).filter { it.nameAsString == scope.nameAsString }
                .singleOrNull()?.let { graphicsOf(it.initializer.orElse(null)) }
            else -> null
        } ?: return null
        val aliases = root.findAll(VariableDeclarator::class.java).filter { graphicsOf(it.initializer.orElse(null)) == graphics }.map { it.nameAsString }.toSet()
        return graphics to aliases
    }

    /**
     * Why the depth factor of [operation] (a `scale` of the GUI pose) could be observed before the pose is popped, or null:
     * up to the pop matching it in the same block, the graphics may only draw flat GUI quads and glyphs (directly or
     * through private/static/final project helpers), and the scope may not be left early.
     */
    private fun depthScaleScope(operation: MethodCallExpr): String? {
        val statement = operation.parentNode.orElse(null) as? ExpressionStmt ?: return "its result is used as a value"
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return "it is not a statement of a block"
        val (graphics, aliases) = poseReceivers(operation) ?: return "its receiver is neither a GUI graphics' pose nor a local holding it"
        fun poseOperation(node: Statement): String? {
            val call = (node as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            val scope = call.scope.orElse(null)
            val onPose = scope is MethodCallExpr && scope.nameAsString == "pose" && scope.arguments.isEmpty() &&
                (scope.scope.orElse(null) as? NameExpr)?.nameAsString == graphics || scope is NameExpr && scope.nameAsString in aliases
            return if (onPose) call.nameAsString else null
        }
        fun count(node: Statement, name: String) = node.findAll(Statement::class.java).count { poseOperation(it) == name }
        val index = block.statements.indexOfFirst { it === statement }
        var depth = 0
        var end = -1
        for (i in index + 1 until block.statements.size) {
            val next = block.statements[i]
            when (poseOperation(next)) {
                "pushPose" -> depth++
                "popPose" -> if (depth == 0) { end = i; break } else depth--
                else -> if (count(next, "pushPose") != count(next, "popPose")) return "`$next` at line ${line(next)} pushes and pops the pose unevenly"
            }
        }
        if (end < 0) return "the pose is not popped later in the same block, so the depth factor outlives the proof"
        val scope = block.statements.subList(index + 1, end).toList()
        val exit = exits(scope, block).firstOrNull()
        if (exit != null) return "the scope may be left early (`$exit`) with the depth factor in place"
        for (next in scope) for (use in next.findAll(NameExpr::class.java).filter { it.nameAsString == graphics }) {
            if (deferred(use, next)) return "`${use.parentNode.orElse(use)}` at line ${line(use)} defers a GUI draw into a lambda or class"
            val parent = use.parentNode.orElse(null)
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "pose" && parent.arguments.isEmpty() -> Unit
                parent is MethodCallExpr && parent.scope.orElse(null) === use && (parent.nameAsString in QUERIES || flatDraw(parent)) -> Unit
                parent is MethodCallExpr && parent.scope.orElse(null) === use ->
                    return "`$parent` at line ${line(parent)} draws under the depth factor with depth of its own (items, explicit render types, z or blitOffset arguments)"
                parent is MethodCallExpr -> helperRefusal(parent, parent.arguments.indexOfFirst { it === use }, 0, mutableSetOf())?.let { return "$it (line ${line(parent)})" }
                else -> return "`$parent` at line ${line(use)} uses the GUI graphics beyond flat draws"
            }
        }
        return null
    }

    /**
     * A local holding the GUI pose (`PoseStack p = graphics.pose();`) names the same stack object in both versions: it
     * becomes a Matrix3x2fStack local when every use of it is an operation with a 2D form above; anything else (passing
     * it on, `last()`, rebinding) fails closed.
     */
    private fun alias(declarator: VariableDeclarator, file: String, actions: MutableList<() -> Unit>, failures: MutableList<String>) {
        val name = declarator.nameAsString
        val where = "the 1.21.1 GUI PoseStack local `$name` at $file:${line(declarator)}"
        val block = (declarator.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) as? BlockStmt
        if (block == null) { failures += "$where is not declared in a block"; return }
        if (block.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } != 1 || block.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            block.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }) {
            failures += "$where is rebound or shadowed in its block"; return
        }
        val type = declarator.type
        if (!type.isVarType && runCatching { type.resolve().describe() }.getOrNull() != "com.mojang.blaze3d.vertex.PoseStack") {
            failures += "$where is declared as `$type`, not PoseStack"; return
        }
        val own = mutableListOf<() -> Unit>()
        val refusals = mutableListOf<String>()
        val orderedItemPair = catnipItemPair(declarator, block, file, own)
        for (use in block.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
            val call = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
            if (call == null) {
                val transform = planarFlywheel(use, file)
                if (transform != null) own += transform
                else refusals += "`${use.parentNode.orElse(use)}` at line ${line(use)} passes it on or reads it"
                continue
            }
            val (action, failure) = if (orderedItemPair.any { it === call }) planar(call) to null else planOperation(call, false, file)
            action?.let { own += it }
            failure?.let { refusals += it }
        }
        if (refusals.isNotEmpty()) { failures += "$where: ${refusals.joinToString("; ")}"; return }
        if (!type.isVarType) actions += { declarator.setType(StaticJavaParser.parseType("org.joml.Matrix3x2fStack")) }
        actions += own
    }

    /** Match the two isolated Catnip item draws of an icon, with the second half-sized and above the first. */
    private fun catnipItemPair(declarator: VariableDeclarator, block: BlockStmt, file: String,
                               actions: MutableList<() -> Unit>): List<MethodCallExpr> {
        val pose = declarator.initializer.orElse(null) as? MethodCallExpr ?: return emptyList()
        val graphics = (pose.scope.orElse(null) as? NameExpr)?.nameAsString ?: return emptyList()
        val tail = block.statements.takeLast(12)
        if (tail.size != 12) return emptyList()
        fun call(index: Int): MethodCallExpr? = (tail[index] as? ExpressionStmt)?.expression as? MethodCallExpr
        fun operation(index: Int, name: String, count: Int) = call(index)?.takeIf {
            it.nameAsString == name && it.arguments.size == count &&
                (it.scope.orElse(null) as? NameExpr)?.nameAsString == declarator.nameAsString
        }
        fun item(index: Int): Boolean = call(index)?.let { draw ->
            draw.nameAsString == "render" && (draw.arguments.singleOrNull() as? NameExpr)?.nameAsString == graphics && catnipItemDraw(draw)
        } == true
        if (listOf(0, 2, 6).any { operation(it, "pushPose", 0) == null } ||
            listOf(5, 10, 11).any { operation(it, "popPose", 0) == null } || !item(4) || !item(9)) return emptyList()
        val outer = operation(1, "translate", 3) ?: return emptyList()
        val first = operation(3, "translate", 3) ?: return emptyList()
        val second = operation(7, "translate", 3) ?: return emptyList()
        val scale = operation(8, "scale", 3) ?: return emptyList()
        if (numeric(outer.getArgument(2)) != 0.0 || numeric(first.getArgument(2)) != 0.0 ||
            numeric(second.getArgument(2)) != 100.0 || scale.arguments.any { numeric(it) != 0.5 }) return emptyList()
        val prefix = block.statements.dropLast(12)
        if (prefix.flatMap { it.findAll(NameExpr::class.java) }.any { it.nameAsString == graphics && it !== pose.scope.orElse(null) }) return emptyList()
        val toggle = prefix.lastOrNull()?.takeIf { depthToggle(it, "enableDepthTest") }
        toggle?.let { actions += { it.remove() } }
        notes += ReportNote("GUI pose", "`$file:${line(second)}` keeps the two 2D item poses. Catnip 1.21.1's item renderer adds local z=100; " +
            "the original nested half scale and +100 put the second icon's item plane at z=150, above the first at z=100. " +
            "Catnip's 26.1.2 item submission retains the same overlay order through GuiRenderState.java:97-140.")
        return listOf(second, scale)
    }

    /** Flywheel's PoseTransformStack forwards these planar operations to the same wrapped stack in order. */
    private fun planarFlywheel(use: NameExpr, file: String): (() -> Unit)? {
        val factory = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (factory.nameAsString != "of" || factory.arguments.singleOrNull() !== use) return null
        val source = runCatching { Neo2612Resolution.method(factory, types) }.getOrNull() ?: return null
        if (!source.isStatic || source.declaringType().qualifiedName != FLYWHEEL_TRANSFORM + "TransformStack" ||
            source.getParam(0).type.describe() != "com.mojang.blaze3d.vertex.PoseStack" ||
            factory.scope.orElse(null)?.toString()?.let { it != "TransformStack" && it != FLYWHEEL_TRANSFORM + "TransformStack" } == true) return null
        val operations = generateSequence(factory) { node ->
            (node.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === node }
        }.drop(1).toList()
        if (operations.isEmpty() || operations.last().parentNode.orElse(null) !is ExpressionStmt) return null
        val edits = mutableListOf<() -> Unit>()
        for (operation in operations) {
            val bound = runCatching { Neo2612Resolution.method(operation, types) }.getOrNull() ?: return null
            val owner = bound.declaringType().qualifiedName
            when {
                operation.nameAsString == "rotateZDegrees" && operation.arguments.size == 1 &&
                    owner == FLYWHEEL_TRANSFORM + "Rotate" && bound.getParam(0).type.describe() == "float" -> edits += {
                    val angle = CastExpr(PrimitiveType.floatType(), EnclosedExpr(operation.getArgument(0)))
                    val factor = StaticJavaParser.parseExpression<Expression>("(float) (Math.PI / 180.0)")
                    operation.setName("rotate").setArguments(NodeList(BinaryExpr(EnclosedExpr(angle), factor, BinaryExpr.Operator.MULTIPLY)))
                }
                operation.nameAsString == "translate" && operation.arguments.size == 3 && numeric(operation.getArgument(2)) == 0.0 &&
                    owner in setOf(FLYWHEEL_TRANSFORM + "Translate", FLYWHEEL_TRANSFORM + "PoseTransformStack") -> edits += planar(operation)
                else -> return null
            }
        }
        notes += ReportNote("GUI pose", "`$file:${line(factory)}` preserves the Flywheel translation and Z-rotation order on the 2D stack. " +
            "Platform: Matrix3x2f rotations use sine/cosine, as vanilla's migrated GUI rotation does.")
        return {
            check(factory.replace(use.clone())) { "The source GUI transform wrapper was detached before migration" }
            edits.forEach { it() }
        }
    }

    /** Catnip's item element now extracts the item with the current 2D pose through submit. */
    private fun catnipItemDraw(draw: MethodCallExpr): Boolean = runCatching {
        val operation = Neo2612Resolution.method(draw, types)
        if (!operation.declaringType().qualifiedName.startsWith(CATNIP_ELEMENTS) ||
            operation.getParam(0).type.describe() != GUI_GRAPHICS) return@runCatching false
        val scope = draw.scope.orElse(null) as? MethodCallExpr ?: return@runCatching false
        val factory = if (scope.nameAsString == "at" && scope.arguments.size == 2 &&
            Neo2612Resolution.method(scope, types).declaringType().qualifiedName == CATNIP_ELEMENTS + "AbstractRenderElement") {
            scope.scope.orElse(null) as? MethodCallExpr ?: return@runCatching false
        } else scope
        if (factory.nameAsString != "of" || factory.arguments.size != 1) return@runCatching false
        val bound = Neo2612Resolution.method(factory, types)
        bound.isStatic && bound.declaringType().qualifiedName == CATNIP_ELEMENTS + "GuiGameElement" &&
            bound.getParam(0).type.describe() in setOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.level.ItemLike")
    }.getOrDefault(false)

    /** `translate/scale(x, y, z)` as its 2D part; 1.21.1 PoseStack's double overload narrowed each argument to float. */
    private fun planar(operation: MethodCallExpr): () -> Unit {
        val parameters = runCatching {
            val resolved = Neo2612Resolution.method(operation, types)
            (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
        }.getOrNull()
        require(parameters == listOf("float", "float", "float") || parameters == listOf("double", "double", "double")) {
            "`$operation` binds no PoseStack (float|double)x3 overload: $parameters"
        }
        val narrow = parameters!!.first() == "double"
        return {
            val (x, y) = operation.getArgument(0) to operation.getArgument(1)
            fun planarArgument(argument: Expression): Expression =
                if (narrow) CastExpr(PrimitiveType.floatType(), EnclosedExpr(argument)) else argument
            operation.setArguments(NodeList(planarArgument(x), planarArgument(y)))
        }
    }
}
