package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration
import java.nio.file.Path

/**
 * Vanilla block constructors whose 26.1.2 signature or argument meaning changed, called by project blocks extending them
 * (`super(...)`) or by project constructions (`new`, `X::new`). Each transport gives 26.1.2 what the 1.21.1 constructor
 * set up, proven line by line against minecraft-patched 1.21.1 (NeoForge 21.1) and 26.1.2.126 sources:
 *
 * - `ChestBlock(Properties, Supplier)` (1.21.1 ChestBlock.java:121-126) became `(Supplier, SoundEvent openSound,
 *   SoundEvent closeSound, Properties)` (26.1.2 :141-151). The 1.21.1 chest block entity's openers counter played
 *   SoundEvents.CHEST_OPEN and CHEST_CLOSE (ChestBlockEntity.java:31-40); the 26.1.2 one plays the block's
 *   getOpenChestSound()/getCloseChestSound() (:38-50), so the transport passes those two sound events, as vanilla 26.1.2
 *   Blocks.CHEST does (Blocks.java:1376-1378). playSound itself is unchanged (1.21.1 :98-112, 26.1.2 :109-123).
 * - `LeavesBlock(Properties)` (1.21.1 :40-49) was a concrete class; 26.1.2 LeavesBlock is abstract with
 *   `(float leafParticleChance, Properties)` (:41-45), an abstract codec() (:39) and an abstract
 *   spawnFallingLeavesParticle (:170) that animateTick reaches when `random.nextFloat() < leafParticleChance`
 *   (:162-168). 1.21.1 leaves spawned no falling-leaf particles (animateTick :129-140 only drips water). The generated
 *   `LegacyLeavesBlock` is the 1.21.1 plain LeavesBlock on 26.1.2: its Properties constructor passes chance 0.0F, its
 *   spawnFallingLeavesParticle is empty (unreachable), and its codec decodes Properties into a plain leaves block as
 *   1.21.1 LeavesBlock.CODEC did (:28, :35-38). Project blocks extend it instead of LeavesBlock (their super(properties)
 *   is unchanged and a block without its own codec() inherits that codec, as in 1.21.1), and `new LeavesBlock(...)`,
 *   `LeavesBlock::new` and `LeavesBlock.CODEC` name it. The one extra nextFloat() per animate tick draws from the
 *   per-frame unseeded client random (ClientLevel#animateTick, 1.21.1 :371-381 RandomSource.create(), 26.1.2 :458-468
 *   createThreadLocalInstance()), so no later outcome changes in distribution. Block codecs are read only by
 *   BlockListReport (data/info/BlockListReport.java:85).
 * - `PipeBlock(float apothem, Properties)` (1.21.1 :38-41, half the core width in blocks, makeShapes :46-81) kept its
 *   signature but takes the full core width in pixels (26.1.2 :34-37, makeShapes :42-56: Block.cube(size),
 *   Block.boxZ(size, 0, 8)); vanilla ChorusPlantBlock went from 0.3125F to 10.0F. The transport passes
 *   `(apothem) * 32.0F` for a constant apothem that is a multiple of 1/512 in (0, 0.5]: every coordinate of both
 *   versions' core and arm boxes is then exact in float and double (0.5 - apothem, 0.5 + apothem, 0, 0.5 and 1), the
 *   per-state unions cover the same voxels, and 26.1.2 picks the arms by the same six direction properties.
 *
 * A constructor reference to the changed ChestBlock or PipeBlock constructors, arguments that cannot be reordered
 * without changing their evaluation, and any other PipeBlock argument fail closed.
 */
internal class Neo2612BlockConstructors(private val project: Path, private val types: TypeSolver) {
    private data class Changed(val owner: String, val parameters: List<String>)

