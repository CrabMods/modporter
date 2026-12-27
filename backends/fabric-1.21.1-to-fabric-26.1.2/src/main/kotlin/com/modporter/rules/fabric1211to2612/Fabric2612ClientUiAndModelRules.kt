package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Verified MC 1.21.1 -> 26.1.2 client GUI, input event, selection list, and ItemProperties
 * AST transformations.
 */
internal object Fabric2612ClientUiAndModelRules {
    val RULE_IDS = setOf(
        "fabric.h2.gui-draw-compat",
        "fabric.h2.screen-input-events",
        "fabric.h2.selection-list-api",
        "fabric.h2.item-model-properties",
        "fabric.h2.key-mapping-api",
        "fabric.h2.gl-util-to-gpu-device",
        "fabric.h2.game-renderer-distance",
        "fabric.h2.client-level-cloud-height",
        "fabric.h2.world-render-events",
        "fabric.h2.client-chat-and-camera-api",
        "fabric.h2.delta-tracker-timer",
        "fabric.h2.screen-events-api",
    )

    private const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val GUI_EXTRACTOR = "net.minecraft.client.gui.GuiGraphicsExtractor"
    private const val RENDER_TYPE_OLD = "net.minecraft.client.renderer.RenderType"
    private const val RENDER_TYPE_NEW = "net.minecraft.client.renderer.rendertype.RenderType"
    private const val RENDER_PIPELINES = "net.minecraft.client.renderer.RenderPipelines"
    private const val GUI_EVENT_LISTENER = "net.minecraft.client.gui.components.events.GuiEventListener"
    private const val CONTAINER_EVENT_HANDLER = "net.minecraft.client.gui.components.events.ContainerEventHandler"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val ABSTRACT_WIDGET = "net.minecraft.client.gui.components.AbstractWidget"
    private const val ABSTRACT_SELECTION_LIST = "net.minecraft.client.gui.components.AbstractSelectionList"
    private const val OBJECT_SELECTION_LIST = "net.minecraft.client.gui.components.ObjectSelectionList"
    private const val CONTAINER_OBJECT_SELECTION_LIST = "net.minecraft.client.gui.components.ContainerObjectSelectionList"
    private const val SELECTION_LIST_ENTRY = "net.minecraft.client.gui.components.AbstractSelectionList.Entry"
    private const val OBJECT_SELECTION_LIST_ENTRY = "net.minecraft.client.gui.components.ObjectSelectionList.Entry"
    private const val CONTAINER_SELECTION_LIST_ENTRY = "net.minecraft.client.gui.components.ContainerObjectSelectionList.Entry"
    private const val ITEM_PROPERTIES = "net.minecraft.client.renderer.item.ItemProperties"
    private const val CLAMPED_ITEM_PROP_FN = "net.minecraft.client.renderer.item.ClampedItemPropertyFunction"
    private const val ITEM_PROP_FN = "net.minecraft.client.renderer.item.ItemPropertyFunction"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private const val KEY_MAPPING = "net.minecraft.client.KeyMapping"
    private const val KEY_BINDING_HELPER = "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper"
    private const val KEY_MAPPING_HELPER = "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper"
    private const val GL_UTIL = "com.mojang.blaze3d.platform.GlUtil"
    private const val GAME_RENDERER = "net.minecraft.client.renderer.GameRenderer"
    private const val CLIENT_LEVEL = "net.minecraft.client.multiplayer.ClientLevel"
    private const val WORLD_RENDER_EVENTS = "net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents"
    private const val LEVEL_RENDER_EVENTS = "net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents"
    private const val CHAT_COMPONENT = "net.minecraft.client.gui.components.ChatComponent"
    private const val CAMERA = "net.minecraft.client.Camera"
    private const val CLIENT_INPUT = "net.minecraft.client.player.ClientInput"
    private const val LEGACY_INPUT = "net.minecraft.client.player.Input"
    private const val DELTA_TRACKER_TIMER = "net.minecraft.client.DeltaTracker.Timer"
    private const val SCREEN_EVENTS = "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents"

    private val KEY_CATEGORY_CONSTANTS = mapOf(
        "CATEGORY_MOVEMENT" to "MOVEMENT",
        "CATEGORY_MISC" to "MISC",
        "CATEGORY_MULTIPLAYER" to "MULTIPLAYER",
        "CATEGORY_GAMEPLAY" to "GAMEPLAY",
        "CATEGORY_INVENTORY" to "INVENTORY",
        "CATEGORY_CREATIVE" to "CREATIVE",
        "CATEGORY_SPECTATOR" to "SPECTATOR",
        "CATEGORY_DEBUG" to "DEBUG",
    )

    private val LIST_TYPES = setOf(ABSTRACT_SELECTION_LIST, OBJECT_SELECTION_LIST, CONTAINER_OBJECT_SELECTION_LIST)
    private val ENTRY_TYPES = setOf(SELECTION_LIST_ENTRY, OBJECT_SELECTION_LIST_ENTRY, CONTAINER_SELECTION_LIST_ENTRY)
    private val LISTENER_TYPES = setOf(GUI_EVENT_LISTENER, CONTAINER_EVENT_HANDLER, SCREEN, ABSTRACT_WIDGET) + LIST_TYPES + ENTRY_TYPES

    data class ClientRuleState(
        var needGuiDrawCompat: Boolean = false,
        var needItemVisuals: Boolean = false,
        var needKeyCategories: Boolean = false,
        var needLegacyClientLevelCompat: Boolean = false,
    )

