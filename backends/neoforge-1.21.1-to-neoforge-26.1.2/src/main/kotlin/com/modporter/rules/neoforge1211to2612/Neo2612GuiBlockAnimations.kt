package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Recipe animations keep their 3D pose and share one depth surface for their models and fluid. */
internal class Neo2612GuiBlockAnimations(private val project: Path, private val fileOf: (CompilationUnit) -> String) {
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val pkg by lazy { "com.modporter.generated.$modId.v2612.gui" }
    private val helper by lazy { "$pkg.LegacyGuiBlockBatch" }
    private val legacyWindows = Neo2612LegacyGuiWindows(project) { helper }
    private val slotHighlight by lazy { "$pkg.LegacyGuiSlotHighlight" }
    private val claimedFluidBoxes = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    private val claimedBufferSources = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    val notes = mutableListOf<ReportNote>()
    private var used = false
    private var toolboxUsed = false

    fun ownsFluidBox(call: MethodCallExpr): Boolean = call in claimedFluidBoxes

    fun ownsBufferSource(call: MethodCallExpr): Boolean = call in claimedBufferSources || legacyWindows.ownsBufferSource(call)

    fun matches(unit: CompilationUnit): Boolean {
        if (legacyWindows.matches(unit)) return true
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        return equipmentPreviewKind(owner) != null || isAssemblyPoses(owner) ||
            isMechanicalCrafting(owner) || isFanAttachment(owner) || classifyDrawAnimation(owner) != null
    }

    private enum class DrawAnimationKind { ITEM_APPLICATION, FLUID, SCROLLING_FLAME, FAN, SOLID }

    private fun equipmentPreviewKind(owner: ClassOrInterfaceDeclaration): Boolean? {
        val method = when {
            owner.getMethodsByName("renderToolbox").singleOrNull() != null -> "renderToolbox"
            owner.getMethodsByName("renderBlock").singleOrNull() != null -> "renderBlock"
            else -> return null
        }
        val toolbox = method == "renderToolbox"
        val preview = owner.getMethodsByName(method).single()
        val graphics = preview.parameters.singleOrNull { it.typeAsString == "GuiGraphics" }?.nameAsString ?: return null
        val body = preview.body.orElse(null) ?: return null
        val pose = body.findAll(VariableDeclarator::class.java).singleOrNull { it.typeAsString == "PoseStack" } ?: return null
        if (pose.initializer.orElse(null)?.toString() != "$graphics.pose()") return null
        val draws = body.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" }
        if (draws.size != if (toolbox) 3 else 1) return null
        val allOf = draws.all { draw ->
            val factory = draw.scope.orElse(null) as? MethodCallExpr
            draw.arguments.singleOrNull()?.toString() == graphics &&
                factory?.nameAsString == "of" && factory.scope.orElse(null)?.toString() == "GuiGameElement" &&
                factory.arguments.size == 1
        }
        return if (allOf) toolbox else null
    }

    private fun isAssemblyPoses(owner: ClassOrInterfaceDeclaration): Boolean {
        val poses = owner.findAll(VariableDeclarator::class.java).filter { it.typeAsString == "PoseStack" }
        if (poses.size != 4) return false
        return poses.all { pose ->
            val declaration = pose.parentNode.orElse(null)?.parentNode?.orElse(null) ?: return@all false
            val body = declaration.parentNode.orElse(null) as? BlockStmt ?: return@all false
            val name = pose.nameAsString
            val calls = body.findAll(NameExpr::class.java).filter { it.nameAsString == name }.mapNotNull { use ->
                (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
            }
            calls.map { it.nameAsString } == listOf("pushPose", "translate", "scale", "popPose")
        }
    }

    private fun isMechanicalCrafting(owner: ClassOrInterfaceDeclaration): Boolean {
        val draw = owner.getMethodsByName("draw").singleOrNull()?.body?.orElse(null) ?: return false
        val renderer = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.nameAsString == "CrafterIngredientRenderer" } ?: return false
        val ingredient = renderer.getMethodsByName("render").singleOrNull()?.body?.orElse(null) ?: return false
        return draw.findAll(VariableDeclarator::class.java).any { it.typeAsString == "PoseStack" } &&
            ingredient.findAll(VariableDeclarator::class.java).any { it.nameAsString == "modelViewStack" }
    }

