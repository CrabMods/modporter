package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import java.nio.file.Path

/**
 * Server, command and chunk internals whose 1.21.1 members 26.1.2 removed, narrowed or re-signed. Evidence is the
 * NeoForge-patched sources of both versions (1.21.1 `sourcesAndCompiledWithNeoForge`, 26.1.2
 * `minecraft-patched-26.1.2.126-sources.jar`, NeoForge 26.1.2.126 sources) and the 26.1.2 bytecode for mixin targets.
 *
 * - `ServerPlayer#teleportTo(ServerLevel, double, double, double, float, float)` (removed): `LegacyServerPlayers.teleportTo`
 *   runs the 1.21.1 body (`setCamera(this)`, `stopRiding()`, same level: `connection.teleport(x, y, z, yRot, xRot)`,
 *   otherwise the dimension change) with generated mixins restoring the 1.21.1 connection body and dimension-change steps
 *   for exactly those teleports. A project override of the 6-argument form, or a method reference to it, fails closed.
 * - `BaseCommandBlock#getLevel()/getPosition()/sendSystemMessage(Component)` (removed) and
 *   `CommandSourceStack.source instanceof BaseCommandBlock` (compiles in 26.1.2 but never matches: the source is a
 *   per-execution object): `LegacyCommandBlocks` with generated mixins that name each execution's source by its block
 *   and bind every command block to its owning block entity or minecart. Any other cast, test or identity comparison of
 *   a command source against a command block, and any project `BaseCommandBlock` subclass, fails closed.
 * - `Component.Serializer#fromJson(JsonElement|String, Provider)` / `#fromJsonLenient(String, Provider)` (removed):
 *   `LegacyComponentJson` parses as 1.21.1 did and upgrades the 1.21.1 text component JSON with 26.1.2's own data fixer
 *   before decoding. `#toJson` and `Component.SerializerAdapter` fail closed: 26.1.2 can only write its own format.
 * - `ChunkAccess#setBlockState(BlockPos, BlockState, boolean moved)` became flags. 1.21.1 `LevelChunk` always ran the
 *   old state's `onRemove` (block entity side effects and neighbor reactions) and `onPlace`; 26.1.2 `LevelChunk` runs the
 *   block entity side effects unless 256, the neighbor reactions only with 1 or 64, and `onPlace` unless 512. `moved`
 *   becomes `UPDATE_NEIGHBORS` or `UPDATE_NEIGHBORS | UPDATE_MOVE_BY_PISTON`. The other vanilla implementations read
 *   nothing else in either version (`ProtoChunk` ignores the argument, `EmptyLevelChunk` returns null,
 *   `ImposterProtoChunk` delegates to its `LevelChunk`), so every chunk receiver is transported; a project chunk class
 *   overriding the boolean form with a no-op can take the new flags directly. Other overrides need a proven flag contract.
 * - `Level#neighborChanged(BlockPos, Block, BlockPos)` and the five-argument form: 26.1.2 replaced the source position
 *   with a nullable `Orientation`. Without `REDSTONE_EXPERIMENTS` (the only worlds 1.21.1 had) vanilla's own neighbor
 *   updates pass null. A helper evaluates an effectful source-position argument in its original order before forwarding.
 * - `Level#onBlockStateChange` is `updatePOIOnBlockStateChange` (an `api-types.json` rename).
 * - `BlockEntity#saveWithId(HolderLookup.Provider)` (removed): `LegacyBlockEntityData.saveWithId`.
 * - `InteractionResultHolder#getResult()` of an `Item#use`/`ItemStack#use` call: 26.1.2 returns the result itself.
 * - `ItemStack#getDescriptionId()` fails closed: 1.21.1 dispatched to `Item#getDescriptionId(ItemStack)`, overridden per
 *   stack by vanilla compass, potion, shield and tipped arrow items and by any mod; 26.1.2 has no such dispatch.
 * - A platform method or field that is public in 1.21.1 and narrower with the same descriptor in 26.1.2
 *   (`MinecraftServer#pollTask()Z`) gets an access transformer entry ([Neo2612AccessWidenings]).
 * - A `@Mixin` constructor that only passes its parameters to a superclass constructor 26.1.2 removed takes the single
 *   remaining 26.1.2 constructor's parameters: Mixin merges only a mixin constructor's field initialisers into the target
 *   (sponge-mixin `MixinTargetContext#findInitialiser`, `MixinApplicatorStandard#applyInitialisers`).
 */
