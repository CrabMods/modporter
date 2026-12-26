package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

/** Preserve the old numeric tag sentinel and single evaluation of the receiver/key/type. */
class Neo2612NbtContracts {
    private var helper: String? = null
    private var fluidHelper: String? = null
    private var catnipIdentifiers: String? = null
    private var catnipItemListsUsed = false
    private val recipeSnbt = Neo2612RecipeSnbt()
    /** Per-site item data provenance of the reads (lead decision: unmarked = 1.21.1 only where proven). */
    private var provenance: Neo2612ItemProvenance? = null
    private var provenanceUnits: List<CompilationUnit>? = null

    /** Package prefixes and 26.1.2 jars of the linked ported libraries, whose classes a holder may extend. */
    var libraries: List<Pair<List<String>, Path>> = emptyList()

    fun notes(project: Path): List<com.modporter.core.pipeline.ReportNote> = provenance?.notes(project).orEmpty()

    private fun provenance(units: List<CompilationUnit>): Neo2612ItemProvenance {
        if (provenanceUnits !== units) { provenance = Neo2612ItemProvenance(units, libraries); provenanceUnits = units }
        return provenance!!
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, units: List<CompilationUnit> = listOf(unit)): List<() -> Unit> {
        val textParsers = recipeSnbt.plan(project, unit, types)
        val actions = mutableListOf<Pair<MethodCallExpr, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "putIntArray" || call.arguments.size != 2) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != "net.minecraft.nbt.CompoundTag" ||
                method.getParam(1).type.describe() != "java.util.List<java.lang.Integer>") continue
            val receiver = call.scope.orElseThrow { IllegalArgumentException("Implicit receiver for the old NBT list overload: $call") }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT adapter needs a literal owning mod_id or rootProject.name" }
            val nbt = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
            helper = nbt
            actions += call to {
                call.setScope(StaticJavaParser.parseExpression(nbt))
                call.arguments.addFirst(receiver)
            }
        }
        val shulker = shulkerFilterReader(unit)
        // These Catnip item lists pair with a constant tag key on a save/packet compound.
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in CATNIP_ITEM_LISTS && it.arguments.size == 2 }) {
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != CATNIP_NBT) continue
            val qualifier = call.scope.orElseThrow()
            require(qualifier.toString() in setOf("NBTHelper", CATNIP_NBT) &&
                !JavaParserFactory.getContext(qualifier, types).solveSymbol(qualifier.toString().substringBefore('.')).isSolved) {
                "Catnip item list uses an evaluated helper receiver: $call"
            }
            if (call.nameAsString == "readItemList") {
                val list = call.getArgument(0) as? MethodCallExpr
                require(list != null && list.nameAsString == "getList" && list.arguments.size == 2 &&
                    list.getArgument(0) is com.github.javaparser.ast.expr.StringLiteralExpr) {
                    "Catnip item list needs a literal tag key: $call"
                }
            }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project))
            val target = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
            helper = target
            catnipItemListsUsed = true
            actions += call to { call.setScope(StaticJavaParser.parseExpression(target)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { CATNIP_ID_ARITIES[it.nameAsString] == it.arguments.size }) {
            val resolved = try {
                Neo2612Resolution.method(call, types)
            } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(CATNIP_NBT), types)) continue
                throw failure
            }
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != CATNIP_NBT) continue
            call.scope.ifPresent { qualifier ->
                val name = qualifier.toString()
                require(name in setOf("NBTHelper", CATNIP_NBT) &&
                    !JavaParserFactory.getContext(qualifier, types).solveSymbol(name.substringBefore('.')).isSolved) {
                    "Catnip identifier storage has an evaluated helper receiver: $call"
                }
            }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Catnip identifier adapter needs an owning mod id" }
            val adapter = "com.modporter.generated.$mod.v2612.nbt.LegacyCatnipIdentifiers"
            catnipIdentifiers = adapter
            actions += call to { call.setScope(StaticJavaParser.parseExpression(adapter)) }
        }
        // A 1.21.1 ItemStackHandler compound read (LegacyItemStackHandler#deserializeNBT runs the 1.21.1 fixer on unmarked stacks).
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "deserializeNBT" && it.arguments.size == 2 && it.scope.isPresent }) {
            val receiver = Neo2612Resolution.referenceScopeWithErasure(call.scope.get(), types)?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
            val handler = "net.neoforged.neoforge.items.ItemStackHandler"
            if (receiver.qualifiedName != handler && receiver.allAncestors.none { it.qualifiedName == handler }) continue
            val read = provenance(units).prove(project, unit, call, call.getArgument(1), null, Neo2612ItemProvenance.Shape.HANDLER, types)
            require(read.mode != Neo2612ItemProvenance.Mode.CURRENT) { "A 1.21.1 item handler compound read of data 26.1.2 vanilla code wrote has no 1.21.1 handler form: $call" }
            if (read.mode == Neo2612ItemProvenance.Mode.RUNTIME) {
                // Block entity data on a stack: the unmarked version follows its block entity type; the item storage
                // contract carries the extra argument into LegacyItemStackHandler#deserializeNBT (its action runs after this one).
                val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT adapter needs a literal owning mod_id or rootProject.name" }
                val nbt = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
                helper = nbt
                val stack = read.stack!!
                actions += call to { call.addArgument(MethodCallExpr(StaticJavaParser.parseExpression(nbt), "blockEntityDataVersion", NodeList(stack.clone()))) }
            }
        }
        val localBlockEntityCopies = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        val extraNodeActions = mutableListOf<Pair<com.github.javaparser.ast.Node, () -> Unit>>()
        for (decl in unit.findAll(VariableDeclarator::class.java)) {
            val init = decl.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (init.nameAsString != "getOrDefault" || init.arguments.size != 2 || init.scope.isEmpty) continue
            if (!field(init.getArgument(0), "net.minecraft.core.component.DataComponents", "BLOCK_ENTITY_DATA")) continue
            if (!field(init.getArgument(1), "net.minecraft.world.item.component.CustomData", "EMPTY")) continue
            val declType = runCatching { decl.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (declType != "net.minecraft.world.item.component.CustomData") continue
            val stackExpr = init.scope.orElseThrow()
            val stackType = runCatching { stackExpr.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
            if (stackType != "net.minecraft.world.item.ItemStack") continue
            val block = decl.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: continue
            val varName = decl.nameAsString
            val reassigned = block.findAll(AssignExpr::class.java).any { assign ->
                (assign.target as? NameExpr)?.nameAsString == varName
            }
            if (reassigned) continue
            val reads = block.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
            if (reads.isEmpty()) continue
            val copyCalls = reads.map { read ->
                val parent = read.parentNode.orElse(null) as? MethodCallExpr ?: return@map null
                if (parent.scope.orElse(null) !== read || parent.nameAsString != "copyTag" || parent.arguments.isNotEmpty()) null
                else parent
            }
            if (copyCalls.any { it == null }) continue
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT adapter needs a literal owning mod_id or rootProject.name" }
            val nbt = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
            helper = nbt
            val calls = copyCalls.filterNotNull()
            calls.forEach { localBlockEntityCopies += it }
            extraNodeActions += decl to {
                decl.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.nbt.CompoundTag"))
                val liveStack = init.scope.orElseThrow()
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(nbt), "blockEntityTag")
                init.replace(replacement)
                replacement.addArgument(liveStack)
                for (copyCall in calls) {
                    copyCall.setName("copy")
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "onContainerDestroyed" && it.arguments.size == 2 }) {
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val isItemUtils = resolved?.declaringType()?.qualifiedName == "net.minecraft.world.item.ItemUtils" ||
                (resolved == null && call.scope.orElse(null)?.toString() in setOf("ItemUtils", "net.minecraft.world.item.ItemUtils") &&
                    unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.ItemUtils" })
            if (!isItemUtils) continue
            val itemsArg = call.getArgument(1)
            val argType = runCatching { Neo2612Resolution.type(itemsArg, types) }.getOrNull()
            val qn = if (argType != null && argType.isReferenceType) argType.asReferenceType().qualifiedName else null
            if (qn == "java.util.stream.Stream") continue
            val isCollection = qn == "java.util.Collection" ||
                (argType != null && argType.isReferenceType &&
                    runCatching { argType.asReferenceType().allAncestors.any { it.qualifiedName == "java.util.Collection" } }.getOrDefault(false)) ||
                (itemsArg is MethodCallExpr && itemsArg.nameAsString == "toList" && itemsArg.arguments.isEmpty())
            extraNodeActions += call to {
                val liveArg = call.getArgument(1)
                if (isCollection) {
                    val streamCall = MethodCallExpr(null, "stream")
                    call.setArgument(1, streamCall)
                    streamCall.setScope(liveArg)
                } else {
                    val splitCall = MethodCallExpr(null, "spliterator")
                    val streamSupport = MethodCallExpr(
                        StaticJavaParser.parseExpression("java.util.stream.StreamSupport"),
                        "stream",
                        NodeList(splitCall, com.github.javaparser.ast.expr.BooleanLiteralExpr(false))
                    )
                    call.setArgument(1, streamSupport)
                    splitCall.setScope(liveArg)
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("contains", "getList", "loadAllItems", "saveAllItems", "parse", "parseOptional", "save", "saveOptional", "copyTag") }) {
            if (call in localBlockEntityCopies) continue
            if (shulker?.isAncestorOf(call) == true) continue
            if (call.nameAsString in setOf("contains", "getList") && call.arguments.size != 2) continue
            // The NBT adapter owns only the direct BLOCK_ENTITY_DATA copy. For example, a fluid
            // codec gets CUSTOM_DATA in a generic getter, and CustomData.copyTag remains available.
            val blockEntityLookup = if (call.nameAsString == "copyTag") {
                val component = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (call.arguments.isNotEmpty() || component.scope.isEmpty ||
                    component.arguments.isEmpty() ||
                    !field(component.getArgument(0), "net.minecraft.core.component.DataComponents", "BLOCK_ENTITY_DATA")) continue
                val defaulted = component.nameAsString == "getOrDefault" && component.arguments.size == 2 &&
                    field(component.getArgument(1), "net.minecraft.world.item.component.CustomData", "EMPTY")
                val conditional = call.parentNode.orElse(null) as? ConditionalExpr
                val check = conditional?.condition as? MethodCallExpr
                val receiver = component.scope.orElseThrow()
                val guarded = component.nameAsString == "get" && component.arguments.size == 1 &&
                    conditional != null && conditional.thenExpr === call && conditional.elseExpr.isNullLiteralExpr &&
                    receiver is NameExpr && check?.nameAsString == "has" && check.scope.orElse(null) == receiver &&
                    check.arguments.singleOrNull()?.let { field(it, "net.minecraft.core.component.DataComponents", "BLOCK_ENTITY_DATA") } == true
                if (!defaulted && !guarded) continue
                component
            } else null
            val resolution = runCatching { Neo2612Resolution.method(call, types) }
            val owner = resolution.getOrNull()?.declaringType()?.qualifiedName ?: run {
                // Stream generic inference can erase the lambda argument to Object. A static,
                // uniquely shaped source API is still identifiable without guessing an overload.
                val scope = call.scope.orElse(null) ?: return@run unscopedProjectOwner(call, units) ?: throw resolution.exceptionOrNull()!!
                val text = scope.toString()
                val candidates = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.ContainerHelper")
                val expected = candidates.singleOrNull { text == it || text == it.substringAfterLast('.') }
                    ?: throw resolution.exceptionOrNull()!!
                val context = JavaParserFactory.getContext(scope, types)
                require(!context.solveSymbol(text.substringBefore('.')).isSolved) { "Static serialization scope is a value: $scope" }
                val declaration = context.solveType(text).correspondingDeclaration.asReferenceType()
                require(declaration.qualifiedName == expected)
                require(declaration.declaredMethods.count { it.name == call.nameAsString && it.numberOfParams == call.arguments.size } == 1) {
                    "Serialization overload is ambiguous: $call"
                }
                expected
            }
            val instance = owner == "net.minecraft.nbt.CompoundTag" && call.nameAsString in setOf("contains", "getList") ||
                owner == "net.minecraft.world.item.ItemStack" && call.nameAsString in setOf("save", "saveOptional")
            val static = owner == "net.minecraft.world.ContainerHelper" && call.nameAsString in setOf("loadAllItems", "saveAllItems") ||
                owner == "net.minecraft.world.item.ItemStack" && call.nameAsString in setOf("parse", "parseOptional")
            val blockEntityStack = blockEntityLookup?.scope?.orElseThrow()?.takeIf { stack ->
                owner == "net.minecraft.world.item.component.CustomData" &&
                    stack.calculateResolvedType().asReferenceType().qualifiedName == "net.minecraft.world.item.ItemStack" &&
                    blockEntityLookup.resolve().declaringType().qualifiedName in setOf(
                        "net.minecraft.world.item.ItemStack", "net.minecraft.core.component.DataComponentHolder")
            }
            if (!instance && !static && blockEntityStack == null) continue
            require(call.scope.isPresent)
            if (static) require(call.scope.orElseThrow().toString() in setOf(owner, owner.substringAfterLast('.'))) {
                "Static NBT adapter has a receiver expression with evaluation effects: $call"
            }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT adapter needs a literal owning mod_id or rootProject.name" }
            helper = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
            val stack = blockEntityStack
            // A read runs the 1.21.1 item fixer on unmarked compounds only with a provenance proof; data 26.1.2 vanilla code
            // just wrote is read without it.
            val read = when {
                stack != null -> null
                owner == "net.minecraft.world.item.ItemStack" && call.nameAsString in setOf("parse", "parseOptional") && call.arguments.size == 2 ->
                    provenance(units).prove(project, unit, call, call.getArgument(1), null, Neo2612ItemProvenance.Shape.ITEM, types)
                owner == "net.minecraft.world.ContainerHelper" && call.nameAsString == "loadAllItems" ->
                    provenance(units).prove(project, unit, call, call.getArgument(0), "Items", Neo2612ItemProvenance.Shape.ITEM_LIST, types)
                else -> null
            }
            val current = read?.mode == Neo2612ItemProvenance.Mode.CURRENT
            // Block entity data on a stack: the unmarked version follows the block entity type that wrote it, at run time.
            val version = read?.stack?.takeIf { read.mode == Neo2612ItemProvenance.Mode.RUNTIME }
            val target = when {
                stack != null -> "blockEntityTag"
                owner == "net.minecraft.world.item.ItemStack" -> when (call.nameAsString) {
                    "save" -> "saveItem"
                    "saveOptional" -> "saveOptionalItem"
                    "parse" -> if (current) "parseCurrentItem" else "parseItem"
                    else -> if (current) "parseOptionalCurrentItem" else "parseOptionalItem"
                }
                call.nameAsString == "loadAllItems" && current -> "loadAllCurrentItems"
                else -> call.nameAsString
            }
            val numericTag = if (owner == "net.minecraft.nbt.CompoundTag" && call.nameAsString == "contains") {
                val type = call.getArgument(1) as? FieldAccessExpr
                val scope = type?.scope?.toString()
                type != null && scope in setOf("Tag", "net.minecraft.nbt.Tag") && field(type, "net.minecraft.nbt.Tag", "TAG_ANY_NUMERIC") &&
                    !JavaParserFactory.getContext(type, types).solveSymbol(type.scope.toString().substringBefore('.')).isSolved
            } else false
            actions += call to {
                val liveScope = call.scope.orElse(null)
                val liveArgs = call.arguments.toList()
                call.setScope(StaticJavaParser.parseExpression(helper))
                call.setName(target)
                val arguments = NodeList<com.github.javaparser.ast.expr.Expression>()
                if (stack != null) arguments.add(stack.clone())
                else {
                    if (instance && liveScope != null) arguments.add(liveScope)
                    liveArgs.forEach { arguments.add(it) }
                    if (numericTag) arguments[2] = StaticJavaParser.parseExpression("$helper.ANY_NUMERIC_TAG")
                    if (version != null) arguments.add(MethodCallExpr(StaticJavaParser.parseExpression(helper), "blockEntityDataVersion", NodeList(version.clone())))
                }
                call.setArguments(arguments)
            }
        }
        // 1.21.1 FluidStack#parse, #parseOptional, #save and #saveOptional, which 26.1.2 removed: the generated LegacyFluidNbt keeps
        // their results and log on the 26.1.2 FluidStack codec (lead decisions, data rounds 5 and 6). Writes are marked with their
        // data version; a read upgrades the "components" of an unmarked compound from 1.21.1 only with a provenance proof, as for
        // items, and takes an unmarked compound 26.1.2 vanilla code just wrote as current.
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("parse", "parseOptional", "save", "saveOptional") }) {
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner != Neo2612ItemProvenance.FLUID_STACK) continue
            val read = call.nameAsString.startsWith("parse")
            require(call.scope.isPresent && call.arguments.size in (if (read) 2..2 else 1..2)) { "Unexpected FluidStack serialization call: $call" }
            var mode = Neo2612ItemProvenance.Mode.LEGACY
            var stack: com.github.javaparser.ast.expr.Expression? = null
            if (read) {
                require(call.scope.orElseThrow().toString() in setOf(owner, "FluidStack")) { "Static FluidStack read has a receiver expression with evaluation effects: $call" }
                val proof = provenance(units).prove(project, unit, call, call.getArgument(1), null, Neo2612ItemProvenance.Shape.FLUID, types)
                mode = proof.mode
                stack = proof.stack
            }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT adapter needs a literal owning mod_id or rootProject.name" }
            val fluids = "com.modporter.generated.$mod.v2612.nbt.LegacyFluidNbt"
            fluidHelper = fluids
            val name = if (read && mode == Neo2612ItemProvenance.Mode.CURRENT) call.nameAsString + "Current" else call.nameAsString
            val flowWrite = fluidFlowWrite(call)
            actions += call to {
                val flowTarget = call.arguments.getOrNull(1)?.clone()
                val arguments = NodeList<com.github.javaparser.ast.expr.Expression>()
                if (!read) arguments.add(call.scope.orElseThrow().clone())
                call.arguments.forEach { arguments.add(it.clone()) }
                // Block entity data on a stack: the unmarked version follows the block entity type that wrote it, at run time.
                if (mode == Neo2612ItemProvenance.Mode.RUNTIME) arguments.add(MethodCallExpr(StaticJavaParser.parseExpression(fluids), "blockEntityDataVersion", NodeList(stack!!.clone())))
                call.setScope(StaticJavaParser.parseExpression(fluids))
                call.setName(name)
                call.setArguments(arguments)
                if (flowWrite != null && flowTarget is NameExpr) {
                    flowWrite.setExpression(AssignExpr(flowTarget, flowWrite.expression.clone(), AssignExpr.Operator.ASSIGN))
                }
            }
        }
        // 1.21.1 EntityDataSerializers.COMPOUND_TAG, which 26.1.2 removed: the generated LegacyEntityDataSerializers reproduces it
        // and registers it for this mod (lead decision, data round 6).
        val removed = mutableListOf<Pair<com.github.javaparser.ast.Node, () -> Unit>>()
        for (imported in unit.imports.filter {
            it.isStatic && !it.isAsterisk && it.nameAsString.substringBeforeLast('.') == CATNIP_NBT &&
                it.nameAsString.substringAfterLast('.') in CATNIP_ID_ARITIES
        }) {
            removed += imported to { imported.remove() }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString == "COMPOUND_TAG" || it.nameAsString == "OPTIONAL_UUID"
        }) {
            if (!serializerField(access)) continue
            if (access.nameAsString == "OPTIONAL_UUID") {
                val tamable = "net.minecraft.world.entity.TamableAnimal"
                val ownerDecl = access.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val isTamableOwner = ownerDecl != null &&
                    ownerDecl.methods.any { it.nameAsString in setOf("getOwnerUUID", "setOwnerUUID") } &&
                    runCatching {
                        val r = ownerDecl.resolve()
                        r.qualifiedName == tamable || r.allAncestors.any { it.qualifiedName == tamable }
                    }.getOrDefault(false)
                if (isTamableOwner) continue
            }
            require(access.scope.toString() in setOf(SERIALIZERS, SERIALIZERS.substringAfterLast('.'))) {
                "Entity data serializer has a receiver expression with evaluation effects: $access"
            }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Entity data serializer adapter needs a literal owning mod_id or rootProject.name" }
            val pkg = "com.modporter.generated.$mod.v2612.nbt"
            val serializers = if (access.nameAsString == "OPTIONAL_UUID") {
                val definition = access.parentNode.orElseThrow() as MethodCallExpr
                val variable = definition.parentNode.orElseThrow() as VariableDeclarator
                require(definition.nameAsString == "defineId" && definition.arguments.size == 2 && definition.getArgument(1) === access &&
                    Neo2612Resolution.method(definition, types).declaringType().qualifiedName == "net.minecraft.network.syncher.SynchedEntityData" &&
                    variable.type.resolve().describe() == "net.minecraft.network.syncher.EntityDataAccessor<java.util.Optional<java.util.UUID>>") {
                    "Optional UUID serializer no longer defines an optional UUID entity slot: $access"
                }
                "$pkg.LegacyOptionalUuidSerializer".also { uuidSerializerHelper = it }
            } else "$pkg.LegacyEntityDataSerializers".also { serializerHelper = it }
            removed += access to { access.setScope(StaticJavaParser.parseExpression(serializers)) }
        }
        unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).firstOrNull { it.nameAsString == "COMPOUND_TAG" && serializerField(it) }?.let {
            throw IllegalArgumentException("A statically imported EntityDataSerializers.COMPOUND_TAG needs its import rewritten with it: $it")
        }
        val edits = textParsers + (actions + removed + extraNodeActions).sortedByDescending { (node, _) -> node.ancestorsDepth() }.map { it.second }
        if (shulker == null) return edits
        val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT adapter needs a literal owning mod_id or rootProject.name" }
        val nbt = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
        helper = nbt
        return edits + { applyShulkerFilterReader(unit, shulker, nbt) }
    }

    private fun shulkerFilterReader(unit: CompilationUnit): MethodDeclaration? {
        for (enumDecl in unit.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
            val method = enumDecl.getMethodsByName("canApply").singleOrNull() ?: continue
            if (method.parameters.map { it.nameAsString } == listOf("testStack", "registries") &&
                method.findAll(MethodCallExpr::class.java).count { it.nameAsString == "loadAllItems" } == 1 &&
                method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "isShulker" } &&
                enumDecl.fields.any { f -> f.variables.any { it.nameAsString == "requiredSize" } }) {
                return method
            }
        }
        return null
    }

    private fun applyShulkerFilterReader(unit: CompilationUnit, method: MethodDeclaration, helper: String) {
        method.setBody(StaticJavaParser.parseBlock("""
            {
                if (!isShulker(testStack) || testStack.has(DataComponents.CONTAINER_LOOT))
                    return false;
                CompoundTag data = $helper.blockEntityTag(testStack);
                if ($helper.contains(data, "LootTable", 8))
                    return false;

                NonNullList<ItemStack> inventory;
                int occupied;
                if ($helper.contains(data, "Items", 9)) {
                    occupied = $helper.getList(data, "Items", 10).size();
                    if (occupied < 27)
                        return requiredSize.test(occupied);
                    inventory = NonNullList.withSize(27, ItemStack.EMPTY);
                    $helper.loadAllItems(data, inventory, registries, $helper.blockEntityDataVersion(testStack));
                } else {
                    var contents = testStack.get(DataComponents.CONTAINER);
                    if (contents == null)
                        return requiredSize.test(0);
                    inventory = NonNullList.withSize(27, ItemStack.EMPTY);
                    contents.copyInto(inventory);
                    occupied = (int) inventory.stream().filter(stack -> !stack.isEmpty()).count();
                }
                boolean full = inventory.stream().allMatch(stack ->
                    !stack.isEmpty() && stack.getCount() == modporterLegacyMaxStackSize(stack));
                return requiredSize.test(full ? Integer.MAX_VALUE : occupied);
            }
        """.trimIndent()))
        unit.imports.filter { it.nameAsString == "net.minecraft.world.ContainerHelper" }.forEach { it.remove() }
    }

    /** The chained 1.21.1 port discards the codec's returned tag at the original in-place writer. */
    private fun fluidFlowWrite(call: MethodCallExpr): ExpressionStmt? {
        if (call.nameAsString != "save" || call.arguments.size != 2) return null
        val targetVar = call.getArgument(1) as? NameExpr ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (method.nameAsString != "serializeNBT") return null
        val value = call.parentNode.orElse(null) as? ConditionalExpr ?: return null
        val cast = value.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (value.elseExpr !== call || (value.thenExpr as? NameExpr)?.nameAsString != targetVar.nameAsString ||
            cast.nameAsString != "cast" || cast.arguments.singleOrNull() !== value ||
            cast.scope.orElse(null)?.toString() != "net.minecraft.nbt.CompoundTag.class") return null
        return cast.parentNode.orElse(null) as? ExpressionStmt
    }
    private var serializerHelper: String? = null
    private var uuidSerializerHelper: String? = null

    /**
     * The project class an unscoped [call] binds to when its argument types do not resolve (HotBath's `parse(file.getValue())`
     * in a lambda over `entrySet().stream().sorted(Map.Entry.comparingByKey())`, whose element type JavaParser cannot infer).
     * JLS 15.12.1: the class searched is the innermost enclosing class with a member method of that name, and only its member
     * methods of that name are candidates (they shadow any static import, JLS 6.4.1); when each of those, declared or
     * inherited, is declared in a project class, the call names no serialization API whatever overload javac picks. Null when
     * any candidate is not project source or the enclosing classes or their ancestors do not resolve.
     */
    private fun unscopedProjectOwner(call: MethodCallExpr, units: List<CompilationUnit>): String? {
        val projectTypes = units.flatMap { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java) }.mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
        var node: com.github.javaparser.ast.Node = call
        while (true) {
            val type = node.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) ?: return null
            // An anonymous class body between them is searched first; its members are not resolved here.
            if (generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== type }
                    .any { it is com.github.javaparser.ast.expr.ObjectCreationExpr && it.anonymousClassBody.isPresent }) return null
            val resolved = runCatching { type.resolve() }.getOrNull() ?: return null
            val ancestors = runCatching { resolved.getAllAncestors().map { it.typeDeclaration.orElseThrow() } }.getOrNull() ?: return null
            val declaring = runCatching { (listOf(resolved) + ancestors).filter { declaration -> declaration.declaredMethods.any { it.name == call.nameAsString } } }
                .getOrNull() ?: return null
            if (declaring.isNotEmpty()) return resolved.qualifiedName.takeIf { declaring.all { it.qualifiedName in projectTypes } }
            node = type
        }
    }

    private fun serializerField(expression: com.github.javaparser.ast.expr.Expression): Boolean = runCatching {
        val field = (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
        field.isField && field.asField().declaringType().qualifiedName == SERIALIZERS
    }.getOrDefault(false)
    private fun com.github.javaparser.ast.Node.ancestorsDepth(): Int {
        var node: com.github.javaparser.ast.Node? = this
        var depth = 0
        while (node != null) { depth++; node = node.parentNode.orElse(null) }
        return depth
    }
    private fun field(expression: com.github.javaparser.ast.expr.Expression, owner: String, name: String): Boolean {
        val declaration = when (expression) {
            is FieldAccessExpr -> if (expression.nameAsString == name) expression.resolve() else return false
            is NameExpr -> if (expression.nameAsString == name) expression.resolve() else return false
            else -> return false
        }
        return declaration.isField && declaration.name == name && declaration.asField().declaringType().qualifiedName == owner
    }
    private companion object {
        const val SERIALIZERS = "net.minecraft.network.syncher.EntityDataSerializers"
        const val CATNIP_NBT = "net.createmod.catnip.nbt.NBTHelper"
        val CATNIP_ITEM_LISTS = setOf("readItemList", "writeItemList")
        val CATNIP_ID_ARITIES = mapOf("readResourceLocation" to 2, "writeResourceLocation" to 3)
    }
    fun generated(project: Path): Map<Path, String> = listOfNotNull(helper?.let { it to "LegacyNbt" }, fluidHelper?.let { it to "LegacyFluidNbt" },
        serializerHelper?.let { it to "LegacyEntityDataSerializers" }, uuidSerializerHelper?.let { it to "LegacyOptionalUuidSerializer" },
        catnipIdentifiers?.let { it to "LegacyCatnipIdentifiers" })
        .associate { (qualified, template) ->
            val itemLists = if (template == "LegacyNbt" && catnipItemListsUsed) {
                requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCatnipItemListMethods.java.template"))
                    .bufferedReader().use { it.readText() }.trimEnd() + "\n\n"
            } else ""
            val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$template.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
                .replace("@MODID@", qualified.split('.')[3])
                .replace("@CATNIP_ITEM_LIST_METHODS@", itemLists)
            project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source
        } + recipeSnbt.generated(project)
}
