package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Dimension travel (lead decision 3). 1.21.1 changed an entity's dimension through the virtual
 * `Entity#changeDimension(DimensionTransition)` (Entity.java:2575; ServerPlayer.java:866; wrapped with identical code by
 * FallingBlockEntity, ItemEntity, PrimedTnt and AbstractVillager), called by `Entity#handlePortal` (:2188), by itself for
 * passengers (:2584), by `ServerPlayer#teleportTo` and by ender pearls. 26.1.2 renamed the record to `TeleportTransition`
 * (`pos`/`speed`/`postDimensionTransition` became `position`/`deltaMovement`/`postTeleportTransition`, with `asPassenger`
 * and `relatives` added) and performs every teleport, `/tp` included, through `Entity#teleport`, whose semantics differ.
 *
 * - A transition the project builds, returns from its `Portal#getPortalDestination`, or hands to `changeDimension` is
 *   marked (by identity) for the 1.21.1 semantics; the generated `LegacyDimensionEntityMixin` and
 *   `LegacyTeleportPlayerMixin` perform marked transitions as 1.21.1 did. Unmarked (vanilla) transitions keep 26.1.2's.
 * - `new DimensionTransition(level, pos, speed, yRot, xRot, post)` is the 26.1.2 constructor of the same arguments; the
 *   canonical constructor gains `asPassenger = false` and `relatives = Set.of()` (1.21.1 had neither).
 * - `entity.changeDimension(t)` bound to the platform goes through `LegacyDimensions.changeDimension`; a project override
 *   stays a plain method that the dispatch, `handlePortal`, vehicle passenger moves and pearl landings reach
 *   (`LegacyDimensionOverrideMixin`, `LegacyDimensionPearlOwnerMixin`); its `super.changeDimension(t)` becomes
 *   `super.teleport(mark(t))`. `Entity#canChangeDimensions` is `canTeleport` (an `api-types.json` rename).
 * - `ServerPlayer#findRespawnPositionAndUseSpawnBlock` answers with 26.1.2's respawn position (respawn config with pitch,
 *   `findRespawnDimension`; lead decision 1 of round 3) and its transition is marked, so the dimension change keeps the
 *   1.21.1 semantics. The 1.21.1 spawn-position constructor and `missingRespawnBlock` read the overworld's shared spawn
 *   and fail closed (decision 2), as do record identity members, anonymous, local, inaccessible or ServerPlayer
 *   overrides and bound method references.
 * - Report notes list every site that takes an accepted 26.1.2 platform change (round 3 decisions 1, 3 and 4): respawn
 *   positions, overrides that unmarked vanilla teleports reach with per-passenger transitions, and the base methods the
 *   1.21.1 dimension change, project portals and `canTeleport` callers now run on.
 */