    fun applyFileRules(
        file: Path,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
        parser: JavaParser,
        drawCompatFqn: String,
        itemVisualsFqn: String,
        state: ClientRuleState,
        hitRules: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        ensureImport: (CompilationUnit, String) -> Unit,
        keyCategoriesFqn: String = "com.example.modporter_compat.LegacyKeyCategories",
        modIdForKeys: String? = null,
        legacyClientLevelFqn: String = "com.example.modporter_compat.LegacyClientLevelCompat",
    ) {
        fun parseExpr(src: String): Expression =
            parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expr: $src") }
        fun parseStmt(src: String) =
            parser.parseStatement(src).result.orElseThrow { IllegalStateException("Failed to parse stmt: $src") }
        fun parseParam(src: String) =
            parser.parseParameter(src).result.orElseThrow { IllegalStateException("Failed to parse param: $src") }
        fun parseMethod(src: String) =
            parser.parseMethodDeclaration(src).result.orElseThrow { IllegalStateException("Failed to parse method: $src") }

        val guiTypes = setOf(GUI_GRAPHICS, GUI_EXTRACTOR)

        // 1. GuiGraphics: drawCenteredString -> centeredText, fill(RenderType.guiTextHighlight(), ...) -> RenderPipelines.GUI_TEXT_HIGHLIGHT,
        //    and value-returning drawString(...) -> GuiDrawCompat.drawString(...)
        var removedGuiTextHighlightRenderType = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope) ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, guiTypes)) continue
            when (mc.nameAsString) {
                "drawCenteredString" -> {
                    mc.setName("centeredText")
                    hitRules.add("fabric.h2.gui-draw-compat")
                }
                "fill" -> {
                    if (mc.arguments.size == 6) {
                        val arg0 = mc.getArgument(0) as? MethodCallExpr
                        if (arg0 != null && arg0.nameAsString == "guiTextHighlight" && arg0.arguments.isEmpty()) {
                            val rtScope = arg0.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                            if (rtScope == RENDER_TYPE_OLD || rtScope == RENDER_TYPE_NEW) {
                                arg0.replace(parseExpr("RenderPipelines.GUI_TEXT_HIGHLIGHT"))
                                ensureImport(cu, RENDER_PIPELINES)
                                removedGuiTextHighlightRenderType = true
                                hitRules.add("fabric.h2.gui-draw-compat")
                            }
                        }
                    }
                }
                "drawString" -> {
                    val isStatement = mc.parentNode.orElse(null) is ExpressionStmt
                    if (!isStatement && mc.arguments.size in 5..6) {
                        state.needGuiDrawCompat = true
                        val helperRef = if (r.isSimpleNameSafeAt(mc, "GuiDrawCompat", drawCompatFqn, willImportTarget = true, allowVarCollision = false)) {
                            ensureImport(cu, drawCompatFqn)
                            "GuiDrawCompat"
                        } else {
                            drawCompatFqn
                        }
                        val newArgs = NodeList<Expression>()
                        newArgs.add(scope.clone())
                        mc.arguments.forEach { newArgs.add(it.clone()) }
                        mc.replace(MethodCallExpr(parseExpr(helperRef), "drawString", newArgs))
                        hitRules.add("fabric.h2.gui-draw-compat")
                    }
                }
            }
        }
        if (removedGuiTextHighlightRenderType) {
            val stillUsesRt = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RenderType" } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "RenderType" }
            if (!stillUsesRt) {
                cu.imports.removeIf { !it.isStatic && (it.nameAsString == RENDER_TYPE_OLD || it.nameAsString == RENDER_TYPE_NEW) }
            }
        }

        // 2. Screen / GuiEventListener / AbstractWidget input callbacks -> KeyEvent, CharacterEvent, MouseButtonEvent
        migrateInputEvents(file, cu, r, hitRules, refusals, ::parseExpr, ::parseStmt, ::parseParam)

        // 3. AbstractSelectionList / ObjectSelectionList & Entry 26.1.2 API migration
        migrateSelectionLists(file, cu, r, hitRules, refusals, ::parseExpr, ::parseMethod)

        // 4. ItemProperties.register(...) -> LegacyItemVisuals.registerProperty(...) + KeyMapping + Client APIs
        migrateItemProperties(file, cu, r, itemVisualsFqn, keyCategoriesFqn, modIdForKeys, legacyClientLevelFqn, state, hitRules, refusals, ensureImport, ::parseExpr)
    }

    private enum class InputKind(
        val methodName: String,
        val paramTypes: List<String>,
        val eventFqn: String,
        val accessors: List<String>,
        val extraBoolParam: Boolean = false,
    ) {
        KEY_PRESSED("keyPressed", listOf("int", "int", "int"), "net.minecraft.client.input.KeyEvent", listOf("key", "scancode", "modifiers")),
        KEY_RELEASED("keyReleased", listOf("int", "int", "int"), "net.minecraft.client.input.KeyEvent", listOf("key", "scancode", "modifiers")),
        CHAR_TYPED("charTyped", listOf("char", "int"), "net.minecraft.client.input.CharacterEvent", listOf("codepoint")),
        MOUSE_CLICKED("mouseClicked", listOf("double", "double", "int"), "net.minecraft.client.input.MouseButtonEvent", listOf("x", "y", "button"), extraBoolParam = true),
        MOUSE_RELEASED("mouseReleased", listOf("double", "double", "int"), "net.minecraft.client.input.MouseButtonEvent", listOf("x", "y", "button")),
        MOUSE_DRAGGED("mouseDragged", listOf("double", "double", "int", "double", "double"), "net.minecraft.client.input.MouseButtonEvent", listOf("x", "y", "button")),
    }

    private data class HandlerInfo(
        val method: MethodDeclaration,
        val kind: InputKind,
        val origParams: List<Parameter>,
        val eventVar: String,
        val dblVar: String,
        val reassigned: Set<String>,
    ) {
        fun forwardsCall(args: List<Expression>, kind: InputKind): Boolean {
            if (this.kind != kind) return false
            val lead = if (kind == InputKind.CHAR_TYPED) 2 else kind.accessors.size
            if (args.size < lead) return false
            return (0 until lead).all { i ->
                val pName = origParams[i].nameAsString
                (args[i] as? NameExpr)?.nameAsString == pName && pName !in reassigned
            }
        }
    }

    private fun migrateInputEvents(
        file: Path,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
        hitRules: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        parseExpr: (String) -> Expression,
        parseStmt: (String) -> com.github.javaparser.ast.stmt.Statement,
        parseParam: (String) -> Parameter,
    ) {
        val byName = InputKind.entries.associateBy { it.methodName }
        val handlers = linkedMapOf<MethodDeclaration, HandlerInfo>()
        val forwardedCharModifierNodes = mutableSetOf<NameExpr>()

        // Phase A: discover handlers on proven GuiEventListener subtypes
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (!r.hasSuperType(td, LISTENER_TYPES)) continue
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                val kind = byName[md.nameAsString] ?: continue
                if (md.isStatic || md.body.isEmpty) continue
                if (md.typeAsString != "boolean") continue
                if (md.parameters.map { it.typeAsString } != kind.paramTypes) continue
                val usedNames = md.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
                fun fresh(base: String): String {
                    var c = base
                    var i = 0
                    while (!usedNames.add(c)) c = "${base}${++i}"
                    return c
                }
                val reassigned = md.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
                    md.findAll(UnaryExpr::class.java).mapNotNull { (it.expression as? NameExpr)?.nameAsString }.toSet()
                handlers[md] = HandlerInfo(
                    method = md,
                    kind = kind,
                    origParams = md.parameters.toList(),
                    eventVar = fresh("modporterEvent"),
                    dblVar = fresh("modporterDoubleClick"),
                    reassigned = reassigned,
                )
            }
        }

        // Phase B: inspect & rewrite calls to listener input callbacks
        val plannedCallRewrites = mutableListOf<Pair<MethodCallExpr, NodeList<Expression>>>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val kind = byName[mc.nameAsString] ?: continue
            if (mc.arguments.size != kind.paramTypes.size) continue
            val isListenerCall = when {
                mc.scope.map { it is SuperExpr }.orElse(false) -> {
                    val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                    td != null && r.hasSuperType(td, LISTENER_TYPES)
                }
                mc.scope.isPresent -> {
                    val sf = r.resolveExprType(mc.scope.get())
                    sf != null && r.isSubtypeOrEqual(sf, LISTENER_TYPES)
                }
                else -> {
                    val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                    td != null && r.hasSuperType(td, LISTENER_TYPES)
                }
            }
            if (!isListenerCall) continue
            val enclosingMd = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
            val handler = handlers[enclosingMd]
            val forwards = handler?.forwardsCall(mc.arguments, kind) == true
            if (kind == InputKind.CHAR_TYPED && forwards) {
                (mc.getArgument(1) as? NameExpr)?.let { forwardedCharModifierNodes.add(it) }
            }
            val newArgs = NodeList<Expression>()
            if (forwards) {
                newArgs.add(NameExpr(handler!!.eventVar))
                if (kind.extraBoolParam) newArgs.add(NameExpr(handler.dblVar))
                if (kind == InputKind.MOUSE_DRAGGED) {
                    newArgs.add(mc.getArgument(3).clone())
                    newArgs.add(mc.getArgument(4).clone())
                }
            } else {
                val orig = mc.arguments.toList()
                val synth = when (kind) {
                    InputKind.KEY_PRESSED, InputKind.KEY_RELEASED ->
                        parseExpr("new ${kind.eventFqn}(${orig[0].clone()}, ${orig[1].clone()}, ${orig[2].clone()})")
                    InputKind.CHAR_TYPED -> {
                        val modArg = orig[1]
                        if (modArg is IntegerLiteralExpr && modArg.value == "0") {
                            parseExpr("new ${kind.eventFqn}((int) (${orig[0].clone()}))")
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.screen-input-events",
                                    file,
                                    mc.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Synthetic charTyped call passes non-zero modifier argument '$modArg', which 26.1.2 CharacterEvent does not carry: $mc",
                                )
                            )
                            continue
                        }
                    }
                    InputKind.MOUSE_CLICKED, InputKind.MOUSE_RELEASED, InputKind.MOUSE_DRAGGED ->
                        parseExpr("new ${kind.eventFqn}(${orig[0].clone()}, ${orig[1].clone()}, new net.minecraft.client.input.MouseButtonInfo(${orig[2].clone()}, 0))")
                }
                newArgs.add(synth)
                if (kind.extraBoolParam) newArgs.add(BooleanLiteralExpr(false))
                if (kind == InputKind.MOUSE_DRAGGED) {
                    newArgs.add(orig[3].clone())
                    newArgs.add(orig[4].clone())
                }
            }
            plannedCallRewrites.add(mc to newArgs)
        }

        // Phase C: verify charTyped handlers don't read `modifiers` outside forwarding calls (fail closed!)
        val validHandlers = mutableListOf<HandlerInfo>()
        for (h in handlers.values) {
            if (h.kind == InputKind.CHAR_TYPED) {
                val modName = h.origParams[1].nameAsString
                val nonForwardedReads = h.method.body.get().findAll(NameExpr::class.java)
                    .filter { it.nameAsString == modName && it !in forwardedCharModifierNodes }
                if (nonForwardedReads.isNotEmpty()) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.screen-input-events",
                            file,
                            h.method.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] charTyped reads modifier parameter '$modName' outside super.charTyped forwarding; 26.1.2 CharacterEvent carries only codepoint.",
                        )
                    )
                    continue
                }
            }
            validHandlers.add(h)
        }

        for ((mc, newArgs) in plannedCallRewrites) {
            mc.setArguments(newArgs)
            hitRules.add("fabric.h2.screen-input-events")
        }
        for (h in validHandlers) {
            val md = h.method
            val newParams = NodeList(parseParam("${h.kind.eventFqn} ${h.eventVar}"))
            if (h.kind.extraBoolParam) newParams.add(parseParam("boolean ${h.dblVar}"))
            if (h.kind == InputKind.MOUSE_DRAGGED) {
                newParams.add(h.origParams[3].clone())
                newParams.add(h.origParams[4].clone())
            }
            md.setParameters(newParams)
            val body = md.body.get()
            for ((idx, acc) in h.kind.accessors.withIndex().reversed()) {
                val p = h.origParams[idx]
                // Only emit local unpack if body still references this parameter name
                if (body.findAll(NameExpr::class.java).any { it.nameAsString == p.nameAsString }) {
                    val exprStr = if (h.kind == InputKind.CHAR_TYPED) "(char) ${h.eventVar}.$acc()" else "${h.eventVar}.$acc()"
                    body.addStatement(0, parseStmt("${p.typeAsString} ${p.nameAsString} = $exprStr;"))
                }
            }
            hitRules.add("fabric.h2.screen-input-events")
        }
    }

    private fun migrateSelectionLists(
        file: Path,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
        hitRules: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        parseExpr: (String) -> Expression,
        parseMethod: (String) -> MethodDeclaration,
    ) {
        for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isList = r.hasSuperType(td, LIST_TYPES)
            val isEntry = !isList && r.hasSuperType(td, ENTRY_TYPES)
            if (!isList && !isEntry) continue

            if (isList) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.isStatic) continue
                    when {
                        md.nameAsString == "getDefaultScrollbarPosition" && md.parameters.isEmpty() -> {
                            md.setName("scrollBarX")
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                        md.nameAsString == "isSelectedItem" && md.parameters.size == 1 -> {
                            md.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Override" }
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                        md.nameAsString in setOf("renderListBackground", "renderListSeparators") && md.parameters.size == 1 -> {
                            val newName = md.nameAsString.replaceFirst("render", "extract")
                            md.setName(newName)
                            md.findAll(MethodCallExpr::class.java).forEach { call ->
                                if (call.scope.map { it is SuperExpr }.orElse(false) &&
                                    call.nameAsString in setOf("renderListBackground", "renderListSeparators") &&
                                    call.arguments.size == 1
                                ) {
                                    call.setName(newName)
                                }
                            }
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                    }
                }
                // Calls inside the selection list subclass (unqualified or `this.*`)
                for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                    val isSelf = mc.scope.isEmpty || mc.scope.map { it is ThisExpr }.orElse(false)
                    if (!isSelf) continue
                    if (td.getMethodsByName(mc.nameAsString).isNotEmpty()) continue
                    val prefix = mc.scope.map { "$it." }.orElse("")
                    when {
                        mc.nameAsString == "getEntry" && mc.arguments.size == 1 -> {
                            mc.replace(parseExpr("${prefix}children().get(${mc.getArgument(0).clone()})"))
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                        mc.nameAsString == "getMaxScroll" && mc.arguments.isEmpty() -> {
                            mc.setName("maxScrollAmount")
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                        mc.nameAsString == "getScrollAmount" && mc.arguments.isEmpty() -> {
                            mc.setName("scrollAmount")
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                        mc.nameAsString == "getScrollbarPosition" && mc.arguments.isEmpty() -> {
                            mc.setName("scrollBarX")
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                        mc.nameAsString == "getMaxPosition" && mc.arguments.isEmpty() -> {
                            mc.replace(parseExpr("(${prefix}contentHeight() - 4)"))
                            hitRules.add("fabric.h2.selection-list-api")
                        }
                    }
                }
                // Inherited protected field `itemHeight` -> `defaultEntryHeight` (strictly excluding locals/params/own fields!)
                for (ne in td.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString != "itemHeight") continue
                    if (r.isLocalOrParamOrOwnField(ne, "itemHeight")) continue
                    ne.setName("defaultEntryHeight")
                    hitRules.add("fabric.h2.selection-list-api")
                }
                for (fa in td.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString != "itemHeight") continue
                    val sf = r.resolveExprType(fa.scope) ?: continue
                    if (!r.isSubtypeOrEqual(sf, LIST_TYPES)) continue
                    if (r.declaresOwnField(sf, "itemHeight")) continue
                    fa.setName("defaultEntryHeight")
                    hitRules.add("fabric.h2.selection-list-api")
                }
            }

            if (isEntry) {
                val tdFqn = r.resolveTypeName(td.nameAsString, td)
                val projectAncestorHas10ArgRender = tdFqn != null && r.superTypesOf(tdFqn).any { sup ->
                    val supTd = r.allTypes[sup.replace('$', '.')] ?: return@any false
                    supTd.members.filterIsInstance<MethodDeclaration>().any { m ->
                        !m.isStatic && m.nameAsString == "render" && m.parameters.size == 10
                    }
                }
                if (projectAncestorHas10ArgRender) continue
                for (md in td.members.filterIsInstance<MethodDeclaration>().toList()) {
                    if (md.isStatic || md.nameAsString != "render" || md.parameters.size != 10) continue
                    val p0Fqn = r.resolveTypeFqn(md.parameters[0].type)?.replace('$', '.') ?: continue
                    if (p0Fqn != GUI_GRAPHICS && p0Fqn != GUI_EXTRACTOR) continue
                    if (td.getMethodsByName("extractContent").isNotEmpty()) continue
                    val indexParam = md.parameters[1].nameAsString
                    val indexUsed = md.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == indexParam } }.orElse(false)
                    val indexExpr = if (!indexUsed) {
                        "0"
                    } else {
                        // Find an entry field referencing the owning AbstractSelectionList to compute exact index
                        val listField = td.members.filterIsInstance<FieldDeclaration>()
                            .flatMap { it.variables }
                            .firstOrNull { v ->
                                val ft = r.resolveTypeFqn(v.type)
                                ft != null && r.isSubtypeOrEqual(ft, LIST_TYPES)
                            }
                        if (listField != null) {
                            "this.${listField.nameAsString}.children().indexOf(this)"
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.selection-list-api",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] ObjectSelectionList.Entry.render uses entry index parameter '$indexParam', but no accessible owning selection list field is present to compute it in 26.1.2 extractContent.",
                                )
                            )
                            continue
                        }
                    }
                    md.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Override" }
                    td.addMember(
                        parseMethod(
                            """
                            @Override
                            public void extractContent(net.minecraft.client.gui.GuiGraphicsExtractor modporterG, int modporterMouseX, int modporterMouseY, boolean modporterHovered, float modporterPartialTick) {
                                this.render(modporterG, $indexExpr, this.getContentY(), this.getContentX(), this.getWidth(), this.getContentHeight(), modporterMouseX, modporterMouseY, modporterHovered, modporterPartialTick);
                            }
                            """.trimIndent()
                        )
                    )
                    hitRules.add("fabric.h2.selection-list-api")
                }
            }
        }
    }

    private fun migrateItemProperties(
        file: Path,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
        itemVisualsFqn: String,
        keyCategoriesFqn: String,
        modIdForKeys: String?,
        legacyClientLevelFqn: String,
        state: ClientRuleState,
        hitRules: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        ensureImport: (CompilationUnit, String) -> Unit,
        parseExpr: (String) -> Expression,
    ) {
        var touched = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "register" || mc.arguments.size != 3) continue
            val scopeFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
            if (scopeFqn != ITEM_PROPERTIES) continue
            state.needItemVisuals = true
            touched = true
            val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacyItemVisuals", itemVisualsFqn, willImportTarget = true, allowVarCollision = false)) {
                ensureImport(cu, itemVisualsFqn)
                "LegacyItemVisuals"
            } else {
                itemVisualsFqn
            }
            mc.setScope(parseExpr(helperRef))
            mc.setName("registerProperty")

            val fnArg = mc.getArgument(2)
            if (fnArg is ObjectCreationExpr && fnArg.anonymousClassBody.isPresent) {
                val fnTypeFqn = r.resolveTypeFqn(fnArg.type)?.replace('$', '.')
                val isClamped = fnTypeFqn == CLAMPED_ITEM_PROP_FN
                if (isClamped || fnTypeFqn == ITEM_PROP_FN) {
                    fnArg.setType(r.buildQualifiedType("$helperRef.PropertyFunction"))
                    for (md in fnArg.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()) {
                        if (md.nameAsString == "unclampedCall" && md.parameters.size == 4) {
                            md.setName("call")
                            if (isClamped) {
                                for (ret in md.findAll(ReturnStmt::class.java).toList()) {
                                    val expr = ret.expression.orElse(null) ?: continue
                                    ret.setExpression(parseExpr("net.minecraft.util.Mth.clamp(${expr.clone()}, 0.0F, 1.0F)"))
                                }
                            }
                        }
                        // Inside ItemProperties callback: stack.isFramed() / stack.getFrame() removed in 26.1.2 (now via ItemOwner)
                        for (innerCall in md.findAll(MethodCallExpr::class.java).toList()) {
                            if (innerCall.arguments.isNotEmpty()) continue
                            val innerScope = innerCall.scope.orElse(null) ?: continue
                            val innerFqn = r.resolveExprType(innerScope)?.replace('$', '.') ?: continue
                            if (innerFqn != ITEM_STACK) continue
                            when (innerCall.nameAsString) {
                                "isFramed" -> innerCall.replace(parseExpr("($helperRef.legacyFrame(${innerScope.clone()}) != null)"))
                                "getFrame" -> innerCall.replace(parseExpr("$helperRef.legacyFrame(${innerScope.clone()})"))
                            }
                        }
                    }
                }
            }
            hitRules.add("fabric.h2.item-model-properties")
        }
        if (touched) {
            for ((simple, fqn) in listOf(
                "ItemProperties" to ITEM_PROPERTIES,
                "ClampedItemPropertyFunction" to CLAMPED_ITEM_PROP_FN,
                "ItemPropertyFunction" to ITEM_PROP_FN,
            )) {
                val stillUsed = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                if (!stillUsed) {
                    cu.imports.removeIf { !it.isStatic && it.nameAsString == fqn }
                }
            }
        }

        // 5. Fabric KeyBindingHelper.registerKeyBinding -> KeyMappingHelper.registerKeyMapping +
        //    KeyMapping.CATEGORY_* -> KeyMapping.Category.* + new KeyMapping(..., String category) -> KeyMapping.Category
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "registerKeyBinding" || mc.arguments.size != 1) continue
            val ownerFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
            if (ownerFqn == KEY_BINDING_HELPER || ownerFqn == KEY_MAPPING_HELPER) {
                mc.setName("registerKeyMapping")
                hitRules.add("fabric.h2.key-mapping-api")
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val mappedConst = KEY_CATEGORY_CONSTANTS[fa.nameAsString] ?: continue
            val ownerFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            if (ownerFqn == KEY_MAPPING) {
                fa.replace(parseExpr("net.minecraft.client.KeyMapping.Category.$mappedConst"))
                hitRules.add("fabric.h2.key-mapping-api")
            }
        }
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.arguments.size !in setOf(3, 4) || oce.anonymousClassBody.isPresent) continue
            val typeFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (typeFqn != KEY_MAPPING) continue
            val lastIdx = oce.arguments.size - 1
            val catArg = oce.getArgument(lastIdx)
            val catType = r.resolveExprType(catArg)?.replace('$', '.')
            if (catType != "java.lang.String" && catArg !is com.github.javaparser.ast.expr.StringLiteralExpr) continue
            if (modIdForKeys == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.key-mapping-api",
                        file,
                        oce.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] KeyMapping(String category) -> KeyMapping.Category migration requires a valid fabric.mod.json mod id matching [a-z0-9_.-]+; refusing to invent a fallback namespace.",
                    )
                )
                continue
            }
            state.needKeyCategories = true
            val helperRef = if (r.isSimpleNameSafeAt(oce, "LegacyKeyCategories", keyCategoriesFqn, willImportTarget = true, allowVarCollision = false)) {
                ensureImport(cu, keyCategoriesFqn)
                "LegacyKeyCategories"
            } else {
                keyCategoriesFqn
            }
            oce.setArgument(lastIdx, parseExpr("$helperRef.of(\"$modIdForKeys\", ${catArg.clone()})"))
            hitRules.add("fabric.h2.key-mapping-api")
        }

        // 6. com.mojang.blaze3d.platform.GlUtil -> RenderSystem.getDevice() GPU queries (bytecode-verified GpuDevice)
        var touchedGlUtil = false
        var refusedGlUtil = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val ownerFqn = r.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
            if (ownerFqn != GL_UTIL) continue
            val deviceMethod = if (mc.arguments.isEmpty()) {
                when (mc.nameAsString) {
                    "getRenderer" -> "getRenderer"
                    "getOpenGLVersion" -> "getVersion"
                    "getVendor" -> "getVendor"
                    else -> null
                }
            } else null
            if (deviceMethod != null) {
                mc.replace(parseExpr("com.mojang.blaze3d.systems.RenderSystem.getDevice().$deviceMethod()"))
                touchedGlUtil = true
                hitRules.add("fabric.h2.gl-util-to-gpu-device")
            } else {
                refusedGlUtil = true
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.gl-util-to-gpu-device",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] GlUtil.${mc.nameAsString}() was removed in MC 26.1.2 and has no verified lossless GpuDevice replacement: $mc",
                    )
                )
            }
        }
        if (touchedGlUtil && !refusedGlUtil) {
            val stillGlUtil = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "GlUtil" } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "GlUtil" }
            if (!stillGlUtil) cu.imports.removeIf { !it.isStatic && it.nameAsString == GL_UTIL }
        }

        // 7. GameRenderer.getRenderDistance() -> Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getRenderDistance" || mc.arguments.isNotEmpty()) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(GAME_RENDERER))) continue
            mc.replace(parseExpr("(net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F)"))
            hitRules.add("fabric.h2.game-renderer-distance")
        }

        // 8. ClientLevel.effects().getCloudHeight() -> LegacyClientLevelCompat.getCloudHeight(clientLevel)
        //    (bytecode-verified against MC 26.1.2 LevelRenderer & DimensionTypes: ARGB.alpha(CLOUD_COLOR) > 0 ? CLOUD_HEIGHT : Float.NaN)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "effects" || mc.arguments.isNotEmpty()) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(CLIENT_LEVEL))) continue
            val parent = mc.parentNode.orElse(null) as? MethodCallExpr
            if (parent != null && parent.scope.orElse(null) === mc && parent.nameAsString == "getCloudHeight" && parent.arguments.isEmpty()) {
                state.needLegacyClientLevelCompat = true
                val helperRef = if (r.isSimpleNameSafeAt(parent, "LegacyClientLevelCompat", legacyClientLevelFqn, willImportTarget = true, allowVarCollision = false)) {
                    ensureImport(cu, legacyClientLevelFqn)
                    "LegacyClientLevelCompat"
                } else {
                    legacyClientLevelFqn
                }
                parent.replace(parseExpr("$helperRef.getCloudHeight(${scope.clone()})"))
                hitRules.add("fabric.h2.client-level-cloud-height")
            } else {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.client-level-cloud-height",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] ClientLevel.effects() / DimensionSpecialEffects was removed in MC 26.1.2; only .effects().getCloudHeight() has a verified lossless EnvironmentAttributes mapping.",
                    )
                )
            }
        }

        // 9. Fabric API 26.1.2 WorldRenderEvents.START.register(unusedCtx -> ...) -> LevelRenderEvents.START_MAIN.register(...)
        var touchedWorldRenderEvents = false
        var refusedWorldRenderEvents = false
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val ownerFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            if (ownerFqn != WORLD_RENDER_EVENTS) continue
            val parentCall = fa.parentNode.orElse(null) as? MethodCallExpr
            val lambda = if (fa.nameAsString == "START" &&
                parentCall != null &&
                parentCall.scope.orElse(null) === fa &&
                parentCall.nameAsString == "register" &&
                parentCall.arguments.size == 1
            ) {
                parentCall.getArgument(0) as? com.github.javaparser.ast.expr.LambdaExpr
            } else null
            val singleParam = lambda?.parameters?.singleOrNull()
            val ctxUnused = singleParam != null &&
                singleParam.type.isUnknownType &&
                lambda.body.findAll(NameExpr::class.java).none { it.nameAsString == singleParam.nameAsString }
            if (ctxUnused) {
                val targetRef = if (r.isSimpleNameSafeAt(fa, "LevelRenderEvents", LEVEL_RENDER_EVENTS, willImportTarget = true, allowVarCollision = false)) {
                    ensureImport(cu, LEVEL_RENDER_EVENTS)
                    "LevelRenderEvents"
                } else {
                    LEVEL_RENDER_EVENTS
                }
                fa.replace(parseExpr("$targetRef.START_MAIN"))
                touchedWorldRenderEvents = true
                hitRules.add("fabric.h2.world-render-events")
            } else {
                refusedWorldRenderEvents = true
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.world-render-events",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Fabric API WorldRenderEvents.${fa.nameAsString} was removed in 26.1.2 (replaced by LevelRenderEvents with incompatible LevelTerrainRenderContext); only WorldRenderEvents.START with an unused context lambda maps losslessly to LevelRenderEvents.START_MAIN.",
                    )
                )
            }
        }
        if (touchedWorldRenderEvents && !refusedWorldRenderEvents) {
            val stillWre = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "WorldRenderEvents" } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "WorldRenderEvents" }
            if (!stillWre) cu.imports.removeIf { !it.isStatic && it.nameAsString == WORLD_RENDER_EVENTS }
        }

        // 10. Client ChatComponent, Camera, and ClientInput 26.1.2 API migrations (all bytecode-verified)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (mc.nameAsString == "addMessage" && mc.arguments.size == 1 && r.isSubtypeOrEqual(scopeFqn, setOf(CHAT_COMPONENT))) {
                mc.setName("addClientSystemMessage")
                hitRules.add("fabric.h2.client-chat-and-camera-api")
            } else if (mc.nameAsString == "getPosition" && mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(CAMERA))) {
                mc.setName("position")
                hitRules.add("fabric.h2.client-chat-and-camera-api")
            }
        }
        val inputFieldMap = mapOf(
            "jumping" to "jump",
            "shiftKeyDown" to "shift",
            "up" to "forward",
            "down" to "backward",
            "left" to "left",
            "right" to "right",
        )
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val keyMethod = inputFieldMap[fa.nameAsString] ?: continue
            val scopeFqn = r.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(CLIENT_INPUT, LEGACY_INPUT))) continue
            var target: Expression = fa
            while (target.parentNode.orElse(null) is EnclosedExpr) {
                target = target.parentNode.get() as EnclosedExpr
            }
            val parent = target.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === target) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.client-chat-and-camera-api",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] ClientInput.keyPresses is an immutable Input record in MC 26.1.2; cannot assign field '${fa.nameAsString}': $parent",
                    )
                )
                continue
            }
            fa.replace(parseExpr("${fa.scope.clone()}.keyPresses.$keyMethod()"))
            hitRules.add("fabric.h2.client-chat-and-camera-api")
        }

        // 11. DeltaTracker.Timer.advanceTime(long, boolean) -> advanceGameTime(long) / advanceRealTime(long)
        //     Bytecode-verified against MC 1.21.1 DeltaTracker$Timer vs MC 26.1.2 DeltaTracker$Timer.
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "advanceTime" || mc.arguments.size != 2) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(DELTA_TRACKER_TIMER))) continue
            val msArg = mc.getArgument(0)
            val tickArg = mc.getArgument(1) as? BooleanLiteralExpr
            val statement = mc.parentNode.orElse(null) as? ExpressionStmt
            // JavaParser also wraps expression-bodied lambdas in ExpressionStmt.
            val discardsResult = when (val context = statement?.parentNode?.orElse(null)) {
                null -> false
                is LambdaExpr -> {
                    val target = when (val parent = context.parentNode.orElse(null)) {
                        is VariableDeclarator -> parent.type
                        is CastExpr -> parent.type
                        else -> null
                    }
                    target != null && r.resolveTypeFqn(target) == "java.lang.Runnable"
                }
                is com.github.javaparser.ast.stmt.SwitchEntry ->
                    context.type != com.github.javaparser.ast.stmt.SwitchEntry.Type.EXPRESSION
                else -> true
            }
            when {
                tickArg != null && tickArg.value -> {
                    mc.setName("advanceGameTime")
                    mc.arguments.removeAt(1)
                    hitRules.add("fabric.h2.delta-tracker-timer")
                }
                tickArg != null && !tickArg.value && discardsResult -> {
                    mc.setName("advanceRealTime")
                    mc.arguments.removeAt(1)
                    hitRules.add("fabric.h2.delta-tracker-timer")
                }
                else -> {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.delta-tracker-timer",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] DeltaTracker.Timer.advanceTime(long, boolean) was split into int advanceGameTime(long) and void advanceRealTime(long) in MC 26.1.2; cannot losslessly migrate non-constant boolean or value-used false call: ${msArg}, ${mc.getArgument(1)}",
                        )
                    )
                }
            }
        }

        // 12. Fabric API 26.1.2 ScreenEvents.beforeRender/afterRender -> beforeExtract/afterExtract
        //     Bytecode-verified against fabric-screen-api-v1-5.1.0+981dd9b24c.jar (identical 5-arg SAM signature).
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.size != 1) continue
            val newName = when (mc.nameAsString) {
                "beforeRender" -> "beforeExtract"
                "afterRender" -> "afterExtract"
                else -> null
            } ?: continue
            val scope = mc.scope.orElse(null) ?: continue
            val ownerFqn = r.resolveStaticTypeExpr(scope)?.replace('$', '.') ?: continue
            if (ownerFqn != SCREEN_EVENTS) continue
            mc.setName(newName)
            hitRules.add("fabric.h2.screen-events-api")
        }
        for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val impls = cd.implementedTypes.mapNotNull { r.resolveTypeFqn(it)?.replace('$', '.') }
            val implBefore = impls.any { it == "$SCREEN_EVENTS.BeforeRender" || it == "$SCREEN_EVENTS.BeforeExtract" }
            val implAfter = impls.any { it == "$SCREEN_EVENTS.AfterRender" || it == "$SCREEN_EVENTS.AfterExtract" }
            if (!implBefore && !implAfter) continue
            for (md in cd.methods) {
                if (implBefore && md.nameAsString == "beforeRender" && md.parameters.size == 5) {
                    md.setName("beforeExtract")
                    hitRules.add("fabric.h2.screen-events-api")
                } else if (implAfter && md.nameAsString == "afterRender" && md.parameters.size == 5) {
                    md.setName("afterExtract")
                    hitRules.add("fabric.h2.screen-events-api")
                }
            }
        }
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val newSimple = when (cit.nameAsString) {
                "BeforeRender" -> "BeforeExtract"
                "AfterRender" -> "AfterExtract"
                else -> null
            } ?: continue
            val resolved = r.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
            if (resolved == "$SCREEN_EVENTS.${cit.nameAsString}") {
                cit.setName(newSimple)
                hitRules.add("fabric.h2.screen-events-api")
            }
        }
        for (imp in cu.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            when (imp.nameAsString) {
                "$SCREEN_EVENTS.BeforeRender" -> {
                    imp.setName("$SCREEN_EVENTS.BeforeExtract")
                    hitRules.add("fabric.h2.screen-events-api")
                }
                "$SCREEN_EVENTS.AfterRender" -> {
                    imp.setName("$SCREEN_EVENTS.AfterExtract")
                    hitRules.add("fabric.h2.screen-events-api")
                }
            }
        }
    }

    fun generateLegacyClientLevelCompatSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.ARGB;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;

