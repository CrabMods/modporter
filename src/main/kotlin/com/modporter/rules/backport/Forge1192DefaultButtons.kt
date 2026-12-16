package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Backport the default builder only. A constructor in place of the chain
 * would evaluate the coordinates before the label and action. Instead a
 * private bridge accepts the original expressions in source order. Loading
 * the target's nonconstant NO_TOOLTIP field also preserves active use of
 * Button between the two argument lists, exactly at the old factory call.
 */
internal object Forge1192DefaultButtons : Pass {
    override val name = "Forge 1.19.2 default bounded buttons"
    override val order = 107
    private const val ID = "forge1192-default-bounded-buttons"
    override val registeredRuleIds = setOf(ID)

    private const val BUTTON = "net.minecraft.client.gui.components.Button"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val CONTAINER = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val BRIDGE = "modporter\$boundedButton"

    private const val BINDING = "Cannot establish the native Button, Component or screen owner"
    private const val HOST = "A plain top-level class or a directly typed container screen is required"
    private const val CHAIN = "Only the native builder, bounds and default build sequence is proven"
    private const val TOKEN = "Cannot keep the button argument and punctuation spans intact"
    private const val NAME = "The generated button bridge name is not available"
    private const val OWNER = "A project declaration or mixin can override the native button contract"
    private const val GRAPH = "A complete Java graph is required for a default button bridge"
    private const val LINKAGE = "A static import or method reference needs a separate Button linkage proof"

    private val reserved = setOf("Button", "Component", "AbstractContainerScreen")
    private val owners = setOf(
        BUTTON, COMPONENT, CONTAINER, SCREEN, "$BUTTON\$Builder", "$BUTTON\$OnPress", "$BUTTON\$OnTooltip",
        "net.minecraft.client.gui.components.AbstractButton", "net.minecraft.client.gui.components.AbstractWidget"
    )

    private fun bridge(nl: String): String = nl +
        "    private static Button $BRIDGE(Component label, Button.OnPress press," + nl +
        "            Button.OnTooltip tooltip, int x, int y, int width, int height) {" + nl +
        "        return new Button(x, y, width, height, label, press, tooltip);" + nl +
        "    }" + nl

    private data class Edit(val start: Int, val change: Change)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun spelling(expr: Expression): String? = when (expr) {
        is NameExpr -> expr.nameAsString
        is FieldAccessExpr -> spelling(expr.scope)?.let { it + "." + expr.nameAsString }
        is TypeExpr -> expr.type.asString()
        else -> null
    }

    private fun explicit(unit: CompilationUnit, owner: String): Boolean {
        val simple = owner.substringAfterLast('.')
        val named = unit.imports.filter { !it.isAsterisk && it.name.identifier == simple }
        return named.size == 1 && !named[0].isStatic && named[0].nameAsString == owner
    }

    private fun candidate(unit: CompilationUnit, receiver: String?): Boolean =
        receiver == BUTTON || receiver == "Button" && unit.imports.any {
            !it.isStatic && (it.nameAsString == BUTTON ||
                it.isAsterisk && it.nameAsString == BUTTON.substringBeforeLast('.'))
        }