internal class Neo2612DimensionTravel(
    private val units: List<CompilationUnit>,
    private val serverPackage: (Path) -> String,
    private val requirePlayers: (Path) -> Unit,
    private val registerMixin: (Path, String, String, String, String) -> Unit,
    private val template: (String, Path) -> String
) {
    private class Root(val qualified: String, val method: MethodDeclaration)

    private var roots: List<Root>? = null
    private val used = mutableSetOf<Path>()
    private val notes = mutableMapOf<Path, MutableSet<ReportNote>>()

    /** Report notes of the accepted 26.1.2 platform changes, one per site. */
    fun notes(project: Path): List<ReportNote> = notes[key(project)].orEmpty().toList()

    private fun note(project: Path, unit: CompilationUnit, node: Node, section: String, text: String) {
        // Units are parsed from text: a site is named by its top-level type, as the recipe lookup notes do.
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(node) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        val line = node.begin.map { it.line }.orElse(0)
        val shown = (if (node is MethodDeclaration) node.declarationAsString else node.toString()).replace(Regex("\\s+"), " ")
        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(section, "`$file:$line` `$shown`: $text")
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val roots = roots(types)
        val helper = { "${serverPackage(project)}.LegacyDimensions" }
        for (root in roots.filter { root -> unit.findAll(MethodDeclaration::class.java).any { it === root.method } }) {
            note(project, unit, root.method, PASSENGERS, "${root.qualified} overrides 1.21.1 Entity#changeDimension; when an unmarked 26.1.2 teleport " +
                "moves its vehicle, the override receives 26.1.2's per-passenger transition (offset position, relative rotation, asPassenger) " +
                "instead of the vehicle's transition (round 3 lead decision 3)")
        }
        fun use() {
            if (used.add(key(project))) {
                requirePlayers(project)
                registerMixin(project, "LegacyDimensionEntityMixin", ENTITY, "net/minecraft/world/entity/Entity.java", ENTITY_SHA)
                registerMixin(project, "LegacyDimensionPearlMixin", PEARL, PEARL_SOURCE, PEARL_SHA)
                if (roots.isNotEmpty()) {
                    registerMixin(project, "LegacyDimensionOverrideMixin", ENTITY, "net/minecraft/world/entity/Entity.java", ENTITY_SHA)
                    registerMixin(project, "LegacyDimensionPearlOwnerMixin", PEARL, PEARL_SOURCE, PEARL_SHA)
                }
            }
        }
        if (roots.isNotEmpty()) use()
        for (root in roots.filter { root -> unit.findAll(MethodDeclaration::class.java).any { it === root.method } }) {
            actions += root.method to { root.method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" } }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "DimensionTransition") continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != TRANSITION) continue
            val parameters = (0 until constructor.numberOfParams).map { runCatching { constructor.getParam(it).type.erasure().describe() }.getOrDefault("?") }
            when (parameters) {
                listOf(SERVER_LEVEL, VEC3, VEC3, "float", "float", POST) -> Unit
                listOf(SERVER_LEVEL, VEC3, VEC3, "float", "float", "boolean", POST) -> actions += creation to {
                    creation.arguments.add(6, BooleanLiteralExpr(false))
                    creation.arguments.add(7, StaticJavaParser.parseExpression("java.util.Set.of()"))
                }
                else -> throw IllegalArgumentException("The 1.21.1 DimensionTransition$parameters constructor reads the overworld's shared spawn, " +
                    "which 26.1.2 replaced with per-dimension respawn data; it needs a lead decision: $creation")
            }
            use()
            actions += creation to { wrap(creation, helper()) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "changeDimension", "missingRespawnBlock", "findRespawnPositionAndUseSpawnBlock", "canChangeDimensions", "equals", "hashCode", "toString" -> Unit
                in ACCESSORS.keys -> if (call.arguments.isNotEmpty()) continue
                else -> continue
            }
            // An accessor call that does not resolve stays: 26.1.2's TeleportTransition rejects the 1.21.1 name at compile time.
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            when (call.nameAsString) {
                in ACCESSORS.keys -> if (owner.qualifiedName == TRANSITION) actions += call to { call.setName(ACCESSORS.getValue(call.nameAsString)) }
                // The record accessor missingRespawnBlock() is the same component in both versions; the static factory is not.
                "missingRespawnBlock" -> require(owner.qualifiedName != TRANSITION || call.arguments.isEmpty()) {
                    "1.21.1 DimensionTransition.missingRespawnBlock reads the overworld's shared spawn, which 26.1.2 replaced with per-dimension respawn data; it needs a lead decision: $call"
                }
                "findRespawnPositionAndUseSpawnBlock" -> if (isA(owner, SERVER_PLAYER) && parameters(resolved) == listOf("boolean", POST)) {
                    use()
                    note(project, unit, call, RESPAWN, "returns 26.1.2's respawn position (ServerPlayer.java:1054: respawn config with its pitch, " +
                        "findRespawnDimension and its respawn data when the block is missing or unset; 1.21.1 ServerPlayer.java:799 used pitch 0 and " +
                        "the overworld's shared spawn); the returned transition is marked, so its dimension change keeps the 1.21.1 semantics " +
                        "(round 3 lead decision 1)")
                    actions += call to { wrap(call, helper()) }
                }
                "canChangeDimensions" -> if (owner.qualifiedName == ENTITY && parameters(resolved) == listOf(LEVEL, LEVEL)) {
                    note(project, unit, call, BASE, "the base Entity#canTeleport (26.1.2 Entity.java:3137) refuses an End-to-Overworld change while " +
                        "a passenger player has not seen the credits; 1.21.1 Entity#canChangeDimensions returned true (round 3 lead decision 4)")
                }
                "equals", "hashCode", "toString" -> require(owner.qualifiedName != TRANSITION) {
                    "A DimensionTransition record identity member compares or prints 26.1.2's added components (asPassenger, relatives): $call"
                }
                "changeDimension" -> if (changeDimension(call, resolved, owner, helper, ::use, actions)) {
                    note(project, unit, call, BASE, "starts the 1.21.1 dimension change, which runs on 26.1.2 base methods: " +
                        "removeAfterChangingDimensions also untracks waypoints, startRiding refuses a vehicle whose type cannot be serialized, " +
                        "and portal tickets use the 26.1.2 ticket API (round 3 lead decision 4)")
                }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "changeDimension" || it.identifier in ACCESSORS.keys }) {
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            if (reference.identifier == "changeDimension") {
                require(!(isA(resolved.declaringType(), ENTITY) && parameter(resolved) == TRANSITION)) {
                    "A method reference to the removed Entity#changeDimension(DimensionTransition) needs explicit transport: $reference"
                }
                continue
            }
            if (resolved.declaringType().qualifiedName != TRANSITION || resolved.numberOfParams != 0) continue
            // The lexical printer does not observe a method reference's identifier; the planned reference replaces it whole.
            actions += reference to {
                val replacement = StaticJavaParser.parseExpression<Expression>("${reference.scope}::${ACCESSORS.getValue(reference.identifier)}")
                com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(replacement)
                reference.replace(replacement)
            }
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "getPortalDestination" || method.parameters.size != 3 || method.isStatic || method.body.isEmpty) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            if (!isA(owner, PORTAL) || parameters(resolved) != listOf(SERVER_LEVEL, ENTITY, BLOCK_POS)) continue
            use()
            note(project, unit, method, BASE, "the vanilla handlePortal consuming this destination gates it with 26.1.2 " +
                "ServerLevel#isAllowedToEnterPortal (1.21.1 MinecraftServer#isLevelEnabled) and Entity#canTeleport, and the 1.21.1 " +
                "dimension change it starts runs on 26.1.2 base methods (round 3 lead decision 4)")
            // A project portal's destination is consumed by handlePortal, which 1.21.1 performed through changeDimension.
            for (ret in method.findAll(ReturnStmt::class.java).filter { own(it, method) }) {
                val value = ret.expression.orElse(null) ?: continue
                // A null destination is no transition; a destination built here is already marked by its construction.
                if (value is NullLiteralExpr || value is ObjectCreationExpr && value.type.nameAsString == "DimensionTransition") continue
                actions += value to { wrap(value, helper()) }
            }
        }
    }

    private fun changeDimension(call: MethodCallExpr, resolved: ResolvedMethodDeclaration, owner: ResolvedReferenceTypeDeclaration, helper: () -> String,
                                use: () -> Unit, actions: MutableList<Pair<Node, () -> Unit>>): Boolean {
        if (call.arguments.size != 1 || !isA(owner, ENTITY) || parameter(resolved) != TRANSITION) return false
        // A call bound to a project override keeps calling that plain method; the dispatch only enters from the platform.
        if (!platform(owner.qualifiedName)) return false
        use()
        val scope = call.scope.orElse(null)
        when {
            scope is SuperExpr -> {
                require(scope.typeName.isEmpty && enclosingClass(call) != null) { "super.changeDimension outside its own class body needs explicit transport: $call" }
                actions += call to {
                    call.setName("teleport")
                    val argument = call.getArgument(0)
                    val placeholder = NullLiteralExpr()
                    argument.replace(placeholder)
                    placeholder.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper()), "mark", NodeList<Expression>(argument)))
                }
            }
            scope == null -> {
                val enclosing = enclosingClass(call)
                require(enclosing != null && runCatching { isA(enclosing.resolve(), ENTITY) }.getOrDefault(false)) {
                    "An implicit changeDimension receiver outside its own entity class needs explicit transport: $call"
                }
                actions += call to { call.setScope(StaticJavaParser.parseExpression(helper())); call.arguments.add(0, ThisExpr()) }
            }
            else -> actions += call to {
                call.setScope(StaticJavaParser.parseExpression(helper()))
                call.arguments.add(0, scope)
            }
        }
        return true
    }

    fun generated(project: Path): Map<Path, String> {
        if (key(project) !in used) return emptyMap()
        val pkg = serverPackage(project)
        val text = template("LegacyDimensions", project)
        val newline = if (text.contains("\r\n")) "\r\n" else "\n"
        val overrides = roots.orEmpty().joinToString("") { "        if (entity instanceof ${it.qualified}) {$newline            return true;$newline        }$newline" }
        val dispatch = roots.orEmpty().joinToString("") {
            "        if (entity instanceof ${it.qualified} overriding) {$newline            return overriding.changeDimension(transition);$newline        }$newline"
        }
        val source = text.replace("@PACKAGE@", pkg)
            .replace(Regex("@PROJECT_OVERRIDES@\\r?\\n"), Regex.escapeReplacement(overrides))
            .replace(Regex("@PROJECT_DISPATCH@\\r?\\n"), Regex.escapeReplacement(dispatch))
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyDimensions.java") to source)
    }

    /** The project's topmost `changeDimension(DimensionTransition)` declarations in entity classes. */
    private fun roots(types: TypeSolver): List<Root> = roots ?: run {
        val declarations = units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter { method ->
            method.nameAsString == "changeDimension" && method.parameters.size == 1 && !method.isStatic
        }.mapNotNull { method ->
            val resolved = runCatching { method.resolve() }.getOrNull() ?: return@mapNotNull null
            if (parameter(resolved) != TRANSITION) return@mapNotNull null
            val holder = method.parentNode.orElse(null)
            require(holder is ClassOrInterfaceDeclaration && !holder.isLocalClassDeclaration) {
                "An anonymous or local entity override of 1.21.1 Entity#changeDimension cannot join the dimension dispatch: $method"
            }
            val owner = runCatching { resolved.declaringType() }.getOrNull()
            if (owner == null || !isA(owner, ENTITY)) return@mapNotNull null
            Triple(holder, owner, method)
        }
        val declaring = declarations.map { it.second.qualifiedName }.toSet()
        declarations.filter { (_, owner, _) -> runCatching { owner.allAncestors.none { it.qualifiedName in declaring } }.getOrDefault(true) }
            .map { (declaration, owner, method) ->
                require(!isA(owner, SERVER_PLAYER)) {
                    "${owner.qualifiedName} overrides ServerPlayer#changeDimension, whose 26.1.2 callers (pearls, portals, respawn) need an explicit player transport"
                }
                require(accessible(declaration)) {
                    "Entity class ${owner.qualifiedName} overrides Entity#changeDimension but is not public, so the generated dimension dispatch cannot name it"
                }
                Root(owner.qualifiedName, method)
            }.also { roots = it }
    }

    private fun wrap(expression: Expression, helper: String) {
        val placeholder = NullLiteralExpr()
        expression.replace(placeholder)
        placeholder.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "mark", NodeList(expression)))
    }

    private fun own(ret: ReturnStmt, method: MethodDeclaration): Boolean {
        var node: Node? = ret.parentNode.orElse(null)
        while (node != null && node !== method) {
            if (node is LambdaExpr || node is TypeDeclaration<*> || node is ObjectCreationExpr || node is MethodDeclaration) return false
            node = node.parentNode.orElse(null)
        }
        return node === method
    }

    private fun accessible(declaration: ClassOrInterfaceDeclaration): Boolean {
        var current: Node? = declaration
        while (current != null) {
            if (current is ObjectCreationExpr) return false
            if (current is TypeDeclaration<*>) {
                if (!current.isPublic) return false
                if (current.isNestedType && current is ClassOrInterfaceDeclaration && !current.isStatic && !current.isInterface) return false
            }
            current = current.parentNode.orElse(null)
        }
        return true
    }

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

    private fun parameter(method: ResolvedMethodDeclaration): String? =
        if (method.numberOfParams != 1) null else runCatching { method.getParam(0).type.erasure().describe() }.getOrNull()

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { runCatching { method.getParam(it).type.erasure().describe() }.getOrDefault("?") }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val RESPAWN = "26.1.2 respawn positions"
        private const val PASSENGERS = "26.1.2 passenger transitions"
        private const val BASE = "26.1.2 dimension-change base methods"
        private const val TRANSITION = "net.minecraft.world.level.portal.DimensionTransition"
        private const val POST = "net.minecraft.world.level.portal.DimensionTransition.PostDimensionTransition"
        private const val PORTAL = "net.minecraft.world.level.block.Portal"
        private const val VEC3 = "net.minecraft.world.phys.Vec3"
        private const val BLOCK_POS = "net.minecraft.core.BlockPos"
        private const val PEARL = "net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl"
        private const val PEARL_SOURCE = "net/minecraft/world/entity/projectile/throwableitemprojectile/ThrownEnderpearl.java"
        private const val PEARL_SHA = "8b47e487410e2401945ef6f27137fc4a10ea2cc94e623c5e9570a0882d8bb383"
        private const val ENTITY_SHA = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd"

        /** 1.21.1 DimensionTransition record accessors and their 26.1.2 TeleportTransition names (TeleportTransition.java). */
        private val ACCESSORS = mapOf("pos" to "position", "speed" to "deltaMovement", "postDimensionTransition" to "postTeleportTransition")

        /** Source APIs these contracts migrate, for the per-file symbol gate. */
        val names = listOf(TRANSITION, PORTAL, ENTITY)
    }
}
