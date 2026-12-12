package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.ExecutableType

/** Three different 2318 contracts. Never infer the old numeric id from the target registry. */
internal object ForgeTypedBlockKeys {
    const val profile = "forge1122-typed-incremental-block-keys-v1"
    const val module = "forge1122-native-block-keys-runtime/1"
    const val sha = "62f478fe2dc733f6efde3bc6d5230a0fba6f51a54d3ab79fd9be973d10ec2f77"
    const val prefix = "blockKey|"
    const val helper = "com.modporter.runtime.forge1122.registry.NativeBlockKeys"
    const val abi = "forge1122-native-block-keys/1"
    private const val block = "net.minecraft.block.Block"
    private const val string = "java.lang.String"
    private const val location = "net.minecraft.util.ResourceLocation"
    private const val registry = "net.minecraftforge.fml.common.registry.GameRegistry"
    private const val data = "net.minecraftforge.fml.common.registry.GameData"
    private const val controlled = "net.minecraftforge.fml.common.registry.FMLControlledNamespacedRegistry"

    data class Site(val from: Int, val to: Int, val line: Int, val role: String, val binding: String)

    fun replacement(role: String): String {
        val parts = role.removePrefix(prefix).split('|')
        return when (val op = parts[0]) {
            "import" -> helper
            "type" -> string
            "find", "parse", "name" -> {
                val owner = if (op == "name") helper.substringAfterLast('.') else helper
                val args = parts.drop(2).joinToString(", ")
                "$owner.$op(\"$abi\", \"" + parts[1] + "\", $args)"
            }
            else -> error("Unknown block lookup contract")
        }
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean,
                inputs: Forge189BlockRegistryInputs): List<Site> {
        val (file, unit, trees) = scope
        require(!old || "modporter_block_keys_1122" !in text && helper !in text) {
            "Competing block key runtime declaration"
        }
        val sites = mutableListOf<Site>()
        val allowedRoots = mutableSetOf<Tree>()
        var imported: Tree? = null
        var reverseReads = 0
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(
            file, line(t), "Expected an attributed legacy block lookup or a closed reverse-key string read")
        fun expect(t: Tree, valid: Boolean) { if (!valid) hold(t) }
        fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t)
        fun symbol(t: Tree) = trees.getElement(path(t)) ?: hold(t)
        fun native(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null
        fun typed(t: Tree, name: String): Boolean {
            val type = trees.getTypeMirror(path(t)) as? DeclaredType ?: return false
            return native(type.asElement(), name) && type.typeArguments.isEmpty()
        }
        fun exact(t: Tree, content: String) {
            val a = start(t)
            val b = end(t)
            expect(t, a >= 0 && b in (a + 1)..text.length && text.substring(a, b) == content)
        }
        fun add(t: Tree, role: String, binding: String) {
            if (!old) exact(t, replacement(role))
            sites += Site(start(t), end(t), line(t), role, binding)
        }
        fun operation(m: ExecutableElement?): String? {
            if (m == null) return null
            val owner = m.enclosingElement
            val name = m.simpleName.toString()
            if (!old) return if (native(owner, helper)) name else null
            return when {
                native(owner, registry) && name == "findBlock" -> "find"
                native(owner, block) && name == "getBlockFromName" -> "parse"
                native(owner, controlled) && name == "getNameForObject" -> "name"
                else -> null
            }
        }
        fun check(t: MethodInvocationTree, p: TreePath, m: ExecutableElement, op: String) {
            val select = t.methodSelect as? MemberSelectTree ?: hold(t)
            val reverse = op == "name"
            val types = when (op) {
                "find" -> listOf(string, string)
                "parse" -> listOf(string)
                "name" -> listOf(block)
                else -> hold(t)
            }
            val result = if (!reverse) block else if (old) location else string
            // Observe the *instantiated* I -> Block, not the erased Object bridge.
            val signature = trees.getTypeMirror(path(select)) as? ExecutableType ?: hold(t)
            val formals = if (old) types else listOf(string, string) + types
            expect(t, t.typeArguments.isEmpty() && !m.isVarArgs && m.typeParameters.isEmpty() &&
                m.modifiers == (if (old && reverse) setOf(Modifier.PUBLIC) else setOf(Modifier.PUBLIC, Modifier.STATIC)) &&
                signature.parameterTypes.map { it.toString() } == formals && signature.returnType.toString() == result &&
                t.arguments.size == formals.size && typed(t, result))
            val method = generateSequence(p.parentPath) { it.parentPath }.firstOrNull {
                it.leaf is MethodTree || it.leaf is LambdaExpressionTree || it.leaf is ClassTree
            } ?: hold(t)
            val host = trees.getElement(method) as? ExecutableElement ?: hold(t)
            val owner = host.enclosingElement as? TypeElement ?: hold(t)
            expect(t, method.leaf is MethodTree && owner.nestingKind == NestingKind.TOP_LEVEL &&
                owner.typeParameters.isEmpty() && host.typeParameters.isEmpty() && !host.isVarArgs)
            val edges = mutableListOf<String>()
            fun variable(arg: ExpressionTree, kind: String, field: Boolean): String {
                val ref = symbol(arg) as? VariableElement ?: hold(arg)
                val name = ref.simpleName.toString()
                val explicit = arg is MemberSelectTree && arg.expression is IdentifierTree &&
                    (arg.expression as IdentifierTree).name.contentEquals("this")
                expect(arg, ref.asType().toString() == kind)
                if (ref.kind == ElementKind.FIELD) {
                    expect(arg, field && (explicit || arg is IdentifierTree) && ref.enclosingElement == owner &&
                        ref.modifiers - Modifier.FINAL == setOf(Modifier.PRIVATE))
                } else {
                    expect(arg, arg is IdentifierTree && ref.enclosingElement == host &&
                        ref.kind in setOf(ElementKind.PARAMETER, ElementKind.LOCAL_VARIABLE))
                }
                val value = if (explicit) "this.$name" else name
                exact(arg, value)
                edges += listOf(ref.kind, name, kind, host.parameters.indexOf(ref)).joinToString("/")
                return value
            }

            val args = t.arguments.takeLast(types.size).mapIndexed { n, arg ->
                expect(arg, typed(arg, types[n]))
                if (!reverse && arg is ArrayAccessTree) {
                    val array = variable(arg.expression, "$string[]", false)
                    val i = (arg.index as? LiteralTree)?.value as? Int ?: hold(arg)
                    expect(arg, i >= 0)
                    "$array[$i]".also { exact(arg, it) }
                } else variable(arg, types[n], reverse)
            }
            val role = "$prefix$op|" + inputs.pair + "|" + args.joinToString("|")
            val root = select.expression
            if (!old) {
                expect(t, native(symbol(root), helper) && (t.arguments[0] as? LiteralTree)?.value == abi &&
                    (t.arguments[1] as? LiteralTree)?.value == inputs.pair)
                allowedRoots += root
            } else if (!reverse) {
                val required = if (op == "find") registry else block
                expect(t, native(symbol(root), required))
                val qualifier = if (root is IdentifierTree) required.substringAfterLast('.') else required
                val separator = if (args.size == 1) "" else text.substring(end(t.arguments[0]), start(t.arguments[1]))
                expect(t, args.size == 1 || separator.matches(Regex("[ \\t]*,[ \\t]*")))
                exact(t, "$qualifier." + m.simpleName + "(" + args.joinToString(separator) + ")")
            } else {
                val source = root as? MethodInvocationTree ?: hold(t)
                val producer = symbol(source) as? ExecutableElement ?: hold(t)
                val qualifier = (source.methodSelect as? MemberSelectTree)?.expression ?: hold(t)
                expect(t, native(symbol(qualifier), data) && native(producer.enclosingElement, data) &&
                    producer.simpleName.contentEquals("getBlockRegistry") && producer.parameters.isEmpty() &&
                    producer.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC) &&
                    producer.returnType.toString() == "$controlled<$block>" && source.arguments.isEmpty())
                allowedRoots += qualifier
                exact(t, "GameData.getBlockRegistry().getNameForObject(" + args.single() + ")")
            }

            val sink = when (val dest = p.parentPath.leaf) {
                is VariableTree -> {
                    val local = symbol(dest) as? VariableElement ?: hold(t)
                    expect(t, dest.initializer === t && local.kind == ElementKind.LOCAL_VARIABLE &&
                        local.enclosingElement == host && typed(dest.type, result))
                    if (reverse) {
                        val body = (method.leaf as MethodTree).body ?: hold(t)
                        expect(t, host.returnType.toString() == string && body.statements.dropLast(1).lastOrNull() === dest)
                        expect(t, dest.modifiers.annotations.isEmpty() && body.statements.none {
                            it !== dest && it is VariableTree && start(it) == start(dest)
                        })
                        val ret = body.statements.last() as? ReturnTree ?: hold(t)
                        val call = ret.expression as? MethodInvocationTree ?: hold(t)
                        val read = (call.methodSelect as? MemberSelectTree)?.expression ?: hold(t)
                        val consumer = symbol(call) as? ExecutableElement ?: hold(t)
                        expect(t, read is IdentifierTree && symbol(read) == local && native(consumer.enclosingElement, result) &&
                            consumer.simpleName.contentEquals("toString") && consumer.parameters.isEmpty() && typed(call, string))
                        // Keep the dereference: an unknown block must still throw at the original use.
                        exact(call, local.simpleName.toString() + ".toString()")
                        if (old) exact(dest.type, "ResourceLocation")
                        reverseReads++
                    }
                    "local/" + local.simpleName
                }
                is AssignmentTree -> {
                    expect(t, !reverse && dest.expression === t && p.parentPath.parentPath.leaf is ExpressionStatementTree &&
                        typed(dest.variable, block))
                    "write/" + variable(dest.variable, block, true)
                }
                is ReturnTree -> {
                    expect(t, !reverse && dest.expression === t && host.returnType.toString() == block)
                    "return"
                }
                else -> hold(t)
            }
            val binding = listOf(owner.qualifiedName, host.simpleName, host.parameters.map { it.asType() },
                host.returnType, edges, sink).joinToString("/")
            if (reverse) add((p.parentPath.leaf as VariableTree).type, prefix + "type", binding)
            add(t, role, binding)
        }

        val special = if (old) data else helper
        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(t: ImportTree, v: Unit?) {
                val q = t.qualifiedIdentifier
                if (q.toString() == special) {
                    expect(t, imported == null && !t.isStatic && native(symbol(q), special))
                    exact(q, special)
                    imported = q
                    allowedRoots += q
                }
                super.visitImport(t, v)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                val op = operation(method)
                if (op != null) check(t, currentPath, requireNotNull(method), op)
                super.visitMethodInvocation(t, v)
            }
            override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                if (operation(trees.getElement(currentPath) as? ExecutableElement) != null) hold(t)
                super.visitMemberReference(t, v)
            }
            override fun visitIdentifier(t: IdentifierTree, v: Unit?) {
                if (native(trees.getElement(currentPath), special) && t !in allowedRoots) hold(t)
                super.visitIdentifier(t, v)
            }
            override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) {
                if (native(trees.getElement(currentPath), special) && t !in allowedRoots) hold(t)
                super.visitMemberSelect(t, v)
            }
        }.scan(unit, Unit)
        if (reverseReads > 0) add(imported ?: hold(unit), prefix + "import", reverseReads.toString())
        return sites
    }
}
