package com.modporter.rules.forge1165to1182

import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeVariable

/** Only outputs consumed directly from a pinned native sided factory. */
internal object Forge1165NativeInteractionContracts {
    enum class Contract(
        val oldOwner: String,
        val newOwner: String,
        val oldFactory: String,
        val oldConsumer: String,
        val newConsumer: String,
    ) {
        PAYLOAD("net.minecraft.util.ActionResult", "net.minecraft.world.InteractionResultHolder",
            "func_233538_a_", "getResult", "getObject"),
        SWING("net.minecraft.util.ActionResultType", "net.minecraft.world.InteractionResult",
            "func_233537_a_", "isSuccess", "shouldSwing");

        fun owner(old: Boolean) = if (old) oldOwner else newOwner
        fun factory(old: Boolean) = if (old) oldFactory else "sidedSuccess"
        fun consumer(old: Boolean) = if (old) oldConsumer else newConsumer

        fun matches(method: ExecutableElement?, trees: Trees, old: Boolean, factory: Boolean): Boolean {
            if (method == null) return false
            val owner = method.enclosingElement as? TypeElement ?: return false
            if (!owner.qualifiedName.contentEquals(owner(old)) || trees.getPath(owner) != null ||
                trees.getPath(method) != null || Modifier.PUBLIC !in method.modifiers ||
                (Modifier.STATIC in method.modifiers) != factory || method.isVarArgs ||
                !method.simpleName.contentEquals(if (factory) this.factory(old) else consumer(old))) return false
            if (owner.kind != (if (this == SWING) ElementKind.ENUM else ElementKind.CLASS)) return false

            if (!factory) {
                if (method.parameters.isNotEmpty() || method.typeParameters.isNotEmpty()) return false
                if (this == SWING) return method.returnType.kind == TypeKind.BOOLEAN
                return (method.returnType as? TypeVariable)?.asElement() == owner.typeParameters.singleOrNull()
            }

            val result = method.returnType as? DeclaredType ?: return false
            if (result.asElement() != owner || method.parameters.lastOrNull()?.asType()?.kind != TypeKind.BOOLEAN)
                return false
            if (this == SWING)
                return method.typeParameters.isEmpty() && result.typeArguments.isEmpty() && method.parameters.size == 1

            val type = method.typeParameters.singleOrNull() ?: return false
            return method.parameters.size == 2 &&
                (result.typeArguments.singleOrNull() as? TypeVariable)?.asElement() == type &&
                (method.parameters[0].asType() as? TypeVariable)?.asElement() == type &&
                type.bounds.singleOrNull()?.toString() == "java.lang.Object"
        }
    }

    data class Chain(
        val contract: Contract,
        val inner: MethodInvocationTree,
        val factorySelector: MemberSelectTree,
        val consumerSelector: MemberSelectTree,
    )

    fun directChain(path: TreePath, trees: Trees, old: Boolean): Chain? {
        val outer = path.leaf as? MethodInvocationTree ?: return null
        val consumer = outer.methodSelect as? MemberSelectTree ?: return null
        val inner = consumer.expression as? MethodInvocationTree ?: return null
        val factory = inner.methodSelect as? MemberSelectTree ?: return null
        if (outer.typeArguments.isNotEmpty() || inner.typeArguments.isNotEmpty() || outer.arguments.isNotEmpty()) return null
        val consumed = trees.getElement(path) as? ExecutableElement
        val contract = binaryOwner(consumed,old) ?: return null
        if (!contract.matches(consumed,trees,old,factory=false)) return null
        val innerPath = TreePath(TreePath(path,consumer),inner)
        val innerResolution = trees.getElement(innerPath) as? ExecutableElement
        if (!contract.matches(innerResolution,trees,old,factory=true)) return null
        val qualifier = trees.getElement(TreePath(TreePath(innerPath,factory),factory.expression)) as? TypeElement ?: return null
        if (!qualifier.qualifiedName.contentEquals(contract.owner(old)) || trees.getPath(qualifier) != null) return null
        if (inner.arguments.any {
            val kind = trees.getTypeMirror(TreePath(innerPath,it))?.kind
            kind == null || kind in setOf(TypeKind.ERROR,TypeKind.NONE,TypeKind.OTHER,TypeKind.VOID)
        }) return null
        return Chain(contract,inner,factory,consumer)
    }

    fun binaryOwner(method: ExecutableElement?, old: Boolean): Contract? =
        (method?.enclosingElement as? TypeElement)?.let { owner ->
            Contract.entries.singleOrNull { owner.qualifiedName.contentEquals(it.owner(old)) }
        }

    // Matched while scanning so a naked legacy factory cannot slip through because
    // another invocation in its source file has a closed native consumer.
    fun trackedConsumer(name: String) = name in setOf("getResult","getType","isSuccess","isSuccessOrConsume")
}