internal class Neo2612ServerCommandContracts(
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(),
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings(),
    /** `owner#method` and `owner.field` that `api-types.json` already rewrites (renames, getters): no access to widen. */
    private val migratedMembers: Set<String> = emptySet(),
    /** Every source unit of the project, for project-wide contracts (per-stack item descriptions). */
    private val units: List<CompilationUnit> = emptyList(),
    /** Function file `gamerule` commands, migrated by the resources pass with the game rule family's findings. */
    gameRuleFunctions: Neo2612GameRuleFunctions? = null
) {
    private val descriptions = Neo2612ItemDescriptions(units)
    private val dimensions = Neo2612DimensionTravel(units, { supportPackage(it, Support.PLAYERS) }, ::playerTeleports,
        { project, name, target, source, sha -> register(project, name, target, source, sha) }, { name, project -> template(name, project) })
    private val serverApis = Neo2612ServerApis(units, { supportPackage(it, Support.PLAYERS) }, { name, project -> template(name, project) }, widenings) { project, mixin ->
        mixins.register(project, mixin)
    }
    internal val legacyLevelData: Neo2612LegacyLevelData get() = serverApis.legacyLevelData
    internal val legacyClock: Neo2612LegacyClock get() = serverApis.legacyClock
    internal fun ownsMirrorEffects(unit: CompilationUnit, types: TypeSolver): Boolean = serverApis.ownsMirrorEffects(unit, types)
    private val savedData = Neo2612SavedData(mixins, units)
    private val gameRules = Neo2612GameRules(units, mixins, gameRuleFunctions, serverApis::gameRulesTransported, serverApis::dataRules)
    private val entityNbt = Neo2612EntityNbt(mixins, units)
    private val attachments = Neo2612DataAttachments(units)
    private enum class Support(val area: String, val classes: List<String>) {
        PLAYERS("server", listOf("LegacyServerPlayers")),
        COMMAND_BLOCKS("commands", listOf("LegacyCommandBlocks", "LegacyCommandBlockSource", "LegacyCommandBlockOwner")),
        COMPONENT_JSON("network.chat", listOf("LegacyComponentJson")),
        BLOCK_ENTITY_DATA("world", listOf("LegacyBlockEntityData")),
        NEIGHBOR_UPDATES("world", listOf("LegacyNeighborUpdates"))
    }

    private val used = mutableMapOf<Path, MutableSet<Support>>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, claimedNeighbor: MethodCallExpr? = null): List<() -> Unit> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name !in NAMES || call === claimedNeighbor) continue
            if (name == "getItem" && (call.arguments.isNotEmpty() || !call.scope.isPresent)) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            when (name) {
                // ItemInput is now a record. The old accessor returned the held item,
                // with no stack construction or component patch application.
                "getItem" -> if (owner.qualifiedName == "net.minecraft.commands.arguments.item.ItemInput" &&
                    !resolved.isStatic && resolved.numberOfParams == 0 && resolved.returnType.describe() == "net.minecraft.world.item.Item") {
                    actions += call to {
                        val access = call.clone().setName("item")
                        call.replace(MethodCallExpr(access, "value"))
                    }
                }
                "teleportTo" -> { teleport(project, call, resolved, owner, types, actions); playerTeleportNote(project, unit, call, resolved, owner, types) }
                "getLevel", "getPosition", "sendSystemMessage" -> commandBlockMember(project, call, resolved, owner, actions)
                "fromJson", "fromJsonLenient", "toJson" -> componentJson(project, call, resolved, owner, actions)
                "setBlockState" -> chunkState(call, resolved, owner, types, actions)
                "neighborChanged" -> neighborChanged(project, call, resolved, owner, types, actions)
                "saveWithId" -> saveWithId(project, call, resolved, owner, types, actions)
                "getResult" -> holderResult(call, owner, types, actions)
            }
        }
        commandSources(project, unit, types, actions)
        overrides(unit, types, actions)
        recordFields(unit, types, actions)
        serializerTypes(unit)
        mixinConstructors(unit, types, actions)
        descriptions.plan(project, unit, types, actions)
        dimensions.plan(project, unit, types, actions)
        serverApis.plan(project, unit, types, actions)
        savedData.plan(project, unit, types, actions)
        gameRules.plan(project, unit, types, actions)
        entityNbt.plan(project, unit, types, actions)
        attachments.plan(project, unit, types, actions)
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "teleportTo" }) {
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            require(!isLegacyTeleport(resolved)) { "A method reference to the removed ServerPlayer#teleportTo(ServerLevel, double, double, double, float, float) needs explicit argument transport: $reference" }
            require(!isRelativeTeleport(resolved)) { "A method reference to the re-signed Entity#teleportTo(ServerLevel, double, double, double, Set, float, float) needs explicit argument transport: $reference" }
        }
        return actions.withIndex().sortedWith(compareByDescending<IndexedValue<Pair<Node, () -> Unit>>> { depth(it.value.first) }
            .thenBy { it.index }).map { it.value.second }
    }

    fun generated(project: Path): Map<Path, String> {
        val supports = used[key(project)].orEmpty()
        val output = linkedMapOf<Path, String>()
        output += descriptions.generated(project)
        output += dimensions.generated(project)
        output += serverApis.generated(project)
        output += savedData.generated(project) + gameRules.generated(project) + entityNbt.generated(project) + attachments.generated(project)
        for (support in supports) for (name in support.classes) {
            val pkg = supportPackage(project, support)
            output[project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java")] = template(name, project).replace("@PACKAGE@", pkg)
        }
        return output
    }

    // ---- ServerPlayer#teleportTo ----

    private fun isLegacyTeleport(method: ResolvedMethodDeclaration) = method.name == "teleportTo" && method.numberOfParams == 6 &&
        isA(method.declaringType(), SERVER_PLAYER) && parameters(method) == TELEPORT_PARAMETERS

    /** 1.21.1 `Entity#teleportTo(ServerLevel, double, double, double, Set<RelativeMovement>, float, float)` or an override of it. */
    private fun isRelativeTeleport(method: ResolvedMethodDeclaration) = method.name == "teleportTo" && method.numberOfParams == 7 &&
        isA(method.declaringType(), ENTITY) && parameters(method) == RELATIVE_TELEPORT_PARAMETERS

    /** `Set.of()`, `Collections.emptySet()`, `ImmutableSet.of()` or `EnumSet.noneOf(T.class)`: a set that is empty when evaluated. */
    private fun emptySet(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        val owner = call.scope.orElse(null)?.toString()?.substringAfterLast('.') ?: return false
        return when (call.nameAsString) {
            "of" -> (owner == "Set" || owner == "ImmutableSet") && call.arguments.isEmpty()
            "emptySet" -> owner == "Collections" && call.arguments.isEmpty()
            "noneOf" -> owner == "EnumSet" && call.arguments.size == 1 && call.getArgument(0) is ClassExpr
            else -> false
        } && call.typeArguments.map { it.isEmpty() }.orElse(true)
    }

    private fun teleport(project: Path, call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration,
                         types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (call.arguments.size == 7 && isRelativeTeleport(resolved)) {
            // ServerPlayer.java:1502-1520: post-teleport ticket, stopRiding, wake, then the absolute connection teleport or the
            // six-argument teleport, then the head yaw. 26.1.2 replaced it with a TeleportTransition body (ServerPlayer.java:1804).
            require(owner.qualifiedName == SERVER_PLAYER && emptySet(call.getArgument(4))) {
                "1.21.1 Entity/ServerPlayer#teleportTo(ServerLevel, x, y, z, Set<RelativeMovement>, yRot, xRot) (Entity.java:2742, ServerPlayer.java:1502) " +
                    "became teleportTo(..., Set<Relative>, yRot, xRot, resetCamera) (Entity.java:3255, ServerPlayer.java:1804) with a TeleportTransition body: " +
                    "only a ServerPlayer receiver with a literal empty relative set has the exact 1.21.1 body (the absolute connection teleport and " +
                    "the six-argument teleport): $call"
            }
            val receiver = receiver(call, SERVER_PLAYER, types)
            playerTeleports(project)
            val helper = "${supportPackage(project, Support.PLAYERS)}.LegacyServerPlayers"
            actions += call to { staticReceiver(call, helper, receiver) }
            return
        }
        if (call.arguments.size != 6 || !isLegacyTeleport(resolved)) return
        require(owner.qualifiedName == SERVER_PLAYER) { "A project override of ServerPlayer#teleportTo(ServerLevel, double, double, double, float, float) would be bypassed: $call" }
        val receiver = receiver(call, SERVER_PLAYER, types)
        playerTeleports(project)
        val helper = "${supportPackage(project, Support.PLAYERS)}.LegacyServerPlayers"
        actions += call to { staticReceiver(call, helper, receiver) }
    }

    /** The 1.21.1 player dimension-change semantics: the helper holding marked transitions and the player teleport mixins. */
    private fun playerTeleports(project: Path) {
        use(project, Support.PLAYERS)
        register(project, "LegacyTeleportConnectionMixin", SERVER_GAME_PACKET_LISTENER, "net/minecraft/server/network/ServerGamePacketListenerImpl.java",
            "0c89a1084080739cee7c53b4d03fbf30bb5439c5febd500e4c1833c2cd430ced")
        register(project, "LegacyTeleportPlayerMixin", SERVER_PLAYER, "net/minecraft/server/level/ServerPlayer.java",
            "844e9db374d792e6a832204419f25c92040a32ad62aa0b979b6c5568ea605955")
    }

    private val teleportNotes = mutableMapOf<Path, MutableSet<com.modporter.core.pipeline.ReportNote>>()

    /**
     * Lead decision 2: `teleportTo(double, double, double)` keeps 26.1.2 vanilla semantics, which for a `ServerPlayer` became
     * relative in delta movement (the client keeps its velocity) and synchronize the head yaw (26.1.2 ServerPlayer.java:1794,
     * 1.21.1 ServerPlayer.java:1491). Every call whose receiver can be a server player is listed in the report.
     */
    private fun playerTeleportNote(project: Path, unit: CompilationUnit, call: MethodCallExpr, resolved: ResolvedMethodDeclaration,
                                   owner: ResolvedReferenceTypeDeclaration, types: TypeSolver) {
        if (call.arguments.size != 3 || !isA(owner, ENTITY) || parameters(resolved) != listOf("double", "double", "double")) return
        val receiver = call.scope.orElse(null)?.let { scope -> runCatching { Neo2612Resolution.type(scope, types) }.getOrNull()
            ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null) }
            ?: enclosingClass(call)?.let { runCatching { it.resolve() }.getOrNull() } ?: return
        val player = runCatching { types.solveType(SERVER_PLAYER) }.getOrNull() ?: return
        if (!isA(receiver, SERVER_PLAYER) && !isA(player, receiver.qualifiedName)) return
        // Units are parsed from text: the site is named by its top-level type, as the recipe lookup notes do.
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(call) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        val line = call.begin.map { it.line }.orElse(0)
        val text = call.toString().replace(Regex("\\s+"), " ")
        teleportNotes.getOrPut(key(project)) { linkedSetOf() } += com.modporter.core.pipeline.ReportNote("26.1.2 player teleports",
            "`$file:$line` `$text`: a ServerPlayer receiver (static type ${receiver.qualifiedName}) takes 26.1.2 ServerPlayer#teleportTo(double, double, double): " +
                "delta movement relative (velocity kept) and head yaw synchronized (lead decision 2)")
    }

    fun notes(project: Path): List<com.modporter.core.pipeline.ReportNote> = teleportNotes[key(project)].orEmpty().toList() + dimensions.notes(project) + serverApis.notes(project) +
        savedData.notes(project) + gameRules.notes(project) + entityNbt.notes(project) + attachments.notes(project)

    // ---- BaseCommandBlock ----

    private fun commandBlockMember(project: Path, call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration,
                                   actions: MutableList<Pair<Node, () -> Unit>>) {
        if (!isA(owner, BASE_COMMAND_BLOCK)) return
        val shape = when (call.nameAsString) {
            "sendSystemMessage" -> call.arguments.size == 1 && parameters(resolved) == listOf(COMPONENT)
            else -> call.arguments.isEmpty()
        }
        if (!shape) return
        require(platform(owner.qualifiedName)) { "A project BaseCommandBlock subclass member has no 26.1.2 command block contract: $call" }
        val scope = call.scope.orElse(null)
        require(scope != null && scope !is SuperExpr) { "BaseCommandBlock#${call.nameAsString} needs an explicit receiver to be transported: $call" }
        commandBlocks(project)
        val helper = "${supportPackage(project, Support.COMMAND_BLOCKS)}.LegacyCommandBlocks"
        actions += call to { staticReceiver(call, helper, null) }
    }

    private fun commandBlocks(project: Path) {
        use(project, Support.COMMAND_BLOCKS)
        register(project, "LegacyCommandBlockSourceMixin", BASE_COMMAND_BLOCK, "net/minecraft/world/level/BaseCommandBlock.java",
            "39fa57828722bee7bdc84804c521c21a82d87f763a7a55629b92bfbc7b265014")
        register(project, "LegacyCommandBlockEntityOwnerMixin", "net.minecraft.world.level.block.entity.CommandBlockEntity",
            "net/minecraft/world/level/block/entity/CommandBlockEntity.java", "1cf497decadc88d3e60f5a1c1cb0b79fd27aee238634b3c83022fa0c373d8188")
        register(project, "LegacyMinecartCommandBlockOwnerMixin", "net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock",
            "net/minecraft/world/entity/vehicle/minecart/MinecartCommandBlock.java", "194319e36fecf2bc56379f0bfcefbe04e50d8ce19b9248349b0b2cbbc2bab93e")
    }

    /** Whether [type] is BaseCommandBlock or one of its subtypes (a test 1.21.1 answered with the command block source itself). */
    private fun commandBlockType(type: ResolvedType?): Boolean =
        type != null && type.isReferenceType && type.asReferenceType().typeDeclaration.map { isA(it, BASE_COMMAND_BLOCK) }.orElse(false)

    private fun commandSources(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val handled = mutableSetOf<Node>()
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "source") continue
            val field = runCatching { Neo2612Resolution.field(access, types) }.getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != COMMAND_SOURCE_STACK) continue
            val test = access.parentNode.orElse(null) as? InstanceOfExpr ?: continue
            if (test.expression !== access || !commandBlockType(runCatching { test.type.resolve() }.getOrNull())) continue
            handled += test
            commandBlocks(project)
            val helper = "${supportPackage(project, Support.COMMAND_BLOCKS)}.LegacyCommandBlocks"
            // The lexical printer can neither rewrite a child of `x instanceof T t` nor print a new pattern test from its
            // syntax model (it drops the pattern), so the planned test is parsed with its own lexical text and replaces it.
            actions += test to {
                val tested = test.pattern.map { it.toString() }.orElse(test.type.toString())
                val parsed = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
                    .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21))
                    .parseExpression<Expression>("$helper.of($access) instanceof $tested")
                val replacement = parsed.result.orElseThrow { IllegalStateException("Cannot build the command block source test: ${parsed.problems}") }
                com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(replacement)
                test.replace(replacement)
            }
        }
        // Every other runtime test of a command source against a command block type compiles in 26.1.2 and is always false.
        // A type test names its type, and every BaseCommandBlock type's simple name contains "Command"; an identity
        // comparison needs a command source operand, which the unit reads from a `source` field or names as a type.
        val namesCommandTypes = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString.contains("Command") }
        val readsSources = namesCommandTypes || unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "source" }
        fun operandIsSource(expression: Expression): Boolean {
            val type = runCatching { Neo2612Resolution.type(expression, types) }.getOrNull() ?: return true
            if (!type.isReferenceType) return false
            val name = type.asReferenceType().qualifiedName
            return name in setOf(COMMAND_SOURCE, "java.lang.Object", "net.neoforged.neoforge.common.extensions.ICommandSourceExtension")
        }
        if (!readsSources) return
        for (test in unit.findAll(InstanceOfExpr::class.java)) {
            if (test in handled || !commandBlockType(runCatching { test.type.resolve() }.getOrNull())) continue
            require(!operandIsSource(test.expression)) { "A command source tested against a command block needs source dataflow transport (26.1.2 command blocks are not command sources): $test" }
        }
        for (cast in unit.findAll(CastExpr::class.java)) {
            if (!commandBlockType(runCatching { cast.type.resolve() }.getOrNull())) continue
            require(!operandIsSource(cast.expression)) { "A command source cast to a command block needs source dataflow transport (26.1.2 command blocks are not command sources): $cast" }
        }
        for (binary in unit.findAll(BinaryExpr::class.java)) {
            if (binary.operator != BinaryExpr.Operator.EQUALS && binary.operator != BinaryExpr.Operator.NOT_EQUALS) continue
            val sides = listOf(binary.left, binary.right)
            val block = sides.any { side -> commandBlockType(runCatching { Neo2612Resolution.type(side, types) }.getOrNull()) }
            val source = sides.any { side -> runCatching { Neo2612Resolution.type(side, types) }.getOrNull()
                ?.let { it.isReferenceType && it.asReferenceType().qualifiedName == COMMAND_SOURCE } == true }
            require(!(block && source)) { "A command source compared with a command block needs source dataflow transport (26.1.2 command blocks are not command sources): $binary" }
        }
    }

    // ---- Component.Serializer ----

    private fun componentJson(project: Path, call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration,
                              actions: MutableList<Pair<Node, () -> Unit>>) {
        if (owner.qualifiedName != SERIALIZER) return
        val parameters = parameters(resolved)
        // A write is the platform's own JSON text of the component, as every 26.1.2 write is (lead decisions 5 and 6): reads
        // through LegacyComponentJson upgrade 1.21.1 text and pass 26.1.2 text through the same fixer unchanged.
        val known = call.nameAsString == "fromJson" && parameters in listOf(listOf(JSON_ELEMENT, PROVIDER), listOf(STRING, PROVIDER)) ||
            call.nameAsString == "fromJsonLenient" && parameters == listOf(STRING, PROVIDER) ||
            call.nameAsString == "toJson" && parameters == listOf(COMPONENT, PROVIDER)
        require(known) { "Component.Serializer#${call.nameAsString}${parameters} has no 26.1.2 transport: $call" }
        val scope = call.scope.orElse(null)
        require(scope != null && scope.toString() in setOf(SERIALIZER, "Component.Serializer", "Serializer")) {
            "Component.Serializer receiver is not its type name: $call"
        }
        use(project, Support.COMPONENT_JSON)
        val helper = "${supportPackage(project, Support.COMPONENT_JSON)}.LegacyComponentJson"
        actions += call to { call.setScope(StaticJavaParser.parseExpression(helper)) }
    }

    private fun serializerTypes(unit: CompilationUnit) {
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != "SerializerAdapter") continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            require(!(resolved.isReferenceType && resolved.asReferenceType().qualifiedName == "net.minecraft.network.chat.Component.SerializerAdapter")) {
                "Component.SerializerAdapter has no exact 26.1.2 transport: 26.1.2 writes only its own text component JSON format: $type"
            }
        }
    }

    // ---- LevelChunk#setBlockState ----

    private fun chunkState(call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration,
                           types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (call.arguments.size != 3 || !isA(owner, CHUNK_ACCESS) || parameters(resolved) != listOf(BLOCK_POS, BLOCK_STATE, "boolean")) return
        require(chunkReceiver(call, types)) {
            "The 1.21.1 setBlockState(BlockPos, BlockState, boolean) flag semantics are proven for vanilla chunks only; the receiver is not provably a chunk: $call"
        }
        val unit = call.findCompilationUnit().orElseThrow()
        val block = if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == BLOCK }) "Block" else BLOCK
        val neighbors = "$block.UPDATE_NEIGHBORS"
        val moved = "$block.UPDATE_NEIGHBORS | $block.UPDATE_MOVE_BY_PISTON"
        actions += call to {
            val flag = call.getArgument(2)
            when {
                flag is BooleanLiteralExpr -> flag.replace(StaticJavaParser.parseExpression(if (flag.value) moved else neighbors))
                else -> {
                    val placeholder = NullLiteralExpr()
                    flag.replace(placeholder)
                    placeholder.replace(ConditionalExpr(flag, EnclosedExpr(StaticJavaParser.parseExpression(moved)), StaticJavaParser.parseExpression(neighbors)))
                }
            }
        }
    }

    /** A chunk receiver: its static type, or the target of every `@Mixin` whose `this` it is, is a `ChunkAccess`. */
    private fun chunkReceiver(call: MethodCallExpr, types: TypeSolver): Boolean {
        val scope = call.scope.orElse(null)
        if (scope != null && scope !is ThisExpr) {
            if (scope is SuperExpr) return false
            val type = runCatching { Neo2612Resolution.type(scope, types) }.getOrNull() ?: return false
            return type.isReferenceType && type.asReferenceType().typeDeclaration.map { isA(it, CHUNK_ACCESS) }.orElse(false)
        }
        val declaration = enclosingClass(call) ?: return false
        val targets = mixinTargets(declaration, types)
        if (targets == null) return runCatching { declaration.resolve() }.getOrNull()?.let { isA(it, CHUNK_ACCESS) } == true
        return targets.isNotEmpty() && targets.all { target ->
            runCatching { types.solveType(target) }.getOrNull()?.let { isA(it, CHUNK_ACCESS) } == true
        }
    }

    // ---- Level#neighborChanged ----

    private fun neighborChanged(project: Path, call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration,
                                types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (!isA(owner, LEVEL)) return
        val source = when (parameters(resolved)) {
            listOf(BLOCK_POS, BLOCK, BLOCK_POS) -> 2
            listOf(BLOCK_STATE, BLOCK_POS, BLOCK, BLOCK_POS, "boolean") -> 3
            else -> return
        }
        val position = call.getArgument(source)
        if (readOnly(position)) {
            actions += call to { position.replace(NullLiteralExpr()) }
            return
        }
        val implicit = receiver(call, LEVEL, types)
        use(project, Support.NEIGHBOR_UPDATES)
        val helper = "${supportPackage(project, Support.NEIGHBOR_UPDATES)}.LegacyNeighborUpdates"
        actions += call to { staticReceiver(call, helper, implicit) }
    }

    private fun readOnly(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr, is LiteralExpr -> true
        is EnclosedExpr -> readOnly(expression.inner)
        is FieldAccessExpr -> expression.scope is ThisExpr
        else -> false
    }

    // ---- BlockEntity#saveWithId(Provider) ----

    private fun saveWithId(project: Path, call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration,
                           types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (call.arguments.size != 1 || !isA(owner, BLOCK_ENTITY) || parameters(resolved) != listOf(PROVIDER)) return
        val receiver = receiver(call, BLOCK_ENTITY, types)
        use(project, Support.BLOCK_ENTITY_DATA)
        val helper = "${supportPackage(project, Support.BLOCK_ENTITY_DATA)}.LegacyBlockEntityData"
        actions += call to { staticReceiver(call, helper, receiver) }
    }

    // ---- InteractionResultHolder#getResult of item use ----

    private fun holderResult(call: MethodCallExpr, owner: ResolvedReferenceTypeDeclaration, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (call.arguments.isNotEmpty() || owner.qualifiedName != HOLDER) return
        val use = call.scope.orElse(null) as? MethodCallExpr ?: return
        if (use.nameAsString != "use" || use.arguments.size != 3) return
        val method = runCatching { Neo2612Resolution.method(use, types) }.getOrNull() ?: return
        val user = method.declaringType()
        if (parameters(method) != INTERACTION || !(isA(user, ITEM) || user.qualifiedName == ITEM_STACK)) return
        actions += call to {
            val placeholder = NullLiteralExpr()
            use.replace(placeholder)
            call.replace(use)
        }
    }

    // ---- access narrowed in 26.1.2 ----

    /**
     * Access transformer entries for the narrowed members [unit] still names once every contract has run: a member that is
     * public in the 1.21.1 game and NeoForge classes and narrower with the same owner, name and descriptor in 26.1.2
     * (`narrowed-members-26.1.2.tsv`, `MinecraftServer#pollTask()Z` among them). A member a contract rewrote away (a getter,
     * a record accessor, a renamed call) is no longer named, so it is not widened.
     */
    fun widen(project: Path, unit: CompilationUnit, types: TypeSolver) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val candidates = narrowed[Triple('M', call.nameAsString, call.arguments.size)] ?: continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            if (resolved.accessSpecifier() != com.github.javaparser.ast.AccessSpecifier.PUBLIC || migrated(owner, "#${resolved.name}")) continue
            val binary = binaryName(owner)
            val descriptor = runCatching { resolved.toDescriptor() }.getOrNull() ?: continue
            val target = candidates.firstOrNull { it.owner == binary && it.descriptor == descriptor } ?: continue
            widenings.record(project, Neo2612AccessWidenings.Entry("public $binary ${resolved.name}$descriptor",
                "${owner.qualifiedName}#${resolved.name} is public in 1.21.1 and ${target.access} in 26.1.2"))
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val candidates = narrowed[Triple('F', access.nameAsString, -1)] ?: continue
            val field = runCatching { Neo2612Resolution.field(access, types) }.getOrNull() ?: continue
            if (!field.isField) continue
            val declaration = field.asField()
            val owner = declaration.declaringType()
            if (declaration.accessSpecifier() != com.github.javaparser.ast.AccessSpecifier.PUBLIC || migrated(owner, ".${declaration.name}")) continue
            val binary = binaryName(owner)
            val target = candidates.firstOrNull { it.owner == binary } ?: continue
            if (isRecordAccessor(binary, declaration.name, target.descriptor)) continue
            widenings.record(project, Neo2612AccessWidenings.Entry("public $binary ${declaration.name}",
                "${owner.qualifiedName}.${declaration.name} is public in 1.21.1 and ${target.access} in 26.1.2"))
        }
    }

    /** Rewrites reads of 1.21.1 public fields converted into 26.1.2 Java record accessors outside mixins; writes fail closed. */
    private fun recordFields(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val candidates = narrowed[Triple('F', access.nameAsString, -1)] ?: continue
            val field = runCatching { Neo2612Resolution.field(access, types) }.getOrNull() ?: continue
            if (!field.isField) continue
            val declaration = field.asField()
            if (declaration.isStatic) continue
            val owner = declaration.declaringType()
            if (declaration.accessSpecifier() != com.github.javaparser.ast.AccessSpecifier.PUBLIC || migrated(owner, ".${declaration.name}")) continue
            val binary = binaryName(owner)
            val target = candidates.firstOrNull { it.owner == binary } ?: continue
            if (!isRecordAccessor(binary, declaration.name, target.descriptor)) continue
            if (access.findAncestor(ClassOrInterfaceDeclaration::class.java).map { mixinTargets(it, types) != null }.orElse(false)) continue
            val parent = access.parentNode.orElse(null)
            val mutated = (parent as? AssignExpr)?.target === access ||
                (parent as? UnaryExpr)?.let {
                    it.expression === access && it.operator in setOf(
                        UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT
                    )
                } == true
            require(!mutated) { "A 1.21.1 write to ${owner.qualifiedName}.${declaration.name} has no 26.1.2 record setter: $access" }
            actions += access to { access.replace(MethodCallExpr(access.scope.clone(), declaration.name)) }
        }
    }

    /** Whether `api-types.json` rewrites [member] (`#name` or `.name`) of [owner] or of a supertype it inherits it from. */
    private fun migrated(owner: ResolvedTypeDeclaration, member: String): Boolean =
        owner.qualifiedName + member in migratedMembers || owner.isReferenceType &&
            runCatching { owner.asReferenceType().allAncestors.any { it.qualifiedName + member in migratedMembers } }.getOrDefault(false)

    // ---- removed members a project overrides ----

    private fun overrides(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic || method.isPrivate) continue
            val name = method.nameAsString
            if (name != "teleportTo" && name != "neighborChanged" && name != "setBlockState") continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            val owner = runCatching { resolved.declaringType() }.getOrNull() ?: continue
            if (name == "teleportTo") require(!isLegacyTeleport(resolved)) {
                "A project override of the removed ServerPlayer#teleportTo(ServerLevel, double, double, double, float, float) has no 26.1.2 counterpart: ${owner.qualifiedName}"
            }
            if (name == "teleportTo") require(!isRelativeTeleport(resolved)) {
                "A project override of the re-signed Entity#teleportTo(ServerLevel, double, double, double, Set, float, float) would be bypassed: ${owner.qualifiedName}"
            }
            if (name == "setBlockState" && isA(owner, CHUNK_ACCESS) && parameters(resolved) == listOf(BLOCK_POS, BLOCK_STATE, "boolean") &&
                method.findAncestor(ClassOrInterfaceDeclaration::class.java).map { mixinTargets(it, types) == null }.orElse(true)) {
                val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                require(statement?.expression?.orElse(null) is NullLiteralExpr) {
                    "A project chunk class overriding the removed setBlockState(BlockPos, BlockState, boolean) has no 26.1.2 flag contract: ${owner.qualifiedName}"
                }
                val collision = (units + unit).asSequence().distinct().flatMap { it.findAll(MethodDeclaration::class.java).asSequence() }
                    .filter { it.nameAsString == name && it.parameters.size == 3 && it.getParameter(2).type.isPrimitiveType &&
                        it.getParameter(2).type.asPrimitiveType().type == PrimitiveType.Primitive.INT }
                    .map { it.resolve() }.firstOrNull { candidate ->
                        parameters(candidate) == listOf(BLOCK_POS, BLOCK_STATE, "int") &&
                            (isA(candidate.declaringType(), owner.qualifiedName) || isA(owner, candidate.declaringType().qualifiedName))
                    }
                require(collision == null) {
                    "The migrated setBlockState(BlockPos, BlockState, int) collides with ${collision?.qualifiedSignature}"
                }
                actions += method to { method.getParameter(2).setType(PrimitiveType.intType()) }
            }
            if (name == "neighborChanged") require(!(isA(owner, LEVEL) && parameters(resolved) in setOf(listOf(BLOCK_POS, BLOCK, BLOCK_POS),
                    listOf(BLOCK_STATE, BLOCK_POS, BLOCK, BLOCK_POS, "boolean")))) {
                "A project Level override of the source-position neighborChanged has no 26.1.2 counterpart: ${owner.qualifiedName}"
            }
        }
        val subclasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { declaration ->
            declaration.extendedTypes.any { type -> runCatching { type.resolve() }.getOrNull()?.let { it.isReferenceType && it.asReferenceType().typeDeclaration.map { decl -> isA(decl, BASE_COMMAND_BLOCK) }.orElse(false) } == true }
        }.map { it.nameAsString } + unit.findAll(ObjectCreationExpr::class.java).filter { creation ->
            creation.anonymousClassBody.isPresent && runCatching { creation.type.resolve() }.getOrNull()
                ?.let { it.isReferenceType && it.asReferenceType().typeDeclaration.map { decl -> isA(decl, BASE_COMMAND_BLOCK) }.orElse(false) } == true
        }.map { it.toString() }
        require(subclasses.isEmpty()) {
            "A project BaseCommandBlock subclass needs the 26.1.2 command block contract (per-execution sources, createCommandSourceStack(ServerLevel, CommandSource), onUpdated(ServerLevel)): ${subclasses.first()}"
        }
    }

    // ---- @Mixin pass-through constructors ----

    private fun mixinConstructors(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (mixinTargets(declaration, types) == null) continue
            for (constructor in declaration.constructors) {
                val statement = constructor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (statement.isThis || statement.expression.isPresent) continue
                val passThrough = statement.arguments.size == constructor.parameters.size &&
                    statement.arguments.zip(constructor.parameters).all { (argument, parameter) -> (argument as? NameExpr)?.nameAsString == parameter.nameAsString }
                if (!passThrough) continue
                val superConstructor = runCatching { statement.resolve() }.getOrNull() ?: continue
                val owner = superConstructor.declaringType()
                if (!platform(owner.qualifiedName)) continue
                val descriptor = (0 until superConstructor.numberOfParams).joinToString("", "(", ")V") {
                    runCatching { superConstructor.getParam(it).type.erasure().toDescriptor() }.getOrDefault("?")
                }
                val targets = Neo2612AccessTransformers.targetMembers('M', binaryName(owner), "<init>")
                if (targets.isEmpty() || targets.any { it.descriptor == descriptor }) continue
                val accessible = targets.filter { it.access != "private" }
                require(accessible.size == 1) {
                    "Mixin constructor of ${declaration.nameAsString} passes its parameters to a ${owner.qualifiedName} constructor 26.1.2 removed, " +
                        "and 26.1.2 declares ${accessible.size} accessible constructors instead of one"
                }
                val targetEntry = accessible.single()
                val parameterTypes = javaParameterTypes(targetEntry.signature ?: targetEntry.descriptor, targetEntry.descriptor)
                actions += constructor to {
                    val names = parameterTypes.indices.map { "arg$it" }
                    constructor.setParameters(NodeList(parameterTypes.zip(names).map { (type, name) -> Parameter(StaticJavaParser.parseType(type), name) }))
                    statement.setArguments(NodeList<Expression>(names.map { NameExpr(it) }))
                }
            }
        }
    }

    /** The Java source types of a JVM method descriptor or generic signature's parameters (nested types dotted). */
    private fun javaParameterTypes(signature: String, fallbackDescriptor: String? = null): List<String> {
        require(signature.startsWith("(")) { "Superclass constructor with type parameters needs explicit transport: $signature" }
        val erasedTypes = if (fallbackDescriptor != null && signature != fallbackDescriptor) {
            javaParameterTypes(fallbackDescriptor, null)
        } else null
        var index = 1
        var currentParamIndex = 0
        fun type(topLevel: Boolean): String {
            val c = signature[index++]
            return when (c) {
                'B' -> "byte"; 'C' -> "char"; 'D' -> "double"; 'F' -> "float"; 'I' -> "int"; 'J' -> "long"; 'S' -> "short"; 'Z' -> "boolean"
                '[' -> type(false) + "[]"
                'T' -> {
                    val semi = signature.indexOf(';', index)
                    require(semi > index) { "Unreadable type variable in constructor signature: $signature" }
                    index = semi + 1
                    if (topLevel && erasedTypes != null && currentParamIndex < erasedTypes.size) {
                        erasedTypes[currentParamIndex]
                    } else if (fallbackDescriptor != null) {
                        "java.lang.Object"
                    } else {
                        throw IllegalArgumentException("Superclass constructor parameter is a type variable: $signature")
                    }
                }
                'L' -> {
                    val name = StringBuilder()
                    while (signature[index] != ';' && signature[index] != '<') name.append(signature[index++])
                    var result = name.toString().replace('/', '.').replace('$', '.')
                    if (signature[index] == '<') {
                        index++
                        val arguments = mutableListOf<String>()
                        while (signature[index] != '>') {
                            arguments += when (signature[index]) {
                                '*' -> { index++; "?" }
                                '+' -> { index++; "? extends " + type(false) }
                                '-' -> { index++; "? super " + type(false) }
                                else -> type(false)
                            }
                        }
                        index++
                        result += arguments.joinToString(", ", "<", ">")
                        require(signature[index] == ';') { "Inner generic superclass constructor parameter needs explicit transport: $signature" }
                    }
                    index++
                    result
                }
                else -> throw IllegalArgumentException("Unreadable constructor signature: $signature")
            }
        }
        val parameters = mutableListOf<String>()
        while (signature[index] != ')') {
            parameters += type(true)
            currentParamIndex++
        }
        return parameters
    }

    // ---- shared ----

    /** The receiver to pass a static helper: the explicit scope, or `this` for an implicit receiver of [type] in its own class body. */
    private fun receiver(call: MethodCallExpr, type: String, types: TypeSolver): Expression? {
        val scope = call.scope.orElse(null)
        require(scope !is SuperExpr) { "A super call of a removed member needs explicit transport: $call" }
        if (scope != null) return null
        val declaration = enclosingClass(call)
        val resolved = declaration?.let { runCatching { it.resolve() }.getOrNull() }
        require(resolved != null && isA(resolved, type)) { "An implicit receiver outside its own class body needs explicit transport: $call" }
        return ThisExpr()
    }

    /** `recv.m(args)` (or `m(args)` with [implicit] as receiver) becomes `helper.m(recv, args)`: receiver first, as it was evaluated. */
    private fun staticReceiver(call: MethodCallExpr, helper: String, implicit: Expression?) {
        val receiver = call.scope.orElse(null) ?: implicit ?: throw IllegalStateException("No receiver for $call")
        call.setScope(StaticJavaParser.parseExpression(helper))
        call.arguments.add(0, receiver)
    }

    /** The nearest enclosing named class, or null inside an anonymous or local class body (where `this` is another object). */
    private fun enclosingClass(node: Node): ClassOrInterfaceDeclaration? {
        var current = node.parentNode.orElse(null)
        while (current != null) {
            if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return null
            if (current is ClassOrInterfaceDeclaration) return current.takeUnless { it.isLocalClassDeclaration }
            if (current is TypeDeclaration<*>) return null
            current = current.parentNode.orElse(null)
        }
        return null
    }

    /** The binary names a `@Mixin` class targets, or null when [declaration] is not a mixin. */
    private fun mixinTargets(declaration: ClassOrInterfaceDeclaration, types: TypeSolver): List<String>? {
        val annotation = declaration.annotations.firstOrNull { annotation ->
            annotation.nameAsString == MIXIN || annotation.nameAsString == "Mixin" &&
                declaration.findCompilationUnit().map { unit -> unit.imports.any { it.nameAsString == MIXIN || it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin" } }.orElse(false)
        } ?: return null
        val values = when (annotation) {
            is SingleMemberAnnotationExpr -> listOf(annotation.memberValue)
            is NormalAnnotationExpr -> annotation.pairs.filter { it.nameAsString == "value" || it.nameAsString == "targets" }.map { it.value }
            else -> emptyList()
        }.flatMap { if (it is ArrayInitializerExpr) it.values.toList() else listOf(it) }
        return values.mapNotNull { value ->
            when (value) {
                is ClassExpr -> runCatching { value.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                is StringLiteralExpr -> value.value.replace('/', '.').replace('$', '.')
                else -> null
            }
        }
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { runCatching { method.getParam(it).type.erasure().describe() }.getOrDefault("?") }

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.") || name.startsWith("com.mojang.")

    /** The JVM binary name (`Outer$Inner`) of a declared type. */
    private fun binaryName(type: ResolvedTypeDeclaration): String {
        val pkg = type.packageName
        val className = type.className.replace('.', '$')
        return if (pkg.isNullOrEmpty()) className else "$pkg.$className"
    }

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    private fun use(project: Path, support: Support) { used.getOrPut(key(project)) { mutableSetOf() } += support }

    private fun owner(project: Path) = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
        "Server and command contracts need a literal owning mod_id or rootProject.name for their generated support package"
    }

    private fun supportPackage(project: Path, support: Support) = "com.modporter.generated.${owner(project)}.v2612.${support.area}"

    private fun template(name: String, project: Path): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) { "Missing template $name" }
            .bufferedReader().use { it.readText() }
            .replace("@SERVER@", supportPackage(project, Support.PLAYERS))
            .replace("@COMMANDS@", supportPackage(project, Support.COMMAND_BLOCKS))

    private fun register(project: Path, name: String, target: String, targetSource: String, sha256: String) {
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name, template(name, project), target, targetSource, sha256, family = FAMILY))
    }

    private fun depth(node: Node): Int {
        var depth = 0
        var current: Node? = node
        while (current != null) { depth++; current = current.parentNode.orElse(null) }
        return depth
    }

    companion object {
        private const val FAMILY = "server-commands"
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val SERVER_GAME_PACKET_LISTENER = "net.minecraft.server.network.ServerGamePacketListenerImpl"
        private const val BASE_COMMAND_BLOCK = "net.minecraft.world.level.BaseCommandBlock"
        private const val COMMAND_SOURCE_STACK = "net.minecraft.commands.CommandSourceStack"
        private const val COMMAND_SOURCE = "net.minecraft.commands.CommandSource"
        private const val COMPONENT = "net.minecraft.network.chat.Component"
        private const val SERIALIZER = "net.minecraft.network.chat.Component.Serializer"
        private const val JSON_ELEMENT = "com.google.gson.JsonElement"
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val STRING = "java.lang.String"
        private const val CHUNK_ACCESS = "net.minecraft.world.level.chunk.ChunkAccess"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val BLOCK_POS = "net.minecraft.core.BlockPos"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val HOLDER = "net.minecraft.world.InteractionResultHolder"
        private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        private val TELEPORT_PARAMETERS = listOf("net.minecraft.server.level.ServerLevel", "double", "double", "double", "float", "float")
        private val RELATIVE_TELEPORT_PARAMETERS = listOf("net.minecraft.server.level.ServerLevel", "double", "double", "double", "java.util.Set", "float", "float")
        private val INTERACTION = listOf(LEVEL, "net.minecraft.world.entity.player.Player", "net.minecraft.world.InteractionHand")
        private val NAMES = setOf("teleportTo", "getLevel", "getPosition", "sendSystemMessage", "fromJson", "fromJsonLenient", "toJson",
            "setBlockState", "neighborChanged", "saveWithId", "getResult", "getItem")

        /** Names of 26.1.2 platform members narrower than public: only calls with these names can need a widening. */
        private class Narrowed(val owner: String, val descriptor: String, val access: String)

        /** `narrowed-members-26.1.2.tsv` keyed by kind, name and (for methods) arity; fields use arity -1. */
        private val narrowed: Map<Triple<Char, String, Int>, List<Narrowed>> by lazy {
            requireNotNull(Neo2612ServerCommandContracts::class.java.getResourceAsStream("/rules/neoforge1211to2612/narrowed-members-26.1.2.tsv"))
                .bufferedReader().useLines { lines ->
                    lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }.toList()
                }.groupBy({ row ->
                    val kind = row[0][0]
                    Triple(kind, row[2], if (kind == 'M') descriptorArity(row[3]) else -1)
                }) { row -> Narrowed(row[1], row[3], row[4]) }
        }

        private fun descriptorArity(descriptor: String): Int {
            var count = 0
            var index = 1
            while (descriptor[index] != ')') {
                while (descriptor[index] == '[') index++
                index = if (descriptor[index] == 'L') descriptor.indexOf(';', index) + 1 else index + 1
                count++
            }
            return count
        }

        /**
         * Classes in narrowed-members-26.1.2.tsv that remained regular non-record classes while adding a same-named
         * zero-argument method (verified across all 69 entries against 26.1.2 ACC_RECORD in task-9582.log).
         */
        private val NON_RECORD_NARROWED_FIELD_OWNERS = setOf(
            "net.minecraft.client.Options",
            "net.minecraft.world.level.Level"
        )

        private fun isRecordAccessor(ownerBinary: String, name: String, fieldDescriptor: String): Boolean =
            ownerBinary !in NON_RECORD_NARROWED_FIELD_OWNERS &&
                Neo2612AccessTransformers.targetMembers('M', ownerBinary, name)
                    .any { it.access == "public" && it.descriptor == "()$fieldDescriptor" }

        private val recordAccessorOwners: List<String> by lazy {
            narrowed.entries.asSequence()
                .filter { (key, _) -> key.first == 'F' }
                .flatMap { (key, entries) ->
                    entries.asSequence()
                        .filter { isRecordAccessor(it.owner, key.second, it.descriptor) }
                        .map { it.owner.replace('$', '.') }
                }
                .distinct().toList()
        }

        /** Source APIs these contracts migrate, for the per-file symbol gate. */
        val names = listOf(SERVER_PLAYER, BASE_COMMAND_BLOCK, COMMAND_SOURCE_STACK, COMPONENT, "net.minecraft.world.level.chunk.LevelChunk", CHUNK_ACCESS,
            BLOCK_ENTITY, ITEM_STACK, "net.minecraft.server.MinecraftServer", MIXIN, "net.neoforged.neoforge.capabilities.Capabilities") +
            recordAccessorOwners + Neo2612DimensionTravel.names + Neo2612ServerApis.names +
            Neo2612SavedData.names + Neo2612GameRules.names + Neo2612EntityNbt.names
    }
}
