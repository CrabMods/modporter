package com.modporter.rules.forge1182to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/**
 * Lossless, SDK-verified backport of Forge 1.18.2 `OverlayRegistry`, `IIngameOverlay`,
 * `ForgeIngameGui#shouldDrawSurvivalElements()`, and `ForgeIngameGui#setupOverlayRenderState(...)`
 * to Forge 1.16.5 `RenderGameOverlayEvent.Pre`/`Post` via a generated Java 8 bridge class.
 *
 * Strictly fail-closed (`[NON_LOSSLESS_FEATURE]`) for unsupported shapes:
 * - `OverlayRegistry.orderedEntries()` or unknown `OverlayRegistry`/`OverlayEntry` methods
 * - Custom non-vanilla `IIngameOverlay` anchors passed to `registerOverlayAbove`/`Below`/`enableOverlay`/`getEntry`
 * - 1.17+ vanilla elements with no 1-to-1 `RenderGameOverlayEvent.ElementType` equivalent
 */
internal object Forge1182OverlayRegistryBackport {
    const val RULE_OVERLAY_REGISTRY = "forge1182-1165.api.overlay-registry-backport"
    const val BRIDGE_SIMPLE_NAME = "ModPorterOverlayBridge"

    private const val OVERLAY_REGISTRY_FQN = "net.minecraftforge.client.gui.OverlayRegistry"
    private const val OVERLAY_ENTRY_FQN = "net.minecraftforge.client.gui.OverlayRegistry.OverlayEntry"
    private const val IINGAME_OVERLAY_FQN = "net.minecraftforge.client.gui.IIngameOverlay"
    private const val FORGE_INGAME_GUI_FQN = "net.minecraftforge.client.gui.ForgeIngameGui"

    private val ALLOWED_ENTRY_METHODS = mapOf(
        "getDisplayName" to 0,
        "isEnabled" to 0,
        "getOverlay" to 0,
    )

    private val REQUIRED_TARGET_CLASSES = listOf(
        "net.minecraftforge.client.gui.ForgeIngameGui",
        "net.minecraftforge.client.event.RenderGameOverlayEvent\$Pre",
        "net.minecraftforge.client.event.RenderGameOverlayEvent\$Post",
        "net.minecraftforge.client.event.RenderGameOverlayEvent\$ElementType",
        "net.minecraftforge.common.MinecraftForge",
        "com.mojang.blaze3d.systems.RenderSystem",
    )

    private fun isVerifiedElementTypeExpr(expr: Expression): Boolean {
        val text = expr.toString().replace("\\s+".toRegex(), "")
        return text.startsWith("RenderGameOverlayEvent.ElementType.") &&
            text.substringAfter("RenderGameOverlayEvent.ElementType.").matches(Regex("^[A-Z0-9_]+$"))
    }

    /**
     * Rewrites verified 1-to-1 OverlayRegistry/IIngameOverlay/ForgeIngameGui overlay helper usages.
     * MUST run AFTER `Forge1182SemanticRewriters.rewriteOverlayElements(...)` so verified
     * `ForgeIngameGui.*_ELEMENT` expressions are already `RenderGameOverlayEvent.ElementType.*`.
     *
     * Returns true if the generated [BRIDGE_SIMPLE_NAME] class is required for this compilation unit.
     */
    fun rewriteCompilationUnit(
        cu: CompilationUnit,
        rel: Path,
        bridgePackage: String,
        simpleToOldFqn: Map<String, String>,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ): Boolean {
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val bridgeFqn = if (bridgePackage.isNotEmpty()) "$bridgePackage.$BRIDGE_SIMPLE_NAME" else BRIDGE_SIMPLE_NAME

        val hasOverlayRegImport = simpleToOldFqn["OverlayRegistry"] == OVERLAY_REGISTRY_FQN ||
            cu.imports.any { !it.isAsterisk && it.nameAsString == OVERLAY_REGISTRY_FQN }
        val hasOverlayEntryImport = simpleToOldFqn["OverlayEntry"] == OVERLAY_ENTRY_FQN ||
            cu.imports.any { !it.isAsterisk && it.nameAsString == OVERLAY_ENTRY_FQN }
        val hasIIngameImport = simpleToOldFqn["IIngameOverlay"] == IINGAME_OVERLAY_FQN ||
            cu.imports.any { !it.isAsterisk && it.nameAsString == IINGAME_OVERLAY_FQN }

        // Fail closed on static imports from OverlayRegistry (unverified call sites)
        for (imp in cu.imports.toList()) {
            if (imp.isStatic && (imp.nameAsString == OVERLAY_REGISTRY_FQN || imp.nameAsString.startsWith("$OVERLAY_REGISTRY_FQN."))) {
                val line = imp.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] static import '${imp.nameAsString}' from OverlayRegistry is not supported for 1.16.5 backport"
                return false
            }
        }

