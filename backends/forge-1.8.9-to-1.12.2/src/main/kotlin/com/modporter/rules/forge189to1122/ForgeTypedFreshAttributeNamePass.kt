package com.modporter.rules.forge189to1122

import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.Tree
import com.sun.source.tree.TypeCastTree
import com.sun.source.tree.VariableTree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement

internal class ForgeTypedFreshAttributeNamePass(inputs:Path, allowWatched: Boolean = false) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(base,"constructor-bound attribute name",emptyList()), if (allowWatched) watchedProfile else profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner={ planner, sources, old, target, write -> prepare(planner,sources,old,target,write,allowWatched) }, stagedOwner=base,
    explicitDescription="Preserve the name of an exactly allocated stock RangedAttribute" to
        "The static final source field, concrete allocation, literal key and String descriptor are verified on both sides."
) {
    companion object {
        const val profile = "forge1122-typed-fresh-ranged-attribute-name-v1"
        const val watchedProfile = "forge1122-typed-fresh-watched-attribute-name-v1"
        private const val base = "net.minecraft.entity.ai.attributes.BaseAttribute"
        private const val type = "net.minecraft.entity.ai.attributes.RangedAttribute"
        private const val attr = "net.minecraft.entity.ai.attributes.IAttribute"
        private const val before = "getAttributeUnlocalizedName"
        private const val after = "getName"
        private data class Match(val at: Int,val line: Int,val owner: String,val field: String,val key: String,val watch: Boolean?)
        private fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>, old: Path,
            target: Path, writing: Boolean, allowWatched: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact attribute name cohort" }
            val selected=try {
                planner.analyze(sources,listOf(old),"old") { graph ->
                    graph.associate { scope -> scope.file to scan(scope,sources.getValue(scope.file),false,sources.keys,allowWatched) }
                }
            } catch (e: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { planner.analyze(sources,listOf(target),"target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw e }
                return emptyList()
            }.filterValues { it.isNotEmpty() }
            if(selected.isEmpty())return emptyList()
            require(!writing || selected.size==1) { "Attributed attribute name writes only one source unit" }
            val stage=sources.toMutableMap()
            val expected=selected.mapValues{ (p,raw) ->
                val rows=raw.sortedBy(Match::at)
                require(rows.zipWithNext().none{ (a,b)->a.at+before.length>b.at })
                stage[p]=StringBuilder(sources.getValue(p)).apply{ rows.asReversed().forEach{
                    replace(it.at,it.at+before.length,after)
                } }.toString()
                rows.mapIndexed{ i,row -> row.copy(at=row.at+i*(after.length-before.length)) }
            }
            planner.analyze(stage,listOf(target),"target") { graph ->
                require(graph.filter { it.file in expected }.associate { scope ->
                    scope.file to scan(scope,stage.getValue(scope.file),true,stage.keys,allowWatched).filter{ m ->
                        expected.getValue(scope.file).any{it.at==m.at}
                    }.sortedBy(Match::at)
                }==expected) { "Target did not preserve exact callers, owner, field, and literal name" }
            }
            return selected.map{ (p,rows) -> ForgeTypedRegistryFieldPlanner.Prepared(p,stage.getValue(p),rows.map(Match::line)) }
        }
        private fun scan(scope:ForgeTypedRegistryFieldPlanner.Scope, s:String, target:Boolean, cohort:Set<Path>, allowWatched:Boolean):List<Match> = with(scope){
            val name=if(target)after else before
            val result=mutableListOf<Match>()
            fun stock(e:Any?,fqn:String)=e is TypeElement && e.qualifiedName.contentEquals(fqn) && trees.getPath(e)==null
            object: TreePathScanner<Unit,Unit>(){
                override fun visitMethodInvocation(t:MethodInvocationTree,v:Unit?){
                    val call=currentPath
                    val select=t.methodSelect as? MemberSelectTree
                    val method=trees.getElement(call) as? ExecutableElement
                    if(select!=null && method!=null && (stock(method.enclosingElement,base) ||
                        !target && stock(method.enclosingElement,attr)) && method.simpleName.contentEquals(name) &&
                        !method.isVarArgs && method.modifiers == (if (stock(method.enclosingElement,base)) setOf(Modifier.PUBLIC) else setOf(Modifier.PUBLIC,Modifier.ABSTRACT)) &&
                        method.parameters.isEmpty() && method.typeParameters.isEmpty() && method.returnType.toString()=="java.lang.String" &&
                        t.arguments.isEmpty() && t.typeArguments.isEmpty()){
                        val receiver=TreePath(TreePath(call,select),select.expression)
                        val field=trees.getElement(receiver) as? VariableElement
                        val declaration=field?.let(trees::getPath)
                        val tree=declaration?.leaf as? VariableTree
                        var initializer = tree?.initializer?.let { TreePath(declaration,it) }
                        var watch: Boolean? = null
                        val cast = initializer?.leaf as? TypeCastTree
                        if (allowWatched && cast != null &&
                            stock(trees.getElement(TreePath(initializer,cast.type)),type)) {
                            val maybe = cast.expression as? MethodInvocationTree
                            val invokePath = maybe?.let { TreePath(initializer,it) }
                            val selector = maybe?.methodSelect as? MemberSelectTree
                            val getter = invokePath?.let { trees.getElement(it) as? ExecutableElement }
                            val literal = (maybe?.arguments?.singleOrNull() as? LiteralTree)?.value as? Boolean
                            if (selector != null && getter != null && literal != null &&
                                stock(getter.enclosingElement,base) && getter.simpleName.contentEquals("setShouldWatch") &&
                                getter.modifiers == setOf(Modifier.PUBLIC) && !getter.isVarArgs &&
                                getter.parameters.singleOrNull()?.asType()?.toString() == "boolean" &&
                                getter.returnType.toString()==base && maybe.typeArguments.isEmpty()) {
                                initializer=TreePath(TreePath(invokePath,selector),selector.expression)
                                watch=literal
                            }
                        }
                        val construct=initializer?.leaf as? NewClassTree
                        val ctor=if(construct!=null)trees.getElement(initializer) as? ExecutableElement else null
                        val key=(construct?.arguments?.getOrNull(1) as? LiteralTree)?.value as? String
                        val qualifier = when(val expression=select.expression){
                            is IdentifierTree -> true
                            is MemberSelectTree -> trees.getElement(TreePath(receiver,expression.expression))==field?.enclosingElement
                            else -> false
                        }
                        if(field!=null && field.kind==ElementKind.FIELD && field.asType().toString()==type &&
                            field.modifiers.containsAll(setOf(Modifier.STATIC,Modifier.FINAL)) && qualifier &&
                            declaration!=null && cohort.any{it.toUri()==declaration.compilationUnit.sourceFile.toUri()} &&
                            construct!=null && construct.classBody==null && construct.enclosingExpression==null &&
                            ctor!=null && stock(ctor.enclosingElement,type) && ctor.modifiers==setOf(Modifier.PUBLIC) &&
                            ctor.parameters.map{it.asType().toString()}==listOf(attr,"java.lang.String","double","double","double") &&
                            construct.arguments.size==5 && construct.arguments[0].kind==Tree.Kind.NULL_LITERAL &&
                            key!=null && key.isNotEmpty()){
                            val end=trees.sourcePositions.getEndPosition(unit,select).toInt()
                            val at=end-name.length
                            require(at>=0 && end<=s.length && s.startsWith(name,at)) { "Cannot locate exact original lookup token" }
                            result+=Match(at,unit.lineMap.getLineNumber(at.toLong()).toInt(),
                                (field.enclosingElement as TypeElement).qualifiedName.toString(),field.simpleName.toString(),key,watch)
                        } else if(!target) {
                            val pos=trees.sourcePositions.getStartPosition(unit,t).toInt()
                            throw ForgeTypedRegistryFieldPlanner.HeldField(file,unit.lineMap.getLineNumber(pos.toLong()).toInt(),
                                "Attribute getter may dispatch through an unproven or open producer")
                        }
                    }
                    super.visitMethodInvocation(t,v)
                }
            }.scan(unit,null)
            result
        }
    }
}