/**
 * Generated Fabric 26.1.2 helper preserving 1.21.1 ClientLevel.effects().getCloudHeight()
 * via EnvironmentAttributes.CLOUD_COLOR & CLOUD_HEIGHT (verified against LevelRenderer & DimensionTypes).
 */
public final class LegacyClientLevelCompat {
    private LegacyClientLevelCompat() {}

    public static float getCloudHeight(ClientLevel level) {
        EnvironmentAttributeSystem attrs = level.environmentAttributes();
        return ARGB.alpha(attrs.getDimensionValue(EnvironmentAttributes.CLOUD_COLOR)) > 0
            ? attrs.getDimensionValue(EnvironmentAttributes.CLOUD_HEIGHT)
            : Float.NaN;
    }
}
"""

    fun generateLegacyKeyCategoriesSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

/** Generated 26.1.2 helper mapping legacy 1.21.1 String keybind categories to KeyMapping.Category. */
public final class LegacyKeyCategories {
    private static final ConcurrentHashMap<String, KeyMapping.Category> CACHE = new ConcurrentHashMap<>();

    private LegacyKeyCategories() {}

    public static KeyMapping.Category of(String defaultNamespace, String category) {
        return switch (category) {
            case "key.categories.movement" -> KeyMapping.Category.MOVEMENT;
            case "key.categories.misc" -> KeyMapping.Category.MISC;
            case "key.categories.multiplayer" -> KeyMapping.Category.MULTIPLAYER;
            case "key.categories.gameplay" -> KeyMapping.Category.GAMEPLAY;
            case "key.categories.inventory" -> KeyMapping.Category.INVENTORY;
            case "key.categories.creative" -> KeyMapping.Category.CREATIVE;
            case "key.categories.spectator" -> KeyMapping.Category.SPECTATOR;
            case "key.categories.debug" -> KeyMapping.Category.DEBUG;
            default -> CACHE.computeIfAbsent(category, key -> {
                String clean = key.startsWith("key.categories.") ? key.substring("key.categories.".length())
                    : (key.startsWith("key.") ? key.substring("key.".length()) : key);
                String ns = defaultNamespace;
                String path = clean;
                int dot = clean.indexOf('.');
                if (dot > 0 && dot < clean.length() - 1) {
                    ns = clean.substring(0, dot);
                    path = clean.substring(dot + 1);
                }
                ns = ns.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
                path = path.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_");
                if (ns.isEmpty()) ns = defaultNamespace;
                if (path.isEmpty()) path = "general";
                Identifier id = Identifier.fromNamespaceAndPath(ns, path);
                try {
                    return KeyMapping.Category.register(id);
                } catch (IllegalArgumentException ignored) {
                    return new KeyMapping.Category(id);
                }
            });
        };
    }
}
"""

    fun generateGuiDrawCompatSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Generated 26.1.2 compatibility helper preserving the int x-advance returned by
 * 1.21.1 GuiGraphics.drawString(...) where call sites consume the return value.
 */
