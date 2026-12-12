package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import javax.lang.model.element.*

/**
 * One six-way attachment with an independent bounded variant and a water bit.
 * Keep shape geometry, property order and the order of placement attempts.
 * The target's inherited pickup can destroy an unsupported block; the old one
 * just cleared the bit. An import-only migration would change world state.
 */
internal class Forge1165WaterAttachment(
    private val task: JavacTask,
    private val trees: Trees,
    private val old: Boolean,
    private val unit: CompilationUnitTree,
    private val owner: TypeElement,
) {
    companion object {
        const val profile = "forge-native-java-waterlogged-attachment-v1"
        const val targetInterface = "net.minecraft.world.level.block.SimpleWaterloggedBlock"
        private val moves = linkedMapOf(
            "net.minecraft.block.AbstractBlock" to "net.minecraft.world.level.block.state.BlockBehaviour",
            "net.minecraft.block.Block" to "net.minecraft.world.level.block.Block",
            "net.minecraft.block.BlockState" to "net.minecraft.world.level.block.state.BlockState",
            "net.minecraft.block.Blocks" to "net.minecraft.world.level.block.Blocks",
            "net.minecraft.block.IWaterLoggable" to targetInterface,
            "net.minecraft.block.material.Material" to "net.minecraft.world.level.material.Material",
            "net.minecraft.fluid.FluidState" to "net.minecraft.world.level.material.FluidState",
            "net.minecraft.fluid.Fluids" to "net.minecraft.world.level.material.Fluids",
            "net.minecraft.item.BlockItemUseContext" to "net.minecraft.world.item.context.BlockPlaceContext",
            "net.minecraft.state.IntegerProperty" to "net.minecraft.world.level.block.state.properties.IntegerProperty",
            "net.minecraft.state.StateContainer.Builder" to "net.minecraft.world.level.block.state.StateDefinition.Builder",
            "net.minecraft.state.properties.BlockStateProperties" to "net.minecraft.world.level.block.state.properties.BlockStateProperties",
            "net.minecraft.util.Direction" to "net.minecraft.core.Direction",
            "net.minecraft.util.Mirror" to "net.minecraft.world.level.block.Mirror",
            "net.minecraft.util.Rotation" to "net.minecraft.world.level.block.Rotation",
            "net.minecraft.util.math.BlockPos" to "net.minecraft.core.BlockPos",
            "net.minecraft.util.math.shapes.ISelectionContext" to "net.minecraft.world.phys.shapes.CollisionContext",
            "net.minecraft.util.math.shapes.VoxelShape" to "net.minecraft.world.phys.shapes.VoxelShape",
            "net.minecraft.world.IBlockReader" to "net.minecraft.world.level.BlockGetter",
            "net.minecraft.world.IWorld" to "net.minecraft.world.level.LevelAccessor",
            "net.minecraft.world.IWorldReader" to "net.minecraft.world.level.LevelReader",
            "net.minecraft.world.World" to "net.minecraft.world.level.Level",
        )
        private val utility = setOf("java.util.Collections", "java.util.EnumMap", "java.util.Map")

        // Return the target's real full bucket, with the old mutation contract.
        private val pickup = """
    @Override
    public net.minecraft.world.item.ItemStack pickupBlock(LevelAccessor level, BlockPos position, BlockState original) {
        if (!original.getValue(BlockStateProperties.WATERLOGGED)) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
        level.setBlock(position, original.setValue(BlockStateProperties.WATERLOGGED, false), 3);
        return new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WATER_BUCKET);
    }
"""
    }

    private val names = moves.entries.associate { (a, b) ->
        b.substringAfterLast('.') to if (old) a else b
    }
    private val edits = HashMap<Int, Pair<Int, String>>()
    private val trace = mutableListOf("water:" + owner.qualifiedName)
    private val positions get() = trees.sourcePositions
    private lateinit var code: String
    private lateinit var variant: VariableElement
    private lateinit var geometry: VariableElement
    private lateinit var survival: ExecutableElement
    private var cardinality = 0

    private fun path(n: Tree) = requireNotNull(TreePath.getPath(unit, n))
    private fun element(n: Tree) = requireNotNull(trees.getElement(path(n)))
    private fun lo(n: Tree) = positions.getStartPosition(unit, n).toInt()
    private fun hi(n: Tree) = positions.getEndPosition(unit, n).toInt()
    private fun replace(n: Tree, before: String, after: String) {
        val offset = lo(n)
        require(offset >= 0 && code.substring(offset, hi(n)) == before)
        require(edits.put(offset, hi(n) to after) == null)
    }
    private fun type(role: String): TypeElement {
        val name = names[role] ?: role
        return requireNotNull(task.elements.getTypeElement(name)).also {
            require(it.qualifiedName.contentEquals(name) && trees.getPath(it) == null)
        }
    }
    private fun ref(n: Tree, symbol: Element) {
        require(n is IdentifierTree && element(n) == symbol) { "Expected a direct bound attachment operand" }
    }
    private fun keyword(n: Tree, name: String) {
        require(n is IdentifierTree && n.name.contentEquals(name))
    }
    private fun literal(n: Tree): Any? = (n as LiteralTree).value
    private fun property(n: Tree, key: String) {
        if (key == "variant") ref(n, variant) else stock(n, "BlockStateProperties", key)
    }
    private fun stock(n: Tree, role: String, name: String? = null): String {
        val f = element(n) as VariableElement
        val declaration = type(role)
        ref((n as MemberSelectTree).expression, declaration)
        require(f.enclosingElement == declaration && Modifier.STATIC in f.modifiers && Modifier.FINAL in f.modifiers &&
            Modifier.PUBLIC in f.modifiers && trees.getPath(f) == null &&
            (f.kind == ElementKind.FIELD || f.kind == ElementKind.ENUM_CONSTANT))
        val key = f.simpleName.toString()
        require(name == null || name == key) { "Expected the stock $role.$name" }
        return key
    }

    private fun call(n: Tree, name: String, arity: Int, own: Boolean = false): MethodInvocationTree {
        require(n is MethodInvocationTree && n.arguments.size == arity && n.typeArguments.isEmpty())
        val m = element(n) as ExecutableElement
        val parent = m.enclosingElement as TypeElement
        require(m.kind == ElementKind.METHOD && m.simpleName.contentEquals(name))
        if (own) require(m == survival)
        else require(trees.getPath(m) == null && (parent.qualifiedName.startsWith("net.minecraft.") ||
            parent.qualifiedName.toString() in utility + "java.util.Random")) { "A block method is not stock: $name" }
        return n
    }
    private fun source(c: MethodInvocationTree) = (c.methodSelect as MemberSelectTree).expression
    private fun alone(n: StatementTree) = (n as ExpressionStatementTree).expression
    private fun result(n: StatementTree) = requireNotNull((n as ReturnTree).expression)
    private fun only(n: StatementTree) = (n as BlockTree).statements.single()
    private fun test(n: StatementTree): Pair<ExpressionTree, StatementTree> {
        require(n is IfTree && n.elseStatement == null)
        return (n.condition as ParenthesizedTree).expression to only(n.thenStatement)
    }
    private fun read(n: Tree, variable: Element, key: String) {
        val c = call(n, "getValue", 1)
        ref(source(c), variable)
        property(c.arguments.single(), key)
    }
    private fun set(n: Tree, key: String, value: (ExpressionTree) -> Unit): ExpressionTree {
        val c = call(n, "setValue", 2)
        property(c.arguments[0], key)
        value(c.arguments[1])
        return source(c)
    }
    private fun local(s: StatementTree, name: String, nested: Boolean = false): VariableElement {
        val v = element(s as VariableTree) as VariableElement
        require(v.kind == ElementKind.LOCAL_VARIABLE && s.modifiers.annotations.isEmpty())
        require(task.types.isSameType(task.types.erasure(v.asType()), task.types.erasure(type(name).asType())))
        require(nested == (s.initializer == null))
        return v
    }

    private fun propertyField(n: VariableTree) {
        variant = element(n) as VariableElement
        require(variant.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL))
        ref(n.type, type("IntegerProperty"))
        val make = call(n.initializer, "create", 3)
        ref(source(make), type("IntegerProperty"))
        val key = literal(make.arguments[0]) as String
        require(key !in setOf("facing", "waterlogged") && Regex("[a-z0-9_]+").matches(key))
        require(literal(make.arguments[1]) == 0)
        val limit = literal(make.arguments[2]) as Int
        require(limit in 1..15)
        cardinality = limit + 1
        trace.add("variant:" + variant.simpleName + ":" + key + ":" + limit)
    }

    private fun shapes(field: VariableTree, init: BlockTree) {
        geometry = element(field) as VariableElement
        require(geometry.modifiers == setOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL) &&
            field.initializer == null && init.isStatic && init.statements.size == 8)
        val map = task.types.getDeclaredType(type("java.util.Map"), type("Direction").asType(), type("VoxelShape").asType())
        val temporary = local(init.statements.first(), "java.util.Map")
        require(listOf(geometry, temporary).all { task.types.isSameType(it.asType(), map) })
        val allocation = (init.statements.first() as VariableTree).initializer as NewClassTree
        require(allocation.classBody == null && allocation.enclosingExpression == null &&
            element(allocation).enclosingElement == type("java.util.EnumMap"))
        val token = allocation.arguments.single() as MemberSelectTree
        require(token.identifier.contentEquals("class"))
        ref(token.expression, type("Direction"))
        val directions = mutableSetOf<String>()
        for (row in init.statements.subList(1, 7)) {
            val put = call(alone(row), "put", 2)
            ref(source(put), temporary)
            val side = stock(put.arguments.first(), "Direction")
            require(directions.add(side))
            val box = call(put.arguments.last(), "box", 6)
            ref(source(box), type("Block"))
            val bounds = box.arguments.map { (literal(it) as Number).toDouble() }
            require(bounds.all { it in 0.0..16.0 } && (0..2).all { bounds[it] < bounds[it + 3] })
            trace.add("box:" + side + ":" + bounds)
        }
        require(directions == setOf("UP", "DOWN", "NORTH", "SOUTH", "EAST", "WEST"))
        val assignment = alone(init.statements.last()) as AssignmentTree
        ref(assignment.variable, geometry)
        val freeze = call(assignment.expression, "unmodifiableMap", 1)
        ref(source(freeze), type("java.util.Collections"))
        ref(freeze.arguments.single(), temporary)
    }
    private fun constructor(m: MethodTree) {
        val parameters = (element(m) as ExecutableElement).parameters
        require(parameters.isEmpty() && m.modifiers.annotations.isEmpty())
        val rows = m.body.statements
        require(rows.size == 2)
        val setup = alone(rows[0]) as MethodInvocationTree
        keyword(setup.methodSelect, "super")
        require(element(setup).enclosingElement == type("Block") && setup.typeArguments.isEmpty())
        val props = call(setup.arguments.single(), "of", 1)
        val host = source(props) as MemberSelectTree
        ref(host.expression, type("BlockBehaviour"))
        require(host.identifier.contentEquals("Properties") && element(host).enclosingElement == type("BlockBehaviour"))
        stock(props.arguments.single(), "Material", "SAND")
        val init = call(alone(rows[1]), "registerDefaultState", 1)
        keyword(source(init), "this")
        val state = set(init.arguments.single(), "WATERLOGGED") {
            trace.add("water:" + (literal(it) as Boolean))
        }
        val facing = set(state, "variant") {
            val v = literal(it) as Int
            require(v in 0 until cardinality)
            trace.add("initial:" + v)
        }
        val base = set(facing, "FACING") { trace.add("direction:" + stock(it, "Direction")) }
        val definition = source(call(base, "any", 0)) as MemberSelectTree
        keyword(definition.expression, "this")
        require(definition.identifier.contentEquals("stateDefinition") && element(definition).enclosingElement == type("Block"))
    }

    private fun supports(rows: List<StatementTree>, args: List<VariableElement>) {
        require(rows.size == 3 && args.size == 3)
        val face = local(rows[0], "Direction")
        read((rows[0] as VariableTree).initializer, args[0], "FACING")
        val position = local(rows[1], "BlockPos")
        val delta = call((rows[1] as VariableTree).initializer, "relative", 1)
        ref(source(delta), args[2])
        ref(source(call(delta.arguments.single(), "getOpposite", 0)), face)
        val sturdy = call(result(rows[2]), "isFaceSturdy", 3)
        val support = call(source(sturdy), "getBlockState", 1)
        ref(source(support), args[1])
        ref(support.arguments.single(), position)
        ref(sturdy.arguments[0], args[1])
        ref(sturdy.arguments[1], position)
        ref(sturdy.arguments[2], face)
    }

    private fun placement(rows: List<StatementTree>, context: VariableElement) {
        require(rows.size == 5)
        val chosen = local(rows[0], "BlockState")
        keyword(source(call((rows[0] as VariableTree).initializer, "defaultBlockState", 0)), "this")
        val level = local(rows[1], "Level")
        ref(source(call((rows[1] as VariableTree).initializer, "getLevel", 0)), context)
        val point = local(rows[2], "BlockPos")
        ref(source(call((rows[2] as VariableTree).initializer, "getClickedPos", 0)), context)
        val loop = rows[3] as EnhancedForLoopTree
        ref(source(call(loop.expression, "getNearestLookingDirections", 0)), context)
        val axis = local(loop.variable, "Direction", true)
        val body = (loop.statement as BlockTree).statements
        require(body.size == 2)
        val step = alone(body[0]) as AssignmentTree
        ref(step.variable, chosen)
        ref(set(step.expression, "FACING") {
            ref(source(call(it, "getOpposite", 0)), axis)
        }, chosen)
        val (condition, success) = test(body[1])
        val check = call(condition, "canSurvive", 3, true)
        keyword(source(check), "this")
        check.arguments.zip(listOf(chosen, level, point)).forEach { (n, e) -> ref(n, e) }
        ref(set(result(success), "variant") {
            val sample = call(it, "nextInt", 1)
            val field = source(sample) as MemberSelectTree
            ref(field.expression, level)
            require(field.identifier.contentEquals("random") && element(field).enclosingElement == type("Level") &&
                element(sample).enclosingElement == type("java.util.Random") && literal(sample.arguments.single()) == cardinality) {
                "Each successful placement must consume exactly one bounded world draw"
            }
        }, chosen)
        require(literal(result(rows[4])) == null)
    }

    private fun neighbor(rows: List<StatementTree>, args: List<VariableElement>) {
        require(rows.size == 3 && args.size == 6)
        val (condition, lost) = test(rows[0])
        val both = condition as BinaryTree
        val side = both.leftOperand as BinaryTree
        require(both.kind == Tree.Kind.CONDITIONAL_AND && side.kind == Tree.Kind.EQUAL_TO)
        ref(source(call(side.leftOperand, "getOpposite", 0)), args[1])
        read(side.rightOperand, args[0], "FACING")
        val negative = both.rightOperand as UnaryTree
        require(negative.kind == Tree.Kind.LOGICAL_COMPLEMENT)
        val valid = call(negative.expression, "canSurvive", 2)
        ref(source(valid), args[0])
        ref(valid.arguments.first(), args[3])
        ref(valid.arguments.last(), args[4])
        stock(source(call(result(lost), "defaultBlockState", 0)), "Blocks", "AIR")
        val (water, wet) = test(rows[1])
        read(water, args[0], "WATERLOGGED")
        val schedule = call(alone(wet), "scheduleTick", 3)
        val queue = source(schedule)
        if (old) {
            val getter = call(queue, "getLiquidTicks", 0)
            ref(source(getter), args[3])
            val name = args[3].simpleName.toString()
            replace(getter, name + ".getLiquidTicks()", name)
        } else ref(queue, args[3])
        ref(schedule.arguments[0], args[4])
        stock(schedule.arguments[1], "Fluids", "WATER")
        val delay = call(schedule.arguments[2], "getTickDelay", 1)
        stock(source(delay), "Fluids", "WATER")
        ref(delay.arguments.single(), args[3])
        ref(result(rows[2]), args[0])
    }

    private fun role(m: MethodTree, key: String) {
        val symbol = element(m) as ExecutableElement
        val args = symbol.parameters
        val rows = m.body.statements
        val host = type(if (key == "pickupBlock") "SimpleWaterloggedBlock" else "Block")
        require(task.elements.getAllMembers(host).filterIsInstance<ExecutableElement>().any {
            it.simpleName.contentEquals(key) && task.elements.overrides(symbol, it, owner)
        }) { "Expected an actual native block override: " + key }
        when (key) {
            "getFluidState" -> {
                val flow = result(rows.single()) as ConditionalExpressionTree
                read(flow.condition, args.single(), "WATERLOGGED")
                val water = call(flow.trueExpression, "getSource", 1)
                stock(source(water), "Fluids", "WATER")
                require(literal(water.arguments.single()) == false)
                val dry = call(flow.falseExpression, "getFluidState", 1)
                keyword(source(dry), "super")
                ref(dry.arguments.single(), args.single())
            }
            "getShape" -> {
                val get = call(result(rows.single()), "get", 1)
                ref(source(get), geometry)
                read(get.arguments.single(), args.first(), "FACING")
            }
            "createBlockStateDefinition" -> {
                val add = call(alone(rows.single()), "add", 3)
                ref(source(add), args.single())
                property(add.arguments[0], "FACING")
                property(add.arguments[1], "variant")
                property(add.arguments[2], "WATERLOGGED")
            }
            "canSurvive" -> supports(rows, args)
            "getStateForPlacement" -> placement(rows, args.single())
            "updateShape" -> neighbor(rows, args)
            "rotate", "mirror" -> {
                ref(set(result(rows.single()), "FACING") {
                    val transform = call(it, key, 1)
                    ref(source(transform), args.last())
                    read(transform.arguments.single(), args.first(), "FACING")
                }, args.first())
            }
            "pickupBlock" -> {
                require(!old && code.substring(lo(m), hi(m)).replace("\r\n", "\n") == pickup.trim())
            }
            else -> error("Unexpected attachment method")
        }
    }
    private fun moveTypes(clazz: ClassTree) {
        val selected = if (old) moves.keys else moves.values.toSet()
        val expected = selected + utility
        require(unit.imports.size == expected.size &&
            unit.imports.map { it.qualifiedIdentifier.toString() }.toSet() == expected)
        if (!old) return
        for (i in unit.imports) {
            val key = i.qualifiedIdentifier.toString()
            moves[key]?.let { replace(i.qualifiedIdentifier, key, it) }
        }
        val renamed = moves.filter { (a, b) -> a.substringAfterLast('.') != b.substringAfterLast('.') }
        val original = renamed.entries.associateBy { it.key.substringAfterLast('.') }
        object : TreePathScanner<Unit, Unit>() {
            override fun visitIdentifier(node: IdentifierTree, ignored: Unit) {
                val word = node.name.toString()
                val change = original[word] ?: return
                require(trees.getElement(currentPath) == type(change.key))
                replace(node, word, change.value.substringAfterLast('.'))
            }
        }.scan(path(clazz), Unit)
        val end = hi(clazz) - 1
        require(code[end] == '}')
        val method = if ("\r\n" in code) pickup.replace("\n", "\r\n") else pickup
        require(edits.put(end, end to method) == null)
    }

    fun bind(source: String): Pair<String, List<String>> {
        code = source
        val clazz = unit.typeDecls.single() as ClassTree
        require(clazz.typeParameters.isEmpty() && clazz.modifiers.annotations.isEmpty() &&
            owner.modifiers in setOf(setOf(Modifier.PUBLIC), setOf(Modifier.PUBLIC, Modifier.FINAL)) &&
            owner.nestingKind == NestingKind.TOP_LEVEL && !owner.simpleName.contentEquals("net"))
        ref(clazz.extendsClause, type("Block"))
        ref(clazz.implementsClause.single(), type("SimpleWaterloggedBlock"))
        val fields = clazz.members.filterIsInstance<VariableTree>()
        val init = clazz.members.filterIsInstance<BlockTree>().single()
        val methods = clazz.members.filterIsInstance<MethodTree>()
        val expected = setOf("getFluidState", "getShape", "createBlockStateDefinition", "canSurvive",
            "getStateForPlacement", "updateShape", "rotate", "mirror") + if (old) emptySet() else setOf("pickupBlock")
        val overrides = methods.filter { it.returnType != null }.associateBy { it.name.toString() }
        require(overrides.keys == expected && methods.size == 1 + expected.size &&
            fields.size == 2 && clazz.members.size == methods.size + 3) {
            "The attachment must own its complete state and placement behavior"
        }
        require(fields.all { it.modifiers.annotations.isEmpty() && !it.name.contentEquals("net") })
        for (m in methods) {
            val visibility = if (m.name.contentEquals("createBlockStateDefinition")) Modifier.PROTECTED else Modifier.PUBLIC
            require(m.modifiers.flags == setOf(visibility) && m.throws.isEmpty() &&
                m.parameters.all { it.modifiers.annotations.isEmpty() } && m.receiverParameter == null &&
                m.typeParameters.isEmpty() && m.body != null)
            require(m.modifiers.annotations.all {
                element(it.annotationType) in setOf(type("java.lang.Override"), type("java.lang.SuppressWarnings"))
            })
        }
        survival = element(overrides.getValue("canSurvive")) as ExecutableElement
        propertyField(fields.first())
        shapes(fields.last(), init)
        constructor(methods.single { it.returnType == null })
        for ((name, method) in overrides) role(method, name)
        moveTypes(clazz)
        var limit = source.length
        var output = source
        for ((start, change) in edits.toSortedMap(compareByDescending { it })) {
            require(change.first <= limit)
            output = output.replaceRange(start, change.first, change.second)
            limit = start
        }
        require(old == edits.isNotEmpty())
        return output to trace
    }
}
