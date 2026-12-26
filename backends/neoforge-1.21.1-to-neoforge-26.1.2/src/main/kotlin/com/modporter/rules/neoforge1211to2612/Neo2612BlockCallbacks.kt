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
import com.github.javaparser.resolution.declarations.ResolvedClassDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Source-owned block callbacks whose 26.1.2 descriptors changed without a body-equivalent target default. */
internal class Neo2612BlockCallbacks(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins? = null,
    private val useOriginMixins: Boolean = false
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val helper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.block.LegacyLevelCallbacks" }
    private val originHelper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.world.LegacyNeighborOrigins" }
    private var caughtFire = false
    private var exploded = false
    private var inside = false
    private var updated = false
    private var stateInside = false
    private var neighborBridged = false
    private var originMixinsUsed = false
    internal val usesOriginMixins: Boolean get() = originMixinsUsed
    private var falls = false

    init {
        val projectTypes = linkedMapOf<String, ClassOrInterfaceDeclaration>()
        for (unit in units) {
            for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (decl.isInterface) continue
                runCatching { decl.resolve().qualifiedName }.getOrNull()?.let { projectTypes[it] = decl }
            }
        }
        val projectBlockUpdated = units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter { method ->
            method.nameAsString == "blockUpdated" && parameterTypes(method) == listOf(BLOCK_POS, BLOCK) &&
                methodOwner(method)?.let { isA(it, LEVEL_ACCESSOR) } == true
        }
        val projectLegacyEntityInsideOwners = projectTypes.entries.filter { (_, decl) ->
            val owner = runCatching { decl.resolve() }.getOrNull() ?: return@filter false
            isA(owner, BLOCK_BEHAVIOUR) && decl.methods.any { m ->
                m.nameAsString == "entityInside" && m.parameters.size == 4 &&
                    parameterTypes(m) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, ENTITY) &&
                    m.type is VoidType && !m.isPrivate && !m.isStatic
            }
        }.mapTo(mutableSetOf()) { it.key }

        val projectNeighborSixArgCalls = collectProjectSixArgNeighborCalls(units)
        val unmigratedNeighborOwners = mutableSetOf<String>()
        val candidateNeighborMethods = mutableListOf<Triple<CompilationUnit, MethodDeclaration, ResolvedReferenceTypeDeclaration>>()

        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val owner = methodOwner(method) ?: continue
                val declForCheck = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val orientationType = "net.minecraft.world.level.redstone.Orientation"
                if (method.nameAsString == "neighborChanged" && method.parameters.size == 6 &&
                    parameterTypes(method) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, BLOCK, BLOCK_POS, "boolean") &&
                    method.type is VoidType && isA(owner, BLOCK_BEHAVIOUR) && !method.isPrivate && !method.isStatic &&
                    (hasOverride(method) || declForCheck?.getMethodsByName("neighborChanged")?.none {
                        it !== method && parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, BLOCK, orientationType, "boolean")
                    } == true)) {
                    candidateNeighborMethods += Triple(unit, method, owner)
                    if (!canMigrateNeighborChangedWithoutSourcePos(method)) {
                        unmigratedNeighborOwners += owner.qualifiedName
                    }
                    continue
                }
                when {
                    method.nameAsString == "fallOn" &&
                        parameterTypes(method) == listOf(LEVEL, BLOCK_STATE, BLOCK_POS, ENTITY, "float") &&
                        method.type is VoidType && isA(owner, BLOCK) && !method.isPrivate && !method.isStatic &&
                        (hasOverride(method) || declForCheck?.methods?.none {
                            it !== method && it.nameAsString == "fallOn" &&
                                parameterTypes(it) == listOf(LEVEL, BLOCK_STATE, BLOCK_POS, ENTITY, "double")
                        } == true) -> {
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
                        method.type is VoidType && isA(owner, BLOCK) && hasOverride(method) -> {
                        val body = method.body.orElseThrow { IllegalArgumentException("Legacy onCaughtFire needs a body: ${method.declarationAsString}") }
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        val superCalls = method.findAll(MethodCallExpr::class.java).filter { call ->
                            call.nameAsString == "onCaughtFire" && call.scope.orElse(null) is SuperExpr
                        }
                        if (isA(owner, TNT_BLOCK)) {
                            require(superCalls.isEmpty()) {
                                "Legacy super.onCaughtFire uses the changed target default: ${method.declarationAsString}"
                            }
                        } else if (superCalls.isNotEmpty()) {
                            verifySafeNonTntSuperOnCaughtFire(method, declaration, superCalls, projectTypes)
                        }
                        val ownedReturns = method.findAll(ReturnStmt::class.java).filter { isOwnedByMethod(it, method) }
                        require(ownedReturns.all { it.expression.isEmpty }) {
                            "Legacy void onCaughtFire cannot return a value: ${method.declarationAsString}"
                        }
                        require(hasNoDisallowedAbruptControl(body, method)) {
                            "Legacy onCaughtFire does not have a proven normal completion for return true: ${method.declarationAsString}"
                        }
                        val appendTrailingReturn = completesNormally(body)
                        caughtFire = true
                        add(unit) {
                            method.setType(StaticJavaParser.parseType("boolean"))
                            for (ret in ownedReturns) {
                                ret.setExpression(BooleanLiteralExpr(true))
                            }
                            if (appendTrailingReturn) {
                                body.addStatement(ReturnStmt(BooleanLiteralExpr(true)))
                            }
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
                        method.type is VoidType && isA(owner, BLOCK_BEHAVIOUR) && !method.isPrivate && !method.isStatic &&
                        (hasOverride(method) || declForCheck?.methods?.none {
                            it !== method && it.nameAsString == "entityInside" &&
                                parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, ENTITY, INSIDE_APPLIER, "boolean")
                        } == true) -> {
                        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                        val superCalls = method.findAll(MethodCallExpr::class.java).filter { call ->
                            call.nameAsString == "entityInside" && call.scope.orElse(null) is SuperExpr
                        }
                        var rewriteSuperToNoop = false
                        if (superCalls.isNotEmpty()) {
                            for (call in superCalls) {
                                require(call.arguments.size == 4 &&
                                    (call.scope.get() as SuperExpr).typeName.isEmpty &&
                                    isOwnedByMethod(call, method) &&
                                    call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === declaration) {
                                    "Legacy super.entityInside call has no four-argument target hook: ${method.declarationAsString}"
                                }
                            }
                            rewriteSuperToNoop = resolveSuperEntityInsideTarget(
                                method, declaration, projectTypes, projectLegacyEntityInsideOwners
                            ) == SuperEntityInsideTarget.BLOCK_BEHAVIOUR_NOOP
                        }
                        require(declaration.methods.none { it !== method && it.nameAsString == "entityInside" &&
                            parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, ENTITY, INSIDE_APPLIER, "boolean") }) {
                            "Legacy entityInside collides with an existing target overload: ${method.declarationAsString}"
                        }
                        val names = freshNames(declaration, listOf("state", "level", "pos", "entity", "effectApplier", "isPrecise"))
                        inside = true
                        add(unit) {
                            if (rewriteSuperToNoop) {
                                for (call in superCalls) {
                                    call.addArgument(StaticJavaParser.parseExpression("$INSIDE_APPLIER.NOOP"))
                                    call.addArgument(BooleanLiteralExpr(false))
                                }
                            }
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
                if (call.nameAsString == "blockUpdated" && call.arguments.size == 2 && call.scope.isPresent) {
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
                } else if (call.nameAsString == "entityInside" && call.arguments.size == 3 &&
                    call.scope.isPresent && call.scope.get() !is SuperExpr) {
                    val receiver = call.scope.get()
                    val receiverType = runCatching { receiver.calculateResolvedType() }.getOrNull() ?: continue
                    if (!isA(receiverType, BLOCK_STATE) && !isA(receiverType, BLOCK_STATE_BASE)) continue
                    require(resolvedTypeIsA(call.arguments[0], LEVEL) &&
                        resolvedTypeIsA(call.arguments[1], BLOCK_POS) &&
                        resolvedTypeIsA(call.arguments[2], ENTITY)) {
                        "BlockState#entityInside call arguments do not match (Level, BlockPos, Entity): $call"
                    }
                    require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                        "Generated entityInside helper package is shadowed at $call"
                    }
                    stateInside = true
                    add(unit) {
                        val scope = call.scope.orElseThrow()
                        call.removeScope()
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.arguments.addFirst(scope)
                    }
                }
            }
        }

        for ((unit, method, owner) in candidateNeighborMethods) {
            val readsFromPos = owner.qualifiedName in unmigratedNeighborOwners
            if (readsFromPos && !(useOriginMixins && mixins != null)) continue
            val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val superCalls = neighborSuperCalls(method)
            if (superCalls.isNotEmpty() && !readsFromPos && hasUnmigratedProjectAncestor(owner, unmigratedNeighborOwners) && !(useOriginMixins && mixins != null)) continue
            if (superCalls.isNotEmpty() && hasExternalNeighborChangedOverride(declaration, projectTypes)) continue
            val orientation = "net.minecraft.world.level.redstone.Orientation"
            require(declaration.getMethodsByName("neighborChanged").none {
                it !== method && parameterTypes(it) == listOf(BLOCK_STATE, LEVEL, BLOCK_POS, BLOCK, orientation, "boolean")
            }) { "Legacy neighbor callback collides with an orientation overload in ${owner.qualifiedName}" }
            val sourcePosition = method.getParameter(4)
            val oldFromPosName = sourcePosition.nameAsString
            val levelParamName = method.getParameter(1).nameAsString
            val posParamName = method.getParameter(2).nameAsString
            val blockParamName = method.getParameter(3).nameAsString
            val hasInternalBlockPosCall = projectNeighborSixArgCalls.any { callOwner ->
                isA(owner, callOwner.qualifiedName) || isA(callOwner, owner.qualifiedName)
            }
            if (readsFromPos) {
                val activeMixins = requireNotNull(mixins)
                if (!originMixinsUsed) {
                    originMixinsUsed = true
                    Neo2612NeighborOriginMixins.register(project, originHelper, activeMixins)
                }
                if (hasInternalBlockPosCall) {
                    val names = freshNames(declaration, listOf("state", "level", "pos", "block", "orientation", "movedByPiston"))
                    neighborBridged = true
                    add(unit) {
                        for (superCall in superCalls) {
                            superCall.setArgument(4, StaticJavaParser.parseExpression("($orientation) null"))
                        }
                        removeOverride(method)
                        declaration.addMember(StaticJavaParser.parseBodyDeclaration("""
                            @Override
                            public void neighborChanged($BLOCK_STATE ${names[0]}, $LEVEL ${names[1]}, $BLOCK_POS ${names[2]},
                                    $BLOCK ${names[3]}, $orientation ${names[4]}, boolean ${names[5]}) {
                                this.neighborChanged(${names[0]}, ${names[1]}, ${names[2]}, ${names[3]}, $originHelper.origin(${names[1]}, ${names[2]}, ${names[3]}), ${names[5]});
                            }
                        """.trimIndent()))
                    }
                } else {
                    val name = freshNames(declaration, listOf("modporterOrientation")).single()
                    val body = method.body.orElse(null)
                    add(unit) {
                        for (superCall in superCalls) {
                            superCall.setArgument(4, NameExpr(name))
                        }
                        sourcePosition.setType("net.minecraft.world.level.redstone.@org.jspecify.annotations.Nullable Orientation").setName(name)
                        body?.statements?.addFirst(
                            StaticJavaParser.parseStatement("net.minecraft.core.BlockPos $oldFromPosName = $originHelper.origin($levelParamName, $posParamName, $blockParamName);")
                        )
                    }
                }
                continue
            }
            if (hasInternalBlockPosCall) {
                val names = freshNames(declaration, listOf("state", "level", "pos", "block", "orientation", "movedByPiston"))
                neighborBridged = true
                add(unit) {
                    for (superCall in superCalls) {
                        superCall.setArgument(4, StaticJavaParser.parseExpression("($orientation) null"))
                    }
                    removeOverride(method)
                    declaration.addMember(StaticJavaParser.parseBodyDeclaration("""
                        @Override
                        public void neighborChanged($BLOCK_STATE ${names[0]}, $LEVEL ${names[1]}, $BLOCK_POS ${names[2]},
                                $BLOCK ${names[3]}, $orientation ${names[4]}, boolean ${names[5]}) {
                            this.neighborChanged(${names[0]}, ${names[1]}, ${names[2]}, ${names[3]}, ($BLOCK_POS) null, ${names[5]});
                        }
                    """.trimIndent()))
                }
            } else {
                val name = freshNames(declaration, listOf("orientation")).single()
                // This body ignores the 1.21.1 source position except for optional super forwarding.
                add(unit) {
                    for (superCall in superCalls) {
                        superCall.setArgument(4, NameExpr(name))
                    }
                    sourcePosition.setType(orientation).setName(name)
                }
            }
        }
    }

    private enum class SuperEntityInsideTarget { PROJECT_FOUR_ARG, BLOCK_BEHAVIOUR_NOOP }

    private fun resolveSuperEntityInsideTarget(
        method: MethodDeclaration,
        declaration: ClassOrInterfaceDeclaration,
        projectTypes: Map<String, ClassOrInterfaceDeclaration>,
        projectLegacyOwners: Set<String>
    ): SuperEntityInsideTarget {
        var currentProject: ClassOrInterfaceDeclaration? = declaration
        var currentExternal: ResolvedReferenceTypeDeclaration? = null
        while (true) {
            val nextName = if (currentProject != null) {
                val parentType = currentProject.extendedTypes.firstOrNull()
                    ?: throw IllegalArgumentException("Legacy super.entityInside call has no four-argument target hook: ${method.declarationAsString}")
                runCatching { parentType.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: throw IllegalArgumentException("Cannot resolve parent block for ${method.declarationAsString}")
            } else {
                val resolvedClass = currentExternal as? ResolvedClassDeclaration
                    ?: throw IllegalArgumentException("Legacy super.entityInside call has no four-argument target hook: ${method.declarationAsString}")
                resolvedClass.superClass.orElse(null)?.qualifiedName
                    ?: throw IllegalArgumentException("Legacy super.entityInside call has no four-argument target hook: ${method.declarationAsString}")
            }
            if (nextName in projectTypes) {
                if (nextName in projectLegacyOwners) return SuperEntityInsideTarget.PROJECT_FOUR_ARG
                val parentDecl = projectTypes.getValue(nextName)
                require(parentDecl.methods.none { it.nameAsString == "entityInside" }) {
                    "Legacy super.entityInside targets non-four-argument project method in $nextName: ${method.declarationAsString}"
                }
                currentProject = parentDecl
                currentExternal = null
            } else {
                if (nextName == BLOCK_BEHAVIOUR) return SuperEntityInsideTarget.BLOCK_BEHAVIOUR_NOOP
                require(nextName !in NON_EMPTY_VANILLA_ENTITY_INSIDE) {
                    "Legacy super.entityInside targets non-empty ancestor $nextName#entityInside: ${method.declarationAsString}"
                }
                val resolved = runCatching { types.solveType(nextName) }.getOrNull()
                    ?: throw IllegalArgumentException("Cannot solve ancestor $nextName for ${method.declarationAsString}")
                require(resolved.declaredMethods.none { it.name == "entityInside" }) {
                    "Legacy super.entityInside targets non-empty ancestor $nextName#entityInside: ${method.declarationAsString}"
                }
                currentProject = null
                currentExternal = resolved
            }
        }
    }

    private fun verifySafeNonTntSuperOnCaughtFire(
        method: MethodDeclaration,
        declaration: ClassOrInterfaceDeclaration,
        superCalls: List<MethodCallExpr>,
        projectTypes: Map<String, ClassOrInterfaceDeclaration>
    ) {
        for (call in superCalls) {
            require(call.arguments.size == 5 &&
                (call.scope.get() as SuperExpr).typeName.isEmpty &&
                isOwnedByMethod(call, method) &&
                call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === declaration &&
                call.parentNode.orElse(null) is ExpressionStmt) {
                "Legacy super.onCaughtFire call is not a statement-level Block forwarding call: ${method.declarationAsString}"
            }
        }
        var currentProject: ClassOrInterfaceDeclaration? = declaration
        var currentExternal: ResolvedReferenceTypeDeclaration? = null
        while (true) {
            val nextName = if (currentProject != null) {
                val parentType = currentProject.extendedTypes.firstOrNull() ?: return
                runCatching { parentType.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: throw IllegalArgumentException("Cannot resolve parent block for ${method.declarationAsString}")
            } else {
                val resolvedClass = currentExternal as? ResolvedClassDeclaration ?: return
                resolvedClass.superClass.orElse(null)?.qualifiedName ?: return
            }
            if (nextName in projectTypes) {
                currentProject = projectTypes.getValue(nextName)
                currentExternal = null
            } else {
                if (nextName == BLOCK || nextName == BLOCK_BEHAVIOUR) return
                val resolved = runCatching { types.solveType(nextName) }.getOrNull()
                    ?: throw IllegalArgumentException("Cannot solve ancestor $nextName for ${method.declarationAsString}")
                require(resolved.declaredMethods.none { it.name == "onCaughtFire" }) {
                    "Legacy super.onCaughtFire targets non-default ancestor $nextName#onCaughtFire: ${method.declarationAsString}"
                }
                currentProject = null
                currentExternal = resolved
            }
        }
    }

    private fun collectProjectSixArgNeighborCalls(units: List<CompilationUnit>): List<ResolvedReferenceTypeDeclaration> {
        val receivers = mutableListOf<ResolvedReferenceTypeDeclaration>()
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "neighborChanged" || call.arguments.size != 6) continue
                if (call.scope.orElse(null) is SuperExpr) continue
                val arg4Type = runCatching { call.getArgument(4).calculateResolvedType() }.getOrNull() ?: continue
                if (!isA(arg4Type, BLOCK_POS)) continue
                val receiverDecl = if (call.scope.isPresent) {
                    val t = runCatching { call.scope.get().calculateResolvedType() }.getOrNull() ?: continue
                    if (!t.isReferenceType) continue
                    t.asReferenceType().typeDeclaration.orElse(null) ?: continue
                } else {
                    val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    runCatching { cls.resolve() }.getOrNull() ?: continue
                }
                if (isA(receiverDecl, BLOCK_BEHAVIOUR)) {
                    receivers += receiverDecl
                }
            }
        }
        return receivers
    }

    private fun neighborSuperCalls(method: MethodDeclaration): List<MethodCallExpr> =
        method.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "neighborChanged" && it.scope.orElse(null) is SuperExpr
        }

    private fun canMigrateNeighborChangedWithoutSourcePos(method: MethodDeclaration): Boolean {
        val declaration = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val sourcePosition = method.getParameter(4)
        val superCalls = neighborSuperCalls(method)
        for (call in superCalls) {
            if (call.arguments.size != 6 ||
                (call.scope.get() as SuperExpr).typeName.isPresent ||
                !isOwnedByMethod(call, method) ||
                call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== declaration) {
                return false
            }
            val arg4 = call.getArgument(4) as? NameExpr ?: return false
            if (arg4.nameAsString != sourcePosition.nameAsString) return false
        }
        val allowedRefs = superCalls.mapTo(Collections.newSetFromMap(IdentityHashMap())) { it.getArgument(4) }
        val refs = method.findAll(NameExpr::class.java).filter { expr ->
            if (expr.nameAsString != sourcePosition.nameAsString) return@filter false
            val resolved = runCatching { expr.resolve() }.getOrNull()
            resolved !is JavaParserParameterDeclaration || resolved.wrappedNode === sourcePosition
        }
        return refs.all { it in allowedRefs }
    }

    private fun hasUnmigratedProjectAncestor(owner: ResolvedReferenceTypeDeclaration, unmigratedOwners: Set<String>): Boolean =
        owner.allAncestors.any { it.qualifiedName in unmigratedOwners }

    private fun hasExternalNeighborChangedOverride(
        declaration: ClassOrInterfaceDeclaration,
        projectTypes: Map<String, ClassOrInterfaceDeclaration>
    ): Boolean {
        var currentProject: ClassOrInterfaceDeclaration? = declaration
        var currentExternal: ResolvedReferenceTypeDeclaration? = null
        while (true) {
            val nextName = if (currentProject != null) {
                val parentType = currentProject.extendedTypes.firstOrNull() ?: return false
                runCatching { parentType.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return true
            } else {
                val resolvedClass = currentExternal as? ResolvedClassDeclaration ?: return false
                resolvedClass.superClass.orElse(null)?.qualifiedName ?: return false
            }
            if (nextName in projectTypes) {
                currentProject = projectTypes.getValue(nextName)
                currentExternal = null
            } else {
                if (nextName == BLOCK_BEHAVIOUR) return false
                val resolved = runCatching { types.solveType(nextName) }.getOrNull() ?: return true
                if (resolved.declaredMethods.any { it.name == "neighborChanged" }) return true
                currentProject = null
                currentExternal = resolved
            }
        }
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = buildMap {
        if (updated || stateInside) {
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyLevelCallbacks.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helper.substringBeforeLast('.'))
            put(project.resolve("src/main/java/${helper.replace('.', '/')}.java"), template)
        }
        if (originMixinsUsed) {
            val pkg = originHelper.substringBeforeLast('.')
            put(
                project.resolve("src/main/java/${originHelper.replace('.', '/')}.java"),
                Neo2612NeighborOriginMixins.template("LegacyNeighborOrigins").replace("@PACKAGE@", pkg)
            )
        }
    }

    fun notes(): List<ReportNote> = buildList {
        if (caughtFire) add(ReportNote("Legacy TNT ignition", "Source onCaughtFire bodies now return true after normal completion, retaining the 1.21.1 unconditional caller continuation."))
        if (exploded) add(ReportNote("Legacy TNT explosion", "The Level overload and its source body remain callable; the 26.1.2 ServerLevel override delegates to it and does not import the target TNT_EXPLODES default."))
        if (inside || stateInside) add(ReportNote("Legacy entityInside", "The four-argument source method and body remain callable; the target effect-collector hook invokes it synchronously at the native entityInside dispatch point."))
        if (updated) add(ReportNote("Legacy LevelAccessor blockUpdated", "Removed LevelAccessor.blockUpdated calls retain the 1.21.1 default: ServerLevel updates neighbours unless debug, while other LevelAccessor implementations do nothing."))
        if (neighborBridged) add(ReportNote("Legacy neighborChanged", "The six-argument BlockPos method remains callable for internal invocations while the 26.1.2 Orientation override forwards to it."))
        if (falls) add(ReportNote("Legacy fallOn", "The target double-distance override invokes the original float-distance callback, preserving its arithmetic and virtual dispatch."))
    }

    private fun parameterTypes(method: MethodDeclaration): List<String> = method.parameters.map { parameter ->
        runCatching { parameter.type.resolve().describe() }.getOrElse { parameter.typeAsString }
    }

    private fun methodOwner(method: MethodDeclaration): ResolvedReferenceTypeDeclaration? =
        runCatching { method.resolve().declaringType() }.getOrNull()

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    private fun isA(type: ResolvedType, qualified: String): Boolean {
        if (!type.isReferenceType) return false
        val reference = type.asReferenceType()
        return reference.qualifiedName == qualified || reference.allAncestors.any { it.qualifiedName == qualified }
    }

    private fun resolvedTypeIsA(expression: Expression, qualified: String): Boolean {
        val type = runCatching { expression.calculateResolvedType() }
            .getOrElse { throw IllegalArgumentException("Cannot resolve block callback argument type for $expression", it) }
        return isA(type, qualified)
    }

    private fun isOwnedByMethod(node: Node, method: MethodDeclaration): Boolean {
        var current: Node? = node.parentNode.orElse(null)
        while (current != null && current !== method) {
            if (current is LambdaExpr || current is ClassOrInterfaceDeclaration) return false
            current = current.parentNode.orElse(null)
        }
        return current === method
    }

    private fun hasNoDisallowedAbruptControl(body: BlockStmt, method: MethodDeclaration): Boolean =
        body.findAll(ThrowStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(BreakStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(ContinueStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(YieldStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(DoStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(TryStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(SwitchStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(LabeledStmt::class.java).none { isOwnedByMethod(it, method) } &&
            body.findAll(WhileStmt::class.java).none { isOwnedByMethod(it, method) && isConstantTrue(it.condition) } &&
            body.findAll(ForStmt::class.java).none {
                isOwnedByMethod(it, method) && (it.compare.isEmpty || isConstantTrue(it.compare.get()))
            }

    private fun isConstantTrue(expr: Expression): Boolean = when (val unwrapped = unwrapParens(expr)) {
        is BooleanLiteralExpr -> unwrapped.value
        else -> false
    }

    private fun unwrapParens(expr: Expression): Expression {
        var current = expr
        while (current is EnclosedExpr) current = current.inner
        return current
    }

    private fun completesNormally(stmt: Statement): Boolean = when (stmt) {
        is ReturnStmt, is ThrowStmt -> false
        is WhileStmt -> !isConstantTrue(stmt.condition)
        is ForStmt -> stmt.compare.isPresent && !isConstantTrue(stmt.compare.get())
        is IfStmt -> completesNormally(stmt.thenStmt) || stmt.elseStmt.map(::completesNormally).orElse(true)
        is BlockStmt -> stmt.statements.all(::completesNormally)
        else -> true
    }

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
        private const val BLOCK_STATE_BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase"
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
        private val NON_EMPTY_VANILLA_ENTITY_INSIDE = setOf(
            "BaseFireBlock", "BasePressurePlateBlock", "BigDripleafBlock", "BubbleColumnBlock",
            "ButtonBlock", "CactusBlock", "CampfireBlock", "CropBlock", "DetectorRailBlock",
            "EndGatewayBlock", "EndPortalBlock", "EyeblossomBlock", "FrogspawnBlock", "HoneyBlock",
            "HopperBlock", "LavaCauldronBlock", "LayeredCauldronBlock", "LilyPadBlock",
            "NetherPortalBlock", "PitcherCropBlock", "PowderSnowBlock", "SweetBerryBushBlock",
            "TripWireBlock", "WaterlilyBlock", "WebBlock", "WitherRoseBlock"
        ).mapTo(mutableSetOf()) { "net.minecraft.world.level.block.$it" }
        val names = listOf("onCaughtFire", "wasExploded", "entityInside", "blockUpdated", TNT_BLOCK, LEVEL_ACCESSOR)
    }
}
