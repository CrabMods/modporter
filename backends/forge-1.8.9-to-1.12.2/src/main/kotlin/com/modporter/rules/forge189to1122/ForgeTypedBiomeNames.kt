package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.ExecutableType
import javax.lang.model.type.TypeKind

/**
 * A private overloaded conversion to String[], called only with closed stock constants.
 * This is NOT a general BiomeDictionary migration. Native tag memberships differ.
 */
internal object ForgeTypedBiomeNames {
    const val profile = "forge1122-typed-incremental-biome-names-v1"
    const val prefix = "biomeName|"
    private const val legacy = "net.minecraft.world.biome.BiomeGenBase"
    private const val current = "net.minecraft.world.biome.Biome"
    private const val stock = "net.minecraft.init.Biomes"
    private const val tag = "net.minecraftforge.common.BiomeDictionary.Type"
    private const val strings = "java.lang.String[]"
    private const val string = "java.lang.String"
    private const val mod = "net.minecraftforge.fml.common.Mod"
    private const val preInit = "net.minecraftforge.fml.common.event.FMLPreInitializationEvent"

    // Unique public stock projections only. The two ID-0 aliases on each side are ambiguous.
    // Columns: source field | target field | vanilla ID | exact, nonlocalized name.
    internal val data = """
        plains|PLAINS|1|Plains
        desert|DESERT|2|Desert
        extremeHills|EXTREME_HILLS|3|Extreme Hills
        forest|FOREST|4|Forest
        taiga|TAIGA|5|Taiga
        swampland|SWAMPLAND|6|Swampland
        river|RIVER|7|River
        hell|HELL|8|Hell
        sky|SKY|9|The End
        frozenOcean|FROZEN_OCEAN|10|FrozenOcean
        frozenRiver|FROZEN_RIVER|11|FrozenRiver
        icePlains|ICE_PLAINS|12|Ice Plains
        iceMountains|ICE_MOUNTAINS|13|Ice Mountains
        mushroomIsland|MUSHROOM_ISLAND|14|MushroomIsland
        mushroomIslandShore|MUSHROOM_ISLAND_SHORE|15|MushroomIslandShore
        beach|BEACH|16|Beach
        desertHills|DESERT_HILLS|17|DesertHills
        forestHills|FOREST_HILLS|18|ForestHills
        taigaHills|TAIGA_HILLS|19|TaigaHills
        extremeHillsEdge|EXTREME_HILLS_EDGE|20|Extreme Hills Edge
        jungle|JUNGLE|21|Jungle
        jungleHills|JUNGLE_HILLS|22|JungleHills
        jungleEdge|JUNGLE_EDGE|23|JungleEdge
        deepOcean|DEEP_OCEAN|24|Deep Ocean
        stoneBeach|STONE_BEACH|25|Stone Beach
        coldBeach|COLD_BEACH|26|Cold Beach
        birchForest|BIRCH_FOREST|27|Birch Forest
        birchForestHills|BIRCH_FOREST_HILLS|28|Birch Forest Hills
        roofedForest|ROOFED_FOREST|29|Roofed Forest
        coldTaiga|COLD_TAIGA|30|Cold Taiga
        coldTaigaHills|COLD_TAIGA_HILLS|31|Cold Taiga Hills
        megaTaiga|REDWOOD_TAIGA|32|Mega Taiga
        megaTaigaHills|REDWOOD_TAIGA_HILLS|33|Mega Taiga Hills
        extremeHillsPlus|EXTREME_HILLS_WITH_TREES|34|Extreme Hills+
        savanna|SAVANNA|35|Savanna
        savannaPlateau|SAVANNA_PLATEAU|36|Savanna Plateau
        mesa|MESA|37|Mesa
        mesaPlateau_F|MESA_ROCK|38|Mesa Plateau F
        mesaPlateau|MESA_CLEAR_ROCK|39|Mesa Plateau
    """.trimIndent()
    private val projections = data.lines().map { it.split('|') }.also { rows ->
        require(rows.size == 39 && (0..2).all { i -> rows.map { it[i] }.distinct().size == rows.size })
    }
    // Common declaration names whose original Enum.name and new getName agree exactly.
    internal val tagData = """
        BEACH COLD CONIFEROUS DEAD DENSE DRY END FOREST
        HILLS HOT JUNGLE LUSH MAGICAL MESA MOUNTAIN MUSHROOM
        NETHER OCEAN PLAINS RIVER SANDY SAVANNA SNOWY SPARSE
        SPOOKY SWAMP WASTELAND WATER WET
    """.trimIndent()
    private val tags = tagData.split(Regex("\\s+")).toSet().also { require(it.size == 29) }

