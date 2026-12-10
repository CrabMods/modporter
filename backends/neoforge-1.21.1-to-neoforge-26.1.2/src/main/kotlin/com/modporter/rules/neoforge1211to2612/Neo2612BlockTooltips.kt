package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Block tooltips (1.21.1 Block#appendHoverText) through a generated Item mixin.
 *
 * 1.21.1 (NeoForm sourcesAndCompiledWithNeoForge output jar of NeoForge 21.1.230, sha256
 * 30e50e8cc4969b9c7a2033b1cfef683035c6d7c6d9450d5c93dff1b61eeca7c6): Block#appendHoverText(ItemStack,
 * Item.TooltipContext, List<Component>, TooltipFlag) (Block.java:494) is empty. Its only callers are BlockItem#appendHoverText
 * (BlockItem.java:191-194: Item's, then `getBlock().appendHoverText(...)`) and AirItem#appendHoverText (AirItem.java:21-24,
 * the same through its own block field); a class-file scan of that jar and neoforge-21.1.230-universal.jar finds no other
 * invocation. BannerItem#appendHoverText (BannerItem.java:35-37) is the only BlockItem subclass override and calls no
 * super, so banners never forwarded. Vanilla blocks overriding it: DecoratedPotBlock, ShulkerBoxBlock, SpawnerBlock,
 * TrialSpawnerBlock (each calling the empty BaseEntityBlock/Block one first).
 *
 * 26.1.2 (minecraft-patched-26.1.2.126.jar, sha256 96d5f1a8b046e1ae80d59ee6e5c2b63c267e10e12e4517d09a49d94c5baceddd): Block and BlockItem declare no appendHoverText; Item
 * declares the single, empty `appendHoverText(ItemStack, Item.TooltipContext, TooltipDisplay, Consumer<Component>,
 * TooltipFlag)` (Item.java:342, sha256 [ITEM_SHA256]); no BlockItem subclass, and no block, declares any HoverText method
 * (class-file scan with neoforge-26.1.2.126-universal.jar); AirItem keeps no block (AirItem.java).
 *
 * The transport: every project block override becomes `modporterAppendHoverText(ItemStack, TooltipContext, TooltipDisplay,
 * Consumer<Component>, TooltipFlag)` (the append-only list as a consumer, [Neo2612ItemContracts.tooltipOutput]), declared by
 * the generated per-mod interface `LegacyBlockTooltip` (default: the empty 1.21.1 Block body) that the project root block
 * implements. The generated mixin runs at the TAIL of Item#appendHoverText: for `this` a BlockItem but not a BannerItem whose
 * block implements the interface it calls the block's method with the same arguments. Item's 26.1.2 body is empty, so the
 * block lines follow exactly what the 1.21.1 BlockItem appended first (nothing), and an overriding project BlockItem that
 * calls super still sees the block lines before its own, as in 1.21.1.
 *
 * Super calls in an override: one reaching the empty 1.21.1 Block method is dropped; one reaching a project superclass
 * override follows the rename. A block under a non-project ancestor declaring its own appendHoverText (the four vanilla
 * blocks above, or a library block) fails closed: 26.1.2 moved those vanilla lines to item component tooltips, which an
 * override can neither call nor suppress. A project `AirItem` fails closed too (26.1.2 AirItem has no block).
 */
