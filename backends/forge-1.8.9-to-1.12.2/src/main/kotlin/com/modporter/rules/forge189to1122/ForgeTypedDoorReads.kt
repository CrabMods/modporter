package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.ExecutableType

/**
 * Descriptor drift is not a rename. Bind each native field, widen it back to the old
 * source type and require the staged consuming invocation to resolve to the same role.
 */
internal object ForgeTypedDoorReads {
    const val profile = "forge1122-typed-incremental-door-reads-v1"
    const val prefix = "door|"
    private const val blocks = "net.minecraft.init.Blocks"
    private const val block = "net.minecraft.block.Block"
    private const val door = "net.minecraft.block.BlockDoor"
    // Ordered columns: old MCP, target MCP, shared SRG, literal registry key on both sides.
    internal val data = """
        acacia_door ACACIA_DOOR field_180410_as acacia_door
        birch_door BIRCH_DOOR field_180412_aq birch_door
        dark_oak_door DARK_OAK_DOOR field_180409_at dark_oak_door
        iron_door IRON_DOOR field_150454_av iron_door
        jungle_door JUNGLE_DOOR field_180411_ar jungle_door
        oak_door OAK_DOOR field_180413_ao wooden_door
        spruce_door SPRUCE_DOOR field_180414_ap spruce_door
    """.trimIndent()
    private val fields = data.lines().map { it.split(' ') }.also { rows ->
        require(rows.map { it[0] }.toSet() == ForgeTypedStockBlocksCohortPass.blocks.held.keys &&
            (0..3).all { col -> rows.map { it[col] }.distinct().size == 7 })
    }
    data class Site(val start: Int, val end: Int, val callStart: Int, val callEnd: Int,
                    val role: String, val line: Int, val consumer: String)

    fun replacement(role: String): String {
        val (name, qualifier) = role.removePrefix(prefix).split('|')
        val target = fields.single { it[0] == name }[1]
        return "(($block) $qualifier.$target)"
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean): List<Site> {
        val (file, unit, trees) = scope
        val sites = mutableListOf<Site>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun literal(t: Tree) = text.substring(start(t), end(t))
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun stop(t: Tree, message: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), message)
        fun native(e: Element?, qualified: String) = e is TypeElement &&
            e.qualifiedName.contentEquals(qualified) && trees.getPath(e) == null

        fun consumer(path: TreePath, arg: Tree): String {
            val call = path.leaf as? MethodInvocationTree ?: stop(arg, "Door read requires a verified invocation")
            val method = trees.getElement(path) as? ExecutableElement ?: stop(arg, "Unbound door consumer")
            val owner = method.enclosingElement as? TypeElement ?: stop(arg, "Unbound door consumer owner")
            val select = TreePath(path, call.methodSelect)
            val use = trees.getTypeMirror(select) as? ExecutableType ?: stop(arg, "Unbound door overload")
            if (call.arguments.firstOrNull() !== arg || call.typeArguments.isNotEmpty() ||
                method.isVarArgs || method.typeParameters.isNotEmpty() ||
                use.parameterTypes.firstOrNull()?.toString() != block ||
                !native((use.parameterTypes.firstOrNull() as? DeclaredType)?.asElement(), block) ||
                owner.qualifiedName.isEmpty())
                stop(arg, "Door consumer does not take an exact first Block argument")
            val kind = when {
                native(owner, "java.util.Map") && method.simpleName.contentEquals("put") &&
                    call.arguments.size == 2 && use.parameterTypes.size == 2 -> {
                    val target = call.methodSelect as? MemberSelectTree ?: stop(arg, "Expected Map.put selector")
                    val receiver = TreePath(select, target.expression)
                    val map = trees.getElement(receiver) as? VariableElement ?: stop(arg, "Expected authored map field")
                    val type = trees.getTypeMirror(receiver) as? DeclaredType ?: stop(arg, "Expected typed map")
                    if (target.expression !is IdentifierTree || map.kind != ElementKind.FIELD ||
                        Modifier.STATIC !in map.modifiers || trees.getPath(map) == null ||
                        !native(type.asElement(), "java.util.Map") || type.typeArguments.size != 2 ||
                        type.typeArguments[0].toString() != block || type.typeArguments[1] !is DeclaredType ||
                        use.parameterTypes[1].toString() != type.typeArguments[1].toString() ||
                        use.returnType.toString() != type.typeArguments[1].toString())
                        stop(arg, "Map.put does not retain an authored Map<Block,V> key")
                    listOf("key", map.enclosingElement, map.simpleName, type)
                }
                call.arguments.size == 1 && trees.getPath(method) != null &&
                    method.parameters.singleOrNull()?.asType()?.toString() == block &&
                    Modifier.STATIC in method.modifiers && Modifier.NATIVE !in method.modifiers &&
                    trees.getTree(method)?.body != null -> listOf("unary")
                else -> stop(arg, "Unverified door consumer; registry replacement and dynamic dispatch are not reads")
            }
            return listOf(kind, owner.qualifiedName, method.simpleName, method.asType(), use,
                method.modifiers.map { it.name }.sorted(), trees.getTypeMirror(path)).joinToString("|")
        }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(t: ImportTree, v: Unit?) = Unit
            override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) {
                val field = trees.getElement(currentPath) as? VariableElement
                if (field != null && field.kind == ElementKind.FIELD && native(field.enclosingElement, blocks)) {
                    val row = fields.singleOrNull { field.simpleName.contentEquals(it[if (old) 0 else 1]) }
                    if (row != null) {
                        val qualifier = t.expression.toString()
                        val expected = if (old) block else door
                        val type = (field.asType() as? DeclaredType)?.asElement() as? TypeElement
                        if (qualifier !in setOf("Blocks", blocks) ||
                            !native(trees.getElement(TreePath(currentPath, t.expression)), blocks) ||
                            literal(t) != "$qualifier." + field.simpleName ||
                            field.modifiers != setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL) ||
                            !native(type, expected) || field.asType().toString() != expected ||
                            !old && !native((type?.superclass as? DeclaredType)?.asElement(), block))
                            stop(t, "Door read must use the exact native field and a type-only qualifier")
                        val role = prefix + row[0] + "|" + qualifier
                        val expression = if (old) currentPath else {
                            val cast = currentPath.parentPath
                            val group = cast.parentPath
                            if ((cast.leaf as? TypeCastTree)?.expression !== t ||
                                (group.leaf as? ParenthesizedTree)?.expression !== cast.leaf ||
                                trees.getTypeMirror(group)?.toString() != block ||
                                !native((trees.getTypeMirror(group) as? DeclaredType)?.asElement(), block) ||
                                literal(group.leaf) != replacement(role))
                                stop(t, "Door read lacks the exact staged widening expression")
                            group
                        }
                        val parent = expression.parentPath
                        val signature = consumer(parent, expression.leaf)
                        sites += Site(start(expression.leaf), end(expression.leaf), start(parent.leaf), end(parent.leaf),
                            role, line(t), signature)
                    }
                }
                super.visitMemberSelect(t, v)
            }
        }.scan(unit, null)
        return sites
    }
}
