package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/**
 * An authored integer snapshot boundary, not a lexical BlockPos alias.
 * Check both halves of the carrier and optionally a direct WorldGenerator callback.
 * The two compilers must produce the same role at each physical type occurrence.
 */
internal object ForgeTypedCoordinateCarrier {
    const val profile = "forge1122-typed-incremental-coordinate-carrier-v1"
    private const val oldType = "net.minecraft.util.BlockPos"
    const val targetType = "net.minecraft.util.math.BlockPos"
    private const val world = "net.minecraft.world.World"
    private const val targetBiome = "net.minecraft.world.biome.Biome"
    private const val generator = "net.minecraft.world.gen.feature.WorldGenerator"
    private val axes = listOf("getX", "getY", "getZ")
    private val integers = listOf("int", "int", "int")
    enum class Kind(val replacement: String) {
        COORDINATE(targetType), LOOKUP("getBiome"), BIOME_IMPORT(targetBiome), BIOME_RETURN("Biome")
    }
    data class Site(val from: Int, val to: Int, val line: Int, val shape: String,
                    val kind: Kind = Kind.COORDINATE, val callStart: Int = from, val callEnd: Int = to)

/** Keep direct source callers on the same declarations, including the enclosing overload. */
    class Bindings(private val old: Boolean) {
        private val methods = IdentityHashMap<ExecutableElement, String>()
        private val required = mutableSetOf<ExecutableElement>()
        private val closedHosts = mutableSetOf<TypeElement>()
        fun declare(method: ExecutableElement, role: String, closed: Boolean = true) {
            methods[method] = role
            if (closed) closedHosts += method.enclosingElement as TypeElement
        }
        fun isBiomeProjection(method: ExecutableElement) = methods[method]?.startsWith("biome/") == true
        fun consumes(method: ExecutableElement) { required += method }

        // Only a verified direct World invocation and its exact staged helper share an edge.
        // Never normalize an overload solely by method name or by its return type.
        private val readConsumers = IdentityHashMap<Tree, String>()
        private val projections = mutableSetOf<ExecutableElement>()
        fun read(site: MethodInvocationTree, factory: ExecutableElement, binding: String) {
            require(readConsumers.put(site, binding) == null)
            projections += factory
        }