public final class GuiDrawCompat {
    private GuiDrawCompat() {}

    public static int drawString(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color) {
        return drawString(g, font, text, x, y, color, true);
    }

    public static int drawString(GuiGraphicsExtractor g, Font font, String text, int x, int y, int color, boolean dropShadow) {
        if (text == null) return 0;
        g.text(font, text, x, y, color, dropShadow);
        return x + font.width(text) + (dropShadow ? 1 : 0);
    }

    public static int drawString(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color) {
        return drawString(g, font, text, x, y, color, true);
    }

    public static int drawString(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, boolean dropShadow) {
        if (text == null) return 0;
        g.text(font, text, x, y, color, dropShadow);
        return x + font.width(text) + (dropShadow ? 1 : 0);
    }

    public static int drawString(GuiGraphicsExtractor g, Font font, FormattedCharSequence text, int x, int y, int color) {
        return drawString(g, font, text, x, y, color, true);
    }

    public static int drawString(GuiGraphicsExtractor g, Font font, FormattedCharSequence text, int x, int y, int color, boolean dropShadow) {
        if (text == null) return 0;
        g.text(font, text, x, y, color, dropShadow);
        return x + font.width(text) + (dropShadow ? 1 : 0);
    }
}
"""

    fun generateLegacyItemVisualsSource(fqn: String, modId: String): String = """package ${fqn.substringBeforeLast('.')};

