package com.modporter.rules.fabric1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.DoStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.stmt.WhileStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Type-safe project-wide AST migrator for Yarn Fabric 1.19.2 GUI / HUD APIs to 1.20.1:
 * - `DrawableHelper` + `MatrixStack` overrides (and project-local GUI helpers) -> `DrawContext`
 * - `ButtonWidget` 6-arg constructors & subclass `super(...)` -> `ButtonWidget.builder(...)` / `DEFAULT_NARRATION_SUPPLIER`
 * - `ClickableWidget.x` / `.y` private fields -> `getX()` / `getY()` / `setX(...)` / `setY(...)`
 * - `EntryListWidget.Entry` protected-visibility bridge (`ModPorterEntryListBridge.PublicEntry`)
 * - `EntryListWidget.getRowBottom(int)` private -> protected visibility widening
 * - Removed 1.19.3/1.19.4 Blaze3D/GLFW no-ops (`RenderSystem.enableTexture`/`disableTexture`, `Keyboard.setRepeatEvents`)
 */
internal object Fabric1192DrawContextRewriter {
    const val RULE_ID = "fabric1192.draw-context"
    const val ENTRY_BRIDGE_SIMPLE = "ModPorterEntryListBridge"

    private const val DRAWABLE_HELPER_FQN = "net.minecraft.client.gui.DrawableHelper"
    private const val DRAW_CONTEXT_FQN = "net.minecraft.client.gui.DrawContext"
    private const val MATRIX_STACK_FQN = "net.minecraft.client.util.math.MatrixStack"
    private const val BUTTON_WIDGET_FQN = "net.minecraft.client.gui.widget.ButtonWidget"
    private const val CLICKABLE_WIDGET_FQN = "net.minecraft.client.gui.widget.ClickableWidget"
    private const val ENTRY_LIST_WIDGET_FQN = "net.minecraft.client.gui.widget.EntryListWidget"
    private const val ENTRY_LIST_ENTRY_FQN = "net.minecraft.client.gui.widget.EntryListWidget.Entry"
    private const val RENDER_SYSTEM_FQN = "com.mojang.blaze3d.systems.RenderSystem"
    private const val KEYBOARD_FQN = "net.minecraft.client.Keyboard"
    private const val IN_GAME_HUD_FQN = "net.minecraft.client.gui.hud.InGameHud"
    private const val HUD_RENDER_CALLBACK_FQN = "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback"
    private const val TOAST_FQN = "net.minecraft.client.toast.Toast"
    private const val SYSTEM_TOAST_FQN = "net.minecraft.client.toast.SystemToast"

    private val GUI_SUBTYPE_OWNERS = setOf(
        "net.minecraft.client.gui.Drawable",
        IN_GAME_HUD_FQN,
        HUD_RENDER_CALLBACK_FQN,
        TOAST_FQN,
        SYSTEM_TOAST_FQN,
        "net.minecraft.client.gui.screen.Screen",
        "net.minecraft.client.gui.screen.ingame.HandledScreen",
        "net.minecraft.client.gui.tooltip.TooltipComponent",
        CLICKABLE_WIDGET_FQN,
        ENTRY_LIST_WIDGET_FQN,
        ENTRY_LIST_ENTRY_FQN,
        "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget",
        "net.minecraft.client.gui.widget.AlwaysSelectedEntryListWidget.Entry",
        "net.minecraft.client.gui.widget.ElementListWidget",
        "net.minecraft.client.gui.widget.ElementListWidget.Entry",
    )

