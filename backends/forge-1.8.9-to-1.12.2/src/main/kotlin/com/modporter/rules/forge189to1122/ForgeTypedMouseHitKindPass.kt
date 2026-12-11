package com.modporter.rules.forge189to1122

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.BlockTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.IfTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.InstanceOfTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.ReturnTree
import com.sun.source.tree.Tree
import com.sun.source.tree.VariableTree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.DeclaredType

/** Preserve one original native field snapshot and its closed block-kind or entity predicate. */
internal object ForgeTypedMouseHitKind {
    enum class Predicate { BLOCK, ENTITY, SIDE }
    private const val facing = "net.minecraft.util.EnumFacing"
    private const val entity = "net.minecraft.entity.Entity"
    private val testedEntitySubtypes = setOf("net.minecraft.entity.EntityLivingBase", "net.minecraft.entity.player.EntityPlayerMP")
    private const val client = "net.minecraft.client.Minecraft"
    private const val oldHit = "net.minecraft.util.MovingObjectPosition"
    private const val newHit = "net.minecraft.util.math.RayTraceResult"
    private const val oldKind = "$oldHit.MovingObjectType"
    private const val newKind = "$newHit.Type"
    private data class Edit(val start: Int, val end: Int, val after: String)
    private data class Local(val path: TreePath, val tree: VariableTree, val id: VariableElement)
    private data class Site(val start: Int, val line: Int)
    private data class Plan(val edits: List<Edit>, val sites: List<Site>)

