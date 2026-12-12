package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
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
import java.nio.file.Path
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
internal class Neo2612GuiPose(
    private val project: Path,
    private val types: TypeSolver,
    private val units: List<CompilationUnit> = emptyList(),
    private val fileOf: (CompilationUnit) -> String
) {
    companion object {
        const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
        const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        const val ITEM_DECORATOR = "net.neoforged.neoforge.client.IItemDecorator"
        const val REGISTER_DECORATIONS = "net.neoforged.neoforge.client.event.RegisterItemDecorationsEvent"
        const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val QUATERNIONF = "org.joml.Quaternionf"
        private const val MATRIX4F = "org.joml.Matrix4f"
        private const val ENTITY_RENDER_DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
        private const val BUFFER_UPLOADER = "com.mojang.blaze3d.vertex.BufferUploader"
        private const val MATRIX3X2F_STACK = "org.joml.Matrix3x2fStack"
        private const val GUI_EXTRACTOR = "net.minecraft.client.gui.GuiGraphicsExtractor"
        private val QUAD_IMPORTS = setOf(
            BUFFER_UPLOADER,
            "net.minecraft.client.renderer.GameRenderer",
            "com.mojang.blaze3d.vertex.Tesselator",
            "com.mojang.blaze3d.vertex.BufferBuilder",
            "com.mojang.blaze3d.vertex.DefaultVertexFormat",
            "com.mojang.blaze3d.vertex.VertexFormat",
            MATRIX4F,
            RENDER_SYSTEM,
            "com.mojang.blaze3d.platform.Lighting",
            ENTITY_RENDER_DISPATCHER
        )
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
        private val NON_TEXT_FLAT_DRAWS = setOf("hLine", "vLine", "fill", "fillGradient", "renderOutline", "blitSprite", "blit")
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

    private data class InventoryEntitySite(
        val method: MethodDeclaration,
        val block: BlockStmt,
        val statements: List<Statement>,
        val graphicsParam: String,
        val xParam: String,
        val yParam: String,
        val scaleParam: String,
        val entityParam: String,
        val poseExpr: String,
        val camExpr: String
    )

    private data class BlitQuadHelper(
        val unit: CompilationUnit,
        val method: MethodDeclaration,
        val signature: String,
        val poseIdx: Int,
        val isLeaf: Boolean
    )

    private data class GuiMethodKey(val name: String, val arity: Int, val poseIdx: Int)

    private data class GuiMethodCandidate(
        val unit: CompilationUnit,
        val method: MethodDeclaration,
        val groupKey: Any,
        val poseIdx: Int,
        val gfxIdx: Int,
        val poseParamName: String,
        val gfxParamName: String,
        val signature: String
    )

    private val quadPkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private val quadHelper get() = "$quadPkg.LegacyGuiQuads"
    private var quadsUsed = false

    private val inventorySites = IdentityHashMap<CompilationUnit, MutableList<InventoryEntitySite>>()
    private val inventoryEntityMethods: MutableSet<MethodDeclaration> = java.util.Collections.newSetFromMap(IdentityHashMap())
    val claimedDispatcherCalls: MutableSet<MethodCallExpr> = java.util.Collections.newSetFromMap(IdentityHashMap())
    private val claimedInventoryCalls: MutableSet<MethodCallExpr> = java.util.Collections.newSetFromMap(IdentityHashMap())

    fun ownsInventoryCall(call: MethodCallExpr): Boolean = call in claimedInventoryCalls

    private val fillQuadHelpersBySig = hashMapOf<String, MethodDeclaration>()
    private val fillQuadHelpersInUnit = IdentityHashMap<CompilationUnit, MutableList<MethodDeclaration>>()
    private val blitQuadHelpersBySig = hashMapOf<String, BlitQuadHelper>()
    private val blitQuadHelpersInUnit = IdentityHashMap<CompilationUnit, MutableList<BlitQuadHelper>>()

    private val validGuiMethods = IdentityHashMap<MethodDeclaration, GuiMethodCandidate>()
    private val validGuiMethodBySig = hashMapOf<String, GuiMethodCandidate>()
    private val validGuiGroupKeys = hashSetOf<Any>()

    val notes = mutableListOf<ReportNote>()

    init {
        if (units.isNotEmpty()) {
            scanInventoryEntitySites()
            scanQuadHelpers()
            scanGuiPoseMethods()
        }
    }

    fun generated(): Map<Path, String> {
        if (!quadsUsed) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGuiQuads.java.template")) {
            "Missing template LegacyGuiQuads.java.template"
        }.bufferedReader().use { it.readText() }.replace("@PACKAGE@", quadPkg)
        val path = project.resolve("src/main/java/${quadPkg.replace('.', '/')}/LegacyGuiQuads.java")
        return mapOf(path to source)
    }

    private fun unitMentionsAny(unit: CompilationUnit, simpleNames: Set<String>): Boolean {
        if (unit.imports.any { it.isAsterisk || it.nameAsString.substringAfterLast('.') in simpleNames }) return true
        return unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString in simpleNames }
    }

    private fun scanInventoryEntitySites() {
        val numericTypes = setOf("int", "float", "double")
        for (unit in units) {
            if (!unitMentionsAny(unit, setOf("GuiGraphics"))) continue
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.parameters.size != 5 || !method.body.isPresent) continue
                if (!method.getParameter(0).type.asString().endsWith("GuiGraphics")) continue
                val pTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() ?: "" }
                if (pTypes[0] != GUI_GRAPHICS || pTypes[1] !in numericTypes || pTypes[2] !in numericTypes || pTypes[3] !in numericTypes) continue
                val entityDecl = runCatching { method.getParameter(4).type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null) }.getOrNull() ?: continue
                if (entityDecl.qualifiedName != ENTITY && runCatching { entityDecl.allAncestors.none { it.qualifiedName == ENTITY } }.getOrDefault(true)) continue
                val block = method.body.orElseThrow()
                val qVars = method.findAll(VariableDeclarator::class.java).filter {
                    runCatching { it.type.resolve().describe() }.getOrNull() == QUATERNIONF
                }.map { it.nameAsString }
                if (qVars.size < 2) continue
                val pushIdx = block.statements.indexOfFirst { poseStatement(it, method.getParameter(0).nameAsString, "pushPose") != null }
                val setupIdx = block.statements.indexOfFirst { stmt ->
                    val c = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@indexOfFirst false
                    c.nameAsString == "setupForEntityInInventory" && c.arguments.isEmpty() &&
                        runCatching { c.resolve().declaringType().qualifiedName }.getOrNull() == "com.mojang.blaze3d.platform.Lighting"
                }
                val endIdx = block.statements.indexOfFirst { stmt ->
                    val c = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@indexOfFirst false
                    c.nameAsString == "setupFor3DItems" && c.arguments.isEmpty() &&
                        runCatching { c.resolve().declaringType().qualifiedName }.getOrNull() == "com.mojang.blaze3d.platform.Lighting"
                }
                if (pushIdx < 0 || setupIdx <= pushIdx || endIdx <= setupIdx) continue
                val sub = block.statements.subList(pushIdx, endIdx + 1)
                val dispatch = sub.flatMap { it.findAll(MethodCallExpr::class.java) }.singleOrNull { c ->
                    c.nameAsString == "render" && c.arguments.size == 9 &&
                        runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull() == ENTITY_RENDER_DISPATCHER
                } ?: continue
                val entityArg = dispatch.getArgument(0).toString()
                if (entityArg != method.getParameter(4).nameAsString) continue
                val mulPoseCalls = sub.flatMap { it.findAll(MethodCallExpr::class.java) }.filter {
                    poseCallName(it, method.getParameter(0).nameAsString) == "mulPose" && it.arguments.size == 1
                }
                if (mulPoseCalls.size != 2 || mulPoseCalls.last().getArgument(0).toString() !in qVars) continue
                val poseVar = mulPoseCalls.last().getArgument(0).toString()
                val camVar = qVars.firstOrNull { it != poseVar } ?: "null"
                val site = InventoryEntitySite(
                    method = method,
                    block = block,
                    statements = sub.toList(),
                    graphicsParam = method.getParameter(0).nameAsString,
                    xParam = method.getParameter(1).nameAsString,
                    yParam = method.getParameter(2).nameAsString,
                    scaleParam = method.getParameter(3).nameAsString,
                    entityParam = entityArg,
                    poseExpr = poseVar,
                    camExpr = camVar
                )
                inventorySites.getOrPut(unit) { mutableListOf() } += site
                inventoryEntityMethods += method
                sub.flatMapTo(claimedInventoryCalls) { it.findAll(MethodCallExpr::class.java) }
                claimedDispatcherCalls += dispatch
            }
        }
    }

    private fun poseCallName(call: MethodCallExpr, graphics: String): String? {
        val pose = call.scope.orElse(null) as? MethodCallExpr ?: return null
        val recv = pose.scope.orElse(null) as? NameExpr ?: return null
        return call.nameAsString.takeIf { pose.nameAsString == "pose" && pose.arguments.isEmpty() && recv.nameAsString == graphics }
    }

    private fun scanQuadHelpers() {
        for (unit in units) {
            if (!unitMentionsAny(unit, setOf("Matrix4f", "PoseStack"))) continue
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!method.isStatic || !method.type.isVoidType || !method.body.isPresent) continue
                val p0TypeStr = method.parameters.getOrNull(0)?.type?.asString() ?: ""
                val p10TypeStr = method.parameters.getOrNull(10)?.type?.asString() ?: ""
                if (!((method.parameters.size == 6 && p0TypeStr.endsWith("Matrix4f")) ||
                        (method.parameters.size == 11 && p10TypeStr.endsWith("PoseStack")))) continue
                val body = method.body.orElseThrow()
                val sig = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: continue
                if (method.parameters.size == 6 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == MATRIX4F &&
                    (1..5).all { method.getParameter(it).type.asString() == "int" } &&
                    body.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "drawWithShader" && runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == BUFFER_UPLOADER
                    } &&
                    body.toString().contains("POSITION_COLOR") && body.toString().contains("QUADS")
                ) {
                    fillQuadHelpersBySig[sig] = method
                    fillQuadHelpersInUnit.getOrPut(unit) { mutableListOf() } += method
                    continue
                }
                if (method.parameters.size == 11 &&
                    runCatching { method.getParameter(10).type.resolve().describe() }.getOrNull() == POSE_STACK &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() in setOf(
                        "net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier"
                    ) &&
                    (1..4).all { method.getParameter(it).type.asString() == "float" } &&
                    method.getParameter(5).type.asString() == "int" &&
                    (6..9).all { method.getParameter(it).type.asString() == "float" } &&
                    body.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "drawWithShader" && runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == BUFFER_UPLOADER
                    } &&
                    body.toString().contains("POSITION_TEX") && body.toString().contains("QUADS") &&
                    body.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "last" && it.arguments.isEmpty() &&
                            (it.scope.orElse(null) as? NameExpr)?.nameAsString == method.getParameter(10).nameAsString
                    }
                ) {
                    val helper = BlitQuadHelper(unit, method, sig, 10, true)
                    blitQuadHelpersBySig[sig] = helper
                    blitQuadHelpersInUnit.getOrPut(unit) { mutableListOf() } += helper
                }
            }
        }
        // Propagate wrappers that delegate trailing PoseStack param directly to a BlitQuadHelper
        var added = true
        while (added) {
            added = false
            for (unit in units) {
                if (!unitMentionsAny(unit, setOf("PoseStack"))) continue
                for (method in unit.findAll(MethodDeclaration::class.java)) {
                    if (!method.isStatic || !method.type.isVoidType || !method.body.isPresent || method.parameters.isEmpty()) continue
                    val poseIdx = method.parameters.size - 1
                    if (!method.getParameter(poseIdx).type.asString().endsWith("PoseStack")) continue
                    val sig = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: continue
                    if (sig in blitQuadHelpersBySig) continue
                    if (runCatching { method.getParameter(poseIdx).type.resolve().describe() }.getOrNull() != POSE_STACK) continue
                    val poseParamName = method.getParameter(poseIdx).nameAsString
                    val stmt = method.body.orElseThrow().statements.singleOrNull() as? ExpressionStmt ?: continue
                    val call = stmt.expression as? MethodCallExpr ?: continue
                    val targetSig = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull() ?: continue
                    val targetHelper = blitQuadHelpersBySig[targetSig] ?: continue
                    if (call.arguments.getOrNull(targetHelper.poseIdx)?.toString() != poseParamName) continue
                    if (method.body.orElseThrow().findAll(NameExpr::class.java).count { it.nameAsString == poseParamName } != 1) continue
                    val helper = BlitQuadHelper(unit, method, sig, poseIdx, false)
                    blitQuadHelpersBySig[sig] = helper
                    blitQuadHelpersInUnit.getOrPut(unit) { mutableListOf() } += helper
                    added = true
                }
            }
        }
    }

    private fun isZeroConst(expr: Expression): Boolean = numeric(expr) == 0.0

    private fun isOneConst(expr: Expression): Boolean = numeric(expr) == 1.0

    private fun isBalancedPushPopRaise(stmt: ExpressionStmt, poseVars: Set<String>): Boolean {
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
        val idx = block.statements.indexOfFirst { it === stmt }
        if (idx < 0) return false
        fun stmtPoseOp(s: Statement): String? {
            val c = (s as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            val sc = c.scope.orElse(null) as? NameExpr ?: return null
            return c.nameAsString.takeIf { sc.nameAsString in poseVars && it in setOf("pushPose", "popPose") && c.arguments.isEmpty() }
        }
        fun countPoseOp(s: Statement, op: String): Int = s.findAll(MethodCallExpr::class.java).count {
            it.nameAsString == op && it.arguments.isEmpty() && (it.scope.orElse(null) as? NameExpr)?.nameAsString in poseVars
        }
        var pushIdx = -1
        var nest = 0
        for (i in idx - 1 downTo 0) {
            val s = block.statements[i]
            when (stmtPoseOp(s)) {
                "popPose" -> nest++
                "pushPose" -> if (nest == 0) { pushIdx = i; break } else nest--
                else -> if (countPoseOp(s, "pushPose") != countPoseOp(s, "popPose")) return false
            }
        }
        if (pushIdx < 0) return false
        var popIdx = -1
        nest = 0
        for (i in idx + 1 until block.statements.size) {
            val s = block.statements[i]
            when (stmtPoseOp(s)) {
                "pushPose" -> nest++
                "popPose" -> if (nest == 0) { popIdx = i; break } else nest--
                else -> if (countPoseOp(s, "pushPose") != countPoseOp(s, "popPose")) return false
            }
        }
        if (popIdx < 0) return false
        val inner = block.statements.subList(pushIdx + 1, popIdx).toList()
        return exits(inner, block).isEmpty()
    }

    private fun scanGuiPoseMethods() {
        val allCandidates = mutableListOf<GuiMethodCandidate>()
        for (unit in units) {
            if (!unitMentionsAny(unit, setOf("PoseStack", "GuiGraphics"))) continue
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.parameters.size < 2) continue
                if (method.parameters.none { it.type.asString().endsWith("PoseStack") } ||
                    method.parameters.none { it.type.asString().endsWith("GuiGraphics") }) continue
                if (isDecoratorMethod(method) != false) continue
                val poseIndices = method.parameters.withIndex().filter {
                    runCatching { it.value.type.resolve().describe() }.getOrNull() == POSE_STACK
                }.map { it.index }
                if (poseIndices.size != 1) continue
                val gfxIndices = method.parameters.withIndex().filter {
                    runCatching { it.value.type.resolve().describe() }.getOrNull() == GUI_GRAPHICS
                }.map { it.index }
                if (gfxIndices.isEmpty()) continue
                val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
                val sig = resolved.qualifiedSignature
                if (sig in blitQuadHelpersBySig) continue
                val poseIdx = poseIndices.single()
                val gfxIdx = gfxIndices.first()
                // Reject methods overriding a non-project ancestor declaration
                if (!method.isStatic && !method.isPrivate) {
                    val ownerDecl = resolved.declaringType()
                    val overridesExternal = runCatching {
                        ownerDecl.allAncestors.any { anc ->
                            val ancDecl = anc.typeDeclaration.orElse(null)
                            val ancAst = (ancDecl as? com.github.javaparser.resolution.declarations.AssociableToAST)?.toAst()?.orElse(null)
                            val ancUnit = ancAst?.findCompilationUnit()?.orElse(null)
                            (ancUnit == null || ancUnit !in units) && ancDecl?.declaredMethods.orEmpty().any { m ->
                                m.name == method.nameAsString && m.numberOfParams == method.parameters.size &&
                                    runCatching { m.getParam(poseIdx).type.describe() == POSE_STACK }.getOrDefault(false)
                            }
                        }
                    }.getOrDefault(true)
                    if (overridesExternal) continue
                }
                val groupKey: Any = if (method.isStatic || method.isPrivate) method else GuiMethodKey(method.nameAsString, method.parameters.size, poseIdx)
                allCandidates += GuiMethodCandidate(
                    unit = unit,
                    method = method,
                    groupKey = groupKey,
                    poseIdx = poseIdx,
                    gfxIdx = gfxIdx,
                    poseParamName = method.getParameter(poseIdx).nameAsString,
                    gfxParamName = method.getParameter(gfxIdx).nameAsString,
                    signature = sig
                )
            }
        }
        val activeGroups = allCandidates.map { it.groupKey }.toMutableSet()
        val byGroup = allCandidates.groupBy { it.groupKey }
        val bySig = allCandidates.associateBy { it.signature }

        fun isValidCandidateUse(candidate: GuiMethodCandidate, active: Set<Any>): Boolean {
            val body = candidate.method.body.orElse(null) ?: return true
            val pName = candidate.poseParamName
            val gName = candidate.gfxParamName
            if (body.findAll(Parameter::class.java).any { it.nameAsString == pName } ||
                body.findAll(VariableDeclarator::class.java).any { it.nameAsString == pName } ||
                body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == pName }
            ) return false
            for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == pName }) {
                if (deferred(use, body)) return false
                val parent = use.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === use) {
                    val (_, err) = planOperation(
                        parent,
                        raised = false,
                        file = "<precheck>",
                        allowBalancedRaise = true,
                        explicitReceiver = gName to setOf(pName)
                    )
                    if (err != null) return false
                    continue
                }
                if (parent is MethodCallExpr) {
                    val argIdx = parent.arguments.indexOfFirst { it === use }
                    if (argIdx < 0) return false
                    val calleeSig = runCatching { Neo2612Resolution.method(parent, types).qualifiedSignature }.getOrNull() ?: return false
                    val blitTarget = blitQuadHelpersBySig[calleeSig]
                    if (blitTarget != null && blitTarget.poseIdx == argIdx) continue
                    val directTarget = bySig[calleeSig]
                    if (directTarget != null && directTarget.poseIdx == argIdx && directTarget.groupKey in active) continue
                    val virtualKey = GuiMethodKey(parent.nameAsString, parent.arguments.size, argIdx)
                    if (virtualKey in active && byGroup[virtualKey]?.any { cand ->
                            val resolvedTarget = runCatching { Neo2612Resolution.method(parent, types).declaringType() }.getOrNull()
                            val candOwner = runCatching { cand.method.resolve().declaringType() }.getOrNull()
                            resolvedTarget != null && candOwner != null &&
                                (resolvedTarget.qualifiedName == candOwner.qualifiedName ||
                                    runCatching { resolvedTarget.allAncestors.any { it.qualifiedName == candOwner.qualifiedName } }.getOrDefault(false) ||
                                    runCatching { candOwner.allAncestors.any { it.qualifiedName == resolvedTarget.qualifiedName } }.getOrDefault(false))
                        } == true
                    ) continue
                    return false
                }
                return false
            }
            return true
        }

        var changed = true
        while (changed) {
            changed = false
            val toRemove = activeGroups.filter { key ->
                byGroup[key].orEmpty().any { !isValidCandidateUse(it, activeGroups) }
            }
            if (toRemove.isNotEmpty()) {
                activeGroups.removeAll(toRemove.toSet())
                changed = true
            }
        }
        validGuiGroupKeys.addAll(activeGroups)
        for (cand in allCandidates.filter { it.groupKey in activeGroups }) {
            validGuiMethods[cand.method] = cand
            validGuiMethodBySig[cand.signature] = cand
        }
    }

    private fun resolveGuiForwardingTarget(call: MethodCallExpr, argIdx: Int): Boolean {
        val calleeSig = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull() ?: return false
        val direct = validGuiMethodBySig[calleeSig]
        if (direct != null && direct.poseIdx == argIdx) return true
        val virtualKey = GuiMethodKey(call.nameAsString, call.arguments.size, argIdx)
        if (virtualKey !in validGuiGroupKeys) return false
        val resolvedType = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: return false
        return validGuiMethods.values.any { cand ->
            cand.groupKey == virtualKey && runCatching {
                val candOwner = cand.method.resolve().declaringType()
                resolvedType.qualifiedName == candOwner.qualifiedName ||
                    resolvedType.allAncestors.any { it.qualifiedName == candOwner.qualifiedName } ||
                    candOwner.allAncestors.any { it.qualifiedName == resolvedType.qualifiedName }
            }.getOrDefault(false)
        }
    }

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
    private fun flatDraw(call: MethodCallExpr, allowText: Boolean = true): Boolean {
        val allowed = if (allowText) FLAT_DRAWS else NON_TEXT_FLAT_DRAWS
        if (call.nameAsString !in allowed) return false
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
            if (reference.identifier == "new") continue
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
        val deadPoseNodes = IdentityHashMap<Node, Boolean>()
        deadLocalPoses(unit, deadPoseNodes, actions)
        val allReviewed = reviewedPoseMethods + inventoryEntityMethods
        // InventoryScreen.renderEntityInInventory copies -> LegacyGuiQuads.renderEntityInInventory
        for (site in inventorySites[unit].orEmpty()) {
            quadsUsed = true
            val helper = quadHelper
            val classDecl = site.method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            actions += {
                val stmts = site.block.statements
                val start = stmts.indexOfFirst { it === site.statements.first() }
                check(start >= 0 && site.statements.indices.all { stmts.getOrNull(start + it) === site.statements[it] }) {
                    "The bound inventory entity render region changed before replacement"
                }
                val repCall = MethodCallExpr(StaticJavaParser.parseExpression(helper), "renderEntityInInventory")
                    .addArgument(NameExpr(site.graphicsParam))
                    .addArgument(CastExpr(PrimitiveType.floatType(), NameExpr(site.xParam)))
                    .addArgument(CastExpr(PrimitiveType.floatType(), NameExpr(site.yParam)))
                    .addArgument(CastExpr(PrimitiveType.floatType(), NameExpr(site.scaleParam)))
                    .addArgument(StaticJavaParser.parseExpression(site.poseExpr))
                    .addArgument(StaticJavaParser.parseExpression(site.camExpr))
                    .addArgument(NameExpr(site.entityParam))
                check(site.statements.first().replace(ExpressionStmt(repCall)))
                for (statement in site.statements.drop(1).asReversed()) check(statement.remove())
                if (classDecl != null) {
                    classDecl.methods.filter { it.nameAsString == "modporter\$runAsFancy" && it.isPrivate }.toList().forEach { helperMethod ->
                        if (unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == helperMethod.nameAsString }) {
                            helperMethod.remove()
                        }
                    }
                }
                cleanUnusedImports(unit)
            }
        }
        // Static innerFill(Matrix4f, ...) and ClientUtil.blit(..., PoseStack) helpers
        for (fillMethod in fillQuadHelpersInUnit[unit].orEmpty()) {
            quadsUsed = true
            val helper = quadHelper
            val params = fillMethod.parameters.map { it.nameAsString }
            actions += {
                fillMethod.getParameter(0).setType(StaticJavaParser.parseType(GUI_EXTRACTOR))
                val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "fillQuad")
                params.forEach { call.addArgument(NameExpr(it)) }
                fillMethod.setBody(BlockStmt(NodeList(ExpressionStmt(call))))
                cleanUnusedImports(unit)
            }
        }
        for (blitHelper in blitQuadHelpersInUnit[unit].orEmpty()) {
            quadsUsed = true
            val helper = quadHelper
            actions += {
                blitHelper.method.getParameter(blitHelper.poseIdx).setType(StaticJavaParser.parseType(GUI_EXTRACTOR))
                if (blitHelper.isLeaf) {
                    val p = blitHelper.method.parameters.map { it.nameAsString }
                    val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "blitQuad")
                        .addArgument(NameExpr(p[10]))
                        .addArgument(NameExpr(p[0]))
                        .addArgument(NameExpr(p[1]))
                        .addArgument(NameExpr(p[2]))
                        .addArgument(NameExpr(p[3]))
                        .addArgument(NameExpr(p[4]))
                        .addArgument(NameExpr(p[6]))
                        .addArgument(NameExpr(p[7]))
                        .addArgument(NameExpr(p[8]))
                        .addArgument(NameExpr(p[9]))
                    blitHelper.method.setBody(BlockStmt(NodeList(ExpressionStmt(call))))
                }
                cleanUnusedImports(unit)
            }
        }
        // Validated GUI PoseStack-forwarding methods and interfaces
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val cand = validGuiMethods[method] ?: continue
            val methodBody = method.body.orElse(null)
            val paramOps = mutableListOf<() -> Unit>()
            if (methodBody != null) {
                for (use in methodBody.findAll(NameExpr::class.java).filter { it.nameAsString == cand.poseParamName }) {
                    val parent = use.parentNode.orElse(null)
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === use) {
                        val (action, err) = planOperation(
                            parent,
                            raised = false,
                            file = file,
                            allowBalancedRaise = true,
                            explicitReceiver = cand.gfxParamName to setOf(cand.poseParamName)
                        )
                        action?.let { paramOps += it }
                        err?.let { failures += it }
                    } else if (parent is MethodCallExpr) {
                        val argIdx = parent.arguments.indexOfFirst { it === use }
                        val sig = runCatching { Neo2612Resolution.method(parent, types).qualifiedSignature }.getOrNull()
                        val blitHelper = sig?.let { blitQuadHelpersBySig[it] }
                        if (blitHelper != null && argIdx == blitHelper.poseIdx) {
                            quadsUsed = true
                            paramOps += { use.replace(NameExpr(cand.gfxParamName)); Unit }
                        }
                    }
                }
            }
            actions += {
                method.getParameter(cand.poseIdx).setType(StaticJavaParser.parseType(MATRIX3X2F_STACK))
                paramOps.forEach { it() }
                cleanUnusedImports(unit)
            }
        }
        for (pose in unit.findAll(MethodCallExpr::class.java)) {
            if (pose in deadPoseNodes) continue
            if (pose.nameAsString != "pose" || pose.arguments.isNotEmpty() || !pose.scope.isPresent) continue
            if (allReviewed.any { it.isAncestorOf(pose) }) continue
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
    private fun planOperation(
        operation: MethodCallExpr,
        raised: Boolean,
        file: String,
        allowBalancedRaise: Boolean = false,
        explicitReceiver: Pair<String, Set<String>>? = null
    ): Pair<(() -> Unit)?, String?> {
        val where = "`$operation` at $file:${line(operation)}"
        return when {
            operation.nameAsString == "pushPose" && operation.arguments.isEmpty() -> ({ operation.setName("pushMatrix"); Unit } to null)
            operation.nameAsString == "popPose" && operation.arguments.isEmpty() -> ({ operation.setName("popMatrix"); Unit } to null)
            operation.nameAsString == "translate" && operation.arguments.size == 3 -> {
                val z = numeric(operation.getArgument(2))
                val balancedAliasRaise = allowBalancedRaise && z != null && z > 0.0 &&
                    (operation.parentNode.orElse(null) as? ExpressionStmt)?.let { stmt ->
                        val scopeName = (operation.scope.orElse(null) as? NameExpr)?.nameAsString
                        val vars = explicitReceiver?.second ?: setOfNotNull(scopeName)
                        scopeName != null && scopeName in vars && isBalancedPushPopRaise(stmt, setOf(scopeName))
                    } == true
                if (z == 0.0 || raised || balancedAliasRaise) planar(operation) to null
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
                    z == 0.0 -> {
                        val refusal = depthScaleScope(operation, allowText = false, explicitReceiver = explicitReceiver)
                        if (refusal != null) null to "$where scales GUI depth by 0.0, which is neither 1, a positive constant nor the uniform x/y factor: $refusal"
                        else {
                            notes += ReportNote("GUI pose", "`$file:${line(operation)}` `$operation`: 2D scale over non-text flat GUI draws (no text shadow order to reverse)")
                            planar(operation) to null
                        }
                    }
                    (uniform || z != null && z > 0.0) && isolatedItemScale(operation) -> {
                        notes += ReportNote("GUI pose", "`$file:${line(operation)}` `$operation`: uniform item-only scale. " +
                            "26.1.2 scales the item icon in XY and submits items in order with native model depth. " +
                            "The 1.21.1 Z factor has no equivalent for non-positive factors or overlapping icons.")
                        planar(operation) to null
                    }
                    z != null && z > 0.0 || uniform -> {
                        val refusal = depthScaleScope(operation, allowText = true, explicitReceiver = explicitReceiver)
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

    /**
     * Removes proven-dead local `new PoseStack()` variables in [unit] whose only uses are self-mutating stack calls
     * (pushPose/popPose/translate/scale/mulPose/setIdentity) over effect-free arguments, `RenderSystem.getModelViewMatrix()`,
     * or `graphics.pose().last()[.pose()|.normal()]`.
     */
    private fun deadLocalPoses(unit: CompilationUnit, deadPoseNodes: IdentityHashMap<Node, Boolean>, actions: MutableList<() -> Unit>) {
        val importsPoseStack = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
        val poseOps = setOf("pushPose", "popPose", "translate", "scale", "mulPose", "setIdentity")
        fun isPoseStackType(type: com.github.javaparser.ast.type.Type): Boolean {
            val resolved = runCatching { type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()
            if (resolved != null) return resolved == "com.mojang.blaze3d.vertex.PoseStack"
            return importsPoseStack && (type as? com.github.javaparser.ast.type.ClassOrInterfaceType)?.nameAsString == "PoseStack"
        }
        fun isDeadPoseArg(arg: Expression): Boolean {
            if (effectFree(arg)) return true
            val call = arg as? MethodCallExpr ?: return false
            if (call.nameAsString == "getModelViewMatrix" && call.arguments.isEmpty()) {
                val scope = call.scope.orElse(null)?.toString()
                return scope == "RenderSystem" || scope == RENDER_SYSTEM
            }
            val lastCall = if (call.nameAsString in setOf("pose", "normal") && call.arguments.isEmpty()) {
                call.scope.orElse(null) as? MethodCallExpr ?: return false
            } else call
            if (lastCall.nameAsString != "last" || lastCall.arguments.isNotEmpty()) return false
            val poseCall = lastCall.scope.orElse(null) as? MethodCallExpr ?: return false
            if (poseCall.nameAsString != "pose" || poseCall.arguments.isNotEmpty() || !poseCall.scope.isPresent) return false
            if (!effectFree(poseCall.scope.get())) return false
            val owner = runCatching { Neo2612Resolution.method(poseCall, types).declaringType().qualifiedName }.getOrNull()
            return owner == null || owner == GUI_GRAPHICS
        }
        for (declarator in unit.findAll(VariableDeclarator::class.java)) {
            val declExpr = declarator.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
            val declStmt = declExpr.parentNode.orElse(null) as? ExpressionStmt ?: continue
            if (declStmt.parentNode.orElse(null) !is BlockStmt) continue
            if (!isPoseStackType(declarator.type)) continue
            val init = declarator.initializer.orElse(null) as? ObjectCreationExpr ?: continue
            if (init.arguments.isNotEmpty() || init.anonymousClassBody.isPresent) continue
            val callable = declStmt.findAncestor(CallableDeclaration::class.java).orElse(null)
                ?: declStmt.findAncestor(LambdaExpr::class.java).orElse(null) ?: continue
            val varName = declarator.nameAsString
            val declCount = callable.findAll(Node::class.java).count { node ->
                node is Parameter && node.nameAsString == varName ||
                    node is VariableDeclarator && node.nameAsString == varName ||
                    node is TypePatternExpr && node.nameAsString == varName
            }
            if (declCount != 1) continue
            val uses = callable.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
            val statements = mutableListOf<ExpressionStmt>()
            var depth = 0
            var valid = true
            for (use in uses) {
                val op = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
                val stmt = op?.parentNode?.orElse(null) as? ExpressionStmt
                if (op == null || stmt == null || stmt.parentNode.orElse(null) !is BlockStmt ||
                    op.nameAsString !in poseOps || !op.arguments.all(::isDeadPoseArg)) {
                    valid = false
                    break
                }
                if (op.nameAsString == "pushPose") depth++
                else if (op.nameAsString == "popPose") {
                    depth--
                    if (depth < 0) {
                        valid = false
                        break
                    }
                }
                statements += stmt
            }
            if (!valid || depth != 0) continue
            statements.forEach { stmt -> stmt.findAll(MethodCallExpr::class.java).forEach { deadPoseNodes[it] = true } }
            actions += {
                statements.forEach { it.remove() }
                if (declExpr.variables.size == 1) declStmt.remove() else declarator.remove()
                if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == "PoseStack" }) {
                    unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
                }
                Unit
            }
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

    /** A push/scale/pop region drawing only item icons, with local coordinate arithmetic between draws.
     * Mixed GUI draws, rotations, nested transformations and explicit item offsets keep their own checks. */
    private fun isolatedItemScale(operation: MethodCallExpr): Boolean {
        if (operation.arguments.any { it.toString() != operation.getArgument(2).toString() }) return false
        val (graphics, _) = poseReceivers(operation) ?: return false
        val statement = operation.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return false
        val index = block.statements.indexOfFirst { it === statement }
        if (index < 1 || poseStatement(block.statements[index - 1], graphics, "pushPose") == null) return false
        var draws = 0
        for (next in block.statements.drop(index + 1)) {
            if (poseStatement(next, graphics, "popPose") != null) return draws > 0
            if (itemDraw(next, graphics)) {
                val call = (next as ExpressionStmt).expression as MethodCallExpr
                if (call.arguments.any { arg -> arg.findAll(NameExpr::class.java).any { it.nameAsString == graphics } ||
                        arg.findAll(MethodCallExpr::class.java).any {
                            it.nameAsString !in setOf("getX", "getY") || it.arguments.isNotEmpty() || it.scope.isPresent
                        } }) return false
                draws++
            } else {
                val move = (next as? ExpressionStmt)?.expression as? AssignExpr ?: return false
                if (move.target !is NameExpr || move.operator !in setOf(AssignExpr.Operator.PLUS, AssignExpr.Operator.MINUS) ||
                    move.findAll(NameExpr::class.java).any { it.nameAsString == graphics } ||
                    move.value.findAll(Expression::class.java).any { it !is BinaryExpr && it !is EnclosedExpr && !effectFree(it) }) return false
            }
        }
        return false
    }

    /**
     * Why the depth factor of [operation] (a `scale` of the GUI pose) could be observed before the pose is popped, or null:
     * up to the pop matching it in the same block, the graphics may only draw flat GUI quads and glyphs (directly or
     * through private/static/final project helpers), and the scope may not be left early.
     */
    private fun depthScaleScope(
        operation: MethodCallExpr,
        allowText: Boolean = true,
        explicitReceiver: Pair<String, Set<String>>? = null
    ): String? {
        val statement = operation.parentNode.orElse(null) as? ExpressionStmt ?: return "its result is used as a value"
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return "it is not a statement of a block"
        val (graphics, aliases) = explicitReceiver ?: poseReceivers(operation)
            ?: return "its receiver is neither a GUI graphics' pose nor a local holding it"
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
        val checkBlock: BlockStmt
        val scope: List<Statement>
        if (end >= 0) {
            checkBlock = block
            scope = block.statements.subList(index + 1, end).toList()
        } else {
            val enclosingIf = (block.parentNode.orElse(null) as? IfStmt)?.takeIf { it.thenStmt === block && it.elseStmt.isEmpty }
            val outerBlock = enclosingIf?.parentNode?.orElse(null) as? BlockStmt
            val outerIdx = outerBlock?.statements?.indexOfFirst { it === enclosingIf } ?: -1
            if (outerBlock == null || outerIdx < 0) {
                return "the pose is not popped later in the same block, so the depth factor outlives the proof"
            }
            var outerEnd = -1
            for (i in outerIdx + 1 until outerBlock.statements.size) {
                val next = outerBlock.statements[i]
                when (poseOperation(next)) {
                    "pushPose" -> depth++
                    "popPose" -> if (depth == 0) { outerEnd = i; break } else depth--
                    else -> if (count(next, "pushPose") != count(next, "popPose")) return "`$next` at line ${line(next)} pushes and pops the pose unevenly"
                }
            }
            if (outerEnd < 0) return "the pose is not popped later in the same block, so the depth factor outlives the proof"
            checkBlock = outerBlock
            scope = block.statements.subList(index + 1, block.statements.size).toList() +
                outerBlock.statements.subList(outerIdx + 1, outerEnd).toList()
        }
        val exit = exits(scope, checkBlock).firstOrNull()
        if (exit != null) return "the scope may be left early (`$exit`) with the depth factor in place"
        for (next in scope) for (use in next.findAll(NameExpr::class.java).filter { it.nameAsString == graphics }) {
            if (deferred(use, next)) return "`${use.parentNode.orElse(use)}` at line ${line(use)} defers a GUI draw into a lambda or class"
            val parent = use.parentNode.orElse(null)
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "pose" && parent.arguments.isEmpty() -> Unit
                parent is MethodCallExpr && parent.scope.orElse(null) === use && (parent.nameAsString in QUERIES || flatDraw(parent, allowText)) -> Unit
                !allowText && parent is MethodCallExpr && parent.scope.orElse(null) === use &&
                    parent.nameAsString == "setColor" && parent.arguments.size == 4 && parent.arguments.all(::isOneConst) -> Unit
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
        if (!type.isVarType && runCatching { type.resolve().describe() }.getOrNull() != POSE_STACK) {
            failures += "$where is declared as `$type`, not PoseStack"; return
        }
        val rawGraphicsExpr = (declarator.initializer.orElse(null) as? MethodCallExpr)
            ?.takeIf { it.nameAsString == "pose" && it.arguments.isEmpty() }
            ?.scope?.orElse(null)
        val graphicsName = (rawGraphicsExpr as? NameExpr)?.nameAsString
        val graphicsExpr: Expression? = when {
            rawGraphicsExpr is NameExpr -> rawGraphicsExpr
            rawGraphicsExpr is MethodCallExpr && rawGraphicsExpr.nameAsString == "getGuiGraphics" &&
                rawGraphicsExpr.arguments.isEmpty() && rawGraphicsExpr.scope.orElse(null) is NameExpr -> {
                val evName = (rawGraphicsExpr.scope.get() as NameExpr).nameAsString
                rawGraphicsExpr.takeIf {
                    block.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == evName }
                }
            }
            else -> null
        }

        // Collect chained PoseStack aliases like `PoseStack modelViewStack = poseStack;` in the same block
        val chainedDecls = mutableListOf<VariableDeclarator>()
        val aliasNames = linkedSetOf(name)
        var addedAlias = true
        while (addedAlias) {
            addedAlias = false
            for (d2 in block.findAll(VariableDeclarator::class.java)) {
                if (d2 === declarator || d2 in chainedDecls) continue
                val n2 = d2.nameAsString
                val initName = (d2.initializer.orElse(null) as? NameExpr)?.nameAsString ?: continue
                if (initName !in aliasNames) continue
                val t2 = d2.type
                if (!t2.isVarType && runCatching { t2.resolve().describe() }.getOrNull() != POSE_STACK) continue
                if (block.findAll(VariableDeclarator::class.java).count { it.nameAsString == n2 } != 1 ||
                    block.findAll(Parameter::class.java).any { it.nameAsString == n2 } ||
                    block.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == n2 }
                ) continue
                chainedDecls += d2
                aliasNames += n2
                addedAlias = true
            }
        }
        val chainedInitExprs = java.util.Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        chainedDecls.forEach { d2 -> (d2.initializer.orElse(null) as? NameExpr)?.let { chainedInitExprs.add(it) } }

        val own = mutableListOf<() -> Unit>()
        val refusals = mutableListOf<String>()
        val handledLastCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

        // Handle Matrix4f locals initialized from `<alias>.last().pose()` (unused, innerFill callers, or inline POSITION_TEX quads)
        val unit = declarator.findCompilationUnit().orElse(null)
        for (matDecl in block.findAll(VariableDeclarator::class.java)) {
            val matInit = matDecl.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (matInit.nameAsString != "pose" || matInit.arguments.isNotEmpty()) continue
            val lastCall = matInit.scope.orElse(null) as? MethodCallExpr ?: continue
            if (lastCall.nameAsString != "last" || lastCall.arguments.isNotEmpty()) continue
            val aliasExpr = lastCall.scope.orElse(null) as? NameExpr ?: continue
            if (aliasExpr.nameAsString !in aliasNames) continue
            val matType = runCatching { matDecl.type.resolve().describe() }.getOrNull()
            if (matType != MATRIX4F && matDecl.typeAsString != "Matrix4f") continue
            val matStmt = matDecl.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: continue
            val matBlock = matStmt.parentNode.orElse(null) as? BlockStmt ?: continue
            val matName = matDecl.nameAsString
            if (matBlock.findAll(VariableDeclarator::class.java).count { it.nameAsString == matName } != 1 ||
                matBlock.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == matName }
            ) continue
            val matUses = matBlock.findAll(NameExpr::class.java).filter { it.nameAsString == matName && it !== matDecl.nameAsExpression }
            if (matUses.isEmpty()) {
                handledLastCalls.add(lastCall)
                own += {
                    val vd = matDecl.parentNode.orElse(null) as? VariableDeclarationExpr
                    if (vd != null && vd.variables.size == 1) matStmt.remove() else matDecl.remove()
                    unit?.let(::cleanUnusedImports)
                }
                continue
            }
            if (graphicsExpr != null) {
                val fillCalls = matUses.mapNotNull { u ->
                    val call = u.parentNode.orElse(null) as? MethodCallExpr
                    if (call != null && call.arguments.firstOrNull() === u) {
                        val sig = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull()
                        if (sig != null && sig in fillQuadHelpersBySig) u to call else null
                    } else null
                }
                if (fillCalls.size == matUses.size) {
                    handledLastCalls.add(lastCall)
                    quadsUsed = true
                    own += {
                        fillCalls.forEach { (u, _) -> u.replace(graphicsExpr.clone()) }
                        val vd = matDecl.parentNode.orElse(null) as? VariableDeclarationExpr
                        if (vd != null && vd.variables.size == 1) matStmt.remove() else matDecl.remove()
                        unit?.let(::cleanUnusedImports)
                    }
                    continue
                }
            }
            if (graphicsName != null && tryPlanInlineTexQuad(matDecl, matStmt, matBlock, matUses, lastCall, graphicsName, handledLastCalls, own, unit)) {
                continue
            }
        }

        val orderedItemPair = catnipItemPair(declarator, block, file, own)
        for (targetVar in listOf(declarator) + chainedDecls) {
            for (use in block.findAll(NameExpr::class.java).filter { it.nameAsString == targetVar.nameAsString }) {
                if (use in chainedInitExprs) continue
                val call = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
                if (call != null && call in handledLastCalls) continue
                if (call == null) {
                    val transform = planarFlywheel(use, file)
                    if (transform != null) {
                        own += transform
                        continue
                    }
                    val enclosingCall = use.parentNode.orElse(null) as? MethodCallExpr
                    val argIdx = enclosingCall?.arguments?.indexOfFirst { it === use } ?: -1
                    if (enclosingCall != null && argIdx >= 0) {
                        val calleeSig = runCatching { Neo2612Resolution.method(enclosingCall, types).qualifiedSignature }.getOrNull()
                        val blitHelper = calleeSig?.let { blitQuadHelpersBySig[it] }
                        if (blitHelper != null && blitHelper.poseIdx == argIdx && graphicsExpr != null) {
                            quadsUsed = true
                            own += { use.replace(graphicsExpr.clone()); Unit }
                            continue
                        }
                        if (resolveGuiForwardingTarget(enclosingCall, argIdx)) {
                            continue
                        }
                    }
                    refusals += "`${use.parentNode.orElse(use)}` at line ${line(use)} passes it on or reads it"
                    continue
                }
                val (action, failure) = if (orderedItemPair.any { it === call }) {
                    planar(call) to null
                } else {
                    planOperation(
                        call,
                        raised = false,
                        file = file,
                        allowBalancedRaise = true,
                        explicitReceiver = graphicsName?.let { it to aliasNames }
                    )
                }
                action?.let { own += it }
                failure?.let { refusals += it }
            }
        }
        if (refusals.isNotEmpty()) { failures += "$where: ${refusals.joinToString("; ")}"; return }
        if (!type.isVarType) actions += { declarator.setType(StaticJavaParser.parseType(MATRIX3X2F_STACK)) }
        for (d2 in chainedDecls) {
            if (!d2.type.isVarType) actions += { d2.setType(StaticJavaParser.parseType(MATRIX3X2F_STACK)) }
        }
        actions += own
    }

    private fun cleanUnusedImports(unit: CompilationUnit) {
        val typeNames = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).map { it.nameAsString }.toSet()
        val exprNames = unit.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
        val mrefScopes = unit.findAll(MethodReferenceExpr::class.java).map { it.scope.toString().substringAfterLast('.') }.toSet()
        val allNames = typeNames + exprNames + mrefScopes
        unit.imports.removeIf { imp ->
            if (imp.isStatic || imp.isAsterisk) return@removeIf false
            val fqn = imp.nameAsString
            (fqn == POSE_STACK || fqn in QUAD_IMPORTS) && fqn.substringAfterLast('.') !in allNames
        }
    }

    private fun tryPlanInlineTexQuad(
        matDecl: VariableDeclarator,
        matStmt: ExpressionStmt,
        block: BlockStmt,
        matUses: List<NameExpr>,
        lastCall: MethodCallExpr,
        graphicsName: String,
        handledLastCalls: MutableSet<MethodCallExpr>,
        own: MutableList<() -> Unit>,
        unit: CompilationUnit?
    ): Boolean {
        val matIdx = block.statements.indexOfFirst { it === matStmt }
        if (matIdx < 0) return false
        val bbStmt = block.statements.getOrNull(matIdx + 1) as? ExpressionStmt ?: return false
        val bbDecl = (bbStmt.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: return false
        val bbInit = bbDecl.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (bbInit.nameAsString != "begin" || bbInit.arguments.size != 2 ||
            !bbInit.getArgument(0).toString().endsWith("QUADS") ||
            !bbInit.getArgument(1).toString().endsWith("POSITION_TEX")
        ) return false
        val bbName = bbDecl.nameAsString
        val vertices = mutableListOf<Triple<Expression, Expression, Pair<Expression, Expression>>>()
        val zExprs = mutableListOf<Expression>()
        val keptDecls = mutableListOf<Statement>()
        val removedStmts = mutableListOf<Statement>()
        removedStmts += matStmt
        removedStmts += bbStmt
        var endIdx = -1
        for (i in matIdx + 2 until block.statements.size) {
            val s = block.statements[i] as? ExpressionStmt ?: return false
            val expr = s.expression
            if (expr is VariableDeclarationExpr) {
                keptDecls += s
                continue
            }
            val mc = expr as? MethodCallExpr ?: return false
            if (mc.nameAsString == "drawWithShader" && mc.arguments.size == 1 &&
                (mc.scope.orElse(null) as? NameExpr)?.nameAsString == "BufferUploader"
            ) {
                val build = mc.getArgument(0) as? MethodCallExpr ?: return false
                if (build.nameAsString == "buildOrThrow" && build.arguments.isEmpty() &&
                    (build.scope.orElse(null) as? NameExpr)?.nameAsString == bbName
                ) {
                    removedStmts += s
                    endIdx = i
                    break
                }
                return false
            }
            if (mc.nameAsString == "setUv" && mc.arguments.size == 2) {
                val addV = mc.scope.orElse(null) as? MethodCallExpr ?: return false
                if (addV.nameAsString == "addVertex" && addV.arguments.size == 4 &&
                    (addV.scope.orElse(null) as? NameExpr)?.nameAsString == bbName &&
                    (addV.getArgument(0) as? NameExpr)?.nameAsString == matDecl.nameAsString
                ) {
                    removedStmts += s
                    zExprs += addV.getArgument(3)
                    vertices += Triple(addV.getArgument(1), addV.getArgument(2), mc.getArgument(0) to mc.getArgument(1))
                    continue
                }
            }
            return false
        }
        if (endIdx < 0 || vertices.size != 4 || !zExprs.all(::isZeroConst)) return false
        // Verify all matUses sit inside removedStmts
        if (matUses.any { u -> removedStmts.none { it.isAncestorOf(u) } }) return false
        // Find texture from preceding RenderSystem.setShaderTexture(0, tex)
        var texExpr: Expression? = null
        for (back in matIdx - 1 downTo maxOf(0, matIdx - 4)) {
            val s = block.statements[back] as? ExpressionStmt ?: break
            val mc = s.expression as? MethodCallExpr ?: break
            if (mc.nameAsString == "setShader" && (mc.scope.orElse(null) as? NameExpr)?.nameAsString == "RenderSystem") {
                removedStmts.add(0, s)
            } else if (mc.nameAsString == "setShaderTexture" && mc.arguments.size == 2 && isZeroConst(mc.getArgument(0)) &&
                (mc.scope.orElse(null) as? NameExpr)?.nameAsString == "RenderSystem"
            ) {
                texExpr = mc.getArgument(1)
                removedStmts.add(0, s)
                break
            } else break
        }
        if (texExpr == null) return false
        val (x0, y0, uv0) = vertices[0]
        val (x1, y1, uv1) = vertices[1]
        val (x2, y2, uv2) = vertices[2]
        val (x3, y3, uv3) = vertices[3]
        fun same(a: Expression, b: Expression) = a.toString() == b.toString()
        val rect = when {
            same(x0, x1) && same(x2, x3) && same(y0, y3) && same(y1, y2) &&
                same(uv0.first, uv1.first) && same(uv2.first, uv3.first) && same(uv0.second, uv3.second) && same(uv1.second, uv2.second) ->
                listOf(x0, x2, y0, y1, uv0.first, uv2.first, uv0.second, uv1.second)
            same(x0, x3) && same(x1, x2) && same(y0, y1) && same(y2, y3) &&
                same(uv0.first, uv3.first) && same(uv1.first, uv2.first) && same(uv0.second, uv1.second) && same(uv2.second, uv3.second) ->
                listOf(x0, x1, y0, y2, uv0.first, uv1.first, uv0.second, uv2.second)
            else -> return false
        }
        handledLastCalls.add(lastCall)
        quadsUsed = true
        val helper = quadHelper
        val texClone = texExpr.clone()
        val rectClones = rect.map { it.clone() }
        own += {
            val anchorIdx = block.statements.indexOfFirst { it === matStmt }
            val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "blitQuad")
                .addArgument(NameExpr(graphicsName))
                .addArgument(texClone)
            rectClones.forEach { call.addArgument(it) }
            val drawStmt = ExpressionStmt(call)
            val keptClones = keptDecls.map { it.clone() }
            removedStmts.forEach { it.remove() }
            keptDecls.forEach { it.remove() }
            var insertAt = anchorIdx.coerceAtMost(block.statements.size)
            for (k in keptClones) {
                block.addStatement(insertAt++, k)
            }
            block.addStatement(insertAt, drawStmt)
            unit?.let(::cleanUnusedImports)
        }
        return true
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
