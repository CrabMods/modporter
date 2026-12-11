package com.modporter.rules.forge189to1122

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.tree.VariableTree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

internal class ForgeTypedArmorInventoryIndexPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, TypedRegistryFieldSchema(armor, "", emptyList()), profile,
        targetPin, explicitPlanner = ForgeTypedArmorInventoryIndex::prepare,
        explicitDescription = "Preserve the legacy head-first armor bytecode slot index" to
            "The exact stock armor field is evaluated once, and non-armor target enum slots are explicitly rejected.") {
    override val name = "Forge compiler-bound legacy armor inventory index (opt-in)"

    companion object {
        const val profile = "forge1122-typed-armor-inventory-index-v1"
        private const val targetPin = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private const val armor = "net.minecraft.item.ItemArmor"
    }
}

internal object ForgeTypedArmorInventoryIndex {
    private const val armor = "net.minecraft.item.ItemArmor"
    private const val field = "armorType"
    private const val slot = "net.minecraft.inventory.EntityEquipmentSlot"
    private const val function = "java.util.function.ToIntFunction"
    internal data class Site(val start: Int, val end: Int, val line: Int, val operator: Int? = null)

    fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>, oldSdk: Path,
        targetSdk: Path, writing: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact armor index profile" }
        val selection = try {
            planner.analyze(sources,listOf(oldSdk),"old") { scopes ->
                scopes.associate { scope -> scope.file to oldSites(scope, sources.getValue(scope.file)) }
            }.filterValues { it.isNotEmpty() }
        } catch (old: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources,listOf(targetSdk),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw old }
            return emptyList()
        }
        if (selection.isEmpty()) return emptyList()
        require(!writing || selection.size == 1) { "Armor index writes at most one edited Java unit" }
        val staged = sources.toMutableMap()
        val expected = mutableMapOf<Path,Map<Int,Site>>()
        val prepared = selection.map { (file,sites) ->
            val original = sources.getValue(file)
            val prefix = prefix(original)
            val suffix = ")"
            val sorted = sites.sortedBy(Site::start)
            require(sorted.zipWithNext().none { (a,b) -> a.end > b.start }) { "Nested armor index reads are outside the exact scope" }
            val changed = StringBuilder(original).apply {
                sorted.asReversed().forEach { site -> insert(site.end,suffix); insert(site.start,prefix) }
            }.toString()
            staged[file]=changed
            expected[file]=sorted.mapIndexed { i, site -> site.start+prefix.length+i*(prefix.length+suffix.length) to site }.toMap()
            ForgeTypedRegistryFieldPlanner.Prepared(file,changed,sorted.map(Site::line))
        }
        planner.analyze(staged,listOf(targetSdk),"target") { scopes ->
            scopes.forEach { scope -> expected[scope.file]?.let { verify(scope,it) } }
        }
        return prepared
    }

    internal fun prefix(text:String, portableEnumOwner:Boolean = false):String {
        val parameter = generateSequence(0) { it+1 }.map { "modporterArmorSlot$it" }
                .first { !text.contains(it) }
        val armorKind=if (portableEnumOwner) "$slot.HEAD.getSlotType()" else "$slot.Type.ARMOR"
        return "(($function<$slot>) $parameter -> { " +
                "if ($parameter.getSlotType() != $armorKind) " +
                "throw new java.lang.IllegalArgumentException(\"legacy armor index requires an armor slot\"); " +
                "return 3 - $parameter.getIndex(); }).applyAsInt("
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.native(element: Element?, name: String): Boolean =
        element is TypeElement && element.qualifiedName.contentEquals(name) && trees.getPath(element) == null

    private fun ForgeTypedRegistryFieldPlanner.Scope.armorField(element: Element?, target: Boolean): Boolean {
        val variable=element as? VariableElement ?: return false
        return variable.kind==ElementKind.FIELD && variable.simpleName.contentEquals(field) &&
            variable.modifiers==setOf(Modifier.PUBLIC,Modifier.FINAL) && native(variable.enclosingElement,armor) &&
            if (target) native((variable.asType() as? DeclaredType)?.asElement(),slot)
            else variable.asType().kind==TypeKind.INT
    }

    internal fun oldSites(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String): List<Site> = with(scope) {
        val out=mutableListOf<Site>()
        fun at(node: Tree)=trees.sourcePositions.getStartPosition(unit,node).toInt()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(node: IdentifierTree,u: Unit?) {
                if (armorField(trees.getElement(currentPath),false))
                    throw ForgeTypedRegistryFieldPlanner.HeldField(file,unit.lineMap.getLineNumber(at(node).toLong()).toInt(),
                        "Bare inherited armor index needs an explicit stock receiver")
                super.visitIdentifier(node,u)
            }
            override fun visitMemberSelect(node: MemberSelectTree,u: Unit?) {
                if (armorField(trees.getElement(currentPath),false)) {
                    val start=at(node)
                    val end=trees.sourcePositions.getEndPosition(unit,node).toInt()
                    require(start>=0 && end in (start+1)..text.length && text.substring(start,end).endsWith(".$field")) {
                        "No exact unchanged armor field span"
                    }
                    val recv=TreePath(currentPath,node.expression)
                    require(trees.getElement(recv) !is TypeElement) { "Armor index requires an evaluated stock instance field" }
                    val line = unit.lineMap.getLineNumber(start.toLong()).toInt()
                    var value = currentPath
                    while (value.parentPath?.leaf is ParenthesizedTree) value = value.parentPath
                    val enclosing = value.parentPath
                    val expression = enclosing?.leaf
                    val inScope = when (expression) {
                        is VariableTree -> expression.initializer === value.leaf &&
                            (trees.getElement(enclosing) as? VariableElement)?.asType()?.kind == TypeKind.INT
                        is BinaryTree -> {
                            val other = if (expression.leftOperand === value.leaf) expression.rightOperand
                                else if (expression.rightOperand === value.leaf) expression.leftOperand else null
                            expression.kind == Tree.Kind.PLUS && other != null &&
                                trees.getTypeMirror(TreePath(enclosing, other)).kind == TypeKind.INT &&
                                trees.getTypeMirror(enclosing).kind == TypeKind.INT
                        }
                        else -> false
                    }
                    if (!inScope) throw ForgeTypedRegistryFieldPlanner.HeldField(file,line,
                        "Legacy armor index is only checked in an int initializer or native int addition")
                    val operator=(expression as? BinaryTree)?.let { binary ->
                        val leftEnd=trees.sourcePositions.getEndPosition(unit,binary.leftOperand).toInt()
                        val rightStart=trees.sourcePositions.getStartPosition(unit,binary.rightOperand).toInt()
                        if (leftEnd in 0 until rightStart && rightStart <= text.length &&
                            text.substring(leftEnd,rightStart).trim() == "+")
                            leftEnd+text.substring(leftEnd,rightStart).indexOf('+') else null
                    }
                    out.add(Site(start,end,line,operator))
                }
                super.visitMemberSelect(node,u)
            }
        }.scan(unit,null)
        out
    }

    internal fun verify(scope: ForgeTypedRegistryFieldPlanner.Scope, expected: Map<Int,Site>)=with(scope) {
        val seen=mutableSetOf<Int>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMemberSelect(node: MemberSelectTree,u: Unit?) {
                val pos=trees.sourcePositions.getStartPosition(unit,node).toInt()
                val site=expected[pos]
                if (site!=null && node.identifier.contentEquals(field)) {
                    val parent=currentPath.parentPath
                    val call=parent?.leaf as? MethodInvocationTree
                    val method=parent?.let { trees.getElement(it) } as? ExecutableElement
                    val exact=armorField(trees.getElement(currentPath),true) && call?.arguments?.singleOrNull()===node &&
                        method?.simpleName?.contentEquals("applyAsInt")==true && native(method.enclosingElement,function) &&
                        method.returnType.kind==TypeKind.INT
                    if (!exact) throw ForgeTypedRegistryFieldPlanner.HeldField(file,site.line,
                        "The staged target did not preserve the stock armor owner and one exact int consumer")
                    seen.add(pos)
                }
                super.visitMemberSelect(node,u)
            }
        }.scan(unit,null)
        require(seen==expected.keys) { "Missing exact staged native armor index field" }
    }
}