    data class Selection(val from: Int, val to: Int, val replacement: String, val line: Int)
    data class Call(val file: Path, val from: Int, val to: Int, val signature: String)
    data class Region(val file: Path, val from: Int, val to: Int)
    data class Proof(val edits: Map<Path, List<Selection>>, val calls: List<Call>, val edges: List<String>,
                     val regions: List<Region> = emptyList(), val projectors: List<Region> = emptyList())
    private data class Helper(val tree: MethodTree, val method: ExecutableElement, val isTag: Boolean)
    private data class Edge(val from: ExecutableElement?, val file: Path, val line: Int)

    fun inspect(sources: Map<Path, String>, units: List<CompilationUnitTree>, trees: Trees, old: Boolean): Proof {
        val base = if (old) legacy else current
        val edits = mutableMapOf<Path, List<Selection>>()
        val observations = mutableListOf<Call>()
        val regions = mutableListOf<Region>()
        val owned = mutableListOf<Region>()
        val projectors = IdentityHashMap<ExecutableElement, Helper>()
        val incoming = IdentityHashMap<ExecutableElement, MutableList<Edge>>()
        val roots = mutableListOf<ExecutableElement>()
        fun binary(e: Element?, name: String): Boolean =
            e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
        fun plain(m: ExecutableElement) = !m.isVarArgs && m.typeParameters.isEmpty()
        fun key(m: ExecutableElement): String =
            listOf(m.enclosingElement, m.simpleName, m.asType(), m.modifiers.map { it.name }.sorted()).joinToString("/")
        fun fail(file: Path, line: Int, message: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, line, message)

        for (unit in units) {
            val file = Path.of(unit.sourceFile.toUri())
            val text = sources.getValue(file)
            if ("BiomeDictionary" !in text) continue
            val candidates = mutableListOf<Helper>()
            val references = mutableSetOf<Tree>()
            object : TreePathScanner<Unit, Unit>() {
                override fun visitImport(t: ImportTree, v: Unit?) = Unit
                override fun visitIdentifier(t: IdentifierTree, v: Unit?) {
                    if (binary(trees.getElement(currentPath), base)) references += t
                    super.visitIdentifier(t, v)
                }
                override fun visitMethod(t: MethodTree, v: Unit?) {
                    val method = trees.getElement(currentPath) as? ExecutableElement
                    if (method != null && method.isVarArgs && method.parameters.size == 1 &&
                        method.modifiers == setOf(Modifier.PRIVATE, Modifier.STATIC) &&
                        method.returnType.toString() == strings && method.typeParameters.isEmpty()) {
                        val component = (method.parameters[0].asType() as? ArrayType)?.componentType as? DeclaredType
                        if (component != null && (binary(component.asElement(), tag) || binary(component.asElement(), base)))
                            candidates += Helper(t, method, binary(component.asElement(), tag))
                    }
                    super.visitMethod(t, v)
                }
            }.scan(unit, null)
            val pairs = candidates.groupBy { it.method.enclosingElement to it.method.simpleName.toString() }
                .filterValues { hs -> hs.size == 2 && hs.map { it.isTag }.toSet().size == 2 }
            if (pairs.isEmpty()) continue

            fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
            fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
            fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun literal(t: Tree) = text.substring(start(t), end(t))
            fun element(t: Tree) = trees.getElement(TreePath.getPath(unit, t))
            fun wrong(t: Tree): Nothing = fail(file, line(t), "Private biome projection is not a closed, ordered String[] collector")
            val pending = mutableListOf<Selection>()
            val projectedTypes = mutableListOf<Tree>()
            val reads = mutableMapOf<ExecutableElement, Pair<ExpressionTree, VariableElement>>()
            val identities = mutableMapOf<ExecutableElement, MutableSet<List<String>>>()
            fun add(t: Tree, before: String, after: String) {
                if (literal(t) != (if (old) before else after)) wrong(t)
                pending += Selection(start(t), end(t), after, line(t))
            }
            fun identifier(t: Tree, e: Element) {
                if (t !is IdentifierTree || element(t) !== e) wrong(t)
            }
            fun callable(t: MethodInvocationTree, name: String): ExecutableElement {
                val m = element(t) as? ExecutableElement ?: wrong(t)
                if (m.simpleName.toString() != name || t.typeArguments.isNotEmpty()) wrong(t)
                return m
            }
            fun listCall(t: Tree, name: String, local: Element, size: Int): MethodInvocationTree {
                val call = t as? MethodInvocationTree ?: wrong(t)
                val member = call.methodSelect as? MemberSelectTree ?: wrong(t)
                val invoked = callable(call, name)
                if (call.arguments.size != size || (invoked.enclosingElement.toString() !in
                    setOf("java.util.List", "java.util.Collection")) || trees.getPath(invoked.enclosingElement) != null)
                    wrong(t)
                identifier(member.expression, local)
                return call
            }
            for ((ownerName, pair) in pairs) {
                val owner = ownerName.first as TypeElement
                val overloads = owner.enclosedElements.filterIsInstance<ExecutableElement>()
                    .filter { it.simpleName.contentEquals(ownerName.second) }
                if (owner.nestingKind != NestingKind.TOP_LEVEL || overloads.size != 2) wrong(pair[0].tree)
                for (helper in pair) {
                    val decl = helper.tree
                    regions += Region(file, start(decl), end(decl))
                    owned += regions.last()
                    val method = helper.method
                    val body = decl.body?.statements ?: wrong(decl)
                    if (body.size != 3 || decl.throws.isNotEmpty()) wrong(decl)
                    val list = body[0] as? VariableTree ?: wrong(decl)
                    val local = element(list) as? VariableElement ?: wrong(list)
                    val init = list.initializer as? NewClassTree ?: wrong(list)
                    val ctor = element(init) as? ExecutableElement ?: wrong(init)
                    val impl = ctor.enclosingElement.toString()
                    if (init.arguments.isNotEmpty() || init.classBody != null || init.enclosingExpression != null ||
                        !binary(ctor.enclosingElement, impl) || impl !in setOf("java.util.LinkedList","java.util.ArrayList") ||
                        trees.getTypeMirror(TreePath.getPath(unit, init))?.toString() != "$impl<java.lang.String>" ||
                        local.asType().toString() != "java.util.List<java.lang.String>") wrong(list)
                    val loop = body[1] as? EnhancedForLoopTree ?: wrong(decl)
                    identifier(loop.expression, method.parameters[0])
                    val cursor = element(loop.variable) as? VariableElement ?: wrong(loop.variable)
                    val expected = if (helper.isTag) tag else base
                    if (!binary((cursor.asType() as? DeclaredType)?.asElement(), expected)) wrong(loop.variable)
                    val statement = (loop.statement as? BlockTree)?.statements?.singleOrNull() ?: loop.statement
                    val operation = (statement as? ExpressionStatementTree)?.expression ?: wrong(loop)
                    val expression = listCall(operation, "add", local, 1).arguments.single()
                    val variable = loop.variable.name.toString()
                    if (helper.isTag) {
                        val call = expression as? MethodInvocationTree ?: wrong(expression)
                        val read = call.methodSelect as? MemberSelectTree ?: wrong(call)
                        identifier(read.expression, cursor)
                        val name = if (old) "name" else "getName"
                        val resolved = callable(call, name)
                        val binaryOwner = if (old) "java.lang.Enum" else tag
                        if (!binary(resolved.enclosingElement, binaryOwner) || !plain(resolved) ||
                            resolved.parameters.isNotEmpty() || resolved.returnType.toString() != string ||
                            Modifier.PUBLIC !in resolved.modifiers || Modifier.STATIC in resolved.modifiers ||
                            (Modifier.FINAL !in resolved.modifiers && Modifier.FINAL !in resolved.enclosingElement.modifiers))
                            wrong(call)
                    } else if (old) {
                        val read = expression as? MemberSelectTree ?: wrong(expression)
                        val field = element(read) as? VariableElement ?: wrong(read)
                        identifier(read.expression, cursor)
                        if (!binary(field.enclosingElement, legacy) || !field.simpleName.contentEquals("biomeName") ||
                            field.modifiers != setOf(Modifier.PUBLIC) || field.asType().toString() != string) wrong(read)
                    }
                    if (helper.isTag) add(expression, "$variable.name()", "$variable.getName()")
                    else {
                        val type = (decl.parameters.single().type as? ArrayTypeTree)?.type ?: wrong(decl)
                        if (!binary(element(type), base) || !binary(element(loop.variable.type), base)) wrong(type)
                        projectedTypes += type
                        projectedTypes += loop.variable.type
                        reads[method] = expression to cursor
                    }
                    val ret = (body[2] as? ReturnTree)?.expression ?: wrong(decl)
                    val array = listCall(ret, "toArray", local, 1).arguments.single() as? NewArrayTree ?: wrong(ret)
                    if (array.initializers != null || array.dimensions.size != 1 || !binary(element(array.type), string)) wrong(array)
                    listCall(array.dimensions.single(), "size", local, 0)
                    projectors[method] = helper
                }
            }
            val localMethods = pairs.values.flatten().associateBy { it.method }
            val used = mutableSetOf<ExecutableElement>()
            object : TreePathScanner<Unit, Unit>() {
                override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                    if ((trees.getElement(currentPath) as? ExecutableElement) in localMethods.keys) wrong(t)
                    super.visitMemberReference(t, v)
                }
                override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                    val resolved = trees.getElement(currentPath) as? ExecutableElement
                    val helper = localMethods[resolved]
                    if (helper != null) {
                        val method = helper.method
                        used += method
                        if (t.methodSelect !is IdentifierTree || t.typeArguments.isNotEmpty() ||
                            t.arguments.isEmpty() || literal(t.methodSelect) != method.simpleName.toString()) wrong(t)
                        val fields = t.arguments.map { argument ->
                            val arg = argument as? MemberSelectTree ?: wrong(argument)
                            val f = element(arg) as? VariableElement ?: wrong(arg)
                            val fieldOwner = if (helper.isTag) tag else if (old) legacy else stock
                            val fieldType = if (helper.isTag) tag else base
                            val name = f.simpleName.toString()
                            if (f.modifiers != setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL) ||
                                !binary(f.enclosingElement, fieldOwner) || !binary(element(arg.expression), fieldOwner) ||
                                !binary((f.asType() as? DeclaredType)?.asElement(), fieldType)) wrong(arg)
                            if (helper.isTag) {
                                if (name !in tags || literal(arg.expression) !in setOf("Type", "BiomeDictionary.Type", tag) ||
                                    literal(arg) != literal(arg.expression) + "." + name) wrong(arg)
                                "tag/$name"
                            } else {
                                val row = projections.singleOrNull { it[if (old) 0 else 1] == name } ?: wrong(arg)
                                identities.getOrPut(method) { linkedSetOf() } += row
                                add(arg, "BiomeGenBase." + row[0], stock + "." + row[1])
                                references.remove(arg.expression)
                                "biome/" + row.joinToString("/")
                            }
                        }
                        val parent = currentPath.parentPath
                        val call = parent.leaf as? MethodInvocationTree ?: wrong(t)
                        // Protect diagnostics on the full consuming invocation, but do not grant
                        // independent sibling arguments a blanket exemption from dictionary attribution.
                        regions += Region(file, start(call), end(call))
                        owned += Region(file, start(t), end(t))
                        val receiver = trees.getElement(parent) as? ExecutableElement ?: wrong(t)
                        val slot = call.arguments.indexOfFirst { it === t }
                        val selected = trees.getTypeMirror(TreePath(parent, call.methodSelect)) as? ExecutableType
                        if (slot < 0 || trees.getPath(receiver) == null || !plain(receiver) ||
                            Modifier.STATIC !in receiver.modifiers || selected?.parameterTypes?.getOrNull(slot)?.toString() != strings)
                            wrong(t)
                        var outer = parent.parentPath
                        while (outer != null && outer.leaf !is MethodTree) {
                            if (outer.leaf is LambdaExpressionTree || outer.leaf is ClassTree) wrong(t)
                            outer = outer.parentPath
                        }
                        val host = outer?.let { trees.getElement(it) } as? ExecutableElement ?: wrong(t)
                        roots += host
                        val signature = listOf(file, line(t), key(host), method.enclosingElement, method.simpleName,
                            helper.isTag, fields, key(receiver), slot, selected).joinToString("|")
                        observations += Call(file, start(t.methodSelect), end(t.methodSelect), signature)
                    }
                    super.visitMethodInvocation(t, v)
                }
            }.scan(unit, null)
            if (used != localMethods.keys) wrong(pairs.values.first().first().tree)
            // 2859 strips Biome.getBiomeName on the physical server. The private varargs
            // closure above admits only initialized, identity-distinct stock constants.
            // Test the same stable local, not its id, translated display name or toString().
            for ((method, read) in reads) {
                val (expr, cursor) = read
                val variable = cursor.simpleName.toString()
                val cases = identities[method] ?: wrong(expr)
                val fallback = "java.util.Objects.requireNonNull((java.lang.String) null)"
                val projection = cases.joinToString("") { row ->
                    "$variable == $stock.${row[1]} ? \"${row[3]}\" : "
                } + fallback
                if (!old) {
                    var branch = expr
                    for (row in cases) {
                        val choice = branch as? ConditionalExpressionTree ?: wrong(branch)
                        val equality = choice.condition as? BinaryTree ?: wrong(choice)
                        identifier(equality.leftOperand, cursor)
                        val right = equality.rightOperand as? MemberSelectTree ?: wrong(equality)
                        val field = element(right) as? VariableElement ?: wrong(right)
                        if (equality.kind != Tree.Kind.EQUAL_TO || !binary(element(right.expression), stock) ||
                            !binary(field.enclosingElement, stock) || !field.simpleName.contentEquals(row[1]) ||
                            !binary((field.asType() as? DeclaredType)?.asElement(), current) ||
                            (choice.trueExpression as? LiteralTree)?.value != row[3]) wrong(choice)
                        branch = choice.falseExpression
                    }
                    val terminal = branch as? MethodInvocationTree ?: wrong(branch)
                    val check = callable(terminal, "requireNonNull")
                    val owner = terminal.methodSelect as? MemberSelectTree ?: wrong(terminal)
                    val cast = terminal.arguments.singleOrNull() as? TypeCastTree ?: wrong(terminal)
                    if (!binary(element(owner.expression), "java.util.Objects") ||
                        !binary(check.enclosingElement, "java.util.Objects") || !binary(element(cast.type), string) ||
                        cast.expression.kind != Tree.Kind.NULL_LITERAL || Modifier.STATIC !in check.modifiers)
                        wrong(terminal)
                }
                add(expr, "$variable.biomeName", projection)
            }
            val imported = unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == base }
            val complete = if (old) references.all { it in projectedTypes }
                else imported != null && projectedTypes.all { literal(it) == "Biome" }
            if (old && imported == null) wrong(pairs.values.first().first().tree)
            if (complete) {
                val existing = imported ?: wrong(pairs.values.first().first().tree)
                add(existing.qualifiedIdentifier, legacy, current)
            }
            for (t in projectedTypes) add(t, "BiomeGenBase", if (complete) "Biome" else current)
            edits[file] = pending
        }
        if (projectors.isEmpty()) return Proof(emptyMap(), emptyList(), emptyList())

        // Follow direct project calls backwards to their Forge lifecycle roots. A cold or
        // indeterminate caller, escaping method reference or disconnected helper is a hold.
        for (unit in units) {
            val file = Path.of(unit.sourceFile.toUri())
            object : TreePathScanner<Unit, Unit>() {
                private fun record(t: Tree, reference: Boolean) {
                    val target = trees.getElement(currentPath) as? ExecutableElement ?: return
                    if (trees.getPath(target) == null) return
                    var path = currentPath.parentPath
                    while (path != null && path.leaf !is MethodTree &&
                        path.leaf !is ClassTree && path.leaf !is LambdaExpressionTree) path = path.parentPath
                    val host = if (!reference && path?.leaf is MethodTree) trees.getElement(path) as? ExecutableElement else null
                    val line = unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit, t)).toInt()
                    incoming.getOrPut(target) { mutableListOf() }.add(Edge(host, file, line))
                }
                // Unlike the target, the source permits changing the name. A write through
                // an alias in a different file invalidates every literal projection.
                private fun rejectMutation(t: Tree, target: Element?) {
                    if (!old || target == null || !binary(target.enclosingElement, legacy)) return
                    if ((target is VariableElement && target.simpleName.contentEquals("biomeName")) ||
                        (target is ExecutableElement && target.simpleName.contentEquals("setBiomeName"))) {
                        val line = unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit, t)).toInt()
                        fail(file, line, "Source writes to biome names invalidate the stock projection")
                    }
                }
                override fun visitAssignment(t: AssignmentTree, v: Unit?) {
                    rejectMutation(t, trees.getElement(TreePath(currentPath, t.variable)))
                    super.visitAssignment(t, v)
                }
                override fun visitCompoundAssignment(t: CompoundAssignmentTree, v: Unit?) {
                    rejectMutation(t, trees.getElement(TreePath(currentPath, t.variable)))
                    super.visitCompoundAssignment(t, v)
                }
                override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                    rejectMutation(t, trees.getElement(currentPath))
                    record(t, false)
                    super.visitMethodInvocation(t, v)
                }
                override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                    rejectMutation(t, trees.getElement(currentPath))
                    record(t, true)
                    super.visitMemberReference(t, v)
                }
            }.scan(unit, null)
        }
        fun hasAnnotation(element: Element, name: String) =
            element.annotationMirrors.any { binary(it.annotationType.asElement(), name) }
        fun preInitialization(method: ExecutableElement) =
            method.modifiers == setOf(Modifier.PUBLIC) && method.returnType.kind == TypeKind.VOID && plain(method) &&
                hasAnnotation(method, "$mod.EventHandler") && hasAnnotation(method.enclosingElement, mod) &&
                binary((method.parameters.singleOrNull()?.asType() as? DeclaredType)?.asElement(), preInit)
        val verified = mutableSetOf<ExecutableElement>()
        val visiting = mutableSetOf<ExecutableElement>()
        val edges = mutableListOf<String>()
        fun prove(method: ExecutableElement) {
            if (method in verified) return
            val path = requireNotNull(trees.getPath(method))
            val u = path.compilationUnit
            val file = Path.of(u.sourceFile.toUri())
            val line = u.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(u, path.leaf)).toInt()
            val callers = incoming[method].orEmpty()
            if (preInitialization(method) && callers.isEmpty()) {
                edges += "preInit|" + key(method)
            } else {
                if (Modifier.STATIC !in method.modifiers || !plain(method) || callers.isEmpty() || !visiting.add(method))
                    fail(file, line, "Stock biome projection requires direct Forge pre-initialization reachability")
                for (edge in callers) {
                    val parent = edge.from ?: fail(edge.file, edge.line, "Cold or escaping biome projection caller")
                    edges += listOf(edge.file, edge.line, key(parent), key(method)).joinToString("|")
                    prove(parent)
                }
                visiting.remove(method)
            }
            verified += method
        }
        roots.forEach { prove(it) }
        return Proof(edits, observations, edges.sorted(), regions, owned)
    }
}