        fun trace(units: List<CompilationUnitTree>, trees: Trees): List<String> {
            require(required.all { methods.containsKey(it) }) { "Unverified cross-unit integer carrier" }
            require(projections.all { methods[it]?.startsWith("fresh/") == true }) {
                "World read lacks the matching source-defined fresh integer coordinate projection"
            }
            val seen = mutableSetOf<Tree>()
            if (methods.isEmpty()) return emptyList()
            val edges = mutableListOf<String>()
            for (unit in units) {
                fun reject(t: Tree): Nothing {
                    val pos = trees.sourcePositions.getStartPosition(unit, t)
                    throw ForgeTypedRegistryFieldPlanner.HeldField(Path.of(unit.sourceFile.toUri()),
                        unit.lineMap.getLineNumber(pos).toInt(), "Unsupported carrier subclass, method reference or consumer")
                }
                fun type(t: String): String = when (t) {
                    if (old) oldType else targetType -> "<position>"
                    if (old) "net.minecraft.world.biome.BiomeGenBase" else targetBiome -> "<biome>"
                    else -> t
                }
                fun enclosing(path: TreePath): String {
                    readConsumers[path.leaf]?.let { binding ->
                        if (!seen.add(path.leaf)) reject(path.leaf)
                        return "worldRead/" + binding
                    }
                    val method = trees.getElement(path) as? ExecutableElement ?: reject(path.leaf)
                    val owner = method.enclosingElement as? TypeElement ?: reject(path.leaf)
                    val argumentTypes = method.parameters.map { type(it.asType().toString()) }
                    val declared = method.simpleName.toString()
                    val name = if (old && owner.qualifiedName.contentEquals(world) &&
                        declared == "getBiomeGenForCoords" && argumentTypes == listOf("<position>")) "getBiome"
                        else declared
                    if (owner.qualifiedName.isEmpty() || method.isVarArgs || method.typeParameters.isNotEmpty()) reject(path.leaf)
                    return listOf(owner.qualifiedName, name, argumentTypes, type(method.returnType.toString()),
                        method.modifiers.map { it.name }.sorted()).joinToString("/")
                }
                object : TreePathScanner<Unit, Unit>() {
                    private fun edge(t: Tree) {
                        val method = trees.getElement(currentPath) as? ExecutableElement ?: return
                        val role = methods[method] ?: return
                        if (t is MemberReferenceTree) reject(t)
                        var parent = currentPath.parentPath
                        while (parent.leaf is ParenthesizedTree) parent = parent.parentPath
                        val consumer = when (parent.leaf) {
                            is MethodInvocationTree, is NewClassTree -> enclosing(parent)
                            is ReturnTree, is VariableTree, is ExpressionStatementTree -> parent.leaf.kind.name
                            else -> reject(t)
                        }
                        val line = unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit, t))
                        edges += listOf(unit.sourceFile.toUri(), line, t.kind, role, consumer).joinToString("|")
                    }
                    override fun visitClass(t: ClassTree, v: Unit?) {
                        val owner = trees.getElement(currentPath) as? TypeElement
                        if ((owner?.superclass as? DeclaredType)?.asElement() in closedHosts) reject(t)
                        super.visitClass(t, v)
                    }
                    override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                        edge(t)
                        super.visitMemberReference(t, v)
                    }
                    override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                        edge(t)
                        super.visitMethodInvocation(t, v)
                    }
                    override fun visitNewClass(t: NewClassTree, v: Unit?) {
                        edge(t)
                        super.visitNewClass(t, v)
                    }
                }.scan(unit, null)
            }
            require(seen.size == readConsumers.size) { "World read projection did not reach its selected consumer" }
            return edges
        }
    }
    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean, links: Bindings): List<Site> {
        if ("BlockPos" !in text && "getBiome" !in text) return emptyList()
        return Inspector(scope, text, if (old) oldType else targetType, links).collect()
    }

    private class Inspector(
        private val scope: ForgeTypedRegistryFieldPlanner.Scope,
        private val text: String,
        private val pos: String,
        private val links: Bindings
    ) {
        private val unit = scope.unit
        private val trees = scope.trees
        private val vector = pos.substringBeforeLast('.') + ".Vec3i"
        private val pending = IdentityHashMap<Tree, TreePath>()
        private val sites = mutableListOf<Site>()
        private var biomeImport: Tree? = null
        private var biomeReturn: Tree? = null
        private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        private fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        private fun hold(t: Tree): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(
            scope.file, line(t), "BlockPos is not a closed, qualified integer carrier or a verified generator handoff")
        private fun expect(t: Tree, condition: Boolean) { if (!condition) hold(t) }
        private fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t)
        private fun symbol(t: Tree): Element = trees.getElement(path(t)) ?: hold(t)
        private fun binary(e: Element?, owner: String) =
            e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null
        private fun parameters(m: ExecutableElement) = m.parameters.map { it.asType().toString() }
        private fun executable(t: Tree): ExecutableElement {
            val m = symbol(t) as? ExecutableElement ?: hold(t)
            expect(t, !m.isVarArgs && m.typeParameters.isEmpty() && Modifier.STATIC !in m.modifiers)
            return m
        }
        private fun record(t: Tree, shape: String) {
            val from = start(t)
            val to = trees.sourcePositions.getEndPosition(unit, t).toInt()
            expect(t, pending.remove(t) != null && from >= 0 && to in (from + 1)..text.length &&
                text.substring(from, to) == pos && binary(symbol(t), pos))
            sites += Site(from, to, line(t), shape)
        }

        fun collect(): List<Site> {
            object : TreePathScanner<Unit, Unit>() {
                override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                    biomeLookup(t, currentPath)
                    super.visitMethodInvocation(t, v)
                }
                private fun checkType(t: Tree) {
                    if (binary(trees.getElement(currentPath), pos)) pending[t] = currentPath
                }
                override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) {
                    if (t.identifier.contentEquals("BlockPos")) checkType(t)
                    super.visitMemberSelect(t, v)
                }
                override fun visitIdentifier(t: IdentifierTree, v: Unit?) {
                    if (t.name.contentEquals("BlockPos")) checkType(t)
                    super.visitIdentifier(t, v)
                }
            }.scan(unit, null)
            noOtherBiomeUses()
            val hosts = pending.values.map { p ->
                generateSequence(p) { it.parentPath }.map { it.leaf }.filterIsInstance<ClassTree>()
                    .firstOrNull() ?: hold(p.leaf)
            }.distinct().sortedBy { start(it) }
            for (host in hosts) {
                val owner = symbol(host) as? TypeElement ?: hold(host)
                expect(host, owner.nestingKind == NestingKind.TOP_LEVEL && owner.kind == ElementKind.CLASS &&
                    owner.typeParameters.isEmpty() && trees.getPath(owner) != null)
                val base = (owner.superclass as? DeclaredType)?.asElement()
                when {
                    binary(base, "java.lang.Object") && owner.interfaces.isEmpty() -> carrier(host, owner)
                    binary(base, generator) -> callback(host, owner, base as TypeElement)
                    else -> hold(host)
                }
            }
            if (pending.isNotEmpty()) hold(pending.keys.minBy { start(it) })
            return sites.sortedBy { it.from }
        }


        private fun biomeLookup(call: MethodInvocationTree, current: TreePath) {
            val name = if (pos == oldType) "getBiomeGenForCoords" else "getBiome"
            val select = call.methodSelect as? MemberSelectTree ?: return
            if (!select.identifier.contentEquals(name)) return
            val lookup = trees.getElement(current) as? ExecutableElement ?: return
            if (!binary(lookup.enclosingElement, world)) return
            val biome = if (pos == oldType) "net.minecraft.world.biome.BiomeGenBase" else targetBiome
            expect(call, lookup.modifiers == setOf(Modifier.PUBLIC) && !lookup.isVarArgs &&
                parameters(lookup) == listOf(pos) && lookup.returnType.toString() == biome &&
                call.typeArguments.isEmpty() && call.arguments.size == 1)
            val method = generateSequence(current) { it.parentPath }.map { it.leaf }
                .filterIsInstance<MethodTree>().firstOrNull() ?: hold(call)
            val context = executable(method)
            val owner = context.enclosingElement as? TypeElement ?: hold(method)
            val receiver = select.expression as? IdentifierTree ?: hold(call)
            val field = symbol(receiver) as? VariableElement ?: hold(receiver)
            expect(method, owner.nestingKind == NestingKind.TOP_LEVEL && owner.typeParameters.isEmpty() &&
                binary((owner.superclass as? DeclaredType)?.asElement(), "java.lang.Object") && owner.interfaces.isEmpty() &&
                context.modifiers == setOf(Modifier.PUBLIC) && context.parameters.size == 1 &&
                (method.body?.statements?.singleOrNull() as? ReturnTree)?.expression === call &&
                field.enclosingElement == owner && field.kind == ElementKind.FIELD &&
                field.modifiers - Modifier.FINAL == setOf(Modifier.PRIVATE) &&
                binary((field.asType() as? DeclaredType)?.asElement(), world))
            val projection = call.arguments.single() as? MethodInvocationTree ?: hold(call)
            val project = executable(projection)
            val projectionOwner = project.enclosingElement as? TypeElement ?: hold(projection)
            val base = (projection.methodSelect as? MemberSelectTree)?.expression as? IdentifierTree ?: hold(projection)
            val parameter = context.parameters.single()
            expect(projection, symbol(base) == parameter && project.parameters.isEmpty() &&
                projection.arguments.isEmpty() && projection.typeArguments.isEmpty() && trees.getPath(project) != null &&
                project.modifiers == setOf(Modifier.PUBLIC) && project.returnType.toString() == pos &&
                (parameter.asType() as? DeclaredType)?.asElement() == projectionOwner &&
                projectionOwner.typeParameters.isEmpty() && projectionOwner.nestingKind == NestingKind.TOP_LEVEL)
            val shape = listOf(owner.qualifiedName, context.simpleName, field.simpleName,
                projectionOwner.qualifiedName, project.simpleName).joinToString("/")
            val returnType = method.returnType as? IdentifierTree ?: hold(method)
            val import = unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == biome }
                ?.qualifiedIdentifier ?: hold(method)
            val simple = biome.substringAfterLast('.')
            expect(returnType, binary(symbol(returnType), biome) && returnType.name.contentEquals(simple))
            expect(import, binary(symbol(import), biome))
            val begin = start(call)
            val end = trees.sourcePositions.getEndPosition(unit, call).toInt()
            val right = trees.sourcePositions.getEndPosition(unit, select).toInt()
            val left = right - name.length
            expect(select, begin >= 0 && end in (begin + 1)..text.length && left > begin &&
                right < end && text.substring(left - 1, right) == "." + name)
            sites += Site(left, right, line(call), "lookup/$shape", Kind.LOOKUP, begin, end)
            fun nominal(t: Tree, literal: String, kind: Kind) {
                val from = start(t)
                val to = trees.sourcePositions.getEndPosition(unit, t).toInt()
                expect(t, from >= 0 && to in (from + 1)..text.length && text.substring(from, to) == literal)
                sites += Site(from, to, line(t), "$kind/$shape", kind)
            }
            nominal(import, biome, Kind.BIOME_IMPORT)
            nominal(returnType, simple, Kind.BIOME_RETURN)
            expect(call, biomeImport == null)
            biomeImport = import
            biomeReturn = returnType
            links.declare(context, "biome/$shape")
            links.consumes(project)
        }

        private fun noOtherBiomeUses() {
            if (biomeImport == null) return
            val biome = if (pos == oldType) "net.minecraft.world.biome.BiomeGenBase" else targetBiome
            object : TreePathScanner<Unit, Unit>() {
                private fun check(t: Tree) {
                    if (t !== biomeImport && t !== biomeReturn &&
                        binary(trees.getElement(currentPath), biome)) hold(t)
                }
                override fun visitIdentifier(t: IdentifierTree, v: Unit?) { check(t); super.visitIdentifier(t, v) }
                override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) { check(t); super.visitMemberSelect(t, v) }
            }.scan(unit, null)
        }

        private fun carrier(host: ClassTree, owner: TypeElement) {
            val methods = host.members.filterIsInstance<MethodTree>()
            val constructors = methods.filter { it.returnType == null }
            val snapshot = constructors.singleOrNull {
                it.parameters.size == 1 && pending.containsKey(it.parameters.single().type)
            } ?: hold(host)
            val factory = methods.singleOrNull { pending.containsKey(it.returnType) } ?: hold(host)
            val from = executable(snapshot)
            val to = executable(factory)
            expect(host, constructors.size == 2 && parameters(from) == listOf(pos) &&
                from.modifiers == setOf(Modifier.PUBLIC) && to.modifiers == setOf(Modifier.PUBLIC) &&
                to.parameters.isEmpty() && to.returnType.toString() == pos &&
                methods.count { it.name == factory.name } == 1)
            val argument = from.parameters.single()
            val dispatch = (snapshot.body?.statements?.singleOrNull() as? ExpressionStatementTree)
                ?.expression as? MethodInvocationTree ?: hold(snapshot)
            val primitive = executable(dispatch)
            expect(dispatch, dispatch.methodSelect.toString() == "this" && dispatch.typeArguments.isEmpty() &&
                primitive.kind == ElementKind.CONSTRUCTOR && primitive.enclosingElement == owner &&
                parameters(primitive) == integers && dispatch.arguments.size == 3)
            for ((index, arg) in dispatch.arguments.withIndex()) {
                val read = arg as? MethodInvocationTree ?: hold(arg)
                val select = read.methodSelect as? MemberSelectTree ?: hold(read)
                val getter = executable(read)
                expect(read, read.arguments.isEmpty() && read.typeArguments.isEmpty() &&
                    select.expression is IdentifierTree && symbol(select.expression) == argument &&
                    getter.simpleName.contentEquals(axes[index]) && getter.parameters.isEmpty() &&
                    getter.returnType.kind == TypeKind.INT && getter.modifiers == setOf(Modifier.PUBLIC) &&
                    binary(getter.enclosingElement, vector))
            }
            val assignments = trees.getTree(primitive)?.body?.statements
                ?.filter { start(it) >= 0 && trees.sourcePositions.getEndPosition(unit, it) >= 0 } ?: hold(host)
            expect(host, assignments.size == 3)
            val fields = assignments.mapIndexed { i, statement ->
                val write = (statement as? ExpressionStatementTree)?.expression as? AssignmentTree ?: hold(statement)
                val lhs = write.variable as? MemberSelectTree ?: hold(write)
                val field = symbol(lhs) as? VariableElement ?: hold(lhs)
                expect(write, lhs.expression.toString() == "this" && field.kind == ElementKind.FIELD &&
                    field.enclosingElement == owner && field.asType().kind == TypeKind.INT &&
                    field.modifiers - Modifier.FINAL == setOf(Modifier.PRIVATE) &&
                    write.expression is IdentifierTree && symbol(write.expression) == primitive.parameters[i])
                field
            }
            expect(host, fields.distinct().size == 3)
            val allocation = (factory.body?.statements?.singleOrNull() as? ReturnTree)
                ?.expression as? NewClassTree ?: hold(factory)
            val output = executable(allocation)
            expect(allocation, allocation.classBody == null && allocation.enclosingExpression == null &&
                allocation.typeArguments.isEmpty() && output.kind == ElementKind.CONSTRUCTOR &&
                binary(output.enclosingElement, pos) && output.modifiers == setOf(Modifier.PUBLIC) &&
                parameters(output) == integers && allocation.arguments.size == 3)
            for ((i, arg) in allocation.arguments.withIndex()) {
                expect(arg, (arg is IdentifierTree || arg is MemberSelectTree && arg.expression.toString() == "this") &&
                    symbol(arg) == fields[i])
            }
            val shape = listOf(owner.qualifiedName, to.simpleName, fields.map { it.simpleName }).joinToString("/")
            links.declare(from, "snapshot/$shape")
            links.declare(to, "fresh/$shape")
            record(snapshot.parameters.single().type, "snapshot/$shape")
            record(factory.returnType, "return/$shape")
            record(allocation.identifier, "fresh/$shape")
        }

        private fun callback(host: ClassTree, owner: TypeElement, base: TypeElement) {
            val signature = listOf("net.minecraft.world.World", "java.util.Random", pos)
            val native = base.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
                it.simpleName.contentEquals("generate") && parameters(it) == signature &&
                    it.returnType.kind == TypeKind.BOOLEAN && it.modifiers == setOf(Modifier.PUBLIC, Modifier.ABSTRACT)
            } ?: hold(host)
            val method = host.members.filterIsInstance<MethodTree>().singleOrNull {
                it.parameters.size == 3 && pending.containsKey(it.parameters.last().type)
            } ?: hold(host)
            val bound = executable(method)
            expect(method, parameters(bound) == signature && bound.modifiers == setOf(Modifier.PUBLIC) &&
                scope.elements.overrides(bound, native, owner))
            val call = (method.body?.statements?.singleOrNull() as? ReturnTree)
                ?.expression as? MethodInvocationTree ?: hold(method)
            val forwarded = executable(call)
            expect(call, call.methodSelect is IdentifierTree && call.typeArguments.isEmpty() &&
                forwarded.enclosingElement == owner && trees.getPath(forwarded) != null &&
                forwarded.returnType.kind == TypeKind.BOOLEAN && call.arguments.size == 3)
            val roles = call.arguments.mapIndexed { i, arg ->
                val param = bound.parameters[i]
                if (arg is IdentifierTree && i != 2 && symbol(arg) == param) {
                    signature[i]
                } else {
                    val wrap = arg as? NewClassTree ?: hold(arg)
                    val ctor = executable(wrap)
                    val authored = ctor.enclosingElement as? TypeElement ?: hold(arg)
                    val value = wrap.arguments.singleOrNull() as? IdentifierTree ?: hold(arg)
                    expect(wrap, wrap.classBody == null && wrap.enclosingExpression == null &&
                        wrap.typeArguments.isEmpty() && ctor.kind == ElementKind.CONSTRUCTOR &&
                        trees.getPath(ctor) != null && authored.nestingKind == NestingKind.TOP_LEVEL &&
                        authored.typeParameters.isEmpty() && parameters(ctor) == listOf(signature[i]) &&
                        symbol(value) == param)
                    if (i == 2) links.consumes(ctor)
                    authored.qualifiedName.toString()
                }
            }
            expect(call, roles == parameters(forwarded))
            links.declare(bound, "callback/" + owner.qualifiedName, closed = false)
            record(method.parameters.last().type,
                "generator/" + owner.qualifiedName + "/" + forwarded.simpleName + "/" + roles.joinToString("/"))
        }
    }
}
