package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.NestingKind
import javax.lang.model.element.TypeElement

/** A mod lifecycle marker is not the Forge gameplay bus, an Event superclass, or a listener. */
internal class Forge1165ModBusEventPass(marker: Path) : Forge1165FmlOwnerPass(
    marker, profile, 2, "Forge typed mod bus markers",
    "Require a direct public final Event with a public zero-argument constructor and only the native mod bus marker",
    "Retain the stock mod bus marker on a closed Event declaration without moving registration or dispatch",
) {
    override fun openInputs(source: List<Path>, target: List<Path>) =
        Forge1165TranslatableConstructorPass.openNativeModBusComponents(source[0], target[0], source[1], target[1])

    override fun binder(
        task: JavacTask, trees: Trees, old: Boolean, execution: RuleExecution, ruleId: String,
    ): (Snapshot, CompilationUnitTree) -> Row {
        val owner = if (old) oldOwner else targetOwner
        val marker = requireNotNull(task.elements.getTypeElement(owner))
        val event = requireNotNull(task.elements.getTypeElement(eventOwner))
        fun publicZeroArg(type: TypeElement) = type.enclosedElements.filterIsInstance<ExecutableElement>().any {
            it.kind == ElementKind.CONSTRUCTOR && it.parameters.isEmpty() && Modifier.PUBLIC in it.modifiers
        }
        require(trees.getPath(marker) == null && trees.getPath(event) == null &&
            marker.kind == ElementKind.INTERFACE && Modifier.PUBLIC in marker.modifiers &&
            marker.interfaces.isEmpty() && marker.enclosedElements.isEmpty() && marker.typeParameters.isEmpty() &&
            event.kind == ElementKind.CLASS && Modifier.PUBLIC in event.modifiers && publicZeroArg(event)) {
            "Expected stock FML marker and EventBus Event; authored native shadows cannot establish either role"
        }

        return { input, unit ->
            val hitList = mutableListOf<Hit>()
            val imports = mutableListOf<Edit>()
            val pos = trees.sourcePositions
            val references = mutableListOf<TreePath>()
            val permitted = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree, Boolean>())
            val pkg = unit.packageName?.toString().orEmpty()
            var blocked = pkg == "net.minecraftforge" || pkg.startsWith("net.minecraftforge.")
            fun span(tree: Tree): IntRange? {
                val start = pos.getStartPosition(unit, tree)
                val end = pos.getEndPosition(unit, tree)
                return if (start < 0 || end <= start || end > input.text.length) null else start.toInt() until end.toInt()
            }
            fun mark(tree: Tree) = execution.match(ruleId, input.file,
                unit.lineMap.getLineNumber(pos.getStartPosition(unit, tree).coerceAtLeast(0)).toInt())
            fun refuse(tree: Tree) {
                blocked = true
                hitList.add(Hit(mark(tree), null, emptyList()))
            }

            object : TreePathScanner<Unit, Unit>() {
                override fun visitImport(tree: ImportTree, x: Unit) {
                    val key = tree.qualifiedIdentifier.toString()
                    if (key == owner || key.startsWith("$owner.") || key == owner.substringBeforeLast('.') + ".*") {
                        val source = span(tree)
                        if (tree.isStatic || key != owner || source == null ||
                            !input.text.substring(source).matches(Regex("import[ \\t]+" + Regex.escape(owner) + "[ \\t]*;"))) {
                            refuse(tree)
                        } else if (old) imports.add(Edit(source.first, source.last + 1, ""))
                    }
                }

                override fun visitClass(tree: ClassTree, x: Unit) {
                    val type = trees.getElement(currentPath) as? TypeElement
                    for (role in tree.implementsClause) {
                        if (trees.getElement(TreePath(currentPath, role)) != marker) continue
                        permitted.add(role)
                        val base = tree.extendsClause
                        val source = span(role)
                        if (source == null || input.text.substring(source) !in setOf(owner, marker.simpleName.toString()) ||
                            type == null || type.kind != ElementKind.CLASS || type.nestingKind != NestingKind.TOP_LEVEL ||
                            !type.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.FINAL)) || type.typeParameters.isNotEmpty() ||
                            type.annotationMirrors.isNotEmpty() || type.interfaces.size != 1 ||
                            !task.types.isSameType(type.interfaces.single(), marker.asType()) ||
                            base == null || trees.getElement(TreePath(currentPath, base)) != event ||
                            !task.types.isSameType(type.superclass, event.asType()) || !publicZeroArg(type) ||
                            type.enclosedElements.any { it.kind == ElementKind.METHOD } ||
                            tree.members.any { it is BlockTree || it is ClassTree }) {
                            refuse(role)
                        } else {
                            val edits = if (old) listOf(Edit(source.first, source.last + 1, targetOwner)) else emptyList()
                            hitList.add(Hit(mark(role), task.elements.getBinaryName(type).toString(), edits))
                        }
                    }
                    super.visitClass(tree, x)
                }

                override fun visitLiteral(tree: LiteralTree, x: Unit) {
                    if (tree.value == oldOwner || tree.value == targetOwner) refuse(tree)
                    super.visitLiteral(tree, x)
                }
                override fun visitIdentifier(tree: IdentifierTree, x: Unit) {
                    references.add(currentPath)
                    super.visitIdentifier(tree, x)
                }
                override fun visitMemberSelect(tree: MemberSelectTree, x: Unit) {
                    references.add(currentPath)
                    super.visitMemberSelect(tree, x)
                }
            }.scan(unit, Unit)
            for (path in references) {
                if (trees.getElement(path) == marker && path.leaf !in permitted) refuse(path.leaf)
            }
            Row(hitList, imports, blocked)
        }
    }

    companion object {
        const val profile = "forge-native-java-mod-bus-marker-v1"
        private const val oldOwner = "net.minecraftforge.fml.event.lifecycle.IModBusEvent"
        private const val targetOwner = "net.minecraftforge.fml.event.IModBusEvent"
        private const val eventOwner = "net.minecraftforge.eventbus.api.Event"
    }
}
