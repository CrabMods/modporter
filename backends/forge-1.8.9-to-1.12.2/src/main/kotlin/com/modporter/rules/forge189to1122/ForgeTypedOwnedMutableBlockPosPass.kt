package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

/** The mutable stock position may never cross the owning source method's boundary. */
internal class ForgeTypedOwnedMutableBlockPosPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(oldOuter, "", emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner = ::prepare, stagedOwner = targetOuter,
    explicitDescription = "Preserve local stock mutable position writes and primitive reads" to
        "The complete dual-compiler cohort must show a fresh owned receiver, no aliases or borrowed calls, and only the exact int setter and coordinate getters."
) {
    companion object {
        const val profile = "forge1122-typed-owned-mutable-blockpos-v1"
        private const val oldOuter = "net.minecraft.util.BlockPos"
        private const val targetOuter = "net.minecraft.util.math.BlockPos"
        private const val nested = ".MutableBlockPos"
        private val getters = setOf("getX", "getY", "getZ")
        private data class Edit(val start: Int, val end: Int, val text: String)
        private data class Site(val offset: Int, val line: Int, val role: String)
        private data class Proof(val edits: List<Edit>, val sites: List<Site>)

        private fun prepare(p: ForgeTypedRegistryFieldPlanner, src: Map<Path,String>, old: Path, target: Path, write: Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(src.values.none { "\\u" in it }) { "Escaped Java is outside the mutable-position profile" }
            val before = try {
                p.analyze(src,listOf(old),"old") { scopes ->
                    scopes.associate { it.file to inspect(it,src.getValue(it.file),false) }
                }
            } catch (e: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { p.analyze(src,listOf(target),"target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw e }
                return emptyList()
            }.filterValues { it.sites.isNotEmpty() }
            if (before.isEmpty()) return emptyList()
            require(!write || before.size==1) { "Owned mutable position migration writes one verified Java unit" }
            val staged = src.toMutableMap()
            val expected = before.mapValues { (path,plan) ->
                val edits = plan.edits.sortedBy(Edit::start)
                require(edits.zipWithNext().none { (left,right) -> left.end>right.start })
                staged[path] = StringBuilder(src.getValue(path)).apply {
                    edits.asReversed().forEach { replace(it.start,it.end,it.text) }
                }.toString()
                plan.sites.map { site ->
                    site.offset+edits.filter { it.end<=site.offset }.sumOf { it.text.length-(it.end-it.start) } to site.role
                }.sortedBy { it.first }
            }
            p.analyze(staged,listOf(target),"target") { scopes ->
                val actual = scopes.associate { it.file to inspect(it,staged.getValue(it.file),true).sites
                    .map { site -> site.offset to site.role }.sortedBy { s -> s.first } }.filterValues { it.isNotEmpty() }
                require(actual==expected) { "Target changed the owned mutable position primitive operation or source site" }
            }
            return before.map { (path,plan) -> ForgeTypedRegistryFieldPlanner.Prepared(path,staged.getValue(path),plan.sites.map(Site::line)) }
        }

        private fun inspect(g: ForgeTypedRegistryFieldPlanner.Scope, text: String, staged: Boolean): Proof = with(g) {
            val outer=if(staged) targetOuter else oldOuter
            val mutable=outer+nested
            val setter=if(staged) "setPos" else "set"
            val edits=mutableListOf<Edit>()
            val sites=mutableListOf<Site>()
            val owned=mutableMapOf<Element,Tree>()
            val allowedTypes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val allowedReceivers=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
            fun stock(e:Element?,q:String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
            fun replace(t:Tree,from:String,to:String,suffix:Boolean=false) {
                val e=end(t)
                val s=if(suffix) e-from.length else start(t)
                if(s<0 || e !in (s+1)..text.length || text.substring(s,e)!=from)
                    hold(t,"Owned mutable position source token is not exact")
                if(!staged) edits+=Edit(s,e,to)
            }
            fun permitType(t:Tree) {
                allowedTypes+=t
                if(t is MemberSelectTree) permitType(t.expression)
            }
            val explicit=unit.imports.filter { !it.isStatic && it.qualifiedIdentifier.toString()==outer }
            if(explicit.size>1) hold(explicit[1],"Repeated native position imports are outside the profile")
            explicit.singleOrNull()?.let { permitType(it.qualifiedIdentifier) }

            object:TreePathScanner<Unit,Unit>() {
                override fun visitVariable(t:VariableTree,u:Unit?) {
                    val p=currentPath
                    val declared=t.type ?: return super.visitVariable(t,u)
                    val ty=TreePath(p,declared)
                    if(stock(trees.getElement(ty),mutable)) {
                        val local=trees.getElement(p)
                        val construct=t.initializer as? NewClassTree
                        if(local?.kind!=ElementKind.LOCAL_VARIABLE || p.parentPath?.leaf !is BlockTree ||
                            construct==null || construct.arguments.isNotEmpty() || construct.typeArguments.isNotEmpty() ||
                            construct.classBody!=null || construct.enclosingExpression!=null) {
                            hold(t,"Mutable position must be a fresh direct zero-argument stock local")
                        }
                        val np=TreePath(p,construct)
                        val ctor=trees.getElement(np) as? ExecutableElement
                        if(ctor==null || !stock(ctor.enclosingElement,mutable) || ctor.parameters.isNotEmpty() ||
                            ctor.modifiers!=setOf(Modifier.PUBLIC)) hold(construct,"Mutable allocator is not the exact stock constructor")
                        listOf(declared,construct.identifier).forEach { token ->
                            when(token.toString()) {
                                mutable -> replace(token,mutable,targetOuter+nested)
                                "BlockPos.MutableBlockPos" ->
                                    if(explicit.isEmpty()) hold(token,"Exact BlockPos import required for a short mutable type")
                                else -> hold(token,"Unknown native mutable type qualification")
                            }
                            permitType(token)
                        }
                        owned[local]=p.parentPath.leaf
                        sites+=Site(start(t),line(t),"allocate")
                    }
                    super.visitVariable(t,u)
                }
            }.scan(unit,null)
            if(owned.isEmpty())return Proof(emptyList(),emptyList())
            explicit.singleOrNull()?.let { replace(it.qualifiedIdentifier,outer,targetOuter) }

            object:TreePathScanner<Unit,Unit>() {
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?) {
                    val p=currentPath
                    val sel=t.methodSelect as? MemberSelectTree
                    val receiver=sel?.expression as? IdentifierTree
                    if(sel!=null && receiver!=null) {
                        val selPath=TreePath(p,sel)
                        val e=trees.getElement(TreePath(selPath,receiver))
                        val boundary=owned[e]
                        if(boundary!=null) {
                            val parents=generateSequence(p.parentPath) { it.parentPath }.takeWhile { it.leaf!==boundary }.toList()
                            if(parents.any { it.leaf is LambdaExpressionTree || it.leaf is ClassTree || it.leaf is MethodTree })
                                hold(t,"Captured mutable positions cannot cross nested execution boundaries")
                            val m=trees.getElement(selPath) as? ExecutableElement
                            val name=m?.simpleName?.toString()
                            if(m==null || !stock(m.enclosingElement,mutable) || m.modifiers!=setOf(Modifier.PUBLIC) ||
                                t.typeArguments.isNotEmpty()) hold(t,"Mutable call is not an exact stock virtual declaration")
                            val args=m.parameters.map { it.asType().toString() }
                            val role=when {
                                name==setter && args==listOf("int","int","int") && m.returnType.toString()==mutable &&
                                    p.parentPath?.leaf is ExpressionStatementTree -> {
                                    replace(sel,setter,"setPos",suffix=true)
                                    "set"
                                }
                                name in getters && args.isEmpty() && m.returnType.toString()=="int" -> name!!
                                else -> hold(t,"Only a discarded int setter and primitive coordinate reads are allowed")
                            }
                            allowedReceivers+=receiver
                            sites+=Site(start(t),line(t),role)
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
                private fun inspectReference(t:Tree) {
                    val e=trees.getElement(currentPath)
                    if(e in owned && t !in allowedReceivers)
                        hold(t,"Owned mutable position escapes, is reassigned, or is consumed by another operation")
                    if((stock(e,outer)||stock(e,mutable)) && t !in allowedTypes)
                        hold(t,"Unrelated native position nominal use cannot be changed by this profile")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?) {
                    inspectReference(t)
                    super.visitIdentifier(t,u)
                }
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?) {
                    inspectReference(t)
                    super.visitMemberSelect(t,u)
                }
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
