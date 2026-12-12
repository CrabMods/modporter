package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** The old Object overload dispatches by run-time type. Only the Block branch is bound here. */
internal object ForgeTypedBlockLabels {
    const val profile = "forge1122-typed-incremental-block-labels-v1"
    const val gameplay = "forge1122-typed-incremental-biome-block-labels-v1"
    const val module = "forge1122-native-language-labels-runtime/1"
    const val sha = "0ad0ac509d4949b82c2dfd94d49eaf57cbc9197751e5b75e6fd400e199a6ba11"
    const val prefix = "blockLabels|"
    const val helper = "com.modporter.runtime.forge1122.labels.NativeLabels"
    const val abi = "forge1122-native-language-labels/1"
    private const val legacy = "net.minecraftforge.fml.common.registry.LanguageRegistry"
    private const val block = "net.minecraft.block.Block"
    private const val string = "java.lang.String"
    data class Site(val from: Int, val to: Int, val line: Int, val role: String, val binding: String)

    fun replacement(role: String): String {
        val body = role.removePrefix(prefix)
        if (body == "import") return helper
        require(body.startsWith("addName|"))
        return "NativeLabels.addName(\"$abi\", " + body.removePrefix("addName|")
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean): List<Site> {
        val (file, unit, trees) = scope
        val owner = if (old) legacy else helper
        val simple = owner.substringAfterLast('.')
        val sites = mutableListOf<Site>()
        val receivers = mutableSetOf<Tree>()
        var imported: Tree? = null
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t),
            "Expected a direct static default label with a pinned Block and String and no other registry references")
        fun expect(t: Tree, ok: Boolean) { if (!ok) hold(t) }
        fun raw(t: Tree): String {
            val first = start(t)
            val last = end(t)
            expect(t, first >= 0 && last in (first + 1)..text.length)
            return text.substring(first, last)
        }
        fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t)
        fun binary(e: Element?, fq: String) = e is TypeElement &&
            e.qualifiedName.contentEquals(fq) && trees.getPath(e) == null
        fun operand(t: ExpressionTree, expected: String): String {
            val id = t as? IdentifierTree ?: hold(t)
            val here = path(t)
            val variable = trees.getElement(here) as? VariableElement ?: hold(t)
            val type = trees.getTypeMirror(here) as? DeclaredType ?: hold(t)
            val declaration = trees.getPath(variable) ?: hold(t)
            expect(t, variable.kind in setOf(ElementKind.PARAMETER, ElementKind.LOCAL_VARIABLE) &&
                declaration.compilationUnit === unit && declaration.leaf is VariableTree &&
                binary(type.asElement(), expected) && type.typeArguments.isEmpty() &&
                variable.asType().toString() == expected && raw(t) == id.name.toString())
            return variable.kind.name + ":" + line(declaration.leaf) + ":" + expected + ":" + raw(t)
        }
        fun select(t: Tree, role: String, binding: String) {
            if (!old) expect(t, raw(t) == replacement(role))
            sites += Site(start(t), end(t), line(t), prefix + role, binding)
        }
        require(!old || helper !in text && "modporter_language_labels_1122" !in text &&
            !unit.packageName?.toString().orEmpty().startsWith("com.modporter.runtime.forge1122.labels")) {
            "Competing legacy label declaration"
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(t: ImportTree, p: Unit?) {
                val q = t.qualifiedIdentifier
                val name = q.toString()
                if (name == owner || name.startsWith("$owner.")) {
                    expect(t, imported == null && !t.isStatic && name == owner &&
                        raw(q) == owner && binary(trees.getElement(path(q)), owner))
                    imported = q
                    select(q, "import", "owner")
                }
            }

            override fun visitMethodInvocation(t: MethodInvocationTree, p: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                if (method != null && binary(method.enclosingElement, owner)) {
                    val qualifier = t.methodSelect as? MemberSelectTree ?: hold(t)
                    val receiver = qualifier.expression as? IdentifierTree ?: hold(t)
                    val descriptor = if (old) listOf("java.lang.Object", string) else listOf(string, block, string)
                    expect(t, imported != null && currentPath.parentPath.leaf is ExpressionStatementTree &&
                        t.typeArguments.isEmpty() && method.simpleName.contentEquals("addName") &&
                        method.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) &&
                        !method.isVarArgs && method.typeParameters.isEmpty() && method.returnType.kind == TypeKind.VOID &&
                        method.parameters.map { it.asType().toString() } == descriptor && t.arguments.size == descriptor.size &&
                        raw(receiver) == simple && binary(trees.getElement(path(receiver)), owner))
                    val args = t.arguments.takeLast(2)
                    val b = operand(args[0], block)
                    val value = operand(args[1], string)
                    // Keep all author spacing, comments and line breaks inside the original arguments.
                    val entry = if (old) "LanguageRegistry.addName(" else "NativeLabels.addName(\"$abi\", "
                    val call = raw(t)
                    expect(t, call.startsWith(entry) && call.endsWith(")"))
                    if (!old) expect(t, (t.arguments[0] as? LiteralTree)?.value == abi)
                    receivers += receiver
                    select(t, "addName|" + call.removePrefix(entry), b + "|" + value)
                }
                super.visitMethodInvocation(t, p)
            }

            private fun check(t: Tree, name: String) {
                if (name == simple || binary(trees.getElement(currentPath), owner)) expect(t, t in receivers)
                if (old && name == "NativeLabels") hold(t)
            }
            override fun visitIdentifier(t: IdentifierTree, p: Unit?) {
                check(t, t.name.toString())
                super.visitIdentifier(t, p)
            }
            override fun visitMemberSelect(t: MemberSelectTree, p: Unit?) {
                check(t, t.identifier.toString())
                super.visitMemberSelect(t, p)
            }
        }.scan(unit, Unit)
        imported?.let { expect(it, receivers.isNotEmpty()) }
        return sites
    }
}