    private fun isFanAttachment(owner: ClassOrInterfaceDeclaration): Boolean {
        val method = owner.getMethodsByName("renderAttachedBlock").singleOrNull() ?: return false
        if (method.parameters.size != 1) return false
        val body = method.body.orElse(null) ?: return false
        val draw = (body.statements.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        val lighting = draw.scope.orElse(null) as? MethodCallExpr ?: return false
        val offset = lighting.scope.orElse(null) as? MethodCallExpr ?: return false
        val zoom = offset.scope.orElse(null) as? MethodCallExpr ?: return false
        val factory = zoom.scope.orElse(null) as? MethodCallExpr ?: return false
        return draw.nameAsString == "render" && lighting.nameAsString == "lighting" &&
            lighting.arguments.singleOrNull()?.toString() == "AnimatedKinetics.DEFAULT_LIGHTING" &&
            offset.nameAsString == "atLocal" && zoom.nameAsString == "scale" &&
            factory.nameAsString == "of" && factory.scope.orElse(null)?.toString() == "GuiGameElement"
    }

    private fun classifyDrawAnimation(owner: ClassOrInterfaceDeclaration): DrawAnimationKind? {
        val draw = owner.getMethodsByName("draw").singleOrNull() ?: return null
        val graphics = draw.parameters.singleOrNull { it.typeAsString == "GuiGraphics" }?.nameAsString ?: return null
        val body = draw.body.orElse(null) ?: return null
        val pose = body.findAll(VariableDeclarator::class.java).firstOrNull { it.typeAsString == "PoseStack" } ?: return null
        val initializer = pose.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (initializer.nameAsString != "pose" || initializer.scope.orElse(null)?.toString() != graphics) return null
        val calls = body.findAll(MethodCallExpr::class.java)
        return when {
            calls.any { it.nameAsString == "renderFluidBox" && it.scope.orElse(null)?.toString() == "NeoForgeCatnipServices.FLUID_RENDERER" } ->
                DrawAnimationKind.FLUID
            calls.any { it.nameAsString == "shiftUVScrolling" } && calls.any { it.nameAsString == "renderInto" } ->
                DrawAnimationKind.SCROLLING_FLAME
            calls.any { it.nameAsString == "renderAttachedBlock" && it.scope.isEmpty && (it.arguments.singleOrNull() as? NameExpr)?.nameAsString == graphics } ->
                DrawAnimationKind.FAN
            calls.any { it.nameAsString == "render" && it.arguments.singleOrNull()?.toString() == graphics &&
                generateSequence(it.scope.orElse(null) as? MethodCallExpr) { cur ->
                    if (cur.nameAsString in MODEL_OPERATIONS) cur.scope.orElse(null) as? MethodCallExpr else null
                }.lastOrNull()?.let { leaf ->
                    leaf.nameAsString == "lighting" && leaf.arguments.singleOrNull()?.toString() == "AnimatedKinetics.DEFAULT_LIGHTING"
                } == true
            } -> DrawAnimationKind.ITEM_APPLICATION
            calls.any { it.nameAsString == "render" && it.arguments.singleOrNull()?.toString() == graphics &&
                generateSequence(it.scope.orElse(null) as? MethodCallExpr) { cur ->
                    if (cur.nameAsString in MODEL_OPERATIONS) cur.scope.orElse(null) as? MethodCallExpr else null
                }.lastOrNull()?.let { leaf -> leaf.nameAsString == "blockElement" && leaf.scope.isEmpty } == true
            } -> {
                val has2DSpriteRender = calls.any { it.nameAsString == "render" && it.arguments.size == 3 && (it.getArgument(0) as? NameExpr)?.nameAsString == graphics }
                val has3DRotation = calls.any { it.nameAsString == "mulPose" || (it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "TransformStack") }
                if (!has2DSpriteRender || has3DRotation) DrawAnimationKind.SOLID else null
            }
            else -> null
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        legacyWindows.plan(unit)?.let { return it }
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        equipmentPreviewKind(owner)?.let { return equipmentPreview(unit, owner, it) }
        if (isAssemblyPoses(owner)) return assemblyPoses(unit, owner)
        if (isMechanicalCrafting(owner)) return mechanicalCraftingPoses(unit, owner)
        if (isFanAttachment(owner)) return fanAttachment(unit, owner)
        val kind = classifyDrawAnimation(owner) ?: return null
        val itemApplication = kind == DrawAnimationKind.ITEM_APPLICATION
        val fluid = kind == DrawAnimationKind.FLUID
        val scrollingFlame = kind == DrawAnimationKind.SCROLLING_FLAME
        val fan = kind == DrawAnimationKind.FAN
        val draw = owner.getMethodsByName("draw").single()
        val graphics = draw.parameters.single { it.typeAsString == "GuiGraphics" }.nameAsString
        val body = draw.body.orElseThrow()
        val pose = body.findAll(VariableDeclarator::class.java).first { it.typeAsString == "PoseStack" }
        val initializer = pose.initializer.orElseThrow().asMethodCallExpr()
        val poseGraphics = initializer.scope.orElseThrow().asNameExpr()
        val declaration = pose.parentNode.orElseThrow().parentNode.orElseThrow() as ExpressionStmt
        require(declaration.parentNode.orElse(null) === body && initializer.nameAsString == "pose" && poseGraphics.nameAsString == graphics)
        val consumed = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        consumed += poseGraphics
        val regionStart = declaration.begin.orElseThrow()
        val batch = "modporterBlockBatch"
        require(body.findAll(VariableDeclarator::class.java).none { it.nameAsString == batch })
        val fluidActions = if (fluid) fluidOperations(unit, body, graphics, pose.nameAsString, batch, consumed) else emptyList()
        val flameAction = if (scrollingFlame) scrollingFlame(unit, body, graphics, pose.nameAsString, batch, consumed) else null
        val attach = if (fan) body.findAll(MethodCallExpr::class.java).single { call ->
            call.nameAsString == "renderAttachedBlock" && call.scope.isEmpty &&
                (call.arguments.singleOrNull() as? NameExpr)?.nameAsString == graphics
        } else null
        attach?.let { consumed += it.getArgument(0).asNameExpr() }

        val batches = mutableListOf<Pair<MethodCallExpr, MethodCallExpr>>()
        var shadow: ExpressionStmt? = null
        var explicitLighting: MethodCallExpr? = null
        for (call in body.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" && it.begin.orElseThrow().isAfter(regionStart) }) {
            val scope = call.scope.orElse(null) ?: continue
            if (call.arguments.size == 3 && (call.getArgument(0) as? NameExpr)?.nameAsString == graphics && shadow == null) {
                shadow = call.parentNode.orElseThrow() as ExpressionStmt
            } else {
                var leaf = scope as? MethodCallExpr ?: continue
                while (leaf.nameAsString in MODEL_OPERATIONS) leaf = leaf.scope.orElseThrow().asMethodCallExpr()
                val factory = if (itemApplication) {
                    require(leaf.nameAsString == "lighting" && leaf.arguments.single().toString() == "AnimatedKinetics.DEFAULT_LIGHTING")
                    explicitLighting = leaf
                    leaf.scope.orElseThrow().asMethodCallExpr().also {
                        require(it.nameAsString == "of" && it.scope.orElseThrow().toString() == "GuiGameElement")
                    }
                } else leaf.also {
                    if (fan) require(it.nameAsString == "defaultBlockElement" &&
                        it.scope.orElseThrow().toString() == "AnimatedKinetics")
                    else require(it.nameAsString == "blockElement" && it.scope.isEmpty)
                }
                require(factory.arguments.size == 1 && call.arguments.size == 1) {
                    "The audited solid animation has a non-model draw in ${fileOf(unit)}: $call"
                }
                batches += factory to call
            }
            val argument = call.getArgument(0).asNameExpr()
            require(argument.nameAsString == graphics)
            consumed += argument
        }
        require(batches.isNotEmpty() && body.findAll(NameExpr::class.java)
            .filter { it.nameAsString == graphics && it.begin.orElseThrow().isAfter(regionStart) }.all { it in consumed }) {
            "The audited animation uses a GUI graphics value outside the model batch in ${fileOf(unit)}"
        }
        return listOf({
            body.addStatement(body.statements.indexOf(declaration), StaticJavaParser.parseStatement("$helper $batch = new $helper($graphics);"))
            initializer.setScope(NameExpr(batch))
            explicitLighting?.let { lighting ->
                val factory = batches.single().first
                lighting.removeScope()
                check(lighting.replace(factory))
            }
            for ((factory, render) in batches) {
                factory.setScope(NameExpr(batch)).setName("block")
                render.setName("draw").arguments.clear()
            }
            fluidActions.forEach { it() }
            flameAction?.invoke()
            attach?.let {
                owner.getMethodsByName("renderAttachedBlock").single().getParameter(0).setType(helper)
                it.setArgument(0, NameExpr(batch))
            }
            shadow?.let { statement ->
                val index = body.statements.indexOf(statement)
                val x = draw.getParameter(1).nameAsString
                val y = draw.getParameter(2).nameAsString
                body.addStatement(index, StaticJavaParser.parseStatement("$graphics.pose().pushMatrix();"))
                body.addStatement(index + 1, StaticJavaParser.parseStatement("$graphics.pose().translate($x, $y);"))
                body.addStatement(index + 3, StaticJavaParser.parseStatement("$graphics.pose().popMatrix();"))
            }
            body.addStatement(StaticJavaParser.parseStatement("$batch.submit();"))
            Unit
        }).also {
            used = true
            notes += ReportNote("GUI pose", "${fileOf(unit)}: the model layers share one picture-in-picture depth surface, with " +
                "the original local rotations and bounds measured from their projected vertices. The GUI submits the result at the recipe draw position.")
        }
    }

    private fun equipmentPreview(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, toolbox: Boolean): List<() -> Unit> {
        val preview = owner.getMethodsByName(if (toolbox) "renderToolbox" else "renderBlock").single()
        val graphics = preview.parameters.single { it.typeAsString == "GuiGraphics" }.nameAsString
        val body = preview.body.orElseThrow()
        val pose = body.findAll(VariableDeclarator::class.java).single { it.typeAsString == "PoseStack" }
        val initializer = pose.initializer.orElseThrow().asMethodCallExpr()
        val declaration = pose.findAncestor(ExpressionStmt::class.java).orElseThrow()
        require(declaration.parentNode.orElse(null) === body && initializer.toString() == "$graphics.pose()")
        val draws = body.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" }
        require(draws.size == if (toolbox) 3 else 1)
        val factories = draws.map { draw ->
            require(draw.arguments.single().toString() == graphics)
            val factory = draw.scope.orElseThrow().asMethodCallExpr()
            require(factory.nameAsString == "of" && factory.scope.orElseThrow().toString() == "GuiGameElement" && factory.arguments.size == 1)
            factory
        }
        val batch = "modporterBlockBatch"
        require(body.findAll(VariableDeclarator::class.java).none { it.nameAsString == batch })
        val compartmentTint = if (toolbox) toolboxCompartments(owner) else null
        used = true
        toolboxUsed = toolboxUsed || toolbox
        notes += ReportNote("GUI pose", "${fileOf(unit)}: retain the equipment model transforms and default item lighting in one preview, with the parts sharing depth.")
        return listOf({
            body.addStatement(body.statements.indexOf(declaration), StaticJavaParser.parseStatement(
                "$helper $batch = $helper.equipmentPreview($graphics);"
            ))
            initializer.setScope(NameExpr(batch))
            for ((factory, draw) in factories.zip(draws)) {
                factory.setScope(NameExpr(batch)).setName("block")
                draw.setName("draw").arguments.clear()
            }
            body.addStatement("$batch.submit();")
            compartmentTint?.invoke()
            if (toolbox) unit.imports.removeIf { it.nameAsString in TOOLBOX_RENDER_IMPORTS }
        })
    }

    /** The drawers keep vanilla item and count extraction. Hover tint writes RGB while preserving framebuffer alpha. */
    private fun toolboxCompartments(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val background = owner.getMethodsByName("renderBg").single()
        val graphics = background.parameters.single { it.typeAsString == "GuiGraphics" }.nameAsString
        val body = background.body.orElseThrow()
        val pose = body.findAll(VariableDeclarator::class.java).single { it.typeAsString == "PoseStack" }
        require(pose.initializer.orElseThrow().toString() == "$graphics.pose()")
        val calls = body.findAll(MethodCallExpr::class.java)
        val moves = calls.filter { it.scope.orElse(null)?.toString() == pose.nameAsString }
        require(moves.map { it.nameAsString } == listOf("pushPose", "translate", "popPose") &&
            moves[1].arguments.map { it.toString() } == listOf("0", "0", "100"))
        val state = calls.filter { it.scope.orElse(null)?.toString() == "RenderSystem" }
        require(state.map { it.toString() } == listOf(
            "RenderSystem.enableDepthTest()", "RenderSystem.disableDepthTest()", "RenderSystem.colorMask(true, true, true, false)",
            "RenderSystem.colorMask(true, true, true, true)", "RenderSystem.enableDepthTest()"
        ))
        val fill = calls.single { it.nameAsString == "fillGradient" && it.scope.orElse(null)?.toString() == graphics }
        require(fill.arguments.size == 6 && fill.getArgument(4).toString() == "slotColor" && fill.getArgument(5).toString() == "slotColor")
        return {
            check(pose.findAncestor(ExpressionStmt::class.java).orElseThrow().remove())
            for (call in moves + state) check((call.parentNode.orElseThrow() as ExpressionStmt).remove())
            fill.arguments.removeLast()
            fill.arguments.addFirst(NameExpr(graphics))
            fill.setScope(StaticJavaParser.parseExpression(slotHighlight)).setName("fill")
        }
    }

    /** The audited fan subclasses draw one full liquid or fire model into the parent's rotated depth surface. */
    private fun fanAttachment(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val method = owner.getMethodsByName("renderAttachedBlock").single()
        val graphics = method.parameters.single().nameAsString
        val body = method.body.orElseThrow()
        val draw = (body.statements.single() as ExpressionStmt).expression.asMethodCallExpr()
        val lighting = draw.scope.orElseThrow().asMethodCallExpr()
        val offset = lighting.scope.orElseThrow().asMethodCallExpr()
        val zoom = offset.scope.orElseThrow().asMethodCallExpr()
        val factory = zoom.scope.orElseThrow().asMethodCallExpr()
        require(draw.nameAsString == "render" && draw.arguments.single().toString() == graphics &&
            lighting.nameAsString == "lighting" && lighting.arguments.single().toString() == "AnimatedKinetics.DEFAULT_LIGHTING" &&
            offset.nameAsString == "atLocal" && offset.arguments.map { it.toString() } == listOf("0", "0", "2") &&
            zoom.nameAsString == "scale" && zoom.arguments.single().toString() == "SCALE" &&
            factory.nameAsString == "of" && factory.scope.orElseThrow().toString() == "GuiGameElement" && factory.arguments.size == 1)
        val arg0 = factory.getArgument(0)
        val liquid = runCatching {
            val resolved = arg0.calculateResolvedType()
            resolved.isReferenceType && (resolved.asReferenceType().qualifiedName == "net.minecraft.world.level.material.Fluid" ||
                resolved.asReferenceType().allAncestors.any { it.qualifiedName == "net.minecraft.world.level.material.Fluid" })
        }.getOrNull() ?: arg0.toString().startsWith("Fluids.")
        return listOf({
            method.getParameter(0).setType(helper)
            val model = MethodCallExpr(NameExpr(graphics), if (liquid) "fluid" else "block").addArgument(factory.getArgument(0).clone())
            val scaled = MethodCallExpr(model, "scale").addArgument(zoom.getArgument(0).clone())
            val positioned = MethodCallExpr(scaled, "atLocal")
            offset.arguments.forEach { positioned.addArgument(it.clone()) }
            check(draw.replace(MethodCallExpr(positioned, "draw")))
            unit.imports.removeIf { it.nameAsString in setOf(
                "net.createmod.catnip.gui.element.GuiGameElement", "net.createmod.catnip.api.client.gui.element.GuiGameElement",
                "net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.gui.GuiGraphicsExtractor") ||
                it.nameAsString.endsWith(".AnimatedKinetics") }
            Unit
        })
    }

    /** Record the existing Catnip UV scroll and full-bright cutout in the same depth image as the three burner models. */
    private fun scrollingFlame(unit: CompilationUnit, body: BlockStmt, graphics: String, pose: String, batch: String,
                               consumed: MutableSet<NameExpr>): () -> Unit {
        val draw = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renderInto" }
        val light = draw.scope.orElseThrow().asMethodCallExpr()
        val shift = light.scope.orElseThrow().asMethodCallExpr()
        val partial = shift.scope.orElseThrow().asMethodCallExpr()
        require(draw.arguments.size == 2 && draw.getArgument(0).toString() == pose &&
            light.nameAsString == "light" && light.arguments.size == 1 && shift.nameAsString == "shiftUVScrolling" &&
            shift.arguments.size == 3 && partial.nameAsString == "partial" && partial.scope.orElseThrow().toString() == "CachedBuffers" &&
            partial.arguments.size == 2)
        val buffer = draw.getArgument(1).asMethodCallExpr()
        val bufferSource = buffer.scope.orElseThrow().asMethodCallExpr()
        val graphicsUse = bufferSource.scope.orElseThrow().asNameExpr()
        require(buffer.nameAsString == "getBuffer" && buffer.arguments.single().toString() == "RenderType.cutoutMipped()" &&
            bufferSource.nameAsString == "bufferSource" && bufferSource.arguments.isEmpty() && graphicsUse.nameAsString == graphics)
        consumed += graphicsUse
        claimedBufferSources += bufferSource
        return {
            val replacement = MethodCallExpr(NameExpr(batch), "scrollingCutout")
            (partial.arguments.toList() + shift.arguments + light.arguments).forEach { replacement.addArgument(it.clone()) }
            check(draw.replace(replacement))
            unit.imports.removeIf { it.nameAsString in setOf("net.createmod.catnip.render.CachedBuffers", "net.minecraft.client.renderer.RenderType") }
            unit.imports.firstOrNull { it.nameAsString == "net.createmod.catnip.render.SpriteShiftEntry" }?.let {
                check(it.replace(ImportDeclaration("net.createmod.catnip.api.client.render.SpriteShiftEntry", false, false)))
            }
            notes += ReportNote("GUI pose", "${fileOf(unit)}: the original UV offsets and full-bright cutout flame are submitted " +
                "inside the burner's model depth image, after the shell, blaze and rods.")
        }
    }

    private fun fluidOperations(unit: CompilationUnit, body: BlockStmt, graphics: String, pose: String, batch: String,
                                consumed: MutableSet<NameExpr>): List<() -> Unit> {
        val buffer = body.findAll(VariableDeclarator::class.java).single { it.typeAsString == "BufferSource" }
        val getter = buffer.initializer.orElseThrow().asMethodCallExpr()
        require(getter.nameAsString == "bufferSource" && getter.arguments.isEmpty() && getter.scope.orElseThrow().toString() == graphics)
        consumed += getter.scope.orElseThrow().asNameExpr()
        claimedBufferSources += getter
        val bufferName = buffer.nameAsString
        val calls = body.findAll(MethodCallExpr::class.java)
        val flush = calls.single { it.nameAsString == "endBatch" && it.scope.orElse(null).toString() == bufferName }
        require(flush.arguments.isEmpty())
        val fluidBoxes = calls.filter { it.nameAsString == "renderFluidBox" }
        require(fluidBoxes.isNotEmpty() && fluidBoxes.all { box ->
            box.arguments.size == 12 && box.scope.orElseThrow().toString() == "NeoForgeCatnipServices.FLUID_RENDERER" &&
                box.getArgument(8).toString() == pose && box.begin.orElseThrow().isBefore(flush.begin.orElseThrow())
        })
        val bufferUses = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        bufferUses += flush.scope.orElseThrow().asNameExpr()
        for (box in fluidBoxes) {
            when (val capture = box.getArgument(7)) {
                is NameExpr -> {
                    require(capture.nameAsString == bufferName)
                    bufferUses += capture
                }
                is MethodCallExpr -> {
                    require(capture.nameAsString == "bufferSource" && capture.arguments.isEmpty() && capture.scope.orElseThrow().toString() == graphics)
                    consumed += capture.scope.orElseThrow().asNameExpr()
                    claimedBufferSources += capture
                }
                else -> error("Unexpected legacy fluid buffer in ${fileOf(unit)}: $capture")
            }
        }
        require(body.findAll(NameExpr::class.java).filter { it.nameAsString == bufferName }.all { it in bufferUses })
        val flips = calls.filter { it.nameAsString == "flipForGuiRender" }
        require(flips.isNotEmpty() && flips.all { it.scope.orElseThrow().toString() == "UIRenderHelper" && it.arguments.single().toString() == pose })
        val oldLighting = calls.filter { it.nameAsString in setOf("applyLighting", "setupFor3DItems") }
        claimedFluidBoxes.addAll(fluidBoxes)
        return listOf({
            check(buffer.parentNode.orElseThrow().parentNode.orElseThrow().remove())
            for (box in fluidBoxes) {
                box.setScope(NameExpr(batch)).setName("fluidBox")
                box.arguments.removeAt(8)
                box.arguments.removeAt(7)
            }
            flush.setScope(NameExpr(batch)).setName("finishFluid")
            for (flip in flips) flip.setScope(StaticJavaParser.parseExpression("net.createmod.catnip.api.client.gui.UIRenderHelper"))
            for (lighting in oldLighting) {
                val st = lighting.parentNode.orElse(null)
                if (st?.parentNode?.isPresent == true) check(st.remove())
            }
            unit.imports.removeIf { it.nameAsString in FLUID_IMPORTS }
        })
    }

    /** The four source subcategories apply an XY translation and uniform zoom around one depth-isolated animation. */
    private fun assemblyPoses(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val poses = owner.findAll(VariableDeclarator::class.java).filter { it.typeAsString == "PoseStack" }
        require(poses.size == 4)
        val actions = poses.map { pose ->
            val declaration = pose.parentNode.orElseThrow().parentNode.orElseThrow()
            val body = declaration.parentNode.orElseThrow() as BlockStmt
            val name = pose.nameAsString
            val calls = body.findAll(NameExpr::class.java).filter { it.nameAsString == name }.map { use ->
                val operation = use.parentNode.orElseThrow() as MethodCallExpr
                require(operation.scope.orElse(null) === use)
                operation
            }
            require(calls.map { it.nameAsString } == listOf("pushPose", "translate", "scale", "popPose"))
            require(calls[1].arguments.size == 3 && calls[1].getArgument(2).toString() == "0")
            val scale = calls[2].arguments.map { it.toString() }
            require(scale == List(3) { ".6f" } || scale == List(3) { ".75f" })
            val action: () -> Unit = {
                pose.setType("org.joml.Matrix3x2fStack")
                calls[0].setName("pushMatrix")
                calls[1].arguments.removeLast()
                calls[2].arguments.removeLast()
                calls[3].setName("popMatrix")
            }
            action
        }
        notes += ReportNote("GUI pose", "${fileOf(unit)}: keep the recipe step's translation and zoom on the parent GUI matrix. Its animation retains depth inside the image.")
        return actions + { unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }; Unit }
    }

    /** The recipe grid draws one flat slot per cell, then a separate crafter image and its count label. */
    private fun mechanicalCraftingPoses(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val draw = owner.getMethodsByName("draw").single().body.orElseThrow()
        val renderer = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "CrafterIngredientRenderer" }
        val ingredient = renderer.getMethodsByName("render").single().body.orElseThrow()
        val region = listOf(draw, ingredient)
        val expected = listOf(
            listOf("pushPose", "translate", "pushPose", "translate", "scale", "popPose", "popPose", "pushPose", "translate", "popPose"),
            listOf("pushPose", "scale", "popPose")
        )
        val poses = region.mapIndexed { index, body ->
            val pose = body.findAll(VariableDeclarator::class.java).single { variable ->
                variable.typeAsString == "PoseStack" && (variable.initializer.orElse(null) as? MethodCallExpr)?.nameAsString == "pose"
            }
            val operations = body.findAll(NameExpr::class.java).filter { it.nameAsString == pose.nameAsString }.map { use ->
                (use.parentNode.orElseThrow() as MethodCallExpr).also { require(it.scope.orElse(null) === use) }
            }
            require(operations.map { it.nameAsString } == expected[index])
            pose to operations
        }
        val labelRaise = poses[0].second[8]
        require(labelRaise.arguments.map { it.toString() } == listOf("0", "0", "300"))
        require(poses[0].second.filter { it.nameAsString == "translate" && it !== labelRaise }.all {
            it.getArgument(2).toString() == "0"
        })
        require(poses.flatMap { it.second }.filter { it.nameAsString == "scale" }.all { scale ->
            scale.arguments.map { it.toString() } == listOf("scale", "scale", "scale")
        })
        val unusedModelView = ingredient.findAll(VariableDeclarator::class.java).single { it.nameAsString == "modelViewStack" }
        val snapshots = ingredient.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "modelViewStack" }
        require(snapshots.map { it.nameAsString } == listOf("mulPose", "pushPose", "popPose") &&
            snapshots.first().arguments.single().toString() == "RenderSystem.getModelViewMatrix()")
        val globalState = ingredient.findAll(MethodCallExpr::class.java).filter { call ->
            call.scope.orElse(null)?.toString() == "RenderSystem" && call.parentNode.orElse(null) is ExpressionStmt
        }
        require(globalState.map { it.nameAsString } == listOf("applyModelViewMatrix", "enableDepthTest", "disableBlend", "applyModelViewMatrix"))
        return listOf({
            for ((pose, operations) in poses) {
                pose.setType("org.joml.Matrix3x2fStack")
                for (operation in operations) when (operation.nameAsString) {
                    "pushPose" -> operation.setName("pushMatrix")
                    "popPose" -> operation.setName("popMatrix")
                    else -> operation.arguments.removeLast()
                }
            }
            for (call in snapshots + globalState) {
                val st = call.parentNode.orElse(null)
                if (st?.parentNode?.isPresent == true) check(st.remove())
            }
            check(unusedModelView.parentNode.orElseThrow().parentNode.orElseThrow().remove())
            unit.imports.removeIf { it.nameAsString in setOf("com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.systems.RenderSystem") }
            notes += ReportNote("GUI pose", "${fileOf(unit)}: keep the scaled recipe cells and ingredient item/decorations on the 2D matrix. " +
                "The crafter keeps its own depth image and the count is submitted after it. The ingredient renderer's unchanged model-view " +
                "copy and global GL toggles are replaced by the target item and decoration extraction.")
            Unit
        })
    }

    fun generated(): Map<Path, String> {
        if (!used && !legacyWindows.usesBlockBatch) return emptyMap()
        // The audited legacy build selects Catnip 1.0.52 via its Ponder pin. Keep its config command usable in the
        // same client, where the server sends the command tree before any of these recipe screens can be opened.
        val templates = listOf("LegacyGuiBlockBatch" to pkg, "LegacyCatnipArguments" to pkg.substringBeforeLast('.') + ".command")
        return (templates + listOfNotNull(("LegacyGuiSlotHighlight" to pkg).takeIf { toolboxUsed }))
            .associate { (name, scope) ->
                val resource = "/rules/neoforge1211to2612/$name.java.template"
                val text = requireNotNull(javaClass.getResourceAsStream(resource)).bufferedReader().use { it.readText() }
                project.resolve("src/main/java/${scope.replace('.', '/')}/$name.java") to text.replace("@PACKAGE@", scope).replace("@MODID@", modId)
            }
    }

    companion object {
        private val TOOLBOX_RENDER_IMPORTS = setOf("com.mojang.blaze3d.systems.RenderSystem",
            "net.createmod.catnip.gui.element.GuiGameElement", "net.createmod.catnip.api.client.gui.element.GuiGameElement")
        private val MODEL_OPERATIONS = setOf("rotate", "rotateBlock", "scale", "atLocal")
        private val FLUID_IMPORTS = setOf("net.createmod.catnip.gui.UIRenderHelper", "net.createmod.catnip.platform.NeoForgeCatnipServices",
            "net.minecraft.client.renderer.MultiBufferSource.BufferSource", "com.mojang.blaze3d.platform.Lighting")
    }
}
