package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier.Keyword.SYNCHRONIZED
import com.github.javaparser.ast.Modifier.Keyword.VOLATILE
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Transports the two 1.21.1 entity references whose 26.1.2 storage contracts changed.
 *
 * LivingEntity#setLastHurtByPlayer(Player) used to assign the nullable Player and then copy the receiver's current
 * tickCount into lastHurtByPlayerTime. The generated helper receives the original receiver and argument, so Java evaluates
 * both source expressions in their original order before the helper reads tickCount and calls the target
 * setLastHurtByPlayer(Player,int). A null receiver therefore still fails only after the argument has been evaluated, and a
 * mutating argument can still change the copied tickCount.
 *
 * PrimedTnt#owner changed from a nullable LivingEntity field to EntityReference<LivingEntity>. A simple assignment keeps its
 * original field target and wraps only the original RHS in a typed helper. EntityReference.of(entity) stores the entity
 * directly and does not call virtual getUUID at assignment time. The target later resolves and serializes that reference;
 * that lifecycle is deliberately reported rather than described as old strong-pointer parity.
 *
 * Exact source declarations are bound before any mutation. Reads, compound writes, super access, method references,
 * project overrides/collisions, generated-name collisions and unproven getUUID overrides fail closed.
 *
 * SDK evidence:
 *  - NeoForge 21.1.230 LivingEntity.java sha256 bdbca87d4e5d1eabf45597214c4027de319973d0b08e8d2041d147b36ac1bc26
 *  - Minecraft 26.1.2.126 LivingEntity.java sha256 5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357
 *  - NeoForge 21.1.230 PrimedTnt.java sha256 f5a370bb0ecffeee54f81f62f2599a88cb8bfa6909a52eae6d2a926bc1532e04
 *  - Minecraft 26.1.2.126 PrimedTnt.java sha256 60d1d1bf3bb5e4628c814567be0bf40e4a3d088ac81b2157f79e215ef5a976eb
 *  - Minecraft 26.1.2.126 EntityReference.java sha256 c28528bcb94986909eb6e8defdf487a078a32672180c0750c338c5961de405dd
 */