    private var leavesUsed = false
    private val legacyLeaves by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.block.LegacyLeavesBlock" }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis) continue
            val declaration = call.findAncestor(ConstructorDeclaration::class.java).orElse(null)
                ?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null) ?: continue
            val resolved = runCatching { Neo2612Resolution.constructor(call, types) }.getOrNull()
            if (resolved == null) {
                // A super constructor of a changed vanilla block must be proven, not skipped.
                val parent = declaration.extendedTypes.firstOrNull()
                    ?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
                require(TRANSPORTS.none { it.owner == parent }) { "Cannot resolve the 1.21.1 $parent constructor called by $call" }
                continue
            }
            val changed = changed(resolved) ?: continue
            if (changed.owner != LEAVES) actions += transport(changed, call.arguments, call.toString())
        }
        // Project blocks extending the 1.21.1 plain leaves extend its 26.1.2 transport.
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val extended = declaration.extendedTypes.firstOrNull() ?: continue
            if (runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull() != LEAVES) continue
            leavesUsed = true
            actions += { declaration.extendedTypes[0] = StaticJavaParser.parseClassOrInterfaceType(legacyLeaves) }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val changed = changed(runCatching { creation.resolve() }.getOrNull()) ?: continue
            if (changed.owner == LEAVES) {
                leavesUsed = true
                // The printer does not follow a changed construction type; the construction is replaced with its own arguments.
                actions += {
                    creation.replace(ObjectCreationExpr(creation.scope.orElse(null), StaticJavaParser.parseClassOrInterfaceType(legacyLeaves),
                        creation.typeArguments.orElse(null), NodeList(creation.arguments.toList()), creation.anonymousClassBody.orElse(null)))
                }
            } else {
                actions += transport(changed, creation.arguments, creation.toString())
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "new") continue
            val owner = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName ?: continue
            if (owner == LEAVES) {
                leavesUsed = true
                // The printer does not follow a changed method-reference scope; the reference is replaced whole.
                actions += { reference.replace(StaticJavaParser.parseExpression<Expression>("$legacyLeaves::new")) }
                continue
            }
            require(TRANSPORTS.none { it.owner == owner }) {
                "A constructor reference to $owner passes 1.21.1 constructor arguments that 26.1.2 takes in another form: $reference"
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "CODEC") continue
            val field = runCatching { Neo2612Resolution.field(access, types) }.getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != LEAVES) continue
            leavesUsed = true
            actions += { access.setScope(StaticJavaParser.parseExpression(legacyLeaves)) }
        }
        return actions
    }

    /** The generated 1.21.1 plain leaves, when a project block or construction uses them. */
    fun generated(): Map<Path, String> {
        if (!leavesUsed) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyLeavesBlock.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", legacyLeaves.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${legacyLeaves.replace('.', '/')}.java") to source)
    }

    private fun changed(constructor: ResolvedConstructorDeclaration?): Changed? {
        constructor ?: return null
        val owner = runCatching { constructor.declaringType().qualifiedName }.getOrNull() ?: return null
        val parameters = (0 until constructor.numberOfParams).map { index ->
            constructor.getParam(index).type.let { if (it.isReferenceType) it.asReferenceType().qualifiedName else it.describe() }
        }
        return TRANSPORTS.firstOrNull { it.owner == owner && it.parameters == parameters }
    }

    private fun transport(changed: Changed, arguments: NodeList<Expression>, site: String): () -> Unit = when (changed.owner) {
        CHEST -> {
            // 1.21.1 evaluated (properties, supplier); 26.1.2 takes (supplier, ..., properties).
            require(reorderable(arguments[0], arguments[1])) {
                "ChestBlock constructor arguments would change their evaluation order in 26.1.2: $site"
            }
            val action: () -> Unit = {
                val supplier = arguments.removeAt(1)
                val properties = arguments.removeAt(0)
                arguments.add(supplier)
                arguments.add(StaticJavaParser.parseExpression("net.minecraft.sounds.SoundEvents.CHEST_OPEN"))
                arguments.add(StaticJavaParser.parseExpression("net.minecraft.sounds.SoundEvents.CHEST_CLOSE"))
                arguments.add(properties)
            }
            action
        }
        PIPE -> {
            val apothem = constant(arguments[0])
                ?: throw IllegalArgumentException("PipeBlock size is not a constant, so its 26.1.2 pixel width cannot be proven: $site")
            require(apothem > 0.0 && apothem <= 0.5 && apothem * 512.0 == Math.rint(apothem * 512.0)) {
                "PipeBlock apothem $apothem is not a multiple of 1/512 in (0, 0.5], so its 26.1.2 shapes are not provably equal: $site"
            }
            val action: () -> Unit = {
                val value = arguments.removeAt(0)
                arguments.add(0, BinaryExpr(EnclosedExpr(value), DoubleLiteralExpr("32.0F"), BinaryExpr.Operator.MULTIPLY))
            }
            action
        }
        else -> throw IllegalStateException(changed.owner)
    }

    /**
     * Two arguments may swap their evaluation when one of them is quiet (a local or parameter read, a literal, a class
     * literal, a lambda or a type-scoped method reference: nothing observable happens and no other argument can change
     * it, since a constructor's own locals are reachable only by assignments in it) and the other assigns nothing.
     */
    private fun reorderable(first: Expression, second: Expression): Boolean {
        fun local(name: NameExpr) = runCatching { name.resolve() }.getOrNull()?.let { it.isParameter || it.isVariable } == true
        // `a.b::m` parses with a TypeExpr scope even when `a.b` is a field read; only a scope that resolves as a type is quiet.
        fun typeScope(reference: MethodReferenceExpr) = (reference.scope as? TypeExpr)?.let { runCatching { it.type.resolve() }.isSuccess } == true
        fun quiet(expression: Expression) = expression is NameExpr && local(expression) || expression is LiteralExpr ||
            expression is ClassExpr || expression is LambdaExpr || expression is MethodReferenceExpr && typeScope(expression)
        val increments = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        fun writes(expression: Expression) = expression.findAll(AssignExpr::class.java).isNotEmpty() ||
            expression.findAll(UnaryExpr::class.java).any { it.operator in increments }
        return (quiet(first) && !writes(second)) || (quiet(second) && !writes(first))
    }

    /** A Java constant expression of numeric literals, + - * / and casts, evaluated with Java's numeric promotion. */
    private fun constant(expression: Expression): Double? {
        data class Value(val value: Double, val floating: Boolean, val float: Boolean)
        fun eval(node: Node): Value? = when (node) {
            is EnclosedExpr -> eval(node.inner)
            is IntegerLiteralExpr -> node.asNumber().toDouble().let { Value(it, false, false) }
            is DoubleLiteralExpr -> {
                val text = node.value
                if (text.endsWith("f") || text.endsWith("F")) Value(text.dropLast(1).toFloat().toDouble(), true, true)
                else Value(text.removeSuffix("d").removeSuffix("D").toDouble(), true, false)
            }
            is UnaryExpr -> if (node.operator == UnaryExpr.Operator.MINUS) eval(node.expression)?.let { it.copy(value = -it.value) } else null
            is CastExpr -> eval(node.expression)?.let { inner ->
                when (node.type.asString()) {
                    "float" -> Value(inner.value.toFloat().toDouble(), true, true)
                    "double" -> inner.copy(floating = true, float = false)
                    else -> null
                }
            }
            is BinaryExpr -> {
                val left = eval(node.left)
                val right = eval(node.right)
                if (left == null || right == null) null else {
                    val floating = left.floating || right.floating
                    val float = floating && (left.float || !left.floating) && (right.float || !right.floating)
                    fun round(v: Double) = if (float) v.toFloat().toDouble() else v
                    when (node.operator) {
                        BinaryExpr.Operator.PLUS -> Value(round(left.value + right.value), floating, float)
                        BinaryExpr.Operator.MINUS -> Value(round(left.value - right.value), floating, float)
                        BinaryExpr.Operator.MULTIPLY -> Value(round(left.value * right.value), floating, float)
                        BinaryExpr.Operator.DIVIDE -> if (!floating) (if (right.value == 0.0) null else Value((left.value.toLong() / right.value.toLong()).toDouble(), false, false))
                            else Value(round(left.value / right.value), floating, float)
                        else -> null
                    }
                }
            }
            else -> null
        }
        return eval(expression)?.value
    }

    private companion object {
        const val PROPERTIES = "net.minecraft.world.level.block.state.BlockBehaviour.Properties"
        const val CHEST = "net.minecraft.world.level.block.ChestBlock"
        const val LEAVES = "net.minecraft.world.level.block.LeavesBlock"
        const val PIPE = "net.minecraft.world.level.block.PipeBlock"
        val TRANSPORTS = listOf(
            Changed(CHEST, listOf(PROPERTIES, "java.util.function.Supplier")),
            Changed(LEAVES, listOf(PROPERTIES)),
            Changed(PIPE, listOf("float", PROPERTIES)),
        )
    }
}