    private val MIXIN_INJECTOR_ANNOTATIONS = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
    )

    private val MATRIX_STACK_METHODS = setOf("push", "pop", "translate", "scale", "multiply", "peek", "loadIdentity")

    private val DIRECT_DRAW_METHODS = setOf(
        "fill", "fillGradient", "drawHorizontalLine", "drawVerticalLine", "drawTextWithShadow"
    )

    private data class MethodKey(val ownerFqn: String, val methodName: String, val arity: Int)

    fun rewriteProject(
        root: Path,
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        sourceSolver: TypeSolver?,
        hasSolver: Boolean,
        sdk: Fabric1192SdkContext,
        parser: JavaParser,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        modifiedFiles: MutableSet<Path>,
    ) {
        val basePkg = Fabric1192ProjectLayout.discoverSafeHelperPackage(root, parsed)
        val entryBridgeFqn = if (basePkg.isEmpty()) ENTRY_BRIDGE_SIMPLE else "$basePkg.$ENTRY_BRIDGE_SIMPLE"
        var needsEntryBridge = false
        val targetIndex = sdk.targetIndex

        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        // Track methods whose MatrixStack parameter was migrated to DrawContext
        // plus helper calls observed inside migrated DrawContext methods: (ownerFqn, methodName, arity) -> Set<paramIdx>
        val helperCallSitesFromDrawContext = linkedMapOf<MethodKey, MutableSet<Int>>()
        val migratedRenderOverlayInvokers = linkedSetOf<MethodKey>()

        // 0. Migrate @Mixin(InGameHud.class) @Invoker("renderOverlay") (Identifier, float) -> (DrawContext, Identifier, float)
        val hasDrawContextRenderOverlay = targetIndex == null || targetIndex.hasMethod(
            IN_GAME_HUD_FQN,
            "renderOverlay",
            "(Lnet/minecraft/client/gui/DrawContext;Lnet/minecraft/util/Identifier;F)V"
        )
        if (hasDrawContextRenderOverlay) {
            for ((file, cu) in parsed) {
                val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
                val importsToAdd = linkedSetOf<String>()
                var fileModified = false
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val targets = resolver.resolveMixinTargets(cd)
                    if (IN_GAME_HUD_FQN !in targets) continue
                    val clsFqn = resolver.typeDeclFqn(cd)
                    for (md in cd.methods) {
                        if (md.parameters.size != 2) continue
                        val invAnn = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" } ?: continue
                        val targetName = extractInvokerTarget(invAnn, md.nameAsString)
                        if (targetName != "renderOverlay") continue
                        val p0 = resolver.resolveTypeFqn(md.parameters[0].type)?.replace('$', '.')
                        val p1 = md.parameters[1].typeAsString
                        if (p0 != "net.minecraft.util.Identifier" || p1 != "float") continue
                        val line = md.begin.map { it.line }.orElse(1)
                        val before = md.declarationAsString
                        val ctxType = if (resolver.isSimpleNameSafeAt(md, "DrawContext", DRAW_CONTEXT_FQN, willImportTarget = true)) {
                            importsToAdd.add(DRAW_CONTEXT_FQN)
                            ClassOrInterfaceType(null, "DrawContext")
                        } else resolver.buildQualifiedType(DRAW_CONTEXT_FQN)
                        md.parameters.add(0, Parameter(ctxType, "context"))
                        migratedRenderOverlayInvokers.add(MethodKey(clsFqn, md.nameAsString, 2))
                        fileModified = true
                        modifiedFiles.add(file)
                        accepted.add(RULE_ID)
                        changes.add(Change(file, line.coerceAtLeast(1), "Prepend DrawContext parameter to @Invoker(\"renderOverlay\") on InGameHud mixin", before, md.declarationAsString, Confidence.HIGH, RULE_ID))
                    }
                }
                if (fileModified) applyImports(cu, importsToAdd, emptySet())
            }
        }

        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
            var fileModified = false
            val importsToAdd = linkedSetOf<String>()
            val importsToRemove = linkedSetOf<String>()

            fun mark(line: Int, desc: String, before: String, after: String) {
                fileModified = true
                modifiedFiles.add(file)
                accepted.add(RULE_ID)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, RULE_ID))
            }

            // 1. Remove `extends DrawableHelper`
            for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                for (ext in cd.extendedTypes.toList()) {
                    val fqn = resolver.resolveTypeFqn(ext)?.replace('$', '.') ?: continue
                    val line = ext.begin.map { it.line }.orElse(1)
                    if (fqn == DRAWABLE_HELPER_FQN) {
                        cd.extendedTypes.remove(ext)
                        mark(line, "Remove deleted extends DrawableHelper clause", "extends DrawableHelper", "(removed)")
                    }
                }
            }

            // 2. Migrate `new ButtonWidget(x, y, width, height, message, onPress)` -> ButtonWidget.builder(...)
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.anonymousClassBody.isPresent) continue
                val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                if (tFqn != BUTTON_WIDGET_FQN) continue
                if (oce.arguments.size == 6) {
                    val args = oce.arguments.map { it.toString() }
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val btnRef = if (resolver.isSimpleNameSafeAt(oce, "ButtonWidget", BUTTON_WIDGET_FQN, willImportTarget = true)) {
                        importsToAdd.add(BUTTON_WIDGET_FQN)
                        "ButtonWidget"
                    } else BUTTON_WIDGET_FQN
                    val replSrc = "$btnRef.builder(${args[4]}, ${args[5]}).dimensions(${args[0]}, ${args[1]}, ${args[2]}, ${args[3]}).build()"
                    oce.replace(parseExpr(replSrc))
                    mark(line, "Migrate 6-arg ButtonWidget constructor to ButtonWidget.builder(...)", before, replSrc)
                }
            }

            // 2b. Migrate ButtonWidget subclass 6-arg `super(x, y, w, h, msg, onPress)` -> 7-arg `super(..., DEFAULT_NARRATION_SUPPLIER)`
            val buttonHas7Arg = targetIndex == null || targetIndex.hasConstructorWithArity(BUTTON_WIDGET_FQN, 7)
            if (buttonHas7Arg) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = resolver.typeDeclFqn(cd)
                    if (!resolver.isSubtypeOrEqual(clsFqn, setOf(BUTTON_WIDGET_FQN))) continue
                    val directSuper = cd.extendedTypes.firstOrNull()?.let { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    if (directSuper != BUTTON_WIDGET_FQN) continue
                    for (ctor in cd.constructors) {
                        for (superCall in ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                            if (superCall.isThis || superCall.arguments.size != 6) continue
                            val line = superCall.begin.map { it.line }.orElse(1)
                            val before = superCall.toString()
                            superCall.addArgument(NameExpr("DEFAULT_NARRATION_SUPPLIER"))
                            mark(line, "Append DEFAULT_NARRATION_SUPPLIER to ButtonWidget subclass 6-arg super(...)", before, superCall.toString())
                        }
                    }
                }
            }

            // 3. Migrate DrawableHelper.OPTIONS_BACKGROUND_TEXTURE -> Screen.OPTIONS_BACKGROUND_TEXTURE
            //    and DrawableHelper.GUI_ICONS_TEXTURE -> new Identifier("textures/gui/icons.png")
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (owner != DRAWABLE_HELPER_FQN) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                if (fa.nameAsString == "OPTIONS_BACKGROUND_TEXTURE") {
                    val screenRef = if (resolver.isSimpleNameSafeAt(fa, "Screen", "net.minecraft.client.gui.screen.Screen", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.client.gui.screen.Screen")
                        "Screen"
                    } else "net.minecraft.client.gui.screen.Screen"
                    val replSrc = "$screenRef.OPTIONS_BACKGROUND_TEXTURE"
                    fa.replace(parseExpr(replSrc))
                    mark(line, "Migrate DrawableHelper.OPTIONS_BACKGROUND_TEXTURE -> Screen.OPTIONS_BACKGROUND_TEXTURE", before, replSrc)
                } else if (fa.nameAsString == "GUI_ICONS_TEXTURE") {
                    val idRef = if (resolver.isSimpleNameSafeAt(fa, "Identifier", "net.minecraft.util.Identifier", willImportTarget = true)) {
                        importsToAdd.add("net.minecraft.util.Identifier")
                        "Identifier"
                    } else "net.minecraft.util.Identifier"
                    val replSrc = "new $idRef(\"textures/gui/icons.png\")"
                    fa.replace(parseExpr(replSrc))
                    mark(line, "Migrate removed DrawableHelper.GUI_ICONS_TEXTURE -> new Identifier(\"textures/gui/icons.png\")", before, replSrc)
                }
            }

            // 3b. Remove deleted Blaze3D/GLFW no-op statements:
            //     - RenderSystem.enableTexture() / RenderSystem.disableTexture()
            //     - keyboard.setRepeatEvents(boolean)
            val textureToggleRemoved = targetIndex == null || !targetIndex.hasMethod(RENDER_SYSTEM_FQN, "enableTexture")
            val repeatEventsRemoved = targetIndex == null || !targetIndex.hasMethod(KEYBOARD_FQN, "setRepeatEvents")
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                val mc = stmt.expression as? MethodCallExpr ?: continue
                val scope = mc.scope.orElse(null) ?: continue
                val line = stmt.begin.map { it.line }.orElse(1)
                if (textureToggleRemoved && mc.arguments.isEmpty() &&
                    (mc.nameAsString == "enableTexture" || mc.nameAsString == "disableTexture")
                ) {
                    val owner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (owner == RENDER_SYSTEM_FQN) {
                        val before = stmt.toString()
                        stmt.remove()
                        mark(line, "Remove deleted 1.19.4 no-op RenderSystem.${mc.nameAsString}()", before, "(removed)")
                        continue
                    }
                }
                if (repeatEventsRemoved && mc.nameAsString == "setRepeatEvents" && mc.arguments.size == 1) {
                    val recvType = resolver.resolveExprType(scope)?.replace('$', '.')
                    val isKeyboard = recvType == KEYBOARD_FQN ||
                        (scope is FieldAccessExpr && scope.nameAsString == "keyboard")
                    if (isKeyboard) {
                        val before = stmt.toString()
                        stmt.remove()
                        mark(line, "Remove deleted 1.19.3 no-op Keyboard.setRepeatEvents(...)", before, "(removed)")
                    }
                }
            }

            // 3c. Widen private `getRowBottom(int)` -> protected on EntryListWidget subclasses (now protected in 1.20.1)
            val rowBottomProtected = targetIndex == null || targetIndex.isMethodProtected(ENTRY_LIST_WIDGET_FQN, "getRowBottom", 1)
            if (rowBottomProtected) {
                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = resolver.typeDeclFqn(cd)
                    if (!resolver.isSubtypeOrEqual(clsFqn, setOf(ENTRY_LIST_WIDGET_FQN))) continue
                    for (md in cd.methods) {
                        if (md.nameAsString == "getRowBottom" && md.parameters.size == 1 && md.isPrivate) {
                            val line = md.begin.map { it.line }.orElse(1)
                            val before = md.declarationAsString
                            md.removeModifier(Modifier.Keyword.PRIVATE)
                            md.addModifier(Modifier.Keyword.PROTECTED)
                            mark(line, "Widen EntryListWidget subclass getRowBottom(int) visibility from private to protected", before, md.declarationAsString)
                        }
                    }
                }
            }

            // 3d. Migrate private ClickableWidget.x / .y field accesses -> getX()/getY()/setX(...)/setY(...)
            rewriteClickableWidgetXY(cu, resolver, parser, file, refusals, ::mark)

            // 4. Identify GUI override methods & GUI Mixin injectors taking MatrixStack -> DrawContext
            for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = resolver.typeDeclFqn(cd)
                val mixinTargets = resolver.resolveMixinTargets(cd)
                val isGuiMixin = mixinTargets.any { resolver.isSubtypeOrEqual(it, GUI_SUBTYPE_OWNERS) }
                val isGuiClass = resolver.isSubtypeOrEqual(clsFqn, GUI_SUBTYPE_OWNERS) || isGuiMixin
                if (!isGuiClass) continue

                for (md in cd.methods) {
                    val isMixinInjector = isGuiMixin && md.annotations.any { ann ->
                        ann.nameAsString.substringAfterLast('.') in MIXIN_INJECTOR_ANNOTATIONS
                    }
                    val matrixParamIdx = (findGuiMatrixParamIndex(md, clsFqn, resolver)
                        ?: if (isMixinInjector) findMixinMatrixParamIndex(md, resolver) else null)
                        ?: continue
                    val param = md.parameters[matrixParamIdx]
                    val ctxVar = param.nameAsString
                    val line = md.begin.map { it.line }.orElse(1)

                    if (isMixinInjector) {
                        rewriteMixinGuiDescriptors(md, ::mark)
                    }

                    if (md.nameAsString == "renderButton" && md.parameters.size == 4) {
                        md.setName("renderWidget")
                        mark(line, "Rename ClickableWidget.renderButton -> renderWidget", "renderButton", "renderWidget")
                    }

                    if (md.nameAsString == "renderHeader" && md.parameters.size == 4) {
                        val lastType = resolver.resolveTypeFqn(md.parameters[3].type)?.replace('$', '.')
                        if (lastType == "net.minecraft.client.render.Tessellator") {
                            md.parameters.removeAt(3)
                            mark(line, "Remove dropped Tessellator parameter from EntryListWidget.renderHeader", "renderHeader(..., Tessellator)", "renderHeader(DrawContext, int, int)")
                        }
                    }

                    if (md.nameAsString == "drawItems" && md.parameters.size == 6 && matrixParamIdx == 3) {
                        val irParam = md.parameters[4].nameAsString
                        val zParam = md.parameters[5].nameAsString
                        md.body.ifPresent { body ->
                            for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                                val sc = mc.scope.orElse(null)
                                if (sc is NameExpr && sc.nameAsString == irParam &&
                                    (mc.nameAsString == "renderGuiItemIcon" || mc.nameAsString == "renderInGui") &&
                                    mc.arguments.size == 3
                                ) {
                                    val before = mc.toString()
                                    val replSrc = "$ctxVar.drawItem(${mc.arguments[0]}, ${mc.arguments[1]}, ${mc.arguments[2]})"
                                    mc.replace(parseExpr(replSrc))
                                    mark(mc.begin.map { it.line }.orElse(line), "Migrate TooltipComponent ItemRenderer.${mc.nameAsString} -> DrawContext.drawItem", before, replSrc)
                                    continue
                                }
                                if (sc is NameExpr && sc.nameAsString == irParam &&
                                    mc.nameAsString == "renderGuiItemOverlay" &&
                                    mc.arguments.size in 4..5
                                ) {
                                    val before = mc.toString()
                                    val argsStr = mc.arguments.joinToString(", ") { it.toString() }
                                    val replSrc = "$ctxVar.drawItemInSlot($argsStr)"
                                    mc.replace(parseExpr(replSrc))
                                    mark(mc.begin.map { it.line }.orElse(line), "Migrate TooltipComponent ItemRenderer.renderGuiItemOverlay -> DrawContext.drawItemInSlot", before, replSrc)
                                    continue
                                }
                                if (mc.nameAsString == "drawItems" && mc.arguments.size == 6 &&
                                    mc.arguments[3].toString() == ctxVar &&
                                    mc.arguments[4].toString() == irParam &&
                                    mc.arguments[5].toString() == zParam
                                ) {
                                    val isTooltipRecv = if (sc == null || sc is ThisExpr || sc is SuperExpr) {
                                        if (sc is SuperExpr && sc.typeName.isPresent) {
                                            val superQual = resolver.resolveExprType(sc)?.replace('$', '.')
                                            superQual != null && resolver.isSubtypeOrEqual(superQual, setOf("net.minecraft.client.gui.tooltip.TooltipComponent"))
                                        } else true
                                    } else {
                                        val recvType = resolver.resolveExprType(sc)?.replace('$', '.')
                                        recvType != null && resolver.isSubtypeOrEqual(recvType, setOf("net.minecraft.client.gui.tooltip.TooltipComponent"))
                                    }
                                    if (isTooltipRecv) {
                                        val before = mc.toString()
                                        mc.arguments.removeAt(5)
                                        mc.arguments.removeAt(4)
                                        mark(mc.begin.map { it.line }.orElse(line), "Migrate delegated TooltipComponent.drawItems 6-arg -> 4-arg 1.20.1 signature", before, mc.toString())
                                    }
                                }
                            }
                        }
                        val bodyNodes = md.body.map { it.findAll(NameExpr::class.java) }.orElse(emptyList())
                        if (bodyNodes.any { it.nameAsString == irParam || it.nameAsString == zParam }) {
                            refusals.add(RuleRefusal(RULE_ID, file, line, "[NON_LOSSLESS_FEATURE] TooltipComponent.drawItems references dropped 1.19.2 ItemRenderer or z parameter."))
                            continue
                        }
                        md.parameters.removeAt(5)
                        md.parameters.removeAt(4)
                        mark(line, "Migrate TooltipComponent.drawItems 6-arg -> 4-arg 1.20.1 DrawContext signature", "drawItems(..., MatrixStack, ItemRenderer, int)", "drawItems(TextRenderer, int, int, DrawContext)")
                    }

                    val ctxType = if (resolver.isSimpleNameSafeAt(param, "DrawContext", DRAW_CONTEXT_FQN, willImportTarget = true)) {
                        importsToAdd.add(DRAW_CONTEXT_FQN)
                        ClassOrInterfaceType(null, "DrawContext")
                    } else {
                        resolver.buildQualifiedType(DRAW_CONTEXT_FQN)
                    }
                    param.setType(ctxType)
                    mark(line, "Migrate GUI override ${md.nameAsString} parameter MatrixStack -> DrawContext", "MatrixStack $ctxVar", "DrawContext $ctxVar")

                    md.body.ifPresent { body ->
                        rewriteDrawContextBody(body, ctxVar, resolver, parser, migratedRenderOverlayInvokers, ::mark)
                        recordProjectHelperCalls(body, ctxVar, resolver, allTypes, helperCallSitesFromDrawContext)
                    }
                }
            }

            // 4a. Migrate Fabric API HudRenderCallback.EVENT.register((ctx, tickDelta) -> ...) lambdas
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "register" || mc.arguments.size != 1) continue
                val eventScope = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
                if (eventScope.nameAsString != "EVENT") continue
                if (resolver.resolveStaticTypeExpr(eventScope.scope)?.replace('$', '.') != HUD_RENDER_CALLBACK_FQN) continue
                val lambda = mc.arguments[0] as? LambdaExpr ?: continue
                if (lambda.parameters.size != 2) continue
                val p0 = lambda.parameters[0]
                if (!p0.type.isUnknownType) {
                    val p0Fqn = resolver.resolveTypeFqn(p0.type)?.replace('$', '.')
                    if (p0Fqn == MATRIX_STACK_FQN) {
                        val ctxType = if (resolver.isSimpleNameSafeAt(p0, "DrawContext", DRAW_CONTEXT_FQN, willImportTarget = true)) {
                            importsToAdd.add(DRAW_CONTEXT_FQN)
                            ClassOrInterfaceType(null, "DrawContext")
                        } else resolver.buildQualifiedType(DRAW_CONTEXT_FQN)
                        p0.setType(ctxType)
                        mark(p0.begin.map { it.line }.orElse(1), "Migrate HudRenderCallback lambda parameter MatrixStack -> DrawContext", "MatrixStack ${p0.nameAsString}", "DrawContext ${p0.nameAsString}")
                    }
                }
                val ctxVar = p0.nameAsString
                val bodyBlock = lambda.body as? BlockStmt
                if (bodyBlock != null) {
                    rewriteDrawContextBody(bodyBlock, ctxVar, resolver, parser, migratedRenderOverlayInvokers, ::mark)
                    recordProjectHelperCalls(bodyBlock, ctxVar, resolver, allTypes, helperCallSitesFromDrawContext)
                }
            }

            // 4b. Bridge `extends EntryListWidget.Entry<T>` AFTER GUI override detection so render(...) is migrated first
            for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                for (ext in cd.extendedTypes.toList()) {
                    val fqn = resolver.resolveTypeFqn(ext)?.replace('$', '.') ?: continue
                    if (fqn == ENTRY_LIST_ENTRY_FQN && !isNestedInsideEntryListWidget(cd, resolver)) {
                        val line = ext.begin.map { it.line }.orElse(1)
                        val before = ext.toString()
                        val bridgeRef = bridgeName(resolver, ext, entryBridgeFqn, ENTRY_BRIDGE_SIMPLE, importsToAdd)
                        val newType = resolver.buildQualifiedType("$bridgeRef.PublicEntry", ext)
                        ext.replace(newType)
                        needsEntryBridge = true
                        mark(line, "Bridge protected 1.20.1 EntryListWidget.Entry via $ENTRY_BRIDGE_SIMPLE.PublicEntry", before, newType.toString())
                    }
                }
            }

            if (fileModified) {
                applyImports(cu, importsToAdd, importsToRemove)
            }
        }

        // 5. Transitively propagate DrawContext into project-local helper methods called from migrated DrawContext methods
        //    (e.g. InGameHudMixin -> RenderUtils.drawConfiguredStringOnHUD -> RenderUtils.drawStringLeft/Right)
        val migratedHelpers = linkedSetOf<MethodKey>()
        var iteration = 0
        while (helperCallSitesFromDrawContext.isNotEmpty() && iteration < 8) {
            iteration++
            var progressed = false
            for ((file, cu) in parsed) {
                val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
                var fileModified = false
                val importsToAdd = linkedSetOf<String>()
                val importsToRemove = linkedSetOf<String>()

                fun mark(line: Int, desc: String, before: String, after: String) {
                    fileModified = true
                    modifiedFiles.add(file)
                    accepted.add(RULE_ID)
                    changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, RULE_ID))
                }

                for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = resolver.typeDeclFqn(cd)
                    for (md in cd.methods) {
                        val key = MethodKey(clsFqn, md.nameAsString, md.parameters.size)
                        if (key in migratedHelpers) continue
                        val paramIndices = helperCallSitesFromDrawContext[key]
                            ?: helperCallSitesFromDrawContext.entries.firstOrNull { (k, _) ->
                                k.methodName == md.nameAsString &&
                                    k.arity == md.parameters.size &&
                                    resolver.isSubtypeOrEqual(clsFqn, setOf(k.ownerFqn))
                            }?.value
                            ?: continue
                        if (paramIndices.size != 1) continue
                        val pIdx = paramIndices.first()
                        if (pIdx !in md.parameters.indices) continue
                        val param = md.parameters[pIdx]
                        val pType = resolver.resolveTypeFqn(param.type)?.replace('$', '.') ?: continue
                        if (pType != MATRIX_STACK_FQN) continue
                        val ctxVar = param.nameAsString
                        val line = md.begin.map { it.line }.orElse(1)
                        val ctxType = if (resolver.isSimpleNameSafeAt(param, "DrawContext", DRAW_CONTEXT_FQN, willImportTarget = true)) {
                            importsToAdd.add(DRAW_CONTEXT_FQN)
                            ClassOrInterfaceType(null, "DrawContext")
                        } else {
                            resolver.buildQualifiedType(DRAW_CONTEXT_FQN)
                        }
                        param.setType(ctxType)
                        migratedHelpers.add(key)
                        progressed = true
                        mark(line, "Propagate DrawContext to project GUI helper ${cd.nameAsString}.${md.nameAsString}", "MatrixStack $ctxVar", "DrawContext $ctxVar")
                        md.body.ifPresent { body ->
                            rewriteDrawContextBody(body, ctxVar, resolver, parser, migratedRenderOverlayInvokers, ::mark)
                            recordProjectHelperCalls(body, ctxVar, resolver, allTypes, helperCallSitesFromDrawContext)
                        }
                    }
                }
                if (fileModified) {
                    applyImports(cu, importsToAdd, importsToRemove)
                }
            }
            if (!progressed) break
        }

        // 5b. Fail closed if any @Invoker("renderOverlay") call site remains with 2 args outside a migrated DrawContext method
        if (migratedRenderOverlayInvokers.isNotEmpty()) {
            for ((file, cu) in parsed) {
                val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.arguments.size != 2) continue
                    val scope = mc.scope.orElse(null)
                    val ownerFqn = if (scope != null) {
                        resolver.resolveExprType(scope)?.replace('$', '.')
                    } else {
                        resolver.findEnclosingType(mc)?.let { resolver.typeDeclFqn(it) }
                    } ?: continue
                    val matched = migratedRenderOverlayInvokers.any { k ->
                        k.methodName == mc.nameAsString && resolver.isSubtypeOrEqual(ownerFqn, setOf(k.ownerFqn))
                    }
                    if (matched) {
                        refusals.add(
                            RuleRefusal(
                                RULE_ID,
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Call to InGameHud @Invoker(\"renderOverlay\") '${mc.nameAsString}' occurs outside a DrawContext method and cannot supply 1.20.1 DrawContext."
                            )
                        )
                    }
                }
            }
        }

        // 6. Clean up unused DrawableHelper / MatrixStack / RenderSystem imports in modified files
        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
            val importsToRemove = linkedSetOf<String>()
            val stillUsesDrawableHelper = cu.findAll(ClassOrInterfaceType::class.java).any {
                resolver.resolveTypeFqn(it)?.replace('$', '.') == DRAWABLE_HELPER_FQN
            } || cu.findAll(NameExpr::class.java).any {
                resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == DRAWABLE_HELPER_FQN
            }
            if (!stillUsesDrawableHelper) {
                for (imp in cu.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == DRAWABLE_HELPER_FQN) {
                        importsToRemove.add(DRAWABLE_HELPER_FQN)
                        modifiedFiles.add(file)
                        accepted.add(RULE_ID)
                        changes.add(Change(file, imp.begin.map { it.line }.orElse(1), "Remove unused DrawableHelper import", DRAWABLE_HELPER_FQN, "(removed)", Confidence.HIGH, RULE_ID))
                    }
                }
            }
            if (importsToRemove.isNotEmpty()) {
                applyImports(cu, emptySet(), importsToRemove)
            }
        }

        if (needsEntryBridge) {
            val relPath = (if (basePkg.isEmpty()) "" else basePkg.replace('.', '/') + "/") + "$ENTRY_BRIDGE_SIMPLE.java"
            sdk.recordGeneratedJava(
                root,
                Fabric1192SdkContext.GeneratedJava(
                    relPath = relPath,
                    source = generateEntryBridgeSource(basePkg),
                    description = "Generate Fabric 1.20.1 public bridge for protected EntryListWidget.Entry superclass",
                    ruleId = RULE_ID,
                )
            )
        }
    }

    private fun rewriteClickableWidgetXY(
        cu: CompilationUnit,
        resolver: Fabric1192AstResolver,
        parser: JavaParser,
        file: Path,
        refusals: MutableList<RuleRefusal>,
        mark: (Int, String, String, String) -> Unit,
    ) {
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        fun getterName(field: String) = if (field == "x") "getX" else "getY"
        fun setterName(field: String) = if (field == "x") "setX" else "setY"

        // 1. Qualified accesses `widget.x`, `this.x`, `widget.y`, `this.y`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fname = fa.nameAsString
            if (fname != "x" && fname != "y") continue
            if (resolver.resolveStaticTypeExpr(fa.scope) != null) continue
            val recvType = resolver.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
            if (!resolver.isSubtypeOrEqual(recvType, setOf(CLICKABLE_WIDGET_FQN))) continue
            // Skip @Shadow fields in mixins (or fields declared directly in enclosing class / anonymous class)
            if (fa.scope is ThisExpr) {
                val anonOwner = fa.findAncestor(ObjectCreationExpr::class.java).orElse(null)?.takeIf { it.anonymousClassBody.isPresent }
                val td = resolver.findEnclosingType(fa)
                val declaredOwn = if (anonOwner != null && (td == null || td.isAncestorOf(anonOwner))) {
                    anonOwner.anonymousClassBody.get().filterIsInstance<FieldDeclaration>().any { fd ->
                        fd.variables.any { it.nameAsString == fname }
                    }
                } else {
                    td?.members?.filterIsInstance<FieldDeclaration>()?.any { fd ->
                        fd.variables.any { it.nameAsString == fname }
                    } == true
                }
                if (declaredOwn) continue
            }
            val line = fa.begin.map { it.line }.orElse(1)
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) {
                val before = parent.toString()
                val scopeStr = fa.scope.toString()
                val valStr = parent.value.toString()
                val replSrc = when (parent.operator) {
                    AssignExpr.Operator.ASSIGN -> "$scopeStr.${setterName(fname)}($valStr)"
                    AssignExpr.Operator.PLUS -> "$scopeStr.${setterName(fname)}($scopeStr.${getterName(fname)}() + ($valStr))"
                    AssignExpr.Operator.MINUS -> "$scopeStr.${setterName(fname)}($scopeStr.${getterName(fname)}() - ($valStr))"
                    else -> {
                        refusals.add(RuleRefusal(RULE_ID, file, line, "[NON_LOSSLESS_FEATURE] Unsupported compound assignment to ClickableWidget.$fname: $before"))
                        continue
                    }
                }
                parent.replace(parseExpr(replSrc))
                mark(line, "Migrate ClickableWidget.$fname write to ${setterName(fname)}(...)", before, replSrc)
            } else {
                val before = fa.toString()
                val repl = MethodCallExpr(fa.scope.clone(), getterName(fname))
                fa.replace(repl)
                mark(line, "Migrate ClickableWidget.$fname read to ${getterName(fname)}()", before, repl.toString())
            }
        }

        // 2. Unqualified inherited `x` / `y` inside ClickableWidget subclasses
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            val fname = ne.nameAsString
            if (fname != "x" && fname != "y") continue
            if (!resolver.isInsideTypeOrMixin(ne, setOf(CLICKABLE_WIDGET_FQN))) continue
            if (resolver.hasLocalOrParamNamed(ne, fname)) continue
            val td = resolver.findEnclosingType(ne)
            val hasDeclaredField = td?.members?.filterIsInstance<FieldDeclaration>()?.any { fd ->
                fd.variables.any { it.nameAsString == fname }
            } == true
            if (hasDeclaredField) continue
            val line = ne.begin.map { it.line }.orElse(1)
            val parent = ne.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === ne) {
                val before = parent.toString()
                val valStr = parent.value.toString()
                val replSrc = when (parent.operator) {
                    AssignExpr.Operator.ASSIGN -> "this.${setterName(fname)}($valStr)"
                    AssignExpr.Operator.PLUS -> "this.${setterName(fname)}(this.${getterName(fname)}() + ($valStr))"
                    AssignExpr.Operator.MINUS -> "this.${setterName(fname)}(this.${getterName(fname)}() - ($valStr))"
                    else -> {
                        refusals.add(RuleRefusal(RULE_ID, file, line, "[NON_LOSSLESS_FEATURE] Unsupported compound assignment to inherited ClickableWidget.$fname: $before"))
                        continue
                    }
                }
                parent.replace(parseExpr(replSrc))
                mark(line, "Migrate inherited ClickableWidget.$fname write to this.${setterName(fname)}(...)", before, replSrc)
            } else {
                val before = ne.toString()
                val repl = parseExpr("this.${getterName(fname)}()")
                ne.replace(repl)
                mark(line, "Migrate inherited ClickableWidget.$fname read to this.${getterName(fname)}()", before, repl.toString())
            }
        }
    }

    private fun recordProjectHelperCalls(
        body: BlockStmt,
        ctxVar: String,
        resolver: Fabric1192AstResolver,
        allTypes: Map<String, TypeDeclaration<*>>,
        out: MutableMap<MethodKey, MutableSet<Int>>,
    ) {
        for (mc in body.findAll(MethodCallExpr::class.java)) {
            val matchingArgIndices = mc.arguments.mapIndexedNotNull { idx, arg ->
                if (arg is NameExpr && arg.nameAsString == ctxVar) idx else null
            }
            if (matchingArgIndices.size != 1) continue
            val scope = mc.scope.orElse(null)
            val ownerFqn = if (scope != null) {
                resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    ?: resolver.resolveExprType(scope)?.replace('$', '.')
            } else {
                resolver.findEnclosingType(mc)?.let { resolver.typeDeclFqn(it) }
            } ?: continue
            if (ownerFqn !in allTypes) continue
            val key = MethodKey(ownerFqn, mc.nameAsString, mc.arguments.size)
            out.computeIfAbsent(key) { linkedSetOf() }.add(matchingArgIndices.first())
        }
    }

    private fun extractInvokerTarget(ann: AnnotationExpr, methodName: String): String {
        val explicit = when (ann) {
            is SingleMemberAnnotationExpr -> (ann.memberValue as? StringLiteralExpr)?.value
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }
                ?.let { (it.value as? StringLiteralExpr)?.value }
            else -> null
        }
        if (!explicit.isNullOrBlank()) return explicit
        val stripped = methodName.removePrefix("invoke").removePrefix("call")
        return if (stripped.isNotEmpty()) stripped.replaceFirstChar { it.lowercase() } else methodName
    }

    private fun findGuiMatrixParamIndex(md: MethodDeclaration, clsFqn: String, resolver: Fabric1192AstResolver): Int? {
        if (md.parameters.isEmpty()) return null
        val name = md.nameAsString
        val arity = md.parameters.size
        if (name == "drawItems" && arity == 6) {
            val p3Type = resolver.resolveTypeFqn(md.parameters[3].type)?.replace('$', '.')
            if (p3Type == MATRIX_STACK_FQN) return 3
        }
        val p0Type = resolver.resolveTypeFqn(md.parameters[0].type)?.replace('$', '.') ?: return null
        if (p0Type != MATRIX_STACK_FQN) return null
        return when {
            name == "render" && (arity == 2 || arity == 4 || arity == 10) -> 0
            name == "onHudRender" && arity == 2 -> 0
            name == "draw" && arity == 3 && resolver.isSubtypeOrEqual(clsFqn, setOf(TOAST_FQN, SYSTEM_TOAST_FQN)) -> 0
            name == "renderButton" && arity == 4 -> 0
            name == "renderWidget" && arity == 4 -> 0
            name == "renderBackground" && arity in 1..2 -> 0
            name == "drawBackground" && arity == 4 -> 0
            name == "drawForeground" && arity == 3 -> 0
            name == "renderList" && arity == 4 -> 0
            name == "renderHeader" && arity in 3..4 -> 0
            else -> null
        }
    }

    private fun findMixinMatrixParamIndex(md: MethodDeclaration, resolver: Fabric1192AstResolver): Int? {
        for ((idx, param) in md.parameters.withIndex()) {
            val fqn = resolver.resolveTypeFqn(param.type)?.replace('$', '.')
            if (fqn == MATRIX_STACK_FQN) return idx
        }
        return null
    }

    private fun rewriteMixinGuiDescriptors(
        md: MethodDeclaration,
        mark: (Int, String, String, String) -> Unit,
    ) {
        val oldDesc = "Lnet/minecraft/client/util/math/MatrixStack;"
        val newDesc = "Lnet/minecraft/client/gui/DrawContext;"
        for (ann in md.annotations) {
            if (ann.nameAsString.substringAfterLast('.') !in MIXIN_INJECTOR_ANNOTATIONS) continue
            for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                if (oldDesc in lit.value) {
                    val before = lit.value
                    val after = before.replace(oldDesc, newDesc)
                    lit.setValue(after)
                    mark(lit.begin.map { it.line }.orElse(1), "Update GUI Mixin descriptor MatrixStack -> DrawContext", before, after)
                }
            }
        }
    }

    private fun rewriteDrawContextBody(
        body: BlockStmt,
        ctxVar: String,
        resolver: Fabric1192AstResolver,
        parser: JavaParser,
        migratedRenderOverlayInvokers: Set<MethodKey>,
        mark: (Int, String, String, String) -> Unit,
    ) {
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        // Prepend DrawContext arg to migrated @Invoker("renderOverlay") calls inside this DrawContext method
        if (migratedRenderOverlayInvokers.isNotEmpty()) {
            for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.size != 2) continue
                val scope = mc.scope.orElse(null)
                val ownerFqn = if (scope != null) {
                    resolver.resolveExprType(scope)?.replace('$', '.')
                } else {
                    resolver.findEnclosingType(mc)?.let { resolver.typeDeclFqn(it) }
                } ?: continue
                val matched = migratedRenderOverlayInvokers.any { k ->
                    k.methodName == mc.nameAsString && resolver.isSubtypeOrEqual(ownerFqn, setOf(k.ownerFqn))
                }
                if (matched) {
                    val before = mc.toString()
                    mc.arguments.add(0, NameExpr(ctxVar))
                    mark(mc.begin.map { it.line }.orElse(1), "Pass DrawContext to InGameHud @Invoker(\"renderOverlay\") call", before, mc.toString())
                }
            }
        }

        // Track last RenderSystem.setShaderTexture(0, tex) recursively across control-flow statements for DrawableHelper.drawTexture(...)
        rewriteDrawTextureWithActiveTex(body, null, ctxVar, resolver, ::parseExpr, mark)

        // Rewrite Screen.renderTooltip(ctx, text/list, x, y) -> ctx.drawTooltip(this.textRenderer, text/list, x, y)
        // and this.itemRenderer.renderGuiItemIcon(stack, x, y) -> ctx.drawItem(stack, x, y)
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()
            val sc = mc.scope.orElse(null)
            if (mc.nameAsString == "renderTooltip" && mc.arguments.size == 4 &&
                mc.arguments[0].toString() == ctxVar &&
                (sc == null || sc is ThisExpr) &&
                resolver.isInsideTypeOrMixin(mc, setOf("net.minecraft.client.gui.screen.Screen"))
            ) {
                val arg1Type = resolver.resolveExprType(mc.arguments[1])?.replace('$', '.')
                val targetMethod = if (arg1Type == "net.minecraft.item.ItemStack") "drawItemTooltip" else "drawTooltip"
                val replSrc = "$ctxVar.$targetMethod(this.textRenderer, ${mc.arguments[1]}, ${mc.arguments[2]}, ${mc.arguments[3]})"
                mc.replace(parseExpr(replSrc))
                mark(line, "Migrate Screen.renderTooltip -> DrawContext.$targetMethod", before, replSrc)
                continue
            }
            if ((mc.nameAsString == "renderGuiItemIcon" || mc.nameAsString == "renderInGui") && mc.arguments.size == 3 && sc != null) {
                val scStr = sc.toString()
                if (scStr == "this.itemRenderer" || scStr == "itemRenderer" ||
                    resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.client.render.item.ItemRenderer"
                ) {
                    val replSrc = "$ctxVar.drawItem(${mc.arguments[0]}, ${mc.arguments[1]}, ${mc.arguments[2]})"
                    mc.replace(parseExpr(replSrc))
                    mark(line, "Migrate ItemRenderer.${mc.nameAsString} -> DrawContext.drawItem", before, replSrc)
                    continue
                }
            }
            if (mc.nameAsString == "renderGuiItemOverlay" && mc.arguments.size in 4..5 && sc != null) {
                val scStr = sc.toString()
                if (scStr == "this.itemRenderer" || scStr == "itemRenderer" ||
                    resolver.resolveExprType(sc)?.replace('$', '.') == "net.minecraft.client.render.item.ItemRenderer"
                ) {
                    val argsStr = mc.arguments.joinToString(", ") { it.toString() }
                    val replSrc = "$ctxVar.drawItemInSlot($argsStr)"
                    mc.replace(parseExpr(replSrc))
                    mark(line, "Migrate ItemRenderer.renderGuiItemOverlay -> DrawContext.drawItemInSlot", before, replSrc)
                }
            }
        }

        // Rewrite DrawableHelper static/inherited calls & TextRenderer.draw* calls
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isEmpty() || mc.arguments[0].toString() != ctxVar) continue
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()

            if (isDrawableHelperStaticOrImplicit(mc, resolver)) {
                val name = mc.nameAsString
                val rest = mc.arguments.drop(1).joinToString(", ") { it.toString() }
                when {
                    name in DIRECT_DRAW_METHODS -> {
                        val replSrc = "$ctxVar.$name($rest)"
                        mc.replace(parseExpr(replSrc))
                        mark(line, "Migrate DrawableHelper.$name -> DrawContext.$name", before, replSrc)
                    }
                    name == "drawCenteredText" -> {
                        val replSrc = "$ctxVar.drawCenteredTextWithShadow($rest)"
                        mc.replace(parseExpr(replSrc))
                        mark(line, "Migrate DrawableHelper.drawCenteredText -> DrawContext.drawCenteredTextWithShadow", before, replSrc)
                    }
                    name == "drawStringWithShadow" -> {
                        val replSrc = "$ctxVar.drawTextWithShadow($rest)"
                        mc.replace(parseExpr(replSrc))
                        mark(line, "Migrate DrawableHelper.drawStringWithShadow -> DrawContext.drawTextWithShadow", before, replSrc)
                    }
                }
                continue
            }

            val scope = mc.scope.orElse(null)
            if (scope != null && (mc.nameAsString == "draw" || mc.nameAsString == "drawWithShadow") && mc.arguments.size == 5) {
                val scopeType = resolver.resolveExprType(scope)?.replace('$', '.')
                val isTextRenderer = scopeType == "net.minecraft.client.font.TextRenderer" ||
                    scope.toString().endsWith("textRenderer")
                if (isTextRenderer) {
                    val textArg = mc.arguments[1]
                    val xArg = mc.arguments[2]
                    val yArg = mc.arguments[3]
                    val colArg = mc.arguments[4]
                    val replSrc = if (mc.nameAsString == "drawWithShadow") {
                        "$ctxVar.drawTextWithShadow($scope, $textArg, (int) ($xArg), (int) ($yArg), $colArg)"
                    } else {
                        "$ctxVar.drawText($scope, $textArg, (int) ($xArg), (int) ($yArg), $colArg, false)"
                    }
                    mc.replace(parseExpr(replSrc))
                    mark(line, "Migrate TextRenderer.${mc.nameAsString} -> DrawContext.drawText*", before, replSrc)
                }
            }
        }

        // Rewrite super.renderButton -> super.renderWidget, super.renderHeader(..., tessellator) -> super.renderHeader(ctx, x, y)
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.scope.orElse(null)?.toString() != "super") continue
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()
            if (mc.nameAsString == "renderButton" && mc.arguments.size == 4) {
                mc.setName("renderWidget")
                mark(line, "Migrate super.renderButton -> super.renderWidget", before, mc.toString())
            } else if (mc.nameAsString == "renderHeader" && mc.arguments.size == 4) {
                mc.arguments.removeAt(3)
                mark(line, "Migrate super.renderHeader to 3-arg 1.20.1 signature", before, mc.toString())
            }
        }

        // Rewrite matrix stack calls `ctx.push()` -> `ctx.getMatrices().push()`
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) as? NameExpr ?: continue
            if (scope.nameAsString != ctxVar) continue
            if (mc.nameAsString !in MATRIX_STACK_METHODS) continue
            val line = mc.begin.map { it.line }.orElse(1)
            val before = mc.toString()
            mc.setScope(parseExpr("$ctxVar.getMatrices()"))
            mark(line, "Route MatrixStack.${mc.nameAsString} through DrawContext.getMatrices()", before, mc.toString())
        }
    }

    private fun rewriteDrawTextureWithActiveTex(
        stmt: Statement,
        initialTex: String?,
        ctxVar: String,
        resolver: Fabric1192AstResolver,
        parseExpr: (String) -> Expression,
        mark: (Int, String, String, String) -> Unit,
    ): String? {
        var curTex = initialTex
        when (stmt) {
            is BlockStmt -> {
                for (child in stmt.statements.toList()) {
                    curTex = rewriteDrawTextureWithActiveTex(child, curTex, ctxVar, resolver, parseExpr, mark)
                }
            }
            is ExpressionStmt -> {
                val mc = stmt.expression as? MethodCallExpr
                if (mc != null) {
                    if (mc.nameAsString == "setShaderTexture" && mc.arguments.size == 2 &&
                        mc.scope.orElse(null)?.toString()?.endsWith("RenderSystem") == true
                    ) {
                        curTex = mc.arguments[1].toString()
                    } else if (mc.nameAsString == "drawTexture" && mc.arguments.size >= 5 &&
                        mc.arguments[0].toString() == ctxVar &&
                        isDrawableHelperStaticOrImplicit(mc, resolver) && curTex != null
                    ) {
                        val restArgs = mc.arguments.drop(1).joinToString(", ") { it.toString() }
                        val replSrc = "$ctxVar.drawTexture($curTex, $restArgs)"
                        val line = mc.begin.map { it.line }.orElse(1)
                        val before = mc.toString()
                        mc.replace(parseExpr(replSrc))
                        mark(line, "Migrate DrawableHelper.drawTexture -> DrawContext.drawTexture", before, replSrc)
                    } else {
                        for (lam in stmt.expression.findAll(LambdaExpr::class.java)) {
                            rewriteDrawTextureWithActiveTex(lam.body, curTex, ctxVar, resolver, parseExpr, mark)
                        }
                    }
                } else {
                    for (lam in stmt.expression.findAll(LambdaExpr::class.java)) {
                        rewriteDrawTextureWithActiveTex(lam.body, curTex, ctxVar, resolver, parseExpr, mark)
                    }
                }
            }
            is IfStmt -> {
                rewriteDrawTextureWithActiveTex(stmt.thenStmt, curTex, ctxVar, resolver, parseExpr, mark)
                stmt.elseStmt.ifPresent { rewriteDrawTextureWithActiveTex(it, curTex, ctxVar, resolver, parseExpr, mark) }
            }
            is ForStmt -> rewriteDrawTextureWithActiveTex(stmt.body, curTex, ctxVar, resolver, parseExpr, mark)
            is ForEachStmt -> rewriteDrawTextureWithActiveTex(stmt.body, curTex, ctxVar, resolver, parseExpr, mark)
            is WhileStmt -> rewriteDrawTextureWithActiveTex(stmt.body, curTex, ctxVar, resolver, parseExpr, mark)
            is DoStmt -> rewriteDrawTextureWithActiveTex(stmt.body, curTex, ctxVar, resolver, parseExpr, mark)
            is TryStmt -> {
                rewriteDrawTextureWithActiveTex(stmt.tryBlock, curTex, ctxVar, resolver, parseExpr, mark)
                for (cc in stmt.catchClauses) {
                    rewriteDrawTextureWithActiveTex(cc.body, curTex, ctxVar, resolver, parseExpr, mark)
                }
                stmt.finallyBlock.ifPresent { rewriteDrawTextureWithActiveTex(it, curTex, ctxVar, resolver, parseExpr, mark) }
            }
            is SwitchStmt -> {
                for (entry in stmt.entries) {
                    var entryTex = curTex
                    for (s in entry.statements.toList()) {
                        entryTex = rewriteDrawTextureWithActiveTex(s, entryTex, ctxVar, resolver, parseExpr, mark)
                    }
                }
            }
        }
        return curTex
    }

    private fun isDrawableHelperStaticOrImplicit(mc: MethodCallExpr, resolver: Fabric1192AstResolver): Boolean {
        val scope = mc.scope.orElse(null)
        if (scope == null || scope is ThisExpr) return true
        val owner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
        if (owner == DRAWABLE_HELPER_FQN) return true
        val recvType = resolver.resolveExprType(scope)?.replace('$', '.')
        return recvType != null && resolver.isSubtypeOrEqual(recvType, setOf(DRAWABLE_HELPER_FQN, "net.minecraft.client.gui.screen.Screen"))
    }

    private fun isNestedInsideEntryListWidget(cd: ClassOrInterfaceDeclaration, resolver: Fabric1192AstResolver): Boolean {
        var cur = cd.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                val fqn = resolver.typeDeclFqn(cur)
                if (resolver.isSubtypeOrEqual(fqn, setOf(ENTRY_LIST_WIDGET_FQN))) return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun bridgeName(
        resolver: Fabric1192AstResolver,
        anchor: com.github.javaparser.ast.Node,
        bridgeFqn: String,
        simple: String,
        importsToAdd: MutableSet<String>,
    ): String {
        val pkg = bridgeFqn.substringBeforeLast('.', "")
        val cuPkg = anchor.findCompilationUnit().flatMap { it.packageDeclaration }.map { it.nameAsString }.orElse("")
        return if (pkg == cuPkg) {
            simple
        } else if (resolver.isSimpleNameSafeAt(anchor, simple, bridgeFqn, willImportTarget = true)) {
            importsToAdd.add(bridgeFqn)
            simple
        } else {
            bridgeFqn
        }
    }

    private fun applyImports(cu: CompilationUnit, add: Set<String>, remove: Set<String>) {
        for (rm in remove) {
            cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
        }
        for (a in add) {
            if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == a }) {
                cu.addImport(a)
            }
        }
    }

    private fun generateEntryBridgeSource(pkg: String): String {
        val pkgLine = if (pkg.isEmpty()) "" else "package $pkg;\n\n"
        return """
            |${pkgLine}import net.fabricmc.api.EnvType;
            |import net.fabricmc.api.Environment;
            |import net.minecraft.client.MinecraftClient;
            |import net.minecraft.client.gui.widget.EntryListWidget;
            |
            |/**
            | * Generated by ModPorter (fabric-1.19.2-to-fabric-1.20.1).
            | * Exposes EntryListWidget.Entry (which narrowed from public to protected in 1.20)
            | * without adding abstract methods or altering EntryListWidget behavior.
            | */
            |@Environment(EnvType.CLIENT)
            |@SuppressWarnings({"rawtypes", "unchecked"})
            |public abstract class $ENTRY_BRIDGE_SIMPLE extends EntryListWidget {
            |    protected $ENTRY_BRIDGE_SIMPLE(MinecraftClient client, int width, int height, int top, int bottom, int itemHeight) {
            |        super(client, width, height, top, bottom, itemHeight);
            |    }
            |
            |    public abstract static class PublicEntry<E extends EntryListWidget.Entry<E>> extends EntryListWidget.Entry<E> {
            |    }
            |}
            |
        """.trimMargin()
    }
}
