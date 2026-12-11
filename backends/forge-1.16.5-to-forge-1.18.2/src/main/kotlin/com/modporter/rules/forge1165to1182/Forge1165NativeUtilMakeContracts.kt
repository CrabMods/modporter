package com.modporter.rules.forge1165to1182

import com.sun.source.tree.ExpressionTree
import com.sun.source.tree.LambdaExpressionTree
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.TypeParameterElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror
import javax.lang.model.type.TypeVariable

/** Two independently witnessed generic static wrappers, not general migration of the Util owner. */
internal object Forge1165NativeUtilMakeContracts {
    const val oldOwner="net.minecraft.util.Util"
    const val targetOwner="net.minecraft.Util"
    enum class Edge { SUPPLIER, VALUE_CONSUMER }
    data class Binding(val edge:Edge,val returnType:String)

    fun owner(method:ExecutableElement?):String? =
        (method?.enclosingElement as? TypeElement)?.qualifiedName?.toString()

    private fun exact(method:ExecutableElement,trees:Trees,old:Boolean):Edge? {
        val host=method.enclosingElement as? TypeElement ?: return null
        if(!host.qualifiedName.contentEquals(if(old) oldOwner else targetOwner) ||
            trees.getPath(host)!=null || trees.getPath(method)!=null ||
            !method.simpleName.contentEquals("make") || !method.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
            method.isVarArgs || method.thrownTypes.isNotEmpty()) return null
        val t=method.typeParameters.singleOrNull() ?: return null
        if(t.bounds.singleOrNull()?.toString()!="java.lang.Object" || !variable(method.returnType,t)) return null
        val p=method.parameters.map { it.asType() }
        return when {
            p.size==1 && functional(p[0],"java.util.function.Supplier",t,trees) -> Edge.SUPPLIER
            p.size==2 && variable(p[0],t) && functional(p[1],"java.util.function.Consumer",t,trees) -> Edge.VALUE_CONSUMER
            else -> null
        }
    }

    fun binding(method:ExecutableElement?,args:List<ExpressionTree>,path:TreePath,trees:Trees,old:Boolean):Binding? {
        val edge=method?.let { exact(it,trees,old) } ?: return null
        // A direct lambda object is never null. JDK 8/17 report a null callback very differently.
        if(args.size!=method.parameters.size || args.lastOrNull() !is LambdaExpressionTree ||
            args.any { !closed(trees.getTypeMirror(TreePath(path,it))) }) return null
        val inferred=trees.getTypeMirror(path)
        return if (closed(inferred)) Binding(edge,inferred.toString()) else null
    }

    private fun closed(m:TypeMirror?):Boolean = m!=null &&
        m.kind !in setOf(TypeKind.ERROR,TypeKind.NONE,TypeKind.OTHER,TypeKind.VOID) &&
        "<any>" !in m.toString() && "<error>" !in m.toString() && "capture#" !in m.toString()

    private fun variable(m:TypeMirror,t:TypeParameterElement):Boolean =
        (m as? TypeVariable)?.asElement()==t

    private fun functional(m:TypeMirror,name:String,t:TypeParameterElement,trees:Trees):Boolean {
        val declared=m as? DeclaredType ?: return false
        val host=declared.asElement() as? TypeElement ?: return false
        val argument=declared.typeArguments.singleOrNull() ?: return false
        return declared.kind==TypeKind.DECLARED && host.qualifiedName.contentEquals(name) &&
            trees.getPath(host)==null && variable(argument,t)
    }
}
