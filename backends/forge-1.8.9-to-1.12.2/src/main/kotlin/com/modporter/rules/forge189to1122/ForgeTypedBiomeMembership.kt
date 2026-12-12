package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeMirror

/** Identity, closed membership and private sets. Never rewrite the platform dictionary globally. */
internal object ForgeTypedBiomeMembership {
    const val profile = "forge1122-typed-incremental-biome-membership-v1"
    const val module = "forge1122-native-biome-tags-runtime/1"
    const val sha = "867ac79dbc34c3f5dc3f4445144a48fddb9dd74267262e14dd8407ebb44d9ee1"
    const val prefix = "biomeMembership|"
    const val helper = "com.modporter.runtime.forge1122.biome.NativeBiomeTags"
    const val token = "com.modporter.runtime.forge1122.biome.LegacyBiomeType"
    const val abi = "forge1122-native-biome-tags/1"
    private const val source = "net.minecraft.world.biome.BiomeGenBase"
    private const val target = "net.minecraft.world.biome.Biome"
    private const val dictionary = "net.minecraftforge.common.BiomeDictionary"
    private const val nativeTag = "$dictionary.Type"
    private const val string = "java.lang.String"
    private const val set = "java.util.Set"
    private const val hash = "java.util.HashSet"

    data class Proof(val edits: Map<Path, List<ForgeTypedBiomeNames.Selection>>,
                     val edges: List<String>, val regions: List<ForgeTypedBiomeNames.Region>)
    private enum class Role { BIOME, SET, ARRAY, TOKEN }

    // The ordinary successors still run after admission. On a hold they must not
    // partially rewrite an unrelated generator signature or field in the same port.
    fun guarded(chain: List<Pass>, admission: String = profile): List<Pass> {
        val admits = mutableSetOf<Pair<Path, Boolean>>()
        return chain.mapIndexed { index, pass ->
            object : Pass by pass {
                private fun run(path: Path, write: Boolean): PassResult {
                    val key = path.toAbsolutePath().normalize() to write
                    synchronized(admits) {
                        if (index == 0) admits.remove(key)
                        else if (key !in admits) return PassResult(pass.name, emptyList(),
                            skipped = listOf("Biome dictionary scope was not admitted"))
                        Unit
                    }
                    val result = if (write) pass.apply(path) else pass.analyze(path)
                    if (index == 0 && admission in result.acceptedMatches && result.refusals.isEmpty() &&
                        result.errors.isEmpty() && result.fallbacks.isEmpty()) synchronized(admits) { admits.add(key) }
                    return result
                }
                override fun analyze(projectDir: Path) = run(projectDir, false)
                override fun apply(projectDir: Path) = run(projectDir, true)
            }
        }
    }

    fun inspect(sources: Map<Path, String>, units: List<CompilationUnitTree>, trees: Trees,
                old: Boolean, names: ForgeTypedBiomeNames.Proof, links: ForgeTypedCoordinateCarrier.Bindings,
                inputs: Forge189BiomeRegistryInputs): Proof =
        Planner(trees, old, names, links, inputs).run(sources, units)