internal class Neo2612BlockTooltips(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins, private val appenders: Neo2612TooltipAppenders) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    /** Interface additions, applied after every other family's edits of the unit (see [lateActions]). */
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val failures = IdentityHashMap<CompilationUnit, String>()
    /** Super calls a transported override drops or renames; any other Block#appendHoverText call fails closed. */
    private val transportedSupers = IdentityHashMap<MethodCallExpr, Unit>()
    private var used = false
    private val contract by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.block.LegacyBlockTooltip" }

    private data class ProjectBlock(val unit: CompilationUnit, val declaration: ClassOrInterfaceDeclaration, val name: String,
        val ancestors: List<String>, val parent: String?)

    init {
        val sourceTypes = linkedMapOf<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>()
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            runCatching { type.resolve().qualifiedName }.getOrNull()?.let { sourceTypes[it] = unit to type }
        }
        val blocks = linkedMapOf<String, ProjectBlock>()
        for ((name, source) in sourceTypes) {
            val (unit, declaration) = source
            if (declaration.isInterface) continue
            val ancestors = runCatching { declaration.resolve().allAncestors.map { it.qualifiedName } }.getOrNull() ?: continue
            if (BLOCK !in ancestors) continue
            val parent = declaration.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
            blocks[name] = ProjectBlock(unit, declaration, name, ancestors, parent?.takeIf { it in sourceTypes })
        }
        fun overrides(block: ProjectBlock) = block.declaration.methods.filter(::tooltipOverride)
        val children = blocks.values.groupBy { it.parent }
        fun subtree(block: ProjectBlock): List<ProjectBlock> = listOf(block) + children[block.name].orEmpty().flatMap(::subtree)
        for (root in blocks.values.filter { it.parent == null }) {
            val members = subtree(root)
            if (members.none { overrides(it).isNotEmpty() }) continue
            try {
                // Below Block, whose 1.21.1 body is empty, no non-project ancestor may declare its own tooltip lines.
                root.ancestors.filter { it !in sourceTypes && it != BLOCK }.firstOrNull { ancestor ->
                    runCatching { types.solveType(ancestor) }.getOrNull()?.declaredMethods
                        ?.any { it.name == "appendHoverText" && it.numberOfParams == 4 && !it.isStatic } == true
                }?.let {
                    throw IllegalArgumentException("Project block ${root.declaration.nameAsString} extends $it, whose 1.21.1 appendHoverText " +
                        "lines 26.1.2 moved to item component tooltips; its tooltip override has no exact 26.1.2 transport")
                }
                used = true
                late.getOrPut(root.unit) { mutableListOf() } += {
                    if (root.declaration.implementedTypes.none { it.toString() == contract }) root.declaration.addImplementedType(contract)
                }
                for (member in members) for (method in overrides(member)) transport(member, method, sourceTypes.keys)
            } catch (failure: Exception) {
                failures.putIfAbsent(root.unit, failure.message ?: failure.toString())
            }
        }
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            if (body.none { it is MethodDeclaration && tooltipOverride(it) }) continue
            val type = runCatching { creation.type.resolve().asReferenceType() }.getOrNull()
            if (type != null && type.qualifiedName != BLOCK && type.allAncestors.none { it.qualifiedName == BLOCK }) continue
            failures.putIfAbsent(unit, "Anonymous block ${creation.type} overrides appendHoverText, which has no generated tooltip interface to implement: $creation")
        }
        if (used) for (unit in units) {
            val air = unit.findAll(ObjectCreationExpr::class.java).firstOrNull { creation ->
                runCatching { creation.type.resolve().asReferenceType() }.getOrNull()
                    ?.let { it.qualifiedName == AIR_ITEM || it.allAncestors.any { ancestor -> ancestor.qualifiedName == AIR_ITEM } } == true
            } ?: continue
            failures.putIfAbsent(unit, "AirItem forwarded its block's 1.21.1 tooltip (AirItem.java:21-24); 26.1.2 AirItem keeps no block: $air")
        }
        if (used && failures.isEmpty()) {
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockTooltipMixin.java.template"))
                .bufferedReader().use { it.readText() }.replace("@TOOLTIP@", contract)
            mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyBlockTooltipMixin", template, ITEM,
                "net/minecraft/world/item/Item.java", ITEM_SHA256, family = "block tooltip"))
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "appendHoverText" || call.arguments.size != 4 || transportedSupers.containsKey(call)) continue
            // An unresolved call cannot bind to a 26.1.2 Block method either: compilation rejects it.
            val owner = runCatching { call.resolve().declaringType() }.getOrNull() ?: continue
            if (owner.qualifiedName != BLOCK && owner.allAncestors.none { it.qualifiedName == BLOCK }) continue
            throw IllegalArgumentException("Block tooltip call has no 26.1.2 target: 26.1.2 removed Block#appendHoverText: $call")
        }
        return actions[unit].orEmpty()
    }

    /**
     * The generated interface goes onto the root's implements clause last: the lexical printer (JavaParser 3.28.2) loses the
     * clause's whitespace when a member annotation of the same class (an `@Override` or `@OnlyIn`) is removed after the
     * first implemented type was added to a class without one.
     */
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = if (failures.isEmpty()) late[unit].orEmpty() else emptyList()

    fun generated(): Map<Path, String> {
        if (!used || failures.isNotEmpty()) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockTooltip.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", contract.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${contract.replace('.', '/')}.java") to source)
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    private fun tooltipOverride(method: MethodDeclaration) = method.nameAsString == "appendHoverText" && method.parameters.size == 4 &&
        !method.isStatic && method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() } == Neo2612ItemContracts.TOOLTIP

    /**
     * The override keeps its body as the public `modporterAppendHoverText`; its `@Override` goes (it now implements the
     * generated interface method, not a Block method).
     */
    private fun transport(block: ProjectBlock, method: MethodDeclaration, projectTypes: Set<String>) {
        require(method.isPublic) { "Block tooltip override ${block.declaration.nameAsString}#appendHoverText is not public" }
        require(block.declaration.methods.none { it.nameAsString == RENAMED }) {
            "Block ${block.declaration.nameAsString} already declares $RENAMED"
        }
        val planned = Neo2612ItemContracts.tooltipOutput(method, types, appenders) { call, display ->
            val target = call.resolve().declaringType().qualifiedName
            transportedSupers[call] = Unit
            when {
                // 1.21.1 Block#appendHoverText (Block.java:494) is empty.
                target == BLOCK -> {
                    val statement = call.parentNode.orElse(null) as? ExpressionStmt
                        ?: throw IllegalArgumentException("Block tooltip super call is not a statement: $call")
                    listOf { check(statement.remove()) { "Cannot drop the empty Block tooltip super call: $call" } }
                }
                target in projectTypes -> listOf {
                    call.setName(RENAMED)
                    call.arguments.add(2, NameExpr(display))
                }
                else -> throw IllegalArgumentException("Block tooltip super call reaches $target, whose 1.21.1 tooltip lines have no 26.1.2 block method: $call")
            }
        }
        planned.forEach { add(block.unit, it) }
        add(block.unit) {
            method.setName(RENAMED)
            method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
        }
    }

    companion object {
        const val RENAMED = "modporterAppendHoverText"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val AIR_ITEM = "net.minecraft.world.item.AirItem"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/world/item/Item.java. */
        private const val ITEM_SHA256 = "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885"
        /** 1.21.1 Block#appendHoverText: empty (Block.java:494), the inherited target of a stripped client-only block override. */
        fun emptyLegacyTarget(owner: String, name: String, parameters: Int) = owner == BLOCK && name == "appendHoverText" && parameters == 4
    }
}