import com.mojang.serialization.MapCodec;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperties;
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperty;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Generated Fabric 26.1.2 RangeSelectItemModelProperty bridge preserving 1.21.1
 * ItemProperties / ModelPredicateProviderRegistry numeric item model predicates.
 */
public final class LegacyItemVisuals {
    private static final Map<Identifier, Map<Item, PropertyFunction>> PROPERTIES = new ConcurrentHashMap<>();
    private static final ThreadLocal<ItemOwner> CURRENT_OWNER = new ThreadLocal<>();
    private static final AtomicBoolean REGISTERED_CODEC = new AtomicBoolean(false);

    private LegacyItemVisuals() {}

    @FunctionalInterface
    public interface PropertyFunction {
        float call(ItemStack stack, ClientLevel level, LivingEntity entity, int seed);
    }

    public static void registerProperty(Item item, Identifier property, PropertyFunction function) {
        if (REGISTERED_CODEC.compareAndSet(false, true)) {
            RangeSelectItemModelProperties.ID_MAPPER.put(
                Identifier.fromNamespaceAndPath("$modId", "modporter_legacy_property"),
                Numeric.MAP_CODEC
            );
        }
        PROPERTIES.computeIfAbsent(property, ignored -> Collections.synchronizedMap(new IdentityHashMap<>()))
            .put(item, function);
    }

    public static ItemFrame legacyFrame(ItemStack stack) {
        ItemOwner owner = CURRENT_OWNER.get();
        return owner instanceof ItemFrame frame ? frame : null;
    }

    public record Numeric(Identifier id) implements RangeSelectItemModelProperty {
        public static final MapCodec<Numeric> MAP_CODEC = Identifier.CODEC.fieldOf("id").xmap(Numeric::new, Numeric::id);

        @Override
        public float get(ItemStack stack, ClientLevel level, ItemOwner owner, int seed) {
            Map<Item, PropertyFunction> values = PROPERTIES.get(id);
            PropertyFunction function = values == null ? null : values.get(stack.getItem());
            if (function == null) return 0.0F;
            CURRENT_OWNER.set(owner);
            try {
                LivingEntity entity = owner instanceof LivingEntity living ? living : null;
                return function.call(stack, level, entity, seed);
            } finally {
                CURRENT_OWNER.remove();
            }
        }

        @Override
        public MapCodec<Numeric> type() {
            return MAP_CODEC;
        }
    }
}
"""
}
