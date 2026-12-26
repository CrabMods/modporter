package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * Block entity construction and data contracts.
 *
 * BlockEntityType.Builder is gone in 26.1.2; `Builder.of(factory, blocks...).build(null)` constructed
 * `new BlockEntityType<>(factory, ImmutableSet.copyOf(blocks), null)` and becomes the target
 * `BlockEntityType(BlockEntitySupplier, Set<Block>)` constructor with the same block set.
 *
 * BlockEntity#saveAdditional/loadAdditional and IBlockEntityExtension#handleUpdateTag received the complete compound and
 * registries in 1.21.1; in 26.1.2 they receive a ValueOutput/ValueInput over the same compound (BlockEntity#saveWithoutMetadata
 * and #loadWithComponents create TagValueOutput/TagValueInput with the caller's registries). Source bodies keep their
 * compound code through an exact compound view: a reader sees a copy of the complete input, and a writer writes a fresh
 * compound that is stored into the output at the end. Super calls run at their original position against that compound.
 */
class Neo2612BlockEntityContracts {
    private var helper: String? = null

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        builders(unit, types, actions)
        val io = lazy { helper(project) }
        dataComponents(unit, actions)
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (packetReader(method)) { convertPacket(method, io, actions); continue }
            if (componentRemover(method)) { convertComponentRemover(method, actions); continue }
            val kind = dataKind(method) ?: continue
            convert(method, kind, io, actions)
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "setBlockEntityData" && call.arguments.size == 3) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName != "net.minecraft.world.item.BlockItem") continue
                if (call.getArgument(1).toString() == "modporterBlockEntityTypeOf(stack)") continue
                actions += {
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(io.value), "setBlockEntityData")
                        .addArgument(call.getArgument(0).clone()).addArgument(call.getArgument(1).clone()).addArgument(call.getArgument(2).clone())
                    check(call.replace(replacement))
                }
                continue
            }
            if (call.nameAsString !in DATA_METHODS || call.arguments.size != 2) continue
            val resolved = call.resolve()
            if (!legacyDataMethod(resolved)) continue
            val scope = call.scope.orElse(null)
            val receiver = when (scope) {
                null, is ThisExpr -> "this"
                is SuperExpr -> {
                    require(!scope.typeName.isPresent) { "Qualified super data call needs an explicit owner transport: $call" }
                    "super"
                }
                is NameExpr -> scope.nameAsString
                else -> throw IllegalArgumentException("Block entity data call receiver has evaluation effects: $call")
            }
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val direct = scope is SuperExpr && call.nameAsString != "saveAdditional" && method != null && dataKind(method) != null &&
                method.nameAsString == call.nameAsString && call.arguments.map { it.toString() } == method.parameters.map { it.nameAsString } &&
                method.parameters.none { parameter -> reassigned(method, parameter.nameAsString) }
            val bridge = if (call.nameAsString == "saveAdditional") "save" else "load"
            val input = method?.let { inputName(it) }
            actions += {
                if (direct) {
                    call.setArguments(NodeList(NameExpr(requireNotNull(input))))
                } else {
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(io.value), bridge)
                        .addArgument(call.getArgument(0).clone()).addArgument(call.getArgument(1).clone())
                        .addArgument(MethodReferenceExpr(if (receiver == "super") SuperExpr() else if (receiver == "this") ThisExpr() else NameExpr(receiver),
                            null, call.nameAsString))
                    call.replace(replacement)
                }
            }
        }
        fluidTanks(unit, io, actions)
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        val qualified = helper ?: return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyValueIO.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    private fun helper(project: Path): String =
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.storage.LegacyValueIO".also { helper = it }

    private enum class Kind { READ, WRITE }

    private fun dataKind(method: MethodDeclaration): Kind? {
        if (method.nameAsString !in DATA_METHODS || method.parameters.size != 2 || method.isStatic || !method.body.isPresent) return null
        val types = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
        if (types != listOf(TAG, PROVIDER)) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        if (owner.resolve().allAncestors.none { it.qualifiedName == BLOCK_ENTITY }) return null
        return if (method.nameAsString == "saveAdditional") Kind.WRITE else Kind.READ
    }

    private fun legacyDataMethod(method: ResolvedMethodDeclaration): Boolean {
        if (method.numberOfParams != 2 || (0 until 2).map { method.getParam(it).type.describe() } != listOf(TAG, PROVIDER)) return false
        val owner = method.declaringType()
        return owner.qualifiedName in setOf(BLOCK_ENTITY, EXTENSION) || owner.allAncestors.any { it.qualifiedName == BLOCK_ENTITY }
    }

    private fun inputName(method: MethodDeclaration): String {
        val base = if (dataKind(method) == Kind.WRITE) "output" else "input"
        val used = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
            method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
            method.parameters.map { it.nameAsString }
        var candidate = base
        var index = 0
        while (candidate in used) candidate = base + ++index
        return candidate
    }

    private fun reassigned(method: MethodDeclaration, name: String) = method.findAll(AssignExpr::class.java).any {
        it.target is NameExpr && (it.target as NameExpr).nameAsString == name
    } || method.findAll(UnaryExpr::class.java).any { it.expression is NameExpr && (it.expression as NameExpr).nameAsString == name }

    private fun convert(method: MethodDeclaration, kind: Kind, io: Lazy<String>, actions: MutableList<() -> Unit>) {
        val tag = method.getParameter(0)
        val registries = method.getParameter(1)
        val body = method.body.orElseThrow()
        val input = inputName(method)
        val returns = body.findAll(ReturnStmt::class.java).any { statement ->
            statement.findAncestor(LambdaExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true) &&
                statement.findAncestor(ObjectCreationExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true) &&
                statement.findAncestor(com.github.javaparser.ast.stmt.LocalClassDeclarationStmt::class.java).map { !body.isAncestorOf(it) }.orElse(true)
        }
        if (kind == Kind.WRITE) require(!reassigned(method, tag.nameAsString)) {
            "Block entity writer replaces its output compound: ${method.declarationAsString}"
        }
        val registriesUsed = body.findAll(NameExpr::class.java).any { it.nameAsString == registries.nameAsString } ||
            // A bridged super writer needs the registries the 1.21.1 writer received.
            kind == Kind.WRITE && body.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null) is SuperExpr && it.nameAsString == method.nameAsString }
        fun local(parameter: Parameter, initializer: String): com.github.javaparser.ast.stmt.Statement {
            val modifiers = if (parameter.isFinal) "final " else ""
            return StaticJavaParser.parseStatement("$modifiers${parameter.type} ${parameter.nameAsString} = $initializer;")
        }
        val newType = if (kind == Kind.WRITE) "net.minecraft.world.level.storage.ValueOutput" else "net.minecraft.world.level.storage.ValueInput"
        actions += {
            val tagInitializer = if (kind == Kind.WRITE) "new ${tag.type}()" else "${io.value}.tag($input)"
            val header = mutableListOf(local(tag, tagInitializer))
            if (registriesUsed) header += local(registries, "${io.value}.registries($input)")
            method.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType(newType), input)))
            if (kind == Kind.WRITE) {
                val store = StaticJavaParser.parseStatement("$input.store(${tag.nameAsString});")
                if (returns) {
                    val original = NodeList(body.statements.toList())
                    val guarded = TryStmt(BlockStmt(original), NodeList(), BlockStmt(NodeList(store)))
                    body.setStatements(NodeList(header + guarded))
                } else {
                    header.asReversed().forEach { body.statements.addFirst(it) }
                    body.statements.addLast(store)
                }
            } else {
                header.asReversed().forEach { body.statements.addFirst(it) }
            }
        }
    }

    /**
     * IBlockEntityExtension#onDataPacket(Connection, ClientboundBlockEntityDataPacket, Provider) became
     * onDataPacket(Connection, ValueInput); ClientPacketListener#handleBlockEntityData passes
     * TagValueInput.create(reporter, registryAccess, packet.getTag()). A body that reads the packet only through getTag()
     * reads the same compound.
     */
    private fun packetReader(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "onDataPacket" || method.parameters.size != 3 || method.isStatic || !method.body.isPresent) return false
        val types = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
        if (types != listOf(CONNECTION, PACKET, PROVIDER)) return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return owner.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY }
    }

    private fun convertPacket(method: MethodDeclaration, io: Lazy<String>, actions: MutableList<() -> Unit>) {
        val (connection, packet, registries) = method.parameters.toList()
        val body = method.body.orElseThrow()
        require(!reassigned(method, packet.nameAsString)) { "Block entity data packet is reassigned: ${method.declarationAsString}" }
        val superCalls = body.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr && it.nameAsString == "onDataPacket" }
        val delegate = superCalls.singleOrNull()
        require(superCalls.isEmpty() || delegate != null &&
            (body.statements.firstOrNull() as? ExpressionStmt)?.expression === delegate &&
            delegate.scope.orElseThrow().asSuperExpr().typeName.isEmpty &&
            delegate.arguments.map { (it as? NameExpr)?.nameAsString } == method.parameters.map { it.nameAsString } &&
            runCatching { delegate.resolve().declaringType().qualifiedName }.getOrNull() == EXTENSION) {
            "Block entity data packet super call must delegate the untouched packet to the platform default: ${method.declarationAsString}"
        }
        // The only 1.21.1 caller, ClientPacketListener#handleBlockEntityData, passes the packet it is handling, which it has
        // already dereferenced: a null test of the packet is decided. A source call with the old signature no longer compiles.
        val nullTests = body.findAll(BinaryExpr::class.java).filter { test ->
            (test.operator == BinaryExpr.Operator.EQUALS || test.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                listOf(test.left, test.right).any { it is NullLiteralExpr } &&
                listOf(test.left, test.right).any { it is NameExpr && it.nameAsString == packet.nameAsString }
        }
        val reads = body.findAll(NameExpr::class.java).filter { it.nameAsString == packet.nameAsString }
            .filter { it.parentNode.orElse(null) !== delegate }
            .filter { use -> nullTests.none { test -> test.left === use || test.right === use } }.map { use ->
            (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use && it.nameAsString == "getTag" && it.arguments.isEmpty() }
                ?: throw IllegalArgumentException("Block entity data packet is read beyond its tag: ${use.parentNode.orElse(use)}")
        }
        val used = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
            body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } + method.parameters.map { it.nameAsString }
        fun unique(base: String): String { var candidate = base; var index = 0; while (candidate in used) candidate = base + ++index; return candidate }
        val input = unique("input")
        val tag = unique("packetTag")
        val registriesUsed = body.findAll(NameExpr::class.java).any {
            it.nameAsString == registries.nameAsString && it.parentNode.orElse(null) !== delegate
        }
        actions += {
            val header = mutableListOf(StaticJavaParser.parseStatement("$TAG $tag = ${io.value}.tag($input);"))
            if (registriesUsed) header += StaticJavaParser.parseStatement("${registries.type} ${registries.nameAsString} = ${io.value}.registries($input);")
            reads.forEach { it.replace(NameExpr(tag)) }
            nullTests.forEach { it.replace(BooleanLiteralExpr(it.operator == BinaryExpr.Operator.NOT_EQUALS)) }
            if (delegate != null) {
                // 1.21.1 IBlockEntityExtension skipped an empty packet tag. The 26.1.2 default loads even an empty input.
                delegate.parentNode.orElseThrow().replace(StaticJavaParser.parseStatement(
                    "if (!$tag.isEmpty()) super.onDataPacket(${connection.nameAsString}, $input);"
                ))
            }
            method.setParameters(NodeList(StaticJavaParser.parseParameter(connection.toString()),
                Parameter(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.level.storage.ValueInput"), input)))
            header.asReversed().forEach { body.statements.addFirst(it) }
        }
    }

    /** `BlockEntityType.Builder.of(factory, blocks...).build(null)` keeps its factory and its block set. */
    private fun builders(unit: CompilationUnit, types: TypeSolver, actions: MutableList<() -> Unit>) {
        for (build in unit.findAll(MethodCallExpr::class.java)) {
            if (build.nameAsString != "build" || build.arguments.size != 1) continue
            val of = build.scope.orElse(null) as? MethodCallExpr ?: continue
            if (of.nameAsString != "of" || of.arguments.isEmpty()) continue
            if (!builderChain(unit, build, of, types)) continue
            require(build.getArgument(0) is NullLiteralExpr) { "Block entity data fixer type has evaluation effects: $build" }
            val ownerText = of.scope.orElseThrow().toString()
            require(ownerText.endsWith("BlockEntityType.Builder")) { "Block entity builder receiver needs an explicit type scope: $build" }
            val owner = ownerText.removeSuffix(".Builder")
            val explicit = of.typeArguments.map { arguments -> arguments.joinToString(", ") { it.toString() } }.orElse("")
            val blocks = of.arguments.drop(1)
            // A single block argument is the variable-arity array itself when its type is an array (JLS 15.12.4.2). When
            // JavaParser cannot type it, Arrays.asList(T...) with T = Block applies the same rule at compile time.
            val array = if (blocks.size == 1) runCatching { blocks.single().calculateResolvedType().isArray }.getOrNull() else false
            actions += {
                val blockArguments = of.arguments.drop(1)
                val set = when (array) {
                    true -> "$IMMUTABLE_SET.copyOf(${blockArguments.single()})"
                    false -> "$IMMUTABLE_SET.<net.minecraft.world.level.block.Block>of(${blockArguments.joinToString(", ")})"
                    null -> "$IMMUTABLE_SET.copyOf(java.util.Arrays.<net.minecraft.world.level.block.Block>asList(${blockArguments.single()}))"
                }
                build.replace(StaticJavaParser.parseExpression("new $owner<$explicit>(${of.getArgument(0)}, $set)"))
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != "Builder") continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            require(!resolved.isReferenceType || resolved.asReferenceType().qualifiedName != BUILDER) {
                "Block entity builder escapes its construction chain: $type"
            }
        }
    }

    /**
     * Whether `receiver.of(...).build(argument)` is the 1.21.1 BlockEntityType.Builder chain. JavaParser cannot always resolve
     * the chain: a factory lambda such as `(pos, state) -> factory.create(supplier.get(), pos, state)` targets the generic
     * `BlockEntitySupplier<? extends T>`, and its inference fails (Registrate BlockEntityBuilder#createEntry). The receiver of
     * `of` still proves the chain: 1.21.1 `BlockEntityType.Builder` is a final class declaring exactly one method `of` (static,
     * returning a Builder) and one `build(Type)`, so a type name receiver that solves to it is that chain, and one that solves
     * to any other type is not. A chain that resolves neither way is never skipped: it fails closed when its unit names
     * BlockEntityType at all (the static factory of the final Builder class is reachable only through that name).
     */
    private fun builderChain(unit: CompilationUnit, build: MethodCallExpr, of: MethodCallExpr, types: TypeSolver): Boolean {
        runCatching { build.resolve() }.getOrNull()?.let { return it.declaringType().qualifiedName == BUILDER }
        val receiver = of.scope.orElse(null)
        val owner = if (receiver is NameExpr || receiver is FieldAccessExpr) runCatching {
            val context = JavaParserFactory.getContext(receiver, types)
            val variable = receiver is NameExpr && context.solveSymbol(receiver.nameAsString).isSolved
            if (variable) receiver.calculateResolvedType().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            else context.solveType(receiver.toString()).takeIf { it.isSolved && it.correspondingDeclaration.isReferenceType }
                ?.correspondingDeclaration?.asReferenceType()?.qualifiedName
        }.getOrNull() else null
        if (owner != null) return owner == BUILDER
        require("BlockEntityType" !in unit.toString()) { "Block entity builder chain cannot be resolved to prove or rule out BlockEntityType.Builder: $build" }
        return false
    }

    /** FluidTank#readFromNBT/writeToNBT keep the "Fluid" entry through the tank's own 26.1.2 value serialization. */
    private fun fluidTanks(unit: CompilationUnit, io: Lazy<String>, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("readFromNBT", "writeToNBT") || call.arguments.size != 2) continue
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName != FLUID_TANK) continue
            val scope = call.scope.orElseThrow { IllegalArgumentException("Fluid tank serialization needs an explicit receiver: $call") }
            require(scope !is SuperExpr) { "Fluid tank serialization override needs a source contract: $call" }
            val target = if (call.nameAsString == "readFromNBT") "read" else "write"
            actions += {
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(io.value), target)
                    .addArgument(call.scope.orElseThrow().clone()).addArgument(call.getArgument(0).clone()).addArgument(call.getArgument(1).clone()))
            }
        }
        // A source tank that overrides the legacy serialization would no longer be called.
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.resolve().allAncestors.none { it.qualifiedName == FLUID_TANK }) continue
            require(type.methods.none { it.nameAsString in setOf("readFromNBT", "writeToNBT") }) {
                "Fluid tank serialization override needs a source contract: ${type.nameAsString}"
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val members = creation.anonymousClassBody.orElse(null) ?: continue
            if (members.none { it is MethodDeclaration && it.nameAsString in setOf("readFromNBT", "writeToNBT") }) continue
            val type = runCatching { creation.type.resolve() }.getOrNull() ?: continue
            require(!type.isReferenceType || type.asReferenceType().let { it.qualifiedName != FLUID_TANK && it.allAncestors.none { ancestor -> ancestor.qualifiedName == FLUID_TANK } }) {
                "Fluid tank serialization override needs a source contract: $creation"
            }
        }
    }

    /**
     * BlockEntity.DataComponentInput was replaced by net.minecraft.core.component.DataComponentGetter in 26.1.2
     * with the exact same get / getOrDefault lookup methods.
     */
    private fun dataComponents(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
            runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == DATA_COMPONENT_INPUT
        }
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == DATA_COMPONENT_INPUT }
        if (types.isEmpty() && imports.isEmpty()) return
        val canShortName = unit.types.none { it.nameAsString == "DataComponentGetter" } &&
            unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString != DATA_COMPONENT_INPUT &&
                it.nameAsString != DATA_COMPONENT_GETTER && it.nameAsString.substringAfterLast('.') == "DataComponentGetter" }
        actions += {
            if (types.isNotEmpty() && canShortName) {
                unit.addImport(DATA_COMPONENT_GETTER)
            }
            for (imp in imports) {
                if (types.isEmpty() || unit.imports.any { it !== imp && !it.isStatic && !it.isAsterisk && it.nameAsString == DATA_COMPONENT_GETTER }) {
                    imp.remove()
                } else {
                    imp.setName(DATA_COMPONENT_GETTER)
                }
            }
            for (type in types) {
                val parsed = StaticJavaParser.parseClassOrInterfaceType(if (canShortName) "DataComponentGetter" else DATA_COMPONENT_GETTER)
                type.typeArguments.ifPresent { parsed.setTypeArguments(it) }
                type.replace(parsed)
            }
        }
    }

    /**
     * BlockEntity#removeComponentsFromTag(CompoundTag) became removeComponentsFromTag(ValueOutput) in 26.1.2,
     * where ValueOutput#discard(String) replaces CompoundTag#remove(String).
     */
    private fun componentRemover(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "removeComponentsFromTag" || method.parameters.size != 1 || method.isStatic || !method.body.isPresent) return false
        val paramType = runCatching { method.parameters[0].type.resolve().describe() }.getOrNull() ?: return false
        if (paramType != TAG) return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return owner.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY }
    }

    private fun convertComponentRemover(method: MethodDeclaration, actions: MutableList<() -> Unit>) {
        val param = method.parameters[0]
        val body = method.body.orElseThrow()
        require(!reassigned(method, param.nameAsString)) {
            "Block entity removeComponentsFromTag parameter is reassigned: ${method.declarationAsString}"
        }
        val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }
        val discards = mutableListOf<MethodCallExpr>()
        val superDelegates = mutableListOf<MethodCallExpr>()
        for (use in uses) {
            val parent = use.parentNode.orElse(null) as? MethodCallExpr
            when {
                parent != null && parent.scope.orElse(null) === use && parent.nameAsString == "remove" && parent.arguments.size == 1 ->
                    discards += parent
                parent != null && parent.scope.orElse(null) is SuperExpr &&
                    parent.scope.orElseThrow().asSuperExpr().typeName.isEmpty &&
                    parent.nameAsString == "removeComponentsFromTag" && parent.arguments.size == 1 &&
                    parent.getArgument(0) === use &&
                    runCatching { parent.resolve().declaringType().allAncestors.any { it.qualifiedName == BLOCK_ENTITY } ||
                        parent.resolve().declaringType().qualifiedName == BLOCK_ENTITY }.getOrDefault(false) ->
                    superDelegates += parent
                else -> throw IllegalArgumentException("Block entity removeComponentsFromTag uses tag beyond remove/super: ${use.parentNode.orElse(use)}")
            }
        }
        val used = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
            body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
            method.parameters.map { it.nameAsString }
        var candidate = "output"
        var index = 0
        while (candidate in used && candidate != param.nameAsString) candidate = "output" + ++index
        val unit = method.findAncestor(CompilationUnit::class.java).orElse(null)
        val canShortName = unit != null && unit.types.none { it.nameAsString == "ValueOutput" } &&
            unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString != VALUE_OUTPUT &&
                it.nameAsString.substringAfterLast('.') == "ValueOutput" }
        actions += {
            if (canShortName && unit != null) unit.addImport(VALUE_OUTPUT)
            discards.forEach { it.setName("discard") }
            uses.forEach { it.setName(candidate) }
            method.setParameters(NodeList(Parameter(
                StaticJavaParser.parseClassOrInterfaceType(if (canShortName) "ValueOutput" else VALUE_OUTPUT),
                candidate
            )))
        }
    }

    companion object {
        private const val TAG = "net.minecraft.nbt.CompoundTag"
        private const val DATA_COMPONENT_INPUT = "net.minecraft.world.level.block.entity.BlockEntity.DataComponentInput"
        private const val DATA_COMPONENT_GETTER = "net.minecraft.core.component.DataComponentGetter"
        private const val VALUE_OUTPUT = "net.minecraft.world.level.storage.ValueOutput"
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private const val EXTENSION = "net.neoforged.neoforge.common.extensions.IBlockEntityExtension"
        private const val CONNECTION = "net.minecraft.network.Connection"
        private const val PACKET = "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket"
        private const val BUILDER = "net.minecraft.world.level.block.entity.BlockEntityType.Builder"
        private const val FLUID_TANK = "net.neoforged.neoforge.fluids.capability.templates.FluidTank"
        private val DATA_METHODS = setOf("saveAdditional", "loadAdditional", "handleUpdateTag")
        // Built at run time: the tool jar relocates its own Guava, and a string constant would be relocated with it.
        private val IMMUTABLE_SET = listOf("com", "google", "common", "collect", "ImmutableSet").joinToString(".")
    }
}
