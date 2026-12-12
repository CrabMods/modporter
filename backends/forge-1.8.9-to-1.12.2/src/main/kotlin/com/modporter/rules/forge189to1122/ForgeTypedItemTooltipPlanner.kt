package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/**
 * Keep the old Java overload for direct calls. Install a distinct client-only override using
 * the same body and dynamic super chain. Never approximate an absent player, read a new flag,
 * or introduce the target ItemBlock -> Block delegation where the old body had none.
 */
internal object ForgeTypedItemTooltipPlanner {
    private const val item = "net.minecraft.item.Item"
    private const val itemBlock = "net.minecraft.item.ItemBlock"
    private const val stack = "net.minecraft.item.ItemStack"
    private const val player = "net.minecraft.entity.player.EntityPlayer"
    private const val world = "net.minecraft.world.World"
    private const val flag = "net.minecraft.client.util.ITooltipFlag"
    private const val side = "net.minecraftforge.fml.relauncher.Side"
    private const val sideOnly = "net.minecraftforge.fml.relauncher.SideOnly"
    private const val callback = "addInformation"
    private const val overrideType = "java.lang.Override"
    private val compiler = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(item,"item tooltip",emptyList()))

    private data class Slot(val base: String, val parent: String?, val list: String, val body: List<String>,
                            val parameters: List<String>, val rendered: String)
    private data class UnitProof(
        val edits: ForgeTypedRegistryFieldPlanner.Prepared?,
        val direct: Map<String,Slot>, val native: Map<String,Slot>, val surrounding: List<String>
    )
    private fun signature(m: ExecutableElement, current: Boolean): Boolean {
        val p = m.parameters.map { it.asType().toString() }
        return m.simpleName.contentEquals(callback) && p.size == 4 && p[0] == stack &&
            p[1] == (if (current) world else player) &&
            p[2] in setOf("java.util.List", "java.util.List<java.lang.String>") &&
            p[3] == (if (current) flag else "boolean") && m.returnType.toString() == "void" &&
            !m.isVarArgs && m.typeParameters.isEmpty()
    }

    fun prepare(source: Map<Path,String>, old: List<Path>, target: List<Path>): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(source.values.none { "\\u" in it }) { "Unicode escapes outside the client tooltip proof" }
        fun graph(text: Map<Path,String>, current: Boolean) =
            compiler.analyze(text, if (current) target else old, if (current) "target" else "old") { units ->
                units.associate { it.file to inspect(ForgeTypedTooltipSupport(it, text.getValue(it.file), current)) }
            }
        val left = try { graph(source, false) }
        catch (e: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            if (source.values.none { flag in it }) throw e
            val again = graph(source, true)
            if (again.values.none { it.direct.isNotEmpty() } || again.values.any { it.direct != it.native }) throw e
            return emptyList()
        }
        if (left.values.none { it.direct.isNotEmpty() }) return emptyList()
        val roots = left.values.flatMap { it.direct.keys }.toSet()
        val pending = left.values.flatMap { it.direct.values }.mapNotNull { it.parent }
        require(pending.all { it in roots }) { "A client tooltip superclass is not part of the supplied source graph" }
        val plan = left.values.mapNotNull { it.edits }
        val after = source + plan.associate { it.file to it.text }
        val right = graph(after, true)
        for ((p, original) in left) {
            val staged = right.getValue(p)
            if (original.direct != staged.direct || staged.native != original.direct ||
                original.surrounding != staged.surrounding) {
                throw ForgeTypedRegistryFieldPlanner.HeldField(p, 1, "Tooltip dispatch, support owner or surrounding overload changed")
            }
        }
        return plan
    }

    private fun inspect(s: ForgeTypedTooltipSupport): UnitProof = with(s) {
        inspect()
        val direct = linkedMapOf<String,Slot>()
        val native = linkedMapOf<String,Slot>()
        val surrounding = mutableListOf<String>()
        val trees = scope.trees
        val elements = scope.elements
        val anchor = requireNotNull(elements.getTypeElement(item))
        val inherited = anchor.enclosedElements.filterIsInstance<ExecutableElement>().single {
            signature(it, target)
        }
        require(binary(anchor, item) && Modifier.PUBLIC in inherited.modifiers && Modifier.STATIC !in inherited.modifiers)
        fun edge(m: ExecutableElement): String {
            val prefix = if (trees.getPath(m) != null) "source/" else "binary/"
            val params = m.parameters.joinToString(",") { logical(it.asType().toString()) }
            return prefix + logical(owner(m.enclosingElement)) + "." + m.simpleName.toString() +
                "(" + params + "):" + logical(m.returnType.toString()) + "/" + m.isVarArgs
        }
        fun location(m: MethodTree, type: TypeElement): Pair<String,String?> {
            var t = type
            var parent: String? = null
            while (trees.getPath(t) != null) {
                check(m, t.nestingKind == NestingKind.TOP_LEVEL && t.kind == ElementKind.CLASS &&
                    t.typeParameters.isEmpty() && t.interfaces.isEmpty(), "Expected ordinary top-level source Item classes")
                t = (t.superclass as? DeclaredType)?.asElement() as? TypeElement ?: reject(m, "Missing Item superclass")
                if (trees.getPath(t) != null && t.enclosedElements.filterIsInstance<ExecutableElement>().any { signature(it,false) }) {
                    if (parent == null) parent = owner(t)
                }
            }
            check(m, binary(t,item) || binary(t,itemBlock), "Unverified binary superclass for Item tooltip")
            return owner(t) to parent
        }
        fun requireClient(m: MethodTree, e: ExecutableElement) {
            val annotations = e.annotationMirrors
            val a = annotations.singleOrNull { binary(it.annotationType.asElement(),sideOnly) }
                ?: reject(m, "The added ITooltipFlag method needs verified @SideOnly(CLIENT)")
            val value = a.elementValues.values.singleOrNull()?.value as? VariableElement
            check(m, value != null && value.kind == ElementKind.ENUM_CONSTANT &&
                binary(value.enclosingElement, side) && value.simpleName.contentEquals("CLIENT") &&
                annotations.all { binary(it.annotationType.asElement(), sideOnly) || binary(it.annotationType.asElement(), overrideType) },
                "Unexpected callback annotation or side")
        }
        fun visitSlot(node: MethodTree) {
            val e = symbol(node) as? ExecutableElement ?: reject(node,"Missing callback symbol")
            val type = e.enclosingElement as? TypeElement ?: reject(node, "Missing callback owner")
            val modern = target && signature(e,true)
            val body = node.body ?: reject(node,"No callback body")
            check(node, (modern || signature(e,false)) && e.modifiers == setOf(Modifier.PUBLIC) &&
                e.thrownTypes.isEmpty() && node.receiverParameter == null &&
                node.parameters.all { it.modifiers.annotations.isEmpty() && it.modifiers.flags.isEmpty() },
                "Tooltip overload, receiver or modifiers are outside the family")
            if (!target || modern)
                check(node,elements.overrides(e,inherited,type),"Not the actual Item tooltip override")
            val (base,parent) = location(node,type)
            requireClient(node,e)
            val trace = mutableListOf<String>()
            val forwards = mutableSetOf<Tree>()
            val args = e.parameters
            val listType = args[2].asType().toString()
            fun field(t: Tree, e: VariableElement) {
                val host = e.enclosingElement
                // The legacy field is public final; in the target it is protected final.
                // Only a read through the implicit subclass receiver keeps the same scope.
                val ownBlock = t is IdentifierTree && base == itemBlock && binary(host,itemBlock) &&
                    e.simpleName.contentEquals("block") && e.asType().toString() == "net.minecraft.block.Block" &&
                    Modifier.FINAL in e.modifiers && Modifier.STATIC !in e.modifiers
                check(t, e.simpleName.toString() in setOf("this", "super") || trees.getPath(host) != null ||
                    logical(owner(host)) == "<formatting>" || ownBlock, "Unsupported binary field in tooltip callback")
                trace += logical(owner(host)) + "." + e.simpleName.toString() + ":" + logical(e.asType().toString())
            }
            fun supported(t: MethodInvocationTree, m: ExecutableElement): Boolean {
                if (trees.getPath(m) != null) return true
                val host = owner(m.enclosingElement)
                val select = t.methodSelect as? MemberSelectTree ?: return false
                return when (logical(host)) {
                    stack -> m.simpleName.toString() in setOf("getItem", "getItemDamage") &&
                        t.arguments.isEmpty() && select.expression is IdentifierTree && symbol(select.expression) == args[0]
                    "java.util.List" -> m.simpleName.contentEquals("add") && t.arguments.size == 1 &&
                        select.expression is IdentifierTree && symbol(select.expression) == args[2]
                    "java.lang.String" -> m.simpleName.contentEquals("equals") && t.arguments.size == 1
                    "<translation>", "<formatting>" -> true // independently constrained by support inspection
                    else -> false
                }
            }
            object : TreePathScanner<Unit,Unit>() {
                override fun visitIdentifier(t: IdentifierTree, u: Unit?) {
                    val ref = trees.getElement(currentPath)
                    if (ref == args[1] || ref == args[3]) {
                        check(t, t in forwards, "A player or flag is observed rather than forwarded unchanged")
                    }
                    if (ref is VariableElement && ref.kind.isField)
                        field(t,ref)
                    super.visitIdentifier(t,u)
                }
                override fun visitMemberSelect(t: MemberSelectTree, u: Unit?) {
                    val ref = trees.getElement(currentPath)
                    if (ref is VariableElement && ref.kind.isField) field(t,ref)
                    super.visitMemberSelect(t,u)
                }
                override fun visitNewClass(t: NewClassTree, u: Unit?) = reject(t, "No object construction in tooltip callback")
                override fun visitMethodInvocation(t: MethodInvocationTree, u: Unit?) {
                    val m = trees.getElement(currentPath) as? ExecutableElement ?: reject(t, "Missing callback invocation")
                    if (m.simpleName.contentEquals(callback)) {
                        val select = t.methodSelect as? MemberSelectTree ?: reject(t, "Indirect tooltip recursion")
                        val receiver = select.expression as? IdentifierTree
                        check(t, parent != null && receiver?.name?.contentEquals("super") == true &&
                            signature(m,modern) && trees.getPath(m) != null && owner(m.enclosingElement) == parent &&
                            t.typeArguments.isEmpty() && t.arguments.size == 4 &&
                            t.arguments.indices.all { i -> t.arguments[i] is IdentifierTree && symbol(t.arguments[i]) == args[i] },
                            "Only an exact super call to the attributed source callback is supported")
                        forwards += t.arguments[1]
                        forwards += t.arguments[3]
                        trace += "super/$parent"
                    } else {
                        check(t, supported(t,m), "Unsupported binary call or unproved stack in tooltip")
                        trace += edge(m)
                    }
                    super.visitMethodInvocation(t,u)
                }
                override fun visitMemberReference(t: MemberReferenceTree, u: Unit?) = reject(t,"Method reference in tooltip")
                override fun visitLambdaExpression(t: LambdaExpressionTree, u: Unit?) = reject(t,"Lambda in tooltip")
                override fun visitClass(t: ClassTree, u: Unit?) = reject(t,"Local class in tooltip")
            }.scan(path(body), null)
            val names = args.map { it.simpleName.toString() }
            val copy = render(start(body),end(body))
            val record = Slot(base,parent,listType,trace,names,copy)
            val bindings = if (modern) native else direct
            check(node, bindings.put(owner(type),record) == null, "Two callbacks have the same owner and role")
            if (target) return
            if (parent == null) {
                val oldOverride = node.modifiers.annotations.singleOrNull { binary(symbol(it.annotationType), overrideType) }
                if (oldOverride != null) {
                    val text = source.substring(start(oldOverride), end(oldOverride))
                    check(oldOverride, text == "@Override" || text == "@java.lang.Override", "Noncanonical override annotation")
                    patch(oldOverride,text,"")
                }
            }
            val newline = if ("\r\n" in source) "\r\n" else "\n"
            val margin = source.substring(0,start(node)).substringAfterLast('\n').takeWhile { it == ' ' || it == '\t' }
            val header = listOf("@java.lang.Override", "@$sideOnly($side.CLIENT)",
                "public void $callback($stack " + names[0] + ", $world " + names[1] +
                    ", $listType " + names[2] + ", $flag " + names[3] + ") ")
            val method = newline + newline + margin + header.joinToString(newline + margin) + copy
            edits += ForgeTypedTooltipSupport.Edit(end(node),end(node),method)
            lines += line(node)
        }

        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, u: Unit?) = Unit
            override fun visitMethod(node: MethodTree, u: Unit?) {
                if (node.name.contentEquals(callback)) visitSlot(node)
                else super.visitMethod(node,u)
            }
            override fun visitMethodInvocation(node: MethodInvocationTree, u: Unit?) {
                val m = trees.getElement(currentPath) as? ExecutableElement ?: reject(node, "Unattributed call")
                check(node, !m.simpleName.contentEquals(callback),
                    "A direct caller may supply an empty or unregistered stack outside the client callback contract")
                surrounding += edge(m)
                super.visitMethodInvocation(node,u)
            }
            override fun visitNewClass(node: NewClassTree, u: Unit?) {
                val m = trees.getElement(currentPath) as? ExecutableElement ?: reject(node, "Unattributed construction")
                surrounding += edge(m)
                super.visitNewClass(node,u)
            }
            override fun visitMemberReference(node: MemberReferenceTree, u: Unit?) {
                check(node, !node.name.contentEquals(callback), "Unverified tooltip method reference")
                super.visitMemberReference(node,u)
            }
        }.scan(scope.unit,null)
        if (target) check(scope.unit, native == direct, "Missing or unpaired target tooltip override")
        val plan = if (target || edits.isEmpty()) null else ForgeTypedRegistryFieldPlanner.Prepared(
            scope.file, render(0, source.length), lines.sorted())
        UnitProof(plan,direct,native,surrounding)
    }
}