internal class Neo2612EntityReferences(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    @Suppress("UNUSED_PARAMETER") mixins: Neo2612GeneratedMixins
) {
    private data class LegacyPlayerCall(
        val unit: CompilationUnit,
        val call: MethodCallExpr,
        val argument: Expression
    )

    private data class OwnerWrite(
        val unit: CompilationUnit,
        val assignment: AssignExpr,
        val target: Expression,
        val value: Expression
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var playerCalls = 0
    private var ownerWrites = 0
    private val helperPackage by lazy {
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entityrefs"
    }
    private val helper by lazy { "$helperPackage.LegacyEntityReferences" }
    private val sourceTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> runCatching { declaration.resolve().qualifiedName }.getOrNull() }
        .toSet()

    init {
        val calls = mutableListOf<LegacyPlayerCall>()
        val writes = mutableListOf<OwnerWrite>()

        scanMethodReferences()
        scanCalls(calls)
        scanOwnerFieldUses(writes)

        if (calls.isNotEmpty() || writes.isNotEmpty()) {
            requireLegacyType(LIVING_ENTITY, "last-hurt receiver and TNT owner")
            requireLegacyType(PLAYER, "last-hurt player")
            requireLegacyType(PRIMED_TNT, "TNT owner field")
            requireLegacyType(ENTITY, "entity UUID declaration")
            validateSourceDeclarations()
            requireGeneratedName(helper, "entity-reference helper")
            template()

            calls.forEach { legacy ->
                add(legacy.unit) { redirectPlayerCall(legacy) }
            }
            writes.forEach { write ->
                add(write.unit) { wrapOwnerValue(write) }
            }
            playerCalls = calls.size
            ownerWrites = writes.size
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = emptyList()

    fun generated(): Map<Path, String> = if (playerCalls == 0 && ownerWrites == 0) emptyMap() else mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            template().replace("@PACKAGE@", helperPackage)
    )

    fun notes(): List<ReportNote> = buildList {
        if (playerCalls > 0) add(
            ReportNote(
                "LivingEntity last-hurt player reference",
                "Migrated $playerCalls source-bound setLastHurtByPlayer(Player) call(s). The helper preserves receiver then " +
                    "argument evaluation, reads the receiver tickCount only after both expressions, and passes that exact " +
                    "value to the 26.1.2 timeToRemember parameter. Null players remain null. 26.1.2 stores and saves an " +
                    "EntityReference and countdown; this is not a claim that the old in-memory Player pointer or unsaved " +
                    "lifetime is identical."
            )
        )
        if (ownerWrites > 0) add(
            ReportNote(
                "PrimedTnt owner entity reference",
                "Migrated $ownerWrites simple source-bound PrimedTnt#owner write(s). The original field target and RHS " +
                    "nodes are retained and evaluated once; EntityReference.of(entity) does not call getUUID during the " +
                    "write. The target saves the UUID and getOwner resolves through the current Level, may return null for " +
                    "a removed or unresolved entity, and may later bind a different live entity with that UUID. Those " +
                    "resolution and save semantics are not old strong-pointer identity or lifetime parity."
            )
        )
    }

    private fun scanMethodReferences() {
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != SET_LAST_HURT) continue
            val resolution = runCatching { reference.resolve() }
            if (resolution.isFailure) {
                if (isA(reference.scope, LIVING_ENTITY)) {
                    throw IllegalArgumentException(
                        "Cannot resolve possible legacy LivingEntity#setLastHurtByPlayer method reference $reference",
                        resolution.exceptionOrNull()
                    )
                }
                continue
            }
            if (legacyPlayerSetter(resolution.getOrThrow())) {
                refuse("Legacy LivingEntity#setLastHurtByPlayer method references need an explicit capture transport", reference)
            }
        }
    }

    private fun scanCalls(out: MutableList<LegacyPlayerCall>) {
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != SET_LAST_HURT) continue
            val resolution = runCatching { call.resolve() }
            if (resolution.isFailure) {
                if (possiblyLivingCall(call)) {
                    throw IllegalArgumentException(
                        "Cannot source-bind possible legacy LivingEntity#setLastHurtByPlayer call $call",
                        resolution.exceptionOrNull()
                    )
                }
                continue
            }
            if (!legacyPlayerSetter(resolution.getOrThrow())) continue
            require(call.arguments.size == 1) { "Legacy setLastHurtByPlayer needs one argument: $call" }
            require(call.scope.orElse(null) !is SuperExpr) {
                "super.setLastHurtByPlayer(Player) has special dispatch and cannot use the virtual helper: $call"
            }
            out += LegacyPlayerCall(unit, call, call.arguments.single())
        }
    }

    private fun scanOwnerFieldUses(out: MutableList<OwnerWrite>) {
        for (unit in units) {
            val candidates = buildList<Expression> {
                addAll(unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == OWNER })
                addAll(unit.findAll(NameExpr::class.java).filter { it.nameAsString == OWNER })
            }
            for (access in candidates) {
                val resolution = runCatching {
                    when (access) {
                        is FieldAccessExpr -> access.resolve()
                        is NameExpr -> access.resolve()
                        else -> error("Unsupported owner expression ${access.javaClass.name}")
                    }
                }
                if (resolution.isFailure) {
                    if (possiblyPrimedTntOwner(access)) {
                        throw IllegalArgumentException(
                            "Cannot source-bind possible legacy PrimedTnt#owner access $access",
                            resolution.exceptionOrNull()
                        )
                    }
                    continue
                }
                val declaration = resolution.getOrThrow()
                if (!declaration.isField || declaration.asField().declaringType().qualifiedName != PRIMED_TNT ||
                    declaration.asField().type.describe() != LIVING_ENTITY) continue

                if (access is FieldAccessExpr && access.scope is SuperExpr) {
                    refuse("super.owner has special field selection and cannot use the entity-reference transport", access)
                }
                val assignment = access.parentNode.orElse(null) as? AssignExpr
                    ?: refuse("Legacy PrimedTnt#owner reads need an explicit resolution transport", access)
                if (assignment.target !== access) {
                    refuse("Legacy PrimedTnt#owner reads need an explicit resolution transport", access)
                }
                if (assignment.operator != AssignExpr.Operator.ASSIGN) {
                    refuse("Legacy PrimedTnt#owner compound writes are not supported", assignment)
                }
                if (alreadyWrappedOwner(assignment.value)) continue
                out += OwnerWrite(unit, assignment, access, assignment.value)
            }
        }
    }

    private fun validateSourceDeclarations() {
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in setOf(SET_LAST_HURT, GET_UUID)) continue
            val resolved = runCatching { method.resolve() }.getOrElse { failure ->
                throw IllegalArgumentException(
                    "Cannot resolve possible entity-reference project override ${method.declarationAsString}",
                    failure
                )
            }
            val owner = resolved.declaringType()
            if (method.nameAsString == SET_LAST_HURT && inherits(owner, LIVING_ENTITY)) {
                val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                if (parameters == listOf(PLAYER)) {
                    refuse("Project setLastHurtByPlayer(Player) overrides change old virtual dispatch", method)
                }
                if (parameters == listOf(PLAYER, "int")) {
                    refuse("Project setLastHurtByPlayer(Player,int) collides with the target native descriptor", method)
                }
            }
            if (method.nameAsString == GET_UUID && resolved.numberOfParams == 0 &&
                resolved.returnType.describe() == UUID && inherits(owner, ENTITY) && !readOnlyUuidAlias(method, owner.qualifiedName)) {
                refuse(
                    "Project Entity#getUUID overrides can gain target EntityReference save/removal callbacks; " +
                        "their side effects need a separate lifecycle bridge",
                    method
                )
            }
        }
    }

    /** Extra native reference reads are safe when the getter only chooses between a UUID field and the engine getter. */
    private fun readOnlyUuidAlias(method: MethodDeclaration, ownerName: String): Boolean {
        if (method.hasModifier(SYNCHRONIZED)) return false
        val returned = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        val select = returned.expression.orElse(null) as? ConditionalExpr ?: return false
        val test = select.condition as? BinaryExpr ?: return false
        if (test.operator != BinaryExpr.Operator.EQUALS) return false
        val fieldRead = when {
            test.left.isNullLiteralExpr -> test.right
            test.right.isNullLiteralExpr -> test.left
            else -> return false
        }
        val field = uuidFieldRead(fieldRead, ownerName) ?: return false
        val alias = uuidFieldRead(select.elseExpr, ownerName) ?: return false
        if (field.name != alias.name) return false
        val base = select.thenExpr as? MethodCallExpr ?: return false
        val parent = base.scope.orElse(null) as? SuperExpr ?: return false
        if (parent.typeName.isPresent || base.nameAsString != GET_UUID || base.arguments.isNotEmpty()) return false
        // Entity.java returns this.uuid in 21.1.230:2834 (427da48fc5f2071438a012cca5e96d652c6ec68f8410cc4d1d4a81d703d20bfd)
        // and in 26.1.2.126:3189 (f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd).
        return runCatching { Neo2612Resolution.method(base, types).declaringType().qualifiedName == ENTITY }.getOrDefault(false)
    }

    private fun uuidFieldRead(expression: Expression, ownerName: String): ResolvedFieldDeclaration? = runCatching {
        val declaration = when (expression) {
            is NameExpr -> expression.resolve()
            is FieldAccessExpr -> {
                val receiver = expression.scope as? ThisExpr ?: return@runCatching null
                if (receiver.typeName.isPresent) return@runCatching null
                Neo2612Resolution.field(expression, types)
            }
            else -> return@runCatching null
        }
        if (!declaration.isField) return@runCatching null
        val field = declaration.asField()
        if (field.isStatic || field.declaringType().qualifiedName != ownerName || field.type.describe() != UUID) return@runCatching null
        val ast = field.toAst().orElse(null)
        val source = ast as? FieldDeclaration ?: ast?.findAncestor(FieldDeclaration::class.java)?.orElse(null)
        field.takeIf { source != null && !source.hasModifier(VOLATILE) }
    }.getOrNull()

    private fun redirectPlayerCall(legacy: LegacyPlayerCall) {
        val call = legacy.call
        require(call.arguments.size == 1 && call.arguments[0] === legacy.argument) {
            "Legacy last-hurt argument was replaced before entity-reference transport: $call"
        }
        val receiver = call.scope.orElseGet { ThisExpr() }
        if (call.scope.isPresent) call.removeScope()
        call.setScope(StaticJavaParser.parseExpression(helper))
        call.setName(SET_LAST_HURT)
        call.arguments.addFirst(receiver)
        require(call.arguments[1] === legacy.argument) { "Legacy last-hurt argument identity was not retained: $call" }
    }

    private fun wrapOwnerValue(write: OwnerWrite) {
        require(write.assignment.target === write.target && write.assignment.value === write.value) {
            "Legacy PrimedTnt#owner assignment changed before entity-reference transport: ${write.assignment}"
        }
        val wrapper = MethodCallExpr(StaticJavaParser.parseExpression(helper), OWNER_HELPER)
        require(write.value.replace(wrapper)) { "Cannot replace legacy PrimedTnt#owner RHS: ${write.assignment}" }
        wrapper.addArgument(write.value)
        require(wrapper.arguments.single() === write.value) {
            "Legacy PrimedTnt#owner RHS identity was not retained: ${write.assignment}"
        }
    }

    private fun alreadyWrappedOwner(value: Expression): Boolean {
        val call = value as? MethodCallExpr ?: return false
        return call.nameAsString == OWNER_HELPER && call.scope.map { it.toString() == helper }.orElse(false) &&
            call.arguments.size == 1
    }

    private fun legacyPlayerSetter(method: ResolvedMethodDeclaration): Boolean =
        method.declaringType().qualifiedName == LIVING_ENTITY && method.numberOfParams == 1 &&
            method.getParam(0).type.describe() == PLAYER && method.returnType.isVoid

    private fun possiblyLivingCall(call: MethodCallExpr): Boolean {
        val scope = call.scope.orElse(null)
        if (scope != null) return isA(scope, LIVING_ENTITY)
        val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val resolved = runCatching { owner.resolve() }.getOrNull() ?: return false
        return inherits(resolved, LIVING_ENTITY)
    }

    private fun possiblyPrimedTntOwner(access: Expression): Boolean = when (access) {
        is FieldAccessExpr -> isA(access.scope, PRIMED_TNT)
        is NameExpr -> access.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { owner ->
            runCatching { inherits(owner.resolve(), PRIMED_TNT) }.getOrDefault(false)
        } ?: false
        else -> false
    }

    private fun isA(expression: Expression, qualified: String): Boolean {
        val type = runCatching { expression.calculateResolvedType() }.getOrNull() ?: return false
        if (!type.isReferenceType) return false
        val reference = type.asReferenceType()
        return reference.qualifiedName == qualified || reference.allAncestors.any { it.qualifiedName == qualified }
    }

    private fun inherits(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    private fun requireLegacyType(name: String, purpose: String) {
        require(types.tryToSolveType(name).isSolved) { "Cannot resolve legacy $purpose type $name" }
    }

    private fun requireGeneratedName(name: String, purpose: String) {
        require(name !in sourceTypes) { "Generated $purpose collides with project type $name" }
        val file = project.resolve("src/main/java/${name.replace('.', '/')}.java")
        require(!Files.exists(file)) { "Generated $purpose collides with existing source $file" }
    }

    private fun template(): String = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEntityReferences.java.template")
    ) { "Missing entity-reference helper template" }.bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun refuse(message: String, node: Node): Nothing =
        throw IllegalArgumentException("$message: ${node.toString().lineSequence().firstOrNull().orEmpty()}")

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val PRIMED_TNT = "net.minecraft.world.entity.item.PrimedTnt"
        private const val UUID = "java.util.UUID"
        private const val SET_LAST_HURT = "setLastHurtByPlayer"
        private const val GET_UUID = "getUUID"
        private const val OWNER = "owner"
        private const val OWNER_HELPER = "primedTntOwner"

        val names = listOf(
            ENTITY,
            LIVING_ENTITY,
            PLAYER,
            PRIMED_TNT,
            "net.minecraft.world.entity.EntityReference",
            SET_LAST_HURT,
            GET_UUID,
            OWNER,
            OWNER_HELPER,
            "tickCount"
        )
    }
}