    fun prepare(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>, oldSdk: Path, newSdk: Path, writing: Boolean,
        predicate: Predicate = Predicate.BLOCK
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact mouse-hit profile" }
        val old = try {
            planner.analyze(sources,listOf(oldSdk),"old") { graph ->
                graph.associate { scope -> scope.file to qualify(scope,sources.getValue(scope.file),false,predicate) }
            }.filterValues { it.sites.isNotEmpty() }
        } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources,listOf(newSdk),"target") { } }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            return emptyList()
        }
        if (old.isEmpty()) return emptyList()
        require(!writing || old.size == 1) { "The exact mouse-hit profile writes only one guarded source unit" }
        val staged = sources.toMutableMap()
        val expected = mutableMapOf<Path,Set<Int>>()
        val answers = old.map { (file,plan) ->
            val edits = plan.edits.sortedBy(Edit::start)
            require(edits.zipWithNext().none { (a,b) -> a.end > b.start }) { "Overlapping mouse-hit namespace edits" }
            expected[file] = plan.sites.mapTo(mutableSetOf()) { s ->
                s.start + edits.filter { it.end <= s.start }.sumOf { it.after.length - (it.end-it.start) }
            }
            val bytes = StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start,it.end,it.after) }
            }.toString()
            staged[file] = bytes
            ForgeTypedRegistryFieldPlanner.Prepared(file,bytes,plan.sites.map(Site::line))
        }
        planner.analyze(staged,listOf(newSdk),"target") { graph ->
            graph.filter { it.file in expected }.forEach { scope ->
                val current = qualify(scope,staged.getValue(scope.file),true,predicate)
                require(current.sites.mapTo(mutableSetOf(),Site::start) == expected.getValue(scope.file)) {
                    "Guarded mouse-hit target no longer proves the exact two field reads and ${predicate.name} predicate"
                }
            }
        }
        return answers
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.stock(e: Element?, q: String): Boolean =
        e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e) == null

    private fun ForgeTypedRegistryFieldPlanner.Scope.type(p: TreePath, q: String): Boolean =
        stock((trees.getTypeMirror(p) as? DeclaredType)?.asElement(),q)

    private fun ForgeTypedRegistryFieldPlanner.Scope.field(p: TreePath, owner: String, name: String, value: String): Boolean {
        val v=trees.getElement(p) as? VariableElement ?: return false
        return v.kind==ElementKind.FIELD && stock(v.enclosingElement,owner) && v.simpleName.contentEquals(name) &&
            v.asType().toString()==value && v.modifiers==setOf(Modifier.PUBLIC)
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.range(node: Tree, text: String): IntRange {
        val s=trees.sourcePositions.getStartPosition(unit,node).toInt()
        val e=trees.sourcePositions.getEndPosition(unit,node).toInt()
        require(s>=0 && e in (s+1)..text.length) { "No exact mouse-hit source range" }
        return s until e
    }

    private fun ForgeTypedRegistryFieldPlanner.Scope.hold(node: Tree, text: String, message: String): Nothing =
        throw ForgeTypedRegistryFieldPlanner.HeldField(file,unit.lineMap.getLineNumber(range(node,text).first.toLong()).toInt(),message)

    private fun operand(parent: TreePath, child: Tree): TreePath {
        var p=TreePath(parent,child)
        while (p.leaf is ParenthesizedTree) p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
        return p
    }

    private fun qualify(scope: ForgeTypedRegistryFieldPlanner.Scope,text: String,staged: Boolean,predicate: Predicate): Plan = with(scope) {
        val hit = if (staged) newHit else oldHit
        val kind = if (staged) newKind else oldKind
        val locals=linkedMapOf<VariableElement,Local>()
        val imports=mutableListOf<ImportTree>()
        val allowedTypes=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val allowedIds=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val matched=mutableSetOf<VariableElement>()
        val allowedFieldReads=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val edits=mutableListOf<Edit>()
        val sites=mutableListOf<Site>()
        fun mark(node: Tree) {
            allowedTypes.add(node)
            if (node is MemberSelectTree) mark(node.expression)
        }
        fun update(node: Tree, choices: Map<String,String>) {
            val r=range(node,text)
            val raw=text.substring(r.first,r.last+1)
            val after=choices[raw] ?: hold(node,text,"Exact mouse-hit namespace token spelling required")
            if (!staged) edits.add(Edit(r.first,r.last+1,after))
            mark(node)
        }

        object : TreePathScanner<Unit,Unit>() {
            override fun visitImport(node: ImportTree, ignored: Unit?) {
                val target=node.qualifiedIdentifier.toString()
                if (node.isStatic && target.startsWith("$hit."))
                    hold(node,text,"Mouse-hit static imports are outside the exact qualified BLOCK comparison")
                if (!node.isStatic && target==hit && stock(trees.getElement(TreePath(currentPath,node.qualifiedIdentifier)),hit)) imports.add(node)
                super.visitImport(node,ignored)
            }

            override fun visitVariable(node: VariableTree, ignored: Unit?) {
                val id=trees.getElement(currentPath) as? VariableElement
                if (id!=null && id.kind==ElementKind.LOCAL_VARIABLE && type(TreePath(currentPath,node.type),hit)) {
                    val init=node.initializer as? MemberSelectTree
                    val p=init?.let { TreePath(currentPath,it) }
                    if (p!=null && field(p,client,"objectMouseOver",hit)) {
                        if (!type(TreePath(p,init.expression),client))
                            hold(init,text,"Mouse-hit snapshot needs an exact native Minecraft receiver")
                        locals[id]=Local(currentPath,node,id)
                        allowedFieldReads.add(init)
                    }
                }
                super.visitVariable(node,ignored)
            }
        }.scan(unit,null)

        val nominalSeen=mutableListOf<Tree>()
        val everyReference=mutableListOf<IdentifierTree>()
        val nativeFieldUses=mutableListOf<MemberSelectTree>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitBinary(node: BinaryTree, ignored: Unit?) {
                if (node.kind==Tree.Kind.CONDITIONAL_AND) test(node,currentPath)
                super.visitBinary(node,ignored)
            }

            private fun test(node: BinaryTree,p: TreePath) {
                val leftPath=operand(p,node.leftOperand)
                val left=leftPath.leaf as? BinaryTree ?: return
                if (left.kind != Tree.Kind.NOT_EQUAL_TO) return
                val idPath=operand(leftPath,left.leftOperand)
                val id=idPath.leaf as? IdentifierTree ?: return
                val local=locals[trees.getElement(idPath)] ?: return
                if (operand(leftPath,left.rightOperand).leaf.kind!=Tree.Kind.NULL_LITERAL)
                    hold(node,text,"Mouse-hit comparison must begin with the original local != null guard")
                val rightPath=operand(p,node.rightOperand)
                val fieldPath: TreePath
                val enumQualifier: Tree?
                if (predicate == Predicate.BLOCK || predicate == Predicate.SIDE) {
                    val right=rightPath.leaf as? BinaryTree
                        ?: hold(node,text,"Mouse-hit comparison needs a qualified stock BLOCK reference")
                    if (right.kind!=Tree.Kind.EQUAL_TO) hold(right,text,"Mouse-hit comparison needs direct reference equality with BLOCK")
                    fieldPath=operand(rightPath,right.leftOperand)
                    val value=operand(rightPath,right.rightOperand)
                    val constant=value.leaf as? MemberSelectTree
                        ?: hold(right,text,"Mouse-hit comparison needs a qualified stock BLOCK reference")
                    val block=trees.getElement(value) as? VariableElement
                    if (block==null || block.kind!=ElementKind.ENUM_CONSTANT || !stock(block.enclosingElement,kind) ||
                        !block.simpleName.contentEquals("BLOCK") || !stock(trees.getElement(TreePath(value,constant.expression)),kind))
                        hold(constant,text,"Mouse-hit comparison needs the exact stock BLOCK enum constant")
                    enumQualifier=constant.expression
                } else {
                    fieldPath=when(val right=rightPath.leaf) {
                        is BinaryTree -> {
                            val other=operand(rightPath,right.rightOperand)
                            val parameter=trees.getElement(other) as? VariableElement
                            val closed=other.leaf.kind==Tree.Kind.NULL_LITERAL ||
                                (other.leaf is IdentifierTree && parameter?.kind==ElementKind.PARAMETER && type(other,entity))
                            if(right.kind !in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO) || !closed)
                                hold(right,text,"Mouse-hit entity read requires null or a declared native Entity parameter identity comparison")
                            operand(rightPath,right.leftOperand)
                        }
                        is InstanceOfTree -> {
                            val type=right.type ?: hold(right,text,"Mouse-hit entity read requires an explicit stock entity type")
                            val owner=trees.getElement(TreePath(rightPath,type))
                            if(testedEntitySubtypes.none { stock(owner,it) })
                                hold(right,text,"Only the checked stock mouse-hit entity instanceof targets are supported")
                            operand(rightPath,right.expression)
                        }
                        else -> hold(right,text,"Mouse-hit entity read requires a direct null or checked instanceof predicate")
                    }
                    enumQualifier=null
                }
                val hitField=fieldPath.leaf as? MemberSelectTree
                    ?: hold(fieldPath.leaf,text,"Mouse-hit predicate must read the same native snapshot field")
                val fieldReceiver=hitField.expression as? IdentifierTree
                    ?: hold(hitField,text,"Mouse-hit predicate must read the same exact snapshot local")
                val exactSlot=when(predicate) {
                    Predicate.BLOCK, Predicate.SIDE -> field(fieldPath,hit,"typeOfHit",kind)
                    Predicate.ENTITY -> field(fieldPath,hit,"entityHit",entity)
                }
                if(trees.getElement(TreePath(fieldPath,fieldReceiver))!=local.id || !exactSlot)
                    hold(hitField,text,"Mouse-hit predicate must read the same exact native snapshot field")
                var expr = p
                while (expr.parentPath?.leaf is ParenthesizedTree) expr=expr.parentPath
                val consumer=expr.parentPath ?: hold(node,text,"Mouse-hit expression requires a boolean return or direct conditional")
                val statement = when (val s=consumer.leaf) {
                    is IfTree -> if (s.condition===expr.leaf) s else null
                    is ReturnTree -> if (s.expression===expr.leaf) s else null
                    else -> null
                } ?: hold(node,text,"Mouse-hit expression requires a boolean return or direct conditional")
                val enclosing=consumer.parentPath?.leaf as? BlockTree
                    ?: hold(node,text,"Mouse-hit snapshot and predicate must sit in one ordinary block")
                if (local.path.parentPath?.leaf!==enclosing)
                    hold(node,text,"Mouse-hit snapshot and predicate must sit in one ordinary block")
                val from=enclosing.statements.indexOfFirst{it===local.tree}
                val to=enclosing.statements.indexOfFirst{it===statement}
                if (from<0 || to<=from || enclosing.statements.subList(from+1,to).any {
                        val v=it as? VariableTree
                        val init=v?.initializer as? LiteralTree
                        v?.type?.kind!=Tree.Kind.PRIMITIVE_TYPE || init==null || init.kind !in setOf(Tree.Kind.BOOLEAN_LITERAL,Tree.Kind.INT_LITERAL,Tree.Kind.LONG_LITERAL,
                            Tree.Kind.FLOAT_LITERAL,Tree.Kind.DOUBLE_LITERAL,Tree.Kind.CHAR_LITERAL)
                    })
                    hold(node,text,"Mouse-hit snapshot must precede the predicate with no intervening effects")
                if (predicate == Predicate.SIDE) {
                    val conditional=statement as? IfTree ?: hold(node,text,"The guarded side read must be in the BLOCK branch")
                    val branch=conditional.thenStatement as? BlockTree ?: hold(node,text,"Expected an ordinary BLOCK branch")
                    val branchPath=TreePath(consumer,branch)
                    val first=branch.statements.firstOrNull()
                        ?: hold(branch,text,"Missing side read on the true BLOCK branch")
                    val firstPath=TreePath(branchPath,first)
                    val value=when(first) {
                        is ReturnTree -> first.expression
                        is VariableTree -> {
                            if(!type(TreePath(firstPath,first.type),facing))
                                hold(first,text,"The native side must be assigned to an exact EnumFacing local")
                            first.initializer
                        }
                        else -> null
                    } ?: hold(first,text,"The native side must be read first, after the unchanged BLOCK guard")
                    val sidePath=operand(firstPath,value)
                    val side=sidePath.leaf as? MemberSelectTree
                        ?: hold(value,text,"Expected the same snapshot's native sideHit field")
                    val sideReceiver=side.expression as? IdentifierTree
                        ?: hold(side,text,"Expected the untouched snapshot local as the side receiver")
                    if(trees.getElement(TreePath(sidePath,sideReceiver))!=local.id || !field(sidePath,hit,"sideHit",facing))
                        hold(side,text,"Expected the exact native EnumFacing field on the same snapshot local")
                    allowedIds.add(sideReceiver)
                    allowedFieldReads.add(side)
                }
                if (!matched.add(local.id)) hold(node,text,"A mouse-hit snapshot must have one closed predicate only")
                allowedIds.add(id)
                allowedIds.add(fieldReceiver)
                allowedFieldReads.add(hitField)
                val short=hit.substringAfterLast('.')
                val shortKind="$short."+kind.substringAfterLast('.')
                val newShort=if (imports.isNotEmpty()) "RayTraceResult" else newHit
                update(local.tree.type,mapOf(hit to newHit,short to newShort))
                if(enumQualifier!=null) update(enumQualifier,mapOf(kind to newKind,shortKind to "$newShort.Type"))
                val start=range(node,text).first
                sites.add(Site(start,unit.lineMap.getLineNumber(start.toLong()).toInt()))
            }

            private fun findNominal(t: Tree) {
                val e=trees.getElement(currentPath)
                if (stock(e,hit) || stock(e,kind)) nominalSeen.add(t)
            }

            override fun visitIdentifier(node: IdentifierTree, ignored: Unit?) {
                findNominal(node)
                if (trees.getElement(currentPath) in locals.keys) everyReference.add(node)
                super.visitIdentifier(node,ignored)
            }

            override fun visitMemberSelect(node: MemberSelectTree, ignored: Unit?) {
                findNominal(node)
                if (field(currentPath,client,"objectMouseOver",hit) || field(currentPath,hit,"typeOfHit",kind) ||
                    (predicate == Predicate.ENTITY && field(currentPath,hit,"entityHit",entity)) ||
                    (predicate == Predicate.SIDE && field(currentPath,hit,"sideHit",facing)))
                    nativeFieldUses.add(node)
                super.visitMemberSelect(node,ignored)
            }
        }.scan(unit,null)

        for (imp in imports) update(imp.qualifiedIdentifier,mapOf(hit to newHit))
        everyReference.firstOrNull { it !in allowedIds }?.let {
            hold(it,text,"Mouse-hit snapshot is aliased, reassigned, exposed, or used outside the closed ${predicate.name} predicate")
        }
        nativeFieldUses.firstOrNull { it !in allowedFieldReads }?.let {
            hold(it,text,"Mouse-hit native field write or extra read is outside the guarded snapshot")
        }
        nominalSeen.firstOrNull { it !in allowedTypes }?.let {
            hold(it,text,"Mouse-hit result or enum nominal type escapes the closed ${predicate.name} predicate")
        }
        if (sites.isEmpty()) {
            val pending=locals.values.firstOrNull()?.tree ?: imports.firstOrNull()
            if (pending!=null) hold(pending,text,"No closed stock ${predicate.name} predicate for this mouse-hit declaration")
        }
        return Plan(edits,sites)
    }
}

internal class ForgeTypedMouseHitKindPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,
        explicitPlanner=ForgeTypedMouseHitKind::prepare) {
    companion object {
        const val profile = "forge1122-typed-mouse-hit-block-snapshot-v1"
        // Separate compiler-only official-tool stages; never substituted for the prior client SDK.
        private const val targetAuthority = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.client.Minecraft","",emptyList())
    }
}

internal class ForgeTypedMouseHitEntityPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs,TypedRegistryFieldSchema("net.minecraft.client.Minecraft","mouse-hit entity",emptyList()),
        profile,"99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
        explicitPlanner={ planner,sources,old,target,writing ->
            ForgeTypedMouseHitKind.prepare(planner,sources,old,target,writing,ForgeTypedMouseHitKind.Predicate.ENTITY)
        },
        explicitDescription="Preserve the same mutable entity field read from the closed native mouse-hit snapshot" to
            "The native short-circuit null guard and bound entity field are unchanged. No ray is recomputed and no entity value escapes."
    ) {
    override val name="Forge compiler-bound mouse-hit entity predicate (opt-in)"
    companion object { const val profile="forge1122-typed-mouse-hit-entity-snapshot-v1" }
}

internal class ForgeTypedMouseHitSidePass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs,TypedRegistryFieldSchema("net.minecraft.client.Minecraft","mouse-hit side",emptyList()),
        profile,"99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
        explicitPlanner={ planner,sources,old,target,writing ->
            ForgeTypedMouseHitKind.prepare(planner,sources,old,target,writing,ForgeTypedMouseHitKind.Predicate.SIDE)
        },
        explicitDescription="Keep the original mutable side read after the exact native BLOCK guard" to
            "Both attribution passes prove the same snapshot and EnumFacing sideHit field. The short-circuit guard and read are not reordered."
    ) {
    override val name="Forge compiler-bound mouse-hit BLOCK and side read (opt-in)"
    companion object { const val profile="forge1122-typed-mouse-hit-block-side-snapshot-v1" }
}
