package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.*
import java.nio.file.Path

/** Only an ordinary Forge HUD callback with an unescaped graphics parameter.
 * GuiComponent.drawString adds a shadow. Font.draw creates another batch.
 * Neither preserves the String overload's flush and depth-state protocol. */
internal object Forge1192OverlayText : Pass {
    override val name = "Forge 1.19.2 batched overlay text"
    override val order = 48
    private const val ID = "forge1192-hud-batched-string"
    override val registeredRuleIds = setOf(ID)
    private const val GAME = "net.minecraft.client.Minecraft"
    private const val GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val FONT = "net.minecraft.client.gui.Font"
    private const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
    private const val OVERLAY = "net.minecraftforge.client.gui.overlay.IGuiOverlay"
    private const val GUI = "net.minecraftforge.client.gui.overlay.ForgeGui"
    private const val ANCHOR = "net.minecraftforge.client.gui.overlay.VanillaGuiOverlay"
    private const val EVENT = "net.minecraftforge.client.event.RegisterGuiOverlaysEvent"
    private const val DIST = "net.minecraftforge.api.distmarker.Dist"
    private const val ONLY = "net.minecraftforge.api.distmarker.OnlyIn"
    private const val MOD = "net.minecraftforge.fml.common.Mod"
    private const val SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val HELPER = "ModPortHudText"
    private val anchors = setOf(
        "AIR_LEVEL", "ARMOR_LEVEL", "BOSS_EVENT_PROGRESS", "CHAT_PANEL", "CROSSHAIR", "DEBUG_TEXT",
        "EXPERIENCE_BAR", "FOOD_LEVEL", "FPS_GRAPH", "FROSTBITE", "HELMET", "HOTBAR", "ITEM_NAME",
        "JUMP_BAR", "MOUNT_HEALTH", "PLAYER_HEALTH", "PLAYER_LIST", "PORTAL", "POTION_ICONS",
        "RECORD_OVERLAY", "SCOREBOARD", "SLEEP_FADE", "SPYGLASS", "SUBTITLES", "TITLE_TEXT", "VIGNETTE",
    ).map { "VanillaGuiOverlay.$it.id()" }.toSet()
    private val imports = setOf(GAME, GRAPHICS, FONT, OVERLAY, GUI, DIST, ONLY)
    private val hooks = setOf(ANCHOR, EVENT, MOD, SUBSCRIBE, DIST)
    private val owners = imports + hooks + setOf(POSE, "java.lang.String", "java.lang.Override",
        "net.minecraft.client.renderer.RenderBuffers", "net.minecraft.client.renderer.MultiBufferSource",
        "com.mojang.blaze3d.systems.RenderSystem", "net.minecraftforge.client.gui.overlay.GuiOverlayManager")
    private val sensitive = owners.map { it.substringAfterLast('.') }.toSet() + setOf(HELPER, "net", "com")
    private data class Edits(val type: String, val line: Int, val post: String)

