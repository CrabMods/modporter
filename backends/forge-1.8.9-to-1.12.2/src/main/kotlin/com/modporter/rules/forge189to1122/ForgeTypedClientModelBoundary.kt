package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.net.URI
import java.util.Locale
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.tools.Diagnostic
import javax.tools.JavaFileObject

/**
 * Keep a separately unresolved client model key out of the constructor rewrite.
 * A String array may be mutated after construction. Even a fully lower-case
 * resource archive cannot prove the values that an arbitrary caller supplies.
 */
internal object ForgeTypedClientModelBoundary {
    const val profile = "forge1122-typed-incremental-item-factory-client-boundary-v1"
    private const val location = "net.minecraft.client.resources.model.ModelResourceLocation"
    private const val relocated = "net.minecraft.client.renderer.block.model.ModelResourceLocation"
    private const val loader = "net.minecraftforge.client.model.ModelLoader"
    private const val sideOnly = "net.minecraftforge.fml.relauncher.SideOnly"
    private const val side = "net.minecraftforge.fml.relauncher.Side"
    private const val item = "net.minecraft.item.Item"
    private const val string = "java.lang.String"

    data class Pending(val owner: String, val uri: URI, val importAt: IntRange,
                       val allocation: IntRange, val line: Int) {
        fun projection(text: String): String {
            require(text.substring(importAt) == location)
            return text.replaceRange(importAt, relocated)
        }
        fun verify(before: List<Diagnostic<out JavaFileObject>>, after: List<Diagnostic<out JavaFileObject>>) {
            fun local(errors: List<Diagnostic<out JavaFileObject>>) = errors.filter { it.source?.toUri() == uri }
            fun slots(errors: List<Diagnostic<out JavaFileObject>>) = local(errors).map {
                listOf(it.code, it.position, it.startPosition, it.endPosition, it.getMessage(Locale.ROOT))
            }
            val remaining = local(after)
            require(remaining.size == 2 && slots(before) == slots(after) &&
                remaining.count { it.position.toInt() in importAt &&
                    it.code in setOf("compiler.err.doesnt.exist", "compiler.err.cant.resolve") } == 1 &&
                remaining.count { it.position.toInt() in allocation &&
                    it.code == "compiler.err.cant.resolve.location" } == 1) {
                "Require exactly the unchanged client model import and constructor diagnostics"
            }
        }
    }

    fun prove(scope: ForgeTypedRegistryFieldPlanner.Scope, type: TypeElement, cu: CompilationUnitTree,
              cls: ClassTree): Pending {
        val trees = scope.trees
        val elements = scope.elements
        fun hold(): Nothing = throw IllegalArgumentException("Require a direct client-only ModelLoader inventory key in the unchanged constructor owner")
        fun ensure(ok: Boolean) { if (!ok) hold() }
        fun symbol(t: Tree): Element? = TreePath.getPath(cu,t)?.let(trees::getElement)
        fun span(t: Tree): IntRange {
            val from = trees.sourcePositions.getStartPosition(cu,t).toInt()
            val end = trees.sourcePositions.getEndPosition(cu,t).toInt()
            ensure(from >= 0 && end > from)
            return from until end
        }
        fun binary(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null
        fun marked(m: ExecutableElement): Boolean = m.annotationMirrors.any { a ->
            val v = a.elementValues.values.singleOrNull()?.value as? VariableElement
            binary(a.annotationType.asElement(),sideOnly) && v != null && v.simpleName.contentEquals("CLIENT") &&
                v.kind == ElementKind.ENUM_CONSTANT && binary(v.enclosingElement,side)
        }
        ensure(cu.typeDecls.singleOrNull() === cls)
        val imported = cu.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == location }
            ?.qualifiedIdentifier ?: hold()
        ensure(binary(symbol(imported),location))
        val sites = mutableListOf<Pending>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitNewClass(t: NewClassTree, p: Unit?) {
                if (!binary(symbol(t.identifier),location)) { super.visitNewClass(t,p); return }
                val constructor = symbol(t) as? ExecutableElement ?: hold()
                ensure(t.identifier is IdentifierTree && t.classBody == null && t.enclosingExpression == null &&
                    t.typeArguments.isEmpty() && constructor.parameters.map { it.asType().toString() } == listOf(string,string) &&
                    binary(constructor.enclosingElement,location) && t.arguments.size == 2 &&
                    (t.arguments.last() as? LiteralTree)?.value == "inventory")
                val access = t.arguments.first() as? ArrayAccessTree ?: hold()
                val array = symbol(access.expression) as? VariableElement ?: hold()
                val index = symbol(access.index) as? VariableElement ?: hold()
                ensure(access.expression is IdentifierTree && access.index is IdentifierTree &&
                    array.kind == ElementKind.LOCAL_VARIABLE && array.asType().toString() == "java.lang.String[]" &&
                    index.kind == ElementKind.LOCAL_VARIABLE && index.asType().toString() == "int")
                val parent = currentPath.parentPath
                val call = parent.leaf as? MethodInvocationTree ?: hold()
                val m = symbol(call) as? ExecutableElement ?: hold()
                ensure(parent.parentPath.leaf is ExpressionStatementTree && binary(m.enclosingElement,loader) &&
                    m.simpleName.contentEquals("setCustomModelResourceLocation") && Modifier.STATIC in m.modifiers &&
                    m.parameters.map { it.asType().toString() } == listOf(item,"int",location) &&
                    call.arguments.size == 3 && call.arguments.first().toString() == "this" &&
                    call.arguments[1] is IdentifierTree && symbol(call.arguments[1]) == index &&
                    call.arguments.last() === t)
                val host = generateSequence(parent) { it.parentPath }.firstOrNull {
                    it.leaf is MethodTree || it.leaf is LambdaExpressionTree || it.leaf is ClassTree
                } ?: hold()
                val method = trees.getElement(host) as? ExecutableElement ?: hold()
                ensure(method.enclosingElement == type && method.parameters.isEmpty() &&
                    method.returnType.toString() == "void" && Modifier.PUBLIC in method.modifiers &&
                    Modifier.STATIC !in method.modifiers && marked(method) &&
                    type.interfaces.any { iface ->
                        (iface as DeclaredType).asElement().enclosedElements.filterIsInstance<ExecutableElement>().any {
                            elements.overrides(method,it,type) && marked(it)
                        }
                    })
                val area = span(t.identifier)
                sites += Pending(type.qualifiedName.toString(),cu.sourceFile.toUri(),span(imported),area,
                    cu.lineMap.getLineNumber(area.first.toLong()).toInt())
                super.visitNewClass(t,p)
            }
        }.scan(TreePath.getPath(cu,cls),Unit)
        return sites.singleOrNull() ?: hold()
    }
}
