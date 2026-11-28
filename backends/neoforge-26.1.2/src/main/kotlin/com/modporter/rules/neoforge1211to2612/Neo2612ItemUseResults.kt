package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The 1.21.1 InteractionResultHolder object of a converted item use that does not succeed.
 *
 * 1.21.1 ServerPlayerGameMode#useItem (313-333) and MultiPlayerGameMode#useItem (387-394) consume ItemStack#use
 * (ItemStack.java:390-392, `this.getItem().use(...)`); both take the holder's object and continue with it.
 * 26.1.2 ServerPlayerGameMode#useItem (336-341) and MultiPlayerGameMode#useItem (427-432, the `lambda$useItem$0` body)
 * take `success.heldItemTransformedTo()` for a Success and otherwise read `player.getItemInHand(hand)`, right after
 * ItemStack#use (396-406) returned the non-Success result unchanged. From that stack on, every step is the 1.21.1 step on
 * the holder object: the identity, count, use-duration and damage comparison, the Fail-with-use-duration return
 * (`result instanceof Fail` for `getResult() == FAIL`), setItemInHand of a replaced stack, the empty-stack clear and
 * the inventory resync on the server; the replaced-stack setItemInHand and onPlayerDestroyItem on the client.
 *
 * The generated LegacyItemUseResults keeps that object. Each `ItemStack#use` call made by one of the two game modes for
 * a player and hand opens a frame (generated mixins LegacyItemUseServerMixin and LegacyItemUseClientMixin, MixinExtras
 * WrapOperation); a converted `fail(object)`/`pass(object)` return records its object in the open frame
 * (`held(FAIL|PASS, object)`), a return of an item use the port did not convert (Item#use, a platform or another mod's
 * override reached through `super.use`) clears it (`cleared(result)`), and a converted super use or holder producer
 * returned as is keeps the record of its own return. Every non-Success return of a converted use thus ends with its
 * own record, so nested uses resolve to the outermost return. After the call, the record is taken only when the stack's
 * item dispatches `use` to a class whose converted use may not succeed and the result is not a Success, and the game
 * mode's non-Success hand read returns it exactly once for that invocation (MixinExtras @Share). Otherwise the hand read
 * is untouched.
 *
 * The dispatch check reads a port-time table: the binary names of the named project classes whose converted use may not
 * succeed, and of the named project classes below them (every use they declare was converted, so the check passes over
 * them without reflection). An anonymous or local class has no binary name in the source (javac numbers it), so it adds
 * itself to the table from a static initializer, which runs before any of its items exists. Only another mod's subclass
 * of a project class is read by reflection (report note).
 *
 * Project code that consumes the holder of an `Item#use`/`ItemStack#use` call itself (Create's DeployerHandler copies the
 * game mode) reads it through the generated `LegacyItemUseResults.use(receiver, level, player, hand)`, which opens the
 * same frame around the call and returns a 1.21.1-shaped holder: the record of a converted non-success return, otherwise
 * the stack the 26.1.2 game modes take for that result ([Neo2612ItemContracts.plan]).
 */
