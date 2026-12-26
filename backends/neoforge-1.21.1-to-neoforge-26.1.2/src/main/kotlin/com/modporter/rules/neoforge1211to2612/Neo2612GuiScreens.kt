package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Screen and widget members whose 26.1.2 shape changed.
 *
 * - `new OptionsScreen(lastScreen, options)`: 26.1.2 takes whether a world is open as its `inWorld` argument
 *   (OptionsScreen.java:49-53, :62-65) and vanilla passes exactly that: true from the pause screen, which exists only in a
 *   world (PauseScreen.java:99), false from the title screen (TitleScreen.java:130). The creation gets
 *   `minecraft.level != null` (LegacyGuiScreens#optionsInWorld). It is evaluated at construction, so the creation must be
 *   the direct argument of Minecraft#setScreen, which initialises the screen at once in both versions (Screen#added then
 *   init, which requires the level when inWorld, OptionsScreen.java:63); a world is joined or left only by replacing the
 *   open screen. Elsewhere it fails closed. Platform: the header is 26.1.2's. 1.21.1 showed the difficulty controls only
 *   in a singleplayer world and the online options button otherwise (OptionsScreen.java:70, :122-153); 26.1.2 shows
 *   DifficultyButtons, or the World Options button for players with gamemaster permission (OptionsScreen.java:127-137),
 *   in every world, multiplayer included, as on vanilla's pause screen.
 * - `new ChatScreen(initial)` and a subclass's `super(initial)`: 26.1.2 ChatScreen(String, boolean isDraft)
 *   (ChatScreen.java:46-55). Vanilla 26.1.2 opens a chat screen with non-draft text as `isDraft = false`
 *   (ChatComponent.java:447, InBedChatScreen.java:41), which is the 1.21.1 screen's text handling. Platform: 26.1.2
 *   ChatScreen saves an interrupted non-blank input as a chat draft (ChatScreen.java:104-112) for every chat screen.
 * - `screen.resize(minecraft, width, height)`: 1.21.1 Screen#resize ignored the Minecraft (Screen.java:443-447, its only
 *   vanilla caller passes the client itself, Minecraft.java:1326); 26.1.2 Screen#resize(int, int) has the same body
 *   (Screen.java:451-455). A call
 *   drops an argument without evaluation effects; a project override drops a parameter its body never reads.
 * - `widget.getTooltip()`: 26.1.2 removed AbstractWidget#getTooltip (1.21.1 AbstractWidget.java:75-77, overridden by no
 *   1.21.1 class) but kept the holder it read (26.1.2 AbstractWidget.java:43); the call reads it through a generated
 *   accessor mixin (LegacyWidgetTooltips#tooltip). A project override or method reference of the 1.21.1 getter fails closed.
 */
internal class Neo2612GuiScreens(private val project: Path, private val types: TypeSolver, private val mixins: Neo2612GeneratedMixins,
                                 private val fileOf: (CompilationUnit) -> String,
                                 private val ownsBufferSource: (MethodCallExpr) -> Boolean = { false }) {
    companion object {
        const val OPTIONS_SCREEN = "net.minecraft.client.gui.screens.options.OptionsScreen"
        const val CHAT_SCREEN = "net.minecraft.client.gui.screens.ChatScreen"
        const val SCREEN = "net.minecraft.client.gui.screens.Screen"
        const val MINECRAFT = "net.minecraft.client.Minecraft"
        const val OPTIONS = "net.minecraft.client.Options"
        const val ABSTRACT_WIDGET = "net.minecraft.client.gui.components.AbstractWidget"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/client/gui/components/AbstractWidget.java */
        private const val ABSTRACT_WIDGET_SHA256 = "507a025028cd8934c155d0a290d50f6163acd841dfb4f1095e81e06d740d2bca"
        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(OPTIONS_SCREEN, CHAT_SCREEN, SCREEN, ABSTRACT_WIDGET, "net.minecraft.client.gui.GuiGraphics")
    }

    private var optionsUsed = false
    private var tooltipsUsed = false
    val notes = mutableListOf<ReportNote>()

    private fun line(node: Node) = node.range.map { it.begin.line }.orElse(0)
    private fun pkg() = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui"

    private fun lineage(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Set<String> =
        runCatching { type.allAncestors.map { it.qualifiedName }.toSet() + type.qualifiedName }.getOrDefault(setOf(type.qualifiedName))

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing GUI template $name"
    }.bufferedReader().use { it.readText() }

    /** Reads, `this`, field chains and `Minecraft.getInstance()`: dropping it drops no evaluation effect. */
    private fun effectFree(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> effectFree(expression.scope)
        is EnclosedExpr -> effectFree(expression.inner)
        is CastExpr -> effectFree(expression.expression)
        is MethodCallExpr -> expression.nameAsString == "getInstance" && expression.arguments.isEmpty() &&
            runCatching { expression.resolve().let { it.isStatic && it.declaringType().qualifiedName == MINECRAFT } }.getOrDefault(false)
        else -> false
    }

    private fun parameters(method: com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration) =
        (0 until method.numberOfParams).map { method.getParam(it).type.describe() }

    /** The type a class body inherits from, for members declared in it. */
    private fun ownerLineage(member: Node): Set<String>? = when (val parent = member.parentNode.orElse(null)) {
        is ClassOrInterfaceDeclaration -> runCatching { lineage(parent.resolve()) }.getOrNull()
        is ObjectCreationExpr -> runCatching { lineage(parent.type.resolve().asReferenceType().typeDeclaration.orElseThrow()) }.getOrNull()
        else -> null
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val file = fileOf(unit)
        val failures = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        val dropped = java.util.IdentityHashMap<Expression, Boolean>()
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString !in setOf("OptionsScreen", "ChatScreen")) continue
            val type = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (type != OPTIONS_SCREEN && type != CHAT_SCREEN) continue
            val signature = runCatching { parameters(creation.resolve()) }.getOrNull()
            val where = "`$creation` at $file:${line(creation)}"
            if (type == OPTIONS_SCREEN && signature == listOf(SCREEN, OPTIONS)) {
                val call = creation.parentNode.orElse(null) as? MethodCallExpr
                val direct = call != null && call.nameAsString == "setScreen" && call.arguments.size == 1 && call.getArgument(0) === creation &&
                    runCatching { call.resolve().declaringType().qualifiedName == MINECRAFT }.getOrDefault(false)
                if (!direct) {
                    failures += "$where is not the direct argument of Minecraft#setScreen: 26.1.2 fixes at construction whether a world " +
                        "is open (inWorld, which init then requires), which only an immediate setScreen proves unchanged until init"
                    continue
                }
                optionsUsed = true
                val helper = "${pkg()}.LegacyGuiScreens.optionsInWorld()"
                actions += { creation.addArgument(StaticJavaParser.parseExpression(helper)) }
                notes += ReportNote("GUI screens", "`$file:${line(creation)}` OptionsScreen: inWorld = `level != null`, evaluated as setScreen " +
                    "initialises it, exactly what vanilla 26.1.2 passes (PauseScreen.java:99 true, TitleScreen.java:130 false; OptionsScreen.java:49-65). " +
                    "Platform: in a multiplayer world the header shows 26.1.2's DifficultyButtons or World Options (OptionsScreen.java:127-137) where " +
                    "1.21.1 showed the online options button (1.21.1 OptionsScreen.java:122-153), as on vanilla's pause screen")
            } else if (type == CHAT_SCREEN && signature == listOf("java.lang.String")) {
                actions += { creation.addArgument(BooleanLiteralExpr(false)) }
                notes += chatNote(file, creation)
            } else if (signature == null) {
                failures += "$where does not resolve to a constructor; its 26.1.2 arguments are unproven"
            }
        }
        for (invocation in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (invocation.isThis) continue
            val constructor = runCatching { Neo2612Resolution.constructor(invocation, types) }.getOrNull() ?: continue
            val owner = constructor.declaringType().qualifiedName
            if (owner == CHAT_SCREEN && parameters(constructor) == listOf("java.lang.String")) {
                actions += { invocation.addArgument(BooleanLiteralExpr(false)) }
                notes += chatNote(file, invocation)
            } else if (owner == OPTIONS_SCREEN && parameters(constructor) == listOf(SCREEN, OPTIONS)) {
                failures += "`$invocation` at $file:${line(invocation)} subclasses OptionsScreen: the 1.21.1 per-init header choice has no proven " +
                    "26.1.2 inWorld value at a subclass's construction"
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val scope = reference.scope as? TypeExpr ?: if (reference.identifier == "getTooltip") null else continue
            if (scope != null && reference.identifier == "new") {
                val type = runCatching { Neo2612Resolution.referenceScope(scope, types).asReferenceType().qualifiedName }.getOrNull()
                if (type == OPTIONS_SCREEN || type == CHAT_SCREEN) failures += "`$reference` at $file:${line(reference)} constructs a screen whose " +
                    "26.1.2 constructor takes an argument the reference cannot supply"
            } else if (reference.identifier == "getTooltip") {
                val owner = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull()
                if (owner == ABSTRACT_WIDGET) failures += "`$reference` at $file:${line(reference)} refers to 1.21.1 AbstractWidget#getTooltip, which 26.1.2 removed"
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when {
                // An untyped call is left alone: 26.1.2 has neither Screen#resize(Minecraft, int, int) nor AbstractWidget#getTooltip,
                // so the target compiler rejects a 1.21.1 call this rule does not prove.
                call.nameAsString == "resize" && call.arguments.size == 3 -> {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (parameters(resolved) != listOf(MINECRAFT, "int", "int") || SCREEN !in lineage(resolved.declaringType())) continue
                    val minecraft = call.getArgument(0)
                    if (!effectFree(minecraft)) {
                        failures += "`$call` at $file:${line(call)} passes a Minecraft argument with evaluation effects that 26.1.2 Screen#resize(int, int) no longer evaluates"
                        continue
                    }
                    dropped[minecraft] = true
                    actions += { check(minecraft.remove()) { "Cannot drop the Minecraft argument of $call" } }
                }
                call.nameAsString == "bufferSource" && call.arguments.isEmpty() && call.scope.isPresent && !ownsBufferSource(call) -> {
                    val scopeType = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (scopeType == "net.minecraft.client.gui.GuiGraphics") {
                        actions += {
                            check(call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().renderBuffers().bufferSource()"))) {
                                "Cannot replace $call"
                            }
                        }
                    }
                }
                call.nameAsString == "getTooltip" && call.arguments.isEmpty() -> {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != ABSTRACT_WIDGET) continue
                    if (call.scope.map { it is SuperExpr }.orElse(false)) {
                        failures += "`$call` at $file:${line(call)} calls the removed 1.21.1 AbstractWidget#getTooltip through super"; continue
                    }
                    tooltipsUsed = true
                    mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyWidgetTooltipAccessor", template("LegacyWidgetTooltipAccessor"),
                        ABSTRACT_WIDGET, "net/minecraft/client/gui/components/AbstractWidget.java", ABSTRACT_WIDGET_SHA256,
                        side = Neo2612GeneratedMixins.Side.CLIENT, family = "1.21.1 GUI widgets"))
                    val helper = "${pkg()}.LegacyWidgetTooltips"
                    actions += {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "tooltip")
                        check(call.replace(replacement)) { "Cannot replace $call" }
                        replacement.addArgument(receiver)
                    }
                    notes += ReportNote("GUI widgets", "`$file:${line(call)}` AbstractWidget#getTooltip (1.21.1 AbstractWidget.java:75-77) reads the same " +
                        "26.1.2 tooltip holder (AbstractWidget.java:43) through the generated LegacyWidgetTooltipAccessor")
                }
            }
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic) continue
            // An unresolved owner of a 1.21.1-shaped declaration may be a screen or widget: unconverted, it would silently
            // stop overriding (26.1.2 has no such member to override), so it fails closed instead.
            val texts = method.parameters.map { it.type.asString().substringAfterLast('.') }
            when {
                method.nameAsString == "renderMenuBackground" && texts == listOf("GuiGraphics") &&
                    method.type.isVoidType && method.isProtected && method.body.orElse(null)?.statements?.isEmpty() == true &&
                    SCREEN in ownerLineage(method).orEmpty() -> {
                    actions += { method.setName("extractMenuBackground") }
                }
                method.nameAsString == "renderBlurredBackground" && texts == listOf("float") &&
                    method.type.isVoidType && method.isProtected && method.body.orElse(null)?.statements?.isEmpty() == true &&
                    SCREEN in ownerLineage(method).orEmpty() -> {
                    // The empty override explicitly disables the vanilla blur.
                    // A body reading partialTick needs its own time transport.
                    actions += {
                        method.setName("extractBlurredBackground")
                        method.getParameter(0).setType("net.minecraft.client.gui.GuiGraphicsExtractor")
                        method.getParameter(0).setName("modporterGraphics")
                    }
                }
                method.nameAsString == "resize" && method.parameters.size == 3 -> {
                    val lineage = ownerLineage(method)
                    if (lineage == null) {
                        if (texts == listOf("Minecraft", "int", "int")) failures += "`${method.declarationAsString}` at $file:${line(method)}: its class " +
                            "does not resolve, so whether it overrides 1.21.1 Screen#resize(Minecraft, int, int) is unproven"
                        continue
                    }
                    if (SCREEN !in lineage) continue
                    val declared = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull()
                    if (declared != listOf(MINECRAFT, "int", "int")) continue
                    val minecraft = method.getParameter(0).nameAsString
                    // Forwarding it to a Screen#resize call whose Minecraft argument is dropped above is no read.
                    if (method.body.map { body -> body.findAll(NameExpr::class.java).any { it.nameAsString == minecraft && !dropped.containsKey(it) } }.orElse(false)) {
                        failures += "`${method.declarationAsString}` at $file:${line(method)} reads the Minecraft that 1.21.1 Screen#resize passed and " +
                            "26.1.2 Screen#resize(int, int) no longer does"
                        continue
                    }
                    actions += { method.getParameter(0).remove() }
                    notes += ReportNote("GUI screens", "`$file:${line(method)}` resize override: 26.1.2 Screen#resize(int, int) (Screen.java:451-455) without " +
                        "the Minecraft parameter the body never read (1.21.1 Screen.java:443-447)")
                }
                method.nameAsString == "getTooltip" && method.parameters.isEmpty() -> {
                    val lineage = ownerLineage(method)
                    if (lineage == null) {
                        if (method.type.asString().substringAfterLast('.') == "Tooltip") failures += "`${method.declarationAsString}` at $file:${line(method)}: " +
                            "its class does not resolve, so whether it overrides 1.21.1 AbstractWidget#getTooltip is unproven"
                        continue
                    }
                    if (ABSTRACT_WIDGET in lineage) failures += "`${method.declarationAsString}` at $file:${line(method)} overrides 1.21.1 " +
                        "AbstractWidget#getTooltip, which 26.1.2 removed: callers that dispatched to it have no 26.1.2 counterpart"
                }
            }
        }
        require(failures.isEmpty()) { failures.joinToString("; ") }
        return actions
    }

    private fun chatNote(file: String, node: Node) = ReportNote("GUI screens", "`$file:${line(node)}` ChatScreen: isDraft = false, as vanilla 26.1.2 opens " +
        "non-draft text (ChatComponent.java:447, InBedChatScreen.java:41). Platform: 26.1.2 ChatScreen keeps an interrupted non-blank input as a chat draft " +
        "(ChatScreen.java:104-112) for every chat screen")

    fun generated(): Map<Path, String> {
        val result = linkedMapOf<Path, String>()
        val pkg = pkg()
        val folder = "src/main/java/${pkg.replace('.', '/')}"
        if (optionsUsed) result[project.resolve("$folder/LegacyGuiScreens.java")] = template("LegacyGuiScreens").replace("@PACKAGE@", pkg)
        if (tooltipsUsed) result[project.resolve("$folder/LegacyWidgetTooltips.java")] = template("LegacyWidgetTooltips").replace("@PACKAGE@", pkg)
            .replace("@ACCESSOR@", "${mixins.packageName(project)}.LegacyWidgetTooltipAccessor")
        return result
    }
}
