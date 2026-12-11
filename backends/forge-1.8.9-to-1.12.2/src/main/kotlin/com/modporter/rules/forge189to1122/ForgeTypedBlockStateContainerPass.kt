package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType

/** Migrate a fresh state container in its native creation callback, not arbitrary containers. */
internal object ForgeTypedBlockStateContainer {
    private const val block = "net.minecraft.block.Block"
    private const val old = "net.minecraft.block.state.BlockState"
    private const val target = "net.minecraft.block.state.BlockStateContainer"
    private const val property = "net.minecraft.block.properties.IProperty"
    private const val bool = "net.minecraft.block.properties.PropertyBool"
    private const val integer = "net.minecraft.block.properties.PropertyInteger"
    private val names = Regex("[a-z0-9_]+")
    private data class Edit(val start: Int, val end: Int, val to: String)
    private data class Match(val offset: Int, val line: Int, val owner: String, val properties: List<String>)
    private data class Plan(val edits: List<Edit>, val matches: List<Match>, val escape: Int?)

    fun prepare(
        planner: ForgeTypedRegistryFieldPlanner, src: Map<Path,String>, from: Path, to: Path, writing: Boolean
    ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(src.values.none { "\\u" in it }) { "Unicode-escaped Java is outside the exact state container profile" }
        val before = try {
            planner.analyze(src,listOf(from),"old") { graph -> val plans=graph.associate { it.file to inspect(it,src.getValue(it.file),false) }
                if(plans.values.any { it.matches.isNotEmpty() }) {
                    plans.forEach { (file, plan) -> plan.escape?.let {
                        throw ForgeTypedRegistryFieldPlanner.HeldField(file,it,"Native container has a consumer outside its creation callback")
                    } }
                }
                plans }
        } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(src,listOf(to),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            return emptyList()
        }.filterValues { it.matches.isNotEmpty() }
        if (before.isEmpty()) return emptyList()
        require(!writing || before.size == 1) { "The exact state container profile writes a single guarded Java unit" }
        val staged=src.toMutableMap()
        val expected=before.mapValues { (file,plan) ->
            val edits=plan.edits.sortedBy(Edit::start)
            require(edits.zipWithNext().none { (a,b) -> a.end>b.start })
            staged[file]=StringBuilder(src.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start,it.end,it.to) }
            }.toString()
            plan.matches.map { m ->
                Triple(m.offset+edits.filter { it.end<=m.offset }.sumOf { it.to.length-(it.end-it.start) },m.owner,m.properties)
            }
        }
        planner.analyze(staged,listOf(to),"target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val matches=inspect(it,staged.getValue(it.file),true).matches.map { m -> Triple(m.offset,m.owner,m.properties) }
                require(matches==expected.getValue(it.file)) { "Staged target did not prove the same native callback and property order" }
            }
        }
        return before.map { (file,plan) -> ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),plan.matches.map(Match::line)) }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,text: String,staged: Boolean): Plan = with(scope) {
        val container=if(staged) target else old
        val seen=mutableListOf<Tree>()
        val allowed=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val imports=mutableListOf<Tree>()
        val edits=mutableListOf<Edit>()
        val matches=mutableListOf<Match>()
        var escape: Int? = null
        fun stock(e: Element?, q: String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
        fun symbol(path: TreePath)=trees.getElement(path)
        fun type(path: TreePath)=(trees.getTypeMirror(path) as? DeclaredType)?.asElement()
        fun start(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree,s: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),s)
        fun update(t: Tree,forms: Map<String,String>) {
            val a=start(t)
            val b=trees.sourcePositions.getEndPosition(unit,t).toInt()
            if(a<0 || b !in (a+1)..text.length) hold(t,"No exact state container source range")
            val after=forms[text.substring(a,b)] ?: hold(t,"Expected exact qualified or imported container spelling")
            allowed.add(t)
            if(!staged) edits.add(Edit(a,b,after))
        }
        fun nameFromProperty(node: Tree, path: TreePath, author: TypeElement): String {
            if(node !is IdentifierTree) hold(node,"Only bare private static final stock property bindings are supported")
            val ref=symbol(path) as? VariableElement ?: hold(node,"No exact stock property binding")
            if(ref.enclosingElement!=author || ref.modifiers!=setOf(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))
                hold(node,"Property is not a closed private static final binding on this class")
            val owner=ref.asType().toString()
            if(owner !in setOf(bool,integer) || !stock((ref.asType() as? DeclaredType)?.asElement(),owner))
                hold(node,"No proven stock Bool or Integer property factory")
            val fieldPath=trees.getPath(ref) ?: hold(node,"Missing property initializer in the exact source")
            val initializer=(fieldPath.leaf as? VariableTree)?.initializer as? MethodInvocationTree
                ?: hold(node,"Property is not initialized by a direct stock factory")
            val initPath=TreePath(fieldPath,initializer)
            val factory=symbol(TreePath(initPath,initializer.methodSelect)) as? ExecutableElement
                ?: hold(node,"Can't bind native property factory")
            if(!stock(factory.enclosingElement,owner) || !factory.simpleName.contentEquals("create") ||
                factory.modifiers!=setOf(Modifier.PUBLIC,Modifier.STATIC) ||
                factory.returnType.toString()!=owner) hold(node,"Wrong property factory declaration")
            val args=initializer.arguments
            val name=(args.firstOrNull() as? LiteralTree)?.value as? String
                ?: hold(node,"Property name must be a known string literal")
            if(!names.matches(name)) hold(node,"Property name is outside target's legal native name set")
            if(owner==bool) {
                if(args.size!=1 || factory.parameters.map { it.asType().toString() }!=listOf("java.lang.String"))
                    hold(node,"Wrong boolean factory signature")
            } else {
                if(factory.parameters.map { it.asType().toString() }!=listOf("java.lang.String","int","int") ||
                    args.size!=3 || (args[1] as? LiteralTree)?.value!=0 || (args[2] as? LiteralTree)?.value!=2)
                    hold(node,"Only the proven literal integer value set 0 through 2 is supported")
            }
            return "$owner:$name"
        }
        object : TreePathScanner<Unit,Unit>() {
            private fun exposed(t: Tree, e: Element?) {
                val value=when(e) {
                    is ExecutableElement -> e.returnType
                    is VariableElement -> e.asType()
                    else -> null
                }
                if(stock((value as? DeclaredType)?.asElement(),container)) escape=escape ?: line(t)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                exposed(t,symbol(TreePath(currentPath,t.methodSelect)))
                super.visitMethodInvocation(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                exposed(t,symbol(currentPath))
                super.visitMemberReference(t,u)
            }
            override fun visitImport(t: ImportTree,u: Unit?) {
                val q=t.qualifiedIdentifier
                if(!t.isStatic && stock(symbol(TreePath(currentPath,q)),container)) imports.add(q)
                super.visitImport(t,u)
            }
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if(stock(symbol(currentPath),container)) seen.add(t)
                if(symbol(currentPath) is VariableElement) exposed(t,symbol(currentPath))
                super.visitIdentifier(t,u)
            }
            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                if(stock(symbol(currentPath),container)) seen.add(t)
                if(symbol(currentPath) is VariableElement) exposed(t,symbol(currentPath))
                super.visitMemberSelect(t,u)
            }
            override fun visitMethod(t: MethodTree,u: Unit?) {
                val p=currentPath
                val ret=t.returnType
                if(ret!=null && t.name.contentEquals("createBlockState") && stock(type(TreePath(p,ret)),container)) {
                    val m=symbol(p) as? ExecutableElement ?: hold(t,"No exact author override symbol")
                    val a=m.enclosingElement as? TypeElement ?: hold(t,"No closed author class")
                    if(Modifier.FINAL !in a.modifiers || a.kind!=ElementKind.CLASS || a.qualifiedName.isEmpty() ||
                        !stock((a.superclass as? DeclaredType)?.asElement(),block) ||
                        m.parameters.isNotEmpty() || m.typeParameters.isNotEmpty() ||
                        m.modifiers!=setOf(Modifier.PROTECTED))
                        hold(t,"Expected a protected native override on a final direct Block subclass")
                    val base=elements.getTypeElement(block)
                    val method=base?.enclosedElements?.filterIsInstance<ExecutableElement>()?.singleOrNull {
                        it.simpleName.contentEquals("createBlockState") && it.parameters.isEmpty() &&
                            it.modifiers==setOf(Modifier.PROTECTED) && it.returnType.toString()==container
                    }
                    if(!stock(base,block) || method==null || !elements.overrides(m,method,a))
                        hold(t,"Callback is not the precise native Block.createBlockState slot")
                    val body=t.body ?: hold(t,"Missing native callback body")
                    val r=body.statements.singleOrNull() as? ReturnTree ?: hold(t,"Expected a single direct container return")
                    val construct=r.expression as? NewClassTree ?: hold(t,"Expected a fresh native container")
                    val cp=TreePath(TreePath(TreePath(p,body),r),construct)
                    val ctor=symbol(cp) as? ExecutableElement ?: hold(construct,"No exact container constructor")
                    val params=ctor.parameters.map { it.asType() }
                    val component=(params.getOrNull(1) as? ArrayType)?.componentType as? DeclaredType
                    val exactBlock=(params.getOrNull(0) as? DeclaredType)?.asElement()
                    if(!stock(ctor.enclosingElement,container) || ctor.modifiers!=setOf(Modifier.PUBLIC) ||
                       params.size!=2 || !stock(exactBlock,block) || !stock(component?.asElement(),property) ||
                       !ctor.isVarArgs || construct.classBody!=null || construct.enclosingExpression!=null)
                        hold(construct,"Constructor is not the exact native Block and property varargs ABI")
                    val args=construct.arguments
                    if(args.size !in 2..3 || args.firstOrNull()?.kind!=Tree.Kind.IDENTIFIER ||
                       args.first().toString()!="this" || (type(TreePath(cp,args.first()))!=a))
                        hold(construct,"Expected exact this owner and one or two proven properties")
                    val keys=args.drop(1).map { nameFromProperty(it,TreePath(cp,it),a) }
                    if(keys.map { it.substringAfter(':') }.distinct().size!=keys.size)
                        hold(construct,"Duplicate property names collapse on the target")
                    if(keys.size==2 && keys.map { it.substringBefore(':') }.toSet()!=setOf(bool,integer))
                        hold(construct,"A two-property proof requires one native Bool and one native Integer")
                    val forms=mapOf(container to target,container.substringAfterLast('.') to target.substringAfterLast('.'))
                    update(ret,forms)
                    update(construct.identifier,forms)
                    matches.add(Match(start(t),line(t),a.qualifiedName.toString(),keys))
                }
                super.visitMethod(t,u)
            }
        }.scan(unit,null)
        if(matches.isNotEmpty()) imports.forEach { update(it,mapOf(container to target)) }
        seen.firstOrNull { it !in allowed }?.let { hold(it,"Container type used beyond the closed native callback") }
        return Plan(edits,matches,escape)
    }
}

internal class ForgeTypedBlockStateContainerPass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedBlockStateContainer::prepare) {
    companion object {
        const val profile="forge1122-typed-stock-state-container-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.block.Block","",emptyList())
    }
}
