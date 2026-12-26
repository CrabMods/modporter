package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Block lifecycle overrides whose 26.1.2 hooks changed shape.
 *
 * Block removal. 1.21.1 LevelChunk#setBlockState (:273-274) called `oldState.onRemove(level, pos, newState, isMoving)` on
 * the server for every state change, after the section write, heightmaps and light update and before any block entity
 * handling, whatever the update flags and NeoForge block-snapshot capture; BlockBehaviour#onRemove (:172-176) removed the
 * block entity of a changed block. No 26.1.2 hook (NeoForge included) has that reach: LevelChunk#setBlockState (:304-322)
 * calls BlockEntity#preRemoveSideEffects only for a changed block with a block entity and without flag 256, removes the
 * block entity, then calls Block#affectNeighborsAfterRemoval only with flag 1 or a piston move. So every project block
 * whose removal is observable keeps its 1.21.1 removal through a generated LevelChunk mixin (user decision: generated
 * mixins are approved where no API gives the exact effect): the mixin calls the transported 1.21.1 onRemove at the 1.21.1
 * point with the same arguments and masks the 26.1.2 block entity branch for such blocks on the server.
 *
 * Observable means an entity block, or a block overriding onRemove, anywhere under a project root block (a project block
 * class whose superclass is not a project block). Such a root implements the generated `LegacyOnRemove`; its default is the
 * 1.21.1 BlockBehaviour#onRemove body, removing the block entity from the chunk as 26.1.2 does (no comparator
 * notification: user decision to follow 26.1.2) and dropping no container contents (user decision: keep 1.21.1). A block
 * without a block entity and without an override is unaffected by either version's removal.
 *
 * A vanilla ancestor with its own 1.21.1 onRemove logic has an exact transport only in [VANILLA_REMOVALS]: its 1.21.1 body,
 * proven line by line against both sources, becomes the root's private `modporterVanillaOnRemove` (the root's super
 * removal; its own super removal is the `LegacyOnRemove` default), and the root overrides the ancestor's 26.1.2
 * affectNeighborsAfterRemoval with an empty body. That hook is where 26.1.2 moved the same neighbour effects
 * (LevelChunk:321 with flag 1 or a piston move, PistonBaseBlock:343 for pushed-away blocks, ServerLevel:879 after
 * /setblock, /fill and /clone); 1.21.1 ran them in onRemove at the state change, where the mixin now runs the transport.
 * The ancestor's 26.1.2 block entity side effects (BlockEntity#preRemoveSideEffects) are masked by the mixin like every
 * project block's. Any other vanilla onRemove logic, or a 26.1.2 affectNeighborsAfterRemoval of another vanilla
 * ancestor, has no exact transport here and fails closed.
 *
 * BlockBehaviour#updateShape(state, direction, neighbourState, LevelAccessor, pos, neighbourPos) became
 * updateShape(state, LevelReader, ScheduledTickAccess, pos, direction, neighbourPos, neighbourState, RandomSource):
 * reads stay on the level, tick scheduling moves to the tick access. Block.java:211, NeighborUpdater.java:46,
 * UpgradeData.java:318/362 and StructureTemplate.java:418/423 all pass the same owning LevelAccessor to both slots.
 * A source project helper that writes to that level can keep its entry point when that pair is present.
 */