    private fun stop(): Nothing = throw IllegalArgumentException("unverified overlay")
    private fun Node.parent() = parentNode.orElse(null)
    private fun Node.raw() = tokenRange.orElseThrow().toString()
    private fun Expression.name(id: String) = this is NameExpr && nameAsString == id
    private fun Node.uses(id: String) = findAll(SimpleName::class.java).count { it.identifier == id }
    private fun CompilationUnit.pkg() = packageDeclaration.orElse(null)?.nameAsString ?: stop()
    private fun binding(unit: CompilationUnit, required: Set<String>) {
        val seen = unit.imports.associate { it.name.identifier to it.nameAsString }
        require(seen.size == unit.imports.size && unit.imports.none { it.isStatic || it.isAsterisk } &&
            seen.values.containsAll(required) && seen.none { (name, owner) -> name in sensitive && owner !in owners })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in sensitive } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString in sensitive } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString in sensitive })
    }

    private fun Expression.integer(constants: Set<String>): Boolean = when (this) {
        is NameExpr -> nameAsString in constants
        is IntegerLiteralExpr -> true
        is UnaryExpr -> operator == UnaryExpr.Operator.MINUS && expression is IntegerLiteralExpr
        is BinaryExpr -> operator in setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS) &&
            left.integer(constants) && right.integer(constants)
        else -> false
    }

    private fun compile(unit: CompilationUnit, source: String): Edits {
        binding(unit, imports)
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: stop()
        require(type.isPublic && !type.isInterface && type.typeParameters.isEmpty() && type.extendedTypes.isEmpty() &&
            type.implementedTypes.singleOrNull()?.asString() == "IGuiOverlay" && type.constructors.isEmpty() &&
            type.annotations.singleOrNull()?.toString() == "@OnlyIn(Dist.CLIENT)")
        require(unit.imports.none { it.nameAsString == POSE } && unit.uses("PoseStack") == 0 &&
            unit.uses("GuiGraphics") == 1 && unit.uses(HELPER) == 0)
        require(type.findAll(ThisExpr::class.java).isEmpty() && type.findAll(SuperExpr::class.java).isEmpty())
        val method = type.methods.singleOrNull { it.nameAsString == "render" } ?: stop()
        require(method.isPublic && !method.isStatic && method.type.isVoidType && method.typeParameters.isEmpty() &&
            method.annotations.singleOrNull()?.toString() == "@Override" && method.parameters.none { it.isVarArgs } &&
            method.parameters.map { it.typeAsString } == listOf("ForgeGui", "GuiGraphics", "float", "int", "int"))
        val graphics = method.parameters[1]
        val body = method.body.orElse(null) ?: stop()
        require(body.findAll(AssignExpr::class.java).isEmpty() && body.findAll(LambdaExpr::class.java).isEmpty() &&
            body.findAll(MethodReferenceExpr::class.java).isEmpty() &&
            body.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        val constants = type.fields.filter { it.isPrivate && it.isStatic && it.isFinal }
            .flatMap { it.variables }.filter { it.typeAsString == "int" && it.initializer.orElse(null) is IntegerLiteralExpr }
            .map { it.nameAsString }.toSet()
        val variables = linkedMapOf<String, VariableDeclarator>()
        val draws = mutableListOf<MethodCallExpr>()
        for (line in body.statements) {
            if (draws.isEmpty() && line is IfStmt && !line.elseStmt.isPresent) {
                val guard = line.thenStmt
                val exit = if (guard is BlockStmt) guard.statements.singleOrNull() else guard
                require(exit is ReturnStmt && !exit.expression.isPresent)
                continue
            }
            val expression = (line as? ExpressionStmt)?.expression ?: stop()
            if (draws.isEmpty() && expression is VariableDeclarationExpr) {
                val local = expression.variables.singleOrNull() ?: stop()
                require(local.initializer.isPresent && variables.put(local.nameAsString, local) == null)
                continue
            }
            val draw = expression as? MethodCallExpr ?: stop()
            require(draw.nameAsString == "drawString" && draw.scope.orElse(null)?.name(graphics.nameAsString) == true &&
                !draw.typeArguments.isPresent && draw.arguments.size == 6)
            draws += draw
        }
        require(draws.isNotEmpty() && body.uses(graphics.nameAsString) == draws.size)
        val client = variables.values.singleOrNull { it.typeAsString == "Minecraft" } ?: stop()
        val font = variables.values.singleOrNull { it.typeAsString == "Font" } ?: stop()
        val mc = client.nameAsString
        require(client.initializer.get().toString() == "Minecraft.getInstance()" &&
            font.initializer.get().toString() == "$mc.font" &&
            constants.intersect(variables.keys + method.parameters.map { it.nameAsString }).isEmpty())
        val patches = linkedMapOf<Node, String>()
        patches[unit.imports.singleOrNull { it.nameAsString == GRAPHICS }?.name ?: stop()] = POSE
        patches[graphics.type] = "PoseStack"
        for (draw in draws) {
            val arguments = draw.arguments
            val text = (arguments[1] as? NameExpr)?.nameAsString ?: stop()
            require(arguments[0].name(font.nameAsString) && variables[text]?.typeAsString == "String" &&
                (2..4).all { arguments[it].integer(constants) } && arguments[5] is BooleanLiteralExpr)
            require("//" !in draw.raw() && "/*" !in draw.raw())
            val args = arguments.joinToString(", ") { it.raw() }
            patches[draw] = "$HELPER.draw(${graphics.nameAsString}, $mc.renderBuffers().bufferSource(), $args)"
        }
        val lines = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        val edits = patches.map { (node, value) ->
            val range = node.range.orElse(null) ?: stop()
            val start = (lines.getOrNull(range.begin.line - 1) ?: stop()) + range.begin.column - 1
            val end = (lines.getOrNull(range.end.line - 1) ?: stop()) + range.end.column
            require(start in 0 until end && end <= source.length && source.substring(start, end) == node.raw())
            Triple(start, end, value)
        }
        val close = type.end.orElse(null) ?: stop()
        val offset = (lines.getOrNull(close.line - 1) ?: stop()) + close.column - 1
        require(source.getOrNull(offset) == '}')
        var output = source.replaceRange(offset, offset, bridge)
        for ((start, end, replacement) in edits.sortedByDescending { it.first }) {
            require(end <= offset)
            output = output.replaceRange(start, end, replacement)
        }
        return Edits(type.nameAsString, method.begin.orElseThrow().line, output)
    }

    /** One concrete registration. No other source may consume the overlay,
     * replace the HUD family or enter managed batching around the call. */
    private fun registered(parsed: Map<Path, CompilationUnit>, main: Path, overlay: Path, name: String) {
        val owner = parsed.getValue(overlay)
        var listener: ClassOrInterfaceDeclaration? = null
        var listenerUnit: CompilationUnit? = null
        val targets = sensitive + setOf(name, "Gui", "GameRenderer")
        for ((path, unit) in parsed) {
            val creations = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == name }
            require(unit.uses(name) == creations.size + (if (unit === owner) 1 else 0))
            require(unit.uses("IGuiOverlay") == (if (unit === owner) 1 else 0))
            require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in sensitive })
            require(unit.findAll(SimpleName::class.java).none {
                it.identifier in setOf(HELPER, "GuiOverlayManager", "NamedGuiOverlay", "RenderGuiOverlayEvent", "drawManaged")
            })
            require(unit.findAll(MethodCallExpr::class.java).none {
                (it.nameAsString == "render" && it.arguments.size == 5) ||
                    it.nameAsString in setOf("getOverlays", "findOverlay", "overlay")
            })
            require(unit.findAll(MethodReferenceExpr::class.java).none {
                it.identifier in setOf("render", "getOverlays", "findOverlay", "overlay")
            })
            require(unit.findAll(ClassOrInterfaceDeclaration::class.java).none { type ->
                type.extendedTypes.any { it.nameAsString in targets }
            })
            require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent &&
                it.type.nameAsString in targets })
            for (mixin in unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "Mixin" }) {
                val selected = (mixin as? SingleMemberAnnotationExpr)?.memberValue as? ClassExpr ?: stop()
                require(selected.typeAsString.substringAfterLast('.') !in targets)
            }
            if (creations.isEmpty()) continue
            require(listener == null && path.startsWith(main) && unit.pkg() == owner.pkg())
            binding(unit, hooks)
            val create = creations.singleOrNull() ?: stop()
            val call = create.parent() as? MethodCallExpr ?: stop()
            val line = call.parent() as? ExpressionStmt ?: stop()
            val block = line.parent() as? BlockStmt ?: stop()
            val method = block.parent() as? MethodDeclaration ?: stop()
            val host = method.parent() as? ClassOrInterfaceDeclaration ?: stop()
            val param = method.parameters.singleOrNull() ?: stop()
            val key = call.arguments.getOrNull(1) as? StringLiteralExpr ?: stop()
            require(key.value.matches(Regex("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*")) && key.raw() == "\"${key.value}\"")
            require(create.typeAsString == name && create.arguments.isEmpty() && !create.anonymousClassBody.isPresent &&
                !create.scope.isPresent && call.nameAsString == "registerAbove" && !call.typeArguments.isPresent &&
                call.scope.orElse(null)?.name(param.nameAsString) == true && call.arguments.size == 3 &&
                call.arguments[2] === create && call.arguments[0].toString() in anchors &&
                block.statements.firstOrNull() === line && param.typeAsString == "RegisterGuiOverlaysEvent" &&
                !param.isVarArgs && method.annotations.singleOrNull()?.toString() == "@SubscribeEvent" &&
                method.isPublic && method.isStatic && method.type.isVoidType && method.typeParameters.isEmpty())
            require(host.parent() === unit && host.isPublic && host.extendedTypes.isEmpty() && host.implementedTypes.isEmpty() &&
                unit.imports.none { it.name.identifier == name })
            listenerUnit = unit
            listener = host
        }
        val hook = listenerUnit ?: stop()
        val bus = listener?.annotations?.singleOrNull() as? NormalAnnotationExpr ?: stop()
        val members = bus.pairs.associate { it.nameAsString to it.value }
        require(bus.nameAsString == "Mod.EventBusSubscriber" && bus.pairs.size == 3 &&
            members["value"]?.toString() == "Dist.CLIENT" && members["bus"]?.toString() == "Mod.EventBusSubscriber.Bus.MOD")
        val id = members["modid"] ?: stop()
        val (file, entry) = parsed.entries.singleOrNull { (_, unit) ->
            unit.types.any { type -> type.annotations.any { it.nameAsString == "Mod" } }
        } ?: stop()
        require(file.startsWith(main))
        binding(entry, setOf(MOD))
        val root = entry.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: stop()
        val annotation = root.annotations.singleOrNull { it.nameAsString == "Mod" } as? SingleMemberAnnotationExpr ?: stop()
        require(annotation.memberValue.toString() == id.toString())
        when (id) {
            is StringLiteralExpr -> require(id.value.matches(Regex("[a-z][a-z0-9_]{1,63}")))
            is FieldAccessExpr -> {
                val simple = root.nameAsString
                require(id.scope.name(simple) && (entry.pkg() == hook.pkg() ||
                    hook.imports.any { it.nameAsString == "${entry.pkg()}.$simple" }))
                val field = root.getFieldByName(id.nameAsString).orElse(null) ?: stop()
                val literal = field.variables.singleOrNull() ?: stop()
                require(field.isPublic && field.isStatic && field.isFinal && literal.typeAsString == "String" &&
                    literal.initializer.orElse(null) is StringLiteralExpr)
                require(parsed.values.none { unit ->
                    unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simple && it !== root }
                })
            }
            else -> stop()
        }
    }

    private val bridge = """
    static final class ModPortHudText {
        private ModPortHudText() {}
        static int draw(PoseStack pose, net.minecraft.client.renderer.MultiBufferSource.BufferSource batch,
                        Font face, String value, int x, int y, int color, boolean shadow) {
            if (value == null) return 0;
            int width = face.drawInBatch(value, (float)x, (float)y, color, shadow,
                    pose.last().pose(), batch, false, 0, 15728880, face.isBidirectional());
            com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
            batch.endBatch();
            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            return width;
        }
    }
"""

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult {
        val main = root.resolve("src/main/java")
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { "IGuiOverlay" in it && "GuiGraphics" in it && "drawString" in it }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        val file = candidates.keys.first()
        fun hold(reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, file, 1, reason)))
        if (candidates.size != 1) return hold("Require a single batched overlay")
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold("Open HUD source graph")
        if (graph.filterKeys { it.startsWith(main) } != input) return hold("HUD inputs changed")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true).setTabSize(1))
        val parsed = linkedMapOf<Path, CompilationUnit>()
        for ((path, source) in graph) {
            if (source.any(Character::isIdentifierIgnorable)) return hold("Ambiguous HUD identifier")
            val unit = parser.parse(source).takeIf { it.isSuccessful }?.result?.orElse(null)
                ?: return hold("Unresolved HUD peer")
            parsed[path] = unit
        }
        val unit = parsed.getValue(file)
        val source = input.getValue(file)
        val plan = try {
            val edits = compile(unit, source)
            require(file == main.resolve(unit.pkg().replace('.', '/')).resolve("${edits.type}.java"))
            registered(parsed, main, file, edits.type)
            edits
        } catch (_: IllegalArgumentException) {
            return hold("Require direct MOD client registration and a closed String-only batched rendering tail")
        }
        Forge1192NativeOwnerCensus.conflict(root, owners + "${unit.pkg()}.String")?.let { return hold(it) }
        if (!parser.parse(plan.post).isSuccessful) return hold("Invalid batched text postimage")
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, mapOf(file to plan.post)))
            return hold("HUD graph changed before publication")
        return PassResult(name, listOf(Change(file, plan.line,
            "Preserve the overlay pose, String shadow flag, bidi order, native batch and depth transitions",
            source, plan.post, Confidence.HIGH, ID)))
    }
}