        fun isFqnOverlayExpr(expr: Expression): Boolean {
            val s = expr.toString().replace("\\s+".toRegex(), "")
            return s == OVERLAY_REGISTRY_FQN || s == OVERLAY_ENTRY_FQN || s == IINGAME_OVERLAY_FQN
        }

        val mentionsFqnOverlayApi =
            cu.findAll(ClassOrInterfaceType::class.java).any {
                val full = it.toString().substringBefore('<').replace("\\s+".toRegex(), "")
                full == OVERLAY_REGISTRY_FQN || full == OVERLAY_ENTRY_FQN || full == IINGAME_OVERLAY_FQN
            } ||
            cu.findAll(FieldAccessExpr::class.java).any { isFqnOverlayExpr(it) || isFqnOverlayExpr(it.scope) } ||
            cu.findAll(MethodReferenceExpr::class.java).any { isFqnOverlayExpr(it.scope) } ||
            cu.findAll(MethodCallExpr::class.java).any { it.scope.map(::isFqnOverlayExpr).orElse(false) }

        val mentionsOverlayApi = hasOverlayRegImport || hasOverlayEntryImport || hasIIngameImport ||
            mentionsFqnOverlayApi ||
            cu.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "shouldDrawSurvivalElements" || it.nameAsString == "setupOverlayRenderState"
            }

        if (!mentionsOverlayApi) return false

        val missingTarget = REQUIRED_TARGET_CLASSES.firstOrNull { !targetIndex.has(it) }
        if (missingTarget != null) {
            if (hasOverlayRegImport || hasOverlayEntryImport || hasIIngameImport || mentionsFqnOverlayApi) {
                errors += "$rel:1: [MISSING_TARGET_SDK] OverlayRegistry backport requires '$missingTarget' in 1.16.5 target SDK"
            }
            return false
        }

        var usedBridge = false
        val startErrors = errors.size

        fun addBridgeImport() {
            usedBridge = true
            if (bridgePackage.isNotEmpty() && cuPkg != bridgePackage) {
                neededImports += bridgeFqn
            }
        }

        fun isOverlayRegistryScope(scope: Expression): Boolean {
            val s = scope.toString()
            return s == OVERLAY_REGISTRY_FQN || (s == "OverlayRegistry" && hasOverlayRegImport)
        }

        fun isOverlayEntryType(cit: ClassOrInterfaceType): Boolean {
            val scopeStr = cit.scope.map { it.toString() }.orElse(null)
            val name = cit.nameAsString
            if (name != "OverlayEntry") return false
            if (scopeStr == OVERLAY_REGISTRY_FQN) return true
            if (scopeStr == "OverlayRegistry" && hasOverlayRegImport) return true
            if (scopeStr == null && hasOverlayEntryImport) return true
            return false
        }

        fun isIIngameOverlayType(cit: ClassOrInterfaceType): Boolean {
            val scopeStr = cit.scope.map { it.toString() }.orElse(null)
            val name = cit.nameAsString
            if (name != "IIngameOverlay") return false
            if (scopeStr == "net.minecraftforge.client.gui") return true
            if (scopeStr == null && hasIIngameImport) return true
            return false
        }

        // 1. Collect OverlayEntry bindings from locals, fields, and parameters so method calls on them are strictly verified
        val overlayEntryVars = HashSet<String>()
        val overlayEntryFields = HashSet<String>()
        val cuTypeNames = cu.findAll(TypeDeclaration::class.java).mapTo(HashSet()) { it.nameAsString }
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            val cit = vd.type as? ClassOrInterfaceType ?: continue
            if (isOverlayEntryType(cit)) {
                overlayEntryVars += vd.nameAsString
            }
        }
        for (fd in cu.findAll(FieldDeclaration::class.java)) {
            for (vd in fd.variables) {
                val cit = vd.type as? ClassOrInterfaceType ?: continue
                if (isOverlayEntryType(cit)) {
                    overlayEntryFields += vd.nameAsString
                    overlayEntryVars += vd.nameAsString
                }
            }
        }
        for (param in cu.findAll(Parameter::class.java)) {
            val cit = param.type as? ClassOrInterfaceType ?: continue
            if (isOverlayEntryType(cit)) {
                overlayEntryVars += param.nameAsString
            }
        }

        // Collect untyped 1st parameter names of lambdas passed directly to OverlayRegistry.registerOverlay*
        val overlayLambdaGuiParams = HashSet<Pair<LambdaExpr, String>>()

        // 2. Verify and rewrite OverlayRegistry.* static calls
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            if (!isOverlayRegistryScope(scope)) continue
            val line = mc.begin.map { it.line }.orElse(1)
            val name = mc.nameAsString
            val args = mc.arguments

            when {
                (name == "registerOverlayTop" || name == "registerOverlayBottom") && args.size == 2 -> {
                    (args[1] as? LambdaExpr)?.parameters?.firstOrNull()?.let { p ->
                        if (p.type.isUnknownType) overlayLambdaGuiParams += (args[1] as LambdaExpr) to p.nameAsString
                    }
                    mc.setScope(NameExpr(BRIDGE_SIMPLE_NAME))
                    addBridgeImport()
                    changes += Change(rel, line, "Backport OverlayRegistry.$name to $BRIDGE_SIMPLE_NAME.$name (RenderGameOverlayEvent)", "OverlayRegistry.$name", "$BRIDGE_SIMPLE_NAME.$name", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
                }
                (name == "registerOverlayAbove" || name == "registerOverlayBelow") && args.size == 3 -> {
                    if (!isVerifiedElementTypeExpr(args[0])) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] OverlayRegistry.$name anchor '${args[0]}' is not a verified 1-to-1 ForgeIngameGui HUD element in Forge 1.16.5"
                        continue
                    }
                    (args[2] as? LambdaExpr)?.parameters?.firstOrNull()?.let { p ->
                        if (p.type.isUnknownType) overlayLambdaGuiParams += (args[2] as LambdaExpr) to p.nameAsString
                    }
                    mc.setScope(NameExpr(BRIDGE_SIMPLE_NAME))
                    addBridgeImport()
                    changes += Change(rel, line, "Backport OverlayRegistry.$name to $BRIDGE_SIMPLE_NAME.$name (RenderGameOverlayEvent)", "OverlayRegistry.$name", "$BRIDGE_SIMPLE_NAME.$name", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
                }
                name == "enableOverlay" && args.size == 2 -> {
                    if (!isVerifiedElementTypeExpr(args[0])) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] OverlayRegistry.enableOverlay target '${args[0]}' is not a verified 1-to-1 ForgeIngameGui HUD element in Forge 1.16.5"
                        continue
                    }
                    mc.setScope(NameExpr(BRIDGE_SIMPLE_NAME))
                    addBridgeImport()
                    changes += Change(rel, line, "Backport OverlayRegistry.enableOverlay to $BRIDGE_SIMPLE_NAME.enableOverlay (RenderGameOverlayEvent)", "OverlayRegistry.enableOverlay", "$BRIDGE_SIMPLE_NAME.enableOverlay", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
                }
                name == "getEntry" && args.size == 1 -> {
                    if (!isVerifiedElementTypeExpr(args[0])) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] OverlayRegistry.getEntry target '${args[0]}' is not a verified 1-to-1 ForgeIngameGui HUD element in Forge 1.16.5"
                        continue
                    }
                    mc.setScope(NameExpr(BRIDGE_SIMPLE_NAME))
                    addBridgeImport()
                    changes += Change(rel, line, "Backport OverlayRegistry.getEntry to $BRIDGE_SIMPLE_NAME.getEntry", "OverlayRegistry.getEntry", "$BRIDGE_SIMPLE_NAME.getEntry", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
                }
                else -> {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported OverlayRegistry method '$name/${args.size}' has no lossless equivalent in Forge 1.16.5"
                }
            }
        }

        // 3. Verify OverlayEntry method invocations (locals, fields, parameters, and direct getEntry() calls)
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val scope = mc.scope.orElse(null) ?: continue
            val isEntryScope = (scope is NameExpr && scope.nameAsString in overlayEntryVars) ||
                (scope is FieldAccessExpr && scope.nameAsString in overlayEntryFields &&
                    (scope.scope is ThisExpr || (scope.scope is NameExpr && (scope.scope as NameExpr).nameAsString in cuTypeNames))) ||
                (scope is MethodCallExpr && scope.nameAsString == "getEntry" && scope.scope.map { it.toString() == BRIDGE_SIMPLE_NAME }.orElse(false))
            if (!isEntryScope) continue
            val allowedArity = ALLOWED_ENTRY_METHODS[mc.nameAsString]
            if (allowedArity == null || mc.arguments.size != allowedArity) {
                val line = mc.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported OverlayRegistry.OverlayEntry method '${mc.nameAsString}/${mc.arguments.size}' has no lossless equivalent in Forge 1.16.5"
            }
        }

        // 4. Rewrite OverlayRegistry.OverlayEntry and IIngameOverlay type references
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (isOverlayEntryType(cit)) {
                val line = cit.begin.map { it.line }.orElse(1)
                val before = cit.toString()
                cit.setScope(ClassOrInterfaceType(null, BRIDGE_SIMPLE_NAME))
                cit.setName("Entry")
                addBridgeImport()
                changes += Change(rel, line, "Backport OverlayRegistry.OverlayEntry to $BRIDGE_SIMPLE_NAME.Entry", before, "$BRIDGE_SIMPLE_NAME.Entry", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
            } else if (isIIngameOverlayType(cit)) {
                val line = cit.begin.map { it.line }.orElse(1)
                val before = cit.toString()
                cit.setScope(ClassOrInterfaceType(null, BRIDGE_SIMPLE_NAME))
                cit.setName("Overlay")
                addBridgeImport()
                changes += Change(rel, line, "Backport IIngameOverlay to $BRIDGE_SIMPLE_NAME.Overlay", before, "$BRIDGE_SIMPLE_NAME.Overlay", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
            }
        }

        // 5. Rewrite ForgeIngameGui#shouldDrawSurvivalElements() and #setupOverlayRenderState(...)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val name = mc.nameAsString
            if (name != "shouldDrawSurvivalElements" && name != "setupOverlayRenderState") continue
            val scope = mc.scope.orElse(null) ?: continue
            val owner = resolveOwner(scope)
            val isLambdaGui = scope is NameExpr && overlayLambdaGuiParams.any { (lam, paramName) ->
                paramName == scope.nameAsString && mc.isDescendantOf(lam)
            }
            val isForgeGui = owner == FORGE_INGAME_GUI_FQN || isLambdaGui
            if (!isForgeGui) continue
            val line = mc.begin.map { it.line }.orElse(1)
            when {
                name == "shouldDrawSurvivalElements" && mc.arguments.isEmpty() -> {
                    mc.replace(StaticJavaParser.parseExpression<Expression>("$BRIDGE_SIMPLE_NAME.shouldDrawSurvivalElements($scope)"))
                    addBridgeImport()
                    changes += Change(rel, line, "Backport ForgeIngameGui#shouldDrawSurvivalElements() to $BRIDGE_SIMPLE_NAME.shouldDrawSurvivalElements(...)", "$scope.shouldDrawSurvivalElements()", "$BRIDGE_SIMPLE_NAME.shouldDrawSurvivalElements($scope)", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
                }
                name == "setupOverlayRenderState" && (mc.arguments.size == 2 || mc.arguments.size == 3) -> {
                    val argsText = mc.arguments.joinToString(", ") { it.toString() }
                    mc.replace(StaticJavaParser.parseExpression<Expression>("$BRIDGE_SIMPLE_NAME.setupOverlayRenderState($scope, $argsText)"))
                    addBridgeImport()
                    changes += Change(rel, line, "Backport ForgeIngameGui#setupOverlayRenderState(...) to $BRIDGE_SIMPLE_NAME.setupOverlayRenderState(...)", "$scope.setupOverlayRenderState(...)", "$BRIDGE_SIMPLE_NAME.setupOverlayRenderState($scope, ...)", Confidence.HIGH, RULE_OVERLAY_REGISTRY)
                }
                else -> {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported ForgeIngameGui.$name/${mc.arguments.size} call has no 1.16.5 equivalent"
                }
            }
        }

        // 6. Verify no unhandled OverlayRegistry / IIngameOverlay references remain (imported OR FQN), then clean replaced imports
        if (errors.size == startErrors) {
            val remainingReg =
                (hasOverlayRegImport && (
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == "OverlayRegistry" } ||
                        cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "OverlayRegistry" } ||
                        cu.findAll(MethodReferenceExpr::class.java).any {
                            val s = it.scope.toString().replace("\\s+".toRegex(), "")
                            s == "OverlayRegistry" || s == "OverlayRegistry.OverlayEntry"
                        }
                    )) ||
                cu.findAll(ClassOrInterfaceType::class.java).any {
                    val full = it.toString().substringBefore('<').replace("\\s+".toRegex(), "")
                    full == OVERLAY_REGISTRY_FQN || full == OVERLAY_ENTRY_FQN
                } ||
                cu.findAll(FieldAccessExpr::class.java).any {
                    val s = it.toString().replace("\\s+".toRegex(), "")
                    val sc = it.scope.toString().replace("\\s+".toRegex(), "")
                    s == OVERLAY_REGISTRY_FQN || s == OVERLAY_ENTRY_FQN || sc == OVERLAY_REGISTRY_FQN || sc == OVERLAY_ENTRY_FQN
                } ||
                cu.findAll(MethodReferenceExpr::class.java).any {
                    val sc = it.scope.toString().replace("\\s+".toRegex(), "")
                    sc == OVERLAY_REGISTRY_FQN || sc == OVERLAY_ENTRY_FQN
                }
            val remainingIface =
                (hasIIngameImport && (
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == "IIngameOverlay" } ||
                        cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IIngameOverlay" } ||
                        cu.findAll(MethodReferenceExpr::class.java).any {
                            it.scope.toString().replace("\\s+".toRegex(), "") == "IIngameOverlay"
                        }
                    )) ||
                cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.toString().substringBefore('<').replace("\\s+".toRegex(), "") == IINGAME_OVERLAY_FQN
                } ||
                cu.findAll(FieldAccessExpr::class.java).any {
                    val s = it.toString().replace("\\s+".toRegex(), "")
                    val sc = it.scope.toString().replace("\\s+".toRegex(), "")
                    s == IINGAME_OVERLAY_FQN || sc == IINGAME_OVERLAY_FQN
                } ||
                cu.findAll(MethodReferenceExpr::class.java).any {
                    it.scope.toString().replace("\\s+".toRegex(), "") == IINGAME_OVERLAY_FQN
                }
            if (remainingReg) {
                errors += "$rel:1: [NON_LOSSLESS_FEATURE] unsupported OverlayRegistry reference cannot be losslessly backported to Forge 1.16.5"
                return false
            }
            if (remainingIface) {
                errors += "$rel:1: [NON_LOSSLESS_FEATURE] unsupported IIngameOverlay reference cannot be losslessly backported to Forge 1.16.5"
                return false
            }
            for (imp in cu.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(OVERLAY_REGISTRY_FQN, OVERLAY_ENTRY_FQN, IINGAME_OVERLAY_FQN)) {
                    imp.remove()
                }
            }
        }

        return usedBridge && errors.size == startErrors
    }

    /** Generates Java 8 source for `<bridgePackage>.ModPorterOverlayBridge` using verified Forge 1.16.5 APIs. */
    fun generateBridgeSource(bridgePackage: String): String {
        val pkgLine = if (bridgePackage.isNotEmpty()) "package $bridgePackage;\n\n" else ""
        return """${pkgLine}import com.mojang.blaze3d.matrix.MatrixStack;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.client.MainWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.gui.ForgeIngameGui;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;

/**
 * Generated by ModPorter (forge@1.18.2 -> forge@1.16.5).
 * Lossless RenderGameOverlayEvent bridge for verified 1-to-1 Forge 1.18.2 OverlayRegistry/IIngameOverlay APIs.
 */
public final class $BRIDGE_SIMPLE_NAME {
    @FunctionalInterface
    public interface Overlay {
        void render(ForgeIngameGui gui, MatrixStack matrixStack, float partialTicks, int width, int height);
    }

    public static final class Entry {
        private final String displayName;
        private final Overlay overlay;
        private final RenderGameOverlayEvent.ElementType vanillaElement;

        private Entry(String displayName, @Nullable Overlay overlay, @Nullable RenderGameOverlayEvent.ElementType vanillaElement) {
            this.displayName = displayName;
            this.overlay = overlay;
            this.vanillaElement = vanillaElement;
        }

        public String getDisplayName() {
            return displayName;
        }

        @Nullable
        public Overlay getOverlay() {
            return overlay;
        }

        public boolean isEnabled() {
            if (vanillaElement != null) {
                return !DISABLED_ELEMENTS.contains(vanillaElement);
            }
            return true;
        }
    }

    private static final List<Overlay> TOP_OVERLAYS = new ArrayList<Overlay>();
    private static final List<Overlay> BOTTOM_OVERLAYS = new ArrayList<Overlay>();
    private static final Map<RenderGameOverlayEvent.ElementType, List<Overlay>> ABOVE_OVERLAYS =
            new EnumMap<RenderGameOverlayEvent.ElementType, List<Overlay>>(RenderGameOverlayEvent.ElementType.class);
    private static final Map<RenderGameOverlayEvent.ElementType, List<Overlay>> BELOW_OVERLAYS =
            new EnumMap<RenderGameOverlayEvent.ElementType, List<Overlay>>(RenderGameOverlayEvent.ElementType.class);
    private static final Set<RenderGameOverlayEvent.ElementType> DISABLED_ELEMENTS =
            EnumSet.noneOf(RenderGameOverlayEvent.ElementType.class);
    private static boolean registered = false;

    private $BRIDGE_SIMPLE_NAME() {}

    private static synchronized void ensureRegistered() {
        if (registered) {
            return;
        }
        registered = true;
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, RenderGameOverlayEvent.Pre.class, $BRIDGE_SIMPLE_NAME::onPre);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, RenderGameOverlayEvent.Post.class, $BRIDGE_SIMPLE_NAME::onPost);
    }

    public static synchronized Overlay registerOverlayTop(String displayName, Overlay overlay) {
        ensureRegistered();
        TOP_OVERLAYS.add(overlay);
        return overlay;
    }

    public static synchronized Overlay registerOverlayBottom(String displayName, Overlay overlay) {
        ensureRegistered();
        BOTTOM_OVERLAYS.add(overlay);
        return overlay;
    }

    public static synchronized Overlay registerOverlayAbove(RenderGameOverlayEvent.ElementType other, String displayName, Overlay overlay) {
        ensureRegistered();
        List<Overlay> list = ABOVE_OVERLAYS.get(other);
        if (list == null) {
            list = new ArrayList<Overlay>();
            ABOVE_OVERLAYS.put(other, list);
        }
        list.add(overlay);
        return overlay;
    }

    public static synchronized Overlay registerOverlayBelow(RenderGameOverlayEvent.ElementType other, String displayName, Overlay overlay) {
        ensureRegistered();
        List<Overlay> list = BELOW_OVERLAYS.get(other);
        if (list == null) {
            list = new ArrayList<Overlay>();
            BELOW_OVERLAYS.put(other, list);
        }
        list.add(overlay);
        return overlay;
    }

    public static synchronized void enableOverlay(RenderGameOverlayEvent.ElementType element, boolean enable) {
        ensureRegistered();
        if (enable) {
            DISABLED_ELEMENTS.remove(element);
        } else {
            DISABLED_ELEMENTS.add(element);
        }
    }

    public static Entry getEntry(RenderGameOverlayEvent.ElementType element) {
        return new Entry(element.name(), null, element);
    }

    public static boolean shouldDrawSurvivalElements(ForgeIngameGui gui) {
        Minecraft mc = Minecraft.getInstance();
        return mc.playerController != null
                && mc.playerController.shouldDrawHUD()
                && mc.getRenderViewEntity() instanceof PlayerEntity;
    }

    public static void setupOverlayRenderState(ForgeIngameGui gui, boolean blend, boolean depthTest) {
        setupOverlayRenderState(gui, blend, depthTest, AbstractGui.GUI_ICONS_LOCATION);
    }

    @SuppressWarnings("deprecation")
    public static void setupOverlayRenderState(ForgeIngameGui gui, boolean blend, boolean depthTest, @Nullable ResourceLocation texture) {
        if (blend) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
        } else {
            RenderSystem.disableBlend();
        }
        if (depthTest) {
            RenderSystem.enableDepthTest();
        } else {
            RenderSystem.disableDepthTest();
        }
        if (texture != null) {
            RenderSystem.enableTexture();
            Minecraft.getInstance().getTextureManager().bindTexture(texture);
        } else {
            RenderSystem.disableTexture();
        }
        RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void onPre(RenderGameOverlayEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.ingameGUI instanceof ForgeIngameGui)) {
            return;
        }
        ForgeIngameGui gui = (ForgeIngameGui) mc.ingameGUI;
        MainWindow window = event.getWindow();
        int width = window.getScaledWidth();
        int height = window.getScaledHeight();
        MatrixStack stack = event.getMatrixStack();
        float partialTicks = event.getPartialTicks();
        RenderGameOverlayEvent.ElementType type = event.getType();
        if (type == RenderGameOverlayEvent.ElementType.ALL) {
            for (Overlay overlay : BOTTOM_OVERLAYS) {
                overlay.render(gui, stack, partialTicks, width, height);
            }
        }
        List<Overlay> below = BELOW_OVERLAYS.get(type);
        if (below != null) {
            for (Overlay overlay : below) {
                overlay.render(gui, stack, partialTicks, width, height);
            }
        }
        if (DISABLED_ELEMENTS.contains(type)) {
            event.setCanceled(true);
            List<Overlay> above = ABOVE_OVERLAYS.get(type);
            if (above != null) {
                for (Overlay overlay : above) {
                    overlay.render(gui, stack, partialTicks, width, height);
                }
            }
        }
    }

    private static void onPost(RenderGameOverlayEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.ingameGUI instanceof ForgeIngameGui)) {
            return;
        }
        ForgeIngameGui gui = (ForgeIngameGui) mc.ingameGUI;
        MainWindow window = event.getWindow();
        int width = window.getScaledWidth();
        int height = window.getScaledHeight();
        MatrixStack stack = event.getMatrixStack();
        float partialTicks = event.getPartialTicks();
        RenderGameOverlayEvent.ElementType type = event.getType();
        if (!DISABLED_ELEMENTS.contains(type)) {
            List<Overlay> above = ABOVE_OVERLAYS.get(type);
            if (above != null) {
                for (Overlay overlay : above) {
                    overlay.render(gui, stack, partialTicks, width, height);
                }
            }
        }
        if (type == RenderGameOverlayEvent.ElementType.ALL) {
            for (Overlay overlay : TOP_OVERLAYS) {
                overlay.render(gui, stack, partialTicks, width, height);
            }
        }
    }
}
"""
    }
}