class Neo2612BlockLifecycle(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(),
    /** The source file of each unit (units parsed from text carry no storage). */
    private val unitFiles: Map<CompilationUnit, Path> = IdentityHashMap()) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val failures = IdentityHashMap<CompilationUnit, String>()
    private val tickHelpers = mutableSetOf<String>()
    private val sourceTypes = linkedMapOf<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>()
    private val readerParameters = IdentityHashMap<CompilationUnit, MutableList<ReaderParameter>>()
    private val shapeHelperBridges = IdentityHashMap<MethodDeclaration, String>()
    private val shapeHelperActions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val shapeHelperParser by lazy { JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)) }
    private var shapeHelper: String? = null
    /** The `LegacyOnRemove` interface of each mod whose blocks need the removal mixin (null: the project's main mod). */
    private val removals = linkedMapOf<Neo2612GeneratedMixins.Owner?, String>()

    private fun removalFor(owner: Neo2612GeneratedMixins.Owner?) =
        "com.modporter.generated.${owner?.modId ?: Neo2612Datagen().modId(project)}.v2612.block.LegacyOnRemove"

    /**
     * The mod a project block belongs to: the project's main mod (null), or, for a library whose main source set declares
     * no mod, the mod its own source set declares (a library's test mod, `src/<set>/resources/META-INF/neoforge.mods.toml`).
     * Such a block's removal interface and mixin belong to that mod ([Neo2612GeneratedMixins.Owner]).
     */
    private fun ownerOf(unit: CompilationUnit): Neo2612GeneratedMixins.Owner? {
        if (Neo2612ModMetadata.modIdOrNull(project) != null) return null
        val file = (unitFiles[unit] ?: unit.storage.map { it.path }.orElse(null))?.toAbsolutePath()?.normalize() ?: return null
        val root = project.toAbsolutePath().normalize()
        if (!file.startsWith(root)) return null
        val relative = root.relativize(file)
        if (relative.nameCount < 3 || relative.getName(0).toString() != "src") return null
        val set = relative.getName(1).toString()
        return if (set == "main") null else Neo2612ModMetadata.sourceSetOwner(project, set)
    }

    private data class ProjectBlock(val unit: CompilationUnit, val declaration: ClassOrInterfaceDeclaration, val name: String,
        val ancestors: List<String>, val parent: String?)

    init {
        bindTickHelpers(units)
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            runCatching { type.resolve().qualifiedName }.getOrNull()?.let { sourceTypes[it] = unit to type }
        }
        val blocks = linkedMapOf<String, ProjectBlock>()
        for ((name, source) in sourceTypes) {
            val (unit, declaration) = source
            if (declaration.isInterface) continue
            val resolved = runCatching { declaration.resolve().allAncestors.map { it.qualifiedName } }
            val ancestors = resolved.getOrNull()
            if (ancestors == null) {
                if (declaration.extendedTypes.isNotEmpty()) {
                    failures.putIfAbsent(unit, "Cannot prove the block hierarchy of ${declaration.nameAsString}: ${resolved.exceptionOrNull()?.message}")
                }
                continue
            }
            if (BLOCK !in ancestors) continue
            val parent = declaration.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
            blocks[name] = ProjectBlock(unit, declaration, name, ancestors, parent?.takeIf { it in sourceTypes })
        }
        fun overridesRemoval(block: ProjectBlock) = block.declaration.methods.any(::removalOverride)
        fun observable(block: ProjectBlock) = ENTITY_BLOCK in block.ancestors || overridesRemoval(block)
        val children = blocks.values.groupBy { it.parent }
        fun subtree(block: ProjectBlock): List<ProjectBlock> = listOf(block) + children[block.name].orEmpty().flatMap(::subtree)
        for (root in blocks.values.filter { it.parent == null }) {
            val members = subtree(root)
            try {
                val vanilla = root.ancestors.filter { it !in sourceTypes }
                // Below BlockBehaviour, whose 1.21.1 default only removed the block entity, at most one vanilla ancestor may
                // declare onRemove, and only one whose body has a proven transport.
                val declarers = vanilla.filter { ancestor ->
                    ancestor != BEHAVIOUR && runCatching { types.solveType(ancestor) }.getOrNull()
                        ?.declaredMethods?.any { it.name == "onRemove" && it.numberOfParams == 5 } == true
                }
                declarers.firstOrNull { it !in VANILLA_REMOVALS || declarers.size > 1 }?.let {
                    throw IllegalArgumentException("Project block ${root.declaration.nameAsString} extends $it, whose 1.21.1 onRemove logic has no exact 26.1.2 transport")
                }
                val ancestor = declarers.singleOrNull()?.let { VANILLA_REMOVALS.getValue(it) }
                if (ancestor == null && members.none(::observable)) continue
                // 26.1.2 still calls affectNeighborsAfterRemoval (LevelChunk:321, PistonBaseBlock:343, ServerLevel:879); only the
                // transported ancestor's own override is replaced by its 1.21.1 onRemove.
                vanilla.firstOrNull { it in NEIGHBOUR_REMOVAL_OVERRIDES && it != ancestor?.owner }?.let {
                    throw IllegalArgumentException("Project block ${root.declaration.nameAsString} extends $it, whose 26.1.2 affectNeighborsAfterRemoval has no 1.21.1 counterpart to keep")
                }
                ancestor?.getters?.forEach { getter ->
                    members.firstOrNull { member -> member.declaration.methods.any { it.nameAsString == getter && it.parameters.isEmpty() } }?.let {
                        throw IllegalArgumentException("Project block ${it.declaration.nameAsString} overrides $getter(), which the transported " +
                            "1.21.1 ${ancestor.owner.substringAfterLast('.')}#onRemove reads as a field")
                    }
                }
                val owner = ownerOf(root.unit)
                members.firstOrNull { ownerOf(it.unit) != owner }?.let {
                    throw IllegalArgumentException("Project block ${it.declaration.nameAsString} belongs to another mod than its root block ${root.declaration.nameAsString}")
                }
                val removal = removalFor(owner)
                removals[owner] = removal
                val rootOverrides = root.declaration.methods.any(::removalOverride)
                add(root.unit) {
                    if (root.declaration.implementedTypes.none { it.toString() == removal }) root.declaration.addImplementedType(removal)
                    if (ancestor != null) for (member in vanillaRemovalMembers(ancestor, rootOverrides, removal)) root.declaration.addMember(member)
                }
                for (member in members) for (method in member.declaration.methods.filter(::removalOverride)) {
                    transport(member, method, rootLevel = member.parent == null, vanillaRemoval = ancestor != null, removal = removal)
                }
            } catch (failure: Exception) {
                failures.putIfAbsent(root.unit, failure.message ?: failure.toString())
            }
        }
        for (unit in units) try {
            unsupportedRemovals(unit, blocks)
        } catch (failure: Exception) {
            failures.putIfAbsent(unit, failure.message ?: failure.toString())
        }
        if (removals.isNotEmpty() && failures.isEmpty()) {
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockRemovalMixin.java.template"))
                .bufferedReader().use { it.readText() }
            for ((owner, removal) in removals) {
                mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyBlockRemovalMixin", template.replace("@REMOVAL@", removal),
                    "net.minecraft.world.level.chunk.LevelChunk", "net/minecraft/world/level/chunk/LevelChunk.java", LEVEL_CHUNK_SHA256,
                    family = "block removal", owner = owner))
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        val planned = actions[unit].orEmpty().toMutableList()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            updateShape(method)?.let { planned += it }
            narrowedOverride(method)?.let { planned += it }
        }
        planLegacyShapeCalls(unit, planned)
        return planned
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> =
        readerParameters[unit].orEmpty().map { proof -> { widenReaderParameter(proof) } } + shapeHelperActions[unit].orEmpty()

    fun generated(): Map<Path, String> = buildMap {
        if (failures.isNotEmpty()) return@buildMap
        fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        if (removals.isNotEmpty()) {
            val source = template("LegacyOnRemove")
            for ((owner, removal) in removals) {
                put(project.resolve("src/${owner?.sourceSet ?: "main"}/java/${removal.replace('.', '/')}.java"),
                    source.replace("@PACKAGE@", removal.substringBeforeLast('.')))
            }
        }
        shapeHelper?.let { helper ->
            put(project.resolve("src/main/java/${helper.replace('.', '/')}.java"),
                template("LegacyBlockShapeUpdates").replace("@PACKAGE@", helper.substringBeforeLast('.')))
        }
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    private fun parameterTypes(method: MethodDeclaration) = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }

    private fun removalOverride(method: MethodDeclaration) = method.nameAsString == "onRemove" && method.parameters.size == 5 &&
        !method.isStatic && parameterTypes(method) == listOf(STATE, LEVEL, POS, STATE, "boolean")

    /**
     * The 1.21.1 onRemove keeps its body and parameters as `modporterOnRemove`. Its super removal is the project parent's
     * transported removal, or, under a root, the transported vanilla ancestor's (`modporterVanillaOnRemove`) or the
     * `LegacyOnRemove` default (the 1.21.1 BlockBehaviour#onRemove body).
     */
    private fun transport(block: ProjectBlock, method: MethodDeclaration, rootLevel: Boolean, vanillaRemoval: Boolean, removal: String) {
        val supers = method.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "onRemove" && call.arguments.size == 5 && call.scope.orElse(null).let { it is SuperExpr && !it.typeName.isPresent }
        }
        add(block.unit) {
            method.setName("modporterOnRemove")
            method.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
            if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
            for (call in supers) {
                when {
                    rootLevel && vanillaRemoval -> { call.setName(VANILLA_REMOVAL); call.setScope(ThisExpr()) }
                    rootLevel -> { call.setName("modporterOnRemove"); call.setScope(SuperExpr(com.github.javaparser.ast.expr.Name(removal))) }
                    else -> call.setName("modporterOnRemove")
                }
            }
        }
    }

    /**
     * The members a root under [ancestor] receives: the private transported 1.21.1 ancestor onRemove, the empty override of
     * the ancestor's 26.1.2 affectNeighborsAfterRemoval and, without a project override, the removal entry that runs it.
     * The members carry no comments (the printed target is compared with the planned AST); [VanillaRemoval.evidence] and
     * [VanillaRemoval.target] are the provenance.
     */
    private fun vanillaRemovalMembers(ancestor: VanillaRemoval, rootOverrides: Boolean, removal: String): List<MethodDeclaration> {
        val parameters = "$STATE state, $LEVEL level, $POS pos, $STATE newState, boolean movedByPiston"
        val body = ancestor.body.replace("@SUPER@", "$removal.super.modporterOnRemove(state, level, pos, newState, movedByPiston);")
        val transported = StaticJavaParser.parseMethodDeclaration("private void $VANILLA_REMOVAL($parameters) {\n$body\n}")
        val neighbours = StaticJavaParser.parseMethodDeclaration("@Override protected void affectNeighborsAfterRemoval($STATE state, " +
            "net.minecraft.server.level.ServerLevel level, $POS pos, boolean movedByPiston) {\n}")
        val entry = StaticJavaParser.parseMethodDeclaration("@Override public void modporterOnRemove($parameters) {\n" +
            "this.$VANILLA_REMOVAL(state, level, pos, newState, movedByPiston);\n}")
        return listOfNotNull(transported, neighbours, entry.takeUnless { rootOverrides })
    }

    /** Removal calls 26.1.2 cannot express: a direct BlockState#onRemove or Block#onRemove call, or an anonymous block's override. */
    private fun unsupportedRemovals(unit: CompilationUnit, blocks: Map<String, ProjectBlock>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "onRemove" || call.arguments.size !in setOf(4, 5)) continue
            if (call.scope.orElse(null).let { it is SuperExpr && !it.typeName.isPresent } && call.arguments.size == 5 &&
                call.findAncestor(MethodDeclaration::class.java).map(::removalOverride).orElse(false)) continue
            val target = runCatching { call.resolve() }.getOrNull() ?: continue
            val owner = target.declaringType().qualifiedName
            if (owner == STATE_BASE || owner == BEHAVIOUR || owner in blocks || owner == BLOCK) {
                throw IllegalArgumentException("Block removal is called outside LevelChunk#setBlockState, which 26.1.2 no longer exposes: $call")
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            val type = runCatching { creation.type.resolve().asReferenceType() }.getOrNull() ?: continue
            val ancestors = listOf(type.qualifiedName) + runCatching { type.allAncestors.map { it.qualifiedName } }.getOrDefault(emptyList())
            if (BLOCK !in ancestors) continue
            val overrides = body.any { it is MethodDeclaration && removalOverride(it) }
            require(!overrides && (ENTITY_BLOCK !in ancestors || type.qualifiedName in blocks)) {
                "Anonymous block ${creation.type} cannot carry the 1.21.1 removal contract: $creation"
            }
            if (type.qualifiedName !in blocks) for (ancestor in ancestors.filter { it != BEHAVIOUR }) {
                val declaration = runCatching { types.solveType(ancestor) }.getOrNull() ?: continue
                require(declaration.declaredMethods.none { it.name == "onRemove" && it.numberOfParams == 5 }) {
                    "Anonymous block ${creation.type} extends $ancestor, whose 1.21.1 onRemove logic has no exact 26.1.2 transport"
                }
            }
        }
    }

    private fun reassigned(method: MethodDeclaration, name: String) = method.findAll(AssignExpr::class.java).any {
        it.target is NameExpr && (it.target as NameExpr).nameAsString == name
    } || method.findAll(UnaryExpr::class.java).any { it.expression is NameExpr && (it.expression as NameExpr).nameAsString == name &&
        it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT) }

    // ---------------------------------------------------------------- updateShape

    private val readerTypes: Set<String> by lazy {
        val reader = types.solveType(READER)
        setOf(READER) + reader.allAncestors.map { it.qualifiedName }
    }

    /** Add a split overload for a source default helper whose only write is the guarded fluid schedule. */
    private fun bindTickHelpers(units: List<CompilationUnit>) {
        val methods = units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter { it.nameAsString == "updateWater" }
        for (helper in methods) {
            if (!helper.isDefault || parameterTypes(helper) != listOf(ACCESSOR, STATE, POS)) continue
            val owner = helper.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (!owner.isInterface || owner.getMethodsByName("updateWater").size != 1) continue
            val ownerId = runCatching { owner.resolve().qualifiedName }.getOrNull() ?: continue
            if (methods.any { other -> other !== helper && parameterTypes(other) == listOf(ACCESSOR, STATE, POS) &&
                    runCatching { other.resolve().declaringType().allAncestors.any { it.qualifiedName == ownerId } }.getOrDefault(true) }) continue
            val branch = helper.body.orElse(null)?.statements?.singleOrNull() as? IfStmt ?: continue
            val scheduled = (branch.thenStmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
            val level = helper.getParameter(0).nameAsString
            if (branch.elseStmt.isPresent || scheduled.nameAsString != "scheduleTick" || scheduled.arguments.size != 3 ||
                (scheduled.scope.orElse(null) as? NameExpr)?.nameAsString != level ||
                runCatching { scheduled.resolve().declaringType().qualifiedName }.getOrNull() != ACCESSOR) continue
            val delay = scheduled.getArgument(2) as? MethodCallExpr ?: continue
            if (delay.nameAsString != "getTickDelay" || delay.arguments.size != 1 || (delay.getArgument(0) as? NameExpr)?.nameAsString != level ||
                runCatching { delay.resolve().declaringType().qualifiedName }.getOrNull() != "net.minecraft.world.level.material.Fluid") continue
            if (helper.findAll(NameExpr::class.java).count { it.nameAsString == level } != 2) continue
            val signature = runCatching { helper.resolve().qualifiedSignature }.getOrNull() ?: continue
            val unit = helper.findCompilationUnit().orElseThrow()
            tickHelpers += signature
            actions.getOrPut(unit) { mutableListOf() } += {
                val overload = helper.clone()
                val ticks = "modporterShapeTicks"
                val scope = overload.findAll(SimpleName::class.java).map { it.identifier }.toSet()
                require(ticks !in scope) { "Source water helper collides with the split scheduler parameter" }
                overload.getParameter(0).setType(StaticJavaParser.parseType(READER))
                overload.parameters.add(1, Parameter(StaticJavaParser.parseType("net.minecraft.world.level.ScheduledTickAccess"), ticks))
                overload.findAll(MethodCallExpr::class.java).single { it.nameAsString == "scheduleTick" }.setScope(NameExpr(ticks))
                val parsed = StaticJavaParser.parseBodyDeclaration(overload.toString())
                owner.addMember(com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(parsed))
            }
        }
    }

    private fun updateShape(method: MethodDeclaration): List<() -> Unit>? {
        if (method.nameAsString != "updateShape" || method.parameters.size != 6 || method.isStatic || !method.body.isPresent) return null
        if (parameterTypes(method) != listOf(STATE, DIRECTION, STATE, ACCESSOR, POS, POS)) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        if (owner.resolve().allAncestors.none { it.qualifiedName == BEHAVIOUR }) return null
        val names = method.parameters.map { it.nameAsString }
        val level = names[3]
        require(!reassigned(method, level)) { "Shape update parameter is reassigned: $level" }
        val used = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
            method.findAll(VariableDeclarator::class.java).map { it.nameAsString } + names
        fun unique(base: String): String { var candidate = base; var index = 0; while (candidate in used) candidate = base + ++index; return candidate }
        val ticks = unique("scheduledTicks")
        val random = unique("random")
        val planned = mutableListOf<() -> Unit>()
        for (use in method.findAll(NameExpr::class.java).filter { it.nameAsString == level }) {
            if (use.findAncestor(LambdaExpr::class.java).map { lambda -> lambda.parameters.any { it.nameAsString == level } }.orElse(false)) continue
            if (method.findAll(VariableDeclarator::class.java).any { it.nameAsString == level }) throw IllegalArgumentException("Shape update level is shadowed: $method")
            val parent = use.parentNode.orElse(null)
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === use -> {
                    val target = parent.resolve()
                    val declaring = target.declaringType().qualifiedName
                    when {
                        declaring in readerTypes -> Unit
                        isTickAccess(target) -> planned += { use.replace(NameExpr(ticks)) }
                        isShapeWriter(target) -> {
                            val helper = shapeSupport()
                            planned += {
                                val receiver = MethodCallExpr(StaticJavaParser.parseExpression(helper), "writableLevel")
                                    .addArgument(NameExpr(level)).addArgument(NameExpr(ticks))
                                check(use.replace(receiver))
                            }
                        }
                        else -> throw IllegalArgumentException("Shape update uses a level writer member: $parent")
                    }
                }
                parent is MethodCallExpr && parent.arguments.any { it === use } -> {
                    if (isLegacyShapeCall(parent)) continue
                    val target = parent.resolve()
                    val index = parent.arguments.indexOfFirst { it === use }
                    if (index == 0 && target.qualifiedSignature in tickHelpers) {
                        planned += { parent.arguments.add(1, NameExpr(ticks)) }
                        continue
                    }
                    if (acceptsReader(target, index)) continue
                    val helpers = readingHelpers(target, index, owner, mutableSetOf())
                    if (helpers == null) {
                        val split = splitPrivateShapeHelper(owner, parent, target, index, ticks)
                            ?: splitPublicShapeHelper(owner, parent, target, index, ticks)
                            ?: preserveShapeWriter(parent, target, index, ticks)
                            ?: throw IllegalArgumentException("Shape update passes its level as a writer: $parent")
                        planned += split
                        continue
                    }
                    for (helper in helpers) {
                        val pending = readerParameters.getOrPut(helper.unit) { mutableListOf() }
                        if (pending.none { it.parameter === helper.parameter }) pending += helper
                    }
                }
                parent is ObjectCreationExpr && !parent.anonymousClassBody.isPresent && parent.arguments.any { it === use } -> {
                    val target = parent.resolve()
                    val index = parent.arguments.indexOfFirst { it === use }
                    if (acceptsConstructorReader(target, index)) continue
                    val preserve = preserveShapeConstructorWriter(parent, target, index, ticks)
                        ?: throw IllegalArgumentException("Shape update passes its level as a writer: $parent")
                    planned += preserve
                }
                parent is InstanceOfExpr || parent is CastExpr -> Unit
                else -> throw IllegalArgumentException("Shape update level escapes its reader contract: $parent")
            }
        }
        for (call in method.findAll(MethodCallExpr::class.java).filter(::isLegacyShapeCall)) {
            val arguments = call.arguments.toList()
            val superCall = call.scope.orElse(null) is SuperExpr
            val levelIndex = if (superCall) 3 else 2
            require(arguments[levelIndex].let { it is NameExpr && it.nameAsString == level }) { "Shape update forwards a different level: $call" }
            // A super call still evaluates the source BlockState first, before any other argument.
            val reorderedArguments = if (superCall) arguments.drop(1) else arguments
            require(reorderedArguments.all { it is NameExpr || it is LiteralExpr || it is ThisExpr || it is FieldAccessExpr && it.scope is ThisExpr }) {
                "Shape update arguments need single-evaluation transport: $call"
            }
            if (!superCall) require(call.scope.orElse(null).let { it is NameExpr || it is ThisExpr }) { "Shape update receiver has evaluation effects: $call" }
            planned += {
                val arguments = call.arguments.toList()
                val reordered = if (superCall) listOf(arguments[0], arguments[3], NameExpr(ticks), arguments[4], arguments[1], arguments[5], arguments[2], NameExpr(random))
                    else listOf(arguments[2], NameExpr(ticks), arguments[3], arguments[0], arguments[4], arguments[1], NameExpr(random))
                call.setArguments(NodeList(reordered.map { if (it is NameExpr && (it.nameAsString == ticks || it.nameAsString == random)) it else it.clone() }))
            }
        }
        planned += {
            val old = method.parameters.toList()
            // Clones keep lexical tokens; reparse each parameter so the printer emits its planned form.
            fun keep(parameter: Parameter, type: String? = null) = StaticJavaParser.parseParameter(parameter.toString())
                .also { copy -> type?.let { copy.setType(StaticJavaParser.parseType(it)) } }
            method.setParameters(NodeList(keep(old[0]), keep(old[3], "net.minecraft.world.level.LevelReader"),
                Parameter(StaticJavaParser.parseType("net.minecraft.world.level.ScheduledTickAccess"), ticks), keep(old[4]), keep(old[1]), keep(old[5]), keep(old[2]),
                Parameter(StaticJavaParser.parseType("net.minecraft.util.RandomSource"), random)))
        }
        return planned
    }

    private fun isShapeWriter(method: ResolvedMethodDeclaration): Boolean {
        if (method.declaringType().qualifiedName != "net.minecraft.world.level.LevelWriter") return false
        val params = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }
        return when (method.name) {
            "destroyBlock" -> params == listOf(POS, "boolean")
            "setBlock" -> params == listOf(POS, STATE, "int") || params == listOf(POS, STATE, "int", "int")
            else -> false
        }
    }

    /** Retain a project's original writer and evaluation order only when the target has the same writable world. */
    private fun preserveShapeWriter(call: MethodCallExpr, target: ResolvedMethodDeclaration, index: Int, ticks: String): (() -> Unit)? {
        if (target.declaringType().qualifiedName !in sourceTypes || target.getParam(index).type.describe() != ACCESSOR) return null
        val helper = shapeSupport()
        return {
            val level = call.getArgument(index)
            val original = MethodCallExpr(StaticJavaParser.parseExpression(helper), "writableLevel")
            call.setArgument(index, original)
            original.addArgument(level)
            original.addArgument(NameExpr(ticks))
        }
    }

    private fun acceptsConstructorReader(target: com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration, index: Int): Boolean {
        val type = target.getParam(minOf(index, target.numberOfParams - 1)).type
        val name = if (type.isReferenceType) type.asReferenceType().qualifiedName else type.describe()
        return name in readerTypes || name == "java.lang.Object"
    }

    private fun preserveShapeConstructorWriter(
        creation: ObjectCreationExpr,
        target: com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration,
        index: Int,
        ticks: String
    ): (() -> Unit)? {
        if (target.declaringType().qualifiedName !in sourceTypes || target.getParam(index).type.describe() != ACCESSOR) return null
        val helper = shapeSupport()
        return {
            val level = creation.getArgument(index)
            val original = MethodCallExpr(StaticJavaParser.parseExpression(helper), "writableLevel")
            creation.setArgument(index, original)
            original.addArgument(level)
            original.addArgument(NameExpr(ticks))
        }
    }

    private fun shapeSupport(): String = shapeHelper ?: "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.block.LegacyBlockShapeUpdates"
        .also { shapeHelper = it }

    /**
     * Overrides whose 26.1.2 signature narrows the context:
     * BlockBehaviour#propagatesSkylightDown(state, BlockGetter, BlockPos) became (state) and is cached per state by
     * BlockStateBase#initCache (1.21.1 already cached it from EmptyBlockGetter and BlockPos.ZERO), and
     * LiquidBlockContainer#canPlaceLiquid(@Nullable Player, ...) became (@Nullable LivingEntity, ...).
     * The body is unchanged when it does not observe the removed or widened parameter.
     */
    private fun narrowedOverride(method: MethodDeclaration): List<() -> Unit>? {
        if (method.isStatic || !method.body.isPresent) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val name = method.nameAsString
        val parameters = parameterTypes(method)
        fun unobserved(index: Int, forwarding: (MethodCallExpr) -> Boolean): Boolean {
            val parameter = method.getParameter(index).nameAsString
            return method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter }.all { use ->
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                call != null && call.arguments.indexOfFirst { it === use } == index && forwarding(call)
            }
        }
        if (name == "propagatesSkylightDown" && parameters == listOf(STATE, "net.minecraft.world.level.BlockGetter", POS)) {
            if (owner.resolve().allAncestors.none { it.qualifiedName == BEHAVIOUR }) return null
            fun forwards(call: MethodCallExpr) = call.scope.orElse(null) is SuperExpr && call.nameAsString == name &&
                call.arguments.map { it.toString() } == method.parameters.map { it.nameAsString }
            require(unobserved(1, ::forwards) && unobserved(2, ::forwards)) {
                "Skylight propagation reads its position, which 26.1.2 caches per state: ${method.declarationAsString}"
            }
            val supers = method.findAll(MethodCallExpr::class.java).filter(::forwards)
            return listOf({
                supers.forEach { call -> call.arguments.removeAt(2); call.arguments.removeAt(1) }
                method.parameters.removeAt(2)
                method.parameters.removeAt(1)
            })
        }
        if (name == "canPlaceLiquid" && parameters == listOf("net.minecraft.world.entity.player.Player", "net.minecraft.world.level.BlockGetter", POS, STATE,
                "net.minecraft.world.level.material.Fluid")) {
            if (owner.resolve().allAncestors.none { it.qualifiedName == "net.minecraft.world.level.block.LiquidBlockContainer" }) return null
            fun forwards(call: MethodCallExpr) = call.nameAsString == name && call.scope.orElse(null).let { scope ->
                scope is SuperExpr || scope is FieldAccessExpr && scope.nameAsString == "super" }
            require(unobserved(0, ::forwards)) {
                "Liquid placement reads its player, which 26.1.2 widens to any living entity: ${method.declarationAsString}"
            }
            return listOf({
                val old = method.getParameter(0)
                method.parameters.set(0, StaticJavaParser.parseParameter(old.toString()).also {
                    it.setType(StaticJavaParser.parseType("net.minecraft.world.entity.LivingEntity"))
                })
            })
        }
        return null
    }

    private data class ReaderParameter(val unit: CompilationUnit, val method: MethodDeclaration, val parameter: Parameter)

    private fun acceptsReader(target: ResolvedMethodDeclaration, index: Int): Boolean {
        val type = target.getParam(minOf(index, target.numberOfParams - 1)).type
        val name = if (type.isReferenceType) type.asReferenceType().qualifiedName else type.describe()
        return name in readerTypes || name == "java.lang.Object"
    }

    private fun isTickAccess(method: ResolvedMethodDeclaration): Boolean =
        method.name in setOf("scheduleTick", "getBlockTicks", "getFluidTicks") && method.declaringType().qualifiedName == ACCESSOR

    /** Keep virtual calls on LevelAccessor. The split context can run a reader-only or scheduler-only body. */
    private fun splitPublicShapeHelper(owner: ClassOrInterfaceDeclaration, call: MethodCallExpr,
                                      target: ResolvedMethodDeclaration, index: Int, ticks: String): (() -> Unit)? {
        if (target.isStatic || target.declaringType().qualifiedName != owner.resolve().qualifiedName ||
            call.findAncestor(LambdaExpr::class.java).isPresent ||
            call.scope.orElse(null)?.let { it !is ThisExpr || it.typeName.isPresent } == true) return null
        val helper = owner.getMethodsByName(target.name).singleOrNull() ?: return null
        if (helper.isPrivate || !helper.type.isVoidType || !helper.body.isPresent ||
            helper.hasModifier(Modifier.Keyword.SYNCHRONIZED) || helper.annotations.isNotEmpty() ||
            helper.typeParameters.isNotEmpty() || helper.thrownExceptions.isNotEmpty() ||
            helper.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
            runCatching { helper.resolve().qualifiedSignature }.getOrNull() != target.qualifiedSignature) return null
        val parameters = parameterTypes(helper) ?: return null
        if (parameters.getOrNull(index) != ACCESSOR || parameters.count { it == ACCESSOR } != 1) return null
        val level = helper.getParameter(index).nameAsString
        if (reassigned(helper, level) || helper.findAll(VariableDeclarator::class.java).any { it.nameAsString == level } ||
            helper.findAll(Parameter::class.java).any { it !== helper.getParameter(index) && it.nameAsString == level } ||
            helper.findAll(ClassOrInterfaceDeclaration::class.java).isNotEmpty() ||
            helper.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return null
        val uses = helper.findAll(NameExpr::class.java).filter { it.nameAsString == level }
        if (uses.isEmpty()) return null
        val scheduleUses = uses.map { use ->
            val member = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
            val callee = runCatching { member.resolve() }.getOrNull() ?: return null
            if (member.scope.orElse(null) === use) {
                if (isTickAccess(callee)) true
                else if (callee.declaringType().qualifiedName in readerTypes) false
                else return null
            } else {
                val argument = member.arguments.indexOfFirst { it === use }
                if (argument < 0 || !acceptsReader(callee, argument)) return null
                false
            }
        }
        val scheduleOnly = scheduleUses.all { it }
        if (!scheduleOnly && scheduleUses.any { it }) return null
        val unit = owner.findCompilationUnit().orElse(null) ?: return null
        val bridge = shapeHelperBridges.getOrPut(helper) {
            val names = unit.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet()
            owner.resolve().allMethods.forEach { names += it.name }
            fun fresh(base: String): String {
                var candidate = base
                while (!names.add(candidate)) candidate += "_"
                return candidate
            }
            val name = fresh("modporter" + helper.nameAsString.replaceFirstChar { it.uppercaseChar() } + "ForShape")
            val context = fresh(if (scheduleOnly) "modporterShapeReader" else "modporterDispatchLegacy")
            val original = fresh("modporterOriginalLevel")
            shapeHelperActions.getOrPut(unit) { mutableListOf() } += {
                val oldArguments = helper.parameters.map { it.nameAsString }
                val oldCall = oldArguments.toMutableList().also { it[index] = original }
                val bridgeParameters = helper.parameters.mapIndexed { i, parameter ->
                    if (i != index) parameter.toString()
                    else if (scheduleOnly) "net.minecraft.world.level.ScheduledTickAccess $level"
                    else "$READER $level"
                }.toMutableList()
                if (scheduleOnly) bridgeParameters.add(index, "$READER $context")
                else bridgeParameters.add(index + 1, "boolean $context")
                val legacy = if (scheduleOnly) "$context instanceof $ACCESSOR $original && $original == $level"
                    else "$context && $level instanceof $ACCESSOR $original"
                val sourceBody = LexicalPreservingPrinter.print(helper.body.orElseThrow()).trimStart()
                require(sourceBody.startsWith("{")) { "Cannot preserve the shape helper body of ${helper.nameAsString}" }
                val bridgeBody = "{ if ($legacy) { " +
                    "this.${helper.nameAsString}(${oldCall.joinToString(", ")}); return; } " + sourceBody.drop(1)
                val parsed = shapeHelperParser.parseBodyDeclaration<MethodDeclaration>(
                    "private void $name(${bridgeParameters.joinToString(", ")}) $bridgeBody")
                require(parsed.isSuccessful) { "Cannot parse the shape helper $name: ${parsed.problems}" }
                val declaration = parsed.result.orElseThrow()
                val originalForward = oldArguments.toMutableList().also {
                    if (scheduleOnly) it.add(index, "null") else it.add(index + 1, "false")
                }
                helper.setBody(StaticJavaParser.parseBlock("{ this.$name(${originalForward.joinToString(", ")}); }"))
                owner.addMember(LexicalPreservingPrinter.setup(declaration))
            }
            name
        }
        return {
            call.setName(bridge)
            call.arguments.add(index + 1, if (scheduleOnly) NameExpr(ticks) else BooleanLiteralExpr(true))
        }
    }

    /** A private helper reached only through this shape callback can take and use its tick access directly. */
    private fun splitPrivateShapeHelper(owner: ClassOrInterfaceDeclaration, call: MethodCallExpr,
        target: ResolvedMethodDeclaration, levelIndex: Int, ticks: String): (() -> Unit)? {
        if (target.declaringType().qualifiedName != owner.resolve().qualifiedName) return null
        if (call.findAncestor(LambdaExpr::class.java).isPresent) return null
        if (call.scope.orElse(null)?.let { it !is ThisExpr || it.typeName.isPresent } == true) return null
        val helper = owner.getMethodsByName(target.name).singleOrNull() ?: return null
        if (!helper.isPrivate || helper.parameters.any { it.isVarArgs } ||
            runCatching { helper.resolve().qualifiedSignature }.getOrNull() != target.qualifiedSignature) return null
        val unit = owner.findCompilationUnit().orElse(null) ?: return null
        if (unit.findAll(MethodCallExpr::class.java).any { it !== call && it.nameAsString == target.name } ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == target.name } ||
            unit.findAll(StringLiteralExpr::class.java).any { it.asString() == target.name }) return null
        val parameter = helper.getParameter(levelIndex)
        if (runCatching { parameter.type.resolve().describe() }.getOrNull() != ACCESSOR) return null
        val level = parameter.nameAsString
        if (reassigned(helper, level) || helper.findAll(VariableDeclarator::class.java).any { it.nameAsString == level } ||
            helper.findAll(LambdaExpr::class.java).any { lambda -> lambda.parameters.any { it.nameAsString == level } }) return null
        val scheduled = mutableListOf<NameExpr>()
        for (use in helper.findAll(NameExpr::class.java).filter { it.nameAsString == level }) {
            if (use.findAncestor(LambdaExpr::class.java).isPresent) return null
            val invocation = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
            val method = runCatching { invocation.resolve() }.getOrNull() ?: return null
            if (invocation.scope.orElse(null) === use) {
                if (isTickAccess(method)) scheduled += use
                else if (method.declaringType().qualifiedName !in readerTypes) return null
            } else {
                val argumentIndex = invocation.arguments.indexOfFirst { it === use }
                if (argumentIndex < 0 || !acceptsReader(method, argumentIndex)) return null
            }
        }
        if (scheduled.isEmpty()) return null
        val names = helper.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var tickParam = "modporterShapeTicks"
        while (tickParam in names) tickParam += "_"
        return {
            call.arguments.add(levelIndex + 1, NameExpr(ticks))
            parameter.setType(StaticJavaParser.parseType(READER))
            helper.parameters.add(levelIndex + 1, Parameter(StaticJavaParser.parseType("net.minecraft.world.level.ScheduledTickAccess"), tickParam))
            scheduled.forEach { it.replace(NameExpr(tickParam)) }
        }
    }

    /** Follow a level through source-owned helpers whose arity identifies one overload. */
    private fun readingHelpers(target: ResolvedMethodDeclaration, index: Int, caller: ClassOrInterfaceDeclaration,
        visited: MutableSet<Pair<String, Int>>): List<ReaderParameter>? {
        val (unit, owner) = sourceTypes[target.declaringType().qualifiedName] ?: return null
        val methods = owner.getMethodsByName(target.name)
        if (methods.any { it.parameters.lastOrNull()?.isVarArgs == true }) return null
        val declaration = methods.singleOrNull { it.parameters.size == target.numberOfParams } ?: return null
        if (runCatching { declaration.resolve().qualifiedSignature }.getOrNull() != target.qualifiedSignature) return null
        if (!declaration.isStatic && (!declaration.isPrivate || caller !== owner)) return null
        if (declaration.isStatic && (declaration.annotations.isNotEmpty() || declaration.typeParameters.isNotEmpty() ||
                declaration.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
                parameterTypes(declaration)?.count { it == ACCESSOR } != 1 ||
                target.declaringType().allAncestors.any { ancestor ->
                    ancestor.typeDeclaration.orElseThrow().declaredMethods.any {
                        it.name == target.name && (it.numberOfParams == target.numberOfParams || it.hasVariadicParameter())
                    }
                })) return null
        val parameter = declaration.parameters.getOrNull(index)?.takeIf { !it.isVarArgs } ?: return null
        if (runCatching { parameter.type.resolve().describe() }.getOrNull() != ACCESSOR) return null
        val body = declaration.body.orElse(null) ?: return null
        val name = parameter.nameAsString
        if (reassigned(declaration, name) || body.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            body.findAll(LambdaExpr::class.java).any { lambda -> lambda.parameters.any { it.nameAsString == name } }) return null
        val key = target.qualifiedSignature to index
        if (!visited.add(key)) return null
        val parameters = mutableListOf(ReaderParameter(unit, declaration, parameter))
        try {
            for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
                when (val parent = use.parentNode.orElse(null)) {
                    is MethodCallExpr -> {
                        val callee = runCatching { parent.resolve() }.getOrNull() ?: return null
                        if (parent.scope.orElse(null) === use) {
                            if (callee.declaringType().qualifiedName !in readerTypes) return null
                        } else {
                            val position = parent.arguments.indexOfFirst { it === use }
                            if (position < 0) return null
                            if (!acceptsReader(callee, position)) {
                                parameters += readingHelpers(callee, position, owner, visited) ?: return null
                            }
                        }
                    }
                    is InstanceOfExpr -> Unit
                    is CastExpr -> if (runCatching { parent.type.resolve().erasure().describe() }.getOrNull() !in readerTypes) return null
                    else -> return null
                }
            }
        } finally {
            visited.remove(key)
        }
        return parameters
    }

    private fun widenReaderParameter(proof: ReaderParameter) {
        val (_, method, parameter) = proof
        if (method.isStatic) {
            val arguments = method.parameters.joinToString(", ") {
                if (it === parameter) "($READER) ${it.nameAsString}" else it.nameAsString
            }
            val result = if (method.type.isVoidType) "" else "return "
            val bridge = StaticJavaParser.parseMethodDeclaration(
                "${method.getDeclarationAsString(true, true, true)} { $result${method.nameAsString}($arguments); }"
            )
            (method.parentNode.orElseThrow() as ClassOrInterfaceDeclaration).addMember(bridge)
        }
        parameter.setType(StaticJavaParser.parseType(READER))
    }

    private fun isLegacyShapeCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "updateShape" || call.arguments.size !in setOf(5, 6)) return false
        val target = runCatching { call.resolve() }.getOrNull() ?: return false
        val parameters = (0 until target.numberOfParams).map { target.getParam(it).type.describe() }
        return parameters == listOf(STATE, DIRECTION, STATE, ACCESSOR, POS, POS) || parameters == listOf(DIRECTION, STATE, ACCESSOR, POS, POS)
    }

    /** Shape overrides forward their own context. An explicit world call uses the same context as NeighborUpdater. */
    private fun planLegacyShapeCalls(unit: CompilationUnit, planned: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java).filter(::isLegacyShapeCall)) {
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (method != null && method.nameAsString == "updateShape" && parameterTypes(method) == listOf(STATE, DIRECTION, STATE, ACCESSOR, POS, POS) &&
                call.findAncestor(LambdaExpr::class.java).isEmpty) continue
            val action = explicitShapeCall(call) ?: throw IllegalArgumentException("Shape update call needs the caller's tick access and random: $call")
            planned += action
        }
    }

    /** Explicit shape updates for which the source supplies the same level for reads and ticks. */
    private fun explicitShapeCall(call: MethodCallExpr): (() -> Unit)? {
        if (call.arguments.size == 6) return explicitContextShapeCall(call)
        if (call.arguments.size != 5 || !call.scope.isPresent) return null
        val bound = runCatching { call.resolve() }.getOrNull() ?: return null
        if (bound.isStatic || bound.declaringType().qualifiedName !in setOf(STATE, STATE_BASE)) return null
        val level = call.getArgument(2) as? NameExpr ?: return null
        val world = runCatching { level.resolve() }.getOrNull()
        val neighbour = call.getArgument(1) as? MethodCallExpr
        // This read has already dereferenced the same local before the old call received it as an argument.
        val local = world?.isField == false && neighbour != null && neighbour.nameAsString == "getBlockState" && neighbour.arguments.size == 1 &&
            (neighbour.scope.orElse(null) as? NameExpr)?.nameAsString == level.nameAsString &&
            runCatching { neighbour.resolve().returnType.describe() }.getOrNull() == STATE
        if (!local) {
            // A BlockEntity testing its previously read block state may supply its own level and the same state as neighbour.
            val state = call.scope.orElse(null) as? NameExpr ?: return null
            val suppliedNeighbour = call.getArgument(1) as? NameExpr ?: return null
            if (world?.isField != true ||
                world.asField().declaringType().qualifiedName != "$BE.BlockEntity" ||
                suppliedNeighbour.nameAsString != state.nameAsString) return null
        }
        val helper = shapeSupport()
        return {
            val state = call.scope.orElseThrow()
            call.removeScope()
            call.arguments.addFirst(state)
            call.setScope(StaticJavaParser.parseExpression(helper))
        }
    }

    /** Calls into the enclosing block's own override with the interaction context's world as scheduler. */
    private fun explicitContextShapeCall(call: MethodCallExpr): (() -> Unit)? {
        val target = runCatching { call.resolve() }.getOrNull() ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val enclosedByOtherType = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }.any { it is ClassOrInterfaceDeclaration || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
        if (method.isStatic || target.isStatic ||
            enclosedByOtherType ||
            call.scope.orElse(null).let { it != null && (it !is ThisExpr || it.typeName.isPresent) } ||
            owner.fullyQualifiedName.orElse(null) != target.declaringType().qualifiedName ||
            owner.resolve().allAncestors.none { it.qualifiedName == BEHAVIOUR }) return null
        val neighbour = call.getArgument(2) as? MethodCallExpr
        val neighbourIsGetState = neighbour != null && neighbour.nameAsString == "getBlockState" && neighbour.arguments.size == 1 &&
            runCatching { neighbour.resolve().returnType.describe() }.getOrNull() == STATE
        val contextCall = call.getArgument(3) as? MethodCallExpr
        if (contextCall != null && neighbour != null && neighbourIsGetState) {
            val context = contextCall.scope.orElse(null) as? NameExpr ?: return null
            val parameter = method.parameters.singleOrNull { it.nameAsString == context.nameAsString } ?: return null
            if (parameter.type.resolve().describe() !in setOf("net.minecraft.world.item.context.UseOnContext",
                    "net.minecraft.world.item.context.BlockPlaceContext")) return null
            fun contextLevel(expression: Expression?): Boolean {
                val getter = expression as? MethodCallExpr ?: return false
                if (getter.nameAsString != "getLevel" || getter.arguments.isNotEmpty() ||
                    (getter.scope.orElse(null) as? NameExpr)?.nameAsString != context.nameAsString) return false
                return runCatching {
                    getter.resolve().declaringType().qualifiedName == "net.minecraft.world.item.context.UseOnContext"
                }.getOrDefault(false)
            }
            if (!contextLevel(call.getArgument(3)) || !contextLevel(neighbour.scope.orElse(null))) return null
        } else {
            val levelName = call.getArgument(3) as? NameExpr ?: return null
            val resolvedLevel = runCatching { levelName.resolve() }.getOrNull() ?: return null
            if (resolvedLevel.isField) return null
            val levelType = runCatching { resolvedLevel.type.asReferenceType() }.getOrNull() ?: return null
            val isLiveLevel = levelType.qualifiedName == LEVEL ||
                runCatching { levelType.allAncestors.any { it.qualifiedName == LEVEL } }.getOrDefault(false)
            if (!isLiveLevel) return null
            val reassigned = method.findAll(AssignExpr::class.java).any {
                (it.target as? NameExpr)?.nameAsString == levelName.nameAsString
            }
            if (reassigned) return null
            val arg2Type = runCatching { call.getArgument(2).calculateResolvedType().describe() }.getOrNull()
            if (arg2Type != STATE) return null
        }
        val helper = shapeSupport()
        return {
            // An unbound helper would dispatch through state.getBlock(), whereas this call dispatches on this block.
            call.arguments.addFirst(StaticJavaParser.parseExpression<Expression>("this::updateShape"))
            call.setScope(StaticJavaParser.parseExpression(helper))
        }
    }

    companion object {
        private const val STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val STATE_BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val POS = "net.minecraft.core.BlockPos"
        private const val DIRECTION = "net.minecraft.core.Direction"
        private const val ACCESSOR = "net.minecraft.world.level.LevelAccessor"
        private const val READER = "net.minecraft.world.level.LevelReader"
        private const val BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
        private const val ENTITY_BLOCK = "net.minecraft.world.level.block.EntityBlock"
        private const val VANILLA_REMOVAL = "modporterVanillaOnRemove"

        /**
         * A vanilla ancestor's 1.21.1 onRemove body written against 26.1.2 (`@SUPER@` is its BlockBehaviour super removal),
         * the evidence of each line and the getters that stand in for its private field reads.
         */
        internal data class VanillaRemoval(val owner: String, val body: String, val evidence: String, val target: String,
            val getters: List<String> = emptyList())

        private const val BE = "net.minecraft.world.level.block.entity"

        /**
         * Transports proven line by line against minecraft-patched 1.21.1 (NeoForge 21.1) and 26.1.2.126 sources. Every
         * platform call is the 26.1.2 method that vanilla 26.1.2 itself makes for the same effect: Containers#dropContents
         * and #dropItemStack, AbstractFurnaceBlockEntity#getRecipesToAwardAndPopExperience, Level#getBlockEntity,
         * Level#updateNeighbourForOutputSignal and the two-argument Level#updateNeighborsAt (NeoForge neighbour-notify event
         * included) keep their 1.21.1 statements; DiodeBlock#updateNeighborsInFront keeps them with the 26.1.2 neighbour
         * orientation (null outside the redstone experiment); RailShape#isAscending is #isSlope; LecternBlock's private
         * popBook is inlined; BaseRailBlock's private isStraight field is read through isStraight().
         */
        private val VANILLA_REMOVALS = listOf(
            // The button's notifier is private. Keep both notifications at the old
            // removal point, and qualify the static direction lookup to avoid shadowing.
            VanillaRemoval("net.minecraft.world.level.block.ButtonBlock", """
                if (movedByPiston || state.is(newState.getBlock())) return;
                if (state.getValue(net.minecraft.world.level.block.ButtonBlock.POWERED)) {
                    level.updateNeighborsAt(pos, this);
                    net.minecraft.core.Direction support =
                        net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock.getConnectedDirection(state).getOpposite();
                    level.updateNeighborsAt(pos.relative(support), this);
                }
                @SUPER@
            """.trimIndent(), "1.21.1 ButtonBlock.java:147-155,224-227",
                "26.1.2 ButtonBlock#affectNeighborsAfterRemoval and private updateNeighbours"),
            // Pressure plates have virtual strength and notification hooks. Dispatch
            // both through the project instance, including custom plate subclasses.
            VanillaRemoval("net.minecraft.world.level.block.BasePressurePlateBlock", """
                if (movedByPiston || state.is(newState.getBlock())) return;
                if (this.getSignalForState(state) > 0) this.updateNeighbours(level, pos);
                @SUPER@
            """.trimIndent(), "1.21.1 BasePressurePlateBlock.java:113-121,126-129",
                "26.1.2 BasePressurePlateBlock#affectNeighborsAfterRemoval, getSignalForState and updateNeighbours"),
            VanillaRemoval("net.minecraft.world.level.block.DiodeBlock", """
                if (!movedByPiston && !state.is(newState.getBlock())) {
                    @SUPER@
                    this.updateNeighborsInFront(level, pos, state);
                }
            """.trimIndent(), "1.21.1 DiodeBlock.java:166-171, updateNeighborsInFront :173-180; 26.1.2 :175-183",
                "26.1.2 DiodeBlock.java:168-173"),
            VanillaRemoval("net.minecraft.world.level.block.BaseRailBlock", """
                if (!movedByPiston) {
                    @SUPER@
                    if (this.getRailDirection(state, level, pos, (net.minecraft.world.entity.vehicle.minecart.AbstractMinecart) null).isSlope()) {
                        level.updateNeighborsAt(pos.above(), this);
                    }
                    if (this.isStraight()) {
                        level.updateNeighborsAt(pos, this);
                        level.updateNeighborsAt(pos.below(), this);
                    }
                }
            """.trimIndent(), "1.21.1 BaseRailBlock.java:122-134; isStraight() :45-47, final field :27; 26.1.2 :49-51, :31",
                "26.1.2 BaseRailBlock.java:123-135", getters = listOf("isStraight")),
            VanillaRemoval("net.minecraft.world.level.block.LecternBlock", """
                if (!state.is(newState.getBlock())) {
                    if (state.getValue(net.minecraft.world.level.block.LecternBlock.HAS_BOOK)) {
                        $BE.BlockEntity blockEntity = level.getBlockEntity(pos);
                        if (blockEntity instanceof $BE.LecternBlockEntity) {
                            $BE.LecternBlockEntity lectern = ($BE.LecternBlockEntity) blockEntity;
                            net.minecraft.core.Direction direction = state.getValue(net.minecraft.world.level.block.LecternBlock.FACING);
                            net.minecraft.world.item.ItemStack book = lectern.getBook().copy();
                            float xOffset = 0.25F * (float) direction.getStepX();
                            float zOffset = 0.25F * (float) direction.getStepZ();
                            net.minecraft.world.entity.item.ItemEntity entity = new net.minecraft.world.entity.item.ItemEntity(
                                level, (double) pos.getX() + 0.5 + (double) xOffset, (double) (pos.getY() + 1), (double) pos.getZ() + 0.5 + (double) zOffset, book);
                            entity.setDefaultPickUpDelay();
                            level.addFreshEntity(entity);
                            lectern.clearContent();
                        }
                    }
                    @SUPER@
                    if (state.getValue(net.minecraft.world.level.block.LecternBlock.POWERED)) {
                        level.updateNeighborsAt(pos.below(), this);
                    }
                }
            """.trimIndent(), "1.21.1 LecternBlock.java:210-221, popBook :223-236",
                "26.1.2 LecternBlock.java:174-179 and LecternBlockEntity#preRemoveSideEffects :234-245"),
            VanillaRemoval("net.minecraft.world.level.block.AbstractFurnaceBlock", """
                if (!state.is(newState.getBlock())) {
                    $BE.BlockEntity blockEntity = level.getBlockEntity(pos);
                    if (blockEntity instanceof $BE.AbstractFurnaceBlockEntity) {
                        if (level instanceof net.minecraft.server.level.ServerLevel) {
                            net.minecraft.world.Containers.dropContents(level, pos, ($BE.AbstractFurnaceBlockEntity) blockEntity);
                            (($BE.AbstractFurnaceBlockEntity) blockEntity).getRecipesToAwardAndPopExperience(
                                (net.minecraft.server.level.ServerLevel) level, net.minecraft.world.phys.Vec3.atCenterOf(pos));
                        }
                        @SUPER@
                        level.updateNeighbourForOutputSignal(pos, this);
                    } else {
                        @SUPER@
                    }
                }
            """.trimIndent(), "1.21.1 AbstractFurnaceBlock.java:57-72",
                "26.1.2 AbstractFurnaceBlock.java:54-57 and AbstractFurnaceBlockEntity#preRemoveSideEffects :424-430"),
            VanillaRemoval("net.minecraft.world.level.block.ChestBlock", """
                if (!state.is(newState.getBlock())) {
                    $BE.BlockEntity blockEntity = level.getBlockEntity(pos);
                    if (blockEntity instanceof net.minecraft.world.Container) {
                        net.minecraft.world.Containers.dropContents(level, pos, (net.minecraft.world.Container) blockEntity);
                        level.updateNeighbourForOutputSignal(pos, state.getBlock());
                    }
                }
                @SUPER@
            """.trimIndent(), "1.21.1 ChestBlock.java:228-231, Containers#dropContentsOnDestroy :51-58",
                "26.1.2 ChestBlock.java:254-257 and BlockEntity#preRemoveSideEffects :264-268"),
            VanillaRemoval("net.minecraft.world.level.block.HopperBlock", """
                if (!state.is(newState.getBlock())) {
                    $BE.BlockEntity blockEntity = level.getBlockEntity(pos);
                    if (blockEntity instanceof net.minecraft.world.Container) {
                        net.minecraft.world.Containers.dropContents(level, pos, (net.minecraft.world.Container) blockEntity);
                        level.updateNeighbourForOutputSignal(pos, state.getBlock());
                    }
                }
                @SUPER@
            """.trimIndent(), "1.21.1 HopperBlock.java:153-156, Containers#dropContentsOnDestroy :51-58",
                "26.1.2 HopperBlock.java:128-130 and BlockEntity#preRemoveSideEffects"),
            VanillaRemoval("net.minecraft.world.level.block.LeverBlock", """
                if (movedByPiston || state.is(newState.getBlock())) return;
                if (state.getValue(net.minecraft.world.level.block.LeverBlock.POWERED)) {
                    level.updateNeighborsAt(pos, this);
                    net.minecraft.core.Direction support =
                        net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock.getConnectedDirection(state).getOpposite();
                    level.updateNeighborsAt(pos.relative(support), this);
                }
                @SUPER@
            """.trimIndent(), "1.21.1 LeverBlock.java:149-157,194-197",
                "26.1.2 LeverBlock.java:115-119,136-143"),
        ).associateBy { it.owner }

        /** sha256 of net/minecraft/world/level/chunk/LevelChunk.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LEVEL_CHUNK_SHA256 = "045d64d5626213716ae83f0e8c2ef11f3832e9b4a9388b91025151540c8b8127"
        /**
         * The 30 26.1.2 blocks that override BlockBehaviour#affectNeighborsAfterRemoval (minecraft-patched-26.1.2.126-sources,
         * net/minecraft/world/level/block); the 1.21.1 blocks with their own onRemove are rejected by the 1.21.1 classpath itself.
         */
        private val NEIGHBOUR_REMOVAL_OVERRIDES = setOf(
            "AbstractCauldronBlock", "AbstractFurnaceBlock", "BarrelBlock", "BasePressurePlateBlock", "BaseRailBlock", "BrewingStandBlock",
            "ButtonBlock", "ChestBlock", "ChiseledBookShelfBlock", "ComposterBlock", "CopperGolemStatueBlock", "CrafterBlock",
            "CreakingHeartBlock", "DecoratedPotBlock", "DiodeBlock", "DispenserBlock", "HopperBlock", "JukeboxBlock", "LecternBlock",
            "LeverBlock", "LightningRodBlock", "ObserverBlock", "RedStoneWireBlock", "RedstoneTorchBlock", "SculkSensorBlock",
            "ShelfBlock", "ShulkerBoxBlock", "TripWireBlock", "TripWireHookBlock").map { "net.minecraft.world.level.block.$it" }.toSet() +
            "net.minecraft.world.level.block.piston.PistonHeadBlock"
    }
}
