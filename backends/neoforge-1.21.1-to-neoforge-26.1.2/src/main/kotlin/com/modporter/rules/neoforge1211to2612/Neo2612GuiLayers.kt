package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * HUD layers: 1.21.1 `LayeredDraw.Layer` (client/gui/LayeredDraw.java:42-43, `render(GuiGraphics, DeltaTracker)`) became
 * NeoForge 26.1.2 `net.neoforged.neoforge.client.gui.GuiLayer` (GuiLayer.java:12-13, `render(GuiGraphicsExtractor,
 * DeltaTracker)`); vanilla 26.1.2 has no LayeredDraw. Both versions register a layer through RegisterGuiLayersEvent with
 * the same ordering contract (RegisterGuiLayersEvent.java:47-144 in both), and GuiLayerManager calls `render` once per
 * frame between RenderGuiLayerEvent.Pre and .Post (1.21.1 GuiLayerManager.java:64-77, NeoForge 26.1.2
 * GuiLayerManager.java:73-80); the GuiGraphics parameter is the renamed GuiGraphicsExtractor. A project reference to the
 * layer type is therefore renamed to GuiLayer, its 1.21.1 import with it.
 *
 * Platform (every HUD layer, vanilla ones included): 1.21.1 GuiLayerManager translated the GUI pose 200 in z after each
 * layer (`Z_SEPARATION`, GuiLayerManager.java:31, :73) so a later layer covered an earlier one by depth; 26.1.2 draws
 * every layer at the same 2D pose and its GUI renderer stacks an element above every earlier element it intersects
 * (GuiRenderState.java:97-140, drawn node by node bottom-up, GuiRenderState.java:238-258, with no depth test:
 * RenderPipelines.java:132-137). A layer that relied on its own z values inside its body takes the GUI pose contract
 * ([Neo2612GuiPose]); `LayeredDraw` itself (its list, `add`, `render`, `Z_SEPARATION`) has no 26.1.2 counterpart and
 * fails closed, as do type uses the lexical printer cannot rewrite (wildcard bounds, creations, method references,
 * class literals, instanceof).
 */
internal class Neo2612GuiLayers(private val types: TypeSolver, private val fileOf: (CompilationUnit) -> String) {
    companion object {
        const val LAYERED_DRAW = "net.minecraft.client.gui.LayeredDraw"
        const val LAYER = "net.minecraft.client.gui.LayeredDraw.Layer"
        const val GUI_LAYER = "net.neoforged.neoforge.client.gui.GuiLayer"
        const val REGISTER_EVENT = "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent"
        private val REGISTRATIONS = setOf("registerBelowAll", "registerBelow", "registerAbove", "registerAboveAll", "replaceLayer", "wrapLayer")
        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(LAYERED_DRAW, REGISTER_EVENT)
    }

    val notes = mutableListOf<ReportNote>()

    private fun line(node: Node) = node.range.map { it.begin.line }.orElse(0)

