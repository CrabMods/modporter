package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.net.URI
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Link the private handler, physical descriptor and actual static stock roots.
 * An import spelling or a conveniently named field is never a registration. */
internal class Forge1165ConfigPackageBindings(
    private val task: JavacTask, private val trees: Trees, private val old: Boolean,
) {
    private val context = native("net.minecraftforge.fml.ModLoadingContext")
    private val kind = native("net.minecraftforge.fml.config.ModConfig.Type")
    private val spec = native("net.minecraftforge.common.ForgeConfigSpec")
    private val parameter = if (old) spec else native("net.minecraftforge.fml.config.IConfigSpec")
    private val mod = native("net.minecraftforge.fml.common.Mod")
    private val pair = native("org.apache.commons.lang3.tuple.Pair")
    private val builder = native("net.minecraftforge.common.ForgeConfigSpec.Builder")

    private fun native(key: String) = requireNotNull(task.elements.getTypeElement(key)).also {
        require(trees.getPath(it) == null && Modifier.PUBLIC in it.modifiers)
    }
    private fun symbol(path: TreePath) = requireNotNull(trees.getElement(path))
    private fun named(e: Element, type: TypeElement) =
        e.asType().kind == TypeKind.DECLARED && (e.asType() as DeclaredType).asElement() == type
    private fun name(e: Element) = task.elements.getBinaryName(e as TypeElement).toString()
    private fun method(owner: TypeElement, key: String, size: Int, static: Boolean = false) =
        owner.enclosedElements.filterIsInstance<ExecutableElement>().single {
            it.simpleName.contentEquals(key) && it.parameters.size == size &&
                (Modifier.STATIC in it.modifiers) == static && Modifier.PUBLIC in it.modifiers
        }

    private val get = method(context, "get", 0, true)
    private val register = method(context, "registerConfig", 2)
    private val right = method(pair, "getRight", 0)
    private val configure = method(builder, "configure", 1)
    private val modId = method(mod, "value", 0)

    fun verify(units: List<CompilationUnitTree>, roles: Map<URI, List<String?>>, id: String): List<String> {
        require(named(register.parameters[0], kind) && named(register.parameters[1], parameter) &&
            register.returnType.kind == TypeKind.VOID && task.types.isSameType(get.returnType, context.asType()))
        val used = roles.filterValues { it.isNotEmpty() }
        require(used.size == 2 && used.values.all { it.size == 1 && it.first() != null })
        val definitions = used.keys.single { used.getValue(it).first()!!.startsWith("stock-declarations:") }
        val hooks = used.keys.single { used.getValue(it).first()!!.startsWith("owner-filter:") }
        val annotated = mutableListOf<TypeElement>()
        val calls = mutableListOf<TreePath>()
        val roots = mutableMapOf<Element, TreePath>()
        val fields = mutableMapOf<Element, Element>()

        fun isRegistration(e: Element?) = e?.enclosingElement == context &&
            e.simpleName.contentEquals("registerConfig")
        val scan = object : TreePathScanner<Unit, Unit>() {
            override fun visitClass(node: ClassTree, arg: Unit) {
                val type = trees.getElement(currentPath) as? TypeElement
                val annotation = type?.annotationMirrors?.singleOrNull { it.annotationType.asElement() == mod }
                if (type != null && annotation != null) {
                    require(currentPath.compilationUnit.sourceFile.toUri() == hooks && annotation.elementValues[modId]?.value == id)
                    annotated.add(type)
                }
                super.visitClass(node, arg)
            }
            override fun visitMemberReference(node: MemberReferenceTree, arg: Unit) {
                require(!isRegistration(trees.getElement(currentPath)))
                super.visitMemberReference(node, arg)
            }
            override fun visitMethodInvocation(node: MethodInvocationTree, arg: Unit) {
                val method = trees.getElement(currentPath)
                if (isRegistration(method)) {
                    require(method == register && currentPath.compilationUnit.sourceFile.toUri() == hooks)
                    calls.add(currentPath)
                }
                if (method == configure) {
                    val local = currentPath.parentPath
                    val variable = symbol(local)
                    require(currentPath.compilationUnit.sourceFile.toUri() == definitions &&
                        (local.leaf as? VariableTree)?.initializer === node && variable.kind == ElementKind.LOCAL_VARIABLE &&
                        named(variable, pair) && Modifier.FINAL in variable.modifiers &&
                        (local.parentPath.leaf as? BlockTree)?.isStatic == true)
                    require(roots.put(variable, local.parentPath) == null)
                }
                super.visitMethodInvocation(node, arg)
            }
            override fun visitAssignment(node: AssignmentTree, arg: Unit) {
                val field = trees.getElement(TreePath(currentPath, node.variable))
                if (field != null && field.kind == ElementKind.FIELD && named(field, spec)) {
                    val call = requireNotNull(node.expression as? MethodInvocationTree)
                    val select = requireNotNull(call.methodSelect as? MemberSelectTree)
                    val expression = TreePath(currentPath, call)
                    val local = symbol(TreePath(TreePath(expression, select), select.expression))
                    val line = currentPath.parentPath
                    require(select.expression is IdentifierTree && call.typeArguments.isEmpty() &&
                        symbol(expression) == right && field.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL) &&
                        currentPath.compilationUnit.sourceFile.toUri() == definitions &&
                        (line.leaf as? ExpressionStatementTree)?.expression === node &&
                        roots[local]?.leaf === line.parentPath.leaf &&
                        symbol(line.parentPath.parentPath) == field.enclosingElement)
                    require(fields.put(field, local) == null)
                }
                super.visitAssignment(node, arg)
            }
        }
        units.forEach { scan.scan(it, Unit) }
        val active = annotated.single()
        require(used.getValue(hooks).first()!!.startsWith("owner-filter:" + name(active) + "."))
        require(calls.size in 1..3 && calls.size == roots.size && fields.size == roots.size &&
            fields.values.toSet() == roots.keys)
        val bound = mutableSetOf<Element>()
        val slots = mutableSetOf<Element>()
        val result = mutableListOf(id, name(active))
        for (path in calls) {
            val call = path.leaf as MethodInvocationTree
            val select = requireNotNull(call.methodSelect as? MemberSelectTree)
            val target = TreePath(TreePath(path, select), select.expression)
            val lookup = requireNotNull(target.leaf as? MethodInvocationTree)
            val member = requireNotNull(lookup.methodSelect as? MemberSelectTree)
            require(call.typeArguments.isEmpty() && lookup.typeArguments.isEmpty() && symbol(target) == get &&
                symbol(TreePath(TreePath(target, member), member.expression)) == context)
            val line = path.parentPath
            val block = line.parentPath
            val constructor = block.parentPath
            val ctor = symbol(constructor)
            require((line.leaf as? ExpressionStatementTree)?.expression === call &&
                (constructor.leaf as? MethodTree)?.body === block.leaf &&
                ctor.kind == ElementKind.CONSTRUCTOR && ctor.enclosingElement == active)
            fun direct(index: Int): Element {
                val arg = requireNotNull(call.arguments[index] as? MemberSelectTree)
                val selection = TreePath(path, arg)
                val field = symbol(selection)
                require(symbol(TreePath(selection, arg.expression)) == field.enclosingElement)
                return field
            }
            val slot = direct(0)
            val field = direct(1)
            require(slot.kind == ElementKind.ENUM_CONSTANT && slot.enclosingElement == kind && slots.add(slot) &&
                field in fields && bound.add(field))
            result.add(slot.simpleName.toString() + ":" + name(field.enclosingElement) + "." + field.simpleName)
        }
        return result
    }
}