    private fun clear(unit: CompilationUnit): Boolean =
        explicit(unit, BUTTON) && explicit(unit, COMPONENT) && unit.imports.none { it.isStatic } &&
            unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in reserved } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString in reserved } &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in reserved } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString in reserved } &&
            unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in reserved }

    // Direct Screen subclasses belong to the existing screen passes. Do not
    // issue independent edits from the original while those passes are planning.
    private fun legacyScreen(unit: CompilationUnit): Boolean {
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val base = top.extendedTypes.singleOrNull() ?: return false
        return base.nameWithScope == SCREEN ||
            base.nameWithScope == "Screen" && explicit(unit, SCREEN)
    }

    private fun host(unit: CompilationUnit, call: MethodCallExpr): ClassOrInterfaceDeclaration? {
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (top.isInterface || top.implementedTypes.isNotEmpty() || top.typeParameters.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        if (top.extendedTypes.isNotEmpty()) {
            val base = top.extendedTypes.singleOrNull() ?: return null
            if (base.nameWithScope != "AbstractContainerScreen" || !explicit(unit, CONTAINER)) return null
        }
        var part: Node = call
        while (true) {
            val parent = part.parentNode.orElse(null) ?: return null
            if (parent === top) return top.takeIf { part is MethodDeclaration }
            if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent ||
                parent is TypeDeclaration<*> || parent is AnnotationExpr) return null
            part = parent
        }
    }

    private fun next(call: MethodCallExpr, step: String, arity: Int): MethodCallExpr? {
        val parent = call.parentNode.orElse(null) as? MethodCallExpr ?: return null
        return parent.takeIf {
            it.scope.orElse(null) === call && it.nameAsString == step && !it.typeArguments.isPresent &&
                it.arguments.size == arity
        }
    }

    private fun lower(factory: MethodCallExpr, bounds: MethodCallExpr, build: MethodCallExpr): Pair<String, String>? {
        val head = factory.tokenRange.orElse(null)?.toString() ?: return null
        val middle = bounds.tokenRange.orElse(null)?.toString() ?: return null
        val chain = build.tokenRange.orElse(null)?.toString() ?: return null
        if (!head.startsWith("Button.builder(") || !head.endsWith(")") ||
            !middle.startsWith(head) || !middle.endsWith(")") || chain != "$middle.build()") return null
        val tail = middle.substring(head.length)
        val gap = tail.takeWhile { it == ' ' || it == '\t' || it == '\n' || it == '\r' }
        if (!tail.startsWith(".bounds(", gap.length)) return null
        val leading = head.substring("Button.builder(".length, head.length - 1)
        val axes = tail.substring(gap.length + ".bounds(".length, tail.length - 1)
        return chain to ("$BRIDGE($leading, Button.NO_TOOLTIP," + gap.ifEmpty { " " } + axes + ")")
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { "Button" in it && "builder" in it }
        if (candidates.isEmpty()) return none
        fun refuse(path: Path, line: Int, why: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, line, why)))
        fun first(why: String): PassResult {
            val (file, text) = candidates.entries.first()
            return refuse(file, text.lineSequence().indexOfFirst { "builder" in it } + 1, why)
        }

        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java ?: return first(GRAPH)
        val main = root.resolve("src/main/java")
        if (graph.filterKeys { it.startsWith(main) } != input) return first(GRAPH)

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val after = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        for ((file, text) in candidates) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return first(GRAPH)
            val unit = parsed.result.get()
            if (legacyScreen(unit)) continue
            for (imp in unit.imports) {
                if (imp.isStatic && (imp.isAsterisk && imp.nameAsString == BUTTON ||
                        imp.nameAsString == "$BUTTON.builder"))
                    return refuse(file, imp.begin.get().line, LINKAGE)
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier == "builder" && candidate(unit, spelling(ref.scope)))
                    return refuse(file, ref.begin.get().line, LINKAGE)
            }
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val edits = mutableListOf<Edit>()
            var end = -1
            var endLine = -1
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "builder") continue
                val value = call.scope.orElse(null) ?: continue
                val owner = spelling(value) ?: continue
                if (!candidate(unit, owner)) continue
                val at = value.begin.orElse(null) ?: return first(TOKEN)
                val line = at.line
                if (owner != "Button" || !clear(unit)) return refuse(file, line, BINDING)
                val type = host(unit, call) ?: return refuse(file, line, HOST)
                if (call.typeArguments.isPresent || call.arguments.size != 2) return refuse(file, line, CHAIN)
                val bounds = next(call, "bounds", 4) ?: return refuse(file, line, CHAIN)
                val build = next(bounds, "build", 0) ?: return refuse(file, line, CHAIN)
                if (BRIDGE in text) return refuse(file, line, NAME)
                if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return refuse(file, line, TOKEN)
                val (before, replacement) = lower(call, bounds, build) ?: return refuse(file, line, TOKEN)
                val start = starts.getOrNull(line - 1)?.plus(at.column - 1) ?: return first(TOKEN)
                if (!text.startsWith(before, start)) return refuse(file, line, TOKEN)
                val brace = type.end.orElse(null) ?: return first(TOKEN)
                end = starts.getOrNull(brace.line - 1)?.plus(brace.column - 1) ?: return first(TOKEN)
                endLine = brace.line
                if (text.getOrNull(end) != '}' || end < start + before.length) return first(TOKEN)
                edits += Edit(start, Change(file, line, "Preserve button arguments and initialization order",
                    before, replacement, Confidence.HIGH, ID))
            }
            if (edits.isEmpty()) continue
            edits += Edit(end, Change(file, endLine, "Supply the native default button bridge",
                "}", bridge(if ("\r\n" in text) "\r\n" else "\n") + "}", Confidence.HIGH, ID))
            var rendered = text
            var nextStart = text.length
            for ((offset, edit) in edits.sortedByDescending { it.start }) {
                if (offset + edit.before.length > nextStart || !rendered.startsWith(edit.before, offset))
                    return refuse(file, edit.line, TOKEN)
                rendered = rendered.replaceRange(offset, offset + edit.before.length, edit.after)
                nextStart = offset
            }
            if (!parser.parse(rendered).isSuccessful) return first(TOKEN)
            after[file] = rendered
            changes += edits.map { it.change }
        }
        if (changes.isEmpty()) return none
        for (text in graph.values) {
            if ("Mixin" !in text) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return first(GRAPH)
            if (parsed.result.get().findAll(AnnotationExpr::class.java).any { annotation ->
                    annotation.name.identifier == "Mixin" &&
                        owners.any { it.substringAfterLast('.') in annotation.toString() }
                }) return refuse(changes.first().file, changes.first().line, OWNER)
        }
        if (Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return refuse(changes.first().file, changes.first().line, OWNER)
        if (write) {
            val published = if (nested == null) Forge1192JavaSources.publishMainWithPeers(root, graph, after)
                else Forge1192JavaSources.publishCoordinates(root, nested, after)
            if (!published) return first(GRAPH)
        }
        return PassResult(name, changes)
    }
}
