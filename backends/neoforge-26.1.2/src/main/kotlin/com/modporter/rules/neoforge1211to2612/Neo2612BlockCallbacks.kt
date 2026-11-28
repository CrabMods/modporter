package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.VoidType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/** Source-owned block callbacks whose 26.1.2 descriptors changed without a body-equivalent target default. */
internal class Neo2612BlockCallbacks(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val helper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.block.LegacyLevelCallbacks" }
    private var caughtFire = false
    private var exploded = false
    private var inside = false
    private var updated = false
    private var falls = false

    init {
        val projectBlockUpdated = units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter { method ->
            method.nameAsString == "blockUpdated" && parameterTypes(method) == listOf(BLOCK_POS, BLOCK) &&
                methodOwner(method)?.let { isA(it, LEVEL_ACCESSOR) } == true
        }

        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val owner = methodOwner(method) ?: continue
                when {
                    method.nameAsString == "fallOn" &&
                        parameterTypes(method) == listOf(LEVEL, BLOCK_STATE, BLOCK_POS, ENTITY, "float") &&
                        method.type is VoidType && isA(owner, BLOCK) && hasOverride(method) -> {
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        require(declaration.methods.none { it.nameAsString == "fallOn" &&
                            parameterTypes(it) == listOf(LEVEL, BLOCK_STATE, BLOCK_POS, ENTITY, "double") }) {
                            "Legacy fallOn collides with a target overload: ${method.declarationAsString}"
                        }
                        val names = freshNames(declaration, listOf("level", "state", "pos", "entity", "distance"))
                        falls = true
                        add(unit) {
                            removeOverride(method)
                            declaration.addMember(StaticJavaParser.parseBodyDeclaration("""
                                @Override
                                public void fallOn($LEVEL ${names[0]}, $BLOCK_STATE ${names[1]}, $BLOCK_POS ${names[2]},
                                        $ENTITY ${names[3]}, double ${names[4]}) {
                                    this.fallOn(${names[0]}, ${names[1]}, ${names[2]}, ${names[3]}, (float) ${names[4]});
                                }
                            """.trimIndent()))
                        }
                    }
                    method.nameAsString == "neighborChanged" && method.parameters.size == 6 &&
                        parameterTypes(method) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, BLOCK, BLOCK_POS, "boolean") &&
                        method.type is VoidType && isA(owner, BLOCK_BEHAVIOUR) && hasOverride(method) -> {
                        val sourcePosition = method.getParameter(4)
                        if (method.findAll(NameExpr::class.java).any { it.nameAsString == sourcePosition.nameAsString } ||
                            method.findAll(MethodCallExpr::class.java).any {
                                it.nameAsString == "neighborChanged" && it.scope.orElse(null) is SuperExpr
                            }) continue
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        val orientation = "net.minecraft.world.level.redstone.Orientation"
                        require(declaration.getMethodsByName("neighborChanged").none {
                            it !== method && parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, BLOCK, orientation, "boolean")
                        }) { "Legacy neighbor callback collides with an orientation overload in ${owner.qualifiedName}" }
                        val name = freshNames(declaration, listOf("orientation")).single()
                        // This body ignores the 1.21.1 source position and never passes it to a parent callback.
                        add(unit) { sourcePosition.setType(orientation).setName(name) }
                    }
                    method.nameAsString == "getAnalogOutputSignal" && method.parameters.size == 3 &&
                        parameterTypes(method) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS) &&
                        method.type.asString() == "int" && isA(owner, BLOCK_BEHAVIOUR) && hasOverride(method) -> {
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        require(declaration.getMethodsByName("getAnalogOutputSignal").none {
                            it !== method && parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, DIRECTION)
                        }) { "Legacy comparator output collides with an existing directional overload in ${owner.qualifiedName}" }
                        require(method.findAll(MethodCallExpr::class.java).none {
                            it.nameAsString == "getAnalogOutputSignal" && it.scope.orElse(null) is SuperExpr
                        }) { "Legacy super comparator output needs a source-bound directional contract in ${owner.qualifiedName}" }
                        val direction = freshNames(declaration, listOf("direction")).single()
                        // Old overrides had the same output for every comparator direction.
                        add(unit) { method.addParameter(DIRECTION, direction) }
                    }
                    method.nameAsString == "onCaughtFire" && method.parameters.size == 5 &&
                        parameterTypes(method) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, DIRECTION, LIVING_ENTITY) &&
                        method.type is VoidType && isA(owner, TNT_BLOCK) && hasOverride(method) -> {
                        val body = method.body.orElseThrow { IllegalArgumentException("Legacy onCaughtFire needs a body: ${method.declarationAsString}") }
                        require(provenFallThrough(body)) {
                            "Legacy onCaughtFire does not have a proven normal completion for return true: ${method.declarationAsString}"
                        }
                        require(method.findAll(MethodCallExpr::class.java).none { call ->
                            call.nameAsString == "onCaughtFire" && call.scope.orElse(null) is SuperExpr
                        }) { "Legacy super.onCaughtFire uses the changed target default: ${method.declarationAsString}" }
                        caughtFire = true
                        add(unit) {
                            method.setType(StaticJavaParser.parseType("boolean"))
                            body.addStatement(ReturnStmt(BooleanLiteralExpr(true)))
                        }
                    }
                    method.nameAsString == "wasExploded" && method.parameters.size == 3 &&
                        parameterTypes(method) == listOf(LEVEL, BLOCK_POS, EXPLOSION) &&
                        method.type is VoidType && isA(owner, TNT_BLOCK) && hasOverride(method) -> {
                        require(method.findAll(MethodCallExpr::class.java).none { call ->
                            call.nameAsString == "wasExploded" && call.scope.orElse(null) is SuperExpr
                        }) { "Legacy super.wasExploded has no Level overload in the target: ${method.declarationAsString}" }
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        require(declaration.methods.none { it !== method && it.nameAsString == "wasExploded" &&
                            parameterTypes(it) == listOf(SERVER_LEVEL, BLOCK_POS, EXPLOSION) }) {
                            "Legacy wasExploded collides with an existing target overload: ${method.declarationAsString}"
                        }
                        val names = freshNames(declaration, listOf("level", "pos", "explosion"))
                        exploded = true
                        add(unit) {
                            removeOverride(method)
                            declaration.addMember(StaticJavaParser.parseBodyDeclaration("""
                                @Override
                                public void wasExploded(net.minecraft.server.level.ServerLevel ${names[0]},
                                        net.minecraft.core.BlockPos ${names[1]}, net.minecraft.world.level.Explosion ${names[2]}) {
                                    this.wasExploded((net.minecraft.world.level.Level) ${names[0]}, ${names[1]}, ${names[2]});
                                }
                            """.trimIndent()))
                        }
                    }
                    method.nameAsString == "entityInside" && method.parameters.size == 4 &&
                        parameterTypes(method) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, ENTITY) &&
                        method.type is VoidType && isA(owner, BLOCK_BEHAVIOUR) && hasOverride(method) -> {
                        require(method.findAll(MethodCallExpr::class.java).none { call ->
                            call.nameAsString == "entityInside" && call.arguments.size == 4 && call.scope.orElse(null) is SuperExpr
                        }) { "Legacy super.entityInside call has no four-argument target hook: ${method.declarationAsString}" }
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        require(declaration.methods.none { it !== method && it.nameAsString == "entityInside" &&
                            parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, ENTITY, INSIDE_APPLIER, "boolean") }) {
                            "Legacy entityInside collides with an existing target overload: ${method.declarationAsString}"
                        }
                        val names = freshNames(declaration, listOf("state", "level", "pos", "entity", "effectApplier", "isPrecise"))
                        inside = true
                        add(unit) {
                            removeOverride(method)
                            declaration.addMember(StaticJavaParser.parseBodyDeclaration("""
                                @Override
                                protected void entityInside(net.minecraft.world.level.block.state.BlockState ${names[0]},
                                        net.minecraft.world.level.Level ${names[1]}, net.minecraft.core.BlockPos ${names[2]},
                                        net.minecraft.world.entity.Entity ${names[3]},
                                        net.minecraft.world.entity.InsideBlockEffectApplier ${names[4]}, boolean ${names[5]}) {
                                    this.entityInside(${names[0]}, ${names[1]}, ${names[2]}, ${names[3]});
                                }
                            """.trimIndent()))
                        }
                    }
                }
            }

            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "blockUpdated" || call.arguments.size != 2 || call.scope.isEmpty) continue
                val receiver = call.scope.get()
                val receiverType = runCatching { receiver.calculateResolvedType() }.getOrNull() ?: continue
                if (!isA(receiverType, LEVEL_ACCESSOR)) continue
                require(call.arguments[0].let { argument -> resolvedTypeIsA(argument, BLOCK_POS) } &&
                    call.arguments[1].let { argument -> resolvedTypeIsA(argument, BLOCK) }) {
                    "LevelAccessor#blockUpdated call arguments do not match (BlockPos, Block): $call"
                }
                require(projectBlockUpdated.isEmpty()) {
                    "Project LevelAccessor#blockUpdated overrides prevent a vanilla no-op transport: ${projectBlockUpdated.joinToString { it.declarationAsString }}"
                }
                require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                    "Generated blockUpdated helper package is shadowed at $call"
                }
                updated = true
                add(unit) {
                    val scope = call.scope.orElseThrow()
                    call.removeScope()
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(scope)
                }
            }
        }
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> {
        if (!updated) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyLevelCallbacks.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helper.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to template)
    }

    fun notes(): List<ReportNote> = buildList {
        if (caughtFire) add(ReportNote("Legacy TNT ignition", "Source onCaughtFire bodies now return true after normal completion, retaining the 1.21.1 unconditional caller continuation."))
        if (exploded) add(ReportNote("Legacy TNT explosion", "The Level overload and its source body remain callable; the 26.1.2 ServerLevel override delegates to it and does not import the target TNT_EXPLODES default."))
        if (inside) add(ReportNote("Legacy entityInside", "The four-argument source method and body remain callable; the target effect-collector hook invokes it synchronously at the native entityInside dispatch point."))
        if (updated) add(ReportNote("Legacy LevelAccessor blockUpdated", "Removed LevelAccessor.blockUpdated calls retain the 1.21.1 default: ServerLevel updates neighbours unless debug, while other LevelAccessor implementations do nothing."))
        if (falls) add(ReportNote("Legacy fallOn", "The target double-distance override invokes the original float-distance callback, preserving its arithmetic and virtual dispatch."))
    }

    private fun parameterTypes(method: MethodDeclaration): List<String> = method.parameters.map { parameter ->
        runCatching { parameter.type.resolve().describe() }.getOrElse { parameter.typeAsString }
    }

    private fun methodOwner(method: MethodDeclaration): ResolvedReferenceTypeDeclaration? =
        runCatching { method.resolve().declaringType() }.getOrNull()

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    private fun isA(type: com.github.javaparser.resolution.types.ResolvedType, qualified: String): Boolean {
        if (!type.isReferenceType) return false
        val reference = type.asReferenceType()
        return reference.qualifiedName == qualified || reference.allAncestors.any { it.qualifiedName == qualified }
    }

    private fun resolvedTypeIsA(expression: Expression, qualified: String): Boolean {
        val type = runCatching { expression.calculateResolvedType() }
            .getOrElse { throw IllegalArgumentException("Cannot resolve blockUpdated argument type for $expression", it) }
        return isA(type, qualified)
    }

    private fun provenFallThrough(body: BlockStmt): Boolean =
        body.findAll(ReturnStmt::class.java).isEmpty() &&
            body.findAll(ThrowStmt::class.java).isEmpty() &&
            body.findAll(BreakStmt::class.java).isEmpty() &&
            body.findAll(ContinueStmt::class.java).isEmpty() &&
            body.findAll(YieldStmt::class.java).isEmpty() &&
            body.findAll(WhileStmt::class.java).isEmpty() &&
            body.findAll(DoStmt::class.java).isEmpty() &&
            body.findAll(ForStmt::class.java).isEmpty() &&
            body.findAll(ForEachStmt::class.java).isEmpty() &&
            body.findAll(TryStmt::class.java).isEmpty() &&
            body.findAll(SwitchStmt::class.java).isEmpty() &&
            body.findAll(LabeledStmt::class.java).isEmpty()

    private fun hasOverride(method: MethodDeclaration): Boolean = method.annotations.any { it.nameAsString.substringAfterLast('.') == "Override" }

    private fun removeOverride(method: MethodDeclaration) {
        method.annotations.filter { it.nameAsString.substringAfterLast('.') == "Override" }.toList().forEach { it.remove() }
    }

    private fun freshNames(owner: ClassOrInterfaceDeclaration, bases: List<String>): List<String> {
        val used = owner.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
        return bases.map { base ->
            var candidate = base
            while (candidate in used) candidate += "_"
            used += candidate
            candidate
        }
    }

    companion object {
        private const val TNT_BLOCK = "net.minecraft.world.level.block.TntBlock"
        private const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val LEVEL_ACCESSOR = "net.minecraft.world.level.LevelAccessor"
        private const val BLOCK_POS = "net.minecraft.core.BlockPos"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val DIRECTION = "net.minecraft.core.Direction"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val EXPLOSION = "net.minecraft.world.level.Explosion"
        private const val INSIDE_APPLIER = "net.minecraft.world.entity.InsideBlockEffectApplier"
        val names = listOf("onCaughtFire", "wasExploded", "entityInside", "blockUpdated", TNT_BLOCK, LEVEL_ACCESSOR)
    }
}