internal class Neo2612ItemUseResults(private val project: Path, private val mixins: Neo2612GeneratedMixins,
    private val projectTypes: Set<String>, private val units: List<CompilationUnit> = emptyList()) {
    private var used = false
    private var retainedHolderUsed = false
    private var legacyEquipmentSwap = false
    private val notes = linkedSetOf<ReportNote>()
    /** Binary names of the named project classes whose converted use may not succeed (the generated table). */
    private val convertedNames = sortedSetOf<String>()
    /** Qualified names (as the solver names them) of every project class whose converted use may not succeed. */
    private val convertedTypes = mutableSetOf<String>()
    /** Anonymous and local classes that register themselves as converted. */
    private val convertedLocals: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())

    val helper: String get() = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.world.LegacyItemUseResults"

    /** Whether [type] (a qualified name) is a project class, whose item use this port converts. */
    fun projectType(type: String): Boolean = type in projectTypes

    fun retainHolder(): String {
        retainedHolderUsed = true
        return "$helper.Holder"
    }

    /**
     * Every named project class with a superclass: its binary name and the qualified names of all its ancestors. Read
     * once, when the first converted class is registered: during planning, before any contract edits a declaration.
     */
    private val named: Map<String, List<String>> by lazy {
        val found = sortedMapOf<String, List<String>>()
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || type.extendedTypes.isEmpty()) continue
            val binary = binaryName(type) ?: continue
            val ancestors = runCatching { type.resolve().allAncestors.map { it.qualifiedName } }.getOrNull() ?: continue
            found[binary] = ancestors
        }
        found
    }

    /** Registers the helper and the two game-mode mixins for this project and returns the helper's qualified name. */
    fun use(): String {
        if (!used) {
            used = true
            notes += ReportNote("Item use results", "Non-success item use returns record their 1.21.1 holder object in the generated " +
                "LegacyItemUseResults; LegacyItemUseServerMixin (ServerPlayerGameMode#useItem) and LegacyItemUseClientMixin " +
                "(MultiPlayerGameMode#useItem) return it from the non-Success hand read of that same call, where 1.21.1 took the holder object")
            notes += ReportNote("Item use results (other mods)", "LegacyItemUseResults takes a recorded holder object only for items whose " +
                "class dispatches use to a converted project use; it reads the project's classes from a port-time table and another " +
                "mod's subclass of a project item class by reflection (Class#getDeclaredMethod). A subclass that overrides use, or whose " +
                "declared methods cannot be linked on that side (a client-only type on a dedicated server), keeps the 26.1.2 hand read")
        }
        mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyItemUseServerMixin", template("LegacyItemUseServerMixin"),
            "net.minecraft.server.level.ServerPlayerGameMode", "net/minecraft/server/level/ServerPlayerGameMode.java", SERVER_SHA256,
            Neo2612GeneratedMixins.Side.COMMON, family = "item use results"))
        mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyItemUseClientMixin", template("LegacyItemUseClientMixin"),
            "net.minecraft.client.multiplayer.MultiPlayerGameMode", "net/minecraft/client/multiplayer/MultiPlayerGameMode.java", CLIENT_SHA256,
            Neo2612GeneratedMixins.Side.CLIENT, family = "item use results"))
        return helper
    }

    /**
     * Registers [owner], the class body declaring a converted use that may not succeed. A named class enters the generated
     * table; an anonymous or local class gets the returned action, a static initializer that registers it when the class
     * is initialized. Null when [owner] is no class body that can be registered.
     */
    fun converted(owner: Node?): Registration? {
        val helper = use()
        // The table of named classes is read now, while every declaration is still the source's.
        check(named.keys.all { it.isNotEmpty() })
        return when (owner) {
            is ClassOrInterfaceDeclaration -> {
                runCatching { owner.resolve().qualifiedName }.getOrNull()?.let { convertedTypes += it }
                val binary = binaryName(owner)
                if (binary != null) { convertedNames += binary; Registration(null) }
                else { convertedLocals += owner; Registration { owner.addMember(initializer("$helper.converted")) } }
            }
            is ObjectCreationExpr -> {
                convertedLocals += owner
                Registration { owner.anonymousClassBody.orElseThrow().add(initializer("$helper.converted")) }
            }
            else -> null
        }
    }

    /** The source edit a converted class needs to enter the table, if any. */
    class Registration(val action: (() -> Unit)?)

    /**
     * Anonymous and local item classes of [unit]: each one below a class whose converted use may not succeed registers
     * itself as ported from a static initializer, so the dispatch check passes over it without reflection. Its ancestors
     * are read now, before any contract edits it; whether one of them is such a class is known once every unit is planned,
     * when the actions run.
     */
    fun portedLocals(unit: CompilationUnit): List<() -> Unit> {
        val candidates = unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }
            .map { it as Node to runCatching { it.type.resolve().asReferenceType() }.getOrNull() } +
            unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface && it.extendedTypes.isNonEmpty && binaryName(it) == null }
                .map { it as Node to runCatching { it.extendedTypes.first().resolve().asReferenceType() }.getOrNull() }
        val actions = mutableListOf<() -> Unit>()
        for ((node, parent) in candidates) {
            parent ?: continue
            val ancestors = listOf(parent.qualifiedName) + (runCatching { parent.allAncestors.map { it.qualifiedName } }.getOrNull() ?: continue)
            if (ITEM !in ancestors) continue
            actions += {
                if (node !in convertedLocals && ancestors.any { it in convertedTypes }) {
                    val registration = initializer("$helper.ported")
                    when (node) {
                        is ObjectCreationExpr -> node.anonymousClassBody.orElseThrow().add(registration)
                        is ClassOrInterfaceDeclaration -> node.addMember(registration)
                    }
                }
            }
        }
        return actions
    }

    /** A consumer read of an item use's holder at [call] in [unit], through the generated `use` helper. */
    fun consumer(unit: CompilationUnit, call: Node): String {
        val file = unit.storage.map { runCatching { project.relativize(it.path) }.getOrDefault(it.path).toString().replace('\\', '/') }.orElseGet {
            call.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")
        }
        val site = "$file:${call.begin.map { it.line }.orElse(0)}"
        notes += ReportNote("Item use results", "$site reads the holder of an item use through LegacyItemUseResults.use: a converted " +
            "project use's recorded 1.21.1 object; for any other item's use 26.1.2 returns no holder object, and the helper takes the stack " +
            "the 26.1.2 game modes take (heldItemTransformedTo of a Success, else the hand read right after the use), as vanilla 26.1.2 does")
        return use()
    }

    fun notes(): List<ReportNote> = notes.toList()

    fun equipmentSwap(): String {
        if (!legacyEquipmentSwap) {
            for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "swapWithEquipmentSlot" || method.isStatic || method.parameters.size != 4) continue
                val resolved = method.resolve()
                require(resolved.declaringType().allAncestors.none { it.qualifiedName == "net.minecraft.world.item.Equipable" } ||
                    (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } != Neo2612ItemContracts.EQUIPMENT_SWAP_ARGUMENTS) {
                    "Legacy equipment swap cannot bypass a project override: ${resolved.qualifiedSignature}"
                }
            }
            legacyEquipmentSwap = true
            notes += ReportNote("Item use results", "Explicit Equipable#swapWithEquipmentSlot calls transport the 1.21.1 full-stack swap, " +
                "source stat item, count-sensitive comparison, and sided result through LegacyEquipmentSwap.")
        }
        return helper.substringBeforeLast('.') + ".LegacyEquipmentSwap"
    }

    fun generated(): Map<Path, String> {
        if (!used && !retainedHolderUsed) return emptyMap()
        val qualified = helper
        val ported = if (convertedTypes.isEmpty()) emptySet() else
            named.filter { (binary, ancestors) -> binary !in convertedNames && ancestors.any { it in convertedTypes } }.keys
        val namespace = qualified.substringBeforeLast('.')
        return buildMap {
            put(project.resolve("src/main/java/${qualified.replace('.', '/')}.java"),
                template("LegacyItemUseResults").replace("@PACKAGE@", namespace)
                    .replace("@CONVERTED@", table(convertedNames)).replace("@PORTED@", table(ported)))
            if (legacyEquipmentSwap) {
                put(project.resolve("src/main/java/${namespace.replace('.', '/')}/LegacyEquipmentSwap.java"),
                    template("LegacyEquipmentSwap").replace("@PACKAGE@", namespace))
            }
        }
    }

    private fun table(names: Collection<String>): String = names.sorted().joinToString(", ") { "\"$it\"" }

    private fun initializer(method: String) = InitializerDeclaration(true,
        BlockStmt(NodeList(StaticJavaParser.parseStatement("$method(java.lang.invoke.MethodHandles.lookup().lookupClass());"))))

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing $name template"
    }.bufferedReader().use { it.readText() }.replace("@RESULTS@", helper)

    companion object {
        private const val ITEM = "net.minecraft.world.item.Item"
        // minecraft-patched-26.1.2.126-sources.jar net/minecraft/server/level/ServerPlayerGameMode.java
        private const val SERVER_SHA256 = "18ae647e4b61f474cefafa470390150cdac275f2b8826dbf127055896dcab579"
        // minecraft-patched-26.1.2.126-sources.jar net/minecraft/client/multiplayer/MultiPlayerGameMode.java
        private const val CLIENT_SHA256 = "012e0c6368940bb52ccd2d2170c1c707bb3b41819a5f6a3f77fc00cdc2cb7abf"

        /**
         * The binary name of a top-level or member class (`package.Outer$Inner`); null for a local or anonymous class or a
         * member of one, which javac names with a number.
         */
        fun binaryName(type: TypeDeclaration<*>): String? {
            val names = mutableListOf(type.nameAsString)
            var parent: Node? = type.parentNode.orElse(null)
            while (parent is TypeDeclaration<*>) {
                names.add(0, parent.nameAsString)
                parent = parent.parentNode.orElse(null)
            }
            val unit = parent as? CompilationUnit ?: return null
            return unit.packageDeclaration.map { it.nameAsString + "." }.orElse("") + names.joinToString("$")
        }
    }
}
