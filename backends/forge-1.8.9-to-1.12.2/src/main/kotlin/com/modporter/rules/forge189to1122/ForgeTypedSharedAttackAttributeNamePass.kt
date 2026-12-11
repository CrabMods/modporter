package com.modporter.rules.forge189to1122

import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement

/** Keeps the exact vanilla attack attribute's String key, not a weapon modifier or attack-speed rule. */
internal object ForgeTypedSharedAttackAttributeName {
    private const val owner = "net.minecraft.entity.SharedMonsterAttributes"
    private const val attribute = "net.minecraft.entity.ai.attributes.IAttribute"
    private const val oldField = "attackDamage"
    private const val targetField = "ATTACK_DAMAGE"
    private const val oldLookup = "getAttributeUnlocalizedName"
    private const val targetLookup = "getName"
    private data class Edit(val start: Int,val end: Int,val text: String)
    private data class Site(val start: Int,val line: Int,val edits: List<Edit>)

    fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>,
        old: Path, target: Path, writing: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Unicode escapes are outside the exact attack attribute name profile" }
        val selected = try {
            planner.analyze(sources,listOf(old),"old") { graph ->
                graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
            }.filterValues { it.isNotEmpty() }
        } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources,listOf(target),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            return emptyList()
        }
        if (selected.isEmpty()) return emptyList()
        require(!writing || selected.size == 1) { "Attack attribute lookup writes at most one guarded Java unit" }
        val staged=sources.toMutableMap()
        val expected=selected.mapValues { (file,sites) ->
            val edits=sites.flatMap(Site::edits).sortedBy(Edit::start)
            require(edits.zipWithNext().none { (a,b)->a.end>b.start }) { "Overlapping exact attribute spans" }
            staged[file]=StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start,it.end,it.text) }
            }.toString()
            sites.sortedBy(Site::start).map { site -> site.start+edits.filter { it.end<=site.start }.sumOf { it.text.length-(it.end-it.start) } }
        }
        planner.analyze(staged,listOf(target),"target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val actual=inspect(it,staged.getValue(it.file),true).map(Site::start).sorted()
                require(actual==expected.getValue(it.file)) { "Target attack attribute owner, String descriptor or role changed" }
            }
        }
        return selected.map { (file,sites)->ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),sites.map(Site::line)) }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text:String, target:Boolean): List<Site> = with(scope) {
        val field=if(target) targetField else oldField
        val lookup=if(target) targetLookup else oldLookup
        val sites=mutableListOf<Site>()
        fun position(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t:Tree)=unit.lineMap.getLineNumber(position(t).toLong()).toInt()
        fun hold(t:Tree,reason:String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun stock(element:Element?,name:String)=element is TypeElement && element.qualifiedName.contentEquals(name) && trees.getPath(element)==null
        fun exactField(path:TreePath): Boolean {
            val f=trees.getElement(path) as? VariableElement ?: return false
            return f.kind==ElementKind.FIELD && stock(f.enclosingElement,owner) &&
                f.simpleName.contentEquals(field) && f.asType().toString()==attribute &&
                f.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)
        }
        fun exactLookup(path:TreePath):Boolean {
            val m=trees.getElement(path) as? ExecutableElement ?: return false
            return stock(m.enclosingElement,attribute) && m.simpleName.contentEquals(lookup) &&
                m.parameters.isEmpty() && m.typeParameters.isEmpty() &&
                m.returnType.toString()=="java.lang.String" && m.modifiers==setOf(Modifier.PUBLIC,Modifier.ABSTRACT)
        }
        fun unwrap(first:TreePath): TreePath {
            var p=first
            while (p.leaf is ParenthesizedTree) p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
            return p
        }
        fun token(t:Tree,from:String,to:String):Edit {
            val stop=end(t); val start=stop-from.length
            if(start<position(t) || stop>text.length || !text.regionMatches(start,from,0,from.length))
                hold(t,"The native attribute token cannot be replaced without reordering authored expressions")
            return Edit(start,stop,to)
        }
        object:TreePathScanner<Unit,Unit>() {
            override fun visitMemberReference(t:MemberReferenceTree,u:Unit?) {
                if(exactLookup(currentPath) && exactField(unwrap(TreePath(currentPath,t.qualifierExpression))))
                    hold(t,"Open native attack attribute method reference is outside the checked direct invocation")
                super.visitMemberReference(t,u)
            }
            override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?) {
                val path=currentPath
                val method=t.methodSelect as? MemberSelectTree
                if(method!=null && exactLookup(path)) {
                    val fieldPath=unwrap(TreePath(TreePath(path,method),method.expression))
                    if(exactField(fieldPath)) {
                        val access=fieldPath.leaf as? MemberSelectTree
                            ?: hold(t,"Native attack attribute static import is outside this explicit field selector")
                        if(!stock(trees.getElement(TreePath(fieldPath,access.expression)),owner) ||
                            t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty())
                            hold(t,"Native attack attribute read must not evaluate a value-bearing static qualifier")
                        sites+=Site(position(t),line(t),if(target) emptyList()
                            else listOf(token(access,oldField,targetField),token(method,oldLookup,targetLookup)))
                    }
                }
                super.visitMethodInvocation(t,u)
            }
        }.scan(unit,null)
        sites
    }
}

internal class ForgeTypedSharedAttackAttributeNamePass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedSharedAttackAttributeName::prepare,
    explicitDescription="Preserve the exact native attack-damage attribute String key" to
        "Both pinned Java compilers bound the stock immutable field and exact IAttribute String lookup. The modifier, value and consumer are unchanged."
) {
    companion object {
        const val profile="forge1122-typed-native-attack-attribute-name-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.entity.SharedMonsterAttributes","attack attribute name",emptyList())
    }
}