    private class Planner(val trees: Trees, val old: Boolean, val names: ForgeTypedBiomeNames.Proof,
                          val links: ForgeTypedCoordinateCarrier.Bindings, val inputs: Forge189BiomeRegistryInputs) {
        private val base = if (old) source else target
        private val tag = if (old) nativeTag else token
        private val edits = mutableMapOf<Path, MutableList<ForgeTypedBiomeNames.Selection>>()
        private val edges = mutableListOf<String>()
        private val regions = mutableListOf<ForgeTypedBiomeNames.Region>()
        private val roles = IdentityHashMap<Element, Role>()
        private val signatures = mutableSetOf<ExecutableElement>()
        private val factories = mutableSetOf<ExecutableElement>()
        private val closedOwners = mutableSetOf<TypeElement>()
        private val called = mutableSetOf<ExecutableElement>()
        private val operations = mutableSetOf<String>()
        private fun binary(e: Element?, fq: String) =
            e is TypeElement && e.qualifiedName.contentEquals(fq) && trees.getPath(e) == null
        private fun isType(t: TypeMirror?, fq: String): Boolean =
            t is DeclaredType && t.typeArguments.isEmpty() && binary(t.asElement(), fq)
        private fun role(t: TypeMirror?): Role? = when {
            isType(t, base) -> Role.BIOME
            isType(t, tag) -> Role.TOKEN
            t is ArrayType && isType(t.componentType, tag) -> Role.ARRAY
            t is DeclaredType && binary(t.asElement(), set) && isType(t.typeArguments.singleOrNull(), tag) -> Role.SET
            else -> null
        }

        fun run(sources: Map<Path, String>, units: List<CompilationUnitTree>): Proof {
            val scans = units.map { unit ->
                val file = Path.of(unit.sourceFile.toUri())
                Scan(file, unit, sources.getValue(file))
            }
            scans.forEach { it.declarations() }
            scans.forEach { it.uses() }
            require(operations.containsAll(listOf("types", "parse", "contains")) && factories.isNotEmpty() &&
                called.containsAll(factories)) { "Require a closed original dictionary parse and membership query" }
            return Proof(edits, edges.sorted(), regions)
        }

        private inner class Scan(val file: Path, val unit: CompilationUnitTree, val text: String) {
            private val typeTokens = mutableSetOf<Tree>()
            private val projectors = names.projectors.filter { it.file == file }
            private var needsImport = false
            private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
            private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
            private fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            private fun excluded(t: Tree) = projectors.any { start(t) in it.from until it.to }
            private fun fail(t: Tree, why: String): Nothing =
                throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), "Biome dictionary: $why")
            private fun check(t: Tree, valid: Boolean, why: String = "unresolved or escaping source role") {
                if (!valid) fail(t, why)
            }
            private fun path(t: Tree) = TreePath.getPath(unit, t) ?: fail(t, "missing compiler path")
            private fun element(t: Tree) = trees.getElement(path(t))
            private fun local(t: Tree, expected: Role): VariableElement {
                val e = element(t) as? VariableElement ?: fail(t, "expected a stable value")
                check(t, t is IdentifierTree && roles[e] == expected, "not an attributed local or parameter")
                return e
            }
            private fun replace(t: Tree, before: String, after: String) {
                val a = start(t)
                val b = end(t)
                check(t, a >= 0 && b in (a + 1)..text.length &&
                    text.substring(a, b) == (if (old) before else after), "unsupported physical spelling")
                edits.getOrPut(file) { mutableListOf() } += ForgeTypedBiomeNames.Selection(a, b, after, line(t))
            }
            private fun signature(m: ExecutableElement): String {
                fun type(t: TypeMirror) = role(t)?.let { "#$it" } ?: t.toString()
                return listOf(m.enclosingElement, m.simpleName, m.parameters.map { type(it.asType()) },
                    type(m.returnType), m.modifiers.map { it.name }.sorted()).joinToString("/")
            }
            private fun edge(t: Tree, kind: String, vararg items: Any) {
                regions += ForgeTypedBiomeNames.Region(file, start(t), end(t))
                edges += listOf(file.toUri(), line(t), kind, items.toList()).joinToString("|")
            }
            private fun tokenType(t: Tree) {
                check(t, binary(element(t), tag))
                typeTokens += t
                replace(t, "BiomeDictionary.Type", token)
            }
            private fun parameter(t: Tree, raw: String) {
                val p = t as? ParameterizedTypeTree ?: fail(t, "expected an explicit collection type")
                check(t, binary(element(p.type), raw) && p.typeArguments.size == 1)
                tokenType(p.typeArguments.single())
            }
            private fun declaration(t: VariableTree, kind: Role, v: VariableElement) {
                check(t, roles.put(v, kind) == null)
                val param = v.kind == ElementKind.PARAMETER
                val local = v.kind == ElementKind.LOCAL_VARIABLE
                val field = v.kind == ElementKind.FIELD && Modifier.PRIVATE in v.modifiers
                when (kind) {
                    Role.BIOME -> {
                        check(t, (param || local) && t.type is IdentifierTree && binary(element(t.type), base))
                        typeTokens += t.type
                        replace(t.type, "BiomeGenBase", "Biome")
                        needsImport = true
                        if (local) {
                            val init = t.initializer as? MethodInvocationTree ?: fail(t, "unproven local biome")
                            val f = element(init) as? ExecutableElement ?: fail(t, "unresolved biome producer")
                            check(t, links.isBiomeProjection(f), "producer is not the matching bound World read")
                            edge(init, "producer", signature(f), v.simpleName)
                        }
                    }
                    Role.ARRAY -> {
                        check(t, param || local && t.initializer is MethodInvocationTree)
                        tokenType((t.type as? ArrayTypeTree)?.type ?: fail(t, "not a direct tag array"))
                    }
                    Role.SET -> {
                        check(t, param || local || field, "public or escaping dictionary set")
                        parameter(t.type, set)
                        if (!param) {
                            val make = t.initializer as? NewClassTree ?: fail(t, "set is not freshly allocated")
                            val ctor = element(make) as? ExecutableElement ?: fail(t, "unresolved set constructor")
                            check(t, binary(ctor.enclosingElement, hash) && make.arguments.isEmpty() &&
                                make.classBody == null && make.enclosingExpression == null)
                            parameter(make.identifier, hash)
                        }
                    }
                    Role.TOKEN -> {
                        check(t, local && path(t).parentPath.leaf is EnhancedForLoopTree)
                        tokenType(t.type)
                    }
                }
                edge(t.type, "variable", kind, v.kind, v.simpleName)
            }