    private fun qualified(type: ClassOrInterfaceType): String? = runCatching {
        val resolved = type.resolve()
        if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else null
    }.getOrNull()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val file = fileOf(unit)
        val failures = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        registrations(unit, file)
        val candidates = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "Layer" || it.nameAsString == "LayeredDraw" }
        val qualifiedReads = unit.findAll(FieldAccessExpr::class.java).filter { it.toString() == LAYERED_DRAW }
        val mentions = unit.imports.any { it.nameAsString == LAYERED_DRAW || it.nameAsString.startsWith("$LAYERED_DRAW.") } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "LayeredDraw" } || candidates.isNotEmpty() || qualifiedReads.isNotEmpty()
        if (!mentions) return actions
        val layers = mutableListOf<ClassOrInterfaceType>()
        for (type in candidates) {
            val name = qualified(type)
            if (name == null) {
                // An unresolved simple `Layer` is another type; an unresolved LayeredDraw cannot be classified.
                if (type.nameAsString == "LayeredDraw") failures += "`$type` at $file:${line(type)} does not resolve; whether it is the 1.21.1 LayeredDraw is unproven"
                continue
            }
            when (name) {
                LAYER -> layers += type
                LAYERED_DRAW -> {
                    val member = type.parentNode.orElse(null) as? ClassOrInterfaceType
                    if (member == null || member.scope.orElse(null) !== type || qualified(member) != LAYER) {
                        failures += "`$type` at $file:${line(type)} uses 1.21.1 LayeredDraw itself (its layer list, add, render and Z_SEPARATION), which 26.1.2 removed without a counterpart"
                    }
                }
            }
        }
        for (name in unit.findAll(NameExpr::class.java).filter { it.nameAsString == "LayeredDraw" }) {
            val context = JavaParserFactory.getContext(name, types)
            if (context.solveSymbol(name.nameAsString).isSolved) continue
            val solved = context.solveType(name.nameAsString)
            if (solved.isSolved && solved.correspondingDeclaration.qualifiedName == LAYERED_DRAW) {
                failures += "`${name.parentNode.orElse(name)}` at $file:${line(name)} reads a member of 1.21.1 LayeredDraw, which 26.1.2 removed without a counterpart"
            }
        }
        for (access in qualifiedReads) {
            failures += "`${access.parentNode.orElse(access)}` at $file:${line(access)} reads a member of 1.21.1 LayeredDraw, which 26.1.2 removed without a counterpart"
        }
        val imports = unit.imports.filter { it.nameAsString == LAYERED_DRAW || it.nameAsString.startsWith("$LAYERED_DRAW.") }
        for (imported in imports) {
            if (imported.isStatic || imported.isAsterisk || imported.nameAsString !in setOf(LAYERED_DRAW, LAYER)) {
                failures += "`${imported.toString().trim()}` imports members of 1.21.1 LayeredDraw, which 26.1.2 removed without a counterpart"
            }
        }
        for (type in layers) {
            val parent = type.parentNode.orElse(null)
            val refusal = when {
                type.findAncestor(WildcardType::class.java).isPresent -> "a wildcard bound"
                type.findAncestor(ObjectCreationExpr::class.java).map { creation -> creation.type.findAll(ClassOrInterfaceType::class.java).any { it === type } }.orElse(false) -> "a class instance creation"
                parent is TypeExpr || type.findAncestor(MethodReferenceExpr::class.java).isPresent -> "a method reference"
                type.findAncestor(ClassExpr::class.java).isPresent -> "a class literal"
                type.findAncestor(InstanceOfExpr::class.java).isPresent || type.findAncestor(TypePatternExpr::class.java).isPresent -> "an instanceof test"
                else -> null
            }
            if (refusal != null) failures += "1.21.1 LayeredDraw.Layer in $refusal at $file:${line(type)} needs its own GuiLayer transport"
        }
        require(failures.isEmpty()) { failures.joinToString("; ") }
        if (layers.isEmpty()) return actions
        // The 26.1.2 simple name is usable when nothing else in the unit already names a GuiLayer.
        val simpleFree = unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "GuiLayer" && it.nameAsString != GUI_LAYER } &&
            unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == "GuiLayer" } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString == "GuiLayer" }
        val importedAlready = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == GUI_LAYER }
        val explicit = imports.filter { !it.isStatic && !it.isAsterisk }
        val simple = simpleFree && (importedAlready || explicit.isNotEmpty())
        val target = if (simple) "GuiLayer" else GUI_LAYER
        // A declarator type may be a lexical phantom shared by its field: replace the declarator's whole type.
        val projections = IdentityHashMap<VariableDeclarator, MutableList<ClassOrInterfaceType>>()
        val direct = mutableListOf<ClassOrInterfaceType>()
        for (type in layers) {
            val variable = type.findAncestor(VariableDeclarator::class.java).orElse(null)
                ?.takeIf { owner -> owner.type.findAll(ClassOrInterfaceType::class.java).any { it === type } }
            if (variable != null) projections.getOrPut(variable) { mutableListOf() } += type else direct += type
        }
        for ((variable, nodes) in projections) actions += {
            val copy = variable.type.clone()
            val originals = variable.type.findAll(ClassOrInterfaceType::class.java)
            val clones = copy.findAll(ClassOrInterfaceType::class.java)
            check(originals.size == clones.size) { "GUI layer type copy differs from its declarator: $variable" }
            val replaced = if (nodes.any { it === variable.type }) StaticJavaParser.parseClassOrInterfaceType(target) as Type else {
                for (node in nodes) {
                    val index = originals.indexOfFirst { it === node }
                    check(index >= 0) { "GUI layer type left its declarator: $variable" }
                    check(clones[index].replace(StaticJavaParser.parseClassOrInterfaceType(target))) { "GUI layer type cannot be replaced: $node" }
                }
                StaticJavaParser.parseType(copy.toString())
            }
            variable.setType(replaced)
        }
        for (type in direct) actions += {
            check(type.replace(StaticJavaParser.parseClassOrInterfaceType(target))) { "GUI layer type cannot be replaced: $type" }
        }
        // The 1.21.1 import named only the replaced layer type; it now names GuiLayer (once) or goes.
        var renamed = importedAlready
        for (imported in explicit) actions += {
            if (simple && !renamed) { imported.setName(GUI_LAYER); renamed = true } else imported.remove()
        }
        notes += ReportNote("GUI layers", "`$file`: 1.21.1 LayeredDraw.Layer (${layers.size} reference(s), lines ${layers.map(::line).distinct().joinToString()}) " +
            "is NeoForge 26.1.2 GuiLayer: the same render(graphics, deltaTracker) contract, RegisterGuiLayersEvent ordering and RenderGuiLayerEvent " +
            "Pre/Post (1.21.1 GuiLayerManager.java:64-77, 26.1.2 GuiLayerManager.java:73-80)")
        return actions
    }

    /** RegisterGuiLayersEvent registrations: their layers stack by the 26.1.2 GUI renderer, a platform-wide change. */
    private fun registrations(unit: CompilationUnit, file: String) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in REGISTRATIONS) continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner != REGISTER_EVENT) continue
            notes += ReportNote("GUI layers", "`$file:${line(call)}` ${call.nameAsString}: platform: 1.21.1 GuiLayerManager drew each layer 200 above the " +
                "previous one in z (Z_SEPARATION, GuiLayerManager.java:31, :73) so a later layer covered an earlier one by depth; 26.1.2 draws every " +
                "layer at the same 2D pose and its GUI renderer stacks an element above every earlier element it intersects (GuiRenderState.java:97-140, " +
                "no GUI depth test, RenderPipelines.java:132-137). Every HUD layer, vanilla ones included, follows the 26.1.2 stacking")
        }
    }
}
