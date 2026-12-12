package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreeScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Prove one exact source-declared (Block) constructor, never a dynamic Class lookup. */
internal class ForgeTypedItemFactory(private val scope: ForgeTypedRegistryFieldPlanner.Scope,
                                     private val clientOwner: Boolean = false) {
    companion object {
        const val profile = "forge1122-typed-incremental-direct-item-factories-v1"
        const val api = ForgeTypedBlockRegistration.helper + ".Factory"
        private const val block = "net.minecraft.block.Block"
        private const val item = "net.minecraft.item.ItemBlock"
        private const val stack = "net.minecraft.item.ItemStack"
        private const val string = "java.lang.String"
        private val safePattern = Regex("[a-zA-Z0-9_.-]{1,96}")
    }
    data class Binding(val type: String, val witness: String, val contracts: List<String>,
                       val pending: ForgeTypedClientModelBoundary.Pending?) {
        fun expression() = "new $api() { @Override public $item create($block fresh) { return new $type(fresh); } }"
    }

    private val unit = scope.unit
    private val trees = scope.trees
    private val elements = scope.elements
    private fun fail(at: Tree): Nothing {
        val pos = trees.sourcePositions.getStartPosition(unit, at)
        throw ForgeTypedRegistryFieldPlanner.HeldField(scope.file, unit.lineMap.getLineNumber(pos).toInt(),
            "Require a direct public nonthrowing ItemBlock(Block) source declaration and the same selected constructor")
    }
    private fun check(at: Tree, ok: Boolean) { if (!ok) fail(at) }
    private fun element(t: Tree, cu: CompilationUnitTree = unit): Element? =
        TreePath.getPath(cu, t)?.let(trees::getElement)
    private fun binary(e: Element?, name: String) = e is TypeElement &&
        e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
    private fun bound(t: Tree, owner: String, method: String, args: List<String>, result: String, cu: CompilationUnitTree): Boolean {
        val m = element(t,cu) as? ExecutableElement ?: return false
        return binary(m.enclosingElement,owner) && m.simpleName.contentEquals(method) && !m.isVarArgs &&
            Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers &&
            m.parameters.map { it.asType().toString() } == args && m.returnType.toString() == result
    }

    /** A source-owned object field chain. Keep both reads, even if the final String is mutable. */
    fun field(t: MemberSelectTree): String {
        val middle = t.expression as? MemberSelectTree ?: fail(t)
        val id = middle.expression as? IdentifierTree ?: fail(t)
        val top = element(id) as? TypeElement ?: fail(t)
        val ref = element(middle) as? VariableElement ?: fail(t)
        val owner = (ref.asType() as? DeclaredType)?.asElement() as? TypeElement ?: fail(t)
        val value = element(t) as? VariableElement ?: fail(t)
        check(t, listOf(top,owner).all { it.nestingKind == NestingKind.TOP_LEVEL &&
            it.typeParameters.isEmpty() && trees.getPath(it) != null } &&
            ref.kind == ElementKind.FIELD && ref.enclosingElement == top && Modifier.STATIC in ref.modifiers &&
            Modifier.FINAL in ref.modifiers && value.kind == ElementKind.FIELD && value.enclosingElement == owner &&
            Modifier.STATIC !in value.modifiers && binary((value.asType() as? DeclaredType)?.asElement(),string) &&
            id.name == top.simpleName && middle.identifier == ref.simpleName && t.identifier == value.simpleName)
        return "field:${top.qualifiedName}.${ref.simpleName}/${owner.qualifiedName}.${value.simpleName}"
    }

    fun fromLiteral(at: MemberSelectTree, host: TypeElement): Binding {
        val id = at.expression as? IdentifierTree ?: fail(at)
        val type = element(id) as? TypeElement ?: fail(at)
        check(at, id.name == type.simpleName && at.identifier.contentEquals("class") && trees.getPath(type) != null)
        // No renumbering of existing local or anonymous types in this compilation host.
        val root = trees.getTree(host) ?: fail(at)
        object : TreeScanner<Unit, Unit>() {
            override fun visitClass(t: ClassTree, p: Unit?) {
                if (t !== root) fail(at)
                super.visitClass(t,p)
            }
        }.scan(root,Unit)
        return prove(at,type,null)
    }

    fun fromAdapter(at: ExpressionTree): Binding {
        val allocation = at as? NewClassTree ?: fail(at)
        val body = allocation.classBody ?: fail(at)
        val callback = body.members.filterIsInstance<MethodTree>().singleOrNull {
            it.name.contentEquals("create")
        } ?: fail(at)
        val m = element(callback) as? ExecutableElement ?: fail(at)
        val carrier = m.enclosingElement as? TypeElement ?: fail(at)
        val apiType = elements.getTypeElement(api) ?: fail(at)
        val contract = apiType.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
            it.simpleName.contentEquals("create") && it.parameters.map { p -> p.asType().toString() } == listOf(block) &&
                it.returnType.toString() == item
        } ?: fail(at)
        check(at, binary(apiType,api) && binary(element(allocation.identifier),api) &&
            carrier.nestingKind == NestingKind.ANONYMOUS && elements.overrides(m,contract,carrier) &&
            m.parameters.map { it.asType().toString() } == listOf(block) && m.returnType.toString() == item &&
            allocation.arguments.isEmpty() && allocation.enclosingExpression == null)
        val ret = callback.body?.statements?.singleOrNull() as? ReturnTree ?: fail(at)
        val call = ret.expression as? NewClassTree ?: fail(at)
        val fresh = call.arguments.singleOrNull() as? IdentifierTree ?: fail(at)
        val constructor = element(call) as? ExecutableElement ?: fail(at)
        val type = constructor.enclosingElement as? TypeElement ?: fail(at)
        check(at, call.classBody == null && call.enclosingExpression == null && element(fresh) == m.parameters.single())
        return prove(at,type,constructor)
    }

    private fun prove(at: Tree, type: TypeElement, selected: ExecutableElement?): Binding {
        val path = trees.getPath(type) ?: fail(at)
        val cu = path.compilationUnit
        val cls = path.leaf as? ClassTree ?: fail(at)
        val parent = (type.superclass as? DeclaredType)?.asElement() as? TypeElement ?: fail(at)
        check(at, type.kind == ElementKind.CLASS && type.nestingKind == NestingKind.TOP_LEVEL &&
            Modifier.PUBLIC in type.modifiers && Modifier.ABSTRACT !in type.modifiers &&
            type.typeParameters.isEmpty() && (clientOwner || type.interfaces.isEmpty()) && type.annotationMirrors.isEmpty() &&
            binary(parent,item) && !elements.getPackageOf(type).isUnnamed && '$' !in type.qualifiedName.toString())
        // An interface with defaults can initialize before the constructor. A pure source
        // contract has no fields, initializers, parents, default methods or static methods.
        val contracts = type.interfaces.map { candidate ->
            val api = (candidate as? DeclaredType)?.asElement() as? TypeElement ?: fail(at)
            check(at, api.kind == ElementKind.INTERFACE && api.nestingKind == NestingKind.TOP_LEVEL &&
                Modifier.PUBLIC in api.modifiers && trees.getPath(api) != null && api.annotationMirrors.isEmpty() &&
                api.typeParameters.isEmpty() && api.interfaces.isEmpty() &&
                api.enclosedElements.all { member ->
                    member.kind == ElementKind.METHOD && Modifier.ABSTRACT in member.modifiers &&
                        Modifier.STATIC !in member.modifiers && Modifier.DEFAULT !in member.modifiers
                })
            api.qualifiedName.toString()
        }
        val ctor = type.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
            it.kind == ElementKind.CONSTRUCTOR && it.parameters.map { v -> v.asType().toString() } == listOf(block)
        } ?: fail(at)
        check(at, (selected == null || ctor == selected) && Modifier.PUBLIC in ctor.modifiers &&
            !ctor.isVarArgs && ctor.typeParameters.isEmpty() && ctor.thrownTypes.isEmpty() &&
            ctor.annotationMirrors.isEmpty() && binary((ctor.parameters.single().asType() as? DeclaredType)?.asElement(),block))
        val methods = elements.getAllMembers(parent).filterIsInstance<ExecutableElement>()
        for (member in cls.members) when (member) {
            is VariableTree -> {
                val f = element(member,cu) as? VariableElement ?: fail(at)
                check(at, member.initializer == null && Modifier.STATIC !in f.modifiers &&
                    Modifier.VOLATILE !in f.modifiers && f.annotationMirrors.isEmpty())
            }
            is MethodTree -> {
                val declared = element(member,cu) as? ExecutableElement ?: fail(at)
                if (declared.kind == ElementKind.METHOD && methods.any { elements.overrides(declared,it,type) }) {
                    check(at, pureName(member,declared,cu,type))
                }
            }
            else -> fail(at)
        }
        val statements = trees.getTree(ctor)?.body?.statements ?: fail(at)
        check(at, statements.size in 1..2)
        val base = (statements.first() as? ExpressionStatementTree)?.expression as? MethodInvocationTree ?: fail(at)
        val b = base.arguments.singleOrNull() as? IdentifierTree ?: fail(at)
        check(at, base.methodSelect.toString() == "super" && element(b,cu) == ctor.parameters.single() &&
            bound(base,item,"<init>",listOf(block),"void",cu))
        var proof = "super"
        if (statements.size == 2) {
            val assign = (statements.last() as? ExpressionStatementTree)?.expression as? AssignmentTree ?: fail(at)
            val field = element(assign.variable,cu) as? VariableElement ?: fail(at)
            val lhs = assign.variable
            check(at, field.kind == ElementKind.FIELD && field.enclosingElement == type &&
                (lhs is IdentifierTree || lhs is MemberSelectTree && lhs.expression.toString() == "this"))
            val rhs = assign.expression
            val role = when {
                rhs is IdentifierTree && element(rhs,cu) == ctor.parameters.single() && field.asType().toString() == block -> "self"
                rhs.kind == Tree.Kind.NULL_LITERAL && field.asType().toString() == "java.lang.String[]" -> "empty"
                else -> fail(at)
            }
            proof += "/${field.simpleName}:$role"
        }
        val pending = if (contracts.isNotEmpty() && selected == null)
            ForgeTypedClientModelBoundary.prove(scope, type, cu, cls) else null
        return Binding(type.qualifiedName.toString(),proof,contracts,pending)
    }

    private fun pureName(ast: MethodTree, method: ExecutableElement, cu: CompilationUnitTree, type: TypeElement): Boolean {
        if (!method.simpleName.contentEquals("getUnlocalizedName") || method.returnType.toString() != string ||
            Modifier.PUBLIC !in method.modifiers || Modifier.SYNCHRONIZED in method.modifiers) return false
        val ret = ast.body?.statements?.singleOrNull() as? ReturnTree ?: return false
        val call = ret.expression as? MethodInvocationTree ?: return false
        if (method.parameters.map { it.asType().toString() } == listOf(stack)) {
            val noArg = element(call,cu) as? ExecutableElement ?: return false
            return call.arguments.isEmpty() && call.methodSelect is IdentifierTree && noArg.enclosingElement == type &&
                noArg.simpleName.contentEquals("getUnlocalizedName") && noArg.parameters.isEmpty()
        }
        if (method.parameters.isNotEmpty()) return false
        val upstream = if (call.arguments.isEmpty()) call else {
            if (!bound(call,string,"replaceFirst",listOf(string,string),string,cu) ||
                call.arguments.size != 2 || !call.arguments.all { p ->
                    val literal = (p as? LiteralTree)?.value as? String
                    literal != null && safePattern.matches(literal)
                }) return false
            (call.methodSelect as? MemberSelectTree)?.expression as? MethodInvocationTree ?: return false
        }
        return upstream.arguments.isEmpty() && (upstream.methodSelect as? MemberSelectTree)?.expression?.toString() == "super" &&
            bound(upstream,item,"getUnlocalizedName",emptyList(),string,cu)
    }
}