            fun declarations() {
                check(unit, !old || helper !in text && token !in text && "modporter_biome_tags_1122" !in text,
                    "competing runtime declaration")
                object : TreePathScanner<Unit, Unit>() {
                    override fun visitVariable(t: VariableTree, v: Unit?) {
                        val variable = trees.getElement(currentPath) as? VariableElement
                        val kind = role(variable?.asType())
                        if (variable != null && kind != null && !excluded(t)) declaration(t, kind, variable)
                        super.visitVariable(t, v)
                    }
                    override fun visitMethod(t: MethodTree, v: Unit?) {
                        val method = trees.getElement(currentPath) as? ExecutableElement
                        if (method != null && !excluded(t) && !links.isBiomeProjection(method)) {
                            val result = role(method.returnType)
                            val params = method.parameters.mapNotNull { role(it.asType()) }
                            if (params.isNotEmpty() || result != null) {
                                val host = method.enclosingElement as? TypeElement ?: fail(t, "unbound method owner")
                                check(t, method.kind == ElementKind.METHOD && !method.isVarArgs &&
                                    method.typeParameters.isEmpty() && host.nestingKind == NestingKind.TOP_LEVEL &&
                                    host.typeParameters.isEmpty() && host.interfaces.isEmpty() &&
                                    isType(host.superclass, "java.lang.Object") && t.body != null &&
                                    host.enclosedElements.filterIsInstance<ExecutableElement>().count {
                                        it.simpleName == method.simpleName
                                    } == 1, "inherited, generic or overloaded boundary")
                                if (result != null || params.any { it != Role.BIOME })
                                    check(t, Modifier.PRIVATE in method.modifiers, "escaping dictionary API")
                                if (result != null) {
                                    check(t, result == Role.SET && method.parameters.size == 1 &&
                                        method.parameters.single().asType().toString() == "java.lang.String[]",
                                        "expected a private set parser")
                                    parameter(t.returnType, set)
                                    factories += method
                                }
                                signatures += method
                                closedOwners += host
                                edge(t, "declaration", signature(method))
                            }
                        }
                        super.visitMethod(t, v)
                    }
                }.scan(unit, null)
                if (needsImport) {
                    val imp = unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == base }
                        ?: fail(unit, "explicit biome import required")
                    check(imp, binary(element(imp.qualifiedIdentifier), base))
                    replace(imp.qualifiedIdentifier, source, target)
                }
            }

            private fun invoked(t: MethodInvocationTree): ExecutableElement =
                element(t) as? ExecutableElement ?: fail(t, "unbound call")

            private fun projectCall(t: MethodInvocationTree, m: ExecutableElement) {
                check(t, t.arguments.size == m.parameters.size && t.typeArguments.isEmpty())
                val names = t.arguments.zip(m.parameters).map { (a, p) ->
                    roles[p]?.let { local(a, it).simpleName.toString() } ?: "-"
                }
                if (m in factories) {
                    val assign = path(t).parentPath.leaf as? AssignmentTree ?: fail(t, "set return escapes")
                    val dest = local(assign.variable, Role.SET)
                    check(t, assign.expression === t && dest.kind == ElementKind.FIELD)
                }
                called += m
                edge(t, "call", signature(m), names)
            }

            private fun field(t: ExpressionTree, receiver: ExpressionTree, op: String) {
                val variable = local(receiver, Role.BIOME)
                val name = variable.simpleName.toString()
                val parent = path(t).parentPath.leaf
                if (op == "name") {
                    val select = parent as? MemberSelectTree ?: fail(t, "name escapes its exact case fold")
                    val fold = path(select).parentPath.leaf as? MethodInvocationTree ?: fail(t, "missing case fold")
                    val method = invoked(fold)
                    check(t, select.expression === t && binary(method.enclosingElement, string) &&
                        method.simpleName.contentEquals("toLowerCase") && fold.arguments.isEmpty() &&
                        isType(method.returnType, string))
                    edge(fold, "fold", signature(method))
                } else {
                    val test = parent as? BinaryTree ?: fail(t, "expected a biome-id equality test")
                    check(t, test.kind == Tree.Kind.EQUAL_TO || test.kind == Tree.Kind.NOT_EQUAL_TO)
                    for (side in listOf(test.leftOperand, test.rightOperand)) {
                        val e = element(side)
                        check(side, if (old) e is VariableElement && binary(e.enclosingElement, base) &&
                            e.simpleName.contentEquals("biomeID") else e is ExecutableElement &&
                            binary(e.enclosingElement, helper) && e.simpleName.contentEquals("id"))
                    }
                    edge(t, "compare", test.kind, t === test.leftOperand)
                }
                val spelling = if (op == "name") "biomeName" else "biomeID"
                replace(t, "$name.$spelling", "$helper.$op(\"$abi\", $name)")
                edge(t, op, name)
            }

            private fun dictionaryCall(t: MethodInvocationTree, method: ExecutableElement) {
                val name = method.simpleName.toString()
                val op = when {
                    old && binary(method.enclosingElement, nativeTag) && name == "valueOf" -> "parse"
                    old && binary(method.enclosingElement, dictionary) && name == "getTypesForBiome" -> "types"
                    !old && binary(method.enclosingElement, helper) && name in setOf("parse", "types", "id", "name") -> name
                    else -> fail(t, "unsupported dictionary call or mutation")
                }
                val select = t.methodSelect as? MemberSelectTree ?: fail(t, "expected a type-qualified call")
                check(t, Modifier.STATIC in method.modifiers && Modifier.PUBLIC in method.modifiers &&
                    !method.isVarArgs && t.typeArguments.isEmpty() && method.enclosingElement === element(select.expression) &&
                    t.arguments.size == (if (old) 1 else if (op == "types") 3 else 2))
                val argument = t.arguments.last()
                if (op == "id" || op == "name") {
                    check(t, isType(method.parameters.last().asType(), target) &&
                        method.returnType.toString() == if (op == "id") "int" else string)
                    field(t, argument, op)
                    return
                }
                val expected = if (op == "parse") string else base
                val label = (argument as? IdentifierTree)?.name?.toString() ?: fail(t, "nontrivial operand")
                check(t, isType(method.parameters.last().asType(), expected) &&
                    isType(trees.getTypeMirror(path(argument)), expected))
                val parent = path(t).parentPath.leaf
                if (op == "parse") {
                    val add = parent as? MethodInvocationTree ?: fail(t, "parsed token escapes")
                    val receiver = add.methodSelect as? MemberSelectTree ?: fail(t, "set add receiver")
                    val dest = local(receiver.expression, Role.SET)
                    val symbol = element(argument) as? VariableElement ?: fail(t, "parse operand")
                    check(t, dest.kind == ElementKind.LOCAL_VARIABLE && dest.enclosingElement in factories &&
                        symbol.kind == ElementKind.LOCAL_VARIABLE && role(method.returnType) == Role.TOKEN &&
                        receiver.identifier.contentEquals("add") && add.arguments.singleOrNull() === t)
                    replace(t, "BiomeDictionary.Type.valueOf($label)", "$helper.parse(\"$abi\", $label)")
                } else {
                    local(argument, Role.BIOME)
                    val array = parent as? VariableTree ?: fail(t, "type array escapes")
                    check(t, roles[element(array)] == Role.ARRAY && array.initializer === t && role(method.returnType) == Role.ARRAY)
                    val pins = inputs.pins
                    replace(t, "BiomeDictionary.getTypesForBiome($label)", "$helper.types(\"$abi\", \"$pins\", $label)")
                }
                operations += op
                edge(t, op, label)
            }

            private fun collectionCall(value: Tree, owner: VariableElement, select: MemberSelectTree) {
                val call = path(select).parentPath.leaf as? MethodInvocationTree ?: fail(select, "escaping set")
                val method = invoked(call)
                val name = method.simpleName.toString()
                check(call, select.expression === value && binary(method.enclosingElement, set) &&
                    call.typeArguments.isEmpty() && method.returnType.toString() == "boolean")
                when (name) {
                    "add" -> {
                        val item = call.arguments.singleOrNull() as? MethodInvocationTree ?: fail(call, "set write")
                        val parser = invoked(item)
                        check(item, owner.enclosingElement in factories &&
                            binary(parser.enclosingElement, if (old) nativeTag else helper) &&
                            parser.simpleName.contentEquals(if (old) "valueOf" else "parse"))
                    }
                    "contains" -> {
                        local(call.arguments.singleOrNull() ?: fail(call, "non-token membership"), Role.TOKEN)
                        operations += name
                    }
                    "isEmpty" -> check(call, call.arguments.isEmpty())
                    else -> fail(call, "set escapes, mutates or observes hash iteration")
                }
                edge(call, "set", owner.simpleName, signature(method))
            }

            private fun occurrence(t: Tree, p: TreePath, variable: VariableElement, kind: Role) {
                check(t, t is IdentifierTree, "qualified or indirect access")
                val parent = p.parentPath.leaf
                when (parent) {
                    is MethodInvocationTree -> {
                        val call = invoked(parent)
                        val index = parent.arguments.indexOfFirst { it === t }
                        check(t, index >= 0)
                        when {
                            call in signatures -> check(t, roles[call.parameters[index]] == kind)
                            kind == Role.BIOME -> check(t, index == parent.arguments.lastIndex &&
                                binary(call.enclosingElement, if (old) dictionary else helper))
                            kind == Role.TOKEN -> {
                                val member = parent.methodSelect as? MemberSelectTree ?: fail(t, "token escapes")
                                local(member.expression, Role.SET)
                                check(t, member.identifier.contentEquals("contains"))
                            }
                            else -> fail(t, "value reaches an unproven call")
                        }
                    }
                    is MemberSelectTree -> when (kind) {
                        Role.BIOME -> {
                            val member = element(parent) as? VariableElement ?: fail(t, "non-field biome access")
                            check(t, old && binary(member.enclosingElement, base) && Modifier.PUBLIC in member.modifiers &&
                                Modifier.STATIC !in member.modifiers && parent.expression === t)
                            when (parent.identifier.toString()) {
                                "biomeName" -> {
                                    check(t, isType(member.asType(), string))
                                    field(parent, t as ExpressionTree, "name")
                                }
                                "biomeID" -> {
                                    check(t, member.asType().toString() == "int" && Modifier.FINAL in member.modifiers)
                                    field(parent, t as ExpressionTree, "id")
                                }
                                else -> fail(t, "unbound biome member")
                            }
                        }
                        Role.SET -> collectionCall(t, variable, parent)
                        else -> fail(t, "array or token escapes")
                    }
                    is EnhancedForLoopTree -> check(t, kind == Role.ARRAY && parent.expression === t &&
                        roles[element(parent.variable)] == Role.TOKEN)
                    is AssignmentTree -> {
                        val method = parent.expression as? MethodInvocationTree ?: fail(t, "open set replacement")
                        check(t, kind == Role.SET && parent.variable === t && variable.kind == ElementKind.FIELD &&
                            invoked(method) in factories)
                    }
                    is ReturnTree -> check(t, kind == Role.SET && variable.kind == ElementKind.LOCAL_VARIABLE &&
                        variable.enclosingElement in factories)
                    else -> fail(t, "unsupported value consumption")
                }
                edge(t, "use", kind, variable.simpleName, variable.kind)
            }

            fun uses() {
                object : TreePathScanner<Unit, Unit>() {
                    override fun visitImport(t: ImportTree, v: Unit?) = Unit
                    override fun visitClass(t: ClassTree, v: Unit?) {
                        val e = trees.getElement(currentPath) as? TypeElement
                        check(t, (e?.superclass as? DeclaredType)?.asElement() !in closedOwners,
                            "subclass of a changed declaration")
                        super.visitClass(t, v)
                    }
                    override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) {
                        val m = trees.getElement(currentPath) as? ExecutableElement
                        if (m != null && (m in signatures || binary(m.enclosingElement, base) ||
                            binary(m.enclosingElement, dictionary) || binary(m.enclosingElement, tag) ||
                            binary(m.enclosingElement, helper))) fail(t, "escaping method reference")
                        super.visitMemberReference(t, v)
                    }
                    override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                        val m = trees.getElement(currentPath) as? ExecutableElement
                        if (m != null) {
                            when {
                                m in signatures -> projectCall(t, m)
                                binary(m.enclosingElement, dictionary) -> dictionaryCall(t, m)
                                binary(m.enclosingElement, helper) || binary(m.enclosingElement, tag) ->
                                    if (!excluded(t)) dictionaryCall(t, m)
                                binary(m.enclosingElement, base) && m.simpleName.contentEquals("setBiomeName") ->
                                    fail(t, "mutable source name")
                            }
                        }
                        super.visitMethodInvocation(t, v)
                    }
                    override fun visitVariable(t: VariableTree, v: Unit?) {
                        if (roles[trees.getElement(currentPath)] == Role.ARRAY && t.initializer != null) {
                            val call = t.initializer as? MethodInvocationTree ?: fail(t, "non-dictionary array")
                            val f = invoked(call)
                            check(t, binary(f.enclosingElement, if (old) dictionary else helper) &&
                                f.simpleName.contentEquals(if (old) "getTypesForBiome" else "types"))
                        }
                        super.visitVariable(t, v)
                    }
                    private fun reference(t: Tree) {
                        val item = trees.getElement(currentPath) ?: return
                        val kind = roles[item]
                        if (kind != null && item is VariableElement) occurrence(t, currentPath, item, kind)
                        if (t in typeTokens) return
                        if (binary(item, base) && !excluded(t)) {
                            val m = currentPath.parentPath.leaf as? MethodTree ?: fail(t, "open biome type")
                            val f = element(m) as? ExecutableElement ?: fail(t, "missing biome method")
                            check(t, m.returnType === t && links.isBiomeProjection(f), "unproven biome producer")
                        }
                        if (binary(item, tag) && !excluded(t)) {
                            val parent = currentPath.parentPath.leaf as? MemberSelectTree ?: fail(t, "open tag type")
                            check(t, old && parent.expression === t && parent.identifier.contentEquals("valueOf"))
                        }
                        if (item is VariableElement && !excluded(t) && (binary(item.enclosingElement, base) ||
                            binary(item.enclosingElement, tag))) {
                            check(t, t is MemberSelectTree && roles[element(t.expression)] == Role.BIOME,
                                "unproven stock field")
                        }
                    }
                    override fun visitIdentifier(t: IdentifierTree, v: Unit?) {
                        reference(t)
                        super.visitIdentifier(t, v)
                    }
                    override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) {
                        reference(t)
                        super.visitMemberSelect(t, v)
                    }
                }.scan(unit, null)
            }
        }
    }
}
