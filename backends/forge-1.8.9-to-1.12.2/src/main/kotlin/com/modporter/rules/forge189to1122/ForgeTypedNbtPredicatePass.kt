package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Preserve the old asymmetric match and refuse the changed open-list empty dispatch. */
internal object ForgeTypedNbtPredicate {
    private const val owner="net.minecraft.nbt.NBTUtil"
    private const val base="net.minecraft.nbt.NBTBase"
    private const val old="func_181123_a"
    private const val target="areNBTEquals"
    private val emptyConstructors=setOf("net.minecraft.nbt.NBTTagCompound","net.minecraft.nbt.NBTTagList")
    private enum class Guard { ORDERED, NULL_LITERAL, FRESH_EMPTY_COMPOUND, FRESH_EMPTY_LIST }
    private data class Site(val start: Int,val end: Int,val line: Int,val guard: Guard)

    fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>, o: Path, t: Path, write: Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact NBT compare source profile" }
        val before=try {
            planner.analyze(sources,listOf(o),"old") { graph -> graph.associate { it.file to inspect(it,sources.getValue(it.file),false) } }
        } catch(oldFailure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources,listOf(t),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw oldFailure }
            return emptyList()
        }.filterValues { it.isNotEmpty() }
        if(before.isEmpty()) return emptyList()
        require(!write || before.size==1) { "The exact NBT comparison changes only one guarded Java unit" }
        val staged=sources.toMutableMap()
        val expected=before.mapValues { (f,sites) ->
            val s=sites.sortedBy(Site::start)
            require(s.zipWithNext().none { (a,b) -> a.end>b.start })
            staged[f]=StringBuilder(sources.getValue(f)).apply { s.asReversed().forEach { replace(it.start,it.end,target) } }.toString()
            s.mapIndexed { i,j -> j.start + i*(target.length-old.length) to j.guard }
        }
        planner.analyze(staged,listOf(t),"target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val got=inspect(it,staged.getValue(it.file),true).sortedBy(Site::start).map { site -> site.start to site.guard }
                require(got==expected.getValue(it.file)) { "Target no longer proves the same native NBT compare and guard" }
            }
        }
        return before.map { (f,sites) -> ForgeTypedRegistryFieldPlanner.Prepared(f,staged.getValue(f),sites.map(Site::line)) }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,src: String,staged: Boolean): List<Site> = with(scope) {
        val method=if(staged) target else old
        val sites=mutableListOf<Site>()
        fun stock(e: Element?,q: String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
        fun element(p: TreePath)=trees.getElement(p)
        fun from(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun to(t: Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(from(t).toLong()).toInt()
        fun hold(t: Tree,reason: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun isNativeCompare(e: Element?)=e is ExecutableElement && stock(e.enclosingElement,owner) &&
            e.simpleName.contentEquals(method) && e.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) && !e.isVarArgs &&
            e.typeParameters.isEmpty() && e.parameters.map { it.asType().toString() }==listOf(base,base,"boolean") &&
            e.parameters.take(2).all { stock((it.asType() as? DeclaredType)?.asElement(),base) } &&
            e.returnType.toString()=="boolean"
        fun unwrap(path: TreePath): TreePath {
            var p=path
            while(p.leaf is ParenthesizedTree) p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
            return p
        }
        fun emptyOrNull(p0: TreePath): Guard? {
            val p=unwrap(p0)
            if(p.leaf.kind==Tree.Kind.NULL_LITERAL) return Guard.NULL_LITERAL
            val t=p.leaf as? NewClassTree ?: return null
            if(t.classBody!=null || t.enclosingExpression!=null || t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty()) return null
            val ctor=element(p) as? ExecutableElement ?: return null
            val name=(ctor.enclosingElement as? TypeElement)?.qualifiedName?.toString() ?: return null
            if(name !in emptyConstructors || !stock(ctor.enclosingElement,name) || ctor.parameters.isNotEmpty() ||
                ctor.modifiers!=setOf(Modifier.PUBLIC)) return null
            return if(name.endsWith("Compound")) Guard.FRESH_EMPTY_COMPOUND else Guard.FRESH_EMPTY_LIST
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitImport(t: ImportTree,u: Unit?) {
                if(t.isStatic && t.qualifiedIdentifier.toString() in setOf("$owner.$method","$owner.*"))
                    hold(t,"Static imports of the native NBT predicate are outside the exact type-qualified profile")
                super.visitImport(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                if(isNativeCompare(element(currentPath)))
                    hold(t,"Open native NBT predicate method reference is not a proved call")
                super.visitMemberReference(t,u)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                val p=currentPath
                if(isNativeCompare(element(TreePath(p,t.methodSelect)))) {
                    val select=t.methodSelect as? MemberSelectTree ?: hold(t,"Exact explicit stock NBT type qualifier required")
                    if(!stock(element(TreePath(TreePath(p,select),select.expression)),owner) ||
                        t.typeArguments.isNotEmpty() || t.arguments.size!=3)
                        hold(t,"Exact explicit stock NBT type qualifier required")
                    val mode=(unwrap(TreePath(p,t.arguments[2])).leaf as? LiteralTree)?.value as? Boolean
                        ?: hold(t,"Unknown NBT list mode: exact literal required")
                    val proof=if(!mode) Guard.ORDERED else {
                        emptyOrNull(TreePath(p,t.arguments[0])) ?: emptyOrNull(TreePath(p,t.arguments[1]))
                            ?: hold(t,"Open unordered NBT comparison changes custom-list emptiness dispatch on the target")
                    }
                    val b=to(select)
                    val a=b-method.length
                    if(a <= to(select.expression) || b>src.length || src.substring(a,b)!=method ||
                        src.substring(to(select.expression),a)!=".")
                        hold(t,"Exact original NBT method suffix was not found")
                    sites+=Site(a,b,line(t),proof)
                }
                super.visitMethodInvocation(t,u)
            }
        }.scan(unit,null)
        return sites
    }
}

internal class ForgeTypedNbtPredicatePass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedNbtPredicate::prepare) {
    companion object {
        const val profile="forge1122-typed-closed-nbt-predicate-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.nbt.NBTUtil","",emptyList())
    }
}
